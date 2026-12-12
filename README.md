# Selia Speak

Private Android dictation. Keep your keyboard and choose your local speech model.

Development preview. On a Huawei YAL-L21 with Android 10 and no network, a
recording replayed through the floating microphone was dictated into fields of
installed apps, including YouTube, Chrome, Play Store, Settings and Google Drive
search, and Undo restored them.
Speech recognition also passed on an Android 9 emulator. With TalkBack active
on Huawei, accessibility actions started, finished and undid a dictation.
TalkBack speech and gestures, physical microphone input on Android 11 and
later, OEM keyboards and unplugged battery use remain unverified.
[QA results](docs/QA.md)

Android 9 or later on an arm64 phone. Release APKs contain only arm64 libraries;
debug builds also run on x86_64 emulators. Application ID:
`com.majkeylab.seliaspeak`. English and Czech UI follows the device language.
Speech languages are independent of interface language.

## Use

1. Finish the short introduction and grant microphone access.
2. Read the separate accessibility explanation and enable Selia Speak's service.
   Android 13 and later block this for an APK installed from a file. If Android
   denies access, open Selia Speak's App info, tap ⋮, choose **Allow restricted
   settings**, and enable the service again. The setup screen shows this hint
   unless Google Play installed the app.
3. Search the model catalog by language. Download and select a speech model.
4. Open an editable field with your usual keyboard. Drag the floating microphone
   to a comfortable position, tap to start, and tap again to finish.

The dashboard shows permissions, the selected model, and whether dictation is
enabled. Several models can be installed; one recognizer runs at a time.
Selected, configured, or in-use models cannot be deleted.
Open **Appearance** to choose a system, light, or dark theme and adjust the
floating microphone's opacity and icon. **Place and resize microphone** opens
your system keyboard and the real floating button. Drag the microphone over
the keyboard to move it and drag its handle to resize it. Portrait and
landscape save their positions independently and share the same button size.
Dictation is paused while you position the microphone.

**Test mode** is off by default. To enable it, open **Advanced settings** and
choose **Developer options**. **Try dictation** then opens a temporary practice
field on the dashboard. Android activity recreation and turning off Test mode
discard that draft.

## Models and language modes

The catalog includes multilingual Whisper Tiny/Base/Small INT8, Parakeet TDT
0.6B v2 and v3 INT8, Orukeet v0.1.0 INT8, Omnilingual CTC 300M, English
streaming Zipformer and Parakeet Unified, lightweight English Moonshine Tiny,
multilingual Nemotron 3.5 ASR Streaming INT8, and FastConformer Czech INT8.
FastConformer is a 21 MB Czech-only option. It can handle Czech directly or
through a Czech language route and shows the transcript after Stop.
Whisper Tiny/Base/Small and VoxLingua107 INT8 are separate language detector
downloads. Gemma 4 E2B is the recommended text editing model. Qwen3 1.7B and 0.6B
are smaller alternatives. Exact revisions, sizes, hashes,
languages, and licenses live in [ModelCatalog.kt](app/src/main/java/cz/localvoice/app/ModelCatalog.kt).
The catalog is a checked set of compatible exports, not every model on the internet.

Choose **Installed** to see downloaded models for the current role, or **All models**
to browse downloads. The count follows the active filters. Search and filter by
language, download size, automatic language support, and live recognition.
Select Czech and English together to show models that support both languages.
The speech model with the lowest comparable error for your filtered language,
dictation language or phone language is listed first and marked
**Recommended**. Models without a comparable measurement are never recommended.
Rows show a grade from A to F when there is a measured word or character error
rate. The catalog names the tested language and links its source. Android
measurements also show decode time per 30 seconds of audio and the reference
phone. Choose one language to sort comparable results by error rate or decode
speed. The speed comparison also requires the same reference phone.
Model-declared language support does not establish equal quality in every language.
Select **Benchmark model** on an installed speech model to record up to 30
seconds. The dialog shows the transcript, the recording length, and how long
the installed model took from Stop to result. It runs the model directly,
without applying your usual routing or text cleanup.
Choose **Compare with another model** to run two installed models on the
same recording. The dialog shows both transcripts and each model's time
for verification, loading, and transcription. Select a dictation model
separately from the Models screen.

Advanced settings are collapsed by default:

* Choose a manual language when the model accepts a hint, or automatic transcription.
* Install a language detector and map its supported
  languages to installed recognizers. The app can check the language again at Stop
  when more speech is available. With VoxLingua, if the first ten seconds match
  no route and the recording contains more speech, the app checks the last four
  seconds, then the last eight seconds if needed. If neither matches, it can
  check an ending of at least two seconds after a pause beyond the opening.
  An enabled automatic fallback can handle an unmatched language. With local
  dictation and automatic fallback off, Selia can offer **Transcribe this
  recording** using the selected, installed automatic model. The retry stays on
  the device, including when cloud cleanup is enabled, and applies to that recording.
  You can enable **Use automatic transcription if no route
  matches** to apply the fallback automatically.
  The fallback also tries short recordings when the detector returns no language.
  With live preview available and VoxLingua, an enabled Orukeet fallback can
  show phrases when both opening checks find no route. Stop still checks the
  final recording and uses the configured model when its route matches.
  **Use fallback when language checks disagree** is a separate option. With a
  streaming route, the fallback can transcribe the whole recording when the
  check during recording and the check at Stop pick different assigned
  languages it supports. Selia can check the language early while preparing a
  model with live preview off. Longer recordings can also check for a switch
  near the end.
  With VoxLingua and a compatible fallback installed, Selia can hold new
  preview text after a pause while it verifies the resumed language. When
  the streaming model cannot handle the new language, the complete transcript
  appears after Stop.
  With English Zipformer, VoxLingua and Orukeet or Parakeet v3 selected as the
  language-change fallback, Selia also checks recent audio between pauses
  before showing new words. After it confirms a change, it keeps the
  verified English text visible and uses the full recording at Stop.
  With Orukeet as the fallback and cleanup off, Selia can prepare Orukeet
  during recording to shorten the wait after Stop.
  With either fallback, FastConformer assigned to Czech and cleanup off,
  live preview can add the first Czech phrase after detecting a language
  change across a pause.
  When VoxLingua routes the opening to Parakeet v3 and it is also the fallback
  for language changes, live preview can show both languages as phrases end.
  This preview requires text cleanup to be off. Stop checks the full recording.
* **Add Czech + English** shows which installed models will handle Czech and
  English and which detector will choose the language. It keeps existing
  assignments and fills missing routes. If you have selected FastConformer
  Czech as your speech model, the preset can carry it into a missing Czech
  route. Otherwise it prefers installed Orukeet, then Parakeet v3 for Czech.
  For English it prefers installed Parakeet TDT v2, which made far fewer
  errors through the test phone's microphone but shows its text after Stop,
  then Zipformer, which shows text live. It keeps your compatible
  detector or selects installed VoxLingua. Turn on language routing to use
  the assignments per recording.
* With routing on, **Set default** changes the default model while your
  language routes still handle dictation. **Use without language routing**
  selects an installed model for direct dictation. Turn routing back on in
  Advanced settings to use the saved detector and routes. If the previous
  default served as the fallback, Selia keeps that model as the fallback.
* **Czech and English in one recording** selects Orukeet in automatic language
  mode after you confirm. It turns off language routing. Turn routing back on
  to use your saved assignments again. If Orukeet is missing, the action searches
  **Models** for it.
* Enable live previews with Zipformer or Parakeet Unified for English, or with
  Nemotron for Czech, English and other supported languages. On the 5.5 GiB
  Huawei test phone Parakeet Unified decoded about 6.9 times slower than real
  time and could not show live text, so choose Zipformer on similar phones. Orukeet previews
  phrases during recording, including after the detector selects an Orukeet
  route. The final audio determines which model commits the transcript.
  Orukeet and Parakeet v3 can each recognize Czech and English directly.

English Zipformer restores casing and punctuation as text appears. For a faster
preview in English, choose it directly. Language routing has to listen to the
first few seconds of speech and run the selected detector before opening a
streaming recognizer. The dashboard links directly to models with live text
when the current model produces text after Stop.

To add punctuation and capitalization to Czech and English dictation,
open **Advanced settings → Punctuation and capitalization** and install the
optional model. Live preview shows formatting when the recognizer supplies
interim text. When the draft grows, the formatter revises the end and reuses
earlier formatting while its source words and context stay the same.
Contextual cleanup supplies the final text when selected.
The app preserves the recognized text if the formatting model is unavailable.

Choose optional experimental text cleanup on the dashboard. It uses sentence
context to fix clear recognition errors and respects spoken corrections,
including an explicit request to replace the current dictation. It cannot
rewrite unseen older text outside its bounded context. Review important output.

With a native streaming recognizer and live previews enabled, speech appears as
soon as the recognizer produces text. Local cleanup can polish an unchanged part
of the draft while new words keep appearing. Pending previews coalesce so slow
inference cannot create an unbounded queue.
On devices where Android reports less than 6 GiB of total RAM, Orukeet,
Nemotron and Parakeet Unified can show raw text while recording. When paired
with Gemma 4 E2B or Qwen3 1.7B, these models start cleanup after Stop.
Stop finishes the full Orukeet transcript and runs its optional text cleanup.
With live preview on and no text selected, you can see the transcript while
cleanup runs after Stop. The result replaces that draft when cleanup finishes.
If you select text to replace, the replacement appears after processing finishes.
After Stop, tap **Use original transcript** to finish with the recognized text,
even while recognition is still running.
If cleanup fails and the original text fits the same field, this action
stays available for eight seconds by default. Android 10 and later can extend
it through **Time to take action** in Accessibility settings. When the window
expires, the app offers the original text to copy.
Cleanup edits only this dictation, including when
you discard a thought and dictate a replacement. It does not rewrite older field text.
Choose the active cleanup model separately from the speech model. Several can be
installed; only the selected cleanup model runs. The browser marks Gemma 4 E2B
as recommended. On the test Huawei it kept a 963-character Czech passage intact
and answered short edits in about 8 seconds, where Qwen3 1.7B dropped most of
that passage and took about 14 seconds. It is a 2.6 GB download. After a cleanup
model downloads, the app prepares it once on the GPU, so the first dictation does
not wait for that one-time step.
[Measurements](docs/QA.md#gemma-4-e2b-as-the-default-cleanup-model). This feature
remains experimental and off by default. Review the result.

**Spoken correction cue** is a separate setting in Text cleanup. Enter a
phrase such as `Dictation correction`. Dictate a sentence, pause, say the
cue as a sentence of its own, and repeat the complete corrected sentence.
After Stop the full transcript appears. Tap **Use shorter edit** to replace
the sentence before the cue while preserving the rest. **Undo** restores the
field and selection from before dictation. The cue applies to the current
recording and uses the recognizer's sentence boundaries. When the recognizer
hears the exact phrase, automatic cleanup keeps the recognized text intact.
A quoted, repeated, or incomplete cue offers no replacement. This option
works with contextual cleanup off and uses no editing model. Clear the phrase
to turn it off.

Recording is bounded to 15 minutes and the transcript to 50,000 UTF-16 code units.
If recording is interrupted, Selia can transcribe speech captured before
the interruption. On Android 10 and later, if Android reports that it muted
the microphone, Selia stops recording and tells you. If no speech was captured,
your draft stays intact.
Hardware memory, latency, battery use, and language accuracy require device checks.

## Privacy and safe insertion

Selia Speak requires no account and includes no advertising or analytics. By
default, speech recognition and optional text editing run on your phone.
Downloads contact Hugging Face and GitHub and verify pinned byte counts and
SHA-256 hashes. Recording starts only when you request it. Audio and temporary
transcripts are processed in memory.

In **Cloud providers**, choose separately whether to share audio for
transcription or the dictated text for cleanup. Both options start off.
After Stop, transcription can send the trimmed recording, up to ten minutes,
and cleanup can send the current transcript and editing instructions.
The cleanup profile can also share the recognized language code when available.
Existing editor text and selection stay on the phone.

**Ask before each send** is on by default for each task. The prompt shows the
destination and the audio duration or the exact transcript. With a local
speech model ready, **Keep on device** transcribes the recording on the phone
and skips any configured cloud cleanup for that dictation. Canceling the audio
prompt discards the recording. Declining cleanup keeps the original transcript.
The same applies when the corresponding prompt expires after one minute.
If the cleanup profile allows sharing the language, each prompt offers a choice
between sending just the transcript and sending it with the language code.
Turn off the prompt for a task to send automatically when you finish dictation.

If recording stops on its own while either cloud option is on, nothing is sent.
Return to the same field, reopen the keyboard if needed, and tap the checkmark
to finish or **Cancel** to discard the recording. Selia discards it after one
minute or if you change the field, its text or the cursor position.

Choose a preset or an HTTPS endpoint with the OpenAI-compatible API for that
task. The experimental **Gemini 4 Live** and **Gemini 4 Live Translate**
presets send audio to Google's Gemini Live API after Stop. Select a target
language in the Translate preset to insert the translation as text.
Google lists free-tier limits of 65,000 tokens per minute for
[Gemini 4 Live](https://aistudio.google.com/docs/rate-limits#gemini-4-live)
and 20,000 for [Gemini 4 Live Translate](https://aistudio.google.com/docs/rate-limits#gemini-4-live-translate).
Check your project's active quota in [Google AI Studio](https://aistudio.google.com/rate-limit).
If cloud transcription fails and a local speech model is ready, Selia offers
to transcribe the same recording on the device in the spoken language. This
option skips cloud cleanup and makes no further upload. A Gemini Live HTTP 429
shows the provider limit.
Google may use audio submitted to free services to improve its products. Its
terms require Paid Services when making API clients available to users in the
EEA, Switzerland, or the UK. See the [Gemini API terms](https://aistudio.google.com/docs/terms).

Each request includes the selected model ID and uses your API key to
authenticate. Saving a key leaves sending off until you enable the task.
Selia protects API keys with Android Keystore and excludes them from backup.
If saving fails, the form keeps your changes open for another attempt. Check
the saved sending status before dictating. If the profile changed elsewhere,
close the form and reopen it to see the current settings.
The provider handles submitted data under its own terms and may bill you.
Disable a task to stop future requests or remove its profile and key.
Data already received stays subject to the provider's retention policy.

Accessibility identifies the active field and inserts requested text. Fields
reported as passwords, numeric or phone inputs are blocked. Compose editors that
omit their input type are supported only as editable text controls with a text
replacement action. Their numeric intent cannot be inferred reliably; password
flags still block access. When such an editor reports no caret, dictation is
added at the end of its text. In Chromium web editors that omit their input type
and native editors that report formatting, Stop offers the transcript to
copy so existing formatting stays intact. The same Copy option is available
when Android reports a field at its text snapshot limit. When cleanup produces
different text and the app cannot insert it, choose **Copy edited** or **Copy original**.
Interim updates in supported fields replace only this dictation's span.
Field, cursor, and application changes block further updates.
Cancel and Undo restore text only while the field still matches.
If final recognition fails or returns no words, Selia can offer the last
preview that the editor accepted. It restores the original field first and
labels the preview as partial. Only the dictated words are offered for copying.
When formatting or cleanup changes the insertion, the original is available
beside **Undo** for the same accessibility timeout. **Use original transcript** restores
the recognized wording if it fits the same unchanged field. Otherwise,
**Copy original** copies the recognized speech and leaves the field intact.
**Undo** can still restore the field as it was before dictation.
Selia keeps the full recognized transcript when cleanup returns an empty
edit for dictated words, removes most of a long passage, or proposes replacing
earlier dictation using only words from the new passage. When a shorter
proposal contains text, **Use shorter edit** applies it while the field still
matches. An explicit request to discard the entire dictation can still clear it.
Copy requires an explicit action and shares text with the system clipboard.

[Privacy, terms, and deletion](https://majkey25.github.io/selia-speak/).

## Build and verify

Use JDK 17, Android SDK 36, Android NDK 28.2.13676358, CMake 3.22.1, and
the repository's Gradle wrapper:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. Debug signing is for local
testing; it is not a Google Play production signing configuration.

Run the same Astral ty check as CI from the repository root:

```powershell
uvx --python 3.12 --with tokenizers==0.23.3 ty@1.0.0 check
```

For a Google Play upload on Windows, build a release bundle and sign it:

```powershell
.\gradlew.bat :app:bundleRelease :app:lintRelease --console=plain
pwsh -NoProfile -File scripts/sign-bundle.ps1 -Bundle app/build/outputs/bundle/release/app-release.aab -Destination release/selia-speak-0.1.0-1.aab
```

The signing command creates or reuses a dedicated upload key under
`%USERPROFILE%/.android/selia-speak`, restricted to the current Windows user.
Its password is encrypted with Windows DPAPI. Preserve this directory and the
Windows profile needed to decrypt it; export the password securely before moving
machines. It is separate from Google's Play App Signing key. The command verifies
the signed bundle and refuses to overwrite an existing destination.

The explicit `SemanticModelInstrumentedTest` requires the installed catalog editing
model. Set `-e semanticModel` to `gemma-4-e2b-editing`, `qwen3-17b-editing` or
`qwen3-06b-editing` where a test accepts it. The test exercises real inference and fails when the model is missing.
`LiveDictationInstrumentedTest` requires Zipformer, Qwen3 1.7B and the pinned public
audio fixture. It combines native recognition and cleanup with a supplied final
correction, without testing microphone capture or accessibility insertion.
Add `-e powerOverlayCompareIdle true` to the [floating microphone power benchmark](docs/QA.md#measuring-the-floating-microphone-through-the-keyboard)
to measure paused and ready dictation with the same keyboard and editor.
The comparison adds one 20-second stage per round. The report is
`cache/floating-dictation-idle-control-power.txt`, or
`cache/floating-dictation-idle-control-discharge.txt` in battery-only mode.
See [QA](docs/QA.md) for evidence and gaps.

## License and origin

Original Selia Speak material is source-visible proprietary. Official binaries
may be used without charge under [LICENSE](LICENSE); additional source or
commercial rights require written permission. This is not an open-source license.

Based on [Local Voice at 51181a9](https://github.com/Majkey25/local-voice-android/tree/51181a9b9646afe4c3509a8f479a8cdacf0eabe2).
That previously published material retains its MIT grant. Dependencies, models,
and contributors retain their rights. See [third-party notices](THIRD_PARTY_NOTICES.md).
