#!/usr/bin/env bash
# Build the mihomo core (MetaCubeX/mihomo, GPL-3.0 — same license as
# ArminNg) from pinned upstream source and install it as libmihomo.so
# in jniLibs for both ABIs. The binary is NOT committed to git; CI and
# local release builds run this script first.
#
# Recipe = keqdroid's proven-on-Android build (Lemonochka/keqdroid),
# adopted after the 1.3.7 trimmed core (go1.27.1, no_naive, no
# with_gvisor, no -checklinkname=0) exited early with a fatal log line
# on a real device while every proven Android recipe differs from it:
#   GOTOOLCHAIN=go1.26.12
#   tags: with_gvisor,no_tailscale,no_zerotier,no_easytier
#   ldflags: -s -w -checklinkname=0
#   arm64:       CGO_ENABLED=0
#   armeabi-v7a: CGO_ENABLED=1 + netgo tag + NDK
#                armv7a-linux-androideabi24-clang +
#                -extldflags=-Wl,--pack-dyn-relocs=android
# Do not "trim" this further without a device test: with_gvisor and
# -checklinkname=0 are load-bearing on Android even though ArminNg's
# TUN is owned by Xray and mihomo sits behind a loopback SOCKS bridge.
#
# Requires: Go (with toolchain download for go1.26.12), git, and an
# Android NDK (ANDROID_NDK_HOME or ANDROID_NDK_ROOT) for armeabi-v7a.
set -euo pipefail

VERSION="v1.19.36"
COMMIT="d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0"
TAGS="with_gvisor,no_tailscale,no_zerotier,no_easytier"
export GOTOOLCHAIN="go1.26.12"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "${NDK}" ] || [ ! -d "${NDK}" ]; then
  echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2
  exit 1
fi
TOOLCHAIN="${NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin"

echo "Cloning MetaCubeX/mihomo ${VERSION} (${COMMIT})…"
git clone --depth 1 --branch "${VERSION}" https://github.com/MetaCubeX/mihomo "${WORK}/mihomo"
cd "${WORK}/mihomo"
HEAD="$(git rev-parse HEAD)"
if [ "${HEAD}" != "${COMMIT}" ]; then
  echo "mihomo commit mismatch: expected ${COMMIT}, got ${HEAD}" >&2
  exit 1
fi

LDFLAGS="-X github.com/metacubex/mihomo/constant.Version=${VERSION} -X github.com/metacubex/mihomo/constant.BuildTime=$(date -u +%Y-%m-%dT%H:%M:%SZ) -w -s -checklinkname=0 -buildid="

build() {
  local abi="$1"; local tags="$2"; local ldflags="$3"; shift 3
  echo "Building mihomo ${VERSION} for ${abi} (tags: ${tags}, GOTOOLCHAIN=${GOTOOLCHAIN})…"
  env "$@" go build -trimpath -tags "${tags}" -ldflags "${ldflags}" \
    -o "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so" .
  chmod 755 "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
  ls -l "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
  sha256sum "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
}

build "arm64-v8a" "${TAGS}" "${LDFLAGS}" \
  CGO_ENABLED=0 GOOS=android GOARCH=arm64
build "armeabi-v7a" "${TAGS},netgo" "${LDFLAGS} -extldflags=-Wl,--pack-dyn-relocs=android" \
  CGO_ENABLED=1 GOOS=android GOARCH=arm GOARM=7 \
  CC="${TOOLCHAIN}/armv7a-linux-androideabi24-clang"

echo "mihomo ${VERSION} (keqdroid recipe) installed. Source: https://github.com/MetaCubeX/mihomo/tree/${VERSION}"
