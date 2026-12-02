"""Score manually transcribed references against device-produced text."""

import argparse
import re
import unicodedata
from pathlib import Path


def read_transcripts(path: Path) -> dict[str, list[str]]:
    transcripts: dict[str, list[str]] = {}
    with path.open(encoding="utf-8-sig") as source:
        for line_number, line in enumerate(source, start=1):
            sample, tab, transcript = line.rstrip("\r\n").partition("\t")
            if not tab or not sample or sample != sample.strip() or "\t" in transcript:
                raise ValueError(
                    f"{path}:{line_number}: expected sample ID, tab, transcript"
                )
            if sample in transcripts:
                raise ValueError(
                    f"{path}:{line_number}: duplicate sample ID {sample!r}"
                )
            text = unicodedata.normalize("NFC", transcript.casefold()).replace("’", "'")
            transcripts[sample] = re.findall(r"[^\W_]+(?:'[^\W_]+)*", text)
    return transcripts


def word_distance(reference: list[str], hypothesis: list[str]) -> int:
    previous = list(range(len(hypothesis) + 1))
    for index, expected in enumerate(reference, start=1):
        current = [index]
        for position, observed in enumerate(hypothesis, start=1):
            current.append(
                min(
                    previous[position] + 1,
                    current[-1] + 1,
                    previous[position - 1] + (expected != observed),
                )
            )
        previous = current
    return previous[-1]


def score(
    reference: dict[str, list[str]], hypothesis: dict[str, list[str]]
) -> tuple[int, int]:
    missing = reference.keys() - hypothesis.keys()
    extra = hypothesis.keys() - reference.keys()
    if missing or extra:
        raise ValueError(
            f"Sample IDs differ. Missing: {sorted(missing)}. Extra: {sorted(extra)}."
        )
    words = sum(map(len, reference.values()))
    if not words:
        raise ValueError("Reference must contain at least one word")
    errors = sum(
        word_distance(expected, hypothesis[sample])
        for sample, expected in reference.items()
    )
    return errors, words


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "reference", type=Path, help="UTF-8 TSV of manually transcribed audio"
    )
    parser.add_argument(
        "hypothesis", type=Path, help="UTF-8 TSV of device transcriptions"
    )
    args = parser.parse_args()
    try:
        reference = read_transcripts(args.reference)
        errors, words = score(reference, read_transcripts(args.hypothesis))
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
    print(
        f"WER {errors / words:.2%} (word edits: {errors}/{words}, samples: {len(reference)})"
    )


if __name__ == "__main__":
    main()
