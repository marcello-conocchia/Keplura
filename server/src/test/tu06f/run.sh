#!/bin/bash
# Builds the TU-06f test images and runs the acceptance. Usage: run.sh <repo> <outdir>
set -euo pipefail
repo="$1"; out="$2"
mkdir -p "$out"
work=$(mktemp -d)
cp "$repo/server/target/keplura-server-0.1.0.jar" "$work/keplura-server.jar"
PY=docker.io/library/python:3.12-slim-bookworm
py_digest=$(podman image inspect "$PY" --format '{{.Digest}}')
BB=docker.io/library/busybox:1.37
bb_digest=$(podman image inspect "$BB" --format '{{.Digest}}')

mkdir "$work/relay"
cp "$work/keplura-server.jar" "$work/relay/"
cat > "$work/relay/Containerfile" <<'EOF'
FROM localhost/tu06c-bridge:local
COPY keplura-server.jar /app/keplura-server.jar
EOF
podman build -q --pull=never -t localhost/tu06f-relay:local "$work/relay" >/dev/null

mkdir "$work/worker"
cp "$repo/server/src/test/tu06f/worker/probe.py" "$repo/server/src/test/tu06f/worker/Containerfile" "$work/worker/"
podman build -q --pull=never --build-arg "PYTHON_IMAGE=$PY@$py_digest" -t localhost/tu06f-probe:local "$work/worker" >/dev/null

if ! podman image exists localhost/tu06f-fetch:2025.4.7-mcp1; then
  mkdir "$work/fetch"
  cat > "$work/fetch/Containerfile" <<EOF
FROM $PY@$py_digest
RUN pip install --no-cache-dir --disable-pip-version-check mcp-server-fetch==2025.4.7 "mcp<2"
EOF
  podman build -q --pull=never -t localhost/tu06f-fetch:2025.4.7-mcp1 "$work/fetch" >/dev/null
fi

relay=localhost/tu06f-relay@$(podman image inspect localhost/tu06f-relay:local --format '{{.Digest}}')
probe=localhost/tu06f-probe@$(podman image inspect localhost/tu06f-probe:local --format '{{.Digest}}')
fetch=localhost/tu06f-fetch@$(podman image inspect localhost/tu06f-fetch:2025.4.7-mcp1 --format '{{.Digest}}')
echo "Python-Basis: $PY@$py_digest"

python3 -u "$repo/server/src/test/tu06f/relay_acceptance.py" \
  --jar "$work/keplura-server.jar" \
  --probe-image "$BB@$bb_digest" \
  --worker-image "$probe" \
  --relay-image "$relay" \
  --fetch-image "$fetch" 2>&1 | tee "$out/container.log"
