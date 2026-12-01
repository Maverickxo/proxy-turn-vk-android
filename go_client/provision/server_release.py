"""Pinned offline release and recoverable update for wizard-owned servers only.

No GitHub token, arbitrary URL or shell command is accepted from the phone.
The original ownership manifest stays untouched on an existing installation.
"""
import fcntl
import gzip
import hashlib
import io
import json
from pathlib import Path
import shutil
import sqlite3
import subprocess
import time

VERSION = '0.1.3-shadowlink'
SHA256 = 'df99967846be1ae7fc47d4971f1e866921683eff2b847dbb31fccd1eda3cf23f'
BUNDLE_SHA256 = '16760f0592ff8f23e75a3ebecfe459f49a8ecea1fcecba450072b2d3c360366c'
SOURCE_SHA256 = '601bb1a4b5f1937c1172286e63843579772c01e7b6e7b22e26d6bff627cdb1b5'
SOURCE_COMMIT = '1b60cfca8a8ffa915ce69846f5bbb04ecf813f5e'
SUPPORTED = {
    'v1.5.76': '01ec5e154cfac2b98acecb3e5c44806df3d2edb26a250d50919399448f9d41f0',
    '0.1.0-shadowlink': 'ccca2b2670759089c21874847689a7e3a946e89bbabada04eada0ae5b8b16aa8',
    '0.1.1-shadowlink': 'e24e04bcb16468fbee465d39c236a85e315d3a18a7436aade2d1280f2f52ceeb',
    '0.1.2-shadowlink': 'aed840d5a33cba807f77269d70e30f792ce13f57736cf8dc3fd90f1344162a69',
    VERSION: SHA256,
}


def installed(api):
    for name in ('release.json', 'manifest.json'):
        path = api.STATE / name
        if path.exists():
            pin = json.loads(path.read_text())
            if SUPPORTED.get(pin.get('version')) != pin.get('sha256') or not pin.get('sha256'):
                raise api.ProvisionError('Unknown installed release receipt')
            return {'version': pin['version'], 'sha256': pin['sha256']}
    return {'version': VERSION, 'sha256': SHA256}


def assets(api):
    return api.STATE / ('release-' + SHA256)


def stage(api, stream, sizes, host):
    if (not isinstance(sizes, list) or len(sizes) != 2 or
            any(type(n) is not int or not 0 < n <= 32 * 1024 * 1024 for n in sizes)):
        raise api.ProvisionError('Invalid bundled release size')
    parts = []
    for size, expected in zip(sizes, (BUNDLE_SHA256, SOURCE_SHA256)):
        data = stream.read(size)
        if len(data) != size or hashlib.sha256(data).hexdigest() != expected:
            raise api.ProvisionError('Release SHA256 mismatch; binary was NOT installed or executed')
        parts.append(data)
    if stream.read(1):
        raise api.ProvisionError('Unexpected bundled release data')
    with gzip.GzipFile(fileobj=io.BytesIO(parts[0])) as packed:
        binary = packed.read(64 * 1024 * 1024 + 1)
    if len(binary) > 64 * 1024 * 1024 or hashlib.sha256(binary).hexdigest() != SHA256:
        raise api.ProvisionError('Release SHA256 mismatch; binary was NOT installed or executed')
    api.preflight(host)
    api.STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    with open(api.STATE / 'lock', 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        target = assets(api)
        if target.is_symlink():
            raise api.ProvisionError('Refusing a symlink at a managed path')
        target.mkdir(mode=0o700, exist_ok=True)
        api.atomic_write(target / 'wdtt-linux-amd64', binary)
        api.atomic_write(target / 'wdtt-source.tar.gz', parts[1])
        if not (api.STATE / 'manifest.json').exists():
            api.write_json(api.STATE / 'manifest.json', {'owner': api.OWNER, 'version': VERSION,
                'host': host, 'sha256': SHA256})


def candidate(api):
    path = assets(api) / 'wdtt-linux-amd64'
    source = assets(api) / 'wdtt-source.tar.gz'
    if not path.is_file() or not source.is_file():
        raise api.ProvisionError('Bundled server release missing; retry from the updated app')
    if api.file_hash(path) != SHA256 or api.file_hash(source) != SOURCE_SHA256:
        raise api.ProvisionError('Release SHA256 mismatch; binary was NOT installed or executed')
    return path


def snapshot(api):
    with sqlite3.connect(f'file:{api.CONFIG / "panel.db"}?mode=ro', uri=True) as db:
        db.row_factory = sqlite3.Row
        if db.execute('PRAGMA integrity_check').fetchone()[0] != 'ok':
            raise api.ProvisionError('Database integrity check failed')
        return {table: [dict(row) for row in db.execute('SELECT * FROM ' + table)]
                for table in ('wdtt_users', 'wdtt_devices', 'wdtt_user_devices')}


def retained(before, after):
    keys = {'wdtt_users': ('password',), 'wdtt_devices': ('device_id',),
            'wdtt_user_devices': ('password', 'device_id')}
    for table, old in before.items():
        index = {tuple(row[k] for k in keys[table]): row for row in after[table]}
        for row in old:
            new = index.get(tuple(row[k] for k in keys[table]))
            if new is None:
                return False
            for key, value in row.items():
                if table == 'wdtt_users' and key in ('up_bytes', 'down_bytes', 'last_seen_at'):
                    if new.get(key, -1) < value:
                        return False
                elif key != 'bound_at' and new.get(key) != value:
                    return False
    return True


def wait_healthy(api, native):
    for _ in range(30):
        try:
            api.wait_management_ports(attempts=1)
            checks = {**api.runtime_checks(), **api.verify(api.credentials())}
            if all(checks.get(k) for k in ('service_active', 'vpn_health', 'panel_login', 'subscription_json', 'management_loopback_only')):
                if not native or api.guest_mutations_supported(api.credentials()):
                    return checks
        except Exception:
            pass
        time.sleep(1)
    raise api.ProvisionError('VPN service did not become healthy; inspect its root-only journal')


def restore(api, journal):
    backup = Path(journal['backup'])
    if backup.parent != api.STATE or not backup.name.startswith('update-backup-') or backup.is_symlink():
        raise api.ProvisionError('Invalid update backup')
    if api.file_hash(backup / 'wdtt-app') != journal['previous']['sha256']:
        raise api.ProvisionError('Invalid update backup')
    api.run('systemctl', 'stop', 'wdtt.service', timeout=45)
    # Keep a readable current DB (including any new device/traffic) if the
    # candidate retained all old state. Otherwise restore the consistent backup,
    # merging monotonic counters from the failed run without resetting anybody.
    current = None
    try:
        current = snapshot(api)
    except Exception:
        pass
    before = json.loads((backup / 'snapshot.json').read_text())
    if current is None or not retained(before, current):
        with sqlite3.connect(backup / 'config' / 'panel.db') as src, sqlite3.connect(api.CONFIG / 'panel.db') as dst:
            src.backup(dst)
            if current:
                for row in current['wdtt_users']:
                    dst.execute('UPDATE wdtt_users SET up_bytes=MAX(up_bytes,?),down_bytes=MAX(down_bytes,?),last_seen_at=MAX(last_seen_at,?) WHERE password=?',
                        (row['up_bytes'], row['down_bytes'], row['last_seen_at'], row['password']))
                dst.commit()
    api.atomic_write(api.BINARY, (backup / 'wdtt-app').read_bytes(), 0o755)
    api.write_json(api.STATE / 'release.json', journal['previous'])
    api.run('systemctl', 'start', 'wdtt.service', timeout=30)
    wait_healthy(api, journal['previous']['version'] == VERSION)
    api.write_json(api.STATE / 'upgrade-result.json', {'updated': False, 'rolled_back': True,
        'version': journal['previous']['version'], 'backup': str(backup)})
    api.write_json(api.STATE / 'update-journal.json', {**journal, 'phase': 'rolled_back'})


def upgrade(api, host):
    api.preflight(host)
    api.require_owned(host)
    with open(api.STATE / 'lock', 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        record = api.STATE / 'update-journal.json'
        old = json.loads(record.read_text()) if record.exists() else {}
        if old.get('phase') in ('prepared', 'replaced'):
            restore(api, old)
            return  # Interrupted attempt is recovered, never blindly replayed.
        previous = installed(api)
        if api.file_hash(api.BINARY) != previous['sha256']:
            raise api.ProvisionError('Installed binary changed; refusing to overwrite it')
        if previous['sha256'] == SHA256:
            wait_healthy(api, True)
            return
        binary = candidate(api)
        wait_healthy(api, False)
        backup = api.STATE / ('update-backup-' + time.strftime('%Y%m%d-%H%M%S') + '-' + str(time.time_ns()))
        backup.mkdir(mode=0o700)
        shutil.copy2(api.BINARY, backup / 'wdtt-app')
        # A consistent online backup + recovery journal must exist BEFORE
        # stopping the service, including if the updater is killed at that point.
        shutil.copytree(api.CONFIG, backup / 'config',
                        ignore=shutil.ignore_patterns('panel.db', 'panel.db-*'))
        with sqlite3.connect(api.CONFIG / 'panel.db') as src, sqlite3.connect(backup / 'config' / 'panel.db') as dst:
            src.backup(dst)
        api.write_json(backup / 'snapshot.json', snapshot(api))
        stopped = False
        journal = None
        try:
            journal = {'phase': 'prepared', 'previous': previous, 'backup': str(backup)}
            api.write_json(record, journal)
            api.run('systemctl', 'stop', 'wdtt.service', timeout=45)
            stopped = True
            with sqlite3.connect(api.CONFIG / 'panel.db') as src, sqlite3.connect(backup / 'config' / 'panel.db') as dst:
                src.backup(dst)
            before = snapshot(api)
            api.write_json(backup / 'snapshot.json', before)
            api.atomic_write(api.BINARY, binary.read_bytes(), 0o755)
            api.write_json(record, {**journal, 'phase': 'replaced'})
            api.run('systemctl', 'start', 'wdtt.service', timeout=30)
            wait_healthy(api, True)
            if not retained(before, snapshot(api)):
                raise api.ProvisionError('User state verification failed')
            api.write_json(api.STATE / 'release.json', {'version': VERSION, 'sha256': SHA256})
            api.write_json(api.STATE / 'upgrade-result.json', {'updated': True, 'rolled_back': False,
                'version': VERSION, 'backup': str(backup), 'user_state_retained': True})
            api.write_json(record, {**journal, 'phase': 'complete'})
        except Exception:
            if journal:
                restore(api, journal)
            elif stopped:
                api.run('systemctl', 'start', 'wdtt.service', timeout=30)
            raise


def recover(api, host):
    api.require_owned(host)
    with open(api.STATE / 'lock', 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        record = api.STATE / 'update-journal.json'
        journal = json.loads(record.read_text()) if record.exists() else {}
        if journal.get('phase') in ('prepared', 'replaced'):
            restore(api, journal)
