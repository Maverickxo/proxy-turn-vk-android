// Package provision is the iOS wizard's bounded SSH transport. It never logs
// requests, remote output or authentication material. The VPS job is detached
// from SSH; cancelling the app's request cannot interrupt package installation.
package provision

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	_ "embed"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/scrypt"
	"golang.org/x/crypto/ssh"
)

//go:embed server.py
var installerSource string

//go:embed server_release.py
var releaseSource string

//go:embed release/wdtt-linux-amd64.gz
var serverBundle []byte

//go:embed release/wdtt-source.tar.gz
var serverSource []byte

//go:embed shadowlink_snapshot.py
var snapshotSource []byte

var installer = "import sys,types\n_sl_release=types.ModuleType('server_release')\nexec(" + strconv.Quote(releaseSource) + ",_sl_release.__dict__)\nsys.modules['server_release']=_sl_release\n" + installerSource

const MaxRequest = 96 * 1024
const maxOutput = 64 * 1024
const maxProtectedSnapshotBytes = 128*1024*1024 + 1024

var snapshotMagic = []byte("SLSNAP01")

type Request struct {
	Action      string            `json:"action"`
	Host        string            `json:"host"`
	Endpoint    string            `json:"endpoint"`
	Port        int               `json:"port"`
	User        string            `json:"user"`
	Password    string            `json:"password"`
	PrivateKey  string            `json:"private_key"`
	Passphrase  string            `json:"passphrase"`
	Fingerprint string            `json:"fingerprint"`
	Name        string            `json:"name"`
	Hashes      []string          `json:"hashes"`
	Guest       *GuestRequest     `json:"guest,omitempty"`
	Migration   *MigrationRequest `json:"migration,omitempty"`
	// SnapshotPath always names one file directly inside this app process's
	// temporary directory. SnapshotPassword is one-operation input and is never
	// sent over SSH, persisted or included in diagnostics.
	SnapshotPath     string `json:"snapshot_path,omitempty"`
	SnapshotPassword string `json:"snapshot_password,omitempty"`
}

// MigrationRequest is deliberately part of one in-memory request only.  In
// particular DuckDNSToken is never written to Keychain, UserDefaults, the VPS
// or diagnostics.
type MigrationRequest struct {
	Host         string `json:"host"`
	Endpoint     string `json:"endpoint"`
	Port         int    `json:"port"`
	Password     string `json:"password"`
	PrivateKey   string `json:"private_key"`
	Passphrase   string `json:"passphrase"`
	Fingerprint  string `json:"fingerprint"`
	DuckDNSToken string `json:"duckdns_token,omitempty"`
	MoveDomain   bool   `json:"move_domain,omitempty"`
}

// No arbitrary panel path, password or shell command can cross this boundary.
type GuestRequest struct {
	VKSource          string   `json:"vkSource,omitempty"`
	WorkspaceCallLink string   `json:"workspaceCallLink,omitempty"`
	CatalogOffset     int      `json:"catalogOffset,omitempty"`
	Operation         string   `json:"operation"`
	ID                string   `json:"id"`
	Label             string   `json:"label"`
	MaxDevices        int      `json:"max_devices"`
	ExpiresAt         int64    `json:"expires_at"`
	Hashes            []string `json:"hashes"`
	TrafficLimitBytes *int64   `json:"traffic_limit_bytes,omitempty"`
	ResumeAccess      bool     `json:"resume_access,omitempty"`
	DownloadMbps      *float64 `json:"download_mbps,omitempty"`
	UploadMbps        *float64 `json:"upload_mbps,omitempty"`
	DeviceID          string   `json:"device_id,omitempty"`
	MutationID        string   `json:"mutation_id,omitempty"`
}

func (g *GuestRequest) valid() bool {
	if g == nil {
		return false
	}
	if g.Operation != "create" && (g.VKSource != "" || g.WorkspaceCallLink != "" || len(g.Hashes) != 0) {
		return false
	}
	if g.Operation == "catalog" {
		return g.CatalogOffset >= 0 && g.CatalogOffset <= 1000000 && g.ID == ""
	}
	if g.Operation == "list" {
		return true
	}
	if !regexp.MustCompile(`^[a-fA-F0-9-]{36}$`).MatchString(g.ID) {
		return false
	}
	switch g.Operation {
	case "export", "revoke":
		return true
	case "pause", "resume":
		return g.DeviceID == "" && g.MutationID == "" && !g.ResumeAccess
	case "disconnect":
		return regexp.MustCompile(`^[a-fA-F0-9-]{36}$`).MatchString(g.MutationID) && g.DeviceID == "" && !g.ResumeAccess
	case "reset":
		return regexp.MustCompile(`^[a-fA-F0-9-]{36}$`).MatchString(g.MutationID)
	case "detach":
		return regexp.MustCompile(`^[a-fA-F0-9-]{36}$`).MatchString(g.MutationID) &&
			len(g.DeviceID) > 0 && len(g.DeviceID) <= 256 && !strings.ContainsAny(g.DeviceID, "\x00\r\n")
	case "delete":
		return regexp.MustCompile(`^[a-fA-F0-9-]{36}$`).MatchString(g.MutationID) && g.DeviceID == ""
	case "settings":
		return g.TrafficLimitBytes != nil && *g.TrafficLimitBytes >= 0 && *g.TrafficLimitBytes <= 100000*1024*1024*1024 &&
			g.MaxDevices >= 1 && g.MaxDevices <= 20 && g.ExpiresAt >= 0 && g.ExpiresAt <= 4102444800 &&
			validGuestSpeed(g.DownloadMbps, false) && validGuestSpeed(g.UploadMbps, false)
	case "quota":
		return g.TrafficLimitBytes != nil && *g.TrafficLimitBytes >= 0 && *g.TrafficLimitBytes <= 100000*1024*1024*1024
	case "create":
		if !validGuestSpeed(g.DownloadMbps, true) || !validGuestSpeed(g.UploadMbps, true) || g.ExpiresAt > 4102444800 {
			return false
		}
		if g.TrafficLimitBytes != nil && (*g.TrafficLimitBytes < 0 || *g.TrafficLimitBytes > 100000*1024*1024*1024) {
			return false
		}
		if strings.TrimSpace(g.Label) == "" || len([]rune(g.Label)) > 60 || strings.ContainsAny(g.Label, "\x00\r\n") || g.MaxDevices < 1 || g.MaxDevices > 20 || g.ExpiresAt < 0 || len(g.Hashes) > 10 {
			return false
		}
		if g.VKSource != "workspace" && g.WorkspaceCallLink != "" {
			return false
		}
		switch g.VKSource {
		case "": // Legacy client, inferred from hashes.
		case "personal", "server", "workspace":
			if len(g.Hashes) != 0 || (g.WorkspaceCallLink != "" && !workspacePattern.MatchString(g.WorkspaceCallLink)) {
				return false
			}
		case "provided", "catalog":
			if len(g.Hashes) == 0 {
				return false
			}
		default:
			return false
		}
		seen := map[string]bool{}
		for _, h := range g.Hashes {
			if !hashPattern.MatchString(h) || seen[h] {
				return false
			}
			seen[h] = true
		}
		return true
	default:
		return false
	}
}

func validGuestSpeed(value *float64, optional bool) bool {
	if value == nil {
		return optional
	}
	return *value >= 0 && *value <= 10000
}

type Response struct {
	OK    bool            `json:"ok"`
	Error string          `json:"error,omitempty"`
	Data  json.RawMessage `json:"data,omitempty"`
}

// Progress is deliberately small and non-sensitive. It contains only the
// current bounded stage of a VPS migration; no host credentials, hashes or
// remote output ever cross this callback.
type Progress struct {
	Stage     string `json:"stage"`
	Title     string `json:"title"`
	Completed int    `json:"completed"`
	Total     int    `json:"total"`
}

type progressContextKey struct{}

func reportProgress(ctx context.Context, stage, title string, completed, total int) {
	if callback, ok := ctx.Value(progressContextKey{}).(func(Progress)); ok && callback != nil {
		callback(Progress{Stage: stage, Title: title, Completed: completed, Total: total})
	}
}

func failure(code string) Response { return Response{Error: code} }
func success(value any) Response {
	b, err := json.Marshal(value)
	if err != nil {
		return failure("invalid_response")
	}
	return Response{OK: true, Data: b}
}

var workspacePattern = regexp.MustCompile("^https://calls[.]myteam[.]mail[.]ru/join/[A-Za-z0-9_-]{1,256}$")
var hashPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{8,512}$`)

func (r Request) validate() bool {
	if r.Action == "migration_fingerprint" {
		return r.Migration != nil && validPublicIPv4(r.Migration.Host) &&
			r.Migration.Port >= 1 && r.Migration.Port <= 65535 &&
			validEndpoint(r.Migration.Endpoint)
	}
	ip, err := netip.ParseAddr(r.Host)
	if err != nil || !ip.Is4() || !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
		return false
	}
	if r.Port < 1 || r.Port > 65535 || r.User != "root" || len([]rune(r.Name)) > 80 || strings.ContainsAny(r.Name, "\x00\r\n") {
		return false
	}
	if !validEndpoint(r.Endpoint) {
		return false
	}
	switch r.Action {
	case "fingerprint", "check", "start", "update", "status", "profile":
	case "snapshot_export":
		if !validSnapshotPath(r.SnapshotPath, false) || !validSnapshotPassword(r.SnapshotPassword) {
			return false
		}
	case "snapshot_restore":
		if !validMigration(r.Migration) || !validSnapshotPath(r.SnapshotPath, true) ||
			!validSnapshotPassword(r.SnapshotPassword) {
			return false
		}
	case "migrate":
		if !validMigration(r.Migration) {
			return false
		}
	case "guests":
		if !r.Guest.valid() {
			return false
		}
	case "finish":
		if len(r.Hashes) < 1 || len(r.Hashes) > 4 {
			return false
		}
		seen := map[string]bool{}
		for _, h := range r.Hashes {
			if !hashPattern.MatchString(h) || seen[h] {
				return false
			}
			seen[h] = true
		}
	default:
		return false
	}
	return r.Action == "fingerprint" || r.Action == "snapshot_restore" || (strings.HasPrefix(r.Fingerprint, "SHA256:") &&
		((r.Password != "" && r.PrivateKey == "") || (r.PrivateKey != "" && r.Password == "")))
}

func validPublicIPv4(value string) bool {
	ip, err := netip.ParseAddr(strings.TrimSpace(value))
	return err == nil && ip.Is4() && ip.IsGlobalUnicast() && !ip.IsPrivate() &&
		!ip.IsLoopback() && !ip.IsLinkLocalUnicast()
}

func validMigration(value *MigrationRequest) bool {
	if value == nil || !validPublicIPv4(value.Host) || value.Port < 1 || value.Port > 65535 ||
		!validEndpoint(value.Endpoint) || !strings.HasPrefix(value.Fingerprint, "SHA256:") ||
		!((value.Password != "" && value.PrivateKey == "") || (value.PrivateKey != "" && value.Password == "")) {
		return false
	}
	domain := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(value.Endpoint)), ".")
	isDuckDNS := strings.HasSuffix(domain, ".duckdns.org") && len(strings.TrimSuffix(domain, ".duckdns.org")) > 0
	if !isDuckDNS {
		return value.DuckDNSToken == ""
	}
	if len(value.DuckDNSToken) < 20 || len(value.DuckDNSToken) > 128 {
		return false
	}
	for _, char := range value.DuckDNSToken {
		if !(char >= 'a' && char <= 'z') && !(char >= 'A' && char <= 'Z') && !(char >= '0' && char <= '9') && char != '-' {
			return false
		}
	}
	return true
}

func validSnapshotPassword(value string) bool {
	return len([]rune(value)) >= 8 && len([]byte(value)) <= 256 && !strings.ContainsRune(value, '\x00')
}

func validSnapshotPath(value string, mustExist bool) bool {
	if value == "" || filepath.Ext(value) != ".slsnapshot" || filepath.Clean(value) != value {
		return false
	}
	temporary, err := filepath.Abs(os.TempDir())
	if err != nil {
		return false
	}
	parent, err := filepath.Abs(filepath.Dir(value))
	if err != nil || parent != temporary || strings.Contains(filepath.Base(value), string(filepath.Separator)) {
		return false
	}
	info, err := os.Lstat(value)
	if mustExist {
		return err == nil && info.Mode().IsRegular() && info.Mode()&os.ModeSymlink == 0 && info.Size() > 0 && info.Size() <= maxProtectedSnapshotBytes
	}
	return os.IsNotExist(err)
}

func validEndpoint(value string) bool {
	value = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(value)), ".")
	if ip, err := netip.ParseAddr(value); err == nil {
		return ip.Is4() && ip.IsGlobalUnicast() && !ip.IsPrivate() && !ip.IsLoopback() && !ip.IsLinkLocalUnicast()
	}
	if len(value) < 3 || len(value) > 253 || !strings.Contains(value, ".") {
		return false
	}
	for _, label := range strings.Split(value, ".") {
		if len(label) < 1 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, char := range label {
			if !(char >= 'a' && char <= 'z') && !(char >= '0' && char <= '9') && char != '-' {
				return false
			}
		}
	}
	return true
}

// RunJSON accepts only the wizard's operations, never an arbitrary shell command.
func RunJSON(ctx context.Context, raw []byte) Response {
	return RunJSONWithProgress(ctx, raw, nil)
}

func RunJSONWithProgress(ctx context.Context, raw []byte, callback func(Progress)) Response {
	if callback != nil {
		ctx = context.WithValue(ctx, progressContextKey{}, callback)
	}
	if len(raw) > MaxRequest {
		return failure("invalid_request")
	}
	var r Request
	if json.Unmarshal(raw, &r) != nil || !r.validate() {
		return failure("invalid_request")
	}
	if r.Action == "migration_fingerprint" || r.Action == "migrate" || r.Action == "snapshot_restore" {
		return runMigration(ctx, r, (&net.Dialer{Timeout: 20 * time.Second}).DialContext)
	}
	return run(ctx, r, (&net.Dialer{Timeout: 20 * time.Second}).DialContext)
}

type dialFunc func(context.Context, string, string) (net.Conn, error)

func run(parent context.Context, r Request, dial dialFunc) Response {
	timeout := 60 * time.Second
	if r.Action == "start" || r.Action == "update" {
		timeout = 5 * time.Minute // bounded offline-bundle upload on mobile links
	}
	ctx, cancel := context.WithTimeout(parent, timeout)
	defer cancel()
	var observed string
	var mismatch bool
	cfg := &ssh.ClientConfig{User: r.User, Timeout: 20 * time.Second,
		// Stable preference for both discovery and authentication. Align with
		// the ED25519 fingerprint normally shown by VPS/OpenSSH consoles.
		HostKeyAlgorithms: []string{ssh.KeyAlgoED25519, ssh.KeyAlgoECDSA256, ssh.KeyAlgoECDSA384,
			ssh.KeyAlgoECDSA521, ssh.KeyAlgoRSASHA512, ssh.KeyAlgoRSASHA256},
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			observed = ssh.FingerprintSHA256(key)
			if r.Action == "fingerprint" {
				return errors.New("fingerprint only; stop before authentication")
			}
			if observed != r.Fingerprint {
				mismatch = true
				return errors.New("host key mismatch")
			}
			return nil
		}}
	if r.Action != "fingerprint" {
		if r.PrivateKey != "" {
			var key ssh.Signer
			var err error
			if r.Passphrase == "" {
				key, err = ssh.ParsePrivateKey([]byte(r.PrivateKey))
			} else {
				key, err = ssh.ParsePrivateKeyWithPassphrase([]byte(r.PrivateKey), []byte(r.Passphrase))
			}
			if err != nil {
				return failure("invalid_key")
			}
			cfg.Auth = []ssh.AuthMethod{ssh.PublicKeys(key)}
		} else {
			cfg.Auth = []ssh.AuthMethod{ssh.Password(r.Password)}
		}
	}
	address := net.JoinHostPort(r.Host, strconv.Itoa(r.Port))
	conn, err := dial(ctx, "tcp", address)
	if err != nil {
		return failure("ssh_unreachable")
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	deadline, _ := ctx.Deadline()
	_ = conn.SetDeadline(deadline)
	transport, chans, reqs, err := ssh.NewClientConn(conn, address, cfg)
	if r.Action == "fingerprint" && observed != "" {
		return success(map[string]string{"fingerprint": observed})
	}
	if mismatch {
		return failure("host_key_changed")
	}
	if err != nil {
		if ctx.Err() != nil {
			return failure("cancelled")
		}
		if strings.Contains(err.Error(), "unable to authenticate") {
			return failure("ssh_auth")
		}
		return failure("ssh_handshake")
	}
	client := ssh.NewClient(transport, chans, reqs)
	defer client.Close()
	if r.Action == "snapshot_export" {
		archive, code := createRemoteSnapshot(client)
		if code != "" {
			return failure(code)
		}
		defer clear(archive)
		protected, err := protectSnapshot(archive, r.SnapshotPassword)
		if err != nil {
			return failure("snapshot_encrypt_failed")
		}
		defer clear(protected)
		if err := writeSnapshotExclusive(r.SnapshotPath, protected); err != nil {
			return failure("snapshot_write_failed")
		}
		return success(map[string]any{"size": len(protected), "filename": filepath.Base(r.SnapshotPath)})
	}
	if r.Action == "start" || r.Action == "update" {
		// Check before any remote write, even if the UI already checked earlier.
		if result := execute(client, r, "check"); !result.OK {
			return result
		}
		header, _ := json.Marshal(map[string]any{"source": installer, "host": r.Host, "endpoint": r.Endpoint, "name": r.Name,
			"action": r.Action, "sizes": []int{len(serverBundle), len(serverSource)}})
		payload := io.MultiReader(bytes.NewReader(append(header, '\n')), bytes.NewReader(serverBundle), bytes.NewReader(serverSource))
		return commandStream(client, startCommand, payload)
	}
	return execute(client, r, r.Action)
}

type migrationResult struct {
	Host        string          `json:"host"`
	Endpoint    string          `json:"endpoint"`
	Profile     json.RawMessage `json:"profile"`
	Users       int             `json:"users"`
	Devices     int             `json:"devices"`
	DNS         string          `json:"dns"`
	MovedDomain bool            `json:"movedDomain"`
}

func runMigration(parent context.Context, r Request, dial dialFunc) Response {
	ctx, cancel := context.WithTimeout(parent, 20*time.Minute)
	defer cancel()
	target := r.Migration
	if target == nil {
		return failure("invalid_request")
	}
	if r.Action == "migration_fingerprint" {
		_, observed, code := openMigrationSSH(ctx, target.Host, target.Port, "", "", "", "", true, dial)
		if observed != "" {
			return success(map[string]string{"fingerprint": observed})
		}
		return failure(code)
	}
	reportProgress(ctx, "prepare", "Подготавливаем перенос…", 0, 6)
	var archive []byte
	if r.Action == "snapshot_restore" {
		reportProgress(ctx, "snapshot", "Проверяем снимок…", 1, 6)
		protected, err := os.ReadFile(r.SnapshotPath)
		if err != nil || len(protected) < 1 || len(protected) > maxProtectedSnapshotBytes {
			return failure("snapshot_read_failed")
		}
		archive, err = unprotectSnapshot(protected, r.SnapshotPassword)
		clear(protected)
		if err != nil {
			return failure("snapshot_password_invalid")
		}
		defer clear(archive)
	}

	var source *ssh.Client
	var code string
	if r.Action == "migrate" {
		source, _, code = openMigrationSSH(ctx, r.Host, r.Port, r.Password, r.PrivateKey, r.Passphrase, r.Fingerprint, false, dial)
		if code != "" {
			return failure(code)
		}
		defer source.Close()
		stopSource := context.AfterFunc(ctx, func() { source.Close() })
		defer stopSource()
	}
	reportProgress(ctx, "destination", "Проверяем новый VPS…", 2, 6)
	destination, _, code := openMigrationSSH(ctx, target.Host, target.Port, target.Password, target.PrivateKey, target.Passphrase, target.Fingerprint, false, dial)
	if code != "" {
		return failure("migration_destination_" + code)
	}
	defer destination.Close()
	stopDestination := context.AfterFunc(ctx, func() { destination.Close() })
	defer stopDestination()

	destinationRequest := r
	destinationRequest.Action = "status"
	destinationRequest.Host = target.Host
	destinationRequest.Endpoint = target.Endpoint
	destinationRequest.Port = target.Port
	destinationRequest.Password = target.Password
	destinationRequest.PrivateKey = target.PrivateKey
	destinationRequest.Passphrase = target.Passphrase
	destinationRequest.Fingerprint = target.Fingerprint
	destinationRequest.Migration = nil

	state := execute(destination, destinationRequest, "status")
	// Never overwrite an installation that existed before this operation.  A
	// clean retry after interruption must start with a fresh VPS; the source is
	// deliberately left active so this is recoverable without data loss.
	if state.OK || (state.Error != "no_installation" && state.Error != "remote_failed") {
		return failure("migration_destination_not_clean")
	}
	if checked := execute(destination, destinationRequest, "check"); !checked.OK {
		return failure("migration_destination_" + checked.Error)
	}
	header, _ := json.Marshal(map[string]any{"source": installer, "host": target.Host, "endpoint": target.Endpoint,
		"name": r.Name, "action": "start", "sizes": []int{len(serverBundle), len(serverSource)}})
	payload := io.MultiReader(bytes.NewReader(append(header, '\n')), bytes.NewReader(serverBundle), bytes.NewReader(serverSource))
	started := commandStream(destination, startCommand, payload)
	reportProgress(ctx, "install", "Устанавливаем Shadow Link на новый VPS…", 3, 6)
	if !started.OK {
		return failure("migration_destination_" + started.Error)
	}
	if code := waitDestinationReady(ctx, destination, destinationRequest); code != "" {
		return failure(code)
	}

	if r.Action != "snapshot_restore" {
		reportProgress(ctx, "snapshot_source", "Создаём снимок исходного VPS…", 4, 6)
		archive, code = createRemoteSnapshot(source)
		if code != "" {
			return failure(code)
		}
		if !waitSourceReady(ctx, source, r) {
			clear(archive)
			return failure("migration_source_restart_failed")
		}
	}
	manifest, code := restoreRemoteSnapshot(destination, archive, target.Endpoint)
	reportProgress(ctx, "restore", "Восстанавливаем пользователей и настройки…", 5, 6)
	clear(archive)
	if code != "" {
		return failure(code)
	}
	if code := waitDestinationReady(ctx, destination, destinationRequest); code != "" {
		return failure(code)
	}
	profile := execute(destination, destinationRequest, "profile")
	reportProgress(ctx, "verify", "Проверяем новое подключение…", 6, 6)
	if !profile.OK || len(profile.Data) == 0 {
		return failure("migration_verify_failed")
	}

	dnsStatus := "not_needed"
	if target.DuckDNSToken != "" {
		if !updateDuckDNS(ctx, target.Endpoint, target.Host, target.DuckDNSToken) {
			return failure("duckdns_update_failed")
		}
		dnsStatus = "updated"
	} else if net.ParseIP(target.Endpoint) == nil {
		dnsStatus = "manual"
	}
	return success(migrationResult{Host: target.Host, Endpoint: target.Endpoint, Profile: profile.Data,
		Users: manifest.Users, Devices: manifest.Devices, DNS: dnsStatus, MovedDomain: target.MoveDomain})
}

func protectSnapshot(archive []byte, password string) ([]byte, error) {
	salt := make([]byte, 16)
	if _, err := io.ReadFull(rand.Reader, salt); err != nil {
		return nil, err
	}
	key, err := scrypt.Key([]byte(password), salt, 32768, 8, 1, 32)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	nonce := make([]byte, aead.NonceSize())
	if _, err := io.ReadFull(rand.Reader, nonce); err != nil {
		return nil, err
	}
	header := make([]byte, 0, len(snapshotMagic)+len(salt)+len(nonce))
	header = append(header, snapshotMagic...)
	header = append(header, salt...)
	header = append(header, nonce...)
	return aead.Seal(header, nonce, archive, header), nil
}

func unprotectSnapshot(protected []byte, password string) ([]byte, error) {
	const saltSize = 16
	if len(protected) < len(snapshotMagic)+saltSize+12+16 || !bytes.Equal(protected[:len(snapshotMagic)], snapshotMagic) {
		return nil, errors.New("invalid snapshot header")
	}
	offset := len(snapshotMagic)
	salt := protected[offset : offset+saltSize]
	offset += saltSize
	key, err := scrypt.Key([]byte(password), salt, 32768, 8, 1, 32)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	if len(protected) < offset+aead.NonceSize()+aead.Overhead() {
		return nil, errors.New("truncated snapshot")
	}
	nonce := protected[offset : offset+aead.NonceSize()]
	offset += aead.NonceSize()
	header := protected[:offset]
	plain, err := aead.Open(nil, nonce, protected[offset:], header)
	if err != nil || len(plain) < 1 || len(plain) > 128*1024*1024 {
		clear(plain)
		return nil, errors.New("snapshot authentication failed")
	}
	return plain, nil
}

func writeSnapshotExclusive(path string, value []byte) error {
	file, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	ok := false
	defer func() {
		if file != nil {
			file.Close()
		}
		if !ok {
			os.Remove(path)
		}
	}()
	if _, err = file.Write(value); err != nil {
		return err
	}
	if err = file.Sync(); err != nil {
		return err
	}
	if err = file.Close(); err != nil {
		file = nil
		return err
	}
	file = nil
	ok = true
	return nil
}

func waitSourceReady(ctx context.Context, client *ssh.Client, request Request) bool {
	for attempt := 0; attempt < 15; attempt++ {
		if ctx.Err() != nil {
			return false
		}
		state := execute(client, request, "status")
		if state.OK {
			var value struct {
				Stage string `json:"stage"`
			}
			if json.Unmarshal(state.Data, &value) == nil && (value.Stage == "needs_vk" || value.Stage == "server_ready") {
				return true
			}
		}
		time.Sleep(2 * time.Second)
	}
	return false
}

func openMigrationSSH(ctx context.Context, host string, port int, password, privateKey, passphrase, fingerprint string,
	fingerprintOnly bool, dial dialFunc) (*ssh.Client, string, string) {
	var observed string
	var mismatch bool
	cfg := &ssh.ClientConfig{User: "root", Timeout: 20 * time.Second,
		HostKeyAlgorithms: []string{ssh.KeyAlgoED25519, ssh.KeyAlgoECDSA256, ssh.KeyAlgoECDSA384,
			ssh.KeyAlgoECDSA521, ssh.KeyAlgoRSASHA512, ssh.KeyAlgoRSASHA256},
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			observed = ssh.FingerprintSHA256(key)
			if fingerprintOnly {
				return errors.New("fingerprint only")
			}
			if observed != fingerprint {
				mismatch = true
				return errors.New("host key mismatch")
			}
			return nil
		}}
	if !fingerprintOnly {
		if privateKey != "" {
			var signer ssh.Signer
			var err error
			if passphrase == "" {
				signer, err = ssh.ParsePrivateKey([]byte(privateKey))
			} else {
				signer, err = ssh.ParsePrivateKeyWithPassphrase([]byte(privateKey), []byte(passphrase))
			}
			if err != nil {
				return nil, "", "invalid_key"
			}
			cfg.Auth = []ssh.AuthMethod{ssh.PublicKeys(signer)}
		} else {
			cfg.Auth = []ssh.AuthMethod{ssh.Password(password)}
		}
	}
	address := net.JoinHostPort(host, strconv.Itoa(port))
	conn, err := dial(ctx, "tcp", address)
	if err != nil {
		return nil, "", "ssh_unreachable"
	}
	transport, chans, reqs, err := ssh.NewClientConn(conn, address, cfg)
	if fingerprintOnly && observed != "" {
		conn.Close()
		return nil, observed, ""
	}
	if mismatch {
		conn.Close()
		return nil, observed, "host_key_changed"
	}
	if err != nil {
		conn.Close()
		if strings.Contains(err.Error(), "unable to authenticate") {
			return nil, observed, "ssh_auth"
		}
		return nil, observed, "ssh_handshake"
	}
	return ssh.NewClient(transport, chans, reqs), observed, ""
}

func waitDestinationReady(ctx context.Context, client *ssh.Client, request Request) string {
	transientFailures := 0
	for {
		select {
		case <-ctx.Done():
			return "migration_timeout"
		default:
		}
		state := execute(client, request, "status")
		if !state.OK {
			if transientFailures < 15 && (state.Error == "remote_failed" || state.Error == "service_unhealthy" ||
				state.Error == "management_unavailable" || state.Error == "no_installation") {
				transientFailures++
				time.Sleep(2 * time.Second)
				continue
			}
			return "migration_destination_" + state.Error
		}
		transientFailures = 0
		var value struct {
			Stage  string `json:"stage"`
			Active bool   `json:"job_active"`
			Code   string `json:"error_code"`
		}
		if json.Unmarshal(state.Data, &value) != nil {
			return "migration_verify_failed"
		}
		if value.Code != "" {
			return value.Code
		}
		if value.Stage == "needs_vk" || value.Stage == "server_ready" {
			return ""
		}
		if !value.Active || value.Stage == "failed" || value.Stage == "interrupted" {
			return "migration_destination_failed"
		}
		time.Sleep(4 * time.Second)
	}
}

type snapshotManifest struct {
	Users   int `json:"users"`
	Devices int `json:"devices"`
}

const createSnapshotCommand = `python3 -c '
import os,pathlib,shutil,subprocess,sys,tempfile
root=pathlib.Path(tempfile.mkdtemp(prefix="shadowlink-migrate-"))
stopped=False
try:
 script=root/"snapshot.py"; archive=root/"state.slbackup"
 data=sys.stdin.buffer.read(262145)
 if not data or len(data)>262144: raise SystemExit(2)
 script.write_bytes(data); os.chmod(script,0o700)
 stop=subprocess.run(["systemctl","stop","shadowlink-guest-stats.service","wdtt.service"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=30)
 if stop.returncode: raise SystemExit(3)
 stopped=True
 result=subprocess.run([sys.executable,str(script),"create",str(archive)],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=60)
 if result.returncode: raise SystemExit(4)
 start=subprocess.run(["systemctl","start","wdtt.service","shadowlink-guest-stats.service"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=30)
 if start.returncode: raise SystemExit(5)
 stopped=False
 size=archive.stat().st_size
 if size<1 or size>134217728: raise SystemExit(6)
 sys.stdout.buffer.write((str(size)+"\n").encode())
 with archive.open("rb") as stream: shutil.copyfileobj(stream,sys.stdout.buffer,1024*1024)
finally:
 if stopped: subprocess.run(["systemctl","start","wdtt.service","shadowlink-guest-stats.service"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=30)
 shutil.rmtree(root,ignore_errors=True)
'`

func createRemoteSnapshot(client *ssh.Client) ([]byte, string) {
	out, ok := commandBytes(client, createSnapshotCommand, bytes.NewReader(snapshotSource), 128*1024*1024+64)
	if !ok {
		return nil, "migration_snapshot_failed"
	}
	newline := bytes.IndexByte(out, '\n')
	if newline < 1 || newline > 12 {
		return nil, "migration_snapshot_failed"
	}
	size, err := strconv.Atoi(string(out[:newline]))
	if err != nil || size < 1 || size != len(out)-newline-1 {
		return nil, "migration_snapshot_failed"
	}
	return append([]byte(nil), out[newline+1:]...), ""
}

const restoreSnapshotCommand = `python3 -c '
import json,os,pathlib,shutil,subprocess,sys,tempfile
root=pathlib.Path(tempfile.mkdtemp(prefix="shadowlink-restore-"))
try:
 header=json.loads(sys.stdin.buffer.readline(4096))
 ss=int(header["script_size"]); size=int(header["archive_size"]); endpoint=header["endpoint"]
 if ss<1 or ss>262144 or size<1 or size>134217728: raise SystemExit(2)
 script=root/"snapshot.py"; archive=root/"state.slbackup"
 script.write_bytes(sys.stdin.buffer.read(ss)); archive.write_bytes(sys.stdin.buffer.read(size))
 if script.stat().st_size!=ss or archive.stat().st_size!=size: raise SystemExit(3)
 os.chmod(script,0o700); os.chmod(archive,0o600)
 result=subprocess.run([sys.executable,str(script),"restore",str(archive),"--endpoint",endpoint],stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=120)
 if result.returncode: raise SystemExit(4)
 sys.stdout.buffer.write(result.stdout)
finally:
 shutil.rmtree(root,ignore_errors=True)
'`

func restoreRemoteSnapshot(client *ssh.Client, archive []byte, endpoint string) (snapshotManifest, string) {
	header, _ := json.Marshal(map[string]any{"script_size": len(snapshotSource), "archive_size": len(archive), "endpoint": endpoint})
	payload := io.MultiReader(bytes.NewReader(append(header, '\n')), bytes.NewReader(snapshotSource), bytes.NewReader(archive))
	response := commandStream(client, restoreSnapshotCommand, payload)
	if !response.OK {
		return snapshotManifest{}, "migration_restore_failed"
	}
	var manifest snapshotManifest
	if json.Unmarshal(response.Data, &manifest) != nil || manifest.Users < 1 || manifest.Devices < 0 {
		return snapshotManifest{}, "migration_restore_failed"
	}
	return manifest, ""
}

func commandBytes(client *ssh.Client, cmd string, payload io.Reader, limit int) ([]byte, bool) {
	session, err := client.NewSession()
	if err != nil {
		return nil, false
	}
	defer session.Close()
	var output bytes.Buffer
	session.Stdin = payload
	session.Stdout = &limitedWriter{Writer: &output, Remaining: int64(limit)}
	session.Stderr = io.Discard
	if session.Run(cmd) != nil {
		return nil, false
	}
	return output.Bytes(), output.Len() <= limit
}

type limitedWriter struct {
	Writer    io.Writer
	Remaining int64
}

func (writer *limitedWriter) Write(value []byte) (int, error) {
	if int64(len(value)) > writer.Remaining {
		return 0, errors.New("output limit")
	}
	written, err := writer.Writer.Write(value)
	writer.Remaining -= int64(written)
	return written, err
}

func updateDuckDNS(ctx context.Context, endpoint, ip, token string) bool {
	domain := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(endpoint)), ".duckdns.org")
	if domain == endpoint || domain == "" || strings.Contains(domain, ".") {
		return false
	}
	query := url.Values{"domains": {domain}, "token": {token}, "ip": {ip}, "verbose": {"true"}}
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://www.duckdns.org/update?"+query.Encode(), nil)
	if err != nil {
		return false
	}
	response, err := (&http.Client{Timeout: 20 * time.Second}).Do(request)
	if err != nil {
		return false
	}
	defer response.Body.Close()
	body, err := io.ReadAll(io.LimitReader(response.Body, 128))
	if err != nil || response.StatusCode != http.StatusOK {
		return false
	}
	answer := strings.ToUpper(strings.TrimSpace(string(body)))
	return strings.HasPrefix(answer, "OK") || strings.HasPrefix(answer, "UPDATED") || strings.HasPrefix(answer, "NOCHANGE")
}

// Source travels on stdin, never through interpolated shell arguments. The
// same embedded source handles checks, resume and finish, even after app updates.
const helperCommand = `python3 -c 'import io,json,sys; p=json.load(sys.stdin); sys.argv=p["args"]; sys.stdin=io.StringIO(json.dumps(p.get("guest") or p["hashes"])); exec(compile(p["source"],"qwdtt-wizard","exec"))'`

func execute(client *ssh.Client, r Request, action string) Response {
	payload, _ := json.Marshal(map[string]any{"source": installer, "hashes": r.Hashes, "guest": r.Guest,
		"args": []string{"qwdtt-wizard", "--host", r.Host, "--endpoint", r.Endpoint, "--name", r.Name, "--" + action}})
	return command(client, helperCommand, payload)
}

// This helper is fixed; host/name/source are data, not code or shell fragments.
// A different deployment or an unrelated helper file is never overwritten.
const startCommand = `python3 -c '
import json,os,pathlib,subprocess,sys,tempfile
p=json.loads(sys.stdin.buffer.readline(512*1024))
scope={"__name__":"wizard_import"}
exec(compile(p["source"],"qwdtt-wizard","exec"),scope)
scope["preflight"](p["host"])
target=pathlib.Path("/root/qwdtt-provision.py")
if target.is_symlink() or (target.exists() and not scope["owned"](p["host"])):
    sys.exit(2)
if p["action"] == "update":
    scope["require_owned"](p["host"])
scope["stage_release"](sys.stdin.buffer,p["sizes"],p["host"])
active=subprocess.run(["systemctl","is-active","--quiet","qwdtt-provision.service"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0
updating=subprocess.run(["systemctl","is-active","--quiet","qwdtt-update.service"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0
if not active and not updating:
    scope["atomic_write"](target,p["source"])
    if p["action"] == "update":
        scope["start_update"](p["host"],p["endpoint"])
    else:
        subprocess.run(["systemctl","reset-failed","qwdtt-provision.service"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        subprocess.run(["systemd-run","--unit=qwdtt-provision","--collect","--property=UMask=0077","--property=RuntimeMaxSec=1800","/usr/bin/python3",str(target),"--host",p["host"],"--endpoint",p["endpoint"],"--name",p["name"]],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
print(json.dumps({"stage":"updating" if p["action"] == "update" else "installing","job_active":True}))
'`

type boundedOutput struct {
	bytes.Buffer
	overflow bool
}

func (b *boundedOutput) Write(p []byte) (int, error) {
	n := len(p)
	if b.Len()+n > maxOutput {
		b.overflow = true
		return 0, errors.New("output limit")
	}
	return b.Buffer.Write(p)
}

func command(client *ssh.Client, cmd string, payload []byte) Response {
	return commandStream(client, cmd, bytes.NewReader(payload))
}

func commandStream(client *ssh.Client, cmd string, payload io.Reader) Response {
	session, err := client.NewSession()
	if err != nil {
		return failure("ssh_session")
	}
	defer session.Close()
	var out, stderr boundedOutput
	session.Stdin = payload
	session.Stdout = &out
	// Errors can contain URLs/credentials in third-party code: never surface raw.
	session.Stderr = &stderr
	err = session.Run(cmd)
	if out.overflow {
		return failure("invalid_response")
	}
	if err != nil {
		var remote struct {
			Error string `json:"error"`
			Code  string `json:"error_code"`
		}
		if json.Unmarshal(stderr.Bytes(), &remote) == nil {
			// Only translate exact known messages. Never return arbitrary remote
			// stderr, which can include credentials in third-party exceptions.
			codes := map[string]string{
				"Server VK is not ready":                                     "guest_vk_unavailable",
				"VK broker is unavailable":                                   "guest_broker_unavailable",
				"Catalog room is not approved":                               "guest_catalog_unavailable",
				"Invalid VK source":                                          "guest_source_invalid",
				"Server user limit reached":                                  "guest_limit",
				"Guest access is inactive":                                   "guest_inactive",
				"Guest traffic limit reached":                                "guest_traffic_limit",
				"Guest access not found":                                     "guest_missing",
				"Invitation already exists with different settings":          "guest_conflict",
				"Guest quota update was not confirmed":                       "guest_quota_unconfirmed",
				"Guest settings update was not confirmed":                    "guest_quota_unconfirmed",
				"Detach extra devices first":                                 "guest_device_limit",
				"Guest device not found":                                     "guest_device_missing",
				"Guest device removal was not confirmed":                     "guest_device_unconfirmed",
				"Guest management server update required":                    "guest_update_required",
				"Guest mutation was not confirmed":                           "guest_mutation_unconfirmed",
				"Bundled server release missing; retry from the updated app": "bundle_missing",
				"Ubuntu 24.04 is required":                                   "unsupported_os", "amd64 is required": "unsupported_os",
				"Existing WDTT installation found; fresh install refused":       "existing_install",
				"A required port is already in use":                             "port_busy",
				"This user already has different VK hashes; no changes applied": "hash_conflict",
				"No matching wizard installation found":                         "no_installation",
			}
			if code, ok := codes[remote.Error]; ok {
				return failure(code)
			}
			switch remote.Code {
			case "tun_missing", "systemd_missing", "disk_space", "checksum_mismatch", "binary_changed", "bundle_missing", "guest_update_required",
				"service_unhealthy", "management_unavailable", "management_exposed", "panel_login_failed",
				"vpn_user_missing", "packages_failed", "download_failed", "service_failed", "network_failed", "command_timeout":
				return failure(remote.Code)
			}
		}
		return failure("remote_failed")
	}
	var data map[string]json.RawMessage
	if json.Unmarshal(out.Bytes(), &data) != nil || data == nil {
		return failure("invalid_response")
	}
	return Response{OK: true, Data: append([]byte(nil), out.Bytes()...)}
}

// Jobs makes the C bridge nonblocking. Results are one-shot and cancellation
// removes the handle immediately. No progress or credential data is logged.
type Jobs struct {
	mu      sync.Mutex
	next    int32
	entries map[int32]*job
}
type job struct {
	cancel   context.CancelFunc
	done     bool
	response Response
}
type Poll struct {
	Done   bool      `json:"done"`
	Result *Response `json:"result,omitempty"`
}

func (j *Jobs) Start(raw []byte) int32 {
	if len(raw) > MaxRequest {
		return -1
	}
	j.mu.Lock()
	if j.entries == nil {
		j.entries = map[int32]*job{}
	}
	if len(j.entries) >= 4 {
		j.mu.Unlock()
		return -1
	}
	j.next++
	if j.next <= 0 {
		j.next = 1
	}
	id := j.next
	ctx, cancel := context.WithCancel(context.Background())
	entry := &job{cancel: cancel}
	j.entries[id] = entry
	j.mu.Unlock()
	request := append([]byte(nil), raw...)
	go func() {
		result := RunJSON(ctx, request)
		clear(request)
		j.mu.Lock()
		entry.done = true
		entry.response = result
		j.mu.Unlock()
		// Reclaim forgotten completed handles if Swift's owner disappeared.
		time.AfterFunc(2*time.Minute, func() { j.Cancel(id) })
	}()
	return id
}
func (j *Jobs) Poll(id int32) Poll {
	j.mu.Lock()
	defer j.mu.Unlock()
	e, ok := j.entries[id]
	if !ok {
		r := failure("cancelled")
		return Poll{Done: true, Result: &r}
	}
	if !e.done {
		return Poll{}
	}
	delete(j.entries, id)
	e.cancel()
	return Poll{Done: true, Result: &e.response}
}
func (j *Jobs) Cancel(id int32) {
	j.mu.Lock()
	defer j.mu.Unlock()
	if e, ok := j.entries[id]; ok {
		e.cancel()
		delete(j.entries, id)
	}
}
