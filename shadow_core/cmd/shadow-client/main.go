package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/cacggghp/vk-turn-proxy/pkg/proxy"
	sharedspeedtest "github.com/cacggghp/vk-turn-proxy/pkg/speedtest"
	"github.com/cacggghp/vk-turn-proxy/pkg/turnbind"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/device"
)

const version = "shadow-link-android-core/0.1"

// Compare the launcher-provided peer to the broker before installing credentials.
// The VPN port may change between DTLS and RAW. DNS address rotation is immaterial.
func brokerMatchesPeer(raw, peer string) bool {
	host, _, err := net.SplitHostPort(peer)
	if err != nil || host == "" {
		return false
	}
	u, err := url.Parse(raw)
	return err == nil && u.Port() == "8443" && strings.EqualFold(u.Hostname(), host)
}

func main() {
	peer := flag.String("peer", "", "Shadow Link server host:port")
	vkLinks := flag.String("vk", "", "comma-separated VK call links or hashes")
	password := flag.String("password", "", "Shadow Link connection password")
	deviceID := flag.String("device-id", "", "stable per-profile device id")
	workers := flag.Int("n", 30, "parallel TURN connections")
	turnServers := flag.String("turn", "", "optional TURN relay overrides")
	turnTransport := flag.String("turn-transport", "udp", "udp or tcp")
	tunSocket := flag.String("tun-fd-sock", "", "abstract unix socket used to receive Android TUN fd")
	// Compatibility flags accepted from the existing Android launcher. The
	// shared core owns these behaviours internally or does not need them.
	_ = flag.String("listen", "", "compatibility: legacy loopback listener")
	_ = flag.String("captcha-mode", "", "compatibility: captcha UI is provided by Kotlin")
	vkAuthMode := flag.String("vk-auth", "anonymous", "automatic, anonymous, or authorized")
	_ = flag.String("vk-anon-path", "", "compatibility")
	_ = flag.String("go-dns", "", "compatibility")
	_ = flag.String("dns-fallback", "", "compatibility")
	_ = flag.String("obfs", "", "compatibility")
	_ = flag.String("diag-trigger", "", "compatibility")
	_ = flag.String("diag-ports", "", "compatibility")
	_ = flag.String("diag-key", "", "compatibility")
	_ = flag.String("mode", "vpn", "compatibility")
	_ = flag.Bool("notls", false, "compatibility")
	showVersion := flag.Bool("version", false, "print core version")
	checkHashes := flag.Bool("check-hashes", false, "check VK hashes through the authorized VK session")
	checkWorkspace := flag.Bool("check-workspace", false, "test the WorkSpace connection from stdin")
	speedtestRun := flag.String("speedtest-run", "", "run the shared iOS/Android speed test from JSON config")
	speedtestServers := flag.Bool("speedtest-servers", false, "list nearby speed-test servers")
	speedtestFind := flag.String("speedtest-find", "", "find speed-test servers by id or keyword")
	flag.Parse()
	if *checkWorkspace {
		log.SetOutput(io.Discard)
		runWorkspaceCheck(os.Stdin, os.Stdout)
		return
	}

	if *showVersion {
		fmt.Println(version)
		return
	}
	if *speedtestServers || strings.TrimSpace(*speedtestFind) != "" {
		runSpeedtestServers(strings.TrimSpace(*speedtestFind))
		return
	}
	if strings.TrimSpace(*speedtestRun) != "" {
		runSpeedtest(*speedtestRun)
		return
	}
	links := splitNonEmpty(*vkLinks)
	if *checkHashes {
		runAuthorizedHashChecks(links, *vkAuthMode)
		return
	}
	if *peer == "" || *password == "" || *deviceID == "" || *tunSocket == "" {
		log.Fatal("shadow core: -peer, -password, -device-id and -tun-fd-sock are required")
	}

	if len(links) == 0 {
		log.Fatal("shadow core: at least one VK call link/hash is required")
	}
	authMode := strings.ToLower(strings.TrimSpace(*vkAuthMode))
	if authMode == "account" {
		authMode = "authorized"
	}
	serverVKRaw := strings.TrimSpace(os.Getenv("SHADOW_SERVER_VK_CONFIG"))
	_ = os.Unsetenv("SHADOW_SERVER_VK_CONFIG")
	if serverVKRaw != "" {
		_ = os.Unsetenv("SHADOW_VK_COOKIE_HEADER")
		_ = os.Unsetenv("SHADOW_VK_API_TOKEN")
		_ = os.Unsetenv("SHADOW_VK_API_EXPIRES_AT")
		var serverVK proxy.ServerVKConfig
		if json.Unmarshal([]byte(serverVKRaw), &serverVK) != nil ||
			!brokerMatchesPeer(serverVK.URL, *peer) || proxy.SetServerVK(&serverVK) != nil {
			log.Fatal("shadow core: invalid server VK configuration")
		}
		links = append([]string(nil), serverVK.Hashes...)
	} else {
		switch authMode {
		case "authorized":
			cookieHeader := strings.TrimSpace(os.Getenv("SHADOW_VK_COOKIE_HEADER"))
			apiToken := strings.TrimSpace(os.Getenv("SHADOW_VK_API_TOKEN"))
			apiExpiry := parseAPIExpiry(os.Getenv("SHADOW_VK_API_EXPIRES_AT"))
			_ = os.Unsetenv("SHADOW_VK_COOKIE_HEADER")
			_ = os.Unsetenv("SHADOW_VK_API_TOKEN")
			_ = os.Unsetenv("SHADOW_VK_API_EXPIRES_AT")
			if cookieHeader != "" && apiToken != "" {
				fmt.Println("VK_COOKIE_REJECTED|mixed_credentials")
				return
			}
			if apiToken != "" {
				proxy.SetVKAPIAuth(apiToken, apiExpiry, links)
			} else if cookieHeader != "" {
				proxy.SetVKCookieAuth(true, cookieHeader, links)
			} else {
				fmt.Println("VK_COOKIE_REJECTED|missing")
				return
			}
		case "automatic", "anonymous":
			_ = os.Unsetenv("SHADOW_VK_COOKIE_HEADER")
			_ = os.Unsetenv("SHADOW_VK_API_TOKEN")
			_ = os.Unsetenv("SHADOW_VK_API_EXPIRES_AT")
			proxy.SetVKCookieAuth(false, "", nil)
		default:
			log.Fatalf("shadow core: invalid -vk-auth mode %q", authMode)
		}
	}

	p := proxy.NewProxy(proxy.Config{
		PeerAddr:      *peer,
		VKLink:        links[0],
		VKLinks:       links,
		TurnServers:   splitNonEmpty(*turnServers),
		UseUDP:        !strings.EqualFold(strings.TrimSpace(*turnTransport), "tcp"),
		UseWrapA:      true,
		WrapAPassword: *password,
		DeviceID:      *deviceID,
		NumConns:      clamp(*workers, 1, 60),
		GOMAXPROCS:    -1,
	})

	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	defer p.StopWithTimeout(5 * time.Second)

	go readCommands(ctx, cancel, p)
	go publishStats(ctx, p)
	var specialErrorEmitted atomic.Bool
	go func() {
		if err := p.Start(); err != nil {
			if emitVKAuthError(err) {
				specialErrorEmitted.Store(true)
			} else {
				log.Printf("SHADOW_FATAL|bootstrap|%v", err)
			}
			cancel()
		}
	}()

	if err := p.WaitBootstrap(3 * time.Minute); err != nil {
		if specialErrorEmitted.Load() || emitVKAuthError(err) {
			return
		}
		log.Fatalf("SHADOW_FATAL|bootstrap|%v", err)
	}
	fmt.Println("SHADOW_STAGE|bootstrap_ready")

	provision, err := p.WaitWrapAProvision(30 * time.Second)
	if err != nil {
		log.Fatalf("SHADOW_FATAL|getconf|%v", err)
	}

	// This block deliberately contains no WireGuard private key. Kotlin only
	// needs the interface parameters; the Go process keeps the UAPI config.
	fmt.Println("╔══ RAW Конфиг ══")
	fmt.Printf("║ IP = %s\n", provision.Address)
	fmt.Printf("║ DNS = %s\n", provision.DNS)
	fmt.Printf("║ MTU = %d\n", provision.MTU)
	fmt.Println("╚════════════════")

	tunFile, err := receiveTunFD(*tunSocket)
	if err != nil {
		log.Fatalf("SHADOW_FATAL|tun_fd|%v", err)
	}
	defer tunFile.Close()

	dev, err := attachWireGuard(tunFile, p, provision.UAPIConfig())
	if err != nil {
		log.Fatalf("SHADOW_FATAL|wireguard|%v", err)
	}
	defer dev.Close()
	fmt.Println("SHADOW_READY|vpn")

	<-ctx.Done()
}

// runAuthorizedHashChecks is deliberately a short-lived diagnostic mode. The
// VK cookie is read once, removed from the process environment immediately and
// never printed. Output contains only the input hash and a fixed safe status.
func runAuthorizedHashChecks(links []string, rawAuthMode string) {
	cookieHeader := strings.TrimSpace(os.Getenv("SHADOW_VK_COOKIE_HEADER"))
	apiToken := strings.TrimSpace(os.Getenv("SHADOW_VK_API_TOKEN"))
	apiExpiry := parseAPIExpiry(os.Getenv("SHADOW_VK_API_EXPIRES_AT"))
	_ = os.Unsetenv("SHADOW_VK_COOKIE_HEADER")
	_ = os.Unsetenv("SHADOW_VK_API_TOKEN")
	_ = os.Unsetenv("SHADOW_VK_API_EXPIRES_AT")

	authMode := strings.ToLower(strings.TrimSpace(rawAuthMode))
	if authMode == "account" {
		authMode = "authorized"
	}
	for i, link := range links {
		order := i + 1
		fmt.Printf("HASH_CHECK_START|%d|%s\n", order, sanitizeHashCheckField(link))

		if authMode != "authorized" {
			emitAuthorizedHashCheck(order, link, "error", "Для проверки выберите вход через аккаунт VK")
			continue
		}
		if cookieHeader != "" && apiToken != "" {
			emitAuthorizedHashCheck(order, link, "auth_required", "Сохранены несовместимые данные входа VK. Войдите повторно")
			continue
		}
		if cookieHeader == "" && apiToken == "" {
			emitAuthorizedHashCheck(order, link, "auth_required", "Сначала войдите в VK")
			continue
		}
		if apiToken != "" && apiExpiry > 0 && apiExpiry <= time.Now().Add(30*time.Second).Unix() {
			emitAuthorizedHashCheck(order, link, "auth_required", "Сессия VK завершена. Войдите в VK повторно")
			continue
		}

		var (
			creds *proxy.TURNCreds
			err   error
		)
		if apiToken != "" {
			creds, err = proxy.GetVKCredsViaAPIToken(context.Background(), link, apiToken)
		} else {
			creds, err = proxy.GetVKCredsViaCookies(link, cookieHeader)
		}
		if err != nil {
			status, message := classifyAuthorizedHashCheckError(err)
			emitAuthorizedHashCheck(order, link, status, message)
			continue
		}
		if creds == nil || (strings.TrimSpace(creds.Address) == "" && len(creds.Addresses) == 0) {
			emitAuthorizedHashCheck(order, link, "error", "VK вернул неполные данные TURN")
			continue
		}
		emitAuthorizedHashCheck(order, link, "ok", "TURN доступен через аккаунт VK")
	}
}

func parseAPIExpiry(raw string) int64 {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return 0
	}
	var expiry int64
	if _, err := fmt.Sscan(raw, &expiry); err != nil || expiry < 0 {
		return 1
	}
	return expiry
}

func classifyAuthorizedHashCheckError(err error) (string, string) {
	if errors.Is(err, proxy.ErrCookieRejected) || strings.Contains(strings.ToLower(err.Error()), "re-login required") {
		return "auth_required", "Сессия VK завершена. Войдите в VK повторно"
	}
	var unavailable *proxy.CallUnavailableError
	if errors.As(err, &unavailable) {
		return "dead", "Звонок закрыт или хеш недействителен"
	}
	lower := strings.ToLower(err.Error())
	if strings.Contains(lower, "call not found") || strings.Contains(lower, "invalid join link") {
		return "dead", "Звонок закрыт или хеш недействителен"
	}
	if strings.Contains(lower, "timeout") || strings.Contains(lower, "deadline exceeded") ||
		strings.Contains(lower, "no such host") || strings.Contains(lower, "network") ||
		strings.Contains(lower, "connection refused") {
		return "network", "Не достучались по сети/DNS"
	}
	return "error", "Не удалось получить TURN через аккаунт VK"
}

func emitAuthorizedHashCheck(order int, link, status, message string) {
	fmt.Printf("HASH_CHECK|%d|%s|%s|%s\n",
		order,
		sanitizeHashCheckField(link),
		sanitizeHashCheckField(status),
		sanitizeHashCheckField(message),
	)
}

func sanitizeHashCheckField(value string) string {
	value = strings.NewReplacer("|", " ", "\r", " ", "\n", " ").Replace(strings.TrimSpace(value))
	if len(value) > 512 {
		return value[:512]
	}
	return value
}

func emitVKAuthError(err error) bool {
	if strings.Contains(strings.ToLower(err.Error()), "сессия vk сервера устарела") {
		fmt.Println("SERVER_VK_SESSION_EXPIRED")
		return true
	}
	var authRequired *proxy.VKAuthRequiredError
	if errors.As(err, &authRequired) {
		fmt.Printf("VK_AUTH_REQUIRED|%s\n", strings.TrimSpace(authRequired.LinkID))
		return true
	}
	if errors.Is(err, proxy.ErrCookieRejected) || strings.Contains(strings.ToLower(err.Error()), "re-login required") {
		fmt.Println("VK_COOKIE_REJECTED|expired")
		return true
	}
	return false
}

// The Android UI starts these modes as short-lived child processes. Keeping
// them in the same executable makes Android and iOS use the exact same tested
// speed-test implementation instead of maintaining a second estimator.
func runSpeedtestServers(query string) {
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	var (
		servers []sharedspeedtest.ServerInfo
		err     error
	)
	if query == "" {
		servers, err = sharedspeedtest.Servers(ctx)
	} else {
		servers, err = sharedspeedtest.FindServers(ctx, query)
	}
	if err != nil {
		emitSpeedtest("SPEEDTEST_SERVERS", map[string]any{"error": err.Error()})
		return
	}
	emitSpeedtest("SPEEDTEST_SERVERS", map[string]any{"servers": servers})
}

func runSpeedtest(raw string) {
	var cfg sharedspeedtest.Config
	if err := json.Unmarshal([]byte(raw), &cfg); err != nil {
		emitSpeedtest("SPEEDTEST", map[string]any{"state": "error", "error": fmt.Sprintf("invalid config: %v", err)})
		return
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	if err := sharedspeedtest.Start(cfg); err != nil {
		emitSpeedtest("SPEEDTEST", map[string]any{"state": "error", "error": err.Error()})
		return
	}

	ticker := time.NewTicker(250 * time.Millisecond)
	defer ticker.Stop()
	last := ""
	for {
		select {
		case <-ctx.Done():
			sharedspeedtest.Cancel()
			return
		case <-ticker.C:
			snap := sharedspeedtest.Snapshot()
			if snap.State == "error" && shouldUseCloudflareFallback(snap.Err) {
				runCloudflareSpeedtest(ctx, cfg)
				return
			}
			payload, _ := json.Marshal(snap)
			encoded := string(payload)
			if encoded != last {
				fmt.Printf("SPEEDTEST|%s\n", encoded)
				last = encoded
			}
			if snap.State == "done" || snap.State == "error" {
				return
			}
		}
	}
}

func shouldUseCloudflareFallback(problem string) bool {
	problem = strings.ToLower(problem)
	return strings.Contains(problem, "speedtest.net") ||
		strings.Contains(problem, "fetch user info") ||
		strings.Contains(problem, "fetch server list") ||
		strings.Contains(problem, "no server available")
}

// runCloudflareSpeedtest is the compatibility path for exits from which Ookla
// itself is unreachable. It still performs a timed multi-flow measurement; it
// is not the former Android one-megabyte sample. The result uses the same wire
// shape as pkg/speedtest so the UI cannot fabricate or reinterpret fields.
func runCloudflareSpeedtest(ctx context.Context, cfg sharedspeedtest.Config) {
	threads := clamp(cfg.Threads, 1, 32)
	seconds := clamp(cfg.DurationSec, 5, 120)
	direction := cfg.Direction
	if direction == "" {
		direction = "both"
	}
	progress := sharedspeedtest.Progress{
		State:     "running",
		Stage:     "ping",
		ServerStr: "Cloudflare Speed Test · резерв",
		ServerURL: "https://speed.cloudflare.com",
		Threads:   threads,
		Requested: seconds,
		Direction: direction,
		Mode:      "compatibility · fixed measurement window",
		Engine:    "Shadow Link Cloudflare fallback/1",
		Estimator: "confirmed bytes / elapsed time",
	}
	emitSpeedtest("SPEEDTEST", progress)

	transport := &http.Transport{
		Proxy:               http.ProxyFromEnvironment,
		ForceAttemptHTTP2:   false,
		TLSNextProto:        map[string]func(string, *tls.Conn) http.RoundTripper{},
		MaxIdleConns:        threads * 2,
		MaxIdleConnsPerHost: threads * 2,
		MaxConnsPerHost:     threads,
		IdleConnTimeout:     30 * time.Second,
		TLSHandshakeTimeout: 15 * time.Second,
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport}
	if ping, err := cloudflarePing(ctx, client); err == nil {
		progress.PingMs = ping
	}

	duration := time.Duration(seconds) * time.Second
	if direction == "download" || direction == "both" {
		progress.Stage = "download"
		emitSpeedtest("SPEEDTEST", progress)
		phase, err := cloudflarePhase(ctx, client, threads, duration, false)
		if err != nil {
			progress.State, progress.Err = "error", err.Error()
			emitSpeedtest("SPEEDTEST", progress)
			return
		}
		progress.Down = phase
	}
	if direction == "upload" || direction == "both" {
		progress.Stage = "upload"
		emitSpeedtest("SPEEDTEST", progress)
		phase, err := cloudflarePhase(ctx, client, threads, duration, true)
		if err != nil {
			progress.State, progress.Err = "error", err.Error()
			emitSpeedtest("SPEEDTEST", progress)
			return
		}
		progress.Up = phase
	}
	progress.State = "done"
	emitSpeedtest("SPEEDTEST", progress)
}

func cloudflarePing(ctx context.Context, client *http.Client) (float64, error) {
	var total time.Duration
	var successful int
	for i := 0; i < 3; i++ {
		started := time.Now()
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, "https://speed.cloudflare.com/__down?bytes=0", nil)
		resp, err := client.Do(req)
		if err != nil {
			continue
		}
		_, _ = io.Copy(io.Discard, resp.Body)
		_ = resp.Body.Close()
		if resp.StatusCode/100 == 2 {
			total += time.Since(started)
			successful++
		}
	}
	if successful == 0 {
		return 0, fmt.Errorf("Cloudflare speed test is unavailable")
	}
	return float64(total.Microseconds()) / 1000 / float64(successful), nil
}

func cloudflarePhase(ctx context.Context, client *http.Client, threads int, duration time.Duration, upload bool) (*sharedspeedtest.Phase, error) {
	phaseCtx, cancel := context.WithTimeout(ctx, duration)
	defer cancel()
	started := time.Now()
	var confirmed atomic.Int64
	var successes atomic.Int64
	var wg sync.WaitGroup
	uploadBlock := bytes.Repeat([]byte{0x5a}, 1024*1024)
	for i := 0; i < threads; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for phaseCtx.Err() == nil {
				var req *http.Request
				if upload {
					req, _ = http.NewRequestWithContext(phaseCtx, http.MethodPost, "https://speed.cloudflare.com/__up", bytes.NewReader(uploadBlock))
					req.Header.Set("Content-Type", "application/octet-stream")
				} else {
					req, _ = http.NewRequestWithContext(phaseCtx, http.MethodGet, "https://speed.cloudflare.com/__down?bytes=4000000", nil)
				}
				resp, err := client.Do(req)
				if err != nil {
					continue
				}
				read, readErr := io.Copy(io.Discard, resp.Body)
				_ = resp.Body.Close()
				if readErr == nil && resp.StatusCode/100 == 2 {
					if upload {
						confirmed.Add(int64(len(uploadBlock)))
					} else {
						confirmed.Add(read)
					}
					successes.Add(1)
				}
			}
		}()
	}
	wg.Wait()
	elapsed := time.Since(started).Seconds()
	count := confirmed.Load()
	if successes.Load() == 0 || count == 0 {
		return nil, fmt.Errorf("Cloudflare %s measurement returned no data", map[bool]string{true: "upload", false: "download"}[upload])
	}
	rate := float64(count) * 8 / elapsed / 1_000_000
	return &sharedspeedtest.Phase{
		LibraryMbps:    rate,
		RawMbps:        rate,
		Bytes:          count,
		ActualSec:      elapsed,
		WindowSec:      elapsed,
		WindowBytes:    count,
		ImpliedSec:     elapsed,
		Consistent:     true,
		ConnsUsed:      threads,
		ConfirmedKnown: upload,
		ConfirmedRatio: 1,
	}, nil
}

func emitSpeedtest(prefix string, value any) {
	payload, _ := json.Marshal(value)
	fmt.Printf("%s|%s\n", prefix, payload)
}

func attachWireGuard(tunFile *os.File, p *proxy.Proxy, uapi string) (*device.Device, error) {
	// Android's VpnService already owns and configures the interface. The
	// regular Linux constructor opens a netlink monitor and changes MTU, both
	// of which are denied by Android SELinux. Use wireguard-go's fd-only path
	// and duplicate the descriptor so the Java bridge and WireGuard device
	// have independent close lifetimes.
	dupFD, err := unix.Dup(int(tunFile.Fd()))
	if err != nil {
		return nil, fmt.Errorf("duplicate TUN fd: %w", err)
	}
	tunDev, _, err := createUnmonitoredTUNFromFD(dupFD, tunFile)
	if err != nil {
		_ = unix.Close(dupFD)
		return nil, fmt.Errorf("open TUN: %w", err)
	}
	dev := device.NewDevice(tunDev, turnbind.NewTURNBind(p), device.NewLogger(device.LogLevelError, "(shadow-core) "))
	if err := dev.IpcSet(uapi); err != nil {
		dev.Close()
		return nil, fmt.Errorf("apply WireGuard config: %w", err)
	}
	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, fmt.Errorf("bring WireGuard up: %w", err)
	}
	return dev, nil
}

func readCommands(ctx context.Context, cancel context.CancelFunc, p *proxy.Proxy) {
	s := bufio.NewScanner(os.Stdin)
	for s.Scan() {
		line := strings.TrimSpace(s.Text())
		switch {
		case strings.HasPrefix(line, "UI_STATS|"):
			liveUI.Store(line == "UI_STATS|live")
		case strings.HasPrefix(line, "DETAIL_LOGS|"):
			proxy.SetDetailedDiagnostics(line == "DETAIL_LOGS|on")
		case line == "STOP":
			cancel()
			return
		case line == "PAUSE":
			p.Pause()
		case line == "RESUME":
			p.Resume()
		case line == "SCREEN_OFF":
			// Android may keep forwarding traffic with the display off.  Do
			// not treat this lifecycle hint as loss of the physical network:
			// cancelling every TURN session here made Samsung disconnect on
			// every lock.  The proxy's normal keepalives remain authoritative.
		case line == "SCREEN_ON":
			// Probe the existing sessions after a possible process freeze.  A
			// dead session is replaced by the proxy's health machinery; healthy
			// sessions and the VPN stay untouched.
			p.WakeHealthCheck()
		case line == "PATH_CHANGED":
			// Android's ConnectivityManager has reported a stable physical
			// handover.  Keep the TUN and this process alive: rotate the group
			// and restart only the TURN sessions that belong to the old path,
			// exactly like the iOS NWPathMonitor bridge does.
			p.OnPathChange()
			p.OnPathUp()
		case line == "NETWORK_RESUME":
			// A real no-network interval cancels the sessions with PAUSE.  On
			// return, mark the old credentials/path first, then bring up fresh
			// sessions without replacing the process or the Android VPN.
			p.OnPathChange()
			p.OnPathUp()
			p.Resume()
		case line == "DIAG":
			emitDiagnostics(p)
		case strings.HasPrefix(line, "CAPTCHA_RESULT|"):
			answer := strings.TrimPrefix(line, "CAPTCHA_RESULT|")
			if !strings.HasPrefix(answer, "error:") {
				p.SolveCaptcha(answer)
			}
		}
		select {
		case <-ctx.Done():
			return
		default:
		}
	}
}

func emitDiagnostics(p *proxy.Proxy) {
	run := time.Now().UnixMilli()
	emit := func(event map[string]any) {
		event["run"] = run
		payload, _ := json.Marshal(event)
		fmt.Printf("DIAG|%s\n", payload)
	}
	emit(map[string]any{"ev": "start", "trigger": "manual", "mode": "shadow"})
	stats := p.GetStats()
	active := stats.ActiveConns
	if active > 0 {
		emit(map[string]any{"ev": "step", "step": "transport", "title": "Транспорт Shadow Link", "state": "ok", "text": fmt.Sprintf("активных потоков: %d", active)})
	} else {
		emit(map[string]any{"ev": "step", "step": "transport", "title": "Транспорт Shadow Link", "state": "fail", "text": "нет активных потоков"})
	}
	total := stats.TxBytes + stats.RxBytes
	trafficState := "warn"
	trafficText := "туннель активен, данных пока нет"
	if total > 0 {
		trafficState = "ok"
		trafficText = fmt.Sprintf("передано %.2f МБ", float64(total)/(1024*1024))
	}
	emit(map[string]any{"ev": "step", "step": "traffic", "title": "Передача данных", "state": trafficState, "text": trafficText})
	severity, code, title, text := "ok", "connected", "VPN работает", "Общее ядро iOS/Android поддерживает активное соединение."
	if active == 0 {
		severity, code, title, text = "error", "no_workers", "Нет активного транспорта", "Переподключите VPN и повторите проверку."
	}
	emit(map[string]any{"ev": "verdict", "sev": severity, "code": code, "title": title, "text": text, "facts": map[string]string{"mode": "Shadow Link", "workers": fmt.Sprint(active)}})
	emit(map[string]any{"ev": "end"})
}

var liveUI atomic.Bool

func publishStats(ctx context.Context, p *proxy.Proxy) {
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	lastCaptcha := ""
	var schedule statsSchedule
	for {
		select {
		case <-ctx.Done():
			return
		case now := <-ticker.C:
			active, rtt, captcha := p.HealthSample()
			if captcha != "" && captcha != lastCaptcha {
				fmt.Printf("CAPTCHA_SOLVE|selected|%s|\n", captcha)
			}
			lastCaptcha = captcha
			if !schedule.due(now, liveUI.Load(), active, rtt) {
				continue
			}
			stats := p.GetStats()
			payload, _ := json.Marshal(map[string]any{
				"active":            stats.ActiveConns,
				"total":             stats.TotalConns,
				"tx":                stats.TxBytes,
				"rx":                stats.RxBytes,
				"turn_rtt_ms":       stats.TurnRTTms,
				"dtls_handshake_ms": stats.DTLSHandshakeMs,
				"reconnects":        stats.Reconnects,
				"pool_filled":       stats.CredPoolFilled,
				"pool_with_creds":   stats.CredPoolWithCreds,
				"pool_size":         stats.CredPoolSize,
				"pool_relays":       stats.CredPoolDistinctRelays,
				"quota_refusals":    stats.CredPoolQuotaRefusals,
				"mint_paused_sec":   stats.CredPoolMintPausedSec,
				"uptime_sec":        stats.TunnelUptimeSec,
			})
			fmt.Printf("SHADOW_STATS|%s\n", payload)
			trafficMB := float64(stats.TxBytes+stats.RxBytes) / (1024 * 1024)
			downMB := float64(stats.RxBytes) / (1024 * 1024)
			upMB := float64(stats.TxBytes) / (1024 * 1024)
			fmt.Printf("[СТАТИСТИКА] Активных: %d | Трафик: %.2f МБ | ↓ %.2f МБ | ↑ %.2f МБ\n",
				stats.ActiveConns, trafficMB, downMB, upMB)
		}
	}
}

func receiveTunFD(path string) (*os.File, error) {
	addr, err := net.ResolveUnixAddr("unix", path)
	if err != nil {
		return nil, err
	}
	ln, err := net.ListenUnix("unix", addr)
	if err != nil {
		return nil, err
	}
	defer ln.Close()
	conn, err := ln.AcceptUnix()
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	buf := make([]byte, 4)
	oob := make([]byte, unix.CmsgSpace(4))
	_, oobn, _, _, err := conn.ReadMsgUnix(buf, oob)
	if err != nil {
		return nil, err
	}
	msgs, err := unix.ParseSocketControlMessage(oob[:oobn])
	if err != nil || len(msgs) == 0 {
		return nil, errors.New("TUN descriptor control message missing")
	}
	fds, err := unix.ParseUnixRights(&msgs[0])
	if err != nil || len(fds) == 0 {
		return nil, errors.New("TUN descriptor missing")
	}
	return os.NewFile(uintptr(fds[0]), "android-tun"), nil
}

func splitNonEmpty(raw string) []string {
	parts := strings.FieldsFunc(raw, func(r rune) bool { return r == ',' || r == '\n' || r == '\r' })
	out := make([]string, 0, len(parts))
	for _, part := range parts {
		if v := strings.TrimSpace(part); v != "" {
			out = append(out, v)
		}
	}
	return out
}

func clamp(v, min, max int) int {
	if v < min {
		return min
	}
	if v > max {
		return max
	}
	return v
}
