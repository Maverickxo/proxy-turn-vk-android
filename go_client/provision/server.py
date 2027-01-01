#!/usr/bin/env python3
"""Server-side bootstrap; Ubuntu 24.04 / amd64, fresh VPS only.

Run via systemd, not an interactive SSH shell. No SSH password is accepted here.
State and generated credentials stay root-only on the VPS. 'server_ready'
deliberately does not claim that an iPhone VPN connection has been verified.
"""

import argparse
import fcntl
import hashlib
import http.cookiejar
import ipaddress
import json
import os
from pathlib import Path
import platform
import re
import secrets
import shutil
import socket
import ssl
import sqlite3
import stat
import subprocess
import sys
import tempfile
import time
import types
import urllib.request
import server_release as release

VERSION = release.VERSION
ASSET_SHA256 = release.SHA256
STATE = Path("/var/lib/qwdtt-provision")
CONFIG = Path("/etc/wdtt")
BINARY = Path("/usr/local/bin/wdtt-app")
NETWORK = Path("/usr/local/libexec/qwdtt-network")
UNIT = Path("/etc/systemd/system/wdtt.service")
GUEST_STATS = Path("/usr/local/libexec/shadowlink-guest-stats")
GUEST_STATS_UNIT = Path("/etc/systemd/system/shadowlink-guest-stats.service")
PORTS = {2096, 2860, 2861, 2862, 46000, 56000, 56001, 56003}
OWNER = "qwdtt-ios-provision-v1"
STAGES = {"preflight", "dependencies", "download", "configure", "starting", "verify",
          "needs_vk", "server_ready", "failed", "interrupted"}


class ProvisionError(Exception):
    """Only non-secret, user-safe messages may be passed to this exception."""


def atomic_write(path, data, mode=0o600):
    path = Path(path)
    if path.is_symlink() or path.parent.is_symlink():
        raise ProvisionError("Refusing a symlink at a managed path")
    fd, temporary = tempfile.mkstemp(prefix=".qwdtt-", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            os.fchmod(stream.fileno(), mode)
            stream.write(data.encode() if isinstance(data, str) else data)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
        directory_fd = os.open(path.parent, os.O_RDONLY)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def write_json(path, value):
    atomic_write(path, json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def run(*args, timeout=120, capture=True):
    # No shell interpolation and no credentials in subprocess arguments.
    result = subprocess.run(args, text=True, timeout=timeout,
                            stdout=subprocess.PIPE if capture else None,
                            stderr=subprocess.PIPE if capture else None,
                            env={**os.environ, "LC_ALL": "C", "DEBIAN_FRONTEND": "noninteractive",
                                 "NEEDRESTART_MODE": "l"})
    if result.returncode:
        raise ProvisionError(f"Command failed: {Path(args[0]).name}, exit {result.returncode}")
    return result.stdout or ""


def validate_host(host):
    try:
        address = ipaddress.IPv4Address(host)
    except ipaddress.AddressValueError:
        raise ProvisionError("A public IPv4 address is required") from None
    if not address.is_global:
        raise ProvisionError("A public IPv4 address is required")
    return str(address)


def validate_endpoint(endpoint):
    """Public VPN address: a global IPv4 or an ASCII DNS hostname."""
    value = endpoint.strip().lower().rstrip(".")
    try:
        address = ipaddress.IPv4Address(value)
        if not address.is_global:
            raise ProvisionError("A public VPN endpoint is required")
        return str(address)
    except ipaddress.AddressValueError:
        pass
    if not 3 <= len(value) <= 253 or "." not in value:
        raise ProvisionError("A public VPN endpoint is required")
    labels = value.split(".")
    if any(not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label) for label in labels):
        raise ProvisionError("A public VPN endpoint is required")
    if len(labels) == 4 and all(label.isdigit() for label in labels):
        raise ProvisionError("A public VPN endpoint is required")
    return value


def owned(host):
    manifest = STATE / "manifest.json"
    if not manifest.exists():
        return False
    data = json.loads(manifest.read_text())
    version = data.get("version")
    if version not in release.SUPPORTED or data != {"owner": OWNER, "version": version,
            "host": host, "sha256": release.SUPPORTED[version]}:
        raise ProvisionError("Existing provisioning manifest does not match this installation")
    return True


def release_api():
    return types.SimpleNamespace(**globals())


def installed_release():
    return release.installed(release_api())


def stage_release(stream, sizes, host):
    release.stage(release_api(), stream, sizes, host)


def start_update(host, endpoint):
    validate_host(host)
    endpoint = validate_endpoint(endpoint)
    require_owned(host)
    # Persistent until completion: after a reboot an interrupted transaction
    # rolls back before any retry. Closing the phone cannot cancel this unit.
    unit = Path('/etc/systemd/system/qwdtt-update.service')
    content = ('[Unit]\nDescription=Shadow Link explicit server update\nAfter=network-online.target wdtt.service\n'
        '[Service]\nType=exec\nUMask=0077\nRuntimeMaxSec=300\nTimeoutStopSec=120\n'
        'ExecStart=/usr/bin/python3 /root/qwdtt-provision.py --host ' + host + ' --endpoint ' + endpoint + ' --update\n'
        'ExecStopPost=/usr/bin/python3 /root/qwdtt-provision.py --host ' + host + ' --recover-update\n'
        '[Install]\nWantedBy=multi-user.target\n')
    atomic_write(unit, content, 0o644)
    run('systemctl', 'daemon-reload')
    run('systemctl', 'enable', 'qwdtt-update.service')
    run('systemctl', 'reset-failed', 'qwdtt-update.service')
    run('systemctl', 'start', '--no-block', 'qwdtt-update.service')


def preflight(host):
    validate_host(host)
    if os.geteuid() != 0:
        raise ProvisionError("Root privileges are required")
    release = platform.freedesktop_os_release()
    if release.get("ID") != "ubuntu" or release.get("VERSION_ID") != "24.04":
        raise ProvisionError("Ubuntu 24.04 is required")
    if platform.machine() != "x86_64":
        raise ProvisionError("amd64 is required")
    if not Path("/dev/net/tun").exists() or not stat.S_ISCHR(Path("/dev/net/tun").stat().st_mode):
        raise ProvisionError("The VPS does not expose /dev/net/tun")
    if not Path("/run/systemd/system").is_dir():
        raise ProvisionError("systemd is required")
    for path in (STATE, CONFIG, BINARY, UNIT, NETWORK):
        if path.is_symlink():
            raise ProvisionError("A managed path is a symlink; manual review required")
    ours = owned(host)
    if not ours:
        # Never adopt/overwrite an unrelated deployment, including stopped ones.
        for path in (CONFIG, BINARY, UNIT, NETWORK, Path("/usr/local/wdtt"),
                     Path("/usr/local/bin/wdtt"), Path("/etc/wdtt-xray")):
            if path.exists():
                raise ProvisionError("Existing WDTT installation found; fresh install refused")
        for line in run("ss", "-H", "-lntu").splitlines():
            fields = line.split()
            if len(fields) >= 5 and fields[4].rsplit(":", 1)[-1] in {str(p) for p in PORTS}:
                raise ProvisionError("A required port is already in use")
        # Binding also catches listeners that a text-based ss check may miss.
        for kind, ports in ((socket.SOCK_STREAM, (2096, 2860, 2861, 2862)),
                            (socket.SOCK_DGRAM, (46000, 56000, 56001, 56003))):
            for port in ports:
                with socket.socket(socket.AF_INET, kind) as probe:
                    try:
                        probe.bind(("0.0.0.0", port))
                    except OSError:
                        raise ProvisionError("A required port is already in use") from None
    free_mb = shutil.disk_usage("/").free // (1024 * 1024)
    if free_mb < 2048:
        raise ProvisionError("At least 2 GiB of free disk space is required")
    return {**system_info(), "tun": True, "systemd": True, "root": True,
            "ports_available": None if ours else True, "resume": ours}


def system_info():
    release = platform.freedesktop_os_release()
    return {"os": "Ubuntu 24.04" if release.get("ID") == "ubuntu" and release.get("VERSION_ID") == "24.04" else "other",
            "arch": "amd64" if platform.machine() == "x86_64" else "other",
            "free_mb": shutil.disk_usage("/").free // (1024 * 1024),
            "memory_mb": os.sysconf("SC_PHYS_PAGES") * os.sysconf("SC_PAGE_SIZE") // (1024 * 1024),
            "cpu_count": os.cpu_count() or 1}


def failure_code(error):
    # Finite vocabulary only. Raw exceptions, HTTP bodies and subprocess output
    # must never enter the diagnostic report shown/exported by the phone.
    if isinstance(error, subprocess.TimeoutExpired):
        return "command_timeout"
    if not isinstance(error, ProvisionError):
        return "remote_failed"
    message = str(error)
    exact = {
        "The VPS does not expose /dev/net/tun": "tun_missing",
        "systemd is required": "systemd_missing",
        "At least 2 GiB of free disk space is required": "disk_space",
        "Release SHA256 mismatch; binary was NOT installed or executed": "checksum_mismatch",
        "Installed binary changed; refusing to overwrite it": "binary_changed",
        "VPN service did not become healthy; inspect its root-only journal": "service_unhealthy",
        "Panel/subscription listeners did not become ready": "management_unavailable",
        "A management port is exposed beyond loopback": "management_exposed",
        "Panel configuration did not retain loopback-only binding": "management_exposed",
        "Panel login verification failed": "panel_login_failed",
        "Panel credentials do not match the provisioning result": "panel_login_failed",
        "Dedicated VPN user/subscription verification failed": "vpn_user_missing",
    }
    if message in exact:
        return exact[message]
    for command, code in (("apt-get", "packages_failed"), ("curl", "download_failed"),
                          ("systemctl", "service_failed"), ("qwdtt-network", "network_failed")):
        if re.fullmatch(r"Command failed: " + re.escape(command) + r", exit \d+", message):
            return code
    return "remote_failed"


def status(stage, **extra):
    now = int(time.time())
    previous = {}
    path = STATE / "status.json"
    if stage != "preflight" and path.exists():
        previous = json.loads(path.read_text())
    history = previous.get("history", [])[-31:]
    if not history or history[-1]["stage"] != stage:
        history.append({"stage": stage, "at": now})
    payload = {"schema": 2, "stage": stage, "updated_at": now, "started_at": previous.get("started_at", now),
               "history": history, "system": previous.get("system", {}), "version": installed_release()["version"], **extra}
    write_json(STATE / "status.json", payload)
    print(json.dumps(payload), flush=True)


def file_hash(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def install_binary():
    if BINARY.exists():
        if file_hash(BINARY) != installed_release()["sha256"]:
            raise ProvisionError("Installed binary changed; refusing to overwrite it")
        return
    if installed_release()["version"] != VERSION:
        raise ProvisionError("Installed binary changed; refusing to overwrite it")
    atomic_write(BINARY, release.candidate(release_api()).read_bytes(), 0o755)


def credentials():
    path = STATE / "credentials.json"
    if path.exists():
        return json.loads(path.read_text())
    value = {"panel_user": "owner", "panel_password": secrets.token_urlsafe(24),
             "main_password": secrets.token_hex(16), "vpn_password": secrets.token_hex(16),
             "session_key": secrets.token_hex(32), "subscription_id": secrets.token_urlsafe(24)}
    write_json(path, value)
    return value


def seed_configs(host, name, creds):
    if (CONFIG / "panel.db").exists():
        # Restart/resume must never reset passwords, users, hashes or statistics.
        return
    import bcrypt
    CONFIG.mkdir(mode=0o700, exist_ok=True)
    os.chmod(CONFIG, 0o700)
    panel = {"username": creds["panel_user"],
             "password_hash": bcrypt.hashpw(creds["panel_password"].encode(), bcrypt.gensalt()).decode(),
             "port": 2860, "web_base_path": "/wdtt/", "session_key": creds["session_key"],
             "webListen": "127.0.0.1", "subEnable": True, "subListen": "127.0.0.1",
             "subPort": 2096, "subPath": "/sub/", "subEncrypt": True, "subTitle": name}
    users = {"main_password": creds["main_password"], "devices": {}, "passwords": {
        creds["main_password"]: {"comment": "ADMIN", "max_devices": 0},
        creds["vpn_password"]: {"comment": "OWNER-DEVICE", "max_devices": 3,
                                "sub_id": creds["subscription_id"]}}}
    inbound = {"tag": "wdtt-in", "remark": name, "enable": True, "listen_host": "0.0.0.0",
               "server_host": host, "dtls_port": 56000, "wg_port": 56001,
               "client_port": 9000, "dns": "1.1.1.1", "mtu": 1280, "max_users": 10,
               "handshake_timeout_sec": 30, "admin_addr": "127.0.0.1:2861",
               "raw_enable": True, "raw_direct_port": 56003}
    # v1.5.76 imports these documented legacy formats before it opens listeners.
    # They are removed by upstream after migration into panel.db.
    write_json(CONFIG / "panel.json", panel)
    write_json(CONFIG / "passwords.json", users)
    write_json(CONFIG / "inbound.json", inbound)


def set_managed_endpoint(endpoint):
    """Change advertised client metadata without touching listeners or users."""
    endpoint = validate_endpoint(endpoint)
    try:
        ipaddress.ip_address(endpoint)
        return False  # An update must never replace a stable domain with an IP.
    except ValueError:
        pass
    database = CONFIG / "panel.db"
    if not database.exists():
        raise ProvisionError("VPN database is missing; endpoint was not changed")
    try:
        with sqlite3.connect(database, timeout=5) as db:
            row = db.execute("SELECT server_host FROM wdtt_inbound WHERE id=1").fetchone()
            if not row:
                raise ProvisionError("VPN endpoint record is missing")
            if row[0] == endpoint:
                return False
            changed = db.execute("UPDATE wdtt_inbound SET server_host=? WHERE id=1", (endpoint,)).rowcount
            if changed != 1:
                raise ProvisionError("VPN endpoint was not updated")
        return True
    except sqlite3.Error as error:
        raise ProvisionError("VPN endpoint was not updated") from error


NETWORK_SCRIPT = """#!/bin/sh
set -eu
WAN=$(ip -4 route show default | awk '/default/ {print $5; exit}')
test -n "$WAN"
sysctl -q -w net.ipv4.ip_forward=1
add() {
  TABLE=$1; CHAIN=$2; shift 2
  iptables -w 10 -t "$TABLE" -C "$CHAIN" "$@" 2>/dev/null ||
    iptables -w 10 -t "$TABLE" -I "$CHAIN" 1 "$@"
}
for PORT in 56000 56001 56003 46000; do
  add filter INPUT -p udp --dport "$PORT" -m comment --comment QWDTT_PROVISION -j ACCEPT
done
# Android deliberately keeps the client UID outside its VPN to protect the
# transport sockets. Port 2862 therefore accepts signed guest protocol v2 from
# the public endpoint; the daemon rejects legacy credentials outside wdtt0.
add filter INPUT -p tcp --dport 2862 -m comment --comment SHADOWLINK_GUEST_STATS -j ACCEPT
add filter INPUT ! -i lo -p tcp -m multiport --dports 2096,2860,2861 -m comment --comment QWDTT_PRIVATE_PANEL -j DROP
ip6tables -w 10 -C INPUT -p tcp --dport 2862 -m comment --comment SHADOWLINK_GUEST_STATS -j DROP 2>/dev/null ||
  ip6tables -w 10 -I INPUT 1 -p tcp --dport 2862 -m comment --comment SHADOWLINK_GUEST_STATS -j DROP
ip6tables -w 10 -C INPUT ! -i lo -p tcp -m multiport --dports 2096,2860,2861 -m comment --comment QWDTT_PRIVATE_PANEL -j DROP 2>/dev/null ||
  ip6tables -w 10 -I INPUT 1 ! -i lo -p tcp -m multiport --dports 2096,2860,2861 -m comment --comment QWDTT_PRIVATE_PANEL -j DROP
add filter FORWARD -i wdtt0 -o "$WAN" -m comment --comment QWDTT_PROVISION -j ACCEPT
add filter FORWARD -i "$WAN" -o wdtt0 -m conntrack --ctstate ESTABLISHED,RELATED -m comment --comment QWDTT_PROVISION -j ACCEPT
add nat POSTROUTING -s 10.66.66.0/24 -o "$WAN" -m comment --comment QWDTT_PROVISION -j MASQUERADE
add mangle FORWARD -i wdtt0 -p tcp --tcp-flags SYN,RST SYN -m comment --comment QWDTT_PROVISION -j TCPMSS --clamp-mss-to-pmtu
add mangle FORWARD -o wdtt0 -p tcp --tcp-flags SYN,RST SYN -m comment --comment QWDTT_PROVISION -j TCPMSS --clamp-mss-to-pmtu
"""

GUEST_STATS_DAEMON = r'''#!/usr/bin/env python3
import base64
import binascii
import hashlib
import hmac
import ipaddress
import json
from pathlib import Path
import re
import socketserver
import sqlite3
import time
import uuid

STATE = Path("/var/lib/qwdtt-provision/guests.json")
DATABASE = Path("/etc/wdtt/panel.db")
TOKEN = re.compile(r"^[A-Za-z0-9_-]{32,128}$")
NONCE = re.compile(r"^[A-Za-z0-9_-]{16,64}$")
PROOF = re.compile(r"^[0-9a-f]{64}$")
DOMAIN = re.compile(r"^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$")
MAX_REQUEST = 4096

def bounded(value):
    return value if type(value) is int and 0 <= value <= 2**63 - 1 else None

def valid_host(value):
    if not isinstance(value, str):
        return None
    value = value.strip().lower().rstrip(".")
    try:
        address = ipaddress.ip_address(value)
        return value if address.version == 4 and address.is_global else None
    except ValueError:
        return value if DOMAIN.fullmatch(value) else None

def active_user(values):
    expiry = bounded(values.get("expires_at")) or 0
    limit = bounded(values.get("total_bytes")) or 0
    used = (bounded(values.get("up_bytes")) or 0) + (bounded(values.get("down_bytes")) or 0)
    return (not bool(values.get("is_deactivated")) and (expiry == 0 or expiry > int(time.time()))
            and (limit == 0 or used < limit))

def assigned_vk(db, password, raw):
    hashes = [part.strip() for part in str(raw or "").split(",") if part.strip()]
    source = "provided" if hashes else None
    tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    if "shadowlink_vk_sources" in tables:
        row = db.execute("SELECT source FROM shadowlink_vk_sources WHERE password=?", (password,)).fetchone()
        if row:
            source = row[0]
    if source not in (None, "personal", "server", "provided", "catalog", "workspace"):
        raise ValueError()
    link = None
    if source == "workspace" and "shadowlink_workspace_links" in tables:
        row = db.execute("SELECT link FROM shadowlink_workspace_links WHERE password=?", (password,)).fetchone()
        link = row[0] if row else None
        if link is not None and not re.fullmatch(r"https://calls\.myteam\.mail\.ru/join/[A-Za-z0-9_-]{1,256}", link):
            raise ValueError()
    if source == "catalog":
        row = db.execute("SELECT hashes FROM shadowlink_vk_catalog_users WHERE password=?", (password,)).fetchone()
        hashes = json.loads(row[0]) if row else []
    elif source != "provided":
        hashes = []
    if not isinstance(hashes, list) or len(hashes) > 10 or any(not isinstance(h, str) or not re.fullmatch(r"[A-Za-z0-9_-]{8,512}", h) for h in hashes):
        raise ValueError()
    return source, hashes, link

def sync_answer(request):
    password = request.get("password")
    if not isinstance(password, str) or not 1 <= len(password) <= 128 or any(ord(c) < 32 for c in password):
        return {"ok": False, "error": "unauthorized"}
    try:
        with sqlite3.connect(f"file:{DATABASE}?mode=ro", uri=True, timeout=2) as db:
            db.row_factory = sqlite3.Row
            row = db.execute("SELECT * FROM wdtt_users WHERE password=?", (password,)).fetchone()
            if not row:
                return {"ok": False, "error": "unauthorized"}
            values = dict(row)
            if not active_user(values):
                return {"ok": False, "error": "inactive"}
            inbound = db.execute("SELECT * FROM wdtt_inbound WHERE id=1").fetchone()
            if not inbound:
                return {"ok": False, "error": "unavailable"}
            inbound = dict(inbound)
            revision_row = db.execute("SELECT users_rev FROM wdtt_global WHERE id=1").fetchone()
            source, hashes, link = assigned_vk(db, password, values.get("vk_hash"))
        host = valid_host(inbound.get("server_host"))
        port = bounded(inbound.get("dtls_port"))
        raw_port = bounded(inbound.get("raw_direct_port"))
        if not host or not port or port > 65535 or (raw_port is not None and raw_port > 65535):
            return {"ok": False, "error": "unavailable"}
        return {
            "ok": True,
            "schema": 2,
            "endpointHost": host,
            "dtlsPort": port,
            "rawPort": raw_port,
            "hashes": hashes,
            "vkSource": source,
            "serverVKURL": f"https://{host}:8443/v1/vk" if source in ("personal", "server", "catalog") else None,
            "workspaceCallLink": link,
            "workers": 30,
            "subID": str(values.get("sub_id") or ""),
            "configRevision": bounded(revision_row[0]) if revision_row else 0,
            "updatedAt": int(time.time())
        }
    except (OSError, ValueError, sqlite3.Error):
        return {"ok": False, "error": "unavailable"}

def stats_answer(request):
    try:
        invitation = str(uuid.UUID(str(request.get("invitationID", "")))).lower()
        token = request.get("statsToken")
    except (ValueError, AttributeError):
        return {"ok": False, "error": "unauthorized"}
    if not isinstance(token, str) or not TOKEN.fullmatch(token):
        return {"ok": False, "error": "unauthorized"}
    try:
        records = json.loads(STATE.read_text())
        record = records.get(invitation)
        stored = record.get("stats_token", "") if isinstance(record, dict) else ""
        if not stored or not hmac.compare_digest(stored, token):
            return {"ok": False, "error": "unauthorized"}
        password = record.get("password", "")
        with sqlite3.connect(f"file:{DATABASE}?mode=ro", uri=True, timeout=2) as db:
            db.row_factory = sqlite3.Row
            row = db.execute("SELECT * FROM wdtt_users WHERE password=?", (password,)).fetchone()
            devices = db.execute("SELECT COUNT(*) FROM wdtt_user_devices WHERE password=?", (password,)).fetchone()[0]
        values = dict(row) if row else {}
        expiry = bounded(values.get("expires_at")) or 0
        revoked = bool(record.get("revoked") or record.get("revocation_pending"))
        active = bool(row) and not revoked and active_user(values)
        last_seen = bounded(values.get("last_seen_at"))
        return {
            "ok": True,
            "schema": 1,
            "name": str(record.get("spec", {}).get("label", ""))[:60],
            "active": active,
            "online": bool(active and last_seen and int(time.time()) - last_seen <= 180),
            "expiresAt": expiry,
            "maxDevices": bounded(values.get("max_devices")) or 0,
            "devicesBound": bounded(devices) or 0,
            "uploadBytes": bounded(values.get("up_bytes")),
            "downloadBytes": bounded(values.get("down_bytes")),
            "trafficLimitBytes": bounded(values.get("total_bytes")),
            "updatedAt": int(time.time())
        }
    except (OSError, ValueError, sqlite3.Error):
        return {"ok": False, "error": "unavailable"}

def answer(request):
    return sync_answer(request) if request.get("operation") == "sync" else stats_answer(request)

def signed_answer(request):
    try:
        invitation = str(uuid.UUID(str(request.get("invitationID", "")))).lower()
        operation = request.get("operation")
        timestamp = request.get("timestamp")
        nonce = request.get("nonce")
        proof = request.get("proof")
        if operation not in ("stats", "sync") or type(timestamp) is not int:
            raise ValueError()
        if abs(int(time.time()) - timestamp) > 90 or not isinstance(nonce, str) or not NONCE.fullmatch(nonce):
            raise ValueError()
        if not isinstance(proof, str) or not PROOF.fullmatch(proof):
            raise ValueError()
        records = json.loads(STATE.read_text())
        record = records.get(invitation)
        if not isinstance(record, dict):
            raise ValueError()
        secret = record.get("password") if operation == "sync" else record.get("stats_token")
        if not isinstance(secret, str) or not secret:
            raise ValueError()
        signed = f"shadowlink-guest-v2\n{operation}\n{invitation}\n{timestamp}\n{nonce}"
        expected = hmac.new(secret.encode(), signed.encode(), hashlib.sha256).hexdigest()
        if not hmac.compare_digest(expected, proof):
            raise ValueError()
        safe = {"operation": operation}
        if operation == "sync":
            safe["password"] = secret
        else:
            safe["invitationID"] = invitation
            safe["statsToken"] = secret
        return answer(safe)
    except (OSError, ValueError, json.JSONDecodeError):
        return {"ok": False, "error": "unauthorized"}

class Handler(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(3)
        raw = b""
        is_http = False
        try:
            while b"\n" not in raw and len(raw) <= MAX_REQUEST:
                chunk = self.request.recv(1024)
                if not chunk:
                    break
                raw += chunk
            if len(raw) > MAX_REQUEST:
                raise ValueError()
            is_http = raw.startswith(b"GET /v1/guest ")
            if is_http:
                while b"\r\n\r\n" not in raw and len(raw) <= MAX_REQUEST:
                    chunk = self.request.recv(1024)
                    if not chunk:
                        break
                    raw += chunk
                if len(raw) > MAX_REQUEST or b"\r\n\r\n" not in raw:
                    raise ValueError()
                headers = {}
                for line in raw.split(b"\r\n")[1:]:
                    if b":" in line:
                        key, value = line.split(b":", 1)
                        headers[key.strip().lower()] = value.strip()
                target = raw.split(b"\r\n", 1)[0].split(b" ", 2)[1]
                encoded = headers.get(b"x-shadow-link-request", b"")
                if not encoded and target.startswith(b"/v1/guest?request="):
                    encoded = target.split(b"=", 1)[1]
                if not encoded or len(encoded) > 6144:
                    raise ValueError()
                encoded += b"=" * (-len(encoded) % 4)
                request = json.loads(base64.urlsafe_b64decode(encoded))
            else:
                request = json.loads(raw.split(b"\n", 1)[0])
            if not isinstance(request, dict):
                raise ValueError()
            remote = self.client_address[0]
            internal = remote.startswith("10.66.66.") or remote in ("127.0.0.1", "::1")
            if request.get("protocol") == 2:
                response = signed_answer(request)
            elif internal:
                response = answer(request)
            else:
                response = {"ok": False, "error": "unauthorized"}
        except (OSError, ValueError, json.JSONDecodeError, binascii.Error):
            response = {"ok": False, "error": "invalid_request"}
        try:
            body = json.dumps(response, ensure_ascii=True, separators=(",", ":")).encode()
            if is_http:
                self.request.sendall(
                    b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nCache-Control: no-store\r\n"
                    + f"Content-Length: {len(body)}\r\nConnection: close\r\n\r\n".encode()
                    + body
                )
            else:
                self.request.sendall(body + b"\n")
        except OSError:
            pass

class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 32

if __name__ == "__main__":
    Server(("0.0.0.0", 2862), Handler).serve_forever()
'''

GUEST_STATS_SERVICE = "[Unit]\nDescription=Shadow Link guest read-only statistics\nAfter=network-online.target wdtt.service\nWants=network-online.target\nRequires=wdtt.service\n\n[Service]\nType=simple\nUser=root\nGroup=root\nUMask=0077\nExecStart=/usr/local/libexec/shadowlink-guest-stats\nRestart=on-failure\nRestartSec=3\nNoNewPrivileges=true\nPrivateTmp=true\nProtectHome=true\nProtectSystem=strict\nReadOnlyPaths=/etc/wdtt /var/lib/qwdtt-provision\nRestrictAddressFamilies=AF_INET AF_UNIX\nMemoryDenyWriteExecute=true\nLockPersonality=true\n\n[Install]\nWantedBy=multi-user.target\n"

SERVICE = """[Unit]
Description=WDTT managed by qWDTT provisioning prototype
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
UMask=0077
ExecStartPre=/usr/local/libexec/qwdtt-network
ExecStart=/usr/local/bin/wdtt-app -config-dir /etc/wdtt
Restart=on-failure
RestartSec=5
LimitNOFILE=65535

[Install]
WantedBy=multi-user.target
"""


def ensure_guest_stats_service():
    GUEST_STATS.parent.mkdir(mode=0o755, parents=True, exist_ok=True)
    changed = (not GUEST_STATS.exists() or GUEST_STATS.read_text() != GUEST_STATS_DAEMON
               or not GUEST_STATS_UNIT.exists() or GUEST_STATS_UNIT.read_text() != GUEST_STATS_SERVICE)
    if changed:
        atomic_write(GUEST_STATS, GUEST_STATS_DAEMON, 0o755)
        atomic_write(GUEST_STATS_UNIT, GUEST_STATS_SERVICE, 0o644)
        run("systemctl", "daemon-reload")
        run("systemctl", "enable", "shadowlink-guest-stats.service")
        run("systemctl", "restart", "shadowlink-guest-stats.service")
    elif subprocess.run(["systemctl", "is-active", "--quiet", "shadowlink-guest-stats.service"]).returncode != 0:
        run("systemctl", "enable", "--now", "shadowlink-guest-stats.service")
    run(str(NETWORK))


def wait_management_ports(attempts=30):
    # The VPN health endpoint starts before panel.Run() finishes initialization.
    for _ in range(attempts):
        try:
            for port in (2860, 2096):
                with socket.create_connection(("127.0.0.1", port), timeout=1):
                    pass
            return
        except OSError:
            time.sleep(1)
    raise ProvisionError("Panel/subscription listeners did not become ready")


def verify(creds):
    import bcrypt
    database = CONFIG / "panel.db"
    with sqlite3.connect(f"file:{database}?mode=ro", uri=True) as db:
        row = db.execute("SELECT web_listen, sub_listen, username, password_hash FROM panel_config WHERE id=1").fetchone()
        if not row or row[:3] != ("127.0.0.1", "127.0.0.1", creds["panel_user"]):
            raise ProvisionError("Panel configuration did not retain loopback-only binding")
        if not bcrypt.checkpw(creds["panel_password"].encode(), row[3].encode()):
            raise ProvisionError("Panel credentials do not match the provisioning result")
        user = db.execute("SELECT max_devices, sub_id, vk_hash FROM wdtt_users WHERE password=?",
                          (creds["vpn_password"],)).fetchone()
        if not user or not user[1]:
            raise ProvisionError("Dedicated VPN user/subscription verification failed")
    for line in run("ss", "-H", "-lnt").splitlines():
        fields = line.split()
        if len(fields) < 4:
            continue
        local = fields[3]
        if local.rsplit(":", 1)[-1] in ("2860", "2861", "2096") and not local.startswith("127.0.0.1:"):
            raise ProvisionError("A management port is exposed beyond loopback")
    jar = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(jar))
    request = urllib.request.Request("http://127.0.0.1:2860/wdtt/login",
        data=json.dumps({"username": creds["panel_user"], "password": creds["panel_password"]}).encode(),
        headers={"Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest"})
    with opener.open(request, timeout=5) as response:
        if not json.load(response).get("success"):
            raise ProvisionError("Panel login verification failed")
    with opener.open("http://127.0.0.1:2096/sub/" + user[1] + "?format=qwdtt", timeout=5) as response:
        subscription = json.load(response)
    profiles = subscription.get('profiles', []) if isinstance(subscription, dict) else subscription
    def profile_hashes(profile):
        hashes = profile.get('hashes', [])
        if not user[2] and hashes == 'VK_HASH':
            return []  # legacy placeholder before the owner authorizes VK
        # The official v1.5.76 JSON uses a comma-separated string. Our release
        # uses an array; iOS imports both. Compare normalized content, not shape.
        return [h.strip() for h in hashes.split(',') if h.strip()] if isinstance(hashes, str) else hashes
    if not isinstance(profiles, list) or not profiles or not any(
            isinstance(p, dict) and p.get('password') == creds['vpn_password'] and p.get('peer')
            and profile_hashes(p) == ([h for h in user[2].split(',') if h] if user[2] else []) for p in profiles):
        raise ProvisionError('Dedicated VPN user/subscription verification failed')
    return {"panel_login": True, "subscription_json": True, "vpn_user": True,
            "hashes_configured": bool(user[2]), "management_loopback_only": True}


def runtime_checks():
    def unit_check(action):
        return subprocess.run(["systemctl", action, "--quiet", "wdtt.service"],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5).returncode == 0
    health = False
    try:
        http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with http.open("http://127.0.0.1:2861/health", timeout=3) as response:
            value = json.load(response)
            health = value.get("ok") is True and value.get("vpn_active") is True
    except (OSError, ValueError):
        pass
    listeners = run("ss", "-H", "-lnu", timeout=5)
    ports = {line.split()[3].rsplit(":", 1)[-1] for line in listeners.splitlines() if len(line.split()) >= 4}
    return {"service_active": unit_check("is-active"), "autostart": unit_check("is-enabled"),
            "vpn_health": health, "udp_ports": {"56000", "56001", "56003"}.issubset(ports),
            "ipv4_forwarding": Path("/proc/sys/net/ipv4/ip_forward").read_text().strip() == "1"}


def validate_hashes(value):
    if (not isinstance(value, list) or not 1 <= len(value) <= 4
            or any(not isinstance(h, str) or not re.fullmatch(r"[A-Za-z0-9_-]{8,512}", h) for h in value)
            or len(set(value)) != len(value)):
        raise ProvisionError("Expected 1 to 4 distinct VK hashes")
    return value


def require_owned(host):
    validate_host(host)
    if os.geteuid() != 0 or not owned(host):
        raise ProvisionError("No matching wizard installation found")


def read_status(host):
    validate_host(host)
    if os.geteuid() != 0:
        raise ProvisionError("Root privileges are required")
    active = subprocess.run(["systemctl", "is-active", "--quiet", "qwdtt-provision.service"],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5).returncode == 0
    update_state = subprocess.run(["systemctl", "is-active", "qwdtt-update.service"],
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, timeout=5)
    updating = update_state.returncode == 0 or update_state.stdout.strip() in ('activating', 'deactivating', 'reloading')
    # systemd-run acknowledges before Python writes its first checkpoint.
    # This is only a read-only waiting state, never permission to adopt files.
    if active and not (STATE / "manifest.json").exists():
        return {"stage": "preflight", "job_active": True}
    require_owned(host)
    if updating:
        return {'stage': 'updating', 'job_active': True, 'version': installed_release()['version'],
                'available_version': VERSION, 'checked_at': int(time.time())}
    path = STATE / "status.json"
    data = json.loads(path.read_text()) if path.exists() else {"stage": "preflight"}
    if not active and data.get("stage") not in ("needs_vk", "server_ready", "failed"):
        data = {**data, "failed_stage": data.get("stage"), "stage": "interrupted"}
    elif not active and data.get("stage") in ("needs_vk", "server_ready"):
        # A finish request may have committed to WDTT before its SSH response
        # was lost. Read the real user rather than creating duplicate VK calls.
        checks = runtime_checks()
        try:
            checks.update(verify(credentials()))
            if checks["hashes_configured"]:
                data["stage"] = "server_ready"
            data.pop("error_code", None)
        except Exception as error:
            data["error_code"] = failure_code(error)
        if not checks.get("service_active") or not checks.get("vpn_health"):
            data["error_code"] = "service_unhealthy"
        elif checks.get("udp_ports") is False or checks.get("ipv4_forwarding") is False:
            data["error_code"] = "network_failed"
        elif checks.get("autostart") is False:
            data["error_code"] = "service_failed"
        elif checks.get("subscription_json") is False:
            data["error_code"] = "management_unavailable"
        data["checks"] = checks
    # Compatibility with an older installed helper: never forward its raw error.
    if data.get("error") and not data.get("error_code"):
        data["error_code"] = failure_code(ProvisionError(data["error"]))
    keys = ("stage", "updated_at", "started_at", "checks", "history", "failed_stage", "error_code")
    update_path = STATE / 'upgrade-result.json'
    update = json.loads(update_path.read_text()) if update_path.exists() else {}
    return {**{key: data[key] for key in keys if key in data}, "version": installed_release()['version'],
            'available_version': VERSION, 'update_available': installed_release()['version'] != VERSION,
            'update_rolled_back': update.get('rolled_back', False),
            "system": system_info(), "job_active": active, "checked_at": int(time.time()),
            "root": True, "tun": Path("/dev/net/tun").exists() and stat.S_ISCHR(Path("/dev/net/tun").stat().st_mode),
            "systemd": Path("/run/systemd/system").is_dir(),
            "vpn_end_to_end_verified": False}


def profile_result(host, endpoint):
    """Only VPN credentials are returned, never panel/root credentials/cookies."""
    require_owned(host)
    creds = credentials()
    with sqlite3.connect(f"file:{CONFIG / 'panel.db'}?mode=ro", uri=True) as db:
        row = db.execute("SELECT vk_hash FROM wdtt_users WHERE password=?", (creds["vpn_password"],)).fetchone()
    if not row or not row[0]:
        raise ProvisionError("VK hashes have not been configured")
    hashes = validate_hashes(row[0].split(","))
    draft = json.loads((STATE / "profile-draft.json").read_text())
    return {"name": draft["name"], "peer": f"{endpoint}:56000", "password": creds["vpn_password"],
            "hashes": hashes, "workers": 30, "mode": "wg"}


def user_hash_update(user, password, hashes):
    # The upstream API is a full update, not a PATCH. Retain all limits and
    # ports. Omit device_ids/device_id so a concurrently bound device survives.
    fields = ("max_devices", "comment", "expires_at", "total_gb", "max_down_mbps",
              "max_up_mbps", "active", "ports")
    if any(key not in user for key in fields):
        raise ProvisionError("Unexpected user schema; no changes applied")
    current = user.get("vk_hash", "") or ""
    if current and current.split(",") != hashes:
        raise ProvisionError("This user already has different VK hashes; no changes applied")
    return {**{key: user[key] for key in fields}, "old_password": password,
            "password": password, "vk_hash": ",".join(hashes)}


def finish(host, endpoint, hashes):
    require_owned(host)
    validate_hashes(hashes)
    with open(STATE / "lock", "a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ProvisionError("Installation is still running") from None
        creds = credentials()
        jar = http.cookiejar.CookieJar()
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(jar))

        def api(path, payload=None):
            headers = {"Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest"}
            csrf = next((c.value for c in jar if c.name == "wdtt-csrf"), None)
            if csrf:
                headers["X-CSRF-Token"] = csrf
            request = urllib.request.Request("http://127.0.0.1:2860/wdtt/" + path,
                data=None if payload is None else json.dumps(payload).encode(), headers=headers)
            with opener.open(request, timeout=15) as response:
                result = json.load(response)
            if not result.get("success"):
                raise ProvisionError("Local panel operation failed")
            return result.get("obj")

        api("login", {"username": creds["panel_user"], "password": creds["panel_password"]})
        users = api("panel/api/users")["users"]
        user = next((u for u in users if u.get("password_key") == creds["vpn_password"]), None)
        if not user:
            raise ProvisionError("Dedicated VPN user is missing; no changes applied")
        payload = user_hash_update(user, creds["vpn_password"], hashes)
        if user.get("vk_hash") != payload["vk_hash"]:
            api("panel/api/users/update", payload)
        profile = profile_result(host, endpoint)
        if profile["hashes"] != hashes:
            raise ProvisionError("VK hashes were not retained")
        checks = verify(creds)
        # Do not print the intermediate status before the single JSON response.
        previous = json.loads((STATE / "status.json").read_text()) if (STATE / "status.json").exists() else {}
        write_json(STATE / "status.json", {**previous, "schema": 2, "stage": "server_ready", "version": VERSION,
            "updated_at": int(time.time()), "checks": checks, "vpn_end_to_end_verified": False})
        return profile


def provision(host, endpoint, name):
    report = preflight(host)
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    os.chmod(STATE, 0o700)
    with open(STATE / "lock", "a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ProvisionError("Another provisioning job is already running") from None
        if not (STATE / "manifest.json").exists():
            write_json(STATE / "manifest.json", {"owner": OWNER, "version": VERSION,
                                                "host": host, "sha256": ASSET_SHA256})
        try:
            status("preflight", checks=report, system=report)
            if not (STATE / "dependencies.ok").exists():
                status("dependencies")
                run("apt-get", "-o", "DPkg::Lock::Timeout=120", "update", timeout=600, capture=False)
                run("apt-get", "-o", "DPkg::Lock::Timeout=120", "install", "-y", "--no-install-recommends",
                    "ca-certificates", "curl", "iproute2", "iptables", "python3-bcrypt", "wireguard-tools",
                    timeout=900, capture=False)
                atomic_write(STATE / "dependencies.ok", "ok\n")
            status("download")
            install_binary()
            creds = credentials()
            status("configure")
            seed_configs(endpoint, name, creds)
            NETWORK.parent.mkdir(mode=0o755, parents=True, exist_ok=True)
            atomic_write(NETWORK, NETWORK_SCRIPT, 0o755)
            atomic_write(UNIT, SERVICE, 0o644)
            # Apply our narrowly scoped guards on resume too; --now below does
            # not rerun ExecStartPre when the VPN is already running.
            run(str(NETWORK))
            run("systemctl", "daemon-reload")
            # start, not restart: a resumed job must not interrupt a running VPN.
            status("starting")
            run("systemctl", "enable", "--now", "wdtt.service")
            ensure_guest_stats_service()
            health = None
            http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            for _ in range(30):
                try:
                    with http.open("http://127.0.0.1:2861/health", timeout=2) as response:
                        health = json.load(response)
                    if health.get("ok") and health.get("vpn_active"):
                        break
                except (OSError, ValueError):
                    pass
                time.sleep(1)
            else:
                raise ProvisionError("VPN service did not become healthy; inspect its root-only journal")
            status("verify")
            wait_management_ports()
            result = {**runtime_checks(), **verify(creds)}
            if not (STATE / "profile-draft.json").exists():
                write_json(STATE / "profile-draft.json", {"name": name, "peer": f"{endpoint}:56000",
                    "password": creds["vpn_password"], "mode": "wg", "hashes": [], "workers": 30})
            status("server_ready" if result["hashes_configured"] else "needs_vk",
                   checks=result, vpn_end_to_end_verified=False)
        except Exception as error:
            # Never serialize HTTP bodies, command output or credential objects.
            message = str(error) if isinstance(error, ProvisionError) else type(error).__name__
            prior = json.loads((STATE / "status.json").read_text())
            status("failed", error_code=failure_code(error), failed_stage=prior.get("stage"))
            raise


class LocalPanel:
    """Authenticated loopback-only API. Never return panel credentials or bodies."""
    def __init__(self, creds):
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}),
                                                  urllib.request.HTTPCookieProcessor(self.jar))
        self.call("login", {"username": creds["panel_user"], "password": creds["panel_password"]})

    def call(self, path, payload=None):
        headers = {"Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest"}
        csrf = next((c.value for c in self.jar if c.name == "wdtt-csrf"), None)
        if csrf:
            headers["X-CSRF-Token"] = csrf
        req = urllib.request.Request("http://127.0.0.1:2860/wdtt/" + path,
            data=None if payload is None else json.dumps(payload).encode(), headers=headers)
        with self.opener.open(req, timeout=15) as response:
            result = json.load(response)
        if not result.get("success"):
            raise ProvisionError("Local panel operation failed")
        return result.get("obj")


def check_vk_broker(endpoint):
    endpoint = validate_endpoint(endpoint)
    context = ssl.create_default_context()
    try:
        with socket.create_connection((endpoint, 8443), timeout=5) as raw:
            with context.wrap_socket(raw, server_hostname=endpoint) as conn:
                request = b"GET /v1/vk HTTP/1.1\r\nHost: " + endpoint.encode() + b"\r\nConnection: close\r\n\r\n"
                conn.sendall(request)
                response = conn.recv(256)
        return response.startswith(b"HTTP/") and (b" 405 " in response or b" 400 " in response)
    except (OSError, ssl.SSLError, ValueError):
        return False


def server_vk_session(host, endpoint, request):
    # Readiness only. Creating a guest never provisions or replaces a VK login.
    require_owned(host)
    status = LocalPanel(credentials()).call("panel/api/vk/server-session", {"operation": "check"})
    ready = isinstance(status, dict) and status.get("ready") is True
    return {"ready": ready, "reachable": ready and check_vk_broker(endpoint)}


def guest_read_db():
    database = CONFIG / "panel.db"
    if database.is_symlink():
        raise ProvisionError("Refusing a symlink at a managed path")
    return sqlite3.connect(f"file:{database}?mode=ro", uri=True, timeout=10)


def guest_catalog_query(db):
    columns = {row[1] for row in db.execute("PRAGMA table_info(shadowlink_vk_catalog)")}
    if not {"hash", "approved"} <= columns:
        raise ProvisionError("Guest management server update required")
    sql = "SELECT hash FROM shadowlink_vk_catalog WHERE approved=1"
    if {"checked_at", "check_code"} <= columns:
        sql += " AND NOT (checked_at>0 AND check_code='room_unavailable')"
    return sql


def guest_catalog_page(offset):
    # Only the approved room identifiers, never claims, targets or device IDs.
    with guest_read_db() as db:
        rows = db.execute(guest_catalog_query(db) + " ORDER BY hash LIMIT 51 OFFSET ?", (offset,)).fetchall()
        return {"hashes": [row[0] for row in rows[:50]], "more": len(rows) > 50}


def validate_guest_source(source, hashes, link=None):
    if source not in ("personal", "provided", "server", "catalog", "workspace"):
        raise ProvisionError("Invalid VK source")
    if source in ("provided", "catalog"):
        if (not isinstance(hashes, list) or not 1 <= len(hashes) <= 10 or
                any(not isinstance(h, str) or not re.fullmatch(r"[A-Za-z0-9_-]{8,512}", h) for h in hashes)
                or len(set(hashes)) != len(hashes)):
            raise ProvisionError("Invalid VK source")
    elif hashes != []:
        raise ProvisionError("Invalid VK source")
    if link is not None and (source != "workspace" or not isinstance(link, str) or
                             (link.strip() and not re.fullmatch(r"https://calls\.myteam\.mail\.ru/join/[A-Za-z0-9_-]{1,256}", link.strip()))):
        raise ProvisionError("Invalid VK source")


def guest_invitation_settings(password, spec):
    # Assignments may have changed on another administrator device after creation.
    with guest_read_db() as db:
        db.execute("BEGIN")
        tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        row = db.execute("SELECT vk_hash FROM wdtt_users WHERE password=?", (password,)).fetchone()
        if not row:
            raise ProvisionError("Guest access not found")
        hashes = [h.strip() for h in (row[0] or "").split(",") if h.strip()]
        source = spec.get("vkSource") or ("provided" if hashes else "personal")
        if "shadowlink_vk_sources" in tables:
            assigned = db.execute("SELECT source FROM shadowlink_vk_sources WHERE password=?", (password,)).fetchone()
            if assigned:
                source = assigned[0]
        link = None
        if source == "catalog":
            row = db.execute("SELECT hashes FROM shadowlink_vk_catalog_users WHERE password=?", (password,)).fetchone()
            hashes = json.loads(row[0]) if row else []
        elif source != "provided":
            hashes = []
        if source == "workspace":
            if "shadowlink_workspace_links" in tables:
                row = db.execute("SELECT link FROM shadowlink_workspace_links WHERE password=?", (password,)).fetchone()
                link = row[0] if row else None
            else:
                link = spec.get("workspaceCallLink")
        validate_guest_source(source, hashes, link)
        return source, hashes, link


def validate_guest_request(request):
    if not isinstance(request, dict):
        raise ProvisionError("Invalid guest request")
    operation = request.get("operation")
    if operation == "catalog":
        offset = request.get("catalogOffset", 0)
        if type(offset) is not int or not 0 <= offset <= 1000000:
            raise ProvisionError("Invalid guest request")
        return
    if operation not in ("list", "create", "export", "revoke", "pause", "resume", "disconnect", "quota", "settings", "detach", "reset", "delete"):
        raise ProvisionError("Invalid guest operation")
    if operation != "list" and not re.fullmatch(r"[a-fA-F0-9-]{36}", str(request.get("id", ""))):
        raise ProvisionError("Invalid invitation ID")
    if operation in ("create", "quota", "settings"):
        limit = request.get("traffic_limit_bytes", 0 if operation == "create" else None)
        if type(limit) is not int or not 0 <= limit <= 100000 * 1024**3:
            raise ProvisionError("Invalid traffic limit")
        if type(request.get("resume_access", False)) is not bool:
            raise ProvisionError("Invalid access state")
    if operation in ("create", "settings"):
        for key in ("download_mbps", "upload_mbps"):
            speed = request.get(key, 0 if operation == "create" else None)
            if type(speed) not in (int, float) or not 0 <= speed <= 10000:
                raise ProvisionError("Invalid speed limit")
        slots, expiry = request.get("max_devices"), request.get("expires_at")
        if type(slots) is not int or not 1 <= slots <= 20 or type(expiry) is not int or not 0 <= expiry <= 4102444800:
            raise ProvisionError("Invalid guest limits")
    if operation in ("pause", "resume", "disconnect") and (request.get("device_id") or request.get("resume_access")):
        raise ProvisionError("Invalid guest operation")
    if operation in ("detach", "reset", "delete", "disconnect"):
        if not re.fullmatch(r"[a-fA-F0-9-]{36}", str(request.get("mutation_id", ""))):
            raise ProvisionError("Invalid mutation ID")
    if operation == "detach":
        device = request.get("device_id")
        if not isinstance(device, str) or not 1 <= len(device) <= 256 or any(ord(c) < 32 for c in device):
            raise ProvisionError("Invalid device ID")
    if operation == "create":
        label = request.get("label")
        if not isinstance(label, str) or not label.strip() or len(label) > 60 or any(ord(c) < 32 for c in label):
            raise ProvisionError("Invalid guest name")
        slots, expiry = request.get("max_devices"), request.get("expires_at")
        if type(slots) is not int or not 1 <= slots <= 20 or type(expiry) is not int or expiry < 0:
            raise ProvisionError("Invalid guest limits")
        hashes = request.get("hashes", [])
        source = request.get("vkSource", "provided" if hashes else "personal")
        validate_guest_source(source, hashes, request.get("workspaceCallLink"))


def guest_hot_reload(creds):
    # Unlike the panel's users/add API, this endpoint NEVER falls back to a
    # full VPN restart. Failure stays visible and the same request is retryable.
    req = urllib.request.Request("http://127.0.0.1:2861/admin/reload", data=b"{}",
        headers={"Content-Type": "application/json", "X-WDTT-Admin-Token": creds["session_key"]})
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(req, timeout=15) as response:
        if response.status != 200:
            raise ProvisionError("Guest hot reload failed; VPN was not restarted")


def guest_write(creds, password, spec=None):
    # Pinned WDTT 1.5.76 schema. A transaction touches ONE dedicated guest;
    # never replace the database or reset device bindings/traffic counters.
    if password in (creds["main_password"], creds["vpn_password"]):
        raise ProvisionError("Owner access is protected")
    database = CONFIG / "panel.db"
    if database.is_symlink():
        raise ProvisionError("Refusing a symlink at a managed path")
    with sqlite3.connect(f"file:{database}?mode=rw", uri=True, timeout=10) as db:
        db.execute("BEGIN IMMEDIATE")
        if spec is not None:
            source = spec.get("vkSource") or ("provided" if spec["hashes"] else "personal")
            if source == "catalog":
                query = guest_catalog_query(db) + " AND hash=?"
                if not all(db.execute(query, (h,)).fetchone() for h in spec["hashes"]):
                    raise ProvisionError("Catalog room is not approved")
                db.execute("INSERT INTO shadowlink_vk_catalog_users(password,hashes) VALUES(?,?)",
                           (password, json.dumps(spec["hashes"], separators=(",", ":"))))
            limit = db.execute("SELECT max_users FROM wdtt_inbound WHERE id=1").fetchone()
            # Match WDTT's countActivePasswords: disabling is reversible and
            # does not release a password slot; expiration does.
            count = db.execute("SELECT COUNT(*) FROM wdtt_users WHERE expires_at=0 OR expires_at>?", (int(time.time()),)).fetchone()[0]
            if not limit or limit[0] < 1 or count >= limit[0]:
                raise ProvisionError("Server user limit reached")
            db.execute("INSERT INTO wdtt_users (password,max_devices,expires_at,comment,vk_hash,sub_id,total_bytes,max_down_mbps,max_up_mbps) VALUES (?,?,?,?,?,?,?,?,?)",
                (password, spec["max_devices"], spec["expires_at"], spec["label"], ",".join(spec["hashes"]), secrets.token_urlsafe(18), spec.get("traffic_limit_bytes", 0),
                 spec.get("download_mbps", 0) / 8, spec.get("upload_mbps", 0) / 8))
            db.execute("CREATE TABLE IF NOT EXISTS shadowlink_vk_sources(password TEXT PRIMARY KEY,source TEXT NOT NULL)")
            db.execute("INSERT INTO shadowlink_vk_sources(password,source) VALUES(?,?)", (password, source))
            db.execute("CREATE TABLE IF NOT EXISTS shadowlink_workspace_links(password TEXT PRIMARY KEY,link TEXT NOT NULL)")
            if source == "workspace" and spec.get("workspaceCallLink"):
                db.execute("INSERT INTO shadowlink_workspace_links(password,link) VALUES(?,?)", (password, spec["workspaceCallLink"]))
        else:
            if db.execute("UPDATE wdtt_users SET is_deactivated=1 WHERE password=?", (password,)).rowcount != 1:
                raise ProvisionError("Guest access not found")
        if db.execute("UPDATE wdtt_global SET users_rev=users_rev+1 WHERE id=1").rowcount != 1:
            raise ProvisionError("Unexpected user schema; no changes applied")


def guest_traffic(user):
    # Numeric allowlist only. Missing/invalid counters are NOT zero usage;
    # total_bytes in WDTT is the quota, not consumed traffic.
    def counter(key):
        value = user.get(key) if user else None
        return value if type(value) is int and 0 <= value <= 2**63 - 1 else None
    return {"upload_bytes": counter("up_bytes"), "download_bytes": counter("down_bytes"),
            "traffic_limit_bytes": counter("total_bytes")}


def guest_set_quota(creds, password, user, limit, resume=False, changes=None, device_ids=None):
    # The native admin operation keeps LIVE counters under the server mutex.
    # A SQL update + users_rev bump would instead trust older disk counters.
    # Never use the panel update fallback: it may restart the entire VPN.
    if password in (creds["main_password"], creds["vpn_password"]):
        raise ProvisionError("Owner access is protected")
    fields = ("max_devices", "comment", "expires_at", "max_down_mbps", "max_up_mbps", "active", "ports", "vk_hash")
    if any(key not in user for key in fields):
        raise ProvisionError("Unexpected user schema; no changes applied")
    expiry = (changes or {}).get("expires_at", user["expires_at"])
    if resume and expiry and expiry <= time.time():
        raise ProvisionError("Guest access is inactive")
    payload = {**{key: user[key] for key in fields}, "old_password": password,
               "password": password, "total_gb": limit / 1024**3, "active": user["active"] or resume}
    if changes:
        payload.update(changes)
    # Keep active for legacy servers. New servers preserve the live pause
    # unless the administrator explicitly requests a change.
    payload["access_action"] = "resume" if resume else "preserve"
    if changes and changes.get("active") is False:
        payload["access_action"] = "pause"
    if device_ids is not None:
        payload["device_ids"] = device_ids
    # Device IDs deliberately omitted, so bindings made since the read survive.
    request = urllib.request.Request("http://127.0.0.1:2861/admin/users/update",
        data=json.dumps(payload).encode(), headers={"Content-Type": "application/json", "X-WDTT-Admin-Token": creds["session_key"]})
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(request, timeout=15) as response:
        if response.status != 200 or json.loads(response.read(8192)).get("ok") is not True:
            raise ProvisionError("Guest quota update was not confirmed")


def guest_devices(user, devices):
    """Only this guest's bound IDs and tunnel IPs; never keys or other users."""
    if not user or not isinstance(user.get("device_ids"), list):
        return None
    ips = {d.get("device_id"): d.get("ip") for d in devices if isinstance(d, dict)}
    result = []
    for identifier in user["device_ids"]:
        if not isinstance(identifier, str) or not 1 <= len(identifier) <= 256:
            raise ProvisionError("Unexpected user schema; no changes applied")
        ip = ips.get(identifier)
        try:
            ip = str(ipaddress.ip_address(ip)) if ip else None
        except ValueError:
            ip = None
        result.append({"id": identifier, "ip": ip})
    return result


def guest_mutations_supported(creds, require_delete=False, require_feature=None, features_out=None):
    request = urllib.request.Request("http://127.0.0.1:2861/admin/shadowlink/guests",
        headers={"X-WDTT-Admin-Token": creds["session_key"]})
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=3) as response:
            result = json.loads(response.read(8192))
            base = response.status == 200 and result.get("ok") is True and result.get("msg") == "guest-mutations-v1"
            features = result.get("features")
            if not isinstance(features, list) or not all(isinstance(item, str) for item in features):
                features = []
            if base and features_out is not None:
                features_out.update(features)
            return base and (not require_delete or "delete" in features) and (not require_feature or require_feature in features)
    except (OSError, ValueError):
        return False


def guest_mutate(creds, password, request):
    """Atomic native operation with durable receipts, never SQL/reset fallback."""
    if password in (creds["main_password"], creds["vpn_password"]):
        raise ProvisionError("Owner access is protected")
    if not guest_mutations_supported(creds, require_delete=request["operation"] == "delete",
                                     require_feature="disconnect_preserves_access" if request["operation"] == "disconnect" else None):
        raise ProvisionError("Guest management server update required")
    payload = {"operation": request["operation"], "password": password,
               "mutation_id": request["mutation_id"].lower(), "device_id": request.get("device_id", "")}
    req = urllib.request.Request("http://127.0.0.1:2861/admin/shadowlink/guests", data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json", "X-WDTT-Admin-Token": creds["session_key"]})
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=15) as response:
        if response.status != 200 or json.loads(response.read(8192)).get("ok") is not True:
            raise ProvisionError("Guest mutation was not confirmed")
    return {"updated": True}


def manage_guests(host, endpoint, request):
    """Only users minted here are mutable. Owner/admin are never targeted.

    Persist the idempotency record BEFORE the panel write. A lost SSH response
    can be retried using the same ID/password, even after an app restart.
    """
    require_owned(host)
    validate_guest_request(request)
    with open(STATE / "lock", "a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ProvisionError("Installation or another guest operation is running") from None
        creds = credentials()
        if request["operation"] == "catalog":
            if not guest_mutations_supported(creds, require_feature="vk_catalog"):
                raise ProvisionError("Guest management server update required")
            return guest_catalog_page(request.get("catalogOffset", 0))
        panel = LocalPanel(creds)
        path = STATE / "guests.json"
        records = json.loads(path.read_text()) if path.exists() else {}
        operation = request["operation"]
        identifier = request.get("id", "").lower()
        if operation == "create":
            specification = {k: request[k] for k in ("label", "max_devices", "expires_at")}
            specification["hashes"] = request.get("hashes", [])
            source = request.get("vkSource") or ("provided" if specification["hashes"] else "personal")
            if "vkSource" in request:
                specification["vkSource"] = source
            if source == "workspace":
                specification["workspaceCallLink"] = (request.get("workspaceCallLink") or "").strip() or None
            specification["traffic_limit_bytes"] = request.get("traffic_limit_bytes", 0)
            specification["download_mbps"] = request.get("download_mbps", 0)
            specification["upload_mbps"] = request.get("upload_mbps", 0)
            if identifier in records:
                old_spec = {"traffic_limit_bytes": 0, "download_mbps": 0, "upload_mbps": 0, **records[identifier]["spec"]}
                old_source = old_spec.get("vkSource", "provided" if old_spec["hashes"] else "personal")
                if ({**old_spec, "vkSource": old_source} != {**specification, "vkSource": source}
                        or records[identifier].get("revoked")):
                    raise ProvisionError("Invitation already exists with different settings")
            else:
                if len(records) >= 500:
                    raise ProvisionError("Invitation library limit reached")
                feature = {"workspace": "workspace", "catalog": "vk_catalog", "server": "vk_server"}.get(source)
                if feature and not guest_mutations_supported(creds, require_feature=feature):
                    raise ProvisionError("Guest management server update required")
                if source == "server":
                    state = server_vk_session(host, endpoint, {"operation": "check"})
                    if not state["ready"]:
                        raise ProvisionError("Server VK is not ready")
                    if not state["reachable"]:
                        raise ProvisionError("VK broker is unavailable")
                if source == "catalog":
                    if not check_vk_broker(endpoint):
                        raise ProvisionError("VK broker is unavailable")
                    with guest_read_db() as db:
                        query = guest_catalog_query(db) + " AND hash=?"
                        if not all(db.execute(query, (h,)).fetchone() for h in specification["hashes"]):
                            raise ProvisionError("Catalog room is not approved")
                records[identifier] = {"spec": specification, "password": secrets.token_hex(24),
                                       "stats_token": secrets.token_urlsafe(32),
                                       "created_at": int(time.time()), "confirmed": False, "revoked": False}
                write_json(path, records)
        snapshot = panel.call("panel/api/users")
        users = snapshot["users"]
        by_password = {u["password_key"]: u for u in users}
        if operation != "list":
            record = records.get(identifier)
            if operation == "delete" and record and record.get("deleted"):
                return {"updated": True, "deleted": True}
            if operation == "revoke" and record is None:
                # The request may have been cancelled before its checkpoint.
                # Keep a tombstone so a delayed create cannot resurrect it.
                if len(records) >= 500:
                    raise ProvisionError("Invitation library limit reached")
                records[identifier] = {"spec": {"label": "", "max_devices": 0, "expires_at": 0, "hashes": []},
                    "password": "", "created_at": int(time.time()), "confirmed": False,
                    "revoked": True, "cancelled_before_create": True}
                write_json(path, records)
                return {"revoked": True}
            if not record or record["password"] in (creds["main_password"], creds["vpn_password"]):
                raise ProvisionError("Guest access not found")
            password = record["password"]
            if operation in ("create", "export") and not record.get("stats_token"):
                record["stats_token"] = secrets.token_urlsafe(32)
                write_json(path, records)
            user = by_password.get(password)
            if operation == "delete":
                if user:
                    guest_mutate(creds, password, request)
                # Keep only a root-owned replay tombstone. The VPN row, device
                # bindings, hashes, stats token and user metadata are gone.
                records[identifier] = {"password": password, "deleted": True,
                    "delete_mutation_id": request["mutation_id"].lower(), "deleted_at": int(time.time())}
                write_json(path, records)
                return {"updated": True, "deleted": True}
            if operation == "create" and not user:
                if record["confirmed"]:
                    raise ProvisionError("Guest was removed; create a new invitation")
                spec = record["spec"]
                guest_write(creds, password, spec)
                users = panel.call("panel/api/users")["users"]
                by_password = {u["password_key"]: u for u in users}
                user = by_password.get(password)
            if operation == "revoke" and not user and not record["confirmed"]:
                # The checkpoint can exist even if the insert failed (e.g.
                # server capacity). Revoke that never-created invitation so
                # the owner can abandon it and create a different one.
                record["revoked"] = True
                record["revocation_pending"] = False
                write_json(path, records)
                return {"revoked": True}
            if not user:
                raise ProvisionError("Guest access not found")
            if operation in ("quota", "settings", "detach", "reset", "pause", "resume", "disconnect"):
                if not record["confirmed"] or record.get("revoked") or record.get("revocation_pending"):
                    raise ProvisionError("Guest access is inactive")
            if operation == "disconnect":
                if user.get("active") is not True:
                    raise ProvisionError("Guest access is inactive")
                return {**guest_mutate(creds, password, request), "disconnected": True}
            if operation in ("pause", "resume"):
                resume = operation == "resume"
                traffic = guest_traffic(user)
                limit = traffic["traffic_limit_bytes"]
                if limit is None:
                    raise ProvisionError("Guest settings update was not confirmed")
                if resume and limit and (traffic["upload_bytes"] is None or traffic["download_bytes"] is None or
                                         traffic["upload_bytes"] + traffic["download_bytes"] >= limit):
                    raise ProvisionError("Guest traffic limit reached")
                if not resume and not user.get("active") and not record.get("paused"):
                    raise ProvisionError("Guest access is inactive")
                # Reuse the fresh panel row under the guest lock so a stale
                # card cannot restore obsolete limits or device assignments.
                guest_set_quota(creds, password, user, limit, resume=resume,
                                changes=None if resume else {"active": False})
                fresh = panel.call("panel/api/users")["users"]
                updated = next((u for u in fresh if u["password_key"] == password), None)
                if not updated or updated.get("access_enabled", updated.get("active")) is not resume:
                    raise ProvisionError("Guest settings update was not confirmed")
                record["paused"] = not resume
                write_json(path, records)
                return {"updated": True, "paused": not resume}
            if operation in ("reset", "detach"):
                return guest_mutate(creds, password, request)
            if operation in ("quota", "settings"):
                limit = request["traffic_limit_bytes"]
                changes = None
                if operation == "settings":
                    if request["max_devices"] < user.get("devices_bound", 0):
                        raise ProvisionError("Detach extra devices first")
                    # Upstream stores MB/s, NOT Mbit/s despite the JSON names.
                    changes = {"max_devices": request["max_devices"], "expires_at": request["expires_at"],
                               "max_down_mbps": request["download_mbps"] / 8, "max_up_mbps": request["upload_mbps"] / 8}
                guest_set_quota(creds, password, user, limit, request.get("resume_access", False), changes=changes)
                fresh = panel.call("panel/api/users")["users"]
                updated = next((u for u in fresh if u["password_key"] == password), None)
                if not updated or guest_traffic(updated)["traffic_limit_bytes"] != limit:
                    raise ProvisionError("Guest quota update was not confirmed")
                if changes and any(updated.get(k) != v for k, v in changes.items()):
                    raise ProvisionError("Guest settings update was not confirmed")
                if request.get("resume_access"):
                    record["paused"] = False
                    write_json(path, records)
                return {"updated": True, "traffic_limit_bytes": limit}
            if operation == "revoke":
                record["revocation_pending"] = True
                write_json(path, records)
                guest_write(creds, password)
                guest_hot_reload(creds)
                fresh = panel.call("panel/api/users")["users"]
                user = next((u for u in fresh if u["password_key"] == password), None)
                if not user or user.get("active"):
                    raise ProvisionError("Guest revocation was not confirmed")
                record["revoked"] = True
                record["revocation_pending"] = False
                write_json(path, records)
                return {"revoked": True}
            if record.get("revoked") or record.get("revocation_pending") or not user.get("active"):
                raise ProvisionError("Guest access is inactive")
            if not record["confirmed"]:
                guest_hot_reload(creds)
            record["confirmed"] = True
            write_json(path, records)
            # Export ONLY the guest password; never owner/admin credentials,
            # SSH access, cookies, device identity, or other people's hashes.
            spec = record["spec"]
            source, hashes, link = guest_invitation_settings(password, spec)
            return {"name": spec["label"], "peer": f"{endpoint}:56000", "password": password, "invitationID": identifier,
                    "hashes": hashes, "vkSource": source, "workspaceCallLink": link,
                    "serverVKURL": f"https://{endpoint}:8443/v1/vk" if source in ("personal", "server", "catalog") else None,
                    "statsToken": record["stats_token"], "workers": 30, "mode": "wg"}
        result = []
        features = set()
        mutations_supported = guest_mutations_supported(creds, features_out=features)
        delete_supported = mutations_supported and "delete" in features
        with guest_read_db() as db:
            sources = dict(db.execute("SELECT password,source FROM shadowlink_vk_sources")) if db.execute(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='shadowlink_vk_sources'").fetchone() else {}
        for identifier, record in records.items():
            if record.get("cancelled_before_create") or record.get("deleted"):
                continue
            if record["password"] in (creds["main_password"], creds["vpn_password"]):
                continue
            user = by_password.get(record["password"])
            paused = bool(user and not user.get("active") and not record.get("revoked") and
                          (user.get("access_enabled") is False if "access_enabled" in user else record.get("paused")))
            spec = record["spec"]
            source = sources.get(record["password"]) or spec.get("vkSource") or ("provided" if spec["hashes"] else "personal")
            result.append({"id": identifier, "name": spec["label"], "vkSource": source,
                "paused": paused,
                "disconnect_supported": mutations_supported and "disconnect_preserves_access" in features,
                "max_devices": user.get("max_devices", 0) if user else record["spec"]["max_devices"],
                "devices_bound": user.get("devices_bound", 0) if user else 0,
                "expires_at": user.get("expires_at", 0) if user else record["spec"]["expires_at"],
                "active": bool(user and user.get("active") and not record.get("revoked")),
                "online": bool(user and user.get("online")),
                "pending": not record.get("revoked") and (not record["confirmed"] or bool(record.get("revocation_pending"))),
                "personal_vk": source == "personal", "revoked": bool(record.get("revoked")),
                "download_mbps": user["max_down_mbps"] * 8 if user and type(user.get("max_down_mbps")) in (int, float) else None,
                "upload_mbps": user["max_up_mbps"] * 8 if user and type(user.get("max_up_mbps")) in (int, float) else None,
                "mutations_supported": mutations_supported,
                "delete_supported": delete_supported,
                "devices": guest_devices(user, snapshot.get("devices", [])), **guest_traffic(user)})
        return {"users": result}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True)
    parser.add_argument("--endpoint", default="")
    parser.add_argument("--name", default="My qWDTT server")
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--check", action="store_true", help="read-only preflight")
    action.add_argument("--status", action="store_true", help="read installation status")
    action.add_argument("--profile", action="store_true", help="read finished VPN profile over SSH")
    action.add_argument("--finish", action="store_true", help="bind hashes supplied as JSON on stdin")
    action.add_argument("--guests", action="store_true", help="manage dedicated guest access; JSON on stdin")
    action.add_argument("--update", action="store_true", help="explicit pinned server update")
    action.add_argument("--recover-update", action="store_true", help="recover interrupted update only")
    args = parser.parse_args()
    try:
        endpoint = validate_endpoint(args.endpoint or args.host)
        if len(args.name) > 80 or any(ord(char) < 32 for char in args.name):
            raise ProvisionError("Invalid server display name")
        if args.update:
            release.upgrade(release_api(), args.host)
            set_managed_endpoint(endpoint)
            ensure_guest_stats_service()
        elif args.recover_update:
            release.recover(release_api(), args.host)
            run('systemctl', 'disable', 'qwdtt-update.service')
        elif args.check:
            print(json.dumps(preflight(args.host)))
        elif args.status:
            print(json.dumps(read_status(args.host)))
        elif args.profile:
            verify(credentials())
            print(json.dumps(profile_result(args.host, endpoint)))
        elif args.guests:
            ensure_guest_stats_service()
            raw = sys.stdin.read(8193)
            if len(raw) > 8192:
                raise ProvisionError("Guest request is too large")
            print(json.dumps(manage_guests(args.host, endpoint, json.loads(raw))))
        elif args.finish:
            raw = sys.stdin.read(4097)
            if len(raw) > 4096:
                raise ProvisionError("Hash request is too large")
            print(json.dumps(finish(args.host, endpoint, json.loads(raw))))
        else:
            provision(args.host, endpoint, args.name)
    except Exception as error:
        message = str(error) if isinstance(error, ProvisionError) else type(error).__name__
        print(json.dumps({"error": message, "error_code": failure_code(error)}), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
