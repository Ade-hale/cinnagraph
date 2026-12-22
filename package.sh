#!/bin/sh
# Build the release jar and print its SHA-256.
set -e
cd "$(dirname "$0")"
bash ./build.sh
mkdir -p dist
cp cinnagraph.jar dist/cinnagraph-0.1.0.jar
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum dist/cinnagraph-0.1.0.jar | tee dist/cinnagraph-0.1.0.jar.sha256
else
  shasum -a 256 dist/cinnagraph-0.1.0.jar | tee dist/cinnagraph-0.1.0.jar.sha256
fi
