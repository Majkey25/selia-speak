# Changelog

[GitHub releases](https://github.com/Majkey25/selia-speak/releases) include a
signed APK, checksum and release notes.

## DictaTap 1.3.0 - 2027-01-01

- Enable **Offline writing tools** to open a movable panel beside the microphone. Choose natural or verbatim dictation for one recording without changing your usual microphone settings.
- Proofread, rewrite, change the tone, translate to Czech or English, or speak an editing instruction. Review changes to the selection or entire draft before applying them. Undo restores the previous text and selection.
- The panel uses local models even when the regular microphone uses cloud providers. Fixing spaces needs no editing model.

## DictaTap 1.2.2 - 2026-12-29

- The language filter prepares names off the main thread and reuses them when reopened. Smallest first now sorts by download size, including recommended models.
- Selecting a local model keeps cloud dictation paused. DictaTap skips preparation of unused text cleanup models.
- Voice downloads and profile imports survive screen recreation. A rejected download range keeps the saved part for the next attempt.
- Read aloud skips clipped words when character positions are available. English voices read comma-separated millions and billions as numbers.
- Active reading and recording keep the display awake. Tapping outside the copy dialog no longer discards a transcript.

## DictaTap 1.2.1 - 2026-12-28

- Read aloud reuses token matches while preparing Czech text, reducing temporary allocations between phrases.

## DictaTap 1.2.0 - 2026-12-27

- Choose reading aloud or dictation during setup. You can try reading without microphone access. Language selection now carries over to the list of speech models.

## DictaTap 1.1.1 - 2026-12-26

- Selia Speak is now DictaTap. Look for DictaTap in the launcher and Android accessibility settings.
- This update keeps the existing app ID, preferences, downloaded voices and speech models.

## Selia Speak 1.1.0 - 2026-12-23

### Faster

- The speech model stays loaded for two minutes after a dictation, so the next
  one starts and finishes sooner. Android gets the memory back when it needs it.
- Models that show no live words, such as Parakeet, FastConformer, Whisper and
  Moonshine, load while you speak instead of after Stop. On the test phone the
  text arrived in under a second with Parakeet v2, instead of four to five.
- Whisper, Parakeet and Moonshine transcribe on two processor cores.
- Read aloud starts with a shorter first part, so you hear it sooner.

### Fixed

- The app gives the memory of a closed model back to Android. A large speech
  model used to keep about 800 MB until Android stopped the app.
- Pocket TTS reads Czech dates, amounts such as "10 000 Kč" and decimal numbers
  correctly, and no longer pauses after "Dr." or "např.".
- A line of emoji, one phrase the voice cannot say or a notification sound no
  longer ends the whole reading.
- Tapping the microphone while a voice reads stops it and starts dictation with
  one tap.

### Updated

- sherpa-onnx 2.0.4, LiteRT-LM 0.21.0, OkHttp 5.5.1 and the Android toolchain.

## Selia Speak 1.0.0 - 2026-12-18

- Download Czech and English Pocket TTS voices for Read aloud, or import a
  compatible voice of your own.

## Selia Speak 0.1.0 previews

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
