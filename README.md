# DictaTap

**Dictate offline on Android with the keyboard you already use.** DictaTap
is a free alternative to cloud transcription. Pick a speech model for your
language, download it once, and tap the floating microphone in a text field.
Your phone transcribes the recording without an account, API key, or
per-minute fee.

[Download the latest APK](https://github.com/Majkey25/selia-speak/releases/latest) ·
[Choose a model](#choose-a-speech-model) ·
[Read aloud](docs/READ_ALOUD.md) ·
[Privacy and deletion](https://majkey25.github.io/selia-speak/) ·
[Test results](docs/QA.md)

**Android 9+ · 64-bit ARM · English and Czech interface.** You can dictate in
any language supported by your installed model, regardless of the interface
language. Optional cloud transcription and cleanup are both off by default.

> **Version 1.3.0** adds an optional floating pencil for offline dictation, proofreading, rewriting and translation.
> Your downloaded models, voices and settings stay in place.
> [What changed](CHANGELOG.md)

<p align="center">
  <img src="store/screenshots/en/1-microphone.png" width="30%" alt="Positioning the floating microphone above Gboard">
  <img src="store/screenshots/en/3-speech-models.png" width="30%" alt="Speech model catalog with a language filter, error rate and download size">
</p>

*Microphone placement and model browser in Preview 133.
[More screenshots in English and Czech](store/screenshots/).*

## Your first dictation

1. Install the APK from [GitHub Releases](https://github.com/Majkey25/selia-speak/releases).
   Allow microphone access during setup.
2. Review how DictaTap uses Android Accessibility to locate the active
   field and insert your words. If you agree, enable its service in Android.
3. Tap **Choose speech model**, filter by language, then **Download** and
   **Select** a model. Check that the dashboard says **Ready to dictate**.
4. Open a note, tap an editable field to show your keyboard, then tap the
   floating microphone. Speak and tap **Stop**. Review the text before sending
   it. **Undo** restores the previous text and selection while the field
   still matches.

To try this offline, turn off Wi-Fi and mobile data after the download and
repeat step 4. To practice inside DictaTap, enable **Advanced settings →
Developer options → Test mode** and open **Try dictation** on the dashboard.
The practice field is temporary.

<details>
<summary>Microphone missing, in the way, or unavailable in one app?</summary>

- Check **Review permissions** and resume paused dictation. If Android
  reports a disconnected service, turn DictaTap off and on in Accessibility.
- On Android 13 and later, Android may restrict accessibility for APKs
  installed from a file. If you trust the APK and Android denied access,
  open DictaTap's **App info → ⋮ → Allow restricted settings**, then
  return to Accessibility.
- Use **Appearance → Place and resize microphone** to drag the button over
  your keyboard and adjust its size. Portrait and landscape remember their
  own positions. You can also change the icon, opacity, and theme.
- Try a plain text field. DictaTap skips inputs marked as passwords,
  numbers, or phone numbers. Some apps omit input types or limit text editing.
  When it cannot safely insert a result, DictaTap can offer **Copy**.

</details>

## Write and edit offline

Turn on **Offline writing tools** on the dashboard. With dictation enabled,
tap the pencil beside the microphone in a supported text field. Drag the
panel heading to move it. Collapse it to keep typing with your keyboard.

- **Verbatim** inserts the local recognizer's words without a second editing
  pass. **Natural speech** uses your local cleanup model for punctuation,
  false starts and spoken corrections. Both use the usual Stop and Undo controls.
- Select a passage or leave the cursor in a draft to edit the entire field.
  Tap **Edit by voice** and say, for example, “Change Monday to Tuesday.”
  Tap Stop. The spoken instruction stays out of the draft.
- **Proofread** suggests corrections. When word boundaries match, you can
  turn individual corrections off. You can also rephrase, change the tone,
  shorten a draft or translate it into English or Czech.
- Check the suggestion. **Replace selection** or **Replace entire field**
  applies it. **Undo** restores the earlier text and selection. Changing the
  target, text or selection closes the panel.
- If an app cuts off the replacement, check the field. The recovery dialog
  lets you copy the suggestion or the entire original field for one minute.

**Fix spacing** works without an editing model. For other text edits and
natural speech, download and select a model under **Text cleanup**. You can
then turn automatic cleanup off for the regular microphone. Choosing **Stop
using this model** on the active cleanup model also turns off the pencil.
Speech actions also need a local speech model. The pencil uses only local
models even if you enabled cloud providers for the regular microphone.

Edit up to 1,500 characters at once. A long voice instruction or multibyte
text may require a smaller selection. Small models can miss corrections or
change the meaning. Check names, numbers and dates before accepting. For
Czech translation, prefer Qwen3 1.7B over 0.6B if your device has enough
memory. Only the larger of these two models translated our short test
sentences correctly in both directions.

## Choose a speech model

You only need one speech-to-text (STT) model to start. Install several if
you want to switch between languages, compare accuracy, or trade download
size for live text. These are examples from the
[model catalog](app/src/main/java/cz/localvoice/app/ModelCatalog.kt).

| When you want | Try | Download | When text appears |
| --- | --- | ---: | --- |
| A small Czech model | FastConformer Czech | 21 MB | After Stop |
| A small English model | Moonshine Tiny English | 44 MB | After Stop |
| Live English dictation | Zipformer English | 73 MB | While speaking |
| English transcription after recording | Parakeet TDT 0.6B v2 | 661 MB | After Stop |
| Czech and English with one model | Orukeet v0.1.0 | 671 MB | In phrases, then a final pass |
| Live multilingual dictation | Nemotron 3.5 Streaming | 682 MB | While speaking, if the phone keeps up |

Sizes are rounded. The catalog also includes Whisper Tiny, Base and Small,
Parakeet v3, Parakeet Unified English, and Omnilingual ASR. Combine a name
and languages in any order, such as `parakeet cestina` or `whisper en cs`.
Accents are optional. Clearing the search keeps your other filters.
Select **More filters** for download size, automatic language
selection, or live recognition. Selecting two languages shows models that
support both. Use **Installed** to manage downloads. Switch away from a
model and remove its assignments before deleting it. If a download stops,
try again. Files that pass verification are reused. If the server refuses
to resume, the app requests the affected file once from the beginning.

**An example trade-off.** Zipformer shows English as you speak and takes
about a ninth of the storage of Parakeet v2. On the same
[12 English clips on a Huawei YAL-L21](docs/QA.md#library-comparison-behavior),
Parakeet v2 had a 4.62% word error rate and Zipformer had 31.92%. Your
voice, microphone, and surroundings can change the results.

**Compare two models on your phone.** Open **Benchmark model** on an
installed recognizer, choose **Compare with another model**, and record
up to 30 seconds. Both models receive the same audio. Compare their words
and elapsed times, including verification and loading. This test runs
locally and bypasses language routing and cleanup. Select your preferred
model separately.

<details>
<summary>How to read recommendations, speed, and memory</summary>

**Recommended** marks the lowest comparable measured error among the
filtered speech models for a language. The card identifies the test, language,
and word or character error rate. A lower rate means fewer errors on that
test. Models without a comparable measurement cannot earn the recommendation.

Choose one language to sort by error rate or decode speed. Speed comparisons
need the same reference phone. Catalog timings measure decoding with the
model loaded. Your wait after Stop can also include loading and editing.
[Memory measurements](docs/QA.md#memory-each-speech-model-adds-on-huawei)
come from short recordings on one Huawei YAL-L21. Longer recordings can use
more RAM. A model that supports streaming can still be too slow to keep up.

</details>

## Read aloud

<img src="store/screenshots/en/6-read-aloud.png" width="30%" align="right" alt="Offline Android voices and downloadable Supertonic 3 and Kokoro voices, filtered by language">

Use **Read aloud** on the dashboard to listen
to text in another app. Choose a language and a text-to-speech (TTS) voice,
play a sample, then opt in to show a separate movable button. Your dictation
model and reading voice are independent. For Czech and English, compare
**Pocket TTS**, **Supertonic 3** and installed Android voices. For English,
you can also try **Kokoro 82M**. Play the same sample at your preferred speed before turning
on the floating button.

- **Read screen** speaks visible text the app makes available through Android
  Accessibility.
- **Start here** lets you tap a text block to begin there. Use **Stop reading**
  to end playback. Some apps expose an entire paragraph as one block, which
  can include lines beyond the screen.

A downloaded voice pack runs in DictaTap. With an installed Android
offline voice, the phone's separate speech engine receives the text. DictaTap
keeps no reading history and sends none of this text to its dictation
or cloud providers. [Voice setup, privacy, and limits](docs/READ_ALOUD.md)

<br clear="right">

## More control over dictation

### Live text and languages

Turn on **Live text preview** with a compatible model. Leave the cursor
where you want the words to appear. If you select text to replace, DictaTap
waits until you finish. The final transcript can differ from a preview.

For one language, choose it manually when the model allows, or use a
model with automatic language selection. If you often switch languages,
there are two different use cases.

| How you speak | What to set up |
| --- | --- |
| One language per recording | In **Advanced settings**, install a language detector and assign an installed recognizer to each language. **Add Czech + English** can fill missing assignments. Enable language routing to use them. |
| Czech and English in the same recording | **Czech and English in one recording** selects Orukeet in automatic mode and turns off routing. Your saved routes remain available. Mixed-language accuracy is [still limited](docs/QA.md#frozen-czech-and-english-comparison-on-huawei). |

<details>
<summary>Routing, fallback, and language changes</summary>

A separate VoxLingua107 or Whisper detector can pick a recognizer for each
recording. Listening for the language delays the first live words. DictaTap
can check again at Stop using more of the recording. The detector
can miss a short phrase or a change of language.

- **Set default** keeps your routes active. **Use without language routing**
  selects a model directly and preserves assignments for later.
- Enable **Use automatic transcription if no route matches** to let an
  installed automatic model handle unmatched speech. With this off, local
  dictation can offer **Transcribe this recording** as a one-time local retry
  that also skips cloud cleanup.
- **Use fallback when language checks disagree** can send the full recording
  to a compatible local model when two assigned languages are detected at
  different stages. Preview text may pause or change while DictaTap checks
  the resumed speech.

</details>

### Punctuation and corrections

- **Punctuation and capitalization** adds optional on-device formatting for
  Czech and English. Zipformer English also includes a punctuation model.
- **Dictate line breaks** lets you say “Milk new line Bread” to put the
  two items on separate lines. “New paragraph” leaves a blank line. The
  Czech commands are “nový řádek” and “nový odstavec”. Turn this on under
  **Text cleanup** for local dictation with AI cleanup off. It only changes
  words between phrases in a multiline field after Stop. If you meant the
  words literally, choose **Use original transcript**.
- **Spoken correction cue** lets you define a phrase such as “Dictation
  correction”. Say “Meet me at five. Dictation correction. Meet me at six.”
  After Stop, **Use shorter edit** can replace the earlier sentence with
  “Meet me at six.” This relies on recognized sentence boundaries and works
  without an editing model.
- **Text cleanup** is experimental and off by default. A separate local model
  can correct recognition mistakes and follow spoken revisions in this
  dictation. Gemma 4 E2B is the recommended model. Qwen3 1.7B and 0.6B are
  smaller downloads. Editing can add substantial
  [memory use and delay](docs/QA.md#memory-each-cleanup-model-adds-on-huawei),
  especially on phones that defer cleanup until Stop.

Review changes before sending. **Use original transcript** keeps the
recognizer's wording. **Undo** restores the field as it was before you
dictated. If the editor changes, use the offered copy action instead.

## How it works

Dictation, writing tools and reading share Android accessibility access. They have separate
controls and process different inputs.

### Dictation

```mermaid
flowchart TD
    Audio["Microphone audio in memory"] --> Local["Local speech model"]
    Local --> Text["Transcript"]
    Audio -.->|After Stop if enabled| CloudSTT["Cloud transcription"]
    CloudSTT --> Text
    Text --> Field{"Safe to insert?"}
    Text --> Edit["Optional local editing"]
    Edit --> Field
    Text -.->|Separate opt-in| CloudEdit["Cloud cleanup"]
    CloudEdit --> Field
    Field -->|Yes| Insert["Insert and offer Undo"]
    Field -->|No| Copy["Offer Copy if possible"]
```

[VoiceAccessibilityService](app/src/main/java/cz/localvoice/app/VoiceAccessibilityService.kt)
checks the active field, selection, and keyboard. It manages the floating
microphone and verifies the target before each write.
[DictationRecognition](app/src/main/java/cz/localvoice/app/DictationRecognition.kt)
handles language and model selection.
[RecognitionEngine](app/src/main/java/cz/localvoice/app/RecognitionEngine.kt)
uses sherpa-onnx for recognition, and
[VoicePipeline](app/src/main/java/cz/localvoice/app/VoicePipeline.kt)
handles capture and local editing with LiteRT-LM.

### Read aloud

```mermaid
flowchart TD
    Screen["Read screen"] --> Visible["Accessible text blocks"]
    Here["Start here"] -->|Tap a block| Visible
    Visible -->|Skip marked passwords| Choice{"Selected voice"}
    Choice --> Pack["Pack in DictaTap"]
    Choice --> Android["Android TTS engine"]
    Pack --> Play["Audio playback"]
    Android --> Play
```

[ScreenReader](app/src/main/java/cz/localvoice/app/ScreenReader.kt) requests
text only when you start reading. [ScreenText](app/src/main/java/cz/localvoice/app/ScreenText.kt)
uses the current app's accessible blocks and word positions where available.
[ReaderPlayback](app/src/main/java/cz/localvoice/app/ReaderPlayback.kt)
speaks the result in chunks. The reader takes no screenshots, runs no OCR,
and never invokes the speech recognizer or text cleanup.

## Privacy and safe insertion

No DictaTap account, ads, or analytics. To keep dictation offline, install
the models you need and leave both options in **Cloud providers** off.

| What you do | What happens to your data |
| --- | --- |
| Download a model | [ModelRepository](app/src/main/java/cz/localvoice/app/ModelRepository.kt) checks file sizes and SHA-256 hashes. Hugging Face, GitHub, and their delivery services receive ordinary download requests. Voice downloads may use a different host. |
| Dictate locally | Audio and transcripts stay in memory during processing. DictaTap saves no recording or dictation history. The recording limit is 15 minutes and the transcript limit is 50,000 UTF-16 code units. |
| Write to another app | The receiving app controls inserted text. DictaTap temporarily retains the previous field for Undo. Changing the field, its contents, or the cursor can interrupt insertion. DictaTap never sends a message or submits a form. |
| Choose Copy | Only an explicit copy action puts the result on the system clipboard. Android and other apps control access from there. |
| Read text aloud | A voice pack processes the text inside DictaTap. An Android voice passes it to the phone's speech engine, which has its own privacy practices. |

### Optional cloud providers

Transcription and cleanup have independent settings and use your own API
key. Saving a key leaves sending off. Each task defaults to **Ask before
each send**. You can enable automatic sending after Stop for either task.
The provider can bill you and retain submissions under its own terms.

| Task | What the provider can receive after Stop |
| --- | --- |
| Cloud transcription | Trimmed recording, up to 10 minutes, plus the target language if translating |
| Cloud text cleanup | Current transcript, editing instructions, and optionally the recognized language code |

Both requests include a model ID and authenticate with your key. They
exclude existing editor contents, the selection, and text collected by the
reader. Android Keystore protects stored keys. App data is excluded from
Android backup.

<details>
<summary>Confirmation, recovery, and provider settings</summary>

- The confirmation shows the destination and audio duration or full
  transcript. With a local recognizer ready, **Keep on device** transcribes
  locally and skips cloud cleanup for this recording. Declining transcription
  discards the recording. Declining cleanup keeps the transcript.
  Unanswered prompts expire after a minute.
- If recording ends automatically with cloud processing enabled, nothing
  goes out until you confirm completion in the same field. Cancel to
  discard it. The recording expires after a minute.
- A failed cloud transcription can offer an on-device retry using the
  spoken language. This makes no further upload.
- Choose a preset or a compatible HTTPS endpoint. Experimental Gemini Live
  presets send audio after Stop. The translation preset inserts translated
  text. Check the provider's [terms](https://aistudio.google.com/docs/terms)
  and [project quota](https://aistudio.google.com/rate-limit) before use.
- Disable a task to stop future requests, or remove the provider profile
  and stored key. The provider handles deletion of past submissions.

</details>

[Privacy policy, terms, and deletion instructions](https://majkey25.github.io/selia-speak/) ·
[Policy source for this branch](docs/index.html) ·
[Contact the developer](mailto:majkeylab@gmail.com)

## Evidence and limits

On a Huawei YAL-L21 running Android 10 without network access, a
[17-word English replay](docs/QA.md#dictation-into-fields-of-installed-apps)
through the floating microphone reached fields in Chrome, YouTube, Settings,
Google Play, and Google Drive. Undo restored the fields. Recognition also
passed on an Android 9 emulator.
[TalkBack actions](docs/QA.md#talkback-on-huawei) started, finished, and
undid dictation on the Huawei.

These checks cover specific builds and inputs. Physical microphone input
on Android 11+, manufacturer keyboards, spoken TalkBack feedback and
gestures, and unplugged battery use still need verification. Dictation
results do not establish reader compatibility. See [QA](docs/QA.md)
for test conditions and [the specification](docs/SPEC.md) for behavior.

## Build and verify

The Android application ID is `com.majkeylab.seliaspeak`. Release builds
target `arm64-v8a`. Debug builds also include `x86_64` for emulators.

Use JDK 17, Android SDK 37, NDK 28.2.13676358, and CMake 3.22.1.
Run the [CI checks](.github/workflows/android.yml) from the repository root
on Windows with the Gradle wrapper and uv.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease --console=plain
uvx --python 3.12 --with tokenizers==0.23.3 ty@1.0.0 check
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. CI runs
additional model-free device tests on Android API 28 and 36.

<details>
<summary>Native tests, power measurements, and release signing</summary>

`SemanticModelInstrumentedTest` needs an installed editing model. Tests
that accept `-e semanticModel` take `gemma-4-e2b-editing`, `qwen3-17b-editing`,
or `qwen3-06b-editing`. `LiveDictationInstrumentedTest` needs Zipformer,
Qwen3 1.7B, and the pinned audio fixture. It covers recognition and cleanup
with a supplied final correction. Microphone capture and accessibility
insertion need separate checks.

Add `-e powerOverlayCompareIdle true` to the
[floating microphone power benchmark](docs/QA.md#measuring-the-floating-microphone-through-the-keyboard)
to compare paused and ready dictation with the same keyboard and editor.
This adds a 20-second stage per round. See
`cache/floating-dictation-idle-control-power.txt` or
`cache/floating-dictation-idle-control-discharge.txt` in battery-only mode.

To prepare a Google Play bundle, choose a new destination for this version.

```powershell
.\gradlew.bat :app:bundleRelease :app:lintRelease --console=plain
pwsh -NoProfile -File scripts/sign-bundle.ps1 -Bundle app/build/outputs/bundle/release/app-release.aab -Destination release/selia-speak-upload.aab
```

The [signing script](scripts/sign-bundle.ps1) creates or reuses the upload
key under `%USERPROFILE%/.android/selia-speak`. Windows DPAPI protects its
password. Preserve that directory and the Windows profile needed to decrypt
it. Export the password securely before changing machines. Google Play App
Signing uses a separate key. The script verifies the signed bundle and
refuses to overwrite an existing destination.

</details>

## License and origin

The original Selia Speak source is available under the [MIT License](LICENSE).

The inherited [Local Voice revision](https://github.com/Majkey25/local-voice-android/tree/51181a9b9646afe4c3509a8f479a8cdacf0eabe2)
retains its MIT grant. Dependencies, voices, and models retain their own
licenses. See [third-party notices](THIRD_PARTY_NOTICES.md).
