#!/usr/bin/env bash
# Fetch the pinned mihomo core (MetaCubeX/mihomo, GPL-3.0 — same license
# as ArminNg) and install it as libmihomo.so in jniLibs for both ABIs.
# The binary is NOT committed to git (~67 MB per ABI unpacked); CI and
# local release builds run this script first. Version + SHA-256 are
# pinned: bump deliberately, never track "latest".
set -euo pipefail

VERSION="v1.19.36"
BASE="https://github.com/MetaCubeX/mihomo/releases/download/${VERSION}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

fetch() {
  local asset="$1" sha="$2" abi="$3"
  local tmp
  tmp="$(mktemp -d)"
  echo "Fetching ${asset} (${VERSION})…"
  curl -fL --retry 3 -o "${tmp}/${asset}" "${BASE}/${asset}"
  echo "${sha}  ${tmp}/${asset}" | sha256sum -c -
  gzip -dc "${tmp}/${asset}" > "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
  chmod 755 "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
  rm -rf "${tmp}"
  ls -l "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
}

fetch "mihomo-android-arm64-v8-${VERSION}.gz" \
  "940699606b2e00110db6190615cac44201b7bc58ad3dac9bf5e0466a112782e2" \
  "arm64-v8a"
fetch "mihomo-android-armv7-${VERSION}.gz" \
  "ed1c3b6199142379de0826dd1b9e2c275662fe5b0769a261370bcd24ffa335a3" \
  "armeabi-v7a"

echo "mihomo ${VERSION} installed. Source: https://github.com/MetaCubeX/mihomo/tree/${VERSION}"
