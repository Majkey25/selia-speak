"""Check the saved 14-stage bilingual keyboard benchmark report."""

import argparse
from pathlib import Path
from uuid import UUID

Record = dict[str, str]
STAGE_WINDOW_MS = 20_000
GAUGE_SAMPLE_INTERVAL_MS = 500
# Allow one 500 ms sampling interval at each stage boundary.
STAGE_TIMING_TOLERANCE_MS = 2 * GAUGE_SAMPLE_INTERVAL_MS
MICROAMP_MILLISECONDS_PER_NANOAMP_HOUR = 3_600


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def parse_report(text: str) -> list[Record]:
    records: list[Record] = []
    for line_number, line in enumerate(text.splitlines(), start=1):
        record: Record = {}
        for field in line.split():
            key, separator, value = field.partition("=")
            require(
                bool(separator and key and value) and key not in record,
                f"Invalid field on line {line_number}",
            )
            record[key] = value
        require(bool(record), f"Empty record on line {line_number}")
        records.append(record)
    return records


def check_report(text: str, *, usb_diagnostic: bool) -> str:
    records = parse_report(text)
    require(len(records) >= 2, "Missing run boundaries")
    power = "false" if usb_diagnostic else "true"
    start, end = records[0], records[-1]
    run_id = str(UUID(start["run_id"]))
    require(
        all(row.get("run_id") == run_id for row in records),
        "Records belong to different runs",
    )
    require(
        start
        == {"run_id": run_id, "event": "started", "battery_only": power, "stages": "0"},
        "The report did not start in the requested power mode",
    )
    require(
        end
        == {
            "run_id": run_id,
            "event": "completed",
            "battery_only": power,
            "stages": "14",
        },
        "The 14-stage run did not complete in the requested power mode",
    )

    stages = [row for row in records[1:-1] if "stage_index" in row]
    require(
        [int(row["stage_index"]) for row in stages] == list(range(1, 15)),
        "Missing, repeated or reordered stages",
    )
    names = [row["stage"] for row in stages]
    direct, routed_english, routed_czech = names[3], names[4], names[6]
    english = direct.removeprefix("overlay_dictation_")
    detector_model, _, english_route = routed_english.removeprefix(
        "overlay_routed_"
    ).rpartition("_")
    czech = routed_czech.removeprefix(f"overlay_routed_{detector_model}_")
    require(
        direct.startswith("overlay_dictation_")
        and routed_english.startswith("overlay_routed_")
        and bool(english and detector_model and czech)
        and english == english_route
        and routed_czech == f"overlay_routed_{detector_model}_{czech}"
        and english != czech,
        "Expected distinct English and Czech routes and a direct English control",
    )
    forward = [
        "overlay_idle_paused",
        "overlay_idle_keyboard",
        "overlay_speaker_only",
        direct,
        routed_english,
        "overlay_speaker_only_cs",
        routed_czech,
    ]
    require(
        names == forward + forward[::-1]
        and [row["round"] for row in stages] == ["0"] * 7 + ["1"] * 7,
        "The second round must repeat the complete first round in reverse order",
    )

    evidence: dict[tuple[int, str], Record] = {}
    for row in records[1:-1]:
        if "stage_index" in row:
            require("event" not in row, "A stage record must not contain a run event")
            continue
        if row.get("event") == "app_network_traffic":
            require(
                row.get("tx_bytes") == row.get("rx_bytes") == "0",
                "The local traffic check failed",
            )
            continue
        key = (int(row["for_stage"]), row["event"])
        require(key not in evidence, "Duplicate stage evidence")
        evidence[key] = row

    coverage_fractions: list[float] = []
    mean_currents: dict[tuple[str, str], int] = {}
    integral = 0
    charge_deltas: list[int] = []
    verification_modes: set[str] = set()
    for index, row in enumerate(stages, start=1):
        require(row["battery_only"] == power, f"Power mode changed at stage {index}")
        if not usb_diagnostic:
            require(
                all(
                    row[key].split("/")[:2] == ["0", "3"]
                    for key in ("initial", "final")
                ),
                f"Stage {index} did not start and finish on a discharging battery",
            )
        wall, coverage, samples = (
            int(row["wall_ms"]),
            int(row["coverage_ms"]),
            int(row["samples"]),
        )
        # PowerMeter.calculate excludes gaps of two sampling intervals or longer.
        maximum_coverage = (samples - 1) * (2 * GAUGE_SAMPLE_INTERVAL_MS - 1)
        require(
            samples >= 2 and 0 < coverage <= min(wall, maximum_coverage),
            f"Stage {index} has no usable current coverage",
        )
        if not usb_diagnostic:
            require(
                STAGE_WINDOW_MS <= wall <= STAGE_WINDOW_MS + STAGE_TIMING_TOLERANCE_MS,
                f"Invalid stage duration at index {index}: {wall} ms",
            )
            require(
                wall - coverage <= STAGE_TIMING_TOLERANCE_MS,
                f"Stage {index} current coverage is {coverage} of {wall} ms. "
                f"Battery comparisons require all but {STAGE_TIMING_TOLERANCE_MS} ms of each stage.",
            )
        require(
            row["mean_ua"] != "unsupported"
            and row["current_integral_nah"] != "unsupported",
            f"Stage {index} is missing the current reading or integral",
        )
        mean = int(row["mean_ua"])
        stage_integral = int(row["current_integral_nah"])
        # Both values round the same weighted sum with ties toward positive infinity.
        difference = abs(
            mean * coverage - stage_integral * MICROAMP_MILLISECONDS_PER_NANOAMP_HOUR
        )
        require(
            2 * difference < coverage + MICROAMP_MILLISECONDS_PER_NANOAMP_HOUR,
            f"Stage {index} has inconsistent current mean and integral",
        )
        coverage_fractions.append(coverage / wall)
        integral += stage_integral
        mean_currents[row["round"], row["stage"]] = mean
        if row["charge_delta_uah"] != "unsupported":
            charge_deltas.append(int(row["charge_delta_uah"]))

        name = row["stage"]
        if name not in (direct, routed_english, routed_czech):
            continue
        language = "cs" if name == routed_czech else "en"
        model = czech if language == "cs" else english
        timing = evidence.pop((index, "dictation_timing"), {})
        require(
            timing.get("undo_verified") == "true"
            and timing.get("battery_only") == power
            and all(
                int(timing.get(key, "-1")) >= 0
                for key in (
                    "recording_ms",
                    "recording_cpu_ms",
                    "stop_ms",
                    "stop_cpu_ms",
                )
            ),
            f"Stage {index} is missing confirmed Undo timing",
        )
        transcript = evidence.pop((index, "dictation_transcript"), {})
        require(
            transcript.get("language") == language
            and transcript.get("reference_words")
            == ("11" if language == "cs" else "17")
            and 0 <= int(transcript["word_edits"]) <= (1 if language == "cs" else 0)
            and all(
                transcript.get(key) in ("true", "false")
                for key in ("first_word_matches", "last_word_matches")
            ),
            f"Stage {index} is missing the expected transcript result",
        )
        if name != direct:
            route = evidence.pop((index, "verified_route"), {})
            require(
                route.get("model") == model and route.get("language") == language,
                f"Stage {index} is missing the expected route",
            )
        verifications = [
            event
            for event in ("recent_model_verification", "full_model_verification")
            if (index, event) in evidence
        ]
        require(
            len(verifications) == 1,
            f"Stage {index} is missing a single verification record",
        )
        verification = verifications[0]
        verified = evidence.pop((index, verification))["models"].split(",")
        require(
            model in verified and (name == direct or detector_model in verified),
            f"Stage {index} did not verify the selected model files",
        )
        verification_modes.add(verification)

    require(
        not evidence and len(verification_modes) == 1,
        "Unexpected or inconsistent stage evidence",
    )
    summary = f"{run_id}: 14 stages verified, minimum current coverage {min(coverage_fractions):.1%}"
    if usb_diagnostic:
        return f"USB diagnostic only. {summary}."
    require(integral < 0, "The gauge did not report net discharge current")
    charge_delta = (
        f"{sum(charge_deltas):+d} µAh"
        if len(charge_deltas) == len(stages)
        else "incomplete"
    )
    overview = (
        f"Battery report complete. {summary}. Sampled current integral {integral / 1000:.3f} µAh. "
        f"Charge counter delta {charge_delta}. Gauge calibration unverified."
    )
    comparisons = (
        ("Keyboard idle vs paused", "overlay_idle_keyboard", "overlay_idle_paused"),
        ("Direct English dictation vs playback", direct, "overlay_speaker_only"),
        (
            "Routed English dictation vs playback",
            routed_english,
            "overlay_speaker_only",
        ),
        ("Routed Czech dictation vs playback", routed_czech, "overlay_speaker_only_cs"),
    )
    lines = [
        overview,
        "Additional average battery draw over sampled intervals (round 1 / round 2)",
    ]
    for label, workload, control in comparisons:
        deltas = [
            (mean_currents[round_id, control] - mean_currents[round_id, workload])
            / 1000
            for round_id in ("0", "1")
        ]
        lines.append(f"{label}: {deltas[0]:+.1f} / {deltas[1]:+.1f} mA")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "report", type=Path, help="Saved report from the 14-stage bilingual benchmark"
    )
    parser.add_argument(
        "--usb-diagnostic",
        action="store_true",
        help="Check a wired run without accepting it as battery evidence",
    )
    arguments = parser.parse_args()
    report: Path = arguments.report
    usb_diagnostic: bool = arguments.usb_diagnostic
    try:
        print(
            check_report(
                report.read_text(encoding="utf-8-sig"), usb_diagnostic=usb_diagnostic
            )
        )
    except (OSError, KeyError, ValueError) as error:
        parser.exit(1, f"Power report rejected: {error}\n")


if __name__ == "__main__":
    main()
