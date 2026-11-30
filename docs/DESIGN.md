# Selia Speak UI

Voice: plain, quiet, factual. Explain the next action.

## Tokens

* Ink `#16243C`, Canvas `#F4F7FB`, White `#FFFFFF`.
* Azure `#245BDB`, Teal `#14735A`, Danger `#B3261E`.
* System sans for content. System monospace for model sizes and measurements.
* Spacing: 4, 8, 12, 16, 24, 32 dp. Minimum control target: 48 dp.
* Signature: an S-shaped speech waveform. No decorative motion.

## Layout

```text
Selia Speak
Ready to dictate / next required action
[Setup checklist when needed]
[Next setup step / Resume]
[Pause when ready]

Speech model, language and live/batch mode
[Change model]
Text cleanup (experimental)
[Choose cleanup model / Enable cleanup]
[How text cleanup works, collapsed]
[Permissions]

Advanced settings [collapsed]
Privacy, terms and data deletion
```

Onboarding has an introduction and a permission explanation. The user can reach
the dashboard before finishing setup. Status names the missing step.

The model browser uses role, installed-only, search, language and capability
filters, with a matching-model count. Role changes reset filters. Model rows show
download size separately from memory requirements. A measured error rate receives
an A to F grade next to its percentage and language. Details give the test set,
method and source. Missing measurements remain unknown. Sorting by error ranks
the largest group sharing the chosen language, metric, test set, and method.

Advanced settings contain manual/automatic language, installed-model routing,
live preview and Developer options. The Czech + English preset fills the two
assignments while routing is paused. Test mode is off by default. Enabling it
adds Try dictation to the dashboard. Benchmark model is available on installed
speech model rows and shows the resulting transcript and measured time.
Practice text survives in-app navigation in Activity memory, with an explicit
clear action. Activity recreation and turning off Test mode discard the draft.
Practice and benchmarking create no recording or transcript history.

## Local dictation quality

[Phravia](https://phravia.com/) is the former VoiceFlow. Its Android listing
documents a movable microphone beside the existing keyboard and independent
local or cloud choices for recognition and cleanup. The public material
establishes insertion into the focused field. Support for live partial text
in the current Android app remains unverified.
[Android listing](https://play.google.com/store/apps/details?id=com.omkar.voiceflow)

[Wispr Flow for Android](https://docs.wisprflow.ai/articles/5906198129-starting-your-first-dictation-on-android)
requires internet and documents insertion after Done. Its
[Backtrack](https://docs.wisprflow.ai/articles/5373093536) keeps phrases used
literally and drops clear abandoned wording. Google
[Rambler](https://support.google.com/pixelphone/answer/17468539?hl=en)
keeps the field clear while it listens and offers basic offline cleanup.
Advanced conversational edits require internet.

Selia Speak uses the existing keyboard, local speech models and optional
downloadable local cleanup. Installed models need no account, key or
subscription. Live preview means the active engine emits partials before
Stop. A batch model reports its processing state until it has final text.
Keep preview and final insertion bound to the same draft. Spoken correction
can replace text from that dictation and Undo restores the original field.

Use a real editor with text on both sides of the caret for acceptance.
After installing models, test Czech and English with the network off.
Check early partials, clear and literal corrections, exact text on both
sides of the insertion, Cancel, Undo, and a changed caret. For live cleanup,
the corrected text must appear before Stop. Record first visible text and
Stop-to-insertion times on the phone. Track switching languages inside one
utterance separately from routing between recordings.

## Verification

Inspect portrait, landscape, large text, dark mode, keyboard visibility, download
errors, permission denial and return from Android settings on a real device.
Parent owns integrated build and device checks.
