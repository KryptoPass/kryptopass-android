#!/usr/bin/env bash
# Downloads the native sources, pinned by SHA-256, into third_party/ (not versioned).
# The converted model is versioned in src/main/assets; to make it again: scripts/convert-model.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$root/third_party"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

ZXING=3.2.2
NCNN=20261020

fetch() { # url sha256 file
    curl -sSfL "$1" -o "$tmp/$3"
    echo "$2  $tmp/$3" | sha256sum -c --quiet
}

mkdir -p "$out"
if [ ! -d "$out/zxing-cpp-$ZXING" ]; then
    fetch "https://github.com/zxing-cpp/zxing-cpp/releases/download/v$ZXING/zxing-cpp-$ZXING.tar.gz" \
        b862b3207e482f9259be0f9bde70c009e632969d0caf35807143c80153182dfb zxing.tar.gz
    tar xzf "$tmp/zxing.tar.gz" -C "$out"
fi
if [ ! -d "$out/ncnn-$NCNN" ]; then
    fetch "https://github.com/Tencent/ncnn/releases/download/$NCNN/ncnn-$NCNN-full-source.zip" \
        699d9acc67489eee0993a551ca1ebc247bbf0f4e33babe1dec810e6a9a52b988 ncnn.zip
    mkdir "$tmp/ncnn"
    unzip -q "$tmp/ncnn.zip" 'CMakeLists.txt' 'LICENSE.txt' 'cmake/*' 'src/*' 'tools/*' 'tests/prng.h' -d "$tmp/ncnn"
    mv "$tmp/ncnn" "$out/ncnn-$NCNN"
fi
echo "third_party ready"
