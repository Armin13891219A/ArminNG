#!/usr/bin/env bash
# Build the trimmed mihomo core (MetaCubeX/mihomo, GPL-3.0 — same license
# as ArminNg) from pinned upstream source and install it as libmihomo.so
# in jniLibs for both ABIs. The binary is NOT committed to git; CI and
# local release builds run this script first.
#
# Trim tags drop embedded stacks ArminNg can never reach (tailscale,
# zerotier, easytier, naive). with_gvisor is intentionally omitted: the
# TUN is owned by Xray and mihomo runs behind a loopback SOCKS bridge;
# WireGuard's default ip-stack "auto" resolves to mips, and the config
# builder never emits ip-stack.mode: gvisor. This cuts ~28 MB per ABI
# vs the upstream release binary (70.4 MB -> 41.7 MB arm64 unpacked,
# ~24 MB -> ~14.4 MB compressed in the APK).
#
# Requires: Go, git, and an Android NDK (ANDROID_NDK_HOME or
# ANDROID_NDK_ROOT) for the armeabi-v7a target — android/arm cannot
# link with CGO_ENABLED=0, matching upstream CI which also builds
# Android targets with CGO_ENABLED=1 + NDK clang.
set -euo pipefail

VERSION="v1.19.36"
COMMIT="d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0"
TAGS="no_tailscale,no_zerotier,no_easytier,no_naive"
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

LDFLAGS="-X github.com/metacubex/mihomo/constant.Version=${VERSION} -X github.com/metacubex/mihomo/constant.BuildTime=$(date -u +%Y-%m-%dT%H:%M:%SZ) -w -s -buildid="

build() {
  local abi="$1"; shift
  echo "Building mihomo ${VERSION} for ${abi} (tags: ${TAGS})…"
  env "$@" go build -trimpath -tags "${TAGS}" -ldflags "${LDFLAGS}" \
    -o "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so" .
  chmod 755 "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
  ls -l "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
  sha256sum "${ROOT}/app/src/main/jniLibs/${abi}/libmihomo.so"
}

build "arm64-v8a" CGO_ENABLED=0 GOOS=android GOARCH=arm64
build "armeabi-v7a" CGO_ENABLED=1 GOOS=android GOARCH=arm GOARM=7 \
  CC="${TOOLCHAIN}/armv7a-linux-androideabi24-clang"

echo "mihomo ${VERSION} (trimmed) installed. Source: https://github.com/MetaCubeX/mihomo/tree/${VERSION}"
