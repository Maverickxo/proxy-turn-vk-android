#!/bin/sh
set -eu

SOURCE=/tmp/shadowlink-server-source.py
TARGET=/usr/local/libexec/shadowlink-guest-stats
NEXT=/tmp/shadowlink-guest-stats.next

python3 - "$SOURCE" "$NEXT" <<'PY'
import ast
import pathlib
import sys

tree = ast.parse(pathlib.Path(sys.argv[1]).read_text())
for node in tree.body:
    if isinstance(node, ast.Assign) and any(isinstance(target, ast.Name) and target.id == "GUEST_STATS_DAEMON" for target in node.targets):
        pathlib.Path(sys.argv[2]).write_text(ast.literal_eval(node.value))
        break
else:
    raise SystemExit("GUEST_STATS_DAEMON not found")
PY

python3 -m py_compile "$NEXT"
cp -p "$TARGET" "$TARGET.pre-signed-v2"
install -o root -g root -m 0755 "$NEXT" "$TARGET"
systemctl restart shadowlink-guest-stats.service
systemctl is-active --quiet shadowlink-guest-stats.service
ss -ltn | grep -q ':2862 '
rm -f "$SOURCE" "$NEXT"
