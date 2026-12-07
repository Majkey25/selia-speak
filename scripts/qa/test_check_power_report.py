import unittest

from check_power_report import check_report

RUN = "run_id=00000000-0000-0000-0000-000000000001"
ENGLISH = "zipformer-en-streaming"
CZECH = "parakeet-tdt-v3-int8"
DETECTOR = "voxlingua107-ecapa-int8-lid"
DIRECT = f"overlay_dictation_{ENGLISH}"
ROUTING_EN = f"overlay_routed_{DETECTOR}_{ENGLISH}"
ROUTING_CS = f"overlay_routed_{DETECTOR}_{CZECH}"


def report(
    *,
    battery_only: bool = True,
    zero_current: bool = False,
    current_divisor: int = 1,
    charge_delta: int = -2000,
) -> str:
    power = f"battery_only={str(battery_only).lower()}"
    gauge_state = "0/3/4114/280" if battery_only else "2/4/4114/280"
    first = [
        "overlay_idle_paused",
        "overlay_idle_keyboard",
        "overlay_speaker_only",
        DIRECT,
        ROUTING_EN,
        "overlay_speaker_only_cs",
        ROUTING_CS,
    ]
    current_by_stage = [
        -400_000,
        -410_000,
        -450_000,
        -620_000,
        -650_000,
        -480_000,
        -690_000,
    ]
    lines = [f"{RUN} event=started {power} stages=0"]
    for index, name in enumerate(first + first[::-1], start=1):
        mean = current_by_stage[first.index(name)]
        if index > len(first) and name == ROUTING_CS:
            mean = -460_000
        if zero_current:
            mean = 0
        mean //= current_divisor
        integral = round(mean * 19_600 / 3_600)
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
            f"samples=40 coverage_ms=19600 mean_ua={mean} current_integral_nah={integral} "
            f"charge_delta_uah={charge_delta} initial={gauge_state}/710000/null "
            f"final={gauge_state}/{710000 + charge_delta}/null",
        )
    return "\n".join([*lines, f"{RUN} event=completed {power} stages=14"])


class PowerReportTest(unittest.TestCase):
    def test_complete_report_retains_the_coverage_and_charge(self) -> None:
        summary = check_report(report(), usb_diagnostic=False)
        self.assertIn("minimum current coverage 98.0%", summary)
        self.assertIn("Charge counter delta -28000 µAh", summary)
        self.assertIn("Keyboard idle vs paused: -10000 / -10000", summary)
        self.assertIn(
            "Direct English dictation vs playback: -170000 / -170000", summary
        )
        self.assertIn(
            "Routed English dictation vs playback: -200000 / -200000", summary
        )
        self.assertIn("Routed Czech dictation vs playback: -210000 / +20000", summary)

    def test_disagreeing_current_retains_the_complete_discharge_report(self) -> None:
        baseline = report(current_divisor=-1000, charge_delta=-1000)
        summary = check_report(baseline, usb_diagnostic=False)
        self.assertIn("Battery report complete", summary)
        self.assertIn("Charge counter delta -14000 µAh", summary)
        self.assertIn("direction", summary)
        self.assertIn("raw device units", summary)
        self.assertIn("Routed English dictation vs playback: +200 / +200", summary)
        self.assertNotIn(" mA", summary)

        for delta in (0, 1000):
            with (
                self.subTest(delta=delta),
                self.assertRaisesRegex(ValueError, "discharge"),
            ):
                check_report(
                    report(current_divisor=-1000, charge_delta=delta),
                    usb_diagnostic=False,
                )

        missing_charge = baseline.replace(
            "charge_delta_uah=-1000", "charge_delta_uah=unsupported", 1
        ).replace("final=0/3/4114/280/709000/null", "final=0/3/4114/280/null/null", 1)
        with self.assertRaisesRegex(ValueError, "discharge"):
            check_report(missing_charge, usb_diagnostic=False)

        for inconsistent_charge in (
            baseline.replace("charge_delta_uah=-1000", "charge_delta_uah=-1001", 1),
            baseline.replace(
                "final=0/3/4114/280/709000/null", "final=0/3/4114/280/null/null", 1
            ),
        ):
            with self.assertRaisesRegex(ValueError, "inconsistent charge"):
                check_report(inconsistent_charge, usb_diagnostic=False)

    def test_discharge_current_has_one_direction_in_every_stage(self) -> None:
        for divisor in (1, -1000):
            baseline = report(current_divisor=divisor)
            stage = next(
                line for line in baseline.splitlines() if "stage_index=1 " in line
            )
            mean = -400_000 // divisor
            integral = round(mean * 19_600 / 3_600)
            for candidate in (0, -mean):
                altered = stage.replace(
                    f"mean_ua={mean}", f"mean_ua={candidate}"
                ).replace(
                    f"current_integral_nah={integral}",
                    f"current_integral_nah={round(candidate * 19_600 / 3_600)}",
                )
                with (
                    self.subTest(divisor=divisor, candidate=candidate),
                    self.assertRaisesRegex(ValueError, "consistent polarity"),
                ):
                    check_report(
                        baseline.replace(stage, altered, 1), usb_diagnostic=False
                    )

    def test_wired_report_requires_explicit_diagnostic_mode(self) -> None:
        wired = report(battery_only=False)
        with self.assertRaisesRegex(ValueError, "requested power mode"):
            check_report(wired, usb_diagnostic=False)
        summary = check_report(wired, usb_diagnostic=True)
        self.assertTrue(summary.startswith("USB diagnostic only."))
        self.assertNotIn("Mean current differences", summary)

    def test_battery_comparison_requires_current_across_the_stage(self) -> None:
        baseline = report()
        stage = next(line for line in baseline.splitlines() if "stage_index=4 " in line)
        cases = {
            "stage duration": stage.replace("wall_ms=20000", "wall_ms=19600"),
            "current coverage": stage.replace(
                "samples=40 coverage_ms=19600", "samples=2 coverage_ms=500"
            ).replace("current_integral_nah=-3375556", "current_integral_nah=-86111"),
            "usable current coverage": stage.replace("samples=40", "samples=2"),
        }
        for expected, shortened in cases.items():
            with (
                self.subTest(expected=expected),
                self.assertRaisesRegex(ValueError, expected),
            ):
                check_report(
                    baseline.replace(stage, shortened, 1), usb_diagnostic=False
                )

        longer = stage.replace(
            "wall_ms=20000 samples=40 coverage_ms=19600",
            "wall_ms=40000 samples=80 coverage_ms=39600",
        ).replace("current_integral_nah=-3375556", "current_integral_nah=-6820000")
        with self.assertRaisesRegex(ValueError, "stage duration"):
            check_report(baseline.replace(stage, longer, 1), usb_diagnostic=False)

    def test_current_summary_agrees_with_its_integral(self) -> None:
        baseline = report()
        valid_rounding = baseline.replace(
            "current_integral_nah=-2177778", "current_integral_nah=-2177780", 1
        )
        self.assertIn(
            "Battery report complete",
            check_report(valid_rounding, usb_diagnostic=False),
        )

        for field, altered in (
            ("mean", baseline.replace("mean_ua=-400000", "mean_ua=400000", 1)),
            (
                "integral",
                baseline.replace(
                    "current_integral_nah=-2177778", "current_integral_nah=-2177774", 1
                ),
            ),
            (
                "rounding tie",
                baseline.replace(
                    "current_integral_nah=-2177778", "current_integral_nah=-2177781", 1
                ),
            ),
        ):
            with (
                self.subTest(field=field),
                self.assertRaisesRegex(ValueError, "current mean and integral"),
            ):
                check_report(altered, usb_diagnostic=False)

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
            "power snapshot": baseline.replace(
                "4114/280/710000/null", "4114/280/null", 1
            ),
            "coverage": baseline.replace("coverage_ms=19600", "coverage_ms=0", 1),
            "Undo": baseline.replace("undo_verified=true", "undo_verified=false", 1),
            "stages": truncated,
            "route": no_route,
            "complete": baseline.replace("event=completed", "event=invalid"),
            "discharge current": report(zero_current=True),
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
