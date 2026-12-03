import unittest

from check_power_report import check_report

RUN = "run_id=00000000-0000-0000-0000-000000000001"
ENGLISH = "zipformer-en-streaming"
CZECH = "parakeet-tdt-v3-int8"
DETECTOR = "voxlingua107-ecapa-int8-lid"
DIRECT = f"overlay_dictation_{ENGLISH}"
ROUTING_EN = f"overlay_routed_{DETECTOR}_{ENGLISH}"
ROUTING_CS = f"overlay_routed_{DETECTOR}_{CZECH}"


def report(*, battery_only: bool = True) -> str:
    power = f"battery_only={str(battery_only).lower()}"
    gauge_state = (
        "0/3/4114/280/710000/null" if battery_only else "2/4/4114/280/710000/null"
    )
    first = [
        "overlay_idle_paused",
        "overlay_idle_keyboard",
        "overlay_speaker_only",
        DIRECT,
        ROUTING_EN,
        "overlay_speaker_only_cs",
        ROUTING_CS,
    ]
    lines = [f"{RUN} event=started {power} stages=0"]
    for index, name in enumerate(first + first[::-1], start=1):
        stage = f"{RUN} for_stage={index}"
        if name in (DIRECT, ROUTING_EN, ROUTING_CS):
            language, words, model = (
                ("cs", 11, CZECH) if name == ROUTING_CS else ("en", 17, ENGLISH)
            )
            lines.extend(
                [
                    (
                        f"{stage} event=dictation_transcript language={language} reference_words={words} word_edits=0 "
                        "first_word_matches=true last_word_matches=true"
                    ),
                    (
                        f"{stage} event=dictation_timing {power} recording_ms=5100 recording_cpu_ms=3111 "
                        "stop_ms=537 stop_cpu_ms=424 undo_verified=true"
                    ),
                ]
            )
            models = f"{DETECTOR},{model}" if name != DIRECT else model
            lines.append(f"{stage} event=recent_model_verification models={models}")
            if name != DIRECT:
                lines.append(
                    f"{stage} event=verified_route model={model} language={language}"
                )
        lines.append(
            f"{RUN} round={(index - 1) // 7} stage={name} {power} stage_index={index} wall_ms=20000 "
            f"samples=40 coverage_ms=19600 mean_ua=-400000 current_integral_nah=-2177778 "
            f"charge_delta_uah=-2000 initial={gauge_state} final={gauge_state}",
        )
    return "\n".join([*lines, f"{RUN} event=completed {power} stages=14"])


class PowerReportTest(unittest.TestCase):
    def test_complete_report_retains_the_coverage_and_charge(self) -> None:
        summary = check_report(report(), usb_diagnostic=False)
        self.assertIn("minimum current coverage 98.0%", summary)
        self.assertIn("Charge counter delta -28000 µAh", summary)

    def test_wired_report_requires_explicit_diagnostic_mode(self) -> None:
        wired = report(battery_only=False)
        with self.assertRaisesRegex(ValueError, "requested power mode"):
            check_report(wired, usb_diagnostic=False)
        self.assertTrue(
            check_report(wired, usb_diagnostic=True).startswith("USB diagnostic only.")
        )

    def test_report_rejects_lost_coverage_and_partial_stage_evidence(self) -> None:
        baseline = report()
        truncated = "\n".join(
            line for line in baseline.splitlines() if "stage_index=6 " not in line
        )
        no_route = "\n".join(
            line
            for line in baseline.splitlines()
            if "for_stage=5 event=verified_route" not in line
        )
        cases = {
            "battery": baseline.replace("final=0/3/", "final=2/4/", 1),
            "coverage": baseline.replace("coverage_ms=19600", "coverage_ms=0", 1),
            "Undo": baseline.replace("undo_verified=true", "undo_verified=false", 1),
            "stages": truncated,
            "route": no_route,
            "complete": baseline.replace("event=completed", "event=invalid"),
            "discharge current": baseline.replace(
                "current_integral_nah=-2177778", "current_integral_nah=0"
            ),
            "different runs": baseline.replace(
                RUN, "run_id=00000000-0000-0000-0000-000000000002", 1
            ),
        }
        for expected, text in cases.items():
            with (
                self.subTest(expected=expected),
                self.assertRaisesRegex(ValueError, expected),
            ):
                check_report(text, usb_diagnostic=False)
