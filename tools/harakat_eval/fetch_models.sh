#!/usr/bin/env bash
# Downloads the shortlisted checkpoints (pinned revisions) into models/harakat_eval/ (gitignored) and verifies
# SHA-256 (= the Hugging Face LFS oid). Audio is fetched on demand by run_bench.py.
set -euo pipefail
cd "$(dirname "$0")/../.."
OUT=models/harakat_eval
get() {  # repo revision path local_dir [sha256]
  local url="https://huggingface.co/$1/resolve/$2/$3" dst="$OUT/$4/$3"
  mkdir -p "$(dirname "$dst")"
  [ -s "$dst" ] || curl -sSfL --retry 3 -o "$dst" "$url"
  if [ -n "${5:-}" ]; then echo "$5  $dst" | sha256sum -c --quiet - || { echo "SHA mismatch: $dst"; exit 1; }; fi
}
H=Hisnlabs/tajweed-v2; HR=b3b0503d32b4d9a8a0447880b4564fd3e9d69c15
get $H $HR config.json hisnlabs_tajweed_v2 f1351c5753a77061eb1788b0e4e8863a6e197f0a56ace0adffd2cae6db43f369
get $H $HR onnx/model-int8.onnx hisnlabs_tajweed_v2 79cca1a2fc7ef81e325a3071a5f26cfec69203ef2c63177549065cdc1022c373
get $H $HR onnx/model-fp32.onnx hisnlabs_tajweed_v2 44851c4df6bccc718ea56f843693b343539f268a2b340c80abad26cbee8f684d
for f in inference.py imam.py modeling.py warsh.py README.md; do get $H $HR $f hisnlabs_tajweed_v2; done
U=mrmuminov/quran-fastconformer-ctc-ar; UR=8610befc93003013c54570f3c0b5319111dc0d35
get $U $UR vocab.json mrmuminov_fastconformer 49db68a5952c24c1f9a1e5f07792b8ed25541a0dade16f46add7e0e22767748b
get $U $UR onnx/fb.bin mrmuminov_fastconformer c945728a2dd8fd71de1febfa8698060aee309ba36890f1850f9662e1755861ef
get $U $UR onnx/model_int8.onnx mrmuminov_fastconformer acfecea696b8ab2e99cf40cd7463bc3a4e323a4771dd7e54db372d076d51a97c
get $U $UR README.md mrmuminov_fastconformer
W=uabbas79/quran-phoneme-w2v-bert; WR=82ff39e529d5b907744ddb3791d69671c8bb6114
get $W $WR config.json uabbas79_w2vbert 1ecd17a99e081a6d686323db9302139a09aa9f4bafc1f303dfdb8f362151b711
get $W $WR vocab.json uabbas79_w2vbert 7cb4881727ab13b93be13e2e793684d2f55b23c11b4b011dad41100f43241f98
get $W $WR model.safetensors uabbas79_w2vbert e55c952817e69643d0268385cf20441f9d66a24fc39d6af5e555a9527f51c80b
get $W $WR inference.py uabbas79_w2vbert
get $W $WR README.md uabbas79_w2vbert
echo "models OK -> $OUT"
