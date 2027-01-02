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

VERSION = '0.1.29-shadowlink'
SHA256 = '94fddc5da561a3cc8581c90ffa902e32f8d9a90abc5ccc92ccdb29fe81fd8911'
BUNDLE_SHA256 = 'cb07dcb60724faae453305700913b058a67a8f62ad135a9d264232643920bbc0'
SOURCE_SHA256 = '21b1f1da5ee063033597e43eb8f4e5b556f2510d9aef606bbc4b4e013217cab2'
SOURCE_COMMIT = '0d508cca78cdd84a48237211e5937bb00a3fa888'
SUPPORTED = {
    'v1.5.76': '01ec5e154cfac2b98acecb3e5c44806df3d2edb26a250d50919399448f9d41f0',
    '0.1.0-shadowlink': 'ccca2b2670759089c21874847689a7e3a946e89bbabada04eada0ae5b8b16aa8',
    '0.1.1-shadowlink': 'e24e04bcb16468fbee465d39c236a85e315d3a18a7436aade2d1280f2f52ceeb',
    '0.1.2-shadowlink': 'aed840d5a33cba807f77269d70e30f792ce13f57736cf8dc3fd90f1344162a69',
    '0.1.3-shadowlink': 'df99967846be1ae7fc47d4971f1e866921683eff2b847dbb31fccd1eda3cf23f',
    '0.1.4-shadowlink': '0c9ad66174442aa69e32b8173b884953786b11a0c8ca34c33c144c45db5a3e9d',
    '0.1.5-shadowlink': 'ead8e125c8452f1f535f08ac9f3daf4da6393e160e48299068ac45c49660dced',
    '0.1.6-shadowlink': 'c1fdef7a197d8f6b467879b62ce67c58aeac72a8cc32fb535652da6eea39810a',
    '0.1.7-shadowlink': 'e99e5d6796d393a8965db3e8cc9f4fbcc2b918d56c049f00bdeb9622e7095c35',
    '0.1.8-shadowlink': '2ebefc3c707bfbcef3019f8494844cd586ddd3e99c3384ec301cc888e6cfbf6f',
    '0.1.9-shadowlink': '132c67701f50cfccafa383e4dbd7290c87a90c7adf13b36b1f153734f4e31736',
    '0.1.10-shadowlink': '067677215556b02ece1d956b3a46789e3d460b0e521e2b9a7093ea40a7775674',
    '0.1.11-shadowlink': '121dd65862a05c307b008e3e0833b3dd2e932edee2fc53cf48ce19e600ae89ae',
    '0.1.12-shadowlink': '9b8e155cecbf101a17aaaa91a1851f0d3c661dd2edb7b953433b976e8e7bc3c5',
    '0.1.13-shadowlink': '673d980085fa778c592f57b58932fcd021db06182941a0b6a6081089924cd863',
    '0.1.14-shadowlink': '84693abd3e5bcbca269b04f6ad218b4831f05a0dd5afabd4eeee2c0a89a6d9ee',
    '0.1.15-shadowlink': '4661597f9075da15cd112923a74b0b45437ce848fe4a383073b9840977f429ca',
    '0.1.16-shadowlink': 'b38fff430acaafa5deb484a424d4055294b129015dd57d8c96d0f51ae1fcfaed',
    '0.1.17-shadowlink': '7f037ad479864348f5ad1f209b330caccee402bfacbea6fa57bfd2c9dcc1587b',
    '0.1.19-shadowlink': '1fe1c594999ea718ad3204042ffdab40b2f973bb58c7f81a8aad21b9cae60a95',
    '0.1.20-shadowlink': '7fc84746012ed1c8e8762a5662ced8b98f0f443543f1fac6f863f092315224c3',
    '0.1.21-shadowlink': 'a884b216a2947bfa9dfa84f4fe74276d06c3ffc8ca58b56b850428920fde2558',
    '0.1.22-shadowlink': 'ba7b8903077bbe40bd93e735ff8b96d648258ddcf1a1697e55b86e4b722aa45c',
    '0.1.23-shadowlink': '5ebeac657912cc92be56e4e4b158a1f188c9d3d9cd8c19b5f6b1da21d4c590ab',
    # Build 0.1.24 was deployed before the 0.1.25 updater. Keep its exact
    # receipt accepted so an app can perform the next pinned update in place.
    '0.1.24-shadowlink': '7f2512ab7a5a4a37e2cd4e4e1daa67f23500f16733820ddd4aa644c3659b7df5',
    '0.1.25-shadowlink': '7e9c83abc8bae7558fd4388364a34cfafd0069d8c2b83e5d38c46b3413bdad3a',
    '0.1.26-shadowlink': 'f48bd2142d8321520852e7b7939907c1739006e3d68ada899778607e8d767e9b',
    '0.1.27-shadowlink': '47bf6a2ace6daac849aeb7400c44e10c75b1fcfda9bf205c5fddbb7b53197522',
    '0.1.28-shadowlink': '65c2cb14882012d9694a2e3e17fe05476340200b6c377cfe9eb72dd45e024538',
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
    # paneldb.Store renumbers an unchanged device list densely on startup.
    # Compare relative order, not its incidental ordinal values; still reject
    # missing/reordered bindings and every other unexpected field change.
    old_bindings = before['wdtt_user_devices']
    new_bindings = after['wdtt_user_devices']
    for owner in {row['password'] for row in old_bindings}:
        old = [row for row in old_bindings if row['password'] == owner]
        ids = {row['device_id'] for row in old}
        new = [row for row in new_bindings if row['password'] == owner and row['device_id'] in ids]
        order = lambda rows: [r['device_id'] for r in sorted(rows, key=lambda r: (r.get('sort_order', 0), r['device_id']))]
        if order(old) != order(new):
            return False
    keys = {'wdtt_users': ('password',), 'wdtt_devices': ('device_id',),
            'wdtt_user_devices': ('password', 'device_id')}
    for table, old in before.items():
        index = {tuple(row[k] for k in keys[table]): row for row in after[table]}
        for row in old:
            new = index.get(tuple(row[k] for k in keys[table]))
            if new is None:
                return False
            for key, value in row.items():
                if table == 'wdtt_user_devices' and key == 'sort_order':
                    continue
                if table == 'wdtt_users' and key in ('up_bytes', 'down_bytes', 'last_seen_at'):
                    if new.get(key, -1) < value:
                        return False
                elif key != 'bound_at' and new.get(key) != value:
                    return False
    return True


def resume_dependents(api):
    # Requires=wdtt.service stops the existing statistics service with WDTT;
    # starting WDTT alone does not start reverse dependencies again.
    if api.GUEST_STATS_UNIT.is_file():
        api.run('systemctl', 'start', 'shadowlink-guest-stats.service')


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
    resume_dependents(api)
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
            resume_dependents(api)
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
                resume_dependents(api)
            raise


def recover(api, host):
    api.require_owned(host)
    with open(api.STATE / 'lock', 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        record = api.STATE / 'update-journal.json'
        journal = json.loads(record.read_text()) if record.exists() else {}
        if journal.get('phase') in ('prepared', 'replaced'):
            restore(api, journal)
