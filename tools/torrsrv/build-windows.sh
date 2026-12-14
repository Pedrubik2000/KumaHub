#!/bin/bash
set -e
mkdir -p "${1:?usage: build-windows.sh <output dir for torrsrv.exe>}"
out=$(realpath "$1")
cd "$(dirname "$0")"
command -v go >/dev/null || { echo "put Go $(sed -n 's/^go //p' go.mod) on PATH" >&2; exit 1; }
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -tags nosqlite,noboltdb -trimpath -ldflags "-s -w -H=windowsgui" -o "$out/torrsrv.exe" .
ls -l "$out/torrsrv.exe"
