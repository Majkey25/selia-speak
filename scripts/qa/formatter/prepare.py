"""Create a compact pinned tokenizer and reference cases for an Android probe."""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import random
import struct
from collections import Counter
from pathlib import Path
from typing import IO, TypedDict, cast

from tokenizers import Tokenizer

REPO = Path(__file__).resolve().parents[3]
TOKENIZER_SHA = "f34b44a6dc8a0eef651bfa10e8325057530152606a69d9c3b6ae02efb1558f0a"
CONFIG_SHA = "968fa6c797aa9048264d6be3765d462efa27639df5d6a580aef3e8bb187d60dc"


class BpeSpec(TypedDict):
    type: str
    byte_fallback: bool
    ignore_merges: bool
    fuse_unk: bool
    unk_token: str
    dropout: None
    continuing_subword_prefix: None
    end_of_word_suffix: None
    vocab: dict[str, int]
    merges: list[list[str]]


class AddedToken(TypedDict):
    id: int
    content: str
    single_word: bool
    lstrip: bool
    rstrip: bool
    normalized: bool


class TokenizerSpec(TypedDict):
    normalizer: dict[str, str | dict[str, str]]
    pre_tokenizer: dict[str, str | bool]
    model: BpeSpec
    added_tokens: list[AddedToken]


def binary_string(file: IO[bytes], value: str) -> None:
    raw = value.encode("utf-8")
    file.write(struct.pack(">I", len(raw)))
    file.write(raw)


def build_tokenizer(directory: Path) -> Tokenizer:
    raw = (directory / "tokenizer.json").read_bytes()
    assert hashlib.sha256(raw).hexdigest() == TOKENIZER_SHA
    spec = cast(TokenizerSpec, json.loads(raw))
    assert spec["normalizer"] == {"type": "Replace", "pattern": {"String": " "}, "content": "▁"}
    assert spec["pre_tokenizer"] == {
        "type": "Metaspace", "replacement": "▁", "prepend_scheme": "always", "split": True,
    }
    model = spec["model"]
    assert model["type"] == "BPE" and model["byte_fallback"] and not model["ignore_merges"]
    assert model["fuse_unk"] and model["unk_token"] == "<unk>"
    assert model["dropout"] is model["continuing_subword_prefix"] is model["end_of_word_suffix"] is None
    vocab: dict[str, int] = model["vocab"]
    merges: dict[tuple[int, int], tuple[int, int]] = {}
    for rank, (left, right) in enumerate(model["merges"]):
        merges[vocab[left], vocab[right]] = rank, vocab[left + right]
    codepoints = [(ord(token), i) for token, i in vocab.items() if len(token) == 1]
    added = spec["added_tokens"]
    counts = Counter((token["single_word"], token["lstrip"], token["rstrip"], token["normalized"]) for token in added)
    print(f"added_modes={counts} code_points={len(codepoints)} merges={len(merges)}", flush=True)
    assert set(counts) == {(False, False, False, False), (False, True, False, False)}
    config = (directory / "config.json").read_bytes()
    assert hashlib.sha256(config).hexdigest() == CONFIG_SHA
    labels = cast(dict[str, dict[str, str]], json.loads(config))["id2label"]

    with (directory / "tokenizer.pack").open("wb") as file:
        file.write(struct.pack(">II", 0x53465031, len(codepoints)))
        for cp, i in codepoints:
            file.write(struct.pack(">II", cp, i))
        for value in range(256):
            file.write(struct.pack(">i", vocab.get(f"<0x{value:02X}>", -1)))
        file.write(struct.pack(">I", len(merges)))
        for (left, right), (rank, merged) in sorted(merges.items()):
            file.write(struct.pack(">IIII", left, right, rank, merged))
        file.write(struct.pack(">I", len(added)))
        for item in added:
            file.write(struct.pack(">I?", item["id"], item["lstrip"]))
            binary_string(file, item["content"])
        file.write(struct.pack(">I", len(labels)))
        for index in range(len(labels)):
            binary_string(file, labels[str(index)])
    return Tokenizer.from_file(str(directory / "tokenizer.json"))


def b64(text: str) -> str:
    return base64.b64encode(text.encode("utf-8")).decode("ascii")


def target_cases() -> list[tuple[str, str, bool]]:
    document = (REPO / "docs/ALTERNATIVES.md").read_text(encoding="utf-8")
    block = document.split("<summary>Exact text cases</summary>", 1)[1].split("</details>", 1)[0].strip()
    cases = []
    for row in block.splitlines()[2:]:
        left, right = (part.strip().strip("`") for part in row.strip("|").split("|"))
        expected = left if right == "Same as input" else right
        cases.append((left, expected, left != "zítra ráno pojedeme"))
    assert len(cases) == 18
    return cases


def parity_controls() -> list[str]:
    fixed = ["", " ", "  ", "  ano", "ano  ", "ano  prosím", "a\tb\nc", "mám\u00a0čas",
             "🇨🇿 a 🙂", "e\u0301 a ž", "Příliš žluťoučký kůň", "<mask>", "x<mask>y", "x <mask> y",
             "<bos><eos>", "▁x ▁y", "a /stop 18. 2. 2026", "🫨 \U000f1234 z", "💬<mask>💭", "x\x00y",
             "İstanbul a Brno", "Brno\u0085<mask> Praha", "ano " * 510, "ano " * 513]
    rng = random.Random(64)
    symbols = ["Če", "na", "naïve", "—", "\t", "  ", " ", "€47.50", "?", "🇪🇺", "ž", "Ř",
               "🫨", "z\u0301", "𐐨", "pr", "<mask>", "<eos>", "▁", "něco", "東京", "\u00a0", "Don't"]
    return fixed + ["".join(rng.choices(symbols, k=rng.randrange(1, 25))) for _ in range(300)]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Existing task-owned directory under .reference/tmp")
    directory = cast(Path, parser.parse_args().directory).resolve(strict=True)
    if not directory.is_dir() or (REPO / ".reference/tmp").resolve() not in directory.parents:
        parser.error("directory must be under .reference/tmp")
    tokenizer = build_tokenizer(directory)
    rows = target_cases() + [(text, "", True) for text in parity_controls()]
    with (directory / "cases.txt").open("w", encoding="ascii", newline="\n") as file:
        for index, (text, expected, final) in enumerate(rows):
            lower = text.lower()
            encoded = tokenizer.encode(lower)
            ends = [len(lower[:end].encode("utf-16-le")) // 2 if end > begin else 0
                    for begin, end in encoded.offsets]
            file.write("\t".join((str(index), b64(text), b64(expected), str(int(final)),
                                  ",".join(map(str, encoded.ids)), ",".join(map(str, ends)))) + "\n")
    print(f"Wrote {len(rows)} exact ID and offset cases.")


if __name__ == "__main__":
    main()
