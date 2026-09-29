#!/usr/bin/env bash
# Builds and pushes the web image without a Docker daemon, using crane (https://github.com/google/go-containerregistry).
# It adds httpd.conf and the Wasm distribution as a layer on top of httpd:2.4-alpine, which is what
# external.Dockerfile and standalone.Dockerfile do. crane must already be logged in to the registry.
#
# Usage: build-web-image.sh <distribution dir> <image:tag> [extra tag...]
#   e.g. build-web-image.sh composeApp/build/dist/wasmJs/productionExecutable arnyminerz/escalaralcoiaicomtat-web:latest 2.4.0
set -euo pipefail

DIST="$1"
IMAGE="$2"
shift 2

if [ ! -d "$DIST" ]; then
  echo "Distribution directory not found: $DIST" >&2
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

ROOT="$WORK/root"
mkdir -p "$ROOT/usr/local/apache2/conf" "$ROOT/usr/local/apache2/htdocs"
cp httpd.conf "$ROOT/usr/local/apache2/conf/httpd.conf"
cp -R "$DIST"/. "$ROOT/usr/local/apache2/htdocs/"
chmod -R u=rwX,go=rX "$ROOT"

tar -C "$ROOT" --owner=0 --group=0 --numeric-owner -cf "$WORK/layer.tar" usr

crane append --platform linux/amd64 --base httpd:2.4-alpine --new_layer "$WORK/layer.tar" --new_tag "$IMAGE" ${OUTPUT:+--output "$OUTPUT"}

# Extra tags point at the same image
if [ -z "${OUTPUT:-}" ]; then
  for tag in "$@"; do
    crane tag "$IMAGE" "$tag"
  done
fi
