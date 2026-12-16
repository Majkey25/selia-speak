# Changelog

## Selia Speak 0.1.0 previews

[GitHub releases](https://github.com/Majkey25/selia-speak/releases)
include a signed APK, checksum and release notes.
From Preview 133 the Android version code equals the preview number.

- **Preview 142 - 2026-12-16:** read visible text aloud or start at a tap
  with an offline voice. Dictate line and paragraph breaks in English or
  Czech. Search by model and language together. Fix spacing before existing
  spaces and resume interrupted model downloads when a server rejects a range.

- **Preview 136 - 2026-12-10:** the APK is 46% smaller (27.9 MB) and the app
  opens about 30% faster on the test phone because R8 now removes unused
  library code; catalog tab labels no longer touch the divider.
- **Preview 135 - 2026-12-10:** speech model cards show the memory each model
  used on the test phone; plainer model names; the release APK is 30% smaller
  because it contains only the arm64 libraries phones use.
- **Preview 134 - 2026-12-10:** a large cleanup model and a large speech model
  no longer load together on phones below 6 GiB of RAM; text cleanup keeps
  Chinese and other unspaced text intact; side-by-side catalog tabs.
- **Preview 133 - 2026-12-10:** Czech and English in one recording reach the
  bilingual model more often; corrected text and Undo appear before the
  cleanup model closes; proprietary license restored.

The sections below record the Local Voice project that Selia Speak is based on.

## Local Voice 0.4.0 - 2026-08-25

### Added

- The speech-language picker always offers English, Czech, German, French, and Spanish.
- Supported system and keyboard languages appear first without hiding other choices.

### Changed

- The complete application interface, accessibility disclosure, overlay feedback, errors, and controls now use English by default.
- New installations default to English speech recognition while saved language profiles remain unchanged.

## Local Voice 0.3.2 - 2026-08-22

### Fixed

- Recalibration applies confirmed dictionary entries before proposing corrections, so accepted terms are not suggested again.
- Calibration accuracy now reports raw recognition against cumulative personal corrections.

## Local Voice 0.3.1 - 2026-08-22

### Changed

- Tier-one calibration scripts now contain 180 to 260 words for roughly two minutes of natural reading.
- Consecutive recognition mistakes in a name or product are proposed as one phrase correction.

### Safety

- Calibration rejects correction phrases longer than four words instead of creating broad dictionary rules.

## Local Voice 0.3.0 - 2026-08-22

### Added

- Per-language dictionary with exact local corrections.
- Exact-trigger text snippets.
- Guided local voice-recognition calibration with reviewable suggestions.
- Raw, Light, and Polished cleanup levels.
- Bubble size and opacity controls.
- Push-to-talk with separate cancel and undo actions.

### Changed

- Personalization now persists independently for each language profile.
- Dictionary corrections run before snippets and semantic cleanup.

### Security

- Calibration audio remains in bounded RAM and is discarded after analysis.
- Dollar signs and backslashes in dictionary output are inserted literally.
