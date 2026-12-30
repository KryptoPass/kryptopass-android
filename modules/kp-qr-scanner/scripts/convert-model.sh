#!/usr/bin/env bash
# Converts the detector of WeChatQRCode (Apache-2.0) from Caffe to ncnn, into the assets of :kp-qr-scanner.
# Only to make the model again: the result is versioned. Needs protobuf, cmake and ninja on the computer.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
"$root/scripts/fetch-deps.sh"
work="$root/third_party/convert"
mkdir -p "$work"
base=https://raw.githubusercontent.com/WeChatCV/opencv_3rdparty/3487ef7cde71d93c6a01bb0b84aa0f22c6128f6b
for file in detect.prototxt detect.caffemodel; do curl -sSfL "$base/$file" -o "$work/$file"; done
(cd "$work" && sha256sum -c --quiet <<SUM
e8acfc395caf443a47f15686a9b9207b36cb8f7e6ceb8fbaf6466665e68a9466  detect.prototxt
cc49b8c9babaf45f3037610fe499df38c8819ebda29e90ca9f2e33270f6ef809  detect.caffemodel
SUM
)
cmake -S "$root/third_party/ncnn-20261020" -B "$work/tools" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DNCNN_BUILD_TOOLS=ON -DNCNN_BUILD_EXAMPLES=OFF -DNCNN_BUILD_BENCHMARK=OFF -DNCNN_RUNTIME_CPU=OFF -DNCNN_AVX=OFF
ninja -C "$work/tools" -j"${JOBS:-6}" caffe2ncnn ncnnoptimize
assets="$root/src/main/assets/wechat"
mkdir -p "$assets"
"$work/tools/tools/caffe/caffe2ncnn" "$work/detect.prototxt" "$work/detect.caffemodel" "$work/raw.param" "$work/raw.bin"
# 65536: weights in half precision, half the size.
"$work/tools/tools/ncnnoptimize" "$work/raw.param" "$work/raw.bin" "$assets/detect.param" "$assets/detect.bin" 65536
ls -l "$assets"
