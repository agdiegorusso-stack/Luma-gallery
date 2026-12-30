#!/usr/bin/env python3
"""Prepare the pinned SigLIP 2 and PP-OCRv6 inference assets for the Android build.

The ONNX weights are not stored in the Git repository; this script
downloads the exact pinned revisions and verifies their SHA-256.
"""
import hashlib
import json
from pathlib import Path
import struct
import urllib.request

RESOURCE = "https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX/resolve/ba1f3b0843f24bc5417d38e19c37b287d719b2f4/"
FILES = {
    "onnx/text_model_int8.onnx": "3a0603d3a00c05a80a6ded4743c16aaac7b1e62cdcc7e362e7ce418659b96400",
    "onnx/vision_model_int8.onnx": "0dd31785a2713f1113ef2272472165c69d580473dae38d7b47568ac587795e70",
    "tokenizer.json": "cb9140fae3ac5122c972d37adf83e1248471a38147ad76f8215c8872c6fd8322",
}

def checked(path, checksum):
    if not path.is_file():
        return False
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest() == checksum


# PP-OCRv6 Small: revisioni e checksum da
# app/src/main/assets/document_ocr/NOTICE.txt
OCR_FILES = {
    "det_inference.onnx": (
        "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det_onnx"
        "/resolve/28fe5895c24fd108c19eb3e8479f4ab385fbfc62/inference.onnx",
        "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
    ),
    "rec_inference.onnx": (
        "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx"
        "/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx",
        "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
    ),
}


def acquire_url(url, checksum, target):
    if checked(target, checksum):
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    temp = target.with_suffix(target.suffix + ".part")
    try:
        with urllib.request.urlopen(url + "?download=true", timeout=120) as source, temp.open("wb") as output:
            while chunk := source.read(1024 * 1024):
                output.write(chunk)
        if not checked(temp, checksum):
            raise ValueError(f"Checksum mismatch: {url}")
        temp.replace(target)
    finally:
        temp.unlink(missing_ok=True)


def acquire(remote, target):
    acquire_url(RESOURCE + remote, FILES[remote], target)


def build_tokenizer(source, output):
    model = json.loads(source.read_text(encoding="utf-8"))["model"]
    vocab = model["vocab"]
    chars = sorted((ord(piece), index) for piece, index in vocab.items() if len(piece) == 1)
    merges = sorted(
        ((vocab[left] << 18) | vocab[right], rank, vocab[left + right])
        for rank, (left, right) in enumerate(model["merges"])
    )
    with output.open("wb") as binary:
        binary.write(struct.pack(">II", len(chars), len(merges)))
        for char, index in chars:
            binary.write(struct.pack(">II", char, index))
        for byte in range(256):
            binary.write(struct.pack(">I", vocab.get(f"<0x{byte:02X}>", 3)))
        for pair, rank, merged in merges:
            binary.write(struct.pack(">QII", pair, rank, merged))


def main():
    root = Path(__file__).resolve().parents[1]
    assets = root / "app/src/main/assets/semantic"
    assets.mkdir(parents=True, exist_ok=True)
    for remote in FILES:
        if remote.startswith("onnx/"):
            acquire(remote, assets / Path(remote).name)
    import tempfile
    with tempfile.TemporaryDirectory() as folder:
        tokenizer = Path(folder) / "tokenizer.json"
        acquire("tokenizer.json", tokenizer)
        build_tokenizer(tokenizer, assets / "tokenizer.bin")
    ocr_assets = root / "app/src/main/assets/document_ocr"
    for name, (url, checksum) in OCR_FILES.items():
        acquire_url(url, checksum, ocr_assets / name)


if __name__ == "__main__":
    main()
