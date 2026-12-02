import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from score_transcripts import score, word_distance


class ScoreTranscriptsTest(unittest.TestCase):
    def test_edit_distance_counts_substitutions_insertions_and_deletions(self) -> None:
        self.assertEqual(word_distance(["a", "b", "c"], ["a", "x", "c"]), 1)
        self.assertEqual(word_distance(["a"], ["a", "b", "c"]), 2)
        self.assertEqual(word_distance(["a", "b"], []), 2)
        self.assertEqual(
            score({"words": ["a"], "silence": []}, {"words": [], "silence": ["b"]}),
            (2, 1),
        )
        with self.assertRaisesRegex(ValueError, "at least one word"):
            score({"silence": []}, {"silence": []})

    def test_cli_matches_ids_and_normalizes_punctuation_case_and_czech_accents(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reference = Path(directory) / "reference.tsv"
            hypothesis = Path(directory) / "phone.tsv"
            reference.write_text(
                "01\tŽluťoučký kůň.\n02\tDon’t run today!\n", encoding="utf-8"
            )
            hypothesis.write_text(
                "02\tDON'T run\n01\tŽluťoučký KŮŇ\n", encoding="utf-8"
            )
            command = [
                sys.executable,
                str(Path(__file__).with_name("score_transcripts.py")),
                str(reference),
                str(hypothesis),
            ]
            result = subprocess.run(command, capture_output=True, text=True, check=True)
            self.assertEqual(
                result.stdout.strip(), "WER 20.00% (word edits: 1/5, samples: 2)"
            )

            hypothesis.write_text("01\tžluťoučký kůň\n03\tunpaired\n", encoding="utf-8")
            result = subprocess.run(
                command, capture_output=True, text=True, check=False
            )
            self.assertEqual(result.returncode, 1)
            self.assertIn("Missing: ['02']. Extra: ['03']", result.stderr)

            hypothesis.write_text("01\tfirst\n01\tduplicate\n", encoding="utf-8")
            result = subprocess.run(
                command, capture_output=True, text=True, check=False
            )
            self.assertEqual(result.returncode, 1)
            self.assertIn("duplicate sample ID '01'", result.stderr)
