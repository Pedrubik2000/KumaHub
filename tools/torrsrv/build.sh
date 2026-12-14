#!/bin/bash
set -e
mkdir -p "${1:?usage: build.sh <jniLibs dir>}"
out=$(realpath "$1")
cd "$(dirname "$0")"
command -v go >/dev/null || { echo "put Go $(sed -n 's/^go //p' go.mod) on PATH" >&2; exit 1; }
sdk=${ANDROID_HOME:?set ANDROID_HOME}
ndkroot=${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* | tail -1)}
ndk=$(ls -d "$ndkroot"/toolchains/llvm/prebuilt/*/bin | head -1)
build() {
  mkdir -p "$out/$1"
  CGO_ENABLED=1 GOOS=android GOARCH=$2 GOARM=7 CC="$ndk/clang --target=$3" CXX="$ndk/clang++ --target=$3" \
    go build -tags nosqlite,noboltdb -trimpath -ldflags "-s -w -checklinkname=0 -extldflags=-static-libstdc++" -o "$out/$1/libtorrsrv.so" .
}
build arm64-v8a arm64 aarch64-linux-android24
build armeabi-v7a arm armv7a-linux-androideabi24
build x86 386 i686-linux-android24
build x86_64 amd64 x86_64-linux-android24
ls -l "$out"/*/libtorrsrv.so
