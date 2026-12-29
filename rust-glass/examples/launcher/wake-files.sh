#!/usr/bin/env bash
# Fetches what "Hey Ultron" needs: the sherpa-onnx library and a small keyword
# model, both Apache 2.0. Too large to keep in git, so each is checked against
# its SHA-256.
set -euo pipefail
here="$(cd "$(dirname "$0")/android" && pwd)"
releases=https://github.com/k2-fsa/sherpa-onnx/releases/download
model=sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$here/libs" "$here/src/main/assets/kws"

curl -sSfL --retry 3 -o "$tmp/sherpa-onnx.aar" "$releases/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
curl -sSfL --retry 3 "$releases/kws-models/$model.tar.bz2" | tar xj -C "$tmp"
cp "$tmp/$model/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$tmp/encoder.onnx"
cp "$tmp/$model/decoder-epoch-12-avg-2-chunk-16-left-64.onnx" "$tmp/decoder.onnx"
cp "$tmp/$model/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$tmp/joiner.onnx"
cp "$tmp/$model/tokens.txt" "$tmp/tokens.txt"
(cd "$tmp" && sha256sum -c --quiet) <<'SUMS'
0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087  sherpa-onnx.aar
1e721676515bcd42a186979733981213c66c80db680e1cc582dfedf3be76e678  encoder.onnx
f61ebd3eed3773a44d088d53dfae92dbb6aec4839f4dcaee2d402414741663a3  decoder.onnx
eae9da0c7e1e6c6a3f4cc42d167899c388f6c6701b94cb96320e4f55df79624c  joiner.onnx
fd2ded4050a55d2b1578870ba8697d02371980217806b7558bd0a5cc60f3ba53  tokens.txt
SUMS
cp "$tmp/sherpa-onnx.aar" "$here/libs/"
cp "$tmp"/{encoder,decoder,joiner}.onnx "$tmp/tokens.txt" "$here/src/main/assets/kws/"
