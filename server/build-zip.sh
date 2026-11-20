#!/usr/bin/env bash
# Package the server folder into ../dist/server.zip for distribution.
# Excludes local state and environments: data/, models/ (except .gitkeep), venv/, python_runtime/,
# python_tools/, __pycache__/, *.pyc.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")"
SERVER_DIR="$PWD"
DIST_DIR="$(cd .. && pwd)/dist"
OUT="$DIST_DIR/server.zip"

mkdir -p "$DIST_DIR"
rm -f "$OUT"

python3 - "$SERVER_DIR" "$OUT" <<'PY'
import os
import sys
import zipfile

root, out = sys.argv[1], sys.argv[2]
skip_dirs = {"data", "venv", "python_runtime", "python_tools", "__pycache__", ".pytest_cache", "dist", ".git"}
count = 0
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
    for base, dirs, files in os.walk(root):
        rel_base = os.path.relpath(base, root)
        top = rel_base.split(os.sep)[0]
        dirs[:] = sorted(d for d in dirs if d not in skip_dirs and not (rel_base == "." and d.startswith("venv")))
        for name in sorted(files):
            if name.endswith((".pyc", ".pyo", ".part")):
                continue
            rel = os.path.normpath(os.path.join(rel_base, name))
            if top == "models" and name != ".gitkeep":
                continue
            info = zipfile.ZipInfo.from_file(os.path.join(base, name), arcname=os.path.join("server", rel))
            if name.endswith(".sh") or name in ("bootstrap.py", "server.py"):
                info.external_attr = (0o755 << 16)
            with open(os.path.join(base, name), "rb") as fh:
                zf.writestr(info, fh.read(), zipfile.ZIP_DEFLATED)
            count += 1
print(f"{out}: {count} files")
PY
