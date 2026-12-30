#!/usr/bin/env python3
"""Prepare the pinned SigLIP 2 inference assets for the Android build."""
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


def acquire(remote, target):
    checksum = FILES[remote]
    if checked(target, checksum):
        return
    temp = target.with_suffix(target.suffix + ".part")
    try:
        with urllib.request.urlopen(RESOURCE + remote + "?download=true", timeout=60) as source, temp.open("wb") as output:
            while chunk := source.read(1024 * 1024):
                output.write(chunk)
        if not checked(temp, checksum):
            raise ValueError(f"Checksum mismatch: {remote}")
        temp.replace(target)
    finally:
        temp.unlink(missing_ok=True)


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


if __name__ == "__main__":
    main()
