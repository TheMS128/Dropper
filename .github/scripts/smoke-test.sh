#!/usr/bin/env bash
# Starts the native dropper.exe, checks that it serves its pages, then stops it.
# Usage: smoke-test.sh path/to/dropper.exe
set -euo pipefail

exe="$1"
port=8765
work="${RUNNER_TEMP:-/tmp}/dropper-smoke"
mkdir -p "$work"

"$exe" --no-browser --port "$port" --dir "$work/data" > "$work/console.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT

for _ in $(seq 1 50); do
  curl -fsS -o /dev/null "http://127.0.0.1:$port/" && break
  sleep 0.2
done

curl -fsS "http://127.0.0.1:$port/" | grep -q 'PIN'    # login page is inside the binary
curl -fsS -o /dev/null "http://127.0.0.1:$port/app.js"
curl -fsS -o /dev/null "http://127.0.0.1:$port/style.css"

echo "Smoke test passed. Console output:"
cat "$work/console.log"
