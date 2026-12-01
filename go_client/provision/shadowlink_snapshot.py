#!/usr/bin/env python3
"""Create, inspect and restore a bounded Shadow Link server snapshot.

The archive is intended to travel only through an authenticated SSH session.
It contains secrets and is therefore always created with mode 0600.  Release
binaries, provisioning receipts and SSH host keys are deliberately excluded:
the destination keeps its independently verified installation and identity.
"""

from __future__ import annotations

import argparse
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tarfile
import tempfile
import time
from typing import Callable, Dict, Iterable, Optional


SCHEMA = 1
MAX_ARCHIVE_BYTES = 128 * 1024 * 1024
MAX_MEMBER_BYTES = 64 * 1024 * 1024
MAX_MEMBERS = 16

WDTT_DIR = Path("/etc/wdtt")
XRAY_DIR = Path("/etc/wdtt-xray")
PROVISION_DIR = Path("/var/lib/qwdtt-provision")

# panel.db is copied through SQLite's online backup API.  The remaining files
# are immutable keys or small JSON records.  Logs, WAL/SHM files, release
# assets, status/history and provisioning ownership receipts do not migrate.
FILES = {
    "files/wdtt/panel.db": (WDTT_DIR / "panel.db", True),
    "files/wdtt/wg-keys.dat": (WDTT_DIR / "wg-keys.dat", False),
    "files/wdtt/dtls-cert.pem": (WDTT_DIR / "dtls-cert.pem", False),
    "files/wdtt/dtls-key.pem": (WDTT_DIR / "dtls-key.pem", False),
    "files/xray/config.json": (XRAY_DIR / "config.json", False),
    "files/provision/credentials.json": (PROVISION_DIR / "credentials.json", False),
    "files/provision/guests.json": (PROVISION_DIR / "guests.json", False),
}


class SnapshotError(RuntimeError):
    pass


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def require_regular(path: Path) -> None:
    if path.is_symlink() or not path.is_file():
        raise SnapshotError(f"managed file is missing or not regular: {path}")


def sqlite_copy(source: Path, destination: Path) -> None:
    require_regular(source)
    destination.parent.mkdir(parents=True, exist_ok=True)
    source_uri = f"file:{source}?mode=ro"
    deadline = time.monotonic() + 30

    def bounded_progress(_status: int, _remaining: int, _total: int) -> None:
        # sqlite3.Connection.backup() otherwise retries a busy source forever.
        # A migration must fail closed without leaving an invisible remote job.
        if time.monotonic() >= deadline:
            raise SnapshotError("database stayed busy while creating the snapshot")

    try:
        with closing(sqlite3.connect(source_uri, uri=True, timeout=10)) as src:
            with closing(sqlite3.connect(destination)) as dst:
                src.execute("PRAGMA busy_timeout=10000")
                src.backup(dst, pages=256, progress=bounded_progress, sleep=0.05)
                result = dst.execute("PRAGMA quick_check").fetchone()
                if not result or result[0] != "ok":
                    raise SnapshotError("SQLite integrity check failed")
    except sqlite3.Error as error:
        raise SnapshotError("could not create a consistent database copy") from error
    os.chmod(destination, 0o600)


def database_summary(path: Path) -> Dict[str, int]:
    try:
        with closing(sqlite3.connect(f"file:{path}?mode=ro", uri=True, timeout=5)) as db:
            required = {"wdtt_global", "wdtt_users", "wdtt_devices", "wdtt_inbound"}
            tables = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            if not required.issubset(tables):
                raise SnapshotError("snapshot database is not a Shadow Link database")
            check = db.execute("PRAGMA quick_check").fetchone()
            if not check or check[0] != "ok":
                raise SnapshotError("snapshot database failed integrity check")
            return {
                "users": int(db.execute("SELECT COUNT(*) FROM wdtt_users").fetchone()[0]),
                "devices": int(db.execute("SELECT COUNT(*) FROM wdtt_devices").fetchone()[0]),
            }
    except sqlite3.Error as error:
        raise SnapshotError("snapshot database could not be read") from error


def atomic_copy(source: Path, destination: Path, mode: int = 0o600) -> None:
    if destination.is_symlink() or destination.parent.is_symlink():
        raise SnapshotError(f"refusing symlink destination: {destination}")
    destination.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    fd, temporary = tempfile.mkstemp(prefix=".shadowlink-", dir=destination.parent)
    try:
        with os.fdopen(fd, "wb") as output, source.open("rb") as input_stream:
            os.fchmod(output.fileno(), mode)
            shutil.copyfileobj(input_stream, output, 1024 * 1024)
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, destination)
        directory = os.open(destination.parent, os.O_RDONLY)
        try:
            os.fsync(directory)
        finally:
            os.close(directory)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def create_snapshot(output: Path, *, version: str = "unknown") -> Dict[str, object]:
    output = Path(output)
    if output.exists() or output.is_symlink():
        raise SnapshotError("snapshot destination already exists")
    if output.parent.is_symlink():
        raise SnapshotError("snapshot destination directory is a symlink")

    with tempfile.TemporaryDirectory(prefix="shadowlink-snapshot-") as raw:
        root = Path(raw)
        copied: Dict[str, Dict[str, object]] = {}
        for archive_name, (source, required) in FILES.items():
            if not source.exists():
                if required:
                    raise SnapshotError(f"required state is missing: {source}")
                continue
            require_regular(source)
            target = root / archive_name
            target.parent.mkdir(parents=True, exist_ok=True)
            if archive_name.endswith("/panel.db"):
                sqlite_copy(source, target)
            else:
                atomic_copy(source, target)
            size = target.stat().st_size
            if size > MAX_MEMBER_BYTES:
                raise SnapshotError(f"managed file is unexpectedly large: {source}")
            copied[archive_name] = {"sha256": sha256(target), "size": size}

        panel = root / "files/wdtt/panel.db"
        summary = database_summary(panel)
        manifest: Dict[str, object] = {
            "schema": SCHEMA,
            "created_at": int(time.time()),
            "server_version": version,
            "files": copied,
            **summary,
        }
        manifest_path = root / "manifest.json"
        manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, sort_keys=True) + "\n")
        os.chmod(manifest_path, 0o600)

        fd = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        try:
            with os.fdopen(fd, "wb") as raw_output:
                with tarfile.open(fileobj=raw_output, mode="w:gz", format=tarfile.PAX_FORMAT) as archive:
                    archive.add(manifest_path, arcname="manifest.json", recursive=False)
                    for name in sorted(copied):
                        archive.add(root / name, arcname=name, recursive=False)
                raw_output.flush()
                os.fsync(raw_output.fileno())
        except Exception:
            output.unlink(missing_ok=True)
            raise
    if output.stat().st_size > MAX_ARCHIVE_BYTES:
        output.unlink(missing_ok=True)
        raise SnapshotError("snapshot exceeds the size limit")
    return manifest


def _read_archive(snapshot: Path, destination: Path) -> Dict[str, object]:
    require_regular(snapshot)
    if snapshot.stat().st_size > MAX_ARCHIVE_BYTES:
        raise SnapshotError("snapshot exceeds the size limit")
    allowed = {"manifest.json", *FILES.keys()}
    seen = set()
    with tarfile.open(snapshot, "r:gz") as archive:
        members = archive.getmembers()
        if len(members) > MAX_MEMBERS:
            raise SnapshotError("snapshot has too many members")
        for member in members:
            if member.name in seen or member.name not in allowed:
                raise SnapshotError("snapshot contains an unexpected path")
            seen.add(member.name)
            if not member.isfile() or member.size < 0 or member.size > MAX_MEMBER_BYTES:
                raise SnapshotError("snapshot contains an invalid member")
            source = archive.extractfile(member)
            if source is None:
                raise SnapshotError("snapshot member could not be read")
            target = destination / member.name
            target.parent.mkdir(parents=True, exist_ok=True)
            with target.open("xb") as output:
                shutil.copyfileobj(source, output, 1024 * 1024)
            os.chmod(target, 0o600)
    if "manifest.json" not in seen or "files/wdtt/panel.db" not in seen:
        raise SnapshotError("snapshot is incomplete")
    try:
        manifest = json.loads((destination / "manifest.json").read_text())
    except (OSError, ValueError, UnicodeError) as error:
        raise SnapshotError("snapshot manifest is invalid") from error
    if manifest.get("schema") != SCHEMA or not isinstance(manifest.get("files"), dict):
        raise SnapshotError("snapshot schema is unsupported")
    if set(manifest["files"]) != seen - {"manifest.json"}:
        raise SnapshotError("snapshot manifest does not match its files")
    for name, metadata in manifest["files"].items():
        path = destination / name
        if metadata != {"sha256": sha256(path), "size": path.stat().st_size}:
            raise SnapshotError("snapshot checksum verification failed")
    summary = database_summary(destination / "files/wdtt/panel.db")
    if manifest.get("users") != summary["users"] or manifest.get("devices") != summary["devices"]:
        raise SnapshotError("snapshot database summary does not match")
    return manifest


def inspect_snapshot(snapshot: Path) -> Dict[str, object]:
    with tempfile.TemporaryDirectory(prefix="shadowlink-inspect-") as raw:
        return _read_archive(Path(snapshot), Path(raw))


def _run_systemctl(*args: str) -> None:
    result = subprocess.run(["systemctl", *args], stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=60, check=False)
    if result.returncode:
        raise SnapshotError("service operation failed")


def _set_endpoint(database: Path, endpoint: str) -> None:
    endpoint = endpoint.strip().lower().rstrip(".")
    if not endpoint or len(endpoint) > 253 or any(c in endpoint for c in "/:@?# "):
        raise SnapshotError("destination endpoint is invalid")
    try:
        with closing(sqlite3.connect(database, timeout=10)) as db:
            # The source database normally persists WAL mode.  This extracted
            # copy has no concurrent users, so switch it to a single-file
            # journal before changing the endpoint.  Otherwise the update is
            # written to an extracted panel.db-wal that is deliberately not
            # part of the restore set and the old IP silently survives.
            mode = db.execute("PRAGMA journal_mode=DELETE").fetchone()
            if not mode or str(mode[0]).lower() != "delete":
                raise SnapshotError("could not prepare the destination database")
            db.execute("BEGIN IMMEDIATE")
            changed = db.execute("UPDATE wdtt_inbound SET server_host=? WHERE id=1", (endpoint,)).rowcount
            if changed != 1:
                raise SnapshotError("snapshot has no VPN inbound settings")
            db.commit()
    except sqlite3.Error as error:
        raise SnapshotError("could not update the destination endpoint") from error


def restore_snapshot(
    snapshot: Path,
    endpoint: str,
    *,
    service: Callable[..., None] = _run_systemctl,
) -> Dict[str, object]:
    """Restore state transactionally and keep the destination installation.

    The caller must already have installed and verified Shadow Link Server on
    the destination.  Any failure after services stop restores every replaced
    file before the old destination services are started again.
    """
    with tempfile.TemporaryDirectory(prefix="shadowlink-restore-") as raw:
        root = Path(raw)
        extracted = root / "extracted"
        extracted.mkdir()
        manifest = _read_archive(Path(snapshot), extracted)
        _set_endpoint(extracted / "files/wdtt/panel.db", endpoint)

        rollback = root / "rollback"
        existing = {}
        database = FILES["files/wdtt/panel.db"][0]
        sidecars = tuple(Path(str(database) + suffix) for suffix in ("-wal", "-shm"))
        stopped = False
        replaced = []
        try:
            service("stop", "shadowlink-guest-stats.service", "wdtt.service")
            stopped = True
            # Capture the rollback only after SQLite's writer has stopped.  A
            # live WAL copied before this point would not belong to the saved
            # panel.db and could corrupt a rollback in exactly the same way as
            # leaving the destination WAL beside a restored database.
            for name, (target, _) in FILES.items():
                if target.exists():
                    require_regular(target)
                    backup = rollback / name
                    backup.parent.mkdir(parents=True, exist_ok=True)
                    atomic_copy(target, backup)
                    existing[name] = backup
            for sidecar in sidecars:
                if sidecar.exists():
                    require_regular(sidecar)
                    name = "sidecars/" + sidecar.name
                    backup = rollback / name
                    backup.parent.mkdir(parents=True, exist_ok=True)
                    atomic_copy(sidecar, backup)
                    existing[name] = backup
            for name in sorted(manifest["files"]):
                target = FILES[name][0]
                atomic_copy(extracted / name, target)
                replaced.append(name)
            # WAL/SHM files are tied to the previous destination database.
            # Starting SQLite with them can silently replay destination pages
            # over the migrated users, panel password and endpoint.
            for sidecar in sidecars:
                sidecar.unlink(missing_ok=True)
            service("start", "wdtt.service", "shadowlink-guest-stats.service")
            stopped = False
        except Exception:
            if stopped:
                for name in reversed(replaced):
                    target = FILES[name][0]
                    if name in existing:
                        atomic_copy(existing[name], target)
                    else:
                        target.unlink(missing_ok=True)
                for sidecar in sidecars:
                    sidecar.unlink(missing_ok=True)
                    name = "sidecars/" + sidecar.name
                    if name in existing:
                        atomic_copy(existing[name], sidecar)
                try:
                    service("start", "wdtt.service", "shadowlink-guest-stats.service")
                except Exception:
                    pass
            raise
        return {**manifest, "endpoint": endpoint}


def main(argv: Optional[Iterable[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("create", help="create a root-only snapshot")
    create.add_argument("output", type=Path)
    create.add_argument("--version", default="unknown")
    inspect = commands.add_parser("inspect", help="verify and describe a snapshot")
    inspect.add_argument("snapshot", type=Path)
    restore = commands.add_parser("restore", help="restore onto an installed destination")
    restore.add_argument("snapshot", type=Path)
    restore.add_argument("--endpoint", required=True)
    args = parser.parse_args(list(argv) if argv is not None else None)
    try:
        if args.command == "create":
            result = create_snapshot(args.output, version=args.version)
        elif args.command == "inspect":
            result = inspect_snapshot(args.snapshot)
        else:
            result = restore_snapshot(args.snapshot, args.endpoint)
        print(json.dumps(result, ensure_ascii=False, sort_keys=True))
        return 0
    except SnapshotError as error:
        print(json.dumps({"error": str(error)}, ensure_ascii=False), file=os.sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
