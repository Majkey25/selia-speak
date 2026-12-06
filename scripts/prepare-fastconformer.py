"""Prepare pinned Czech FastConformer release assets for the existing sherpa runtime."""

import argparse
import hashlib
from pathlib import Path

SOURCE = "stt_cs_fastconformer_ctc_small_176_bf16"
MODEL_SHA256 = "0fa9951a751e7938dba293de3c1cd6064a639f30a5b19ae720b24c59babea9fa"
LABELS_SHA256 = "e531d75c205842320d9ea7a342e3f57067cadca40a95bade13d3064896b37916"
RELEASE_MODEL_SHA256 = "f6abe3ba09694a880d6596f61e6b9ef9424593b9a924603b6a5c616ee2c42cc3"
RELEASE_TOKENS_SHA256 = "cbe5c98a0f883e9f381311fcd3c024571f9185b761413330bb4fd99db0ee4bbd"


def verify(data: bytes, expected: str, name: str) -> None:
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"{name} does not match the pinned SHA-256")


def varint(number: int) -> bytes:
    data = bytearray()
    while number >= 128:
        data.append((number & 127) | 128)
        number >>= 7
    data.append(number)
    return bytes(data)


def length_field(tag: int, data: bytes) -> bytes:
    return varint(tag << 3 | 2) + varint(len(data)) + data


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Directory holding the pinned ONNX and labels files")
    directory: Path = parser.parse_args().directory
    model_path = directory / f"{SOURCE}.int8.onnx"
    labels_path = directory / f"{SOURCE}.labels"
    model, labels = model_path.read_bytes(), labels_path.read_bytes()
    verify(model, MODEL_SHA256, model_path.name)
    verify(labels, LABELS_SHA256, labels_path.name)

    metadata = {
        "model_type": "nemo_ctc",
        "vocab_size": "513",
        "subsampling_factor": "8",
        "normalize_type": "per_feature",
    }
    # Append ModelProto.metadata_props using the ONNX StringStringEntryProto fields.
    packaged = model + b"".join(
        length_field(14, length_field(1, key.encode()) + length_field(2, value.encode()))
        for key, value in metadata.items()
    )
    tokens = "".join(f"{label} {index}\n" for index, label in enumerate(labels.decode().splitlines())).encode()
    files = (
        ("fastconformer-cs-ctc-int8.onnx", packaged, RELEASE_MODEL_SHA256),
        ("fastconformer-cs-ctc-tokens.txt", tokens, RELEASE_TOKENS_SHA256),
    )
    for name, data, expected in files:
        verify(data, expected, name)
        if (directory / name).exists():
            raise FileExistsError(directory / name)
    for name, data, expected in files:
        with (directory / name).open("xb") as output:
            output.write(data)
        print(f"{expected}  {name}")


if __name__ == "__main__":
    main()
