#!/usr/bin/env bash
# Build the feed core (tools/feedcore — vendored thefeed feed-reader
# subset, MIT; see tools/feedcore/README.md) and install it as
# libfeedcore.so in jniLibs for both ABIs, mirroring how libmihomo.so
# is shipped. The binaries are NOT committed to git; CI and local
# release builds run this script first.
#
# Same proven-on-Android Go recipe as tools/build_mihomo.sh:
#   GOTOOLCHAIN=go1.26.12, ldflags -s -w -checklinkname=0
#   arm64:       CGO_ENABLED=0
#   armeabi-v7a: CGO_ENABLED=1 + netgo tag + NDK
#                armv7a-linux-androideabi24-clang +
#                -extldflags=-Wl,--pack-dyn-relocs=android
# (android/arm refuses CGO_ENABLED=0: "requires external (cgo) linking".)
#
# Requires: Go (with toolchain download for go1.26.12) and an Android
# NDK (ANDROID_NDK_HOME or ANDROID_NDK_ROOT) for armeabi-v7a.
set -euo pipefail

export GOTOOLCHAIN="go1.26.12"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${ROOT}/tools/feedcore"
LDFLAGS="-s -w -checklinkname=0 -buildid="

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "${NDK}" ] || [ ! -d "${NDK}" ]; then
  echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2
  exit 1
fi
TOOLCHAIN="${NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin"

build() {
  local abi="$1" ldflags="$2"; shift 2
  local out="${ROOT}/app/src/main/jniLibs/${abi}/libfeedcore.so"
  mkdir -p "$(dirname "${out}")"
  echo "Building libfeedcore.so (${abi}, GOTOOLCHAIN=${GOTOOLCHAIN})…"
  (
    cd "${SRC}"
    env "$@" go build -trimpath -ldflags "${ldflags}" -o "${out}" ./cmd/feedcore
  )
  chmod 755 "${out}"
  ls -l "${out}"
  sha256sum "${out}"
}

build "arm64-v8a" "${LDFLAGS}" \
  CGO_ENABLED=0 GOOS=android GOARCH=arm64
# netgo tag rides along via GOFLAGS so build() stays uniform.
GOFLAGS="-tags=netgo" build "armeabi-v7a" "${LDFLAGS} -extldflags=-Wl,--pack-dyn-relocs=android" \
  CGO_ENABLED=1 GOOS=android GOARCH=arm GOARM=7 \
  CC="${TOOLCHAIN}/armv7a-linux-androideabi24-clang"

echo "feedcore installed. Source: tools/feedcore (thefeed subset, pinned 97372e4)"
