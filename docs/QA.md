# Selia Speak verification

## Faster dictation in 1.1.0, 23 December 2026

All runs used the Huawei YAL-L21 on Android 10 over USB, shared with other
test sessions under a lock. Debug builds of 1.0.0 (`e428216`) and 1.1.0 ran
the same temporary probe. It pressed the real floating microphone, replayed
the pinned 3.8 s `parakeet-en.wav` at recording pace into the field of another
app, pressed Stop and waited until Undo appeared. Each of the 28 runs
inserted all 17 words and Undo restored the field.

| Model | Stop to inserted text, 1.0.0 | Stop to inserted text, 1.1.0 |
| --- | ---: | ---: |
| Parakeet TDT v2 | 4.99, 4.04 s | 0.90, 0.65, 0.69 s |
| Whisper Base | 2.97, 2.81 s | 1.42, 1.30 s |
| Moonshine Tiny | 1.11, 1.02 s | 0.40, 0.38, 0.40 s |
| Orukeet with live preview | 0.73, 0.22, 0.26 s | 0.22, 0.24, 0.20 s |
| Zipformer English | 0.36, 0.28, 0.31 s | 0.37, 0.29, 0.31 s |

Models that show live words already loaded during recording in 1.0.0, so
their Stop time stays the same. Reuse of the loaded model shortens their
start. Nemotron showed its first words 4.28 s after the tap with a cold start
and after 1.80 s in the next dictation. Zipformer changed from 2.0 to 1.9 s,
which the clip itself limits.

A second probe decoded one English and one Czech clip four times per setting.
Transcripts were identical with one and two threads. Zipformer, Whisper Base,
Moonshine, both Parakeet TDT models and Orukeet also gave the same text on
sherpa-onnx 1.13.6 and 2.0.4. The table shows the later decodes on 2.0.4.

| Model | One thread | Two threads | Process CPU, one / two |
| --- | ---: | ---: | ---: |
| Parakeet TDT v3 | 1.07 s | 0.66 s | 1.07 / 1.40 s |
| Whisper Base | 1.96 s | 1.27 s | 1.96 / 2.49 s |
| Moonshine Tiny | 0.23 s | 0.17 s | 0.23 / 0.38 s |
| FastConformer Czech | 0.09 s | 0.07 s | 0.09 / 0.14 s |
| Nemotron 3.5 streaming | 3.18 s | 2.07 s | 3.18 / 4.83 s |

Models that decode after Stop now use two threads. This reverses the earlier
[single-thread choice](#parakeet-v3-thread-comparison) for Parakeet, because
the user waits for this decode and a reused model saves the CPU time of
opening it again. Streaming models keep one thread. Parakeet Unified needed
about 26 s for 6.6 s of speech in 1.1.0 and did not finish four decodes in
170 s in 1.0.0. It is still too slow for this phone.

Closing a model used to leave its memory in the process. After an Orukeet
decode and close, process PSS stayed at 822 MB for as long as it was sampled.
The app now asks the C allocator to return freed pages after each native model
closes. These are the samples from one run:

| Stage | Process PSS | Free above Android's low-memory threshold |
| --- | ---: | ---: |
| Before loading | 86 MB | 2,399 MB |
| Idle, 10 s after the dictation closed it | 826 MB | 1,807 MB |
| Released | 101 MB | 2,531 MB |

A separate run confirmed the two-minute limit. The cache still held the model
after 110 s and had released it by 124 s.

Gemma 4 E2B on LiteRT-LM 0.21.0 matched seven of the eight contextual repair
cases kept in the log. The run stopped at its 175 s limit before the rest. The
miss was `plamene` to `pramene`, as before. Each edit took 8.2 to 9.4 s. Czech Pocket TTS produced speech at about 1.8
times playback speed. The first sentence was ready 2.8 to 3.2 s after the
request, including opening the voice.

The ONNX Runtime function table in sherpa-onnx 2.0.4 extends the vendored
version 27 header without reordering it. Both ABIs export `OrtGetApiBase` and
use 16 KiB pages.

Reviews found the misread Czech amounts and dates, the split abbreviations,
the memory accounting of an idle model and a wait for an unneeded model after
an empty recording. JVM tests cover the spoken numbers and sentence breaks. The
same cases gave the same text on the phone's own regex engine. Physical
microphone speech, other phones and battery discharge were not measured.

## Dictation, model search and downloads, 16 December 2026

The expanded debug suite passed all 414 JVM tests with no skips. Both debug
APKs, the unsigned ARM64 release APK and the release bundle built. Lint
reported zero errors, 20 debug warnings and 21 release warnings. The native
voice callback was still present in both release outputs after shrinking.
These checks cover the working tree, including the reader described below.

* The editor tests cover word boundaries before existing spaces, combining
  accents, literal insertion inside a word and unchanged URL input.
* The spoken line and paragraph commands are opt-in. Tests cover Czech and
  English, unsuitable fields, persistence and putting the original words
  back after formatting.
* Search tests cover native names, accents, regional tags and combinations
  of languages with a model name. A language code in a combined query must
  match a supported language.
* Model and voice downloads simulate a server rejecting a range. The retry
  starts at byte zero, preserves earlier progress on a short interruption
  and checks the final file. A second rejection terminates the attempt.

On Android 16 the new line-break setting survived activity recreation
without an installed editing model. The catalog test verified that clearing
the search preserves the installed filter and that `parakeet cestina` finds
two models in the full catalog. The initial test timed out. The updated
test scrolls to the filter and checks its selection before counting results.
The four reader settings tests also passed.

## Read aloud, 16 December 2026

The optional [reader](READ_ALOUD.md) first ships in version 142. These
checks cover its development builds. Preview 141 predates the reader.

The debug APK and instrumentation APK built successfully. All 401 JVM
tests passed, including 69 for the reader, voice packs and playback.
Debug lint completed with 20 warnings and no errors. An Android 16
emulator ran the six reader instrumentation tests together in 49.867 s.
All six passed.

The ARM64 release APK and app bundle also built. R8 warned about Kotlin
metadata. Inspection of the DEX in both outputs confirmed the native
callback `VoiceProgressCallback.invoke([F)Ljava/lang/Integer;` survived
shrinking. Both packages contain the ARM64 sherpa JNI library. Voice packs
remain separate downloads. These were local build checks only. The release
variant still needs playback testing on a physical phone.

On an Android 16 x86_64 emulator, the debug build verified the installed
voice files before loading each model. `ReaderVoiceInstrumentedTest`
generated the following mono PCM for a short public test sentence in each
language using the first speaker at normal speed.

| Model | Language | Sample rate | Samples |
| --- | --- | ---: | ---: |
| Supertonic 3 | Czech | 44,100 Hz | 142,270 |
| Supertonic 3 | English | 44,100 Hz | 90,326 |
| Kokoro 82M | English | 24,000 Hz | 40,941 |

The test checks the duration, finite samples and a signal above 0.001. It
also verifies that the installed Kokoro pack refuses Czech. This does not
grade pronunciation, speaker preference or performance on an ARM phone.
Both pinned packs were downloaded and verified on the host before staging
them on the emulator. No personal text or speech was used.

For a dedicated test device, pass `-e readerPacks installed` to the Android
test runner with `ReaderVoiceInstrumentedTest`. Use `-e readerPacks download`
only when the device should fetch the packs. The four settings tests in
`ReaderSettingsScreenInstrumentedTest` run without model downloads. They
cover language search, enabling the reader and choosing an Android voice.

For the overlay test, use a fresh, disposable debug emulator with Supertonic
installed and no enabled accessibility services. Run
`ReaderOverlayInstrumentedTest` with `-e readerOverlayEmulator true`.
The fixture places a clickable Czech sentence underneath the selection
overlay. With Supertonic 3, both **Start here** and **Read screen** produced
active Android playback. **Stop reading** ended each stream and the
underlying button received no click. The fixture restores its test settings.
This caught a playback failure missed by the synthesis test. Android
requires complete float frames in the audio buffer, including at 44.1 kHz.

In the debug app, the dashboard and the Czech F1 sample were accessible
without microphone or accessibility permission. After the two opt-ins, the
[floating button](reader/access.png) appeared above Android Settings.
The first overlay check used a fixture in the app process. The follow-up
used a button in a separate package and process (`com.majkeylab.seliaspeak.test`).
Android system dialogs initially covered the fixture. The device controller
and test runner also competed for the single UI automation connection.
After dismissing those dialogs and releasing the controller, the test
passed in 24.889 s. Both modes played and stopped with the external button
intact. This checks a native Android button. Installed system voices on
physical phones and individual third-party accessibility trees still need
device checks.

## Optional cloud consent, 2 December 2026

The JVM transport tests use a local HTTPS server and synthetic credentials.
They check the exact WAV sample range and cleanup payload, no follow-up after
redirect or retry responses, strict bounded response parsing, and cancellation
before transmission or while a response is pending.

On the Huawei YAL-L21, both optional settings initially showed Off. The
instrumented tests used Android Keystore and verified profile persistence, task
isolation and revocation. A separate editor test replayed the pinned English
PCM through the floating microphone flow. It checked cloud transcription alone,
both tasks together, and local Zipformer followed by cloud cleanup. Each case
required zero requests before Stop, the expected task endpoints and cleanup
input, and Undo restoring the original text and selection. Its injected HTTP
responses avoided external requests and real credentials.

```powershell
adb -s DEVICE shell am instrument -w -e cloudOverlay true -e class 'cz.localvoice.app.CloudSettingsInstrumentedTest,cz.localvoice.app.CloudServiceInstrumentedTest' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The editor test requires accessibility and microphone permissions, no existing
cloud profiles, and the pinned `files/parakeet-en.wav`. The cleanup-only case
also requires the installed Zipformer English model.

### Per-request confirmation

The local HTTPS suite checked the exact WAV bytes and multipart field names,
and compared cleanup requests with and without the optional language code.
All 254 JVM tests passed, including the six cloud transport tests. Android lint,
debug, instrumentation and release APK assembly, and the Astral ty check passed.

On the Huawei YAL-L21 with no default network, the editor replay covered the
automatic settings, separate approval of audio and text, declining audio,
declining cleanup, and a selection change while approval was pending.
It observed no transport call before the corresponding approval, no upload
after audio was declined or the selection changed, and insertion of the
original transcript when cleanup was declined. It verified Undo on committed
dictations and included native Zipformer with cloud cleanup. Requests used a
test transport and no external provider. The Keystore test verified persisted
sharing settings and rejected a stale profile after the settings changed.

### Keeping one dictation on the phone

The Huawei YAL-L21 test ran with no default network and replayed the pinned
English PCM through the floating microphone flow. With both cloud tasks
enabled and cloud cleanup set to send automatically, **Keep on device** ran
the installed Zipformer model and inserted all 17 reference words into the
selected range. The injected transport observed zero calls. Undo restored the
original text and the selected range. A cloud-only setup offered no local
action. The two instrumented tests passed on the completed run. The first run
timed out waiting for insertion after declining cloud cleanup. The repeat
passed that existing control. No external provider or real credentials were
used. All 254 JVM tests, Android lint, and debug, test, and release assembly passed.

JUnit completed both device tests in 74.364 seconds. The debug APK SHA-256 was
`7bfd94b65918b471de38a0420e0124d516874998f39d5aa5e7823271079c2458`
and the instrumentation APK SHA-256 was
`6ba5a302ba2ad5bb0895a0ed665d45dbfeb853f003bfc6de393300b5a6bbfa69`.
The successful run used the same command as above. Install both APKs with the
accessibility service off, then enable it once the test editor opens. Earlier
attempts stopped while the service was binding or the test required exact
button presentation casing.

The approval window leaves input focus in the editor. Its buttons were
verified with touch. Hardware keyboard navigation does not reach that window.
The prompt expires after one minute. Live vendor requests and screen reader
navigation were not exercised.

#### Consent recheck on the 10 December routing candidate

The current debug build passed the ten editor scenarios and the Android
Keystore test on the offline Huawei YAL-L21 in 109.219 s. The scenarios
included separate approval of audio and text, declining each stage,
changing the editor selection during approval, and sending text with or
without the language label. **Keep on device** used native Zipformer,
inserted all 17 reference words and made no call to the injected
transport. Undo restored the text and selection. All 14 JVM cloud
profile and transport tests passed.

The device run replayed fixed PCM and used a synthetic transport. It
checks the actions and requests at the service boundary. The
[editor trace](../.reference/huawei-return-paused/current-cloud-consent-trace.log),
[JUnit output](../.reference/huawei-return-paused/current-cloud-consent-test.log)
and [APK hashes and restoration](../.reference/huawei-return-paused/current-cloud-consent-device.txt)
record the run. The runner verified that no cloud profile remained.

On the same APKs, the unmatched-route test passed both configurations
in 38.980 s. VoxLingua labeled English while only Czech was assigned.
After the user accepted **Transcribe this recording**, the service
opened Orukeet locally and inserted all 17 reference words in both
cases. The test intercepted zero requests, including when cloud
cleanup was set to send automatically. Undo and saved routes were
verified. [Routing trace](../.reference/huawei-return-paused/current-cloud-unmatched-trace.log) |
[JUnit output](../.reference/huawei-return-paused/current-cloud-unmatched-test.log) |
[APK hashes and restoration](../.reference/huawei-return-paused/current-cloud-unmatched-device.txt)

#### Tapping the original transcript in the cleanup prompt

On the offline Huawei YAL-L21 (Android 10), the broader cloud consent test
could time out after tapping **Use original transcript**. The tap was sent
to screen coordinates `(656, 1531)` from the accessibility node. The prompt
stayed open and the editor still had its original text and selection `7..15`.
During the pending prompt, Android's input dump placed the dialog touchable
region at `(27, 350)` to `(1053, 1246)` and the keyboard at `y >= 1488`.
Refreshing the accessibility node returned the same coordinates on a rerun.

A diagnostic run used the center of the actual button in the service process.
Android delivered a click to the prompt, which closed and inserted the original
transcript. Reading the native position immediately could still miss when the
dialog was moving. On Android 10 and newer, the test waits for the button
center to be inside the visible frame and outside the keyboard. Android 9 uses
the existing accessibility-coordinate path. The test injects one touchscreen
tap, checks the exact original insertion and Undo, and rejects any cloud
cleanup request. The change is confined to instrumentation.

Two runs with the geometry check completed all ten consent scenarios in
103.156 and 97.913 s on USB power. Both tapped at `(656, 1105)` and passed
the original transcript, original selection after Undo, and transport checks.

### Retrying an unmatched local route with cloud options enabled

On the offline Huawei YAL-L21, the test replayed the pinned English PCM into
the floating microphone with only Czech assigned and Orukeet installed as the
automatic model. Automatic fallback remained off. Before the fix, VoxLingua
reported English and the editor never received the one-time retry offer when
cloud cleanup was enabled.

On the fixed build, the offer appeared both with local recognition and cloud
cleanup enabled, and after **Keep on device** with both cloud tasks enabled.
Cloud cleanup was set to send without prompting in both cases. Accepting
**Transcribe this recording** selected automatic Orukeet. Both cases inserted
all 17 reference words at the selection, preserved the surrounding text and
landed the caret before the suffix. Undo restored the exact original selection
and text. The injected transport observed zero requests and the saved routes
were unchanged. The two cases completed in 33.295 s on USB power. The test
replayed PCM through the capture path and used no Google key or microphone input.

Stage the pinned `files/parakeet-en.wav`, install VoxLingua and Orukeet, and
use the isolated cloud settings and editor setup described above.

```powershell
adb -s DEVICE shell am instrument -w -e cloudOverlay true -e cloudUnmatchedRoute true -e class cz.localvoice.app.CloudServiceInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Language choice at confirmation

The same device command passed both tests in 85.599 seconds on the offline
Huawei YAL-L21 with Zipformer English installed. The two new cases tapped
the confirmation buttons in a real editor with the keyboard open. Both used
the same local transcript and made one cleanup request after confirmation.
The request included the `en` hint only after choosing **Send with language**.
Both cases inserted the edited text and restored the original selection with
Undo. An earlier run timed out waiting for an insertion, before the test
identified each case in the log. The timeout did not recur on the repeat.

Debug APK SHA-256 `ac604f40706ed21dabb15b7ec1f07808b0889d9a885073c0c500de82dcb62c25`.
Instrumentation APK SHA-256 `df1bba0161c049ef5e25aabeecd2c6b0280c33407622db97339c3f5bb4135e93`.
All 254 JVM tests, Android lint, debug and release builds, and Astral ty passed.

### Gemini Live presets, 3 December 2026

With no default network on Huawei YAL-L21, both Gemini presets displayed their
published free-tier quotas. Audio sharing stayed off and confirmation for each
send stayed on. The Keystore test also saved a translation target, changed it
without reentering the key, and rejected the obsolete profile before authorizing
the new one. Both tests executed and passed in 3.784 seconds.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.DashboardInstrumentedTest#geminiLivePresetsShowTheirOwnQuotaAndLeaveAudioSharingOff,cz.localvoice.app.CloudSettingsInstrumentedTest' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

All 14 JVM cloud tests passed. The local HTTPS WebSocket tests check PCM bytes,
the translation target, final transcript selection, consent revocation, and an
HTTP 429 without resending the recording. The device and JVM runs used no real
API key or Google inference. Android lint and both debug APK builds passed.

A follow-up on the same offline Huawei passed both device tests in 3.957
seconds. For both presets the settings showed the matching quota, Google's
free-tier data-use notice, and confirmation enabled with audio sharing off.
The test tapped the quota button and intercepted the HTTPS intent to Google
AI Studio's `/rate-limit` page, so it opened no browser and sent no data.
All 14 JVM cloud tests passed, including the local HTTPS WebSocket cases.

### On-device recovery after a cloud rate limit

On the offline Huawei YAL-L21, the editor test replayed the pinned English PCM
into the floating microphone flow. The selected cloud configuration was Gemini
4 Live Translate targeting Czech, with cloud cleanup enabled. The injected
transport returned 429 during the WebSocket handshake. The original build failed
because the local recovery button never appeared. The candidate passed all three
scenarios in 22.02 seconds.

* With local Zipformer selected, **Transcribe on device** inserted all 17
  original English words. Undo restored the exact editor text and selection.
* Cancel left the text and selection unchanged.
* With no local model configured, the editor returned to Ready with no insertion.

Each scenario made zero requests before Stop, one handshake attempt, and no
cloud cleanup call. APKs, dictation settings, Wi-Fi and accessibility settings
matched their original values after restoration. The test did not use a real
Google key or exercise a failure after uploading audio.

The existing consent test also passed all ten scenarios in a separate run of
92.633 seconds. The first run timed out at editor insertion after declining
cleanup. The timeout did not recur with the same APKs. All 265 JVM tests,
Android lint, and debug, instrumentation, and release assembly passed.

Stage the pinned `files/parakeet-en.wav`, install Zipformer, and use the same
permissions and isolated cloud settings store as in the cloud editor test.

```powershell
adb -s DEVICE shell am instrument -w -e cloudOverlay true -e cloudRecovery true -e class cz.localvoice.app.CloudServiceInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Cloud recovery with an unavailable default fallback

The Preview 86 source build ran the same three recovery scenarios on the
offline Huawei with the pinned PCM replay. In the two scenarios with local
recovery available, the test configured VoxLingua with a Zipformer route for
English and hid the default Orukeet fallback's readiness marker. After the
simulated 429, accepting local recovery used Zipformer, inserted all 17 reference
words, and restored the original editor text and selection on Undo. Cancel
and the cloud-only control kept the editor unchanged. Each scenario asserted
one simulated handshake after Stop and no cloud cleanup request. This covers
the failure before audio transfer with a substituted transport.
Both runs passed, in 22.597 and 22.857 seconds. The second run verified
restoration of the Android settings, app preferences, model marker and APKs.

Also install VoxLingua and Orukeet and add `-e missingImplicitFallback true`
to the command above. The debug APK and instrumentation APK SHA-256 values
were `3deca8109059c95a35b3ecbb6b04861759cf74eb36c50c58a56072bfec206432` and
`2ef87636de136db1d8cb109d8d9bf9112b62e565db2791580e9639bd7be07c06`.

## Baseline

On 12 November 2026, inherited Local Voice revision
51181a9b9646afe4c3509a8f479a8cdacf0eabe2 passed 63 JVM tests, Android lint,
and debug assembly. The clean build took 2 minutes 14 seconds with 58 tasks.
This was a build baseline, not a hardware dictation benchmark.

## Foundation verification, 12 November 2026

On the same Windows host, Selia Speak passed 87 JVM tests without failures or
skips, Android lint, debug assembly, and Android-test APK assembly.
The final local gate completed in 1 minute 37 seconds with 87 tasks, 25 executed
and 62 up to date.
This incremental time is not comparable to the clean baseline time.

The first attempt found an invalid JUnit method return type in ModelRepositoryTest.
Explicit runBlocking<Unit> fixed discovery; assertions remained unchanged.

New checks cover strict model/settings responses, installed language routing,
rare variants, real HTTP/filesystem installation, same-size corrupt weights,
response bounds, leases, blocked-transport cancellation, and session-owned editing.

## Cleanup and UI verification, 15 November 2026

The current candidate passed 103 JVM tests with no failures, errors or skips,
Android lint with 0 errors and 18 warnings, debug assembly and Android-test APK
assembly. The repository verification command completed in 11 seconds with
87 tasks, 6 executed and 81 up to date. This incremental build is not a runtime
speed benchmark.

Focused regressions cover hint text, distinct anonymous field identities, field
growth, final selected-text replacement, stale cleanup suppression, cancellation,
final-queue draining, empty results and backward-compatible model selection.
Short audio now reaches the no-speech path and releases the recorder. Text writes
report failed cursor placement; an exactly observed text-only write can be owned
for rollback without adopting unrelated changes. Restoring the old short-audio
exception and ignored selection result made both focused regression tests fail;
the fixed implementation passed. These are JVM/Robolectric checks.

Chunk and context-tail cuts now use platform ICU character boundaries, retaining
combining accents, regional-indicator flags and joined emoji. The old code-point
cuts failed both new focused regressions. An intermediate regex implementation
passed on JVM but split flags on Android 9, so it was replaced rather than shipped.
SemanticTextInstrumentedTest passed both cases on Android 9 in 2.143 seconds,
including explicit rejection of a character cluster larger than 1,000 UTF-8 bytes.
Text is not normalized or silently truncated.

Its separate measurement uses a 39,200-code-unit transcript and a 38,000-code-unit
draft, 50 warmup operations, then five batches of 50 operations. On the same 2 GB
x86_64 emulator, old code-point cuts took 1.749, 1.989, 1.873, 2.254 and 2.049 ms
per operation; ICU cuts took 7.643, 6.347, 6.074, 6.424 and 6.325 ms. Median cost
rose from 1.989 to 6.347 ms for correct character boundaries. This synthetic
boundary measurement excludes inference and does not establish phone latency.

On the Android 9 x86_64 QA emulator, the real pinned Qwen3 1.7B model passed
SemanticModelInstrumentedTest, including English/Czech corrections, discarding a
long draft, an in-utterance "never mind, just say OK" restart, and quoted literal
commands. The five-case test took 133.401 seconds total on CPU. It used a temporary
8 GB emulator configuration. This is neither phone latency nor microphone-to-field
verification. The same 0.6B suite failed the long-draft discard with both the old
and updated prompts. New configurations choose 1.7B; older configurations retain
their previous model and the UI names the smaller model's known limitation.

The existing native recognition fixture also passed before the Unicode update in 3.475
seconds total. This checks native ASR, not microphone capture or word accuracy.

LiveDictationInstrumentedTest passed on the same Android 9 CPU emulator in
52.984 seconds. It fed the pinned public audio through real streaming Zipformer,
offered 16 changing hypotheses to the actual cleanup worker, then supplied
"Never mind, just say OK" as part of the final hypothesis. Real Qwen3 1.7B returned
OK and FieldDraft preserved the surrounding text. The correction was supplied as
text, not recognized from that WAV, and the field was an in-memory fixture.
The internal timing was 10.563 seconds through recognition and 52.594 seconds
through cleanup, including model verification and startup. Only the final cleaned
publish landed during this faster-than-real-time audio feed. This verifies the
native integration and final drain, not responsive live previews or phone latency.
The emulator again used a temporary 8 GB configuration.
These speech/LLM native runs preceded the boundary and review follow-up updates.
The later changes have focused worker and platform checks; those inference suites
were not repeated.

Device checks exercised dashboard navigation, model roles, search, cleanup-model
selection and its enabled state after relaunch. Light and
dark portraits and enlarged text were captured and inspected. System navigation
icons now have readable contrast. Hardware microphone/overlay insertion, microphone
capture under ASR/cleanup load, landscape, TalkBack, Android 15+ insets, phone GPU
quality, battery and thermal behavior remain unverified. No phone was connected.
Measured primary text/button token contrasts range from 5.84:1 to 15.79:1.
This token check does not establish complete WCAG or TalkBack conformance.

Fable at high effort implemented the UI pass. Opus at high effort found the hint,
geometry and selection bugs and reviewed the live worker and model selection.
The stale multi-chunk work finding was fixed and tested. Supplementary advice
about stale results was accepted; suggestions to normalize user text or treat
spoken corrections as literal text were rejected against the required behavior.
Regional restrictions blocked Inkling; Grok returned 402 for exhausted access;
two Gemma routes failed again after retry. Those routes provide no review approval.
New Fable and Opus high-effort attempts for write failures and the integrated test
hit the Claude five-hour limit, with a reported reset at 14:50 local time.
The initial follow-up used self-review and execution checks while that quota held.

## Opus review follow-up, 15 November 2026

After the reset, one Opus 5.5 high-effort source review completed. No additional
reviewer or supplementary pool ran. It identified two accepted defects:

* P1: Android TextView returns false for an already satisfied selection after
  SET_TEXT. The shared setter now refreshes and verifies the resulting text and
  cursor before treating that no-op as success. Empty fields can omit selection
  metadata; position zero is accepted only when the observed field is empty.
  Unknown cursor metadata in a nonempty field, mismatched text and failed refresh
  remain failures.
* P2: a failed provisional semantic request terminated the worker and stopped
  recording. The worker now skips failed nonfinal requests, including an older
  failure arriving after Stop, and still reports failure of the sealed final.
  Cancellation continues to propagate. Neither error path publishes stale text.

The parent reproduced both findings with failing focused tests before the fixes.
The corrected worker, final-error control, cancellation and field regressions pass.
FieldInsertionInstrumentedTest passed on Android 9 in 3.109 seconds through actual
accessibility actions against a native EditText fixture, covering append, clearing
and restoration with a hint. It also exposed the empty-field selection omission
that the initial Robolectric bridge missed. The fixture waits for a content event;
it uses no sleep-based readiness check. This is not a microphone/overlay test.

No second peer review was requested after the fixes. Empty final selection
replacement retains its existing behavior; nonstandard editors that move the
cursor elsewhere after SET_TEXT and full service cancellation/failure flows still
need device coverage. Ownership checks were not relaxed for those unverified cases.

## Dashboard iteration, 16 November 2026

The repository gate passed 103 JVM/Robolectric tests without failures, errors or
skips, lint with 0 errors and 18 warnings, and both debug APK builds. It took
25 seconds with 87 tasks, 15 executed and 72 up to date. This is incremental
verification time, not UI or inference latency. English and Czech resources have
158 matching string keys.

DashboardInstrumentedTest passed both cases on physical Huawei Android 10 in
4.237 seconds and on Android 9 in 9.943 seconds with Czech UI, dark mode and
font scale 1.75. It exercises practice navigation, explicit clearing, loss of
unsaved practice text on Activity recreation, installed-only model counts and
filter reset when changing roles. It uses stored model state without changing
model selection or deleting weights.

Comparable Huawei dashboard captures and the practice field with its software
keyboard were inspected. Android 9 Czech portraits, dark mode, enlarged text and
landscape catalog/practice layouts were also inspected. At font scale 1.75,
the installed-only label originally broke inside a word. Its row now scrolls
horizontally like the other filter rows. These checks do not establish complete
TalkBack, extreme-font-size or Android 15+ inset coverage.

FieldInsertionInstrumentedTest also passed on Huawei in 1.117 seconds. Competing
UiAutomation from the device helper initially prevented registration; closing
the helper allowed the unchanged native test to pass. Run this test without a
competing UI automation session. No new speech-model inference or complete
microphone-to-overlay-to-field test ran in this UI iteration.

## Google Play internal release, 16 November 2026

Release bundle assembly and release lint passed in 1 minute 9 seconds with
59 tasks, 58 executed and one up to date. Release lint reports 0 errors and
19 warnings. The bundle was built from the uncommitted working tree; HEAD alone
does not reproduce it. The dedicated upload key uses 4096-bit RSA, current-user-only file
permissions and a Windows-DPAPI-encrypted password outside the repository.
Signing twice reused the same certificate, and strict verification against that
key passed. Existing output and invalid bundle checks both failed as intended.

The signed AAB is 55,052,360 bytes with SHA-256
`75a6ceb74326c7dc04dde3862f38603026197d19bea663b5c818b7b65bb477d5`.
The browser transfer exceeded its 50 MB limit, so two parts were transferred
separately and reassembled in browser memory. The browser SHA-256 matched before
the complete file was submitted. Google accepted version 1 (0.1.0), minimum API 28,
target API 36 and both ABIs. Its estimated new-install download is 30.8 MB.

The internal track reports the release as available to internal testers, published
at 13:07 local time, with English and Czech release notes. Google has not reviewed
it. The active channel selects only the dedicated one-user owner list. The owner's
opt-in page confirms tester enrollment and offers the test-app download link.
Following that link opened the unreviewed test listing with an enabled Install
button. This is store availability for the owner, not a completed phone install.
Deobfuscation mapping is absent because minification is off; native debug
symbols were not uploaded. The latter limits native crash diagnosis.
Production remains blocked by incomplete app setup and the required closed test
with at least 12 opted-in testers for 14 days. Installing the Play-delivered build
on the phone and complete microphone/overlay dictation remain unverified.

## Hardware gates, 12 November 2026

Connected HUAWEI YAL-L21 reports Android 10 and arm64. Observed memory before
installation: 5,765,952 KiB total, 2,288,608 KiB available. Selia Speak installs
separately from Local Voice.

Physical onboarding, microphone denial/retry, accessibility disclosure, model
browser, model download and selection were exercised on Huawei. Android 9 API 28
x86_64 emulator installation, onboarding, browser and downloads also ran.

RecognitionModelInstrumentedTest passed on both devices with actual catalog
Zipformer weights and the pinned public 6,625 ms fixture. Huawei: 1,541 ms load,
127 ms to a nonempty partial after load, 2,295 ms total. Android 9 emulator:
1,202 ms load, 104 ms first partial, 2,135 ms total. These are single runs feeding
audio faster than real time, not microphone-to-screen latency or accuracy scores.

The same Android 9 test passed with Wi-Fi and mobile data disabled and dumpsys
connectivity reporting `Active default network: none`. Both settings were restored.

On Huawei, the UI automation helper suppresses normal accessibility services.
After closing it, dumpsys confirmed Selia Speak bound. Real Compose inspection
found that the resolved delegate omits inputType; narrow EditText/SET_TEXT support
was added with password and known numeric/phone guards retained. The helper later
failed twice with `Android snapshot helper returned insufficient foreground app content`.
The screenshot still showed the app, but physical UI automation stopped as required.
The emulator later disappeared from adb; no app crash cause was established.

End-to-end microphone/overlay insertion, routing, cancellation during native
inference, landscape, dark/large-text layouts, battery and thermal behavior remain
unverified. Model declaration is not proof of every language or phone.

SemanticModelInstrumentedTest checks real English/Czech corrections, global reset
after a long draft, and quoted literal commands. It requires actual weights and
contains no assumption-based skips.

The real Huawei semantic suite is not green. English and Czech five-to-six
corrections and whole-draft reset passed with the initial prompt; literal quoted
output retained its introductory instruction. Prompt changes did not resolve the
suite and one regressed reset, so they were reverted. The feature stays off by
default and is visibly experimental. A sampled GPU-inference PSS was 2,402,904 KiB,
including 2,220,912 KiB graphics; this is neither a peak nor a RAM minimum.

## Reproduce explicit native recognition

Install/select Zipformer English INT8 in the app, then download the public fixture:

```powershell
New-Item -ItemType Directory -Force .reference/tmp
curl.exe -fL -o .reference/tmp/asr-fixture.wav https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/672fbf1b30579d6585301139bb363f42a0ad4a24/test_wavs/0.wav
adb -s DEVICE push .reference/tmp/asr-fixture.wav /data/local/tmp/selia-asr-fixture.wav
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cp /data/local/tmp/selia-asr-fixture.wav files/asr-fixture.wav
adb -s DEVICE install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#installedZipformerProducesLiveAndFinalText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Replace DEVICE with an adb device serial. Build both APKs first and install the
debug app. The test validates the fixture SHA-256, actual native partials and final
text. It does not prove word accuracy or microphone capture. Neither public
fixture nor model weights are committed.

### Parakeet Czech and English on Huawei

On the Huawei YAL-L21 (Android 10, arm64), the pinned catalog model downloaded
670,576,784 bytes in 107.9 s through `ModelRepository`. A fresh native session
verified the four files in 0.94 s and loaded in 3.36 s.

| Public clip | Duration | Decode | Words vs. reference | Sampled app PSS after decode |
| --- | ---: | ---: | --- | ---: |
| Sherpa English example | 3.845 s | 0.783 s | Exact, ignoring case and punctuation | 810,546 KiB |
| FLEURS Czech development example | 10.560 s | 2.061 s | Exact, ignoring case and punctuation | 949,237 KiB |

The app sampled 59,071 KiB before load and 773,581 KiB after load. These are
single-run measurements with one CPU inference thread. They measure native
recognition of prerecorded speech and snapshots of memory. Device-wide peak
memory, battery use, microphone-to-field latency and population accuracy need
separate measurements.

A second Huawei run with Wi-Fi and mobile data disabled reported no default
network and passed both Zipformer and Parakeet fixture checks. Parakeet verified
in 1.06 s, loaded in 3.15 s, and decoded in 0.79 s for English and 2.10 s for
Czech. The Zipformer run reached its first partial 0.12 s after a 1.50 s load;
the fixture feeds audio faster than real time.

The November 28 debug candidate passed the three dashboard cases and both native
editor cases on Huawei. These tests include preserving a 10,003-character practice
draft after a rejected edit and preserving the suffix of a length-limited Android
`EditText`. A separate acoustic run captured 5.12 s through the physical
microphone from the phone's speaker. Parakeet decoded the expected phrase fragments
in 0.87 s after load. The speaker must be audible; a run with media volume zero
did not match the fixture. This test verifies microphone capture and recognition
independently of the floating control.

For the Czech input, use `dev/9393482181865594846.wav` from the [pinned FLEURS
Czech dev archive](https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/cs_cz/audio/dev.tar.gz).
For English, use [the pinned sherpa example](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/ed5d745623472f97cfc2e6c2916ee248798fc5a8/test_wavs/en.wav).
Convert both to 16 kHz mono 16-bit PCM WAV with FFmpeg (tested with 9.0.2):

```powershell
ffmpeg.exe -i INPUT.wav -map_metadata -1 -ac 1 -ar 16000 -c:a pcm_s16le -fflags +bitexact -flags:a +bitexact OUTPUT.wav
```

Copy the outputs to `files/parakeet-cs.wav` and `files/parakeet-en.wav` as
above. Install Parakeet in the model library, or explicitly pass
`-e downloadMissingModels true` to let the test install the model.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#parakeetTranscribesCzechAndEnglishAutomatically' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

To exercise the actual microphone without a person speaking, connect the phone
by USB, keep the app's microphone permission granted and set audible media volume
on its built-in speaker. Run the explicit acoustic test using the same pinned
English fixture. It holds the captured audio in memory.

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.AcousticLoopbackInstrumentedTest -e acousticLoopback true com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Local text cleanup on Huawei

Both downloaded Qwen3 models passed the seven instrumented English and Czech
cleanup cases offline on November 28. The cases include discard and replacement
within one utterance, earlier draft discard, and literal commands. In a fresh
process, the first edit includes model initialization:

| Model | Integrity check | First edit with load | Subsequent edits | Test suite |
| --- | ---: | ---: | ---: | ---: |
| Qwen3 0.6B | 0.61 s | 15.14 s | 4.53–4.83 s | 44.10 s |
| Qwen3 1.7B | 1.49 s | 27.02 s | 12.23–13.12 s | 104.57 s |

These are wall times for the instrumented text inputs on the same phone.
They do not include ASR, overlay gestures or app-specific editor delays. Neither
peak memory nor energy per dictation follows from these timings.

### Physical keyboard and floating microphone

On Huawei Android 10, with Wi-Fi and mobile data off, the normal app ran with
its accessibility service bound and the existing Czech Gboard keyboard. A
separate process played short public or synthetic audio on the built-in speaker.
The app captured it from the real microphone. No instrumentation ran inside the
app for these checks, and the test typed no transcript into the field.

* Parakeet inserted the entire English public phrase into the empty practice
  field after Stop.
* With Qwen3 0.6B selected, the spoken cue “The meeting is at five. Never mind,
  just say O K.” left only `okay` in the empty practice field.
* With streaming Zipformer and Qwen3 0.6B, the same cue showed the provisional
  text `THE MEETING IS AT FIVE NEVER` while recording was still active. After Stop,
  only `O K` remained. An earlier run exposed an accepted Compose text action
  whose immediate read still showed the old field. Waiting for actual write
  acknowledgement resolved that race on Huawei.
* Cancel was checked with `Keep:` already in the field. Zipformer appended a
  visible preview to that text. Tapping Cancel restored exactly `Keep:` and
  brought back the microphone button. Restoration now waits for the editor to
  acknowledge the write before trying to move the caret.
* A later Stop test preserved the existing `Keep:` prefix and left `Keep:O K`.
  Undo restored `Keep:`. A separate run on the final debug APK hid Gboard during
  a live preview and verified `Keep:` remained with the microphone controls gone.
* With no recording active, the app used 128,324 KiB PSS in one practice screen
  snapshot. The audio service showed no active recording client. This is a memory
  snapshot, not a power measurement.

### Offline model routing

The Huawei ran the regular app with Gboard and no active network. The downloaded
Whisper Tiny detector had two explicit routes, Czech to Parakeet and English to
Zipformer. The Czech fixture includes about 2.26 seconds of leading silence.
With the original fixed window the device selected the English route. Calibrating
speaker playback required 10 dB of gain on the Czech fixture, whose digital peak
is −13.3 dBFS. The digital fixture itself is unchanged for direct native tests.

An intermediate build aligned the detector window to speech and retried
unresolved routes at Stop. Two Czech microphone runs used the batch route and
inserted Czech after Stop, with three and two word substitutions respectively in
the 11-word phrase. Between them, an English run inserted the exact reference
ignoring case and punctuation. An English replay with three seconds of trailing
silence showed the text before Stop.

With the Czech route removed, the intermediate build could still commit an
English guess for the Czech clip. A later build checked the longer recording
before committing. It stayed in recording until Stop and preserved the existing
`Keep:` field without an insertion. English still produced a live preview, with
extra words in one microphone run. Another Czech microphone run was rejected
after rechecking the language. The opt-in Czech speaker test returned `ko` for
one capture. Results through the speaker and microphone remain variable.

On the same Huawei, the native route test passed Czech → English → Czech using
the pinned digital WAVs and real detector with the configured model selector.
That test exercises the model and route selection without playback or microphone
effects. After installing the detector and copying both pinned WAVs:

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#installedLanguageDetectorSwitchesBetweenCzechAndEnglishRoutes' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Across two matched pairs of microphone recordings, Tiny returned English or Korean
for the Czech clip. Base returned Czech for those Czech clips. Both detected
English in those pairs and classified both original digital WAVs correctly.
Creating the native detector after integrity verification took 534–541 ms for
Tiny and 826–834 ms for Base. Base is an optional detector with the same pinned
files as the Base speech model. Existing detector choices are preserved. The
[sherpa-onnx Kotlin API](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/kotlin-api/SpokenLanguageIdentification.kt)
supports both exports. This paired result does not establish their population
accuracy or energy cost.

The app then installed the Base detector with no default network by reusing the
already verified Base speech assets. On this Huawei the detector files were
copies with separate inodes. With Base selected, the regular app produced an
English live preview and committed the exact English reference. In the Czech
replay it initially previewed English. The final language check replaced that
preview with Czech text with four substitutions in the eleven-word phrase.
Pass `-e detectorModel whisper-base-lid` to run the direct route or acoustic
fixture test using the Base detector.

The final build passed 120 JVM tests and debug lint with 0 errors and 18
warnings. The selected Huawei suite with Base passed ten of eleven checks.
The separate Czech speaker test returned Italian (`it`) in one capture, even
though both captured clips in the paired comparison were identified correctly.

#### Matched Czech and English detector comparison

On the same Huawei with no default network, the two installed detectors ran
against the same 24 pinned FLEURS test inputs. The test fed 4,096-sample PCM
chunks through the production speech gate and checked the two installed routes
through the production model selector. It compared the live prefix of about
three seconds with the trimmed speech available at Stop, capped at ten seconds.

| Detector | Correct prefix, Czech | Correct route at Stop, Czech | Correct route at Stop, English | Median prefix / longer inference |
| --- | ---: | ---: | ---: | ---: |
| Whisper Tiny | 5/12 | 7/12 | 12/12 | 326 / 588 ms |
| Whisper Base | 5/12 | 9/12 | 12/12 | 650 / 1,099 ms |

Both prefixes identified 12/12 English inputs. The longer context improved
Czech routing for both detectors. Every remaining final error selected a third
language without a configured route. The service refuses that result and
restores its own preview if it still owns the field. These times measure native
inference with a loaded detector. They exclude recording, integrity verification
and initialization. The comparison uses only male clips from one read-speech
corpus. Microphone conditions, accents and language coverage remain separate.

To reproduce, use the [pinned FLEURS test
split](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data).
For each of `cs_cz` and `en_us`, use `test.tsv` and
`audio/test.tar.gz`. Sort metadata rows by ascending SHA-256 of the ASCII WAV
basename (column 2). Select the first 12 `MALE` rows with distinct sentence IDs
in column 1. The Czech split at this revision has no female test rows. Extract
the selected files from `test/`, convert them with the FFmpeg command above
and prefix the output names with `cs-` or `en-`. Create `clips.tsv` without a
header, with four tab-separated fields per row: language code, output filename,
`MALE`, lowercase SHA-256 of the converted WAV. Install Tiny and Base language
detectors alongside Zipformer and Parakeet. Push the fixture directory as
`/data/local/tmp/selia-lid-corpus`, then copy it with `run-as` into
`files/lid-corpus`.

```powershell
adb -s DEVICE shell am instrument -w -e languageCorpus true -e class cz.localvoice.app.LanguageCorpusInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakLid:I '*:S'
```

#### Optional Whisper Small detector and padding comparison

The Small detector downloaded through the Huawei model browser. Its two weights
and token file use the same pinned assets as the Whisper Small recognizer,
totalling 375,485,327 bytes. The model browser also saved the Small selection
offline and cleared it with Stop using. The next six native runs used the same
24 recordings and manifest above on the Huawei with both networks off. Each configuration
started a fresh instrumented process. The experiment compared the [runtime's
default 1,000 padding frames](https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v1.13.6/sherpa-onnx/csrc/spoken-language-identification-whisper-impl.h)
with 300 frames. All six configurations identified and routed 12/12 English clips.

| Detector | Padding frames | Correct Czech prefix / route at Stop | Median prefix / longer inference | Process PSS after all clips |
| --- | ---: | ---: | ---: | ---: |
| Tiny | 1,000 | 5/12 / 7/12 | 325 / 589 ms | 413,616 KiB |
| Tiny | 300 | 5/12 / 7/12 | 166 / 368 ms | 339,660 KiB |
| Base | 1,000 | 5/12 / 9/12 | 650 / 1,097 ms | 572,913 KiB |
| Base | 300 | 4/12 / 9/12 | 291 / 649 ms | 447,470 KiB |
| Small | 1,000 | 6/12 / 10/12 | 2,109 / 3,418 ms | 1,121,108 KiB |
| Small | 300 | 4/12 / 10/12 | 905 / 1,893 ms | 900,719 KiB |

Small identified two Czech clips as Slovak in the final window, so neither
was routed. With the standard padding, initialization took 555 ms for Tiny,
913 ms for Base, and 2,175 ms for Small. PSS snapshots include the instrumented
process and its fixture audio. They do not establish peak memory or a RAM
requirement. Small is an optional detector. The app uses standard padding
because reduced padding lost early Czech matches with Base and Small, and
other languages were outside this comparison.

Add `-e detectorModel whisper-small-lid` to the corpus test command to measure
Small. Add `-e lidTailPadding 300` to compare reduced padding.

The separate Czech → English → Czech test now opens the selected recognizer
and checks the transcript after each route decision. On the offline Huawei,
Tiny, Base, and Small each selected Parakeet → Zipformer → Parakeet. All nine
transcripts matched the fixture references after normalizing punctuation and
case. Total times were 14.844 s, 17.505 s, and 27.326 s respectively, including
three detector loads, model verification, and all three transcriptions.
This exercises native switching on known audio. The Small comparison has no
physical microphone or keyboard field evidence.

In a follow-up Huawei run, the normal app used Small with Czech → Parakeet and
English → Zipformer, and Android reported no default network. The accessibility
service initially remained in `Binding services` after an app relaunch. Reinstalling
the same debug APK and opening its activity restored the binding and the microphone
above Gboard. The empty focused practice screen measured 98,639 KiB PSS and
430 ms of accumulated app CPU over a 9.189 s idle observation. That is one process
sample with the keyboard and service active.

Tapping the floating microphone changed it to Stop. Cancel showed its confirmation
and restored the empty field and microphone. The USB target then disappeared from
ADB and Windows before the first recorded speech trial. The standalone test player
had earlier verified built-in speaker playback, with the media stream muted at that
point. That attempt ended before a Small acoustic transcript.

After Huawei reconnected, the app completed separate Czech and English trials
through the built-in speaker, hardware microphone, floating recording control,
and Gboard practice field with no default network. The Czech trial used a 10 dB
playback gain. Small initially routed this clip to live English recognition.
After Stop, the final language check replaced the English preview with Czech
from Parakeet. The final Czech transcript had six word edits over 11 reference
words. The separate English route used Zipformer and missed one word out of 17.
These are two acoustic loopback trials with the speaker volume at 10/15.

Two process snapshots in the Czech trial measured 800,009 KiB PSS during final
processing and 121,781 KiB after the microphone button returned. These are
snapshots, not peak or battery measurements. USB power was present. The speech
tests used the build before the icon update.

For the integrated native test, also install Qwen3 1.7B and run:

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.LiveDictationInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The x86_64 CPU runtime requires sufficient available memory; the QA AVD used 8 GB.

Character-boundary checks and the separate timing sample need no downloaded model:

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.SemanticTextInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Native field insertion and restoration also need no downloaded model:

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.FieldInsertionInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Dashboard navigation and installed-model filtering need no model download:

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.DashboardInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Icons and large text on Huawei

Checked the dashboard, catalog and practice field on the Huawei YAL-L21
with Android 10. The floating button changed from microphone to Stop during
recording, and Cancel returned the empty practice field to its ready state.
At 150% font size, a two-column model action row broke the Selected label
across lines. The updated layout stacks the two actions when space is tight.
Verified both complete labels and their model names in the accessibility tree.

The final build passed 121 JVM tests, four dashboard tests and two native
editor tests on the Huawei. Both debug APKs assembled and debug lint reported
0 errors and 18 warnings. The phone's font size and accessibility setting
were restored after testing.

### Battery gauge and process CPU

Huawei Android 10, debug build, Wi-Fi and mobile data off. The opt-in
instrumentation held the same foreground screen at a fixed brightness. Both
rounds used 20-second windows, sampled the battery gauge every 500 ms and
reversed the two recognition stages in the second round. Verification and native
initialization are included. The speech stages reused the same 3.845-second
English fixture. Zipformer accepted it at real-time pace and Parakeet decoded
after a wait equal to the audio duration. The microphone and speaker were not
used in these windows.

| Workload | Process CPU in 20 s | Work elapsed | Mean net battery current reported by Android |
| --- | ---: | ---: | ---: |
| Idle dashboard | 0.11–0.27 s | No model work | −17 to −1 µA |
| Zipformer | 2.76–2.84 s | 5.60–5.65 s | −19 to −18 µA |
| Parakeet | 4.90–4.96 s | 8.53–8.80 s | −87 to −71 µA |
| Qwen3 0.6B cleanup | 9.53–9.66 s | 12.64–13.18 s | −250 to −213 µA |

USB was connected throughout, and the Android battery status was `NOT_CHARGING`.
The charge counter went from 865,000 to 868,000 µAh while the sampled current
was negative. These data do not give a reliable discharge estimate off USB or
energy per dictation. The process CPU times describe the measured workloads
without inferring mAh from CPU activity. A Perfetto power-rail probe returned
`Disconnected from the Perfetto traced service` and captured no data.
See [Android battery properties](https://developer.android.com/reference/android/os/BatteryManager#BATTERY_PROPERTY_CURRENT_NOW).

AudioCapture now stops converting microphone chunks to preview floats once the
preview worker finishes or its queue overflows. The source PCM is still captured
for Stop. A recorder-shadow test checks that Stop receives both chunks even
after preview delivery is disabled. At 16 kHz the change skips up to 64,000
bytes of preview sample payload per second in that state. The test received
two preview chunks when the gate was bypassed and one with the gate active.
The complete build passed 121 JVM tests and debug lint with 0 errors and
18 warnings. Both debug APKs assembled successfully. Four dashboard cases and
two native editor cases also passed on the installed Huawei build.

With the three models and the pinned English fixture installed as above:

```powershell
adb -s DEVICE shell am instrument -w -e powerBenchmark true -e class cz.localvoice.app.DictationPowerInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakPower:I '*:S'
```

For a physical discharge run, start the same instrumentation in the background
by omitting `-w` and adding `-e powerBatteryOnly true`. Disconnect the physical
USB cable within 60 seconds. Reconnect after the run to collect the logs.
Use the [unplugged run validity rules](#validating-an-unplugged-measurement-run)
when reading the stages. Snapshots include the remaining-energy property in
nWh when the device provides it. With USB still attached, Huawei reported
`NOT_CHARGING` and no value for that property. The test rejected the plugged
state after 60 seconds and recorded zero measurement stages. The unplugged
run still needs physical access to the phone.

### Accessibility text events during pause

The Huawei test read Selia's event subscription from Android before and
after pausing dictation. The original build kept both the text-change and
text-selection event bits after pause. The revised build removed both,
kept the service connected and hid the microphone while the editor and
keyboard were still open. Resuming dictation restored both bits and the
floating microphone. A burst of editor changes still allowed recording
to start. When the focused test editor changed to password mode during
recording, the microphone controls disappeared. Returning to ordinary
input restored the ready control.

The debug APK SHA-256 was
`55eddd3ef83e33e9169799d455fe44379ccef4b5c1cc1d0b83fc40c8d982b2d2`.
The phone had no default network during the test. The test
restored the starting app preferences and phone settings. It verifies
the reported subscription and visible controls. Callback counts, CPU use
and discharge remain unmeasured for this change. Android still uses the
configured 100 ms timeout for notifications of the same type.
[Android accessibility service configuration](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo#notificationTimeout)

On a later USB run, the same test verified the password transition while
the microphone was ready and again after a touchscreen tap started recording.
In both cases Android reported a focused password editor and an open keyboard
while the overlay was hidden. Restoring ordinary input brought the microphone
back. The app preference files matched their pre-test hashes. The debug APK
SHA-256 was `3cfc96fc8df5a2fcdff8c97f0d4c9d6c66c891e9a9cd2d41bb2b4c54db5e3c1a`.

The next change stops requesting selection events when the microphone is
ready and original transcript recovery is closed. The previous build
failed the ready-state check because it still requested those events.
On the Huawei YAL-L21, Android reported this editor event mask on the
updated APK `b563279bcd48814f4aeedfff7cc9efaa7b3e229b143d0c673abf67f5fe14a427`.

| Dictation state | Text changes | Selection changes |
| --- | --- | --- |
| Ready | Yes | No |
| Paused | No | No |
| Recording | Yes | Yes |

Moving the caret in the same field during recording cancelled the session
and kept the existing text and new caret. The service then returned to
the ready mask. Switching the editor to password input hid the overlay
both when ready and during recording. This run checks subscriptions and
editor behavior. CPU usage and battery discharge still need measurement.

Selection events also stay enabled during Stop processing and while
**Use original transcript** is visible. On the same updated APK, the
isolated recovery test restored the original transcript. Undo then
restored the editor's original text and selection. Moving the caret
after cleanup hid recovery and Undo while preserving the cleaned text.
An earlier combined run missed
one expected cleanup result and could not observe the focused password
editor. Both isolated tests passed on the final build.

```powershell
adb -s DEVICE shell am instrument -w -e idleTextRefreshCheck true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#pausedDictationUnsubscribesFromTextAndResumingRestoresTheMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Closing and reopening the keyboard

The service drops both editor event bits when the keyboard closes and
there is no active dictation or original transcript offer. Window and focus
events remain subscribed. Reopening the keyboard restores the microphone and
the text-change bit. The updated Huawei regression also exercises pause,
resume, caret-change cancellation during recording, and password fields.
The same test failed the closed-keyboard event mask on the baseline and
passed all assertions on the updated APK.
Start with the service off and enable it when the instrumented editor reports
`idle_text_ready`. [Android runtime event subscriptions](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo#eventTypes)

The Huawei YAL-L21 ran a separate editor process on USB power and no default
network. The editor applied 40 synthetic text updates at 150 ms intervals
while the keyboard stayed closed. Each run checked the event mask reported by
Android, the editor's last value, and Selia's `/proc/PID/stat` CPU delta.
The order was baseline, candidate, candidate, baseline. Thermal status was
0 before all four runs.

| Closed keyboard and no dictation | Text-change subscription | Selia process CPU in each run | Elapsed per run |
| --- | --- | ---: | ---: |
| Baseline | On | 3 ticks (30 ms) | 6.512–6.522 s |
| Updated | Off | 3 ticks (30 ms) | 6.380–6.496 s |

The current app requests fewer events while the keyboard is closed. This
workload showed no measurable process CPU difference. The test did not count
delivered callbacks or measure battery discharge. The baseline and candidate
debug APK SHA-256 values were
`358098e14e658034c4a8b7d9cf4bee1d0e24dc6fcca14baab752405a80a031ab` and
`02a431ce6cb237493a63aa83f6e60602a2fea50017cefa50e349957d24ac356b`.

For the independent editor, install the instrumentation APK, enable the Selia
service and start the following fixture. Tap **Run fixture updates** once the
keyboard is closed. The final field value is `Fixture update 39`.

```powershell
adb -s DEVICE shell am start -n com.majkeylab.seliaspeak.test/cz.localvoice.app.ExternalEditorActivity -f 0x10008000 --ez idle_text_benchmark true
```

#### Typing with the keyboard open

The offline Huawei YAL-L21 ran an independent editor with Gboard and the
floating microphone visible. Each run applied and verified 120 synthetic
text changes 150 ms apart. The host checked the focused editor, keyboard,
overlay and text-change subscription at both ends. It read Selia's user
and system CPU ticks from `/proc/PID/stat` before and after the updates.
The kernel reported 100 ticks per second. USB supplied power.

The candidate let a focused, still-eligible text-event source in the ready
window bypass a repeated window and focus lookup. The baseline and
candidate used the same fixture APK. In baseline, candidate, candidate,
baseline order, Selia used **80, 90, 70, and 90 ms** of process CPU in
18.206 to 18.592 s per run. Both ranges overlap, and the difference
between their means is half one CPU tick. The candidate passed the
keyboard close and reopen, pause and resume, caret cancellation, and
password-field checks. The production shortcut was discarded because
the benchmark found no measurable saving. This workload counts applied
edits. It does not count Android callback deliveries or measure battery
discharge.
[Android accessibility event sources](https://developer.android.com/reference/android/view/accessibility/AccessibilityRecord#getSource())

Use the two commands below for the fixture in the test APK. Wait for
Gboard and the floating microphone before starting the updates. Take the
first process sample before starting the updates and the second when the
editor logs `idle_external_updates=120 keyboard=true` under `SeliaSpeakQA`.

```powershell
adb -s DEVICE shell am start -n com.majkeylab.seliaspeak.test/cz.localvoice.app.ExternalEditorActivity -f 0x10008000 --ez idle_text_benchmark true --ez idle_text_keyboard true
adb -s DEVICE shell am start -n com.majkeylab.seliaspeak.test/cz.localvoice.app.ExternalEditorActivity -f 0x20000000 --ez run_idle_text_keyboard true
```

### Speech onset CPU and allocations

The language prefix now carries frame energy and position across microphone
chunks. It copies the retained audio once when returning the prefix. A test
with a 700 ms speech threshold previously lost the padded onset. It now matches
the onset found by scanning the full recording. A separate test checks that a
very large threshold still rejects a recording with insufficient speech.

The Huawei YAL-L21 with Android 10 ran both implementations in separate ART
processes, in the order old, new, new, old. Each run used 15 warmups and 15 timed
calls to `readLanguagePrefix` per input. Inputs used 16 kHz audio in 4,096-sample
chunks, with quiet noise followed by 15 speech-level chunks. Kotlin `Random(327)`
generated eight quiet chunks at peak amplitude 0.002 and 15 speech-level chunks
at peak amplitude 0.06. The quiet chunks repeat up to the requested duration.
Thread CPU was recorded after the channel was filled. Both implementations
returned matching prefix checksums.

| Leading quiet audio | Old median CPU per run | New median CPU per run |
| --- | ---: | ---: |
| 0 s | 0.35–0.36 ms | 0.33–0.35 ms |
| 30 s | 11.04–12.26 ms | 1.80–1.91 ms |
| 300 s | 108.34–110.67 ms | 14.99–15.02 ms |

The same 30-second case allocated 6,203,936 bytes per call before the change and
210,568 bytes after it in a warmed Windows JVM. The two implementations also
returned matching range and prefix checksums for 64 deterministic inputs with
varying chunk sizes and speech onsets. This benchmark covers speech gating of
buffered audio. Battery discharge, microphone capture and model inference are
outside these measurements.

The final build passed 123 JVM tests and debug lint with 0 errors and 18
warnings. On the Huawei, Tiny, Base and Small each routed the pinned Czech,
English and Czech fixtures to Parakeet, Zipformer and Parakeet. All nine
transcripts matched their references after punctuation and case normalization.
Four dashboard and two native editor tests passed on the same build.

### Recovering speech after recording is interrupted

Floating dictation now keeps the recorded samples when an interruption
ends capture. If the audio passes the existing speech gate, Selia warns
that capture stopped early and routes the captured audio normally.
It decodes from the retained samples because a failed preview delivery
may have missed audio already accepted by capture. Cancellation still
discards the recording, and model trials still reject an interrupted run.

On the offline, USB-powered Huawei YAL-L21, both builds ran the same
instrumentation test with the real floating control and a native editor.
The recorder received the pinned English PCM fixture at its read cadence.
The debug replay callback injected an interruption after the last fixture
chunk. The Preview 50 source build showed the failure toast and left the selected text
untouched. The candidate showed the interruption notice, selected
English Zipformer through VoxLingua, and inserted all 17 reference words.
The test verified the inserted caret position and used Undo to restore
the original text and selection at offsets `7..15`.

The device test used PCM replay with live preview and semantic cleanup
disabled. It did not physically interrupt the microphone. The JVM
regressions separately simulate a recorder error return and a thrown
read exception, check the exact retained PCM, and cover failures with
no audio and strict model trials.

The baseline debug APK SHA-256 was
`09c1f8d01fb4d3795d14cea409728cdf97e42844c29160ff8a68a9aeb424e547`.
The candidate was
`dcdb45f9881b346db997e383c3e3053cf7e22b8fbfc9748d73f891560e93072d`.
Both used test APK
`213ce3f6ed2bf2ebc5cf37d0b3d0d75aa94c4d57d67d747653efb990921f10af`.

Stage `files/parakeet-en.wav` and install VoxLingua, Zipformer English and
Parakeet TDT v3. Grant microphone permission and enable the accessibility
service after the `interrupted_capture` log shows `stage=waiting_for_service`. Use
`baseline` on Preview 50 and `candidate` on the updated build.

```powershell
adb -s DEVICE shell am instrument -w -e interruptedCaptureOverlay candidate -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsCapturedSpeechWhenRecordingIsInterrupted' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Keeping dictation after an accessibility feedback interruption

Android's `onInterrupt()` callback ends accessibility feedback. Selia
previously treated it as a service disconnect and discarded the recording,
removed Stop and cleared Undo. The callback now dismisses the Copy dialog
and leaves the dictation and Undo active. Service unbind still tears down
the session and its controls.
[Android callback contract](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#onInterrupt())

The offline Huawei YAL-L21 replayed the same pinned English PCM into the
recorder on both debug builds. An instrumentation call to Android's
`AccessibilityManager.interrupt()` reached the bound service after the
audio had been captured. On the baseline the editor and keyboard stayed
active and the Stop control disappeared. The candidate kept Stop, used
VoxLingua to select English Zipformer, and replaced the selected text with
all 17 reference words. A second interruption arrived while Undo was
available. Undo restored the original text and selection at `7..15`.
The candidate test passed in 11.551 s. This test exercises the actual
Android callback with injected PCM. It does not exercise TalkBack or
speech captured after the first callback.

The clipboard regression checks that both callbacks dismiss a pending
copy offer and keep the clipboard unchanged. All 303 JVM tests, debug and
release lint, and debug, test and release assembly passed. Both APK pairs
are identified in the device records. The baseline restoration needed
`adb install -r -d` to return to the original debug version. Both runs
restored the original APKs, preferences, corpus and bound service. The
staged WAV was removed and the handset stayed offline.

Use the same fixture and model setup as the capture interruption test
above, with `-e interruptedCaptureOverlay feedback`.
[Baseline result](../.reference/huawei-return-paused/feedback-interrupt-baseline-test.log) |
[Baseline callback](../.reference/huawei-return-paused/feedback-interrupt-baseline-trace.log) |
[Baseline APKs and restoration](../.reference/huawei-return-paused/feedback-interrupt-baseline-device.txt) |
[Candidate result](../.reference/huawei-return-paused/feedback-interrupt-candidate-test.log) |
[Candidate callback and routing](../.reference/huawei-return-paused/feedback-interrupt-candidate-trace.log) |
[Candidate APKs and restoration](../.reference/huawei-return-paused/feedback-interrupt-candidate-device.txt)

### Final decoding from the captured audio range

Final batch recognition now passes the original PCM array and the selected
speech range. It makes bounded decoder input copies instead of allocating a
second array for the entire trimmed speech. This also applies to prepared
Orukeet and catalog model trials. At 16 kHz, removing the trim copy avoids
up to nearly 57.6 MB of float samples when most of a 900-second recording
is speech. A short trimmed clip can still fit in one decoder copy. The
57.6 MB figure is the size of the removed array. Capture conversion still
holds PCM16 chunks and the normalized float array during Stop.

On Huawei YAL-L21 with no default network, the debug APK, SHA-256
`3be31792a8a72b6ded5c7fadb0c709a6834e16cc242c9d189ceff33bfc225fa5`, returned
identical text and language when given a cropped array or the corresponding
range in the original. The matched inputs started 137 samples into the
capture. Orukeet, Parakeet TDT v2 and Whisper Base each processed 507,454
samples. Zipformer processed 61,522 samples. The measurement used pinned
digital fixtures and alternated which representation ran first by model.
Heap peak and battery discharge require separate measurements.

In two preparation-only runs on the same Huawei, both arms received the
same preallocated 900-second capture and selected 14,399,690 samples. Each
run used the order copy, range, range, copy. The ART allocation counter
reported 57,602,048 to 57,668,256 bytes for the copies. It recorded zero
bytes of measurable increase for all four ranges. Preparation took 26.51
to 63.71 ms for a copy and 5 to 8 μs for a range. These are input
preparation measurements after capture and exclude the original array and
model loading. Android reports approximate cumulative allocation and can
omit small allocations from individual samples.
[Android runtime statistics](https://developer.android.com/reference/android/os/Debug#getRuntimeStat(java.lang.String))

Two native runs used two trials per representation per model and preserved
exact recognition results throughout. Loaded Orukeet on the 31.7-second
fixture returned about 4.12 to 4.17 MB of managed allocations with the
copy and 2.06 to 2.07 MB with the range in usable intervals. Loaded Zipformer
on the 3.85-second fixture returned 548,864 bytes with the copy and 299,008
to 315,392 bytes with the range. The ART counter fell during some native
intervals. The probe flags them as `decreased` and excludes them from
allocation estimates. Whisper counts also varied widely between copies.
These are cumulative managed allocations during the timed operation. They
do not measure live heap, native inference memory or discharge.

The same APK passed all five Huawei speaker-to-microphone checks for saved
model selections and VoxLingua routing with no default network. Orukeet and
Zipformer both made zero word edits after manual selection. The routed Czech,
English and Czech recordings made one, zero and two edits in 4.94 s, 2.43 s
and 5.20 s from entry into final recognition. Both saved settings files
matched their pre-test hashes afterward.

```powershell
adb -s DEVICE shell am instrument -w -e captureSpanCheck true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#decodesCaptureSpanLikeACroppedCopy' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e captureSpanCheck true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#measuresPreparingFinalAudioAtTheCaptureLimit' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Cancelling the captured speech scan

The dictation and model trial paths now check cancellation once per 320-sample
frame during the initial speech scan. A JVM regression verifies that a cancelled
scan exits and a completed scan returns the same bounds as the ordinary gate.

On the USB-connected Huawei YAL-L21, both implementations scanned identical
preallocated samples at 16 kHz. The probe warmed both paths, alternated their
order and took the median of 20 thread CPU measurements per case. In the
cancelled cases, it cancelled the child job immediately before calling the gate.

| Input duration | Job | Before, CPU ms | With cancellation check, CPU ms |
| --- | --- | ---: | ---: |
| 5 s | Active | 0.336 | 0.362 |
| 5 s | Cancelled | 0.328 | 0.036 |
| 900 s | Active | 45.077 | 47.871 |
| 900 s | Cancelled | 45.144 | 0.038 |

The same APK passed an offline speaker-to-microphone test through the floating
microphone. Parakeet TDT v3 handled Czech and Zipformer handled English, with
zero word edits on the two pinned clips and successful editor Undo. The scan
probe measures CPU for synthetic input. Battery discharge and cancellation
latency during an actual 900-second dictation remain unmeasured.

```powershell
adb -s DEVICE shell am instrument -w -e captureScanCancellation true -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#comparesCpuForCancelledAndCompletedCaptureScans' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Streaming result reuse

The streaming recognizer reuses its last result while it buffers audio.
Decoding invalidates that result, and Stop always reads the native result
after flushing the stream. The pinned sherpa-onnx implementation reads
the stored decoder hypothesis for [Zipformer](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/csrc/online-recognizer-transducer-impl.h#L330-L340),
[Nemotron](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/csrc/online-recognizer-transducer-nemo-impl.h#L93-L109)
and [Parakeet Unified](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/csrc/online-recognizer-transducer-nemo-parakeet-unified-impl.h#L83-L91).

On the USB-connected Huawei YAL-L21 with no default network, the baseline
and candidate used the same instrumentation APK and pinned
`files/parakeet-en.wav` samples. Zipformer and Nemotron ran twice on three
copies of the clip separated by 500 ms pauses. Parakeet Unified ran once
on the single clip. Both builds used the 4,096-sample PCM16 capture path
and flushed the final result. Each of the five pairs had the same SHA-256
digest for the ordered partial and final text and languages.

| Model | Native result reads per run, before → after | Process CPU, baseline (ms) | Process CPU, candidate (ms) |
| --- | ---: | ---: | ---: |
| Zipformer English | 62 → 50 | 2,266–2,294 | 2,283–2,289 |
| Nemotron streaming | 62 → 29 | 7,483–7,486 | 7,516–7,533 |
| Parakeet Unified | 20 → 19 | 33,947 | 34,131 |

These runs establish fewer JNI result reads. CPU and elapsed times were
within 1% in each pair. The USB replay gives no battery discharge measurement.

```powershell
adb -s DEVICE shell am instrument -w -e streamingResultReads candidate -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#countsStreamingNativeResultReadsOnTheSameAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For comparison, use `streamingResultReads baseline` on a build that has
the getter counter and reads the native result for every chunk. Match
`stream_result_reads` rows by model and trial, then compare their digests.
The instrumented assertions check read counts and a nonempty final result.

The candidate also passed `routesCzechAndEnglishThroughTheFloatingMicrophone`
with `routedOverlay=true` and `routedCzechModel=parakeet-tdt-v3-int8`.
On the offline Huawei, speaker-to-microphone Czech selected Parakeet TDT v3
and English selected Zipformer. Both clips reached the editor with zero word
edits. Undo restored the text and caret after each recording.

### Routed Stop and English formatting

On the Huawei, a short speaker-to-microphone trial on the older build started
its preview detector after the user tapped Stop. On the updated build, a short
trial started the detector once using the trimmed final recording, then inserted
English into the practice field. Both used Whisper Small and the Zipformer
English route. The acoustic captures differed in length, so the trials do not
establish a latency improvement.

A longer trial rechecked 160,000 samples out of a trimmed 247,680 and kept the
completed streaming transcript. It avoided allocating the extra 990,720-byte
full trimmed copy on that path. The capture and bounded detection context were
still present. Stage logs recorded counts and timestamps only and were removed
from the final APK.

English Zipformer loads the bundled INT8 Edge-Punct-Casing model on its first
formattable hypothesis. It reuses the result when the raw hypothesis is unchanged
and releases the formatter with the stream. The assets came from the [official
sherpa-onnx release](https://k2-fsa.github.io/sherpa/onnx/punctuation/pretrained_models.html#sherpa-onnx-online-punct-en-2024-08-06).
Verified SHA-256 values for `model.int8.onnx` and `bpe.vocab` respectively were
`9d611f445fe4a46186080fe161be6059d87d72eb88d3a8cb00c1a06e83a6067e` and
`e118b7ad88c54db562517df49e1cffd4836d166c34fb190fd311d7f34eb238f5`.
The same native streaming regression test failed on the older APK's all-uppercase
preview and passed with lowercase preview words and punctuation in the final
transcript on the new APK. The final check also required punctuation in a live
hypothesis and matched the complete final word sequence to the fixture reference.

The regular app also captured a synthetic English correction through the
Huawei speaker and microphone, with Gboard open and no active default network.
The first build used English Zipformer directly and Qwen3 1.7B. It showed the
meeting draft while still recording, then inserted `O K` after Stop. The later
build used Qwen3 0.6B, checked for supersession before native generation and
included an example of a split acronym in the cleanup prompt. It showed the
meeting draft, then `OK` while the recording control still showed Finish.
The committed field after Stop also contained `OK`.

In the second acoustic trial the first nonempty field snapshot arrived about
7 seconds after triggering playback. The complete raw correction was observed
at 29 seconds and `OK` at 35 seconds. These timestamps come from sampled UI
snapshots, which sometimes took more than 5 seconds. The two trials also used
different cleanup models. They prove live insertion and correction on this
case, and leave interactive latency unverified. The phone remained on USB.

An integration run on the 1.7B model initially returned `O K` from a controlled
final hypothesis. Moving the split acronym example to a conversation example
gave `OK` with both 0.6B and 1.7B in the next native tests. Those tests feed real
Zipformer hypotheses and then supply the corrected final hypothesis as text.
Both models also passed all seven direct English and Czech correction and
literal-dictation cases after the prompt change. Those selected tests took
41.227 seconds with 0.6B and 115.486 seconds with 1.7B, including verification
and model initialization. The phone's language routes, cleanup selection,
network, media volume and accessibility settings were restored after the
acoustic trials.

### Cleanup when stopping a recording

Stop now prevents queued previews from starting or publishing while the recognizer
produces its final transcript. An edit already underway can still supply the
result if the final transcript and language match. The new JVM regression fails
without the guard and passes with it.

The final debug build passed 124 JVM tests, both APK builds, and debug lint
with 0 errors and 18 warnings. On the USB-powered Huawei, both Qwen models
returned `OK` in the pinned Zipformer integration test and preserved the
surrounding field text. The instrumented runs took 17.401 s with Qwen3 0.6B
and 41.467 s with 1.7B. The separate Zipformer live and final formatting
regression passed in 2.948 s.

Two alternatives were rejected on the same phone. LiteRT-LM template cloning
took 21.781 s for the second 0.6B edit, after which the test process reported
1,999,910 KiB PSS and later exited before the suite completed. With a 400 ms
preview wait, the pinned integration test made one cleanup attempt instead
of two. The interval from final recognition to finished cleanup went from
10.956 to 14.722 s with 0.6B and from 36.848 to 38.291 s with 1.7B.
These are single runs of each configuration using the same prerecorded
input. They provide neither a microphone-to-field latency distribution nor
a battery-discharge measurement.

### Quiet speech and held-out routing

The held-out group uses the next 12 distinct male sentence IDs for each
language after the first 12 in the FLEURS selection above. Keep the same
SHA-256 order and exclude sentence IDs already selected. Add the three
[pinned Parakeet sample clips](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/tree/ed5d745623472f97cfc2e6c2916ee248798fc5a8/test_wavs)
in German, Spanish and French as `de-1.wav`, `es-1.wav`, and `fr-1.wav`.
Use the same PCM conversion and digest format with `CONTROL` in column three
for those clips. Copy this manifest and its WAVs into
`files/lid-corpus-holdout` and pass `-e lidHoldout true`. The three controls
have no configured route.

On Huawei before the quiet speech fix, the final detector comparison passed
26 clips to the models. The gate rejected one quiet English clip before
inference. All models routed the other 11 English clips correctly and refused
each of the three unconfigured controls. We ran each condition once with
`-e lidFinalOnly true` and the same 10-second maximum input context.

| Detector | Median final detection, default / 300 frames | Czech routed correctly, default / 300 frames |
| --- | ---: | ---: |
| Tiny | 593 / 377 ms | 7/12 / 8/12 |
| Base | 1,114 / 660 ms | 10/12 / 10/12 |
| Small | 3,445 / 1,948 ms | 10/12 / 10/12 |

On this group, Base and Small each returned identical detector labels under
both settings. Tiny recovered one Czech route but also changed an existing
refusal into an incorrect English route. The app keeps the default padding.
These times cover inference with a loaded model on USB power.

The corrected gate accepts the quiet English clip. On the final Huawei APK,
Tiny, Base and Small all routed 12/12 English clips and refused the three
unconfigured controls. Czech routing remained 7/12 with Tiny and 10/12 with
Base and Small. The missed Czech clips produced no configured route.
Base exercised the preview and final routing windows. Tiny and Small used the
final-only test. The quiet case reached Zipformer with all three detectors.
It kept the opening and closing words and made six normalized word edits
against the reference, compared with nine on the full untrimmed input.
The recognizer processed 8.84 of 10.98 seconds of audio in that case.

To rerun the focused check with the holdout files in place:

```powershell
adb -s DEVICE shell am instrument -w -e lidHoldout true -e detectorModel whisper-base-lid -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#quietEnglishReachesItsConfiguredRecognizer' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The JVM regressions check matching quiet onset in preview and final audio,
the routing window without the extra tail, and the rejection of a 60 ms
burst followed by quiet background noise. The final build passed all 126 JVM
tests, both debug APK builds, and debug lint with 0 errors and 18 warnings.
The Huawei speaker was muted for this round, so the quiet check used the
digital fixture. The phone remained connected to USB.

### Detector verification and process CPU

On the Huawei, the opt-in power suite repeated its two 20-second rounds on
the same screen. It measured 0.141–0.257 s of process CPU at dashboard idle,
3.073–3.161 s for Zipformer, 4.744–4.885 s for Parakeet, and 9.157–13.303 s
for Qwen3 0.6B. The active phases included a model integrity check and
initialization. The phone reported USB charging throughout. Shell access to
the Battery and USB counters was denied, and the power-stats HAL reported
that its interface was unavailable or inaccessible. The Android gauge
reported net battery current and no remaining-energy counter.

The first language check now verifies and leases the detector files. The
lease prevents app-managed changes before the second check. Both checks
close their own native detector. The focused repository test verifies that
removal is blocked between two engine leases, and that a later verification
rejects same-size corruption after the lease ends.

The paired routing test uses the first three seconds of the pinned English
Parakeet waveform, followed by two concatenated copies of the waveform
for the second language check. It opens two native detectors per run.
The order was baseline, lease, lease, baseline for each installed detector.
All runs chose the same configured English Zipformer route.

| Detector | Integrity check time, twice / once | Total process CPU, twice / once |
| --- | ---: | ---: |
| Tiny | 305 / 135 ms | 2,398 / 2,135 ms |
| Base | 435 / 201 ms | 4,022 / 3,727 ms |
| Small | 973 / 456 ms | 10,888 / 10,175 ms |

Each column reports a two-run mean. Total CPU includes both language checks,
model loads and file verification. The test exercises native routing on
prerecorded audio and supplies no battery-discharge measurement.

```powershell
adb -s DEVICE shell am instrument -w -e powerRouteBenchmark true -e detectorModel whisper-small-lid -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#compareRepeatedDetectorVerificationOnSameAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakRoutePower:I '*:S'
```

On the final Huawei debug APK, Tiny, Base and Small repeated the pinned
Czech → English → Czech switch. Each chose Parakeet → Zipformer → Parakeet,
and all nine transcripts matched after case and punctuation normalization.
The independent source review found no confirmed defect in the verification
handoff, mutation guard, or lease release on Stop and Cancel. It did not
drive the keyboard overlay. The final build passed 127 JVM tests, debug and
release lint, and both debug APK and release bundle assembly.

### Keyboard caret changes on Huawei

The first test attempted to instrument Selia Speak directly. It timed out
with the accessibility component listed as enabled and binding, with no
bound service. Reinstalling the same signed debug APK restored the binding.
The comparison used a separate permission-free Android fixture and kept the
real Selia Speak service running. The fixture showed a synthetic EditText
with Gboard open and the blue microphone visible.

Two archived builds differed only in whether the service handled selection
events while no dictation was active. Each run delivered three rounds of
40 caret changes spaced 150 ms apart, with two-second gaps between rounds.
The fixture checked every selection position. The test read the Selia Speak
process's user and system CPU ticks before sending the run and after its
completion. It checked that the same process and bound service remained.
The workload took about 21.56 seconds. Android reported 100 CPU ticks per
second.

| Run order | Build | Selia Speak process CPU |
| --- | --- | ---: |
| 1 | Baseline | 2,600 ms |
| 2 | Idle event filter | 310 ms |
| 3 | Idle event filter | 250 ms |
| 4 | Baseline | 2,510 ms |

On the filter build, tapping the physical floating control showed Stop.
Moving the caret then returned it to the ready microphone. In the synthetic
password field the microphone hid, and it returned on normal field focus.
Closing Gboard also hid the microphone. These are process CPU measurements
under a scripted keyboard workload on USB power.

### Orukeet download and native Czech and English transcription

On the Huawei YAL-L21 (Android 10), the production repository downloaded and
verified Orukeet v0.1.0 INT8 (671,476,984 bytes). With stock Parakeet installed,
the download and repository checks took 102.22 s over the phone's network.
A separate integrity check took 0.92 s and model initialization took 2.94 s.
After loading, the two pinned Parakeet fixtures above matched their English
and Czech references with zero word edits after case and punctuation
normalization. The 3.85 s English clip decoded in 0.70 s and the 10.56 s Czech
clip in 1.88 s. PSS was 758 MiB after load and 935 MiB after Czech decoding.
These measurements used digital files with the phone connected by USB.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetModel true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetDownloadsAndTranscribesCzechAndEnglishAutomatically' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakQA:I '*:S'
```

### Comparable Czech and English model measurements

The same Huawei downloaded and verified the 682 MB Nemotron 3.5 560 ms INT8
and the 661 MB English Parakeet TDT v2 INT8 through the production repository.
Nemotron emitted provisional text before `finish()` in Czech and English with
both explicit and automatic language settings. In all four cases the streaming
result matched the result from the after-Stop path. In each Czech case the
short reference had two word edits in 11 words, and each English case matched
all 17 words, ignoring case and punctuation. Parakeet v2 also matched all 17
English words. These checks feed files directly to the recognizer.

With Wi-Fi and mobile data off and no default network, Whisper Base routed
the trimmed Czech → English → Czech clips to Orukeet → Nemotron → Orukeet.
Both Czech results had one word edit, `mimorádné` for `mimořádné`. The
English result matched exactly after case and punctuation normalization.

The Huawei benchmark used 12 clips per language from the [pinned FLEURS test
split](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data).
It used the first 12 male recordings with distinct sentence IDs for `cs_cz`
and `en_us`, sorted by SHA-256 of the WAV basename. The 24 clips contain
276.54 s of audio, 190 Czech reference words and 260 English reference words.
Both references and output were normalized to NFC, lowercased, and split at
characters outside Unicode letters, marks and numbers. Identical numbers in
different written forms count as word errors.

| Model | Czech WER | English WER | Decode seconds per 30 s audio, Czech / English |
| --- | ---: | ---: | ---: |
| Orukeet v0.1.0 INT8 | 21.05% (D) | 14.62% (C) | 5.28 / 5.31 s |
| Parakeet TDT 0.6B v3 INT8 | 26.84% (D) | 11.92% (C) | 5.81 / 5.83 s |
| Zipformer English INT8 | Unsupported | 31.92% (E) | Unsupported / 3.37 s |
| Whisper Base INT8 | 82.63% (F) | 8.85% (B) | 11.69 / 7.13 s |
| Nemotron 3.5 Streaming 560 ms INT8 | 33.16% (E) | 14.23% (C) | 14.88 / 14.82 s |
| Parakeet TDT 0.6B v2 INT8 | Unsupported | 4.62% (A) | Unsupported / 5.83 s |

Each recognizer ran in a fresh process with the model already downloaded. The
test supplied a language hint where supported and decoded each whole WAV in
the production recognizer. Decode times exclude integrity checks, loading,
recording, and any optional text cleanup. Streaming received audio faster than
real time. Nemotron initialization took 2.17–2.60 s, with post-load process
PSS of 822–852 MiB. These snapshots exclude simultaneous text cleanup and
are not peak memory. The phone was connected via USB. This small read-speech sample
does not establish typical dictation accuracy or generalize to other devices.

The Nemotron row uses the repeat after the final-chunk fix, with the same
24 WAVs and manifest hash. Word errors stayed at 63 of 190 Czech reference
words and 37 of 260 English reference words. The previous sample took
14.18 s for Czech and 14.13 s for English per 30 s of audio. The repeat ran on
the same Huawei while connected to USB and measured one decode per clip.

Place the bitexact 16 kHz PCM WAVs under `files/asr-benchmark` with `cases.tsv`
containing tab-separated language, WAV filename, converted WAV SHA-256,
normalized reference word count, and reference text. Use Czech rows first,
then English, in selection order. The evaluated `cases.tsv` SHA-256 was
`8aa48e7c884c7c95da94d43c054b0e462a621498c3a4837fdf745157ea8dcca2`.

```powershell
adb -s DEVICE shell am instrument -w -e asrBenchmark true -e benchmarkModels MODEL_ID -e benchmarkCases cs:12,en:12 -e werGradeBands 5,10,20,30,50 -e class cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakAsrBench:I '*:S'
```

#### Orukeet decoder search on Huawei

The offline, USB-powered Huawei ran Orukeet's native greedy search and
modified beam search with two and four active paths. The pilot used the
pinned Czech and English WAVs used by the Parakeet smoke tests, once at
full gain and once at one-eighth gain. It decoded all four inputs in two
passes with the search modes in reverse order on the second pass. Search
mode selection comes from the [pinned sherpa NeMo decoder](https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v1.13.6/sherpa-onnx/csrc/offline-recognizer-transducer-nemo-impl.h).

| Search | Word edits across 8 decodes | Native decode wall time | Process CPU time |
| --- | ---: | ---: | ---: |
| Greedy | 2 | 5.82 s | 12.15 s |
| Beam, two paths | 0 | 6.14 s | 13.10 s |
| Beam, four paths | 0 | 6.77 s | 14.95 s |

Both beam widths fixed `mimorřádné` to `mimořádné` in both quiet Czech
decodes. Full-gain Czech retained the expected `naplánováno na úterý` and
the normalized English transcript was identical in every run. These are
two utterances fed directly to the decoder. The durations cover native
decoding with weights loaded. Microphone capture, production segmentation,
editor insertion and battery discharge were outside this pilot.

The follow-up used the same 24 FLEURS test files and manifest described
above. It compared greedy and two-path beam search at both gains, with
the order reversed on the second pass. All 192 decodes completed and each
condition returned the same normalized transcript on both passes.

| Language and gain | Greedy word edits | Beam word edits |
| --- | ---: | ---: |
| Czech, full | 40 of 190 (21.05%) | 35 of 190 (18.42%) |
| Czech, one-eighth | 74 of 190 (38.95%) | 72 of 190 (37.89%) |
| English, full | 38 of 260 (14.62%) | 37 of 260 (14.23%) |
| English, one-eighth | 64 of 260 (24.62%) | 69 of 260 (26.54%) |

Quality counts each utterance once per gain and search mode. Decode timing
includes both passes. Summed wall time was 109.55 s with greedy and 116.15 s
with beam. Process CPU time rose from 225.86 to 245.53 s. Greedy remains the
app default because beam increased word errors on the attenuated English
set and used about 9% more CPU across this sample.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetDecodeSearch true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#measureOrukeetGreedyAndBeamOnPinnedAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e orukeetDecodeSearch true -e benchmarkCases 'cs:12,en:12' -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#measureOrukeetGreedyAndBeamOnPinnedAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Nemotron and simultaneous text cleanup on Huawei

The integrated native test replayed the same pinned English WAV five times,
33.125 s total, at the device sample rate. It ran in a fresh process for each
setting. It verified that the final edit stayed inside the synthetic editor's
dictated range and preserved the before and after text. The recognizer received
PCM directly. The final correction, “Never mind, just say O K,” was supplied as
text to the cleanup model. Both cleanup models returned `OK` after Stop.

| Cleanup | Build | Edits published before Stop | Final cleanup wait | Process CPU | Highest sampled PSS |
| --- | --- | ---: | ---: | ---: | ---: |
| Off | Baseline controls | 0 | 0.002–0.003 s | 22.72–22.91 s | 816–824 MiB |
| Qwen3 0.6B | Baseline | 0 | 7.84 s | 34.59 s | 999 MiB |
| Qwen3 0.6B | Unchanged-prefix reuse | 2–3 | 4.97–5.44 s | 35.93–36.79 s | 1,133–1,278 MiB |
| Qwen3 1.7B | Baseline | 0 | 23.97 s | 48.83 s | 1,561 MiB |
| Qwen3 1.7B | Unchanged-prefix reuse | 0 | 24.80 s | 49.30 s | 1,420 MiB |

The source fixture produced 54 changing ASR hypotheses in every run. Before
the change, the cleanup worker started eight provisional Qwen3 0.6B passes
and three Qwen3 1.7B passes during recording. None reached the draft while
recording. The new worker can apply a completed edit to an exact
unchanged prefix while preserving the newer words. The final edit still uses
the whole transcript. Small-model live updates improved in these runs. Large
model live publication remained unobserved for this recording length.

The baseline order was Off, 0.6B, 1.7B, Off. The candidate order was 0.6B, 1.7B,
0.6B. PSS came from periodic `/proc/<pid>/smaps_rollup` readings across the
whole run, including final cleanup. This is sampled process memory. These runs
were on USB power and include model verification and loading in process CPU.
The results do not measure battery discharge or keyboard-to-field latency.

Install Nemotron and the selected cleanup model, and stage the pinned English
fixture as `files/asr-fixture.wav` using the instructions above. Use `off`,
`qwen3-06b-editing`, or `qwen3-17b-editing` for `CLEANUP`.

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.LiveDictationInstrumentedTest -e streamingModel nemotron-3-5-streaming-560ms-int8 -e pacedReplay true -e semanticModel CLEANUP com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakQA:I '*:S'
```

### Huawei execution guard for Nemotron and Qwen3 1.7B

A later ABBA repeat used the same 33.125 s English PCM input on Huawei YAL-L21
with 5,904,334,848 bytes of RAM reported to Android. In both runs with both
engines active, Android recorded `am_proc_died` before the replay ended and
instrumentation reported `Process crashed`. The logs supplied no Java or native
cause for those two deaths. The earlier simultaneous runs sometimes completed.
In both controls with cleanup deferred until after recognition, the final
response matched `OK` ignoring terminal punctuation. Final cleanup took
27.451–27.721 s after recognizer release, including 1 ms of queue time. The
whole test used 38.243–38.247 s of process CPU. The two controls ran between
the two process deaths.

The guard defers only this pair on devices reporting less than 6 GiB of RAM.
This threshold covers the observed device class. It does not establish a
certified minimum on other phones. Raw dictation continues. The final-route
branch joins a conflicting live worker before opening Nemotron. Cancelling a
session holds the restart gate until the old cleanup releases its engine.

With the guard selected automatically, the direct Nemotron run and the run
routed through Whisper Base both completed on Huawei. Each submitted 54 raw
updates to the in-memory draft before Stop. Neither started a provisional
Qwen3 1.7B edit. The single final edit matched `OK` ignoring terminal
punctuation. The simulated Stop-to-result times were 45.949 s for direct
selection and 28.325 s for routed selection. Both used USB power. A focused JVM
test holds a cancelled worker's resource release to check that draining waits.
The replay selects its routed model before streaming. A real microphone route
change at Stop and a rapid keyboard restart remain unmeasured on this build.
With Qwen3 0.6B, the same build kept cleanup live and published two preview
edits. Its simulated Stop-to-result time was 5.339 s.
The final debug APK then passed the six dashboard cases, two field insertion
cases and one routed fallback replay on Huawei. The replay again wrote 54
raw updates, started its only edit after recognition, and finished 43.725 s
after the simulated Stop.

In a separate test, LiteRT-LM 0.19.0 on the same GPU delivered a cancellation
callback 119 ms after `cancelProcess()` was called during generation. The next
conversation returned `OK` ignoring terminal punctuation. This test exercises
the asynchronous driver call in isolation. Production Qwen generation now uses
the callback path. Cancel suppresses publication right away and holds the native
conversation until its terminal callback. Synchronous model load and speech
decoding still have to return before their resources release.

The same probe exercised the production callback bridge on Huawei with Qwen3
1.7B and an identical synthetic prompt in two fresh conversations on the loaded
GPU engine. The run with a 128-token cap took 15.803 s and used 6.937 s of
process CPU. Cancellation at the first text chunk took 2.344 s in total, used
0.300 s of process CPU and joined 112 ms after the cancellation request. A run
cancelled immediately after submission joined in 121 ms without a text chunk.
Both bridge runs received LiteRT's cancellation callback before returning.
A new conversation then returned `OK` ignoring terminal punctuation.
Both Qwen3 sizes also passed seven English and Czech editing cases each on the
same production build. The Huawei replay routed the public English clip through
Whisper Base into Nemotron, applied 54 raw preview updates, then made one
Qwen3 1.7B edit after Stop. The final `OK` preserved the surrounding draft.
Simulated Stop to final text took 27.592 s in that run. The JVM suite checks
that a cancelled GPU initialization skips the CPU fallback and that successive
service instances remain blocked while earlier native work is still draining.

This single matched comparison measures generation after engine load on USB
power. It does not exercise a physical keyboard gesture, interruption of model
loading or battery discharge.

Use the preceding replay command without `finalOnly` to exercise the production
guard. Add `-e routeReplay true` to dispatch the public English clip through
the installed Whisper Base language detector into the configured Nemotron route.
The direct raw-API cancellation probe is opt-in:

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#nativeAsyncCancelTerminatesBeforeTheNextConversation' -e nativeCancelProbe true -e semanticModel qwen3-17b-editing com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Language change at Stop on Huawei

The instrumented test uses the two pinned local fixtures described above. It
puts the first 2.5 seconds of `asr-fixture.wav` at 30% amplitude, pads that
opening to four seconds, and appends the speech-gated `parakeet-cs.wav`.
Whisper Base chose English from the preview prefix and Czech when given the
longer window at Stop. Zipformer produced the English preview. The production
final-routing path finished closing the loaded Qwen3 1.7B worker before it
opened Nemotron with the Czech prompt.

In the first successful handoff, Nemotron returned `rozhodnutí sou` at the end
of the recording. Feeding the same trimmed PCM with 560 ms more digital silence
completed `rozhodnutí soudu`. The production change adds that extra block only
when finishing Nemotron. With the change, the replay checked the complete
Czech phrase, preserved the surrounding field text, and ran a fresh Qwen
cleanup that produced `OK` after a supplied Czech correction.

In a separate repeat on the same build, the prefix was 3.200 s of a
10.080 s fixture. Stop to recognized text took 10.732 s, including the new
language check, worker teardown and recognizer load. Stop to the cleaned
result took 37.228 s. Huawei was connected by USB.

The test feeds PCM directly and applies updates to an in-memory editor. The
correction is added as a controlled input after recognition. The test covers
real models and the production handoff, without exercising the microphone,
actual keyboard gestures or battery discharge.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#finalLanguageChangeReplacesTheEnglishPreviewAfterReleasingLiveCleanup' -e finalRouteChange true com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Changing the final route in a real editor on Huawei

The floating microphone recorded the same joined English and Czech fixtures
through the Huawei speaker and physical microphone with Gboard open and no
default network. The test used media volume 10 of 15 and boosted the Czech
portion by 10 dB. Whisper Base selected English for the live preview, then Czech
at Stop. Cleanup was off. Debug route markers confirmed Zipformer produced the
live preview and identified the final recognizer. The markers are absent from
the release build and contain model and language IDs only.

With Czech assigned to Orukeet, both runs preserved the beginning and ending
of the Czech clause. The scored repeat matched all 11 Czech reference words.
The preview appeared 7.89 to 8.38 s after starting, and Stop to insertion took
6.68 to 7.68 s. Both runs restored the original text and caret with **Undo**.
With Czech assigned to Nemotron, the final model selection and editor update
also occurred. The strict text check failed because the Czech opening was
missing in the scored runs. The last repeat kept `rozhodnutí soudu` and took
10.11 s from Stop to insertion. Undo still restored the original field.

The same debug APK, SHA-256
`afd8659420f91669b930957e3a5d817293d34178fcdc9912b78d2ae8506db14c`, was
used for both models. App preference hashes matched after the runs. This
tests changing the model for the whole recording at Stop. The inputs join two
separate speakers, and the test does not score the English opening in the final
result or measure unplugged battery use.

Stage the pinned `files/asr-fixture.wav` and `files/parakeet-cs.wav`. Install
Zipformer, Whisper Base language detection, Orukeet and Moonshine Tiny. Use
the same Huawei service setup as the other overlay tests, enabling the
service after the `routed_overlay stage=waiting_for_service` marker. Add
`-e handoffCzechModel nemotron-3-5-streaming-560ms-int8` and install Nemotron
to reproduce the alternative.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakRouting:D SeliaSpeakQA:I '*:S'
```

#### Switching in both directions in the same editor

On Huawei YAL-L21, two controlled replays used the real accessibility
overlay, Android editor, and keyboard with no active default network.
The debug relay replaced the microphone samples with pinned PCM as the
capture delivered its chunks. Both tests required a model marker for
the live preview and a different model marker for the final write.

| Preview to final | Stop to insertion | Observed result |
| --- | ---: | --- |
| Zipformer to Orukeet | 5.601 s | The first three English words appeared in the preview and once at the start of the final text. The final Czech clause had one edit in 11 words and retained its ending. |
| Orukeet to Zipformer | 4.001 s | The Czech preview appeared after 10.538 s. The final output included both complete English passages, preceded by 11 extra words from processing the Czech opening with Zipformer. |

In the second direction, the routing log showed VoxLingua choosing
English while Orukeet was still open. Replaying the exact final audio
and decode bounds through an independently opened Zipformer reproduced
every normalized word in the editor. On the same samples and bounds,
Orukeet in automatic language mode retained the Czech opening
`kácení bylo naplánováno na úterý` and both complete English passages.
The direct replay checks those passages and leaves any intervening
text unscored. Both editor tests restored the original text and caret
with Undo. The device stayed on USB.

The app APK SHA-256 was
`a1347656d551cf28e7137b153d57a95cb0ad5bd348fcfe0e8995f02cee13eff7`.
Stage the pinned `files/asr-fixture.wav`, `files/parakeet-cs.wav`, and
`files/parakeet-en.wav` and use the same accessibility setup as above.
The reverse fixture takes the first 5.6 seconds of the Czech WAV at
+10 dB, leaves one second of silence, and plays the English WAV twice
with a half-second gap.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e routedPcmReplay true -e handoffDetector voxlingua107-ecapa-int8-lid -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e reverseRouteHandoffOverlay true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalEnglishRouteReplacesTheOrukeetPreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Optional fallback when the language checks disagree

The language disagreement setting is independent of fallback for an
unmatched language. With live preview and a ready streaming route, it
can choose the installed fallback in automatic mode when two checks
find different assigned languages that the fallback supports. Both
assigned models must still be ready. Older settings and new installs
start with the option off.

On Huawei YAL-L21, the same reverse handoff replay and app APK
(`0035dd17bf3c10be15ab305a927483ba91d4f41ac5b99d7deacb2f626dbc8fec`)
used Orukeet as the selected fallback in both runs. Only the disagreement
option changed. Both runs were on USB with no default network.

| Option | Final model | Stop to editor | Result |
| --- | --- | ---: | --- |
| Off | Zipformer, English | 4.134 s | Both English passages were complete. Processing the Czech start with Zipformer added 11 words. |
| On | Orukeet, automatic | 2.329 s | The Czech opening `kácení bylo naplánováno na úterý` and both full English passages reached the editor. |

Both editor results matched a fresh decode of the exact final samples
and bounds. Undo restored the original text and caret. The opposite
direction also picked the automatic Orukeet fallback on the same
build. Its final Czech clause had one word edit in 11, and the opening
English anchor and Czech ending survived. Stop to insertion took
5.576 s. These checks score fixture passages and editor behavior.
They leave intervening words and mixed language accuracy on other
recordings unscored.

A separate dashboard run passed in 24.820 s. It verified that both
fallback switches survive activity recreation. The JVM test covers
missing assigned models, an unavailable streaming route or fallback,
unsupported languages, and changing only the new switch to off with a
missing route. Add `-e handoffLanguageChangeFallback true` to either
controlled editor command above to exercise the option.

On the same Huawei YAL-L21 and app APK, two additional runs played the
same fixture through the built-in speaker at media volume 10/15. Android
reported an active voice-recognition capture from the built-in microphone
and no default network in both runs. Each run captured its own PCM. The
floating microphone wrote an Orukeet Czech preview into an Android editor
while recording, and VoxLingua detected English at Stop.

| Option | Final model | Record to preview | Stop to editor | Result |
| --- | --- | ---: | ---: | --- |
| Off | Zipformer, English | 10.278 s | 4.001 s | Both English passages were complete. Zipformer inserted eight extra words before them. |
| On | Orukeet, automatic | 10.751 s | 2.298 s | The Czech opening and both complete English passages reached the editor. |

Both editor results matched a fresh decode of that run's microphone
samples and bounds. The off run also replayed its same microphone samples
with automatic Orukeet and recovered the Czech opening and both English
passages. Undo restored the original editor text and caret in both runs.
Both instrumentation invocations passed. The test logs timing and match
counts. The two Stop times are individual observations on USB power.

Run the reverse handoff command above without `-e routedPcmReplay true`
to reproduce the acoustic path. For the second run, add
`-e handoffLanguageChangeFallback true`. This fixture measures the
specified passages and leaves spontaneous bilingual speech and battery
discharge unverified.

#### Preserving a language change after the opening check

The Huawei YAL-L21 test replayed three copies of the pinned English phrase
separated by 1.3-second gaps, then appended the pinned Czech WAV at 15.44 s
of playback. Live preview, VoxLingua and the optional language-change
fallback were on. The configured English route was Zipformer and the
fallback was automatic Orukeet. Contextual cleanup was off.

| Paced PCM through the editor | Opening and ending labels | Final model | Word edits | Stop to insertion |
| --- | --- | --- | ---: | ---: |
| Preview 11, English then Czech | English in both opening checks | Zipformer English | 13/62 | 0.965 s |
| Candidate, same English then Czech | English, then Czech in the new ending check | Orukeet automatic | 0/62 | 7.872 s |
| Candidate, four English phrases | English throughout, including the ending check | Zipformer English | 0/68 | 1.299 s |

Preview 11 omitted the Czech clause. The candidate kept the English opening
and Czech ending in the editor. The ending detector returned its label
about 0.35 seconds after the final opening label in both candidate cases.
The mixed recording also required opening Orukeet and decoding the whole
capture. Undo restored the text and caret. The phone was on USB and had no
default network. These are fixed playback phrases.

| Speaker-to-microphone input | Final model | Word edits | Stop to insertion |
| --- | --- | ---: | ---: |
| Preview 11, English then Czech | Zipformer English | 12/62 | 1.071 s |
| Candidate, English then Czech | Orukeet automatic | 2/62 | 7.670 s |
| Candidate, four English phrases | Zipformer English | 0/68 | 1.302 s |

These are separate captures of the same fixtures on the built-in speaker
at media volume 10/15. The candidate selected the Czech ending and kept
both languages. Its last Czech word differed from the reference, so the
strict mixed-language acoustic assertion failed. The English control
passed its exact text and detector checks. Undo and preference restoration
passed for all captures.

The earlier Czech-to-English paced handoff also passed on this build.
It used automatic Orukeet at Stop, matched the replay of the final samples,
and retained the expected Czech opening and both English phrases. Undo
restored the field. The unit test covers disabled fallback and an ending
in a language with no assigned route.

The candidate debug APK SHA-256 was
`e61bbab925a1d25d4f42bf5c518de759d60c116d5a4a6710fef72aa45c6b76e9`.

Use the pinned `files/parakeet-cs.wav` and `files/parakeet-en.wav`, install
VoxLingua, Zipformer and Orukeet, and use the same keyboard and service
setup as the earlier handoff test.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `routedPcmReplay` to play the same fixtures through the phone speaker.

Add `-e lateLanguageCleanup true` to the paced replay to compare the same
fixture with Qwen3 1.7B enabled. The check requires the entire bilingual
text to reach the editor. Preview 13 took 49.933 s after Stop and committed
28 of 62 words. The Czech ending matched. Two full English copies were absent.

#### Keeping repeated sentences during cleanup

On the Huawei YAL-L21, the direct native check decoded the same pinned
English and Czech audio with Orukeet. Both runs started with the same 62 words.
Qwen3 1.7B returned the same `append` edit with 28 words on both builds.
Preview 13 applied that edit. The updated build compared whole sentences
and retained all 62 words because dropping identical consecutive copies
was the edit's only change. There was no second model call in that case.
The two edit observations on the already initialized model were 21.682 s
and 21.795 s. Both runs passed a whole-draft reset with prior text, a Czech
correction to the draft tail, and a literal `/stop` that kept the previous draft.

The check uses exact sentence text after trimming whitespace. It covers
identical adjacent sentences in shortened ordinary append edits. It can miss
repetitions with different punctuation or wording, or edits that also
change other words. Both runs used USB power and no default network.

```powershell
adb -s DEVICE shell am instrument -w -e repeatedBilingualCleanup true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#preservesRepeatedPhrasesDuringBilingualCleanup' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The paced floating-microphone replay also passed with cleanup enabled.
Zipformer showed English text after 6.016 s. At Stop, VoxLingua detected
Czech in the ending and the app switched to automatic Orukeet. All 62 words
reached the editor with zero word edits after 49.186 s. The same fixture with
cleanup off committed all 62 words after 7.718 s. The English-only control
stayed on Zipformer and matched all 68 words. Undo restored the text and
caret in all three editor runs. The tests restored the prior APKs and settings.

Updated debug app SHA-256
`9605ac94483b4273ca786c4b7f89ed628e1938c82e28b09376fb12134a291e6a`.
Debug test APK SHA-256
`9a30de51c7817dba88cd4ff391eda79fba7dd532a6f091d4ed34bab23e3f89da`.

#### Timing the cleanup handoff at Stop

Add `-e lateLanguageCleanupPhases true` to the paced bilingual cleanup
command. The existing live and final edit timing logs then record model
verification, Qwen initialization and generation. The final-route log
also records the wait for live cleanup to close before Orukeet opens.

The first before-and-after pair on Huawei YAL-L21 used Qwen3 1.7B, USB
power, no default network and the same paced PCM. The updated build sent
cancellation to an older live edit at Stop, before the final VoxLingua
checks. A JVM test reproduced the old behavior and verifies that the edit
now receives cancellation before the final request. Another test verifies
that the latest unchanged in-flight edit remains reusable at Stop.

| Phase in bilingual run | Baseline | Updated |
| --- | ---: | ---: |
| Wait for live engine retirement after the final route choice | 5.145 s | 5.197 s |
| Speech model file verification | 4 ms | 4 ms |
| Final Qwen initialization | 12.911 s | 13.578 s |
| Final Qwen edit | 21.896 s | 21.950 s |
| Stop to final editor text | 48.556 s | 49.278 s |

Both runs committed all 62 words and passed Undo. The English-only
control stayed on Zipformer and matched its reference. The early
cancellation request did not shorten native retirement or final editor
latency in this pair. Final Qwen initialization and editing took about
35 seconds, the longest part of the wait. These measurements do not
measure battery discharge or energy savings.

Run the same profile with `-e semanticModel qwen3-06b-editing` to compare
the smaller cleanup model. Its two Huawei runs did not pass. In the first,
initialization took 6.336 s and a live edit took 8.118 s. The expected
English preview then failed the check at Stop. The second run observed
the expected English preview and automatic Orukeet returned its final
recognition after the late Czech route check. The test did not observe a
committed result with the required editor text and caret. Neither run
establishes a faster successful end-to-end cleanup with this model.
The probe restored the original APKs and settings after each run.

#### Reusing the final language detector

Final routing can check both the opening and the ending of one recording.
It now evaluates both windows with one detector and releases it before
opening the final speech recognizer. The preview detector still has its own
lifetime. The routing settings, eligible languages and audio windows are
the same as in the paired baseline.

Huawei YAL-L21 ran the same offline paced PCM with USB power on both debug
builds. The interval between the two final detector labels fell from 354 to
190 ms without cleanup, from 399 to 234 ms with Qwen3 1.7B, and from 350 to
186 ms on the English-only control. Both bilingual runs retained all 62
normalized words. The English control stayed on Zipformer and retained all
68. Undo restored text and caret in all three editor sequences on each
build. The complete bilingual result took 7.607 versus 7.661 seconds after
Stop without cleanup, and 48.814 versus 49.068 seconds with cleanup. This
pair did not demonstrate faster bilingual insertion or battery savings.

After the review changes, one repeat reached the complete raw bilingual
text. Android then reported that the Gboard process died and delayed its
restart. The service cancelled when the keyboard disappeared, and the
editor never received the cleaned result. The device logs do not establish
why the keyboard process died. The same debug APK passed the next repeat
with the full bilingual result in 47.950 seconds after Stop and successful
Undo. See [final insertion with the keyboard hidden](#final-insertion-with-the-keyboard-hidden).

The paired native benchmark used a ten-second English window and a six-second
Czech window. It kept the model files verified, alternated the order of the
two modes over six pairs, and included opening, inference and closing in
each timing. Both modes returned `en` then `cs` in every pair. In the final
build, median wall time went from 804 to 648 ms and median process CPU time
from 1,216 to 1,057 ms. The same test also compared production routing with
independent detector opens on separate Czech and English fixtures and
required the selected model, language and complete result to agree.

```powershell
adb -s DEVICE shell am instrument -w -e voxLinguaCheck true -e reuseFinalDetectorBenchmark true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#voxLinguaRoutesCzechAndEnglishAndReleasesTheNativeSlot' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preparing VoxLingua before the opening window fills

The Huawei YAL-L21 compared Preview 17 with the detector-preparation
change in baseline, candidate, candidate, baseline order. Each run started
a fresh process, used the same paced PCM fixtures, kept USB connected, and
had no active default network. Both builds used the ordinary 50,304-sample
opening window and the enabled language-change fallback.

| First visible text from the Start action | Baseline, two runs | Candidate, two runs |
|---|---:|---:|
| English opening with a Czech ending | 6.711 / 6.351 s | 5.970 / 6.371 s |
| English-only control | 5.987 / 6.089 s | 5.772 / 5.837 s |

The median decrease was 361 ms for the bilingual fixture and 234 ms for
the English control. Each bilingual run showed Zipformer preview text before
committing all 62 words through Orukeet. The English control kept Zipformer
and all 68 words. Undo restored text and caret in all eight recordings.
Stop-to-commit times overlapped across builds. The test did not time Stop
during native initialization, when final routing can need a second detector
open, or measure battery discharge.

On the same candidate, the saved-routing dashboard test also passed all
five speaker-to-microphone checks at media volume 10 of 15, with USB power
and no default network. Manual Czech Orukeet and English Zipformer runs
matched all reference words. The saved VoxLingua routes selected Orukeet,
Zipformer and Orukeet for Czech, English and Czech. Word edits were 0/11,
0/17 and 1/11. Both preference files, the installed APKs and media volume
matched their original values after restoration.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Final insertion with the keyboard hidden

On Huawei YAL-L21, the test used paced PCM on USB power with no active
network. It used the real accessibility overlay, Gboard and the test editor.
After Stop and the complete provisional write, the test hid Gboard. The
Preview 16 service cancelled the session before the final write. The fixed
service wrote all 62 normalized reference words to the same focused field
while Gboard stayed hidden. The write took 49.025 seconds after Stop,
including 13.158 seconds of Qwen3 1.7B initialization and 21.977 seconds of
generation. The test reopened Gboard and used Undo to restore the original
text and caret. The English control kept all 68 words and passed Undo.
A second run moved the caret while Gboard was hidden. Upon reopening it, the
editor still held the provisional text and the moved caret. The overlay
returned to Ready without a final write or an Undo action.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e lateLanguageCleanup true -e lateLanguageCleanupPhases true -e lateLanguageCleanupKeyboard hide -e semanticModel qwen3-17b-editing -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Use `-e lateLanguageCleanupKeyboard moveCaret` to run the caret-change case.

#### Preserving a recording after the editor refuses a preview

The paired Huawei YAL-L21 test used the same paced PCM, Android editor,
Gboard, VoxLingua routes and one-shot ACTION_SET_TEXT refusal on Preview 18
and the fixed build. Both runs had no default network and used USB power.
The debug editor announced that it received and refused the live write.
On Preview 18 the field and keyboard remained present but the Stop control
disappeared. The fixed build kept Stop available and left the field and
caret intact while it captured the rest of the clip. Stop selected Orukeet,
inserted all 62 expected words and preserved Undo.

The test helper now reports keyboard, editor, text predicate and overlay
presence separately on timeout. A preceding acoustic run passed the
bilingual and English checks once. Three more launches under the same test
installation timed out before recording with the keyboard and editor
present. Android reported the service as binding without a bound service
on inspection. These launches produced no recognition result and do not
reproduce the intermittent Preview 18 timeout before Stop.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedPcmReplay true -e rejectLivePreviewOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Fluid Speech Pro clean mode

The Huawei YAL-L21 ran the [pinned Fluid Speech Pro INT8 graphs](https://huggingface.co/FluidVoice-Labs/fluid-speech-pro-onnx/tree/fa588e9f87f1b9ad0ca2e2d8f7eaf84dc3803581)
through Selia's bundled sherpa-onnx, offline on USB power. The probe verifies
the graph, shared weight, vocabulary and fixture hashes. It opens each
variant once with two threads and decodes each clip once in the same order.
The times start after model load and include stream creation and waveform
submission. They exclude capture, routing, editor insertion and any separate
text-editing model.

| Input PCM | Verbatim | Clean | Observed result |
|---|---:|---:|---|
| English quote | 2,415 ms | 2,582 ms | Both retained all words. Clean inserted a sentence break. |
| Czech tree-felling sentence | 4,353 ms | 4,577 ms | Both produced the same complete sentence, including `naplánováno na úterý`. |
| English, 500 ms pause, Czech | 5,785 ms | 6,074 ms | Both omitted the entire English passage. |
| Synthetic spoken weekday correction | 2,893 ms | 3,077 ms | Clean removed the leading `Um` and retained both Tuesday and Wednesday. |

Model opens took 1,408 ms and 2,918 ms in that order. This small pilot
establishes native compatibility and one instance of filler removal.
Production pause segmentation, spontaneous language changes, latency
distribution, peak memory and energy remain unmeasured.

Stage the pinned `parakeet-en.wav` and `parakeet-cs.wav` in the app's `files`
directory. Stage the sherpa INT8 graphs, corresponding `.data` files and
`vocab.txt` under `files/fluid-speech-pro-probe`. The fourth fixture,
`fluid-correction.wav`, was spoken by SAPI Microsoft David Desktop at rate
−1 and resampled with FFmpeg to mono 16 kHz PCM16 using bit-exact WAV output.
The exact script input is `Um, the meeting is on Tuesday. No, actually Wednesday.`

```powershell
adb -s DEVICE shell am instrument -w -e fluidSpeechCleanProbe true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesFluidSpeechCleanAndVerbatim' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Recovering the original after a bilingual cleanup failure

On the offline, USB-powered Huawei YAL-L21, Orukeet decoded the pinned
bilingual fixture to all 62 reference words. With an empty draft and an
automatic language hint, the native Qwen3 0.6B conversation returned
`{"op":"unsupported","text":""}` even though no earlier text was hidden.
Clarifying the missing-context rule still returned `unsupported`. Removing
that rule from the prompt returned an append containing only the 11 Czech
words. Neither candidate preserved the whole recording, so both prompt
changes were reverted.

The paced floating-microphone replay showed the complete recognized text
in the editor after Stop. Final cleanup then failed with an
`IllegalStateException`. The test waited for that failure, tapped **Use
original transcript**, and verified all 62 normalized words, the surrounding
text and the caret. Commit took 364 ms after the tap and 16.568 s after Stop.
Undo restored the original editor text and caret. The failure handler
calls the existing Copy flow if the user lets the choice time out.

```powershell
adb -s DEVICE shell am instrument -w -e repeatedBilingualCleanup true -e bilingualCleanupOnly true -e semanticModel qwen3-06b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#preservesRepeatedPhrasesDuringBilingualCleanup' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e lateLanguageCleanup true -e lateLanguageCleanupPhases true -e lateLanguageCleanupRecoverOriginal true -e semanticModel qwen3-06b-editing -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The native check is expected to fail until the smaller model preserves the
complete bilingual text. The overlay probe uses the same pinned audio and
the production editor path with paced PCM supplied to the recorder callback.

#### Selecting one model for Czech and English

The dashboard test starts with separate Czech and English routes. It cancels
the bilingual setup once, then confirms it and recreates the activity. The
saved configuration selects automatic Orukeet with routing off and retains
the existing routes, detector, and dictation enabled state. It then turns
routing back on and checks the fallback selected for an unassigned language.
The test restores the original configuration afterward.

On Huawei YAL-L21, the same test played the pinned English and Czech fixtures
in one recording with 1.3 seconds between them. Android reported an active
built-in microphone and no default network. Recognition loaded the settings
saved by the UI, selected Orukeet without a separate detector, and transcribed
both passages with one word edit in 28. The test uses speaker playback on USB
power and leaves spontaneous language changes unmeasured.

A regression case uses Parakeet TDT v3 as the implicit fallback before
opening the bilingual shortcut. Previously the shortcut changed the default
model to Orukeet and the fallback followed it. The fixed shortcut pins
Parakeet as the fallback, as the direct selection in Models already does.
On Huawei, the dashboard test switched to Orukeet and transcribed both
public clips with one word edit. Returning to routing in the UI kept the
saved assignments. A route selection with an injected Slovak label returned
Parakeet. This checks restored routing policy after the UI change. The
microphone recording exercises the direct Orukeet path.
The test took 25.832 s on USB power and restored the original APKs and
preference hashes. The debug APK and instrumentation APK SHA-256 values were
`33894696da4a6b19ea5caed70b276a753a93db9ca42beba56da14ef7d390aba4` and
`6e938c7c14b7c73af89d9cc53a0fa8e7288e8f259536bfe3684b4cb3d4e1d85c`.

```powershell
adb -s DEVICE shell am instrument -w -e bilingualSetup true -e class 'cz.localvoice.app.DashboardInstrumentedTest#bilingualSetupDrivesOneRecordingAndKeepsSavedRoutes' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Time to the first routed Orukeet preview

One more acoustic run with the option on measured 10.557 s from the
microphone tap to Czech text in the editor. Collecting the prefix took
5.983 s including leading audio. VoxLingua verification and detection
took 0.468 s. Verifying Orukeet took 0.741 s and opening it took 2.779 s.
The final bilingual passage checks and Undo passed again. Stop to
insertion took 2.285 s. This was a speaker-to-microphone run on Huawei
YAL-L21 with USB attached and no default network.

On the same phone, the [24 pinned FLEURS clips](#longer-routing-windows-on-huawei)
compared the current prefix with the first two seconds of that same
input. The manifest SHA-256 was
`2c0bcbc0b9431bebd16653c05364cd3e516850557b253c8943279babaea67200`.
VoxLingua correctly labeled 9 of 12 Czech clips with the current prefix
and 5 of 12 with two seconds. Four Czech clips lost their provisional
route. English scored 10 of 12 in each condition, with one clip gained
and one lost. Keep the current prefix. This comparison used digital
replay of read speech and makes no claim about spontaneous recordings.

```powershell
adb -s DEVICE shell am instrument -w -e languageCorpus true -e lidCompareShortPrefix true -e detectorModel voxlingua107-ecapa-int8-lid -e routeCzechModel orukeet-v0-1-0-int8 -e class cz.localvoice.app.LanguageCorpusInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preserving a quiet opening when switching to Orukeet

A stricter run checked the first three English words before and after Stop.
On debug APK `0885380d3709a60309574ee35926d723873c65bc4da520084e723706d5e2b629`,
Zipformer omitted the first two words in the last preview. The switch to
Orukeet recovered the second word and inserted all 11 Czech words correctly.
The final English check failed because the first word was still missing.
Undo restored the original text and caret.

A paired replay used the digital fixture and three recordings made on the
same Huawei. Each group kept the same endpoint and used the same verified
Orukeet model. The usual range discarded 0.64 s of the digital fixture and
1.60 to 1.62 s of each microphone recording. Extending each range to sample
zero restored all three English words on all four inputs. Doubling the
samples' amplitude within the usual range restored the opening on zero of
four inputs. All 12 decodes matched the Czech clause.

When Stop changes the model from a completed streaming result to Orukeet,
the final decoder now receives up to two extra seconds before the gated start.
The final detector selects the model using its normal routing window.
The updated build
(`6b703959f59067daedfdbe8ac663817bb7b6a6b908f75dac34a57863db414785`)
showed a Zipformer preview and selected Orukeet after Stop. The committed
English anchor appeared once at the start, all 11 Czech words matched, and
Undo restored the original field and caret in both runs. Stop to commit
took 6.55 and 6.72 s. Both pre-Stop previews missed the English anchor.
The phone played both public fixtures through its speaker with no active
network and stayed on USB.

The same candidate passed the separate English, Czech, English overlay
sequence. The final models were Zipformer, Orukeet and Zipformer. All
45 reference words matched, and each Undo restored the original text and
caret. Stop to commit took 0.65, 4.69 and 0.58 s. Both preference files
matched their original hashes after the tests.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetHandoffOpening true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesOrukeetHandoffOpeningOnTheSameMicrophoneSamples' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preserving the opening after preview overflow

The instrumented regression runs the pinned joined fixture on Huawei YAL-L21.
It forces the preview overflow signal after Zipformer emits an English partial.
The previous debug APK (`732d356ec8a5f9d504a4a89d96854d31e955888da570f81a17c7e348081fd4db`)
still selected Orukeet at Stop, but the final transcript omitted the six
English words at the start. The corrected APK
(`f65f7e5c94d8f66d2c63ab32f8cddda53905ebe46a431f53a1c3aa38d8cde7ae`)
produced the same complete normalized transcript with and without overflow.
Final language detection used the original routing window in both cases.
The test feeds PCM directly and controls the overflow signal.

The separate floating-microphone test played the same joined English and
Czech fixture through the Huawei speaker at volume 10 of 15, with its
usual Czech gain. With Whisper Base, Zipformer served both preview and
final text. The preview missed the English opening and the final route
stayed English. Adding `-e handoffDetector voxlingua107-ecapa-int8-lid`
to the overlay command produced a Zipformer preview and an Orukeet final
result. The three-word English anchor appeared once at the start of both.
The Czech clause had one word edit and failed the final-word check.
The confirmed editor write arrived 5.54 s after Stop. Both tests restored
the editor and caret with Undo. They ran on USB with no default network.

```powershell
adb -s DEVICE shell am instrument -w -e failedRoutedPreview true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#failedRoutedPreviewStillAllowsFinalModelSwitch' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Replaying the Czech ending of a bilingual recording

With the same debug app, three new Huawei speaker-to-microphone recordings
switched from Zipformer to Orukeet through VoxLingua. The editor matched all
17 normalized words in each recording, including the six-word English opening.
Undo restored the text and caret in all three. Stop to confirmed insertion took
5.48 to 5.85 seconds. The test retained each capture in memory and replayed the
exact batch input and end variants on that same PCM.

| Replay input | Word edits over 51 reference words | Correct Czech last word | Correct three-word English opening |
| --- | ---: | ---: | ---: |
| Orukeet, exact batch input | 0 | 3/3 | 3/3 |
| Orukeet, keep the 400 to 420 ms recorded tail | 2 | 1/3 | 3/3 |
| Orukeet, add equally long digital silence | 1 | 2/3 | 3/3 |
| Parakeet v3, exact batch input | 19 | 2/3 | 0/3 |

In all three captures the batch input started at sample zero. Replaying from
an earlier start therefore gave the same input, and keeping the recorded tail
was also the full-capture case. Exact replay matched the editor in all three.
The earlier editor error did not recur. The paired trials show that extending
the endpoint can change a correct ending into an error. The phone ran on USB
with no default network.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e handoffDetector voxlingua107-ecapa-int8-lid -e routedCzechEndingAudit true -e routedCzechReplayModel parakeet-tdt-v3-int8 -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The longer late-language test repeats the same 62-word English and Czech
fixture four times through the Huawei speaker and microphone. It replays the
first capture and any later capture with a changed Czech ending. On the Preview
19 debug build (`8c6ab27`), all four runs showed the Zipformer English preview,
switched to Orukeet at Stop, wrote `rozhodnutí soudu`, and restored the original
text and caret with Undo. The full transcripts had 0, 1, 1, and 1 word edits.
First visible text took 6.06 to 6.67 seconds from Start. Stop to insertion took
6.67 to 7.61 seconds. The English control stayed on Zipformer and matched all
68 words, with 1.25 seconds from Stop to insertion. JUnit passed.

On the first capture, the exact Orukeet replay matched the editor. Keeping the
recorded tail, decoding the full capture, disabling omission recovery, and
disabling both pause splitting and omission recovery produced the same words.
Adding a silent tail introduced one edit and preserved the two ending words.
The earlier-start trial used the production start because it was already zero.
The previous ending error did not recur, so this run supplies no evidence for
changing the decoder. The phone was on USB with no default network. Capture
samples stayed in memory. The audit logged match flags and counts.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedCzechEndingAudit true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Short language changes at Stop

With language-change fallback enabled, VoxLingua checks a tail when at least
two seconds remain after the opening check and after speech gating. The
three-second minimum still applies to Whisper. A configured language change
can select the multilingual fallback for the full recording.

The paired test replays identical PCM16 on the offline Huawei YAL-L21 over
USB with Zipformer live preview and Orukeet as the automatic fallback. It
plays two English passages followed by the pinned Czech weekday recording.
The speech gate leaves 34,880 samples (2.18 seconds) after the ten-second
opening check. At `a010a5b`, the three-second minimum skipped that tail.
Zipformer committed six word edits against the 39-word reference and lost the
Czech ending. The all-English control has 45,760 tail samples (2.86 seconds).

With the shorter VoxLingua window, the opening check reported English and the
tail check reported Czech. The final route used automatic Orukeet. Both English
passages and `bylo napalované na úterý` reached the editor. Orukeet rendered
the first Czech word as `kc ní`, leaving two word edits. The all-English
control stayed on Zipformer with zero edits. Undo restored the text and caret
in both cases. In the paired debug runs, Stop to insertion went from 1.01 to
5.97 seconds for the mixed recording and from 0.90 to 1.03 seconds for the
control.

Two debug timing runs on the same offline Huawei measured 6.042 to 6.196 s
from Stop to insertion for the mixed PCM replay. Language routing took 626
to 645 ms, verifying the Orukeet files took 729 to 780 ms, opening the
recognizer took 2,845 to 2,867 ms, and decoding 12.620 s of audio took 1,272
to 1,277 ms. The English control reused its Zipformer transcript and inserted
after 1.017 to 1.097 s. Routing took 637 to 719 ms on that path. These are
wall times. The phase logs start after the native-work lock and end before
recognizer close and editor insertion. In the repeat with both counters, the
mixed and English tails passed 34,880 and 45,760 samples to VoxLingua,
respectively, matching their gated routing spans.

At media volume 10 of 15, one microphone capture gave `km` on both preview
checks and failed to show the expected preview. A separate capture checked the
editor through Stop. Android audio policy reported an active 16 kHz
`VOICE_RECOGNITION` client on the built-in microphone. The mixed stimulus
reported `su`, `fo`, then `no` on the first, retry, and final opening checks.
The English control reported `ar` on all three. No configured route matched.
Both recordings left the original editor text and caret intact, with no
insertion or Undo. The test failed the preview, final insertion, and
short-tail assertions.
These runs left the source of the inconsistent microphone signal open.

Stage `parakeet-en.wav` in `files` and `cs-weekday.wav` in
`files/context-cleanup`, using the pinned hashes in the test. This test uses
device inference and editor actions with injected PCM. Omit `routedPcmReplay`
for the speaker-to-microphone run. The debug test reports both the gated
routing length and the samples passed to VoxLingua. Both must be at least two
and less than three seconds for this fixture.

```powershell
adb -s DEVICE shell am instrument -w -e routeHandoffOverlay true -e lateLanguageChange true -e shortLateLanguageChange true -e handoffDetector voxlingua107-ecapa-int8-lid -e handoffLanguageChangeFallback true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalRouteReplacesThePreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### VoxLingua scores on the short-language fixtures

Add `-e shortLateLanguageScores true` to the command above and read
`short_language_scores` under `SeliaSpeakQA`. The opt-in debug probe takes
the top two scores from each actual VoxLingua call. It also reports the
English and Czech scores and the detector input length. Match calls to the
nearby routing events and the `short_language_tail` row. The repeated
ten-second opening check may report the same input twice. The diagnostic
adds work inside inference timing and records no PCM or transcript text.

One paired run on the offline Huawei repeated both fixtures with digital
PCM and at media volume 10 of 15 through the built-in speaker and 16 kHz
`VOICE_RECOGNITION` microphone. The percentages below are exponentiated
model scores. The sum over all labels was within 0.000001 of one in every
call. These percentages do not measure the probability of a correct label.

| Input and fixture | Preview (first, retry) | Ten-second opening | Final tail |
| --- | --- | --- | --- |
| PCM, English then Czech | `en` 99.965% | `en` 99.986% | `cs` 99.947% |
| PCM, English | `en` 99.965% | `en` 99.977% | `en` 99.991% |
| Microphone, English then Czech | `hu` 26.072%, `sk` 25.897% | `en` 19.659% | No call |
| Microphone, English | `yo` 6.374%, `my` 12.658% | `no` 13.074% | No call |

The PCM test passed with two edits in the 39-word mixed reference, an exact
English control, and Undo in both recordings. The microphone test failed.
Neither fixture produced the expected preview. The mixed recording stayed
on Zipformer, committed with 28 word edits, and restored the original editor
text and caret on Undo. The English recording found no configured route and
left the editor unchanged. Neither recording performed the late tail check.

A shared minimum score that rejects every wrong microphone label here
would also reject the correct English opening. A shared minimum gap between
the first two log scores has the same problem: the wrong `sk` retry led by
1.083, while the correct `en` opening led by 0.810. This pair does not
establish a threshold for any individual window or for human speech. Routing
policy is unchanged.

#### Checking the ending after the preview misses a route

When live preview and language-change fallback are enabled, Stop can check
the ending after a ten-second opening recovers a narrower route. A prepared
opening is reused only when its PCM matches the final capture. If the samples
differ, Stop checks the opening again and can use it for the ending check.
The fallback still requires distinct assigned languages
and installed models. A Czech ending can select automatic Orukeet when the
opening selected English Zipformer.

A JVM regression reproduced the skipped check with identical opening PCM:
the old code passed 160,000 samples to the detector and never checked the
32,000-sample ending. The fixed path checks both. It keeps the opening for
the same or an unassigned ending language, and skips the ending with live
preview or language-change fallback off.

The paired native test ran on the offline Huawei YAL-L21 with the pinned PCM
above. It supplies the ten-second window directly to route preparation, so
the case has no initial preview choice. VoxLingua returned `en` then `cs` for
the mixed audio. Orukeet decoded the full recording with two edits in the
39-word reference and retained `na úterý`. The English control returned `en`
twice and Zipformer gave the exact reference. Both reused the route without
another detection during final decoding. This test exercises preparation and
native inference on the phone using fixture audio.

The floating-microphone PCM replay also passed in the test editor with the
usual English opening preview. Mixed dictation reached the field 6.081 s
after Stop with two word edits. The English control committed in 1.105 s
with zero edits. Undo restored the text and caret for both recordings.

Two speaker-to-microphone runs on the offline Huawei at media volume
10 of 15 passed through the floating microphone and editor over USB.
Android reported an active 16 kHz `VOICE_RECOGNITION` input on the built-in
microphone in the sampled run. Both fixtures showed the English preview
on Zipformer in each run. For both mixed recordings, VoxLingua received
32,000 samples (2.000 s) at the end and reported Czech. Automatic Orukeet
committed the complete recording with two and one edits in 39 words,
6.010 and 5.961 s after Stop. The English controls stayed on Zipformer
and committed exactly in 1.146 and 1.075 s. Undo restored the original
text and caret in all four recordings.

The preceding acoustic attempt had also reached the English preview, but
the test read the routing log only after playback. The early route line
had already disappeared from the Huawei's 256 KiB log ring, though the
live host trace retained it. The test now observes the required line
during playback and keeps the text, route and Undo checks at Stop.

```powershell
adb -s DEVICE shell am instrument -w -e finalOpeningRecovery true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#checksTheEndingAfterRecoveringTheOpeningRoute' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Reporting an unavailable assignment found by the ending retry

On the offline USB-powered Huawei YAL-L21, both builds passed the same
pinned English and Czech PCM through final routing with VoxLingua. The
opening was English with no assignment. The four-second retry was Czech,
assigned to the absent Omnilingual ASR 300M INT8. Orukeet was installed and
selected as automatic fallback. The Preview 53 routing code returned
an Orukeet transcript. The fixed build reported the Czech assignment and
missing model. This check exercises native inference and the final routing
decision using file audio.

The JVM regression also checks the same assignment with fallback off and
confirms that automatic fallback remains available when both labels lack
an assignment. A separate routing case covers an opening model that
already supports the language detected at the end.

Use the pinned `files/parakeet-en.wav` and `files/parakeet-cs.wav`. Install
VoxLingua and Orukeet. Leave Omnilingual ASR 300M INT8 uninstalled.

```powershell
adb -s DEVICE shell am instrument -w -e missingEndingRoute true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#endingRetryReportsTheMissingAssignedModel' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Baseline and fixed debug app SHA-256 values were
`16a2b8b0dae4b18aecf18629ef8bbfa312fbc2b999603f6108ad23c71a4974c5` and
`d6044f10d2c1d267b8022022532ccbc83cbf0ddf273cc0442417e56c91620d9b`.

The fixed build also passed the floating microphone test in the native
editor with Gboard on the offline Huawei. Injected PCM reached the normal
Stop path, which detected English at the opening and Czech at the ending.
The localized error named Omnilingual ASR 300M INT8. The original text and
caret stayed intact, with no Undo offered. The next English recording in
the same field used automatic Orukeet, matched the reference and passed Undo.

```powershell
adb -s DEVICE shell am instrument -w -e missingEndingOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#reportsTheMissingEndingModelAndKeepsTheEditorReady' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Reusing the unchanged opening when the ending still needs routing

On 3 December 2026, the offline Huawei YAL-L21 ran the missing-model
editor test above with paced PCM replay and USB power. The test added an
installed German Orukeet assignment so preparation ran while recording.
English remained unassigned and Czech still pointed to the absent model.

| Build | Completed 10-second opening checks | Stop to missing-model message |
| --- | ---: | ---: |
| `b116763` | 2 | 933 ms |
| Reuse on identical samples | 1 | 590 ms |

The baseline checked the opening once before Stop and again afterward.
The new path reused the English label from the earlier check. Both builds
detected Czech on the same four-second ending and reported the unavailable
assignment. Both preserved the editor and caret, then inserted the exact
English control with automatic Orukeet and passed Undo. The new APK also
passed the native missing-model and VoxLingua slot-release checks. The JVM
test covers a saved unknown label and a changed opening sample, which
requires fresh detection.

Times are from one completed run per build. A second baseline attempt
stopped at Android accessibility service binding before recording.
The comparison measures the language checks and the observed error path
with the same replay. It does not measure microphone capture or battery use.
Baseline and new app APK SHA-256 values were
`53f22e51e6e2b46e145db57ff97eeb90a0172458fca31fb38c332e5ec061dd53` and
`71ec0e710ad565061069887dfbf514b573d3379ff3d9f86f70006c476a0418c0`.

```powershell
adb -s DEVICE shell am instrument -w -e missingEndingOverlay true -e missingEndingOpeningReuse candidate -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#reportsTheMissingEndingModelAndKeepsTheEditorReady' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For `b116763`, use the same test source built against that app and pass
`-e missingEndingOpeningReuse baseline`.

#### Acoustic Czech ending misclassified by VoxLingua

On 3 December 2026, two Huawei YAL-L21 captures used the pinned English
phrase three times, a 500 ms gap between passages, and the pinned Czech
ending at +10 dB. The speaker volume was 10 of 15. Android audio policy
showed active 16 kHz voice-recognition capture from the built-in microphone.
The app source matched `ff0a78d` and the phone stayed on USB power.

Both captures produced `en` in the opening and `hu` in the four-second
ending. Neither label had an assigned model, so automatic Orukeet committed
both recordings. The first run's strict test timed out waiting for the
missing-model message. The separate pinned PCM control returned `cs` and
passed the missing-model message, original text and caret, and subsequent
English insertion with Undo checks.

An in-memory comparison of the second capture reused the same ending
sample for every physical window. The digital windows ended at the end of
the boosted Czech source WAV.

| Window | Microphone capture | Digital Czech |
| --- | --- | --- |
| 3 s | `en` | `am` |
| 4 s | `hu` | `ha` |
| 5 s | `hu` | `sk` |
| 6 s | `sk` | `sk` |
| 7 s | `cs` | `sk` |
| 8 s | `cs` | `cs` |
| 9 s | `cs` | `sk` |
| 10 s | `cs` | `cs` |

For the strict acoustic reproduction, add `-e missingEndingMicrophone true`
to the command above. Disable cloud transcription and cleanup before both
variants and use an audible built-in speaker for the microphone run.

#### Trying eight seconds after an unmatched four-second ending

The paired Huawei test reused the same gated PCM for both policies. It
used the pinned English and Czech clips, plus the 24 pinned Slovak and
Slovenian controls from [the earlier comparison](#retrying-a-refused-route-and-testing-automatic-fallback).
Each of the 24 controls ran alone and after the same English opening. Two
additional controls used only the opposite language. Czech endings used
unity and +10 dB gain. The benchmark cut the source WAV at 2, 3, 4, 6, and
8 seconds and also used the entire 10.560-second clip.

| Inputs | Four-second retry | Four seconds, then eight if unmatched |
| --- | ---: | ---: |
| Correct Czech route with a short ending | 0/6 | 0/6 |
| Correct Czech route with a long ending | 5/6 | 6/6 |
| Correct English route with a short ending | 3/3 | 3/3 |
| Unconfigured controls assigned a route | 0/50 | 0/50 |

The complete boosted Czech ending gained one correct route. Forty additional
detector calls took a median of 248 ms, with a range of 247 to 268 ms. The timer
covers inference with the same loaded detector. The policy keeps any
route resolved from the opening or the four-second ending. If an assigned
model is missing, Selia reports it. Both unmatched windows lead back to the
original fallback decision.

Stage the same pinned `parakeet-en.wav`, `parakeet-cs.wav`, and
`routing-unconfigured` controls to repeat the digital comparison.

```powershell
adb -s DEVICE shell am instrument -w -e endingRetryLanguageChanges true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesEndingRetriesOnLanguageChanges' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The amplified PCM editor replay detected English at the opening, Slovak at
four seconds, and Czech at eight seconds. Selia identified the missing Czech
model, preserved the existing editor text and caret, then committed all 17
reference words from the next English recording with Orukeet. Undo restored
the original text and caret. Two speaker-to-microphone editor runs passed the
same checks with Czech resolved at four seconds. The Huawei stayed on USB.

Add `-e missingEndingAmplifiedPcm true` to the `missingEndingOverlay`
command above to exercise the eight-second path with the pinned replay.

#### Checking a short ending after a pause

Fixed windows can include earlier speech when the ending is short. After
both windows return unassigned languages, the new retry looks for a pause
after the opening, within the last six seconds of routing audio. It checks
the gated ending only if its routing span is at least two seconds. A match
uses the saved assignment. An unassigned result keeps the original fallback
decision. An earlier match skips the pause search.

A paired run on USB-powered Huawei YAL-L21 added 12 Czech FLEURS development
clips to the 65 inputs above. It appended the first three and four seconds of
each clip to the same English opening. It also appended the same durations of
the 24 Slovak and Slovenian controls, for 137 inputs in total.

| Inputs | Four and eight seconds | Additional check after a pause |
| --- | ---: | ---: |
| Short Czech endings from 12 clips | 17/24 | 19/24 |
| Short Czech endings from the original clip | 0/6 | 0/6 |
| Unconfigured controls assigned a route | 0/98 | 0/98 |

The two additional matches were three-second endings from
`cs-18396573793589802425.wav` and `cs-7207726747038356745.wav`. A repeat with
the production pause search returned the same labels and sample counts on
all 137 inputs. It ran 63 extra checks, with a median of 92 ms and a range
of 61 to 183 ms for the pause scan, gating, and inference on those inputs.
The probe uses public PCM and keeps the detector loaded. Speech from live
speakers and battery use remain unmeasured by this probe.

Stage `parakeet-en.wav`, `parakeet-cs.wav`, and `routing-unconfigured` as above.
Build `files/short-czech-endings` from `cs_cz` development data using the same
selection and conversion as the unconfigured controls. Exclude
`9393482181865594846.wav`, write original references, and verify manifest
SHA-256 `ca372ee5c90282f963e5615ef9cb0d501038e76eb646137e777bfcbe13f67dc6`.

```powershell
adb -s DEVICE shell am instrument -w -e endingRetryLanguageChanges true -e endingRetryAfterPause true -e endingRetryHoldoutSha256 ca372ee5c90282f963e5615ef9cb0d501038e76eb646137e777bfcbe13f67dc6 -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesEndingRetriesOnLanguageChanges' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The production editor replay used the three-second ending from
`cs-18396573793589802425.wav`. The opening returned English, the four-second
window Croatian, and the eight-second window English. The isolated ending
returned Czech. Selia reported the absent Czech model and preserved the
field and caret. The next English recording committed all 17 reference
words with automatic Orukeet, and Undo restored the field and caret. The
editor and native comparison tests both passed on the same APKs.
Add `-e missingEndingAfterPause true` to the `missingEndingOverlay` command
to repeat the editor test with the short Czech fixture.

#### Recovering a short mixed recording with an unassigned combined window

Preview 101 detected English at the start of the pinned English clip followed
by half a second of silence and the full `cs-7782946467346578194.wav` clip.
The final window returned Polish, which had no assignment, and the recording
was refused. Both live preview and unmatched-language fallback were off.
English was assigned to Zipformer and Czech to FastConformer. Language-change
fallback used Orukeet.

The short recovery checks up to three seconds after a pause beyond the known
opening. It requires a different configured language, confirmed speech, and
an installed Orukeet fallback. A missing assigned model is reported. If
the detector fails with a prepared model open, Stop can retry after releasing
the prepared model.

On the USB-powered Huawei YAL-L21, the paired native routing comparison
changed one of 115 choices. Orukeet was selected for 33 of 41 mixed inputs,
up from 32. All 74 controls kept their previous route or refusal. The
floating microphone PCM replay inserted all 28 words of the recovered
recording, matched a fresh decode of those samples, and restored the editor
and caret on Undo. The English control kept Zipformer.

To repeat the editor test, stage the pinned English and Czech clips and the
`short-czech-endings` fixtures above. Install Zipformer, FastConformer Czech,
VoxLingua, and Orukeet. Enable the service when the editor reports
`routed_overlay stage=waiting_for_service`. The external debug trace records
`short route ending language=cs opening=en` for the pinned PCM replay.

```powershell
adb -s DEVICE shell am instrument -w -e reverseRouteHandoffOverlay true -e handoffPreviewDisabled true -e handoffLanguageChangeFallback true -e routedCzechModel fastconformer-cs-ctc-int8 -e shortUnassignedHandoff true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalEnglishRouteReplacesTheOrukeetPreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For the 115 paired inputs, stage the `routing-unconfigured` controls too.
The audit exercises the real final route choice with native VoxLingua and
Silero. It stops before opening the selected speech recognizer for each row.

```powershell
adb -s DEVICE shell am instrument -w -e endingRetryLanguageChanges true -e lateTailRetryProbe true -e lateTailCzechManifestSha256 ca372ee5c90282f963e5615ef9cb0d501038e76eb646137e777bfcbe13f67dc6 -e finalRouteAudit true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesEndingRetriesOnLanguageChanges' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preserving Czech and English on either side of the final window

Two full Czech holdout clips followed by the pinned English phrase reached
the editor with one clause transcribed by the wrong model. The first
three seconds of `cs-7207726747038356745.wav` were labeled Croatian. The
ten-second check was unassigned, and the English suffix sent the whole
recording to Zipformer. For `cs-9897117587737804294.wav`, Czech was
identified, but only 1.94 seconds of speech-routing audio remained after
the ten-second window. FastConformer transcribed the entire recording.

With live preview off and Orukeet language-change fallback enabled, Selia
can now check the speech on both sides of a pause. This applies when a suffix
retry resolves an unassigned opening without a known prefix, or when the
confirmed opening has too little audio for a disjoint ending check. Both
configured languages and speech must be confirmed. A cached suffix must
lie entirely after the pause, and Silero checks the samples that supplied
its label.

The paired Huawei PCM editor run cut the two recordings from 14 and 17
word edits to 1 and 2. Both contained the English phrase and the Czech
clause in order. The editor matched a fresh decode of its captured PCM,
and Undo restored the text and caret. Stop to editor ready was 5,994 ms
and 5,025 ms with Orukeet, up from 3,745 ms and 1,124 ms.

In the native route audit, Orukeet was selected for 35 of 41 mixed inputs,
up from 33. All 110 controls kept their prior route or refusal. The controls
include 24 Slovak or Slovenian openings followed by English and 12 Czech
only recordings in addition to the earlier 74 controls. The six remaining
single-model choices used intentionally truncated Czech endings. The route
audit stops before ASR on each corpus input.

On the same Huawei with speaker playback through the microphone, the two
editor results had 1 and 3 word edits. The first run already recognized the
Czech prefix. The second exercised the pause check with FastConformer open.
Stop to editor ready was 5,566 ms and 5,192 ms. Both recordings supported
Undo. The phone was on USB.

Use the fixtures and settings above with the following commands. Omit
`routedPcmReplay` to play the same clips into the microphone.

```powershell
adb -s DEVICE shell am instrument -w -e reverseRouteHandoffOverlay true -e handoffPreviewDisabled true -e handoffLanguageChangeFallback true -e routedCzechModel fastconformer-cs-ctc-int8 -e shortReverseHandoff candidate -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#finalEnglishRouteReplacesTheOrukeetPreviewInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e endingRetryLanguageChanges true -e lateTailRetryProbe true -e lateTailCzechManifestSha256 ca372ee5c90282f963e5615ef9cb0d501038e76eb646137e777bfcbe13f67dc6 -e finalRouteAudit true -e reverseHandoffControls true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesEndingRetriesOnLanguageChanges' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Reporting an unavailable automatic fallback

The offline Huawei used an English-only Zipformer route and a separate
automatic Orukeet fallback. After saving the configuration, the test
temporarily hid Orukeet's readiness marker. The Czech speaker-to-microphone
recording led to an unmatched route. Selia identified Orukeet as the
unavailable fallback, kept the editor text and caret, and offered no Undo.
The next recording used the assigned English Zipformer route and matched
all 17 reference words. Undo restored the text and caret. The test
restored the readiness marker and saved settings. The phone was on USB.

The JVM case reproduces the previously missing model identity and covers
a known label, an unknown label and no label, alongside installed and
disabled fallback and an unavailable explicitly assigned model.

```powershell
adb -s DEVICE shell am instrument -w -e missingFallbackOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#namesTheUnavailableFallbackAndKeepsTheAssignedRouteReady' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Checking the ending with Orukeet already open

The offline Huawei used the same recordings and loaded Orukeet before final
routing to exercise the prepared recognizer path. The mixed recording's
opening selected the English route. The Preview 29 source build treated
that decision as complete, skipped the ending,
and transferred the recording to Zipformer. Its transcript had seven edits
in the 39-word reference. The updated route detected the Czech ending and
reused the open Orukeet recognizer in automatic mode. It retained `na úterý`
with two word edits. The all-English control returned `en` in both windows
and transferred to Zipformer, with zero word edits.

The 12.222 s instrumentation run also checked that a detector failure on
the ending leaves the warm path instead of committing the opening route.
The test calls the production routing and native decode functions with
fixture PCM. It does not cover the microphone, editor, physical memory
pressure, or unplugged power. The debug APK SHA-256 was
`8ab461d9a8886ae2573d770b8b0fb244eb39ad4e98b113ed270d7af21ea2401e`.

Add `-e finalOpeningWithOrukeet true` to the command above to exercise this
path. Install VoxLingua, Zipformer English and Orukeet.

#### Finding a Nemotron language pause with microphone offset

The ordinary speech gate already subtracted each frame's mean. The
separate pause scan for a confirmed language change used raw energy,
so constant offset above the RMS threshold hid the pause. It now
uses centered energy at the same threshold. VoxLingua must still
confirm the two languages around the pause before Nemotron can use
separate decoding windows. The focused JVM regression failed on the
old scan and passed after the change, including the uninterrupted
speech and disagreed-language controls.

On the offline Huawei YAL-L21, both builds ran local VoxLingua and
Nemotron on identical fixture PCM. Three copies of the pinned English
WAV preceded the pinned Czech WAV. The mixed recording included an
800 ms gap and the quiet lead in the Czech fixture. The second input
added a constant 0.02 of full scale to every sample. The speech gate
returned identical bounds for both inputs.

| Input | Prepared split before / after | Word edits before / after, 62 reference words |
| --- | --- | ---: |
| Original | Sample 216,320 in both builds | 4 / 4 |
| Offset | None / sample 216,320 | 5 / 4 |

Both builds chose automatic Nemotron and retained the English opening
and Czech ending anchors for both inputs. With the fix, the offset case
also made both adjacent-window checks, which returned English and Czech.
JUnit took 28.554 s and 29.188 s for the paired runs. The first attempt's
test assertion was restricted to the inserted silence, although the pause
also extended into the quiet Czech lead. The corrected test accounts for
both portions. This verifies native routing and decoding on fixture PCM
with a deliberately added offset. It does not measure live microphone
offset, field insertion, or unplugged battery use. The original APKs,
preferences and network settings were restored.

App debug APK SHA-256 before
`29c07da4d1072a34a3df170917d340691247f621775f29655d852a9490f2075d`,
after `2e0c04ecfcaab33c62226bd144573b9fbfb502f412d99aec6dbcbd3189811143`.
Test APK SHA-256
`c0f41ada6755a5b58fe8399c76a226c7064ae7d96f5803a47c0b59b240e92255`.

Install VoxLingua, Zipformer English, Orukeet and Nemotron. Stage the
pinned `files/parakeet-en.wav` and `files/parakeet-cs.wav`. Add
`-e nemotronOffsetSplit false` for the baseline.

```powershell
adb -s DEVICE shell am instrument -w -e nemotronOffsetPause true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#routesBothLanguagesAcrossAnOffsetPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Checking a short ending that overlaps the final language window

With live preview and language-change fallback enabled, VoxLingua can
check up to three seconds at the end when fewer than two seconds remain
after the normal final language window. The ending follows the confirmed
preview window, and the preview and final opening must agree on the same
streaming route. The existing two-second speech minimum and installed
route checks still apply. The unit regression covers a Czech switch,
English and unassigned endings, fallback off, and a recovered preview.

The paired test uses the pinned English clip twice, with a 250 ms gap
between copies and 400 ms before `cs-weekday.wav`. The source recording
has 13,440 samples (0.84 seconds) after the ten-second final window. The
all-English control uses two English clips with a one-second gap.

| Huawei speaker-to-microphone run | Mixed final route and edits | Mixed Stop to editor | English final route and edits | English Stop to editor |
| --- | --- | ---: | --- | ---: |
| Baseline | Zipformer, 7/39 | 1.144 s | Zipformer, 0/34 | 0.968 s |
| Candidate | Automatic Orukeet, 2/39 | 6.548 s | Zipformer, 0/34 | 1.054 s |

The candidate checked 48,000 ending samples in both captures. VoxLingua
reported Czech after the mixed recording's confirmed English opening.
Orukeet kept both language passages and ended with `na úterý`. The pure
English control reused its streaming result. Undo restored the text and
caret in all four captures. Android audio policy reported a 16 kHz
voice-recognition input during the baseline. Both runs used media volume
10 of 15, USB power, and no active default network. Each model saw a separate
microphone take. Spontaneous dictation and battery discharge remain unmeasured.

With identical PCM replayed through the recorder callback, the editor went
from 5 to 1 word edits out of 39. The mixed result took 1.011 s at baseline
and 6.250 s on the candidate. The English control stayed exact and took
0.918 s and 1.124 s, respectively. All four passed Undo. The candidate
passed 39,040 samples to the mixed ending check and 48,000 to the English
check. Baseline had no ending call.

The existing separate-window replay also passed. Its mixed tail stayed at
34,880 samples, automatic Orukeet made two edits in 39 words, and Zipformer
matched all 51 words in the English control. Undo passed in both recordings.

The baseline and candidate debug APK SHA-256 values were
`3cf5d6e131c611a192d88e77e43539cd7863223cf4a54f9b09e96d12d79a6f8c` and
`ef2fff480f7d08a49782584927b6370b5f5cb6027049824b4adc818703191802`.
The shared test APK SHA-256 was
`644a0cc3bc844da186b566d5905f36d6c5c1c0e8682badaf914e1ad8f668ffd0`.

For this pair, use `-e overlappingLateLanguageChange true` in place of
`-e shortLateLanguageChange true` in the [short language-change command](#short-language-changes-at-stop).

#### Keeping a short language change after preview overflow

Preview 44 lost the confirmed streaming route when the preview returned no
text after an overflow. Stop skipped the overlapping ending check and kept
Zipformer for a Czech ending. The fix keeps the confirmed route for language
detection and decodes the complete recording after overflow.

On the offline Huawei, the same test APK signaled overflow immediately after
Zipformer produced a nonblank preview. It replayed two English clips followed
by seconds 2.2 through 5.2 of the pinned Czech clip. The ordinary speech gate
left 20,160 samples (1.26 seconds) after the ten-second final opening. Preview
44 selected Zipformer. The fix classified the ending as Czech and selected
automatic Orukeet. It retained both English passages and the Czech opening
words `kácení bylo`. The English control stayed on Zipformer and matched all
34 normalized words on both builds. The focused JVM case also failed before
the fix and passed afterward.

The paired debug APK SHA-256 values were
`04c8dbcd63388df24977f0756e41e074bca2a7425a402a5dbc317b0f0d9269af` and
`dc8b9408e4eb9f2af7d098ef8599ce7c04007e70be9c8620b5c0e034983c8a40`.
The test ran native ASR and language detection with injected PCM and a
simulated overflow. It did not saturate the physical microphone queue.

A separate offline control on the fixed APK played the pinned English,
Czech and English clips through the Huawei speaker and microphone at media
volume 10 of 15. The app selected Zipformer, Parakeet TDT v3 and Zipformer.
All 45 normalized words matched and Undo restored the text and caret after
each recording. Both preference file hashes matched their starting values.

```powershell
adb -s DEVICE shell am instrument -w -e overlappingRouteOverflow true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#keepsTheConfirmedOpeningLanguageAfterStreamingPreviewOverflow' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```
Omit `-e routedPcmReplay true` for the microphone path.

#### Complete short Czech endings after English

Preview 103 sometimes classified a six-second ending as English because
that window still contained part of the preceding English phrase. The
recovery checks for a pause inside that ending. It switches to automatic
Orukeet only after VoxLingua identifies the two different configured
languages and Silero confirms speech on both sides. The language-change
fallback must be enabled. With live preview enabled, the check requires a
matching streaming opening.

On an offline Huawei YAL-L21 connected by USB, the paired native routing
probe appended 24 full FLEURS utterances to three copies of the pinned
17-word English phrase, separated by 500 ms. The utterances comprised
six each in Czech, English, Slovak and Slovenian, at original level and
with up to 10 dB gain capped at a 0.75 peak. Correct Czech fallback went
from 3/12 to 9/12. All 36 control variants kept their original route. The
median paired routing wall time increased by 73.5 ms across those 36 controls.
The probe stops at model selection and includes six additional truncated
inputs, scored separately from the full utterances. The two-second cuts
have no Czech speech and the three- and four-second cuts have less than
two seconds of Czech speech. All six kept the opening route. Three full
Czech variants still kept Zipformer because the pause-separated labels
were Georgian or Slovak.

The same physical phone replayed `cs-193624626168378395.wav` at its original
level through the floating mic service and wrote into the test editor.
The English opening stayed intact. The final normalized transcript lost
one Czech word on the candidate versus eleven Czech word edits on
Preview 103. Undo restored the text and caret. A fresh decode of the exact
captured PCM matched the inserted words on the candidate.

| Editor PCM replay | Preview 103 Stop to ready | Candidate Stop to ready | Word edits before and after |
| --- | ---: | ---: | ---: |
| Live preview off | 4.458 s | 6.853 s | 11 → 1 of 62 |
| Live preview on | 4.336 s | 6.642 s | 11 → 1 of 62 |

These are individual editor runs. The candidate runs used Orukeet to
decode the bilingual recording after Stop.

Stage the verified manifest and WAVs in `files/short-full-routing`,
alongside the pinned `files/parakeet-en.wav` and `files/parakeet-cs.wav`.
Use VoxLingua, Zipformer for English, FastConformer for Czech, and Orukeet
as the language-change fallback. Use this runner for the native route probe.

```powershell
adb -s DEVICE shell am instrument -w -e completeShortEndingsSha256 289bb5f0b31bf5614e14e710157666380f64b646ea71784ce630df6c0117b80b -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#routesCompleteShortEndingsAfterEnglish' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For the editor replay, select
`FloatingDictationPowerInstrumentedTest#finalEnglishRouteReplacesTheOrukeetPreviewInTheEditor`
with `-e reverseRouteHandoffOverlay true -e handoffLanguageChangeFallback true`,
`-e routedCzechModel fastconformer-cs-ctc-int8`, `-e routedPcmReplay true`,
`-e completeShortEndingEditor cs-193624626168378395.wav`,
`-e completeShortEndingUnity true`, and the same manifest digest. Set
`handoffPreviewDisabled` to `true` for the preview-off arm.

#### Recovering a short ending after local speech trimming

The final language check can have two seconds of audio available after
the opening window even when a fresh speech gate makes that ending
shorter. Selia Speak can check both sides of a pause when the ending is
too short. Both sides need enough speech and distinct configured
languages. The leading side must agree with the final opening check.
With live preview on, a matching streaming opening is also required.

An offline USB-powered Huawei YAL-L21 replayed two English clips and the
full eight-word Czech FLEURS utterance `cs-6672510053332439564.wav`
through the recorder into the same editor flow. The Czech clip was
attenuated by 3 dB. The input kept 32,320 samples after the opening, but
the local gate shortened that window to 31,680 samples. Both runs showed
English while dictation was active. Both live workers detected Czech and
suspended English preview when the language changed.

| Build | Final model | Word edits out of 42 | Stop to editor ready |
| --- | --- | ---: | ---: |
| Preview 105 source | Zipformer English | 8 | 3.783 s |
| Candidate | Orukeet automatic | 3 | 6.248 s |

Both runs retained all 34 English words. The candidate kept the Czech
ending `za čtyři roky` and matched a fresh decode of its exact captured
PCM and bounds. Undo restored the text and caret on both builds. A JVM
regression exercises the short gated window with preview on and off,
an unassigned language, and the absence of an early hint. The PCM replay
bypasses the acoustic path.

The two builds also ran the same 54-case native route probe. They used
the same detector labels and selected the same models for all 54
variants, including all 36 English, Slovak and Slovenian controls.
Both selected Orukeet for 9 of the 12 complete Czech endings in that
probe. It measures the routing decision before transcription.

Separate speaker-to-microphone takes at volume 10 of 15 each made eight
edits. The baseline's narrow ending was labeled Czech, then failed
speech confirmation. The candidate detected Czech and English across
the pause but still kept Zipformer. That acoustic check failed the
expected Orukeet assertion. The logged labels alone cannot identify
which speech confirmation rejected that take. Both original APKs and
the phone settings were restored.

Four follow-up acoustic captures used the same speaker level and fixture
with debug diagnostics. In one capture, the live two-second Czech window
passed Silero, but the Czech-labeled ending checked at Stop did not.
Zipformer committed all 34 English words and a garbled ending, with
eight edits across 42 reference words. In the other three captures,
Silero confirmed both sides of the pause and Stop selected Orukeet.
The editor still had five to eight edits.

Two of those Orukeet captures were decoded again from the same
in-memory microphone samples. Each decoder received the same interval
from the detected pause to the end of the decode bounds.

| Decoder | Czech edits in capture 1 | Czech edits in capture 2 |
| --- | ---: | ---: |
| Orukeet | 5/8 | 8/8 (empty) |
| FastConformer Czech | 3/8 | 3/8 |
| Parakeet TDT v3 | 5/8 | 5/8 |

Orukeet's separate English decode matched all 34 words in both captures.
The production editor output in capture 2 contained only the English
opening. Undo restored the text and caret. Stop to editor ready took
6.368 s and 6.300 s in these captures. These results isolate a decoder
failure after a successful language switch. The two captures share one
utterance. The wider digital comparison below still favors Orukeet
overall. These diagnostics left decoder selection unchanged. The runs used USB power,
and the original packages and phone settings were restored after testing.

Use the [short complete ending setup](#complete-short-czech-endings-after-english).
Set `completeShortEndingEditor` to `cs-6672510053332439564.wav` and add
`-e completeShortEndingTrimmedTail true`. Keep `routedPcmReplay` enabled
for matching PCM. Add `-e completeShortEndingBaseline true` on Preview 105.

#### Recovering a blank Czech clause from the assigned model

The final decoder can drop a Czech ending after routing has already
confirmed the language switch. When a matching streaming opening and
the pause check confirm both languages, Selia Speak can retry the Czech
ending with the assigned FastConformer model. The last Orukeet segment
must be blank, end at the confirmed sample, and start at either the
confirmed pause or the start of the gated ending. Selia closes Orukeet
before opening FastConformer and retries the actual blank segment.
A failed retry leaves the existing text available.

An offline Huawei YAL-L21 captured the same public English and Czech
fixtures through the speaker and microphone. On the baseline take,
Orukeet returned a blank segment for samples `153760..202559`. The
editor preserved the 34 English words and omitted all eight Czech
words. A separate FastConformer decode used that exact segment and
returned a Czech ending with three word edits.

On the candidate take, the native blank segment was
`153600..202239`. The app retried those samples and committed all
34 English words plus the recovered Czech ending. The editor matched a
fresh decode of the same captured segment, including `za čtyři roky`.
Undo restored the text and caret. Stop to editor ready was 6.351 s on
the baseline take and 7.382 s on the candidate take. These are separate
acoustic captures. The timings do not isolate the cost of the retry.

A matching PCM editor replay stayed at three edits in 42 words, matched
the fresh Orukeet decode, and passed Undo. The nonblank ending skipped
the retry. Three English microphone controls with a quiet hold or
noise stayed on Zipformer and matched every reference word. All runs
used USB power.

Use the short complete ending editor setup above with
`-e completeShortEndingTrimmedTail true`. For the microphone regression,
omit PCM replay and add `-e completeShortEndingAuditPause true` and
`-e completeShortEndingRescue true`. The strict test requires an actual
blank confirmed ending before it checks the exact recovered text.

The pause-start regression used `cs-6672510053332439564.wav` on the
offline Huawei with USB power. The released source and the candidate
both captured a blank Orukeet segment from `153280..201919`.
The confirmed pause was `153280`. The speech gate started the ending
later at `167040`. The released source omitted all eight Czech words.
The candidate retried the blank segment and committed all 34 introductory
English words plus a Czech ending with three edits. Stop to editor ready
was 5.745 and 7.053 seconds on the separate acoustic captures.

#### Confirming the same live speech after Stop

The live detector can confirm Czech on the first two seconds after a
pause. Stop can classify a later, more tightly cropped window as Czech
and still fail to confirm sustained speech in that crop. In this case,
Selia Speak checks that the live window matches the complete capture
sample for sample and lies wholly after the final pause. Stop requires
the same language label, checks speech on the matching window again,
and independently confirms the leading language and speech before
switching to Orukeet. A captured sample change, overflow, or a window
outside the final pause bounds rejects the live evidence.

On an offline Huawei YAL-L21, the paired editor test played the pinned
English and Czech clips through the speaker into the microphone. It ran
final recognition again on the same captured PCM with no live evidence.
That run used Zipformer and made eight edits in 42 reference words.
The editor committed Orukeet's result with six edits and all 34 English
words intact. Stop to editor ready took 6.328 s. Undo restored the text
and caret. The model still made errors in the recovered Czech ending.
Two other acoustic takes logged the live confirmation and five edits
each. The phone was powered by USB.

With the same Czech and English routes and the same Orukeet fallback,
an English control followed by silence and seeded noise stayed on
Zipformer and matched all 34 words. A full-window detector and speech
check passed on a different acoustic take that already selected Orukeet
through ordinary routing. The full-window alternative remains
unverified on a capture that needs the live confirmation.

Use the short complete ending editor setup above with
`-e completeShortEndingTrimmedTail true`. For the microphone comparison,
omit PCM replay and add `-e completeShortEndingAuditPause true` and
`-e completeShortEndingCompareLiveProof true`. The test requires the
live confirmation branch and an improvement over recognition of the
same PCM without that evidence.

#### Keeping the complete ending eligible for a retry

The two-second live window confirms the language. When it lies entirely
inside the final post-pause range, FastConformer can retry the full range
if it exactly matches a blank final Orukeet segment. A window that
crosses the range boundary can still confirm the route under the existing
checks, but it does not qualify the segment for a retry.

The JVM regression used a `152000..183999` live window. The previous
implementation offered that short range to the retry. The corrected
implementation offers the complete `149920..215999` ending. The
boundary-crossing control still selects Orukeet with no retry.

The same microphone test on the offline Huawei supplied matching live
Czech evidence and offered `152960..201919`, exactly the native last
segment. The editor kept all 34 English words and had five edits in the
42-word reference. Recognition of the same captured PCM without the
live evidence had eight edits. Undo restored the text and caret. The
English control with seeded trailing noise stayed on Zipformer with zero
edits. Orukeet returned words for the Czech segment on this take, so
FastConformer did not run. The phone was powered by USB.

#### Keeping quiet context after a language pause

On the same fixtures, the three-second Czech clip
`cs-3881166977906690356.wav` classified as Czech at both gains when given
whole to VoxLingua. The speech-gated post-pause window classified it as
Georgian at both gains. A window starting at the midpoint of the detected
pause and ending at the existing routing bound restored both Czech labels.
Using that window for every check would lose an existing Czech result.

An experimental retry kept the speech-gated result when the label had a
configured route. For an unassigned label, it tried the original samples
from the pause if that pause preceded the trimmed start. The configured
fallback and speech confirmation on both sides still governed the switch.
The candidate added at most one call in the disjoint ending branch.

On the offline Huawei with USB power, the same 54-case production route
probe improved from 9/12 to 11/12 correct complete Czech ending variants.
The two recovered variants come from the same utterance at different
gains. All 36 control routes and six truncation routes stayed unchanged.
Median paired route wall time increased by 36 ms across the 36 controls.
One full Czech variant still received a Slovak label in both windows.

The candidate reached Orukeet in the floating mic editor with live preview
and identical PCM. The English opening matched all 51 words. The Czech
ending had six edits in six reference words, and the editor test exceeded
its three-edit limit. The recording reached the editor 6.827 s after Stop.
Decoding the ending separately with Orukeet still had six edits at both
gains. FastConformer made five and four edits on the same post-pause
windows and four at each gain on the exact clip. Parakeet TDT v3 made six
edits at both gains. Whisper Base made six on both post-pause windows and
five at both gains on the exact clip.

| Decoder | Word edits on 12 post-pause endings | Word edits on 12 exact clips |
| --- | ---: | ---: |
| Orukeet | 31/102 | 43/102 |
| FastConformer Czech | 34/102 | 48/102 |
| Parakeet TDT v3 | 40/102 | 52/102 |
| Whisper Base | 86/102 | 91/102 |

Decoding the two sides independently with Orukeet gave the same total word
edits as whole-recording Orukeet on these samples. The runtime retry remains
experimental pending an improvement to the inserted transcript.

#### Comparing decoders on the same captured Czech endings

On an offline, USB-powered Huawei YAL-L21, the test played two copies of
the 17-word English phrase followed by each of the six complete Czech
FLEURS utterances at −3 dB. The gap between languages was 690 ms. Each
variant used the same microphone PCM or its matching digital input.
The test located the transition within 500 ms of its estimated midpoint.
Recordings stayed in memory. The log contains fixture names, counts,
language labels, selected models and timings.

| Decode variant | Digital word edits | Microphone word edits |
| --- | ---: | ---: |
| Whole Orukeet | 16/255 | 25/255 |
| Separate Orukeet decodes across the pause | 15/255 | 21/255 |
| Orukeet opening, FastConformer Czech ending | 16/255 | 16/255 |
| Orukeet ending from the pause | 17/51 | 22/51 |
| Same Orukeet ending with up to 6 dB gain | 16/51 | 24/51 |
| Speech-gated Orukeet ending | 20/51 | 30/51 |
| FastConformer ending from the pause | 16/51 | 16/51 |
| Speech-gated FastConformer ending | 19/51 | 23/51 |

All three full-recording variants preserved the 34 English words on all
12 inputs. On the six microphone captures, the two-model decode improved
four endings and added one edit each to two endings. The digital total
was unchanged, with two regressions. For the same microphone ranges from
the pause, median warmed decode time was 401 ms for Orukeet and 53 ms for
FastConformer. Model verification, opening and editor insertion are
outside those timings. The two-model timing in the log covers the Czech
decode only. The comparison leaves the production decoder policy unchanged.

The test also called the final route selector with a known English opening
and live preview off. It stopped before opening the selected model. Four
of six utterances reached Orukeet in each input mode. The same two remained
on English Zipformer. For `cs-17601571562489382698.wav`, VoxLingua labeled
the eligible narrow ending Slovak and the full post-pause utterance Czech
in both input modes. Silero confirmed speech in both ranges. For
`cs-3881166977906690356.wav`, the full post-pause label remained unassigned
in both input modes. This isolates a repeatable route miss and a separate
ambiguous label. It does not measure live editor behavior or false switches
on Slovak and Slovenian.

Stage the same 24-case manifest and WAVs as for the
[complete short ending probe](#complete-short-czech-endings-after-english).
Stage `files/parakeet-en.wav`, install the four models listed there, and
grant microphone permission. Use the built-in speaker. The recorded run
used media volume 10/15.

```powershell
adb -s DEVICE shell am instrument -w -e bilingualEndingAcousticSha256 289bb5f0b31bf5614e14e710157666380f64b646ea71784ce630df6c0117b80b -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesRecognizersOnCapturedBilingualEndings' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Four local decoders on matched Czech microphone audio

The Preview 110 source was also measured with Parakeet TDT v3 and Whisper
Small added to the same probe. Each model saw the same post-pause
samples for each source and fixture. Whisper Small and FastConformer
used a Czech hint. Orukeet and Parakeet used automatic recognition.

| Model | Digital word edits out of 51 | Microphone word edits out of 51 | Median microphone decode wall time | Median microphone process CPU |
| --- | ---: | ---: | ---: | ---: |
| Orukeet | 17 | 21 | 408 ms | 842 ms |
| FastConformer Czech | 16 | 18 | 53 ms | 108 ms |
| Parakeet TDT v3 | 18 | 26 | 759 ms | 759 ms |
| Whisper Small | 30 | 32 | 5,553 ms | 5,553 ms |

These are warmed ending decodes from one run, using fixed model order.
The times exclude model verification, loading and editor insertion.
Process CPU includes other threads in the app process. On the difficult
`cs-3881166977906690356.wav` microphone capture, FastConformer and Whisper
Small each matched one of six words. Orukeet and Parakeet matched zero.
Whisper Small matched two words on the digital input. All four models
still had errors on that utterance.

Combining the separate Orukeet opening with FastConformer kept all
34 English words and gave 18 edits across the 255 microphone reference
words. Whole-recording Orukeet gave 22. Two individual Czech endings
each gained an edit with FastConformer. The evidence supports keeping
the current production decoder selection while measuring more speakers.

With live preview off and a known English opening, the final selector
chose Orukeet for five of six digital inputs and three of six microphone
captures. In the new `cs-17601571562489382698.wav` microphone take, even
the diagnostic full post-pause window read Slovak. In the
`cs-6672510053332439564.wav` take, the narrow window was below the two-second
minimum and failed the speech check. The same fixture can route
differently across acoustic takes.

To reproduce the comparison, stage the base fixtures and models as
above, with Parakeet TDT v3 and Whisper Small also installed. Run the same
command with `-e bilingualEndingAlternates true`. The app uses the same
Whisper Small model files for ASR and language detection. The benchmark
uses the ASR catalog entry.

#### Recovering a short ending without an early language hint

With live preview off, Selia Speak can check both sides of the pause
when the final tail is too short and no earlier language hint is
available. For example, cleanup can keep the service from preparing a
speech model during recording. The two sides must independently have
confirmed speech and distinct configured languages. The leading
language must agree with the final opening window.

On the offline, USB-powered Huawei YAL-L21, the same six digital
English-to-Czech recordings selected Orukeet five times with an English
opening hint on both builds. Without the hint, the reference selected
Orukeet four times and the candidate five times. The change recovered
`cs-6672510053332439564.wav`, whose gated tail was 31,680 samples. Its
final route selection took 315 ms on the reference and 609 ms on the
candidate in these individual runs. The 18 digital English, Slovak and
Slovenian endings retained Zipformer English in both arms of both builds.
Six Czech-only digital controls retained FastConformer on both builds
with and without an early hint. The candidate's additional check on
`cs-3881166977906690356.wav` labeled its ending Georgian and kept the
Czech model.

The candidate selected Orukeet on four of six new speaker-to-microphone
Czech endings, with identical choices in its two hint arms. All 18
microphone controls retained English Zipformer. In the new take of
`cs-6672510053332439564.wav`, the narrow tail reached 32,000 samples
and VoxLingua labeled it Czech. Silero rejected that exact range and
accepted the wider post-pause range from the same capture. Stop still
kept Zipformer in both arms. These runs measure model selection before
transcription. Editor output and battery discharge remain unverified
for this change.

Use the [matched microphone probe](#comparing-decoders-on-the-same-captured-czech-endings)
with `-e bilingualEndingRoutingOnly true`. It checks that all configured
models are installed before capture and measures the same PCM with and
without an early hint. Add `-e routedPcmReplay true` to use the digital
inputs. For Czech-only controls, also stage `files/parakeet-cs.wav` and
set `-e bilingualEndingCzechOnly true`.

#### Recovering an empty Czech clause with live preview off

When both languages and the complete ending are confirmed, Selia can
retry an empty final Orukeet clause using the configured Czech
FastConformer model. The range of the empty clause must exactly match
the confirmed ending. The recognizers run in sequence. Routing
preparation carries the retry to Stop when the captured audio and
settings still match.

In an offline Huawei YAL-L21 test with live preview off, public
fixtures played through the speaker into the microphone. Both
languages were confirmed and Orukeet selected. The first take inserted
all 34 English words and omitted the eight-word Czech ending. In the
follow-up, FastConformer recovered five of the eight words and retained
all 34 English words. The empty clause and confirmed ending both
covered samples `154240..202879`. A separate FastConformer decode of
those same samples matched the actual editor text. Undo restored the
text and caret. Stop to editor ready was 6.969 s for the follow-up.
The English-with-noise control retained Zipformer and all 34 words.
The phone was connected to USB.

A JVM regression checks that preparation retains the complete Czech
retry span. The digital routing probe retained all 30 earlier route
decisions. An experimental earlier-pause recheck improved a separate
shifted microphone take from eight to five word edits on the same
capture. Independent speech confirmation failed in the additional
samples, so the recheck stayed experimental.

Use the [short complete ending setup](#complete-short-czech-endings-after-english).
Set `completeShortEndingEditor` to `cs-6672510053332439564.wav` and
enable `completeShortEndingTrimmedTail`, `completeShortEndingAuditPause`
and `handoffPreviewDisabled`. Add `-e completeShortEndingRescue true`
to require an empty final clause and verify the recovered text. A take
without the empty clause fails this assertion.

#### Restoring speech before a rejected final language window

VoxLingua can identify the ending's configured language in a narrow
window that lacks the beginning of the phrase.
When Silero rejects that window, Selia can check an overlapping,
longer ending from a pause. The longer ending must contain two complete
windows of a sustained Silero-confirmed speech run before the narrow
window starts. VoxLingua must identify the same language in both
endings. The leading language and its speech must also agree with the
opening check before the app switches to Orukeet.
When both gated windows start on the same sample, the wider check starts
at the confirmed pause. With live preview on, the streaming opening
must agree with the final opening choice before this check can run.

On the Huawei, the digital comparison kept all 26 decisions, including
the 18 English, Slovak and Slovenian controls and seeded noise. On the
same pinned Czech PCM, the earlier-onset check rejected a cutoff 1,023
samples after the first confirmed onset and accepted one at 1,024.
These checks use the native detector and stop before decoding.

For the 40 ms delayed Czech ending, paired native decodes of the same
microphone capture went from eight edits with Zipformer to four with
Orukeet. All 34 English words matched in the candidate. A 60 ms delayed
capture lacked sufficient earlier speech and kept Zipformer.

A separate editor take committed the Orukeet transcript with five edits
and all English words intact. Undo restored the text and caret. That
test failed when its log lookup missed the routing event that the
continuous trace recorded. A subsequent editor take kept Zipformer and
made eight edits. These editor takes were separate acoustic captures.
The phone was offline and connected to USB.

On a quieter microphone take, both energy windows started at sample
`170240`. The two-second window read Czech but failed sustained speech
confirmation. Starting at the confirmed pause at `153600` retained
enough early speech for Silero and still read Czech. Native replays of
identical PCM changed from Zipformer with eight edits to Orukeet with
five edits in 42 words, with preview on and off. All 34 English words
matched. With preview on, final recognition took 3.594 s before and
6.083 s after in those runs. These are final recognition timings.
A replay through the recorder and editor committed the same candidate
text in 6.720 s after Stop. Undo restored the text and caret.

The opt-in editor check uses the [short complete ending setup](#complete-short-czech-endings-after-english).
Set `completeShortEndingEditor` to `cs-6672510053332439564.wav` and
enable `completeShortEndingTrimmedTail`, `completeShortEndingAuditPause`,
`handoffPreviewDisabled` and `completeShortEndingCompareRestoredOnset`.
The probe adds 40 ms of silence before the Czech fixture. It checks the
editor and Undo, then compares the result with a final route and decode
on the same capture with earlier-onset recovery disabled. A microphone
take without enough earlier speech can keep the English route and fail
this targeted assertion.

#### Recovering a short ending with a quiet onset

With live preview off, the energy gate can clip a quiet beginning and
leave less than two seconds for VoxLingua. When both the final tail
and the ending after the pause are too short, Selia checks the original
post-pause samples with Silero. A sustained run must start at least two
complete Silero windows before the clipped onset and cross that onset
in the same run. The recovered range includes sustained speech and up
to 120 ms of padding at each end. It must still cover two seconds before
VoxLingua checks it. Both languages must match configured routes, and
Silero must confirm speech before the pause as well.

On the Huawei, the production pause in one speaker-to-microphone take
left 31,840 samples after the energy gate. Silero at 16× gain confirmed
a run beginning 1,088 samples before the clipped onset. Its first and
last sustained samples plus padding gave VoxLingua 34,048 samples,
which it identified as Czech. That diagnostic did not run the updated
final route on the same take.

The later speaker-to-microphone comparison did not recover an ending.
In both attenuated variants, Silero did not confirm a sustained run
across the clipped onset. Both variants kept the English route, and the
test failed its requirement to observe a restored microphone ending.

The paired native decode on the Huawei used identical PCM in each arm.
Both variants of the pinned Czech clip with an attenuated onset changed
from Zipformer to Orukeet when recovery was enabled. Silero widened
the 24,960-sample gated window to 36,096 samples in both. Word edits fell
from nine to six and from eight to seven, with all 34 introductory
English words preserved in both. The Czech endings still contained
errors. Seeded noise and a short Czech word followed by noise both
kept the English route. The separate comparison of 24 pinned Czech,
English, Slovak and Slovenian endings kept every original route. Both
comparisons ran offline with USB connected.

`SpeakSettingsTest` verifies the exact restored language window and
the range carried by prepared recognition for an empty-ending retry.
The retry keeps the original end of the ending. It still requires an
exact match to the empty Orukeet clause at decode time.

#### Finding the pause before an unassigned ending

The final language window can start inside a Czech phrase. Its label may
be unassigned even when the phrase from the preceding pause is Czech.
The longer retry can still include enough English to return English.
Selia Speak keeps the pause search inside the trimmed ending as the
first choice. If that search finds no pause and the first label had no
configured route, it also searches the preceding part of the final six
seconds. The route still requires two distinct configured languages and
confirmed speech on both sides.

On the offline USB-powered Huawei YAL-L21, the paired native route probe
used PCM with two English phrases, a 690 ms gap and a complete ending.
Six Czech endings were tested at three gains. Orukeet
was selected for 12/18 variants before the fix and 15/18 afterward. The
three changes came from the same utterance, `cs-17601571562489382698.wav`.
The original tail read Slovak. The longer retry read English or Polish.
The isolated post-pause range read Czech at all three gains. The other
75 routes stayed the same, including all 54 English, Slovak and
Slovenian controls and six truncated Czech inputs. The median paired
routing time grew by 12.5 ms on the 54 language controls and by 340 ms on
the three recovered variants. These timings stop at model selection.
All 54 variants with the three-phrase opening also retained their routes.

In the floating mic editor on the same Huawei, both builds replayed
the attenuated two-phrase input. Zipformer inserted all 34 English words
followed by a garbled ending, with nine edits in the 40-word reference.
The candidate committed Orukeet's bilingual decode with three edits.
It kept the English opening and three of the six Czech words exactly.
Undo restored the text and caret on both builds. A fresh decode of
the candidate's captured PCM matched the editor. Stop to editor ready
took 4.044 s on the baseline and 6.710 s on the candidate. These are
single PCM replay runs.

With the same fixture played through the Huawei speaker at media volume
10/15, the final check again changed from an unassigned Slovak label to
Czech and selected Orukeet. The editor kept the English opening and
ended in `ortodoxní křesťanství`. The output had four edits in 40 words,
so the microphone run exceeded the editor probe's three-edit limit.
Stop to editor ready took 6.533 s. The digital and microphone runs
used different PCM.

Use the [complete short ending probe](#complete-short-czech-endings-after-english)
with `-e completeShortEndingShortOpening true` for the two-phrase input.
The editor replay accepts the same flag with
`-e completeShortEndingEditor cs-17601571562489382698.wav`.

#### Polish endings outside the configured routes

The Preview 110 routing code retained English Zipformer in all 270
digital variants on the offline Huawei. The set used 45 Polish test
recordings covering 32 sentences, three playback gains, and both English
openings from the preceding probe. Automatic fallback for unassigned
languages was disabled. The Polish test stops when production routing
selects the final recognizer. It records that decision and the detector
scores for each window that contributed to it.

The closest Czech score in an ending window was 4.50 score units behind
the winning label, Slovenian. These controls check Polish readings that
the detector clearly ranked away from Czech. Near-tie decisions and
Polish-to-editor transcription remain unverified.

The Polish corpus comes from the FLEURS Polish test split at
`70bb2e84b976b7e960aa89f1c648e09c59f894dd`. Use the
[test metadata](https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/pl_pl/test.tsv)
and [audio archive](https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/pl_pl/audio/test.tar.gz).
Their SHA-256 digests are
`e7fe94fab2b204a863153a1ac1590606c2ee966c58e57b2778d9afe36206c521`
and `dad5fa1600b6c283b57af9b4c80aa8ddf29ed79393bfb7e7221914224ab9b638`.
Keep every row whose sixth field is 32,000 to 88,000 samples inclusive.
Sort by SHA-256 of the ASCII WAV filename. Convert each source with FFmpeg
9.0.2 using `-ar 16000 -ac 1 -c:a pcm_s16le -fflags +bitexact -flags:a +bitexact`
and prefix the output names with `pl-`. Use the same tab-separated manifest
format as the other corpora, with the NFC lowercase fourth metadata field
as the reference and an LF after every row. Stage it in
`files/polish-routing`, alongside `files/parakeet-en.wav`.
Use the same installed models as in the preceding routing probe.

```powershell
adb -s DEVICE shell am instrument -w -e polishEndingsSha256 d20e0c36ac3cf35aabe69eb67cb8f2003d9e68873e24db0fb6acf578a0f34ec3 -e completeShortEndingShortOpening true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#routesCompleteShortEndingsAfterEnglish' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `completeShortEndingShortOpening` for the three-phrase opening.

#### CPU work during mixed-language Stop

[Sherpa's CPU provider options](https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v1.13.6/sherpa-onnx/csrc/session.cc)
let Orukeet limit how long its ONNX Runtime workers spin while waiting for
work. The candidate uses a one-millisecond limit with exponential backoff
capped at eight. It uses the two-thread recognizer and the same weights and
graph optimizations as Preview 32.

On the offline Huawei YAL-L21, the opt-in spin probe reopened the same
verified model twice per setting, running its settings in forward and
reverse order. Four pinned clips covered English, Czech, an 11.45-second
mixed input and a 27.86-second mixed input. All eight results from the
production profile exactly matched the default, including punctuation
and reported language.

| Open and decode on Huawei | Default process CPU | Limited spinning process CPU |
| --- | ---: | ---: |
| 11.45-second mixed clip | 5.666 s | 5.418 s |
| 27.86-second mixed clip | 9.479 s | 8.996 s |

These are means of two runs. Process CPU includes other threads in the
app and does not measure battery discharge. Closing the recognizer and
writing the editor are outside these counters. The first open was slower
than subsequent opens, and sampled PSS after opening varied across runs.
The short mixed editor replay took 6.176 s on Preview 32 and 6.059 s
with the profile. Most of the difference came from file verification.
Both selected automatic Orukeet for the mixed recording, retained its
Czech ending and passed Undo. The English control stayed on Zipformer,
matched all 34 words and passed Undo.

On the candidate's speaker-to-microphone run, both passages matched all
39 reference words. Stop to editor took 6.089 s. The separate English
control remained exact and committed in 1.048 s. Undo restored the text
and caret in both recordings. These acoustic takes used volume 10 of 15,
USB power and no default network. The first attempt timed out before
Start with the accessibility service stuck in binding. Reinstalling the
same APKs and enabling the service after the editor opened restored the
test setup.

A separate run put a nonempty directory at the internal profile path
so the file could not be written. Both candidate-profile opens used the
default CPU options and returned exact results on all four clips.

The candidate debug APK SHA-256 was
`42da23985f252a71999be3eeb6ca8f6c597583776b17561cb4d30bd2f79e4a69`.
The shared instrumentation APK SHA-256 was
`caec861ed2bd024a5848a70fdf657aa73e636ce83e40f9968f319026ee496284`.

Other tested settings showed different tradeoffs. Disabling weight
prepacking moved time from opening to decoding and increased combined
process CPU on the short mixed clip. Turning off graph optimizations or
using only basic optimizations changed Czech words. Both settings were
left at their defaults.

Stage the three pinned fixtures `parakeet-en.wav`, `parakeet-cs.wav`
and `context-cleanup/cs-weekday.wav` in the app's `files` directory.
Run the probe with the installed Orukeet model. The same test with
`orukeetSessionProbe true` compares graph optimization and prepacking.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetSessionProbe spin -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#comparesOrukeetSessionInitialization' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

#### Opening a recognizer for each recording versus reuse

On the offline Huawei YAL-L21, the opt-in benchmark called the production
recognizers with the pinned `files/parakeet-en.wav` and `files/parakeet-cs.wav`.
It verified the installed models before timing. Each arm ran four independent
recognitions, using both languages with automatic Orukeet and English with
Zipformer. The arms ran in both orders. All 32 calls returned the same exact
text and reported language for each model and clip across both arms. Opening
the other model in the same process confirmed that closure released the slot.

| Model | Median wall time to result, reopen / reuse | Median process CPU to result, reopen / reuse | Process PSS after 5 s idle, reopen / reuse |
| --- | ---: | ---: | ---: |
| Orukeet | 3.653 / 1.014 s | 4.848 / 2.043 s | 885–947 / 966–982 MiB |
| Zipformer | 1.878 / 0.502 s | 1.878 / 0.507 s | 220–227 / 222–227 MiB |

Time medians exclude the first call in each arm and stop before model closure.
The first recording in each arm requires opening an engine. PSS is the entire
process at the second result in each arm after a five-second pause. It includes
memory left in the process after earlier allocations and is not peak memory or
a measurement of the model alone. The comparison used verified file audio on
USB power. It does not measure microphone capture, editor latency or discharge.
Production still releases the engine after dictation so the next route, model
trial or library operation can acquire the slot and file leases independently.

```powershell
adb -s DEVICE shell am instrument -w -e asrReuseProbe true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesRecognizerReuseAcrossDictations' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakAsrBench:I '*:S'
```

#### Preserving the opening in the live preview

The routed streaming recognizer now also receives up to two seconds of
captured audio before the language window. JVM tests compare the exact
sample sequences for both windows and check that the first unread chunk
is still available. The tests include a quiet opening after long silence
and chunks that straddle frame boundaries.

On the same Huawei, the old APK above failed the tightened overlay test
on the English opening before Stop. The final text and Undo passed. With
APK `929e36cdeb036a2ecc6c35280d788718a599fcf57660f29e3b85d547f1b6c5be`,
Zipformer included the three checked English words once at the start of
the live preview in both runs. Orukeet retained that opening after Stop
and matched all 11 Czech words. Undo restored the text and caret.
The strict assertion passed on the repeat.

The first visible preview arrived at 8.30 s on the old APK and at 8.37
and 8.42 s on the updated APK, measured from the start tap. Stop to
commit took 6.69 s on the old APK and 6.86 and 6.99 s on the updated one.
These are individual speaker-to-microphone runs on USB with no default
network. The same `routeHandoffOverlay` command above reproduces the check.

The separate English, Czech, English control selected Zipformer, Orukeet
and Zipformer on both APKs. Both English recordings matched all 17 reference
words on each APK. Czech had one word edit out of 11 on each. The old APK
passed the last-word check and the updated one missed it. Earlier
[routed recordings](#czech-and-english-routing-through-the-floating-microphone)
also showed this Czech ending error. These were separate captures, so the
frequency of the error remains unmeasured. Preference hashes matched
before and after the runs.

#### Isolating the missed Czech opening in Nemotron

Three offline runs used the same joined fixture, the Czech language hint,
and the production Nemotron decoder on the USB-powered Huawei. Each run
decoded the digital fixture and two captures from the phone's speaker.
Within each capture, the joined and Czech-only decodes used the same samples
from the pause through the gated end. The last two runs also attenuated those
samples by 10 dB for a third decode with identical bounds.

| Final run | Joined input | Czech section | Czech section at −10 dB |
| --- | ---: | ---: | ---: |
| Digital fixture | 3 | 3 | 2 |
| Microphone 1 | 4 | 4 | 3 |
| Microphone 2 | 3 | 3 | 3 |

The table reports the minimum word edits between the 11 Czech reference words
and any suffix of the transcript.
All nine decodes kept `rozhodnutí soudu`. Only the quieter digital input
returned `kácení bylo`. Removing the English opening recovered zero Czech
openings. The error also occurred before editor insertion on the digital
input. These results cover one phrase. The volume adjustment was applied to
the recorded samples, after the effects of the speaker and microphone.
Microphone samples stayed in memory and the test logged counts and phrase
matches.

Stage the same two pinned fixtures, install Nemotron, grant microphone access,
and use audible built-in speaker playback. The test requires no change to
saved dictation settings or accessibility access.

```powershell
adb -s DEVICE shell am instrument -w -e nemotronHandoffAudit true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesNemotronHandoffWithTheSameCzechAudioAlone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakQA:I '*:S'
```

#### Czech corpus with and without an English opening

On Huawei YAL-L21 over USB and with no default network, the test replayed
the same twelve Czech FLEURS test sentences used in the catalog comparison.
It appended each speech-gated clip to the pinned English opening and pause
from the handoff test. The direct decode used the identical Czech samples
and end boundary. The Czech-only manifest SHA-256 was
`1bf90b934b0948cde4ae6b6e1f124f316d50c1ee717e5dfc9a8eb7e019694698`.

| Detector | Prefix | Final Czech | Final English | Final unconfigured label for Czech + English |
| --- | --- | ---: | ---: | ---: |
| Whisper Base | English | 6/12 | 2/12 | 4/12 |
| VoxLingua107 INT8 | English | 10/12 | 2/12 | 0/12 |

Both detectors received the production routing windows for their model.
The table records labels for this constructed workload, with Czech as the
intended final route.

| Nemotron input | Word edits against 190 Czech reference words | First two Czech words present | Total loaded decode time |
| --- | ---: | ---: | ---: |
| Direct, Czech hint | 73 | 1/12 | 51.62 s |
| Joined, Czech hint | 71 | 1/12 | 70.06 s |
| Direct, Automatic | 73 | 1/12 | 51.78 s |
| Joined, Automatic | 71 | 1/12 | 70.31 s |

The score takes the minimum edits over transcript suffixes. The first-two-
words check requires the exact reference pair somewhere in the output. The
same clip supplied that pair in all four arms. With a Czech hint, adding
English increased edits on four clips, reduced them on four, and tied on four.
These results show Czech recognition errors in both direct and joined audio.
Full recording and editor checks use the separate dashboard and overlay tests.

Stage the pinned `files/asr-fixture.wav` and only the Czech half of the ASR
benchmark under `files/asr-benchmark`. Install Nemotron, Whisper Base language
detection, and VoxLingua.

```powershell
adb -s DEVICE shell am instrument -w -e nemotronCzechCorpus true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesNemotronCzechWithAndWithoutAnEnglishOpening' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakAsrBench:I '*:S'
```

#### Detector choice for the Czech + English preset

With both detectors installed and neither selected, the same dashboard
test saved Whisper Base on the baseline APK and VoxLingua on the updated
APK. The preset showed the selected detector before it saved the routes.
The device test kept the default speech model and the existing German route.
JVM coverage checks incompatible route languages and rejects a stale choice
when the detector is removed or a different compatible choice is saved.

On the updated Huawei APK with no default network, the phone's speaker
and microphone supplied Czech, English and Czech to the persisted VoxLingua
routes. The selected models were Orukeet, Zipformer and Orukeet. Word edits
were 1/11, 0/17 and 0/11. The final recognition path took 4.85, 2.43 and 4.77 s.
These measurements start after recording and the speech gate. The test reads
saved settings and runs recognition without the floating editor.

The same updated APK (`830edb3296e448da7a22d908cb97604e7ecbf940c3e2123ef815aeb22773b2f7`)
kept an explicitly selected Whisper Base detector through the preset and
activity recreation. Prerecorded Czech, English and Czech selected the same
three recognizers with 1/11, 0/17 and 1/11 edits. Both runs restored the
original preference files byte for byte.

Use completed onboarding, the pinned Czech and English fixtures, and installed
Orukeet, Zipformer, and VoxLingua. Keep the floating microphone service disabled.

```powershell
adb -s DEVICE shell am instrument -w -e savedRoutingCheck true -e savedRoutingMicrophone true -e class 'cz.localvoice.app.DashboardInstrumentedTest#savedModelSelectionsAndLanguageRoutesDriveNativeDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Gemma 4 E2B as the default cleanup model

These checks ran on 8 December 2026 on the Huawei YAL-L21 with Android 10,
LiteRT-LM 0.19.0 on GPU and USB power. The model is the pinned
[Gemma 4 E2B export](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/2e12bfd869b2962984f97a1f2a26807316d534cc)
`gemma-4-E2B-it.litertlm`, 2,588,147,712 bytes, SHA-256
`181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`,
under Apache-2.0.

#### Where short edits spend their time

LiteRT-LM reports token counts and rates when `-e cleanupBenchmark true`
enables its benchmark flag. On four short edits Qwen3 1.7B prefilled 1,024 to
1,474 tokens at 74 to 91 tokens per second. The first token arrived after
11.4 to 20.2 s. It then decoded 11 to 16 tokens at 4.5 to 8.6 tokens per
second. The fixed instructions and examples account for 985 of those tokens.

A clone of a conversation with that prefix already processed answered the
first edit in 3.5 s instead of 15.4 s. The process then died during the next
clone at about 3.2 GiB of sampled PSS, with both 4,096 and 2,048 token
contexts. At 2,048 tokens the second clone took 10.3 s to first text and
8.8 s of process CPU. The device logs gave no native crash.

Gemma survived the same clone probe, with and without speculative decoding.
Its four cloned edits matched the fresh outputs and finished in 1.7 to 5.9 s
instead of 7.8 to 11.6 s, with sampled PSS up to 3.18 GB. A production
build then cloned one processed prompt for every edit in the 13-case
contextual suite. The first eight edits matched and took 5.7 to 8.0 s, but
each used 4.0 to 6.1 s of process CPU, against about 1 to 2 s fresh. The
ninth returned a response the parser rejected, although the same case passes
with fresh conversations. Cloning stays out of the app.

Gemma prefilled the same kind of requests at 126 to 180 tokens per second.
With `SpeculativeDecodingMode.ON` its decode rate rose from 7.6 to 8.3 tokens
per second to 7.8 to 13.8 tokens per second, with the largest gain on long
outputs. All 10 staged cases kept the same output length and word edits.
The two-section Czech passage took 63.5 s instead
of 97.6 s, with 29.4 s instead of 53.9 s of process CPU. The app turns
speculative decoding on for Gemma only.

#### Accuracy against Qwen3 1.7B

| Check | Qwen3 1.7B | Gemma 4 E2B |
| --- | ---: | ---: |
| 963-character Czech passage, word edits against 152 words | 102 | 0 |
| 80-word English homophone passage, word edits | 1 | 0 |
| 11 short retraction, literal and dialogue cases | 10 | 11 |
| 13 independent contextual repair cases | 9 | 12 |

The passage rows for Qwen come from [Fidelity of long passages](#fidelity-of-long-passages).
The short and contextual rows ran on the same build. Gemma kept "Forget
the old printer, the new one works fine." unchanged; Qwen cut it to its
second clause. Both missed `plamene` to `pramene`. In the contextual suite
Gemma took 8.0 to 17.9 s per case. Qwen ran right after on a warmer phone and
took 13.4 to 41.0 s.

Gemma needed its own prompt variant. It has no `/no_think` switch. Each
intermediate variant failed one check: without the exact-quote rule from the
Qwen3 0.6B variant `/stop` lost its slash, the shared retraction wording kept
`napiš jen` in the result, and without one example of a non-command
"Never mind" the sentence "Never mind the rain, we will still go." lost its
opening. That variant passed all 24 checks in the full suite, including
three held-out retraction cases. A rule telling Gemma not to repeat
`draft_tail` had no effect and was removed, as was a later example of a
continuation append. Gemma still repeats the visible draft in a
continuation append; the existing echo handling keeps only the new section.

That handling first required the response to equal the draft plus the
unchanged new speech. An echo that also corrected the new section did not
match, so the whole visible draft was appended a second time. A JVM
regression reproduced the duplicate. The editor now drops the visible tail
whenever an automatic continuation starts or ends with it. The rest goes
through the usual shortening checks, unless the spoken section itself
repeats the tail. On the Huawei the long Czech passage still had 0 word edits
in both modes after Gemma echoed all 894 visible characters. A local probe
changed `sklad` to `slad` in the last section. Gemma echoed it without the
correction, so the device did not reproduce an echo with a correction.

Through the floating microphone Orukeet wrote the retraction as separate
sentences: "Tell him I will be late. Actually, never mind. Just say okay."
Gemma returned "Just say okay." One more example with a sentence-split
retraction fixed it. The full suite then passed all 30 checks, including
English and Czech sentence-split cases, and the contextual suite again
passed 12 of 13 with the same `plamene` miss.

GPU initialization took 59 to 62 s with an empty cache and 5.3 to 6.9 s with
it, compared with 12.6 to 12.8 s for Qwen. The app now prepares the selected
cleanup model after its download or when it is selected, while the app is
visible, behind the same process-wide lock that dictation cleanup uses. A
failed preparation shows an error on the model, and Remove waits until
preparation ends. Speculative decoding stays off on the untested CPU
fallback. In the app, Qwen3 0.6B was removed and downloaded
again over Wi-Fi in 51 s. The row then showed the preparation notice, the
298 MB weight cache and 3.6 MB program cache appeared, and the notice
cleared. A later engine start from that cache took 6.2 s. Sampled process PSS peaked at
3.04 GiB, close to the 3.09 to 3.19 GiB measured for Qwen3 1.7B. Gemma therefore uses the same rule
as Qwen3 1.7B: below 6 GiB of RAM, Orukeet, Nemotron and Parakeet Unified
start cleanup after Stop.

#### Through the floating microphone

The fixtures `raw-english-restart.wav` and `raw-english-scratch.wav` were
regenerated with Microsoft David Desktop and matched their pinned hashes.
With Orukeet and cleanup after Stop, Orukeet heard "Wr exactly the words
cancel the appointment." Gemma returned `cancel the appointment`. The
external editor committed it and Undo restored the field. Cleanup started
6.4 s after the tap, verified the model in 1.6 s, initialized in 5.0 s
and edited in 9.8 s.

A new pinned fixture, `raw-english-never-mind.wav`, says "Tell him I will
be late. Actually, never mind, just say OK." with the same voice and format
(SHA-256 `a422737c4fd4a9f3968a3c2bfa9da32d586efe9b943b22071ed034d02c575dfe`).
With Orukeet and cleanup after Stop, the external editor committed `okay`
and Undo restored the field. Cleanup started 10.3 s after the tap, the engine
initialized in 6.5 s and the edit took 10.6 s. Zipformer heard the ending as
"just say, o King", so that run stopped at the correction check.

The Czech fixture `raw-czech-never-mind.wav` is Microsoft Jakub (WinRT,
mono 16 kHz PCM16) reading "Napiš mu, že přijdu pozdě. Vlastně nic, napiš
jen OK." (SHA-256 `62fd029266963a442bb17629f801cd3e85ebee1e1bd5e9f2d523f737305ce0fa`).
The older `cs-restart.wav` could not be reproduced: the current Jakub voice
produced a 6.2 s file with a different hash. Orukeet's live phrases heard
the ending as "Napi się Nok", but its decode after Stop was "Napiš mu, že
přijdu pozdě. Vlastně nic, napiš jen ok." Gemma returned `OK`, the external
editor committed it and Undo restored the field. Cleanup started 9.1 s after
the tap, initialized in 5.6 s and edited in 10.8 s. Use
`-e externalNeverMind cs` with the same Orukeet command.

With Zipformer and live cleanup, the recognizer heard "Right exactly. The
words cancel the appointment". Gemma kept that text, so the live correction
check timed out. Qwen3 1.7B had turned the same fixture into the command
result in earlier runs. For the scratch fixture Zipformer heard "The report
is due to Morrow Scratch that only right reading" and the test stopped at
its raw-text check. Gemma returned "only right reading". Both failures start
with recognition errors in the synthetic voice.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesFullPassageCleanupFidelity' -e cleanupFidelityProbe true -e semanticModel gemma-4-e2b-editing -e cleanupSpeculative on com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' -e contextualCleanup true -e contextualAll true -e semanticModel gemma-4-e2b-editing com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e externalLiveCleanup true -e routedPcmReplay true -e externalCleanupTiming true -e externalSpeechModel orukeet-v0-1-0-int8 -e externalCleanupAfterStop true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#revisesAnExternalEditorBeforeStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Add `-e externalNeverMind true` to the editor command and stage
`files/raw-english-never-mind.wav` for the retraction fixture.
Add `-e cleanupFidelitySelfCorrection true` to the first command for the short
cases only. Add `-e cleanupBenchmark true` to log token counts and rates, and
`-e cleanupPrefillProbe true` to the phase probe below for the clone test; `-e cleanupSpeculative on` applies there too.
On this Huawei, enable the accessibility service a few seconds after starting
an editor test; a service enabled before the run can stay in the binding state.

### Qwen cleanup latency phases on Huawei

An opt-in probe runs four fixed Czech and English edits on the LiteRT-LM
GPU backend with the production conversation settings and parser. It measures
model verification and initialization once per process, then conversation
creation, time to the first text callback, and time until generation returns.
It also records process CPU time. The first text callback is native JSON output.
The probe uses the app's normal model cache and bypasses CPU fallback.
It compares the applied result with its expected text, allowing a final period.

The first comparison used one run per model and prompt, with the phone on USB.
The first Qwen3 1.7B run spent 1.47 s verifying the model and 12.65 s
initializing the engine. Qwen3 0.6B took 0.58 s and 9.24 s respectively.
In a repeat with the same 1.7B settings, initialization took 23.39 s.
Creating a 1.7B conversation took 5–51 ms. The first text arrived after a
median of 11.64 s across the four edits, compared with 4.48 s for Qwen3 0.6B.
A rewritten prompt cut the 1.7B median to 8.55 s. Both attempts
with that shorter prompt on 0.6B left the original Monday sentence in place
and appended the correction to Friday.

Removing only the two duplicate examples kept the expected result in all four
edits on both models. The median time to first text was effectively unchanged
at 11.69 s on 1.7B and 4.48 s on 0.6B. Another experiment cloned a prefilled
conversation on 1.7B. Its first edit took longer and Android reported that the
test process died during the run. The cause was unavailable in the captured
logs. The app keeps the original prompt and opens a fresh conversation for
each edit.

The final probe passed all four cases on both models, including uppercase
`OK` for the Czech reset. A separate Qwen3 1.7B run on the same build received
the native cancellation callback before returning. The bridge joined after
117 ms when cancelled after first text and after 148 ms at submission.

A later Qwen3 1.7B control on Huawei ran all four fresh conversations and
passed three assertions. It left the spoken discard instruction in the
result for the long draft. Two attempts that kept a prefilled conversation
resident during the fresh trials ended before the first timing row. In the
revised probe, all fresh conversations close before prefill. That run finished
four fresh edits, prefilled 949 tokens in 136 ms, and timed the first cloned
edit before Android reported process death during the remaining trials.
First text on the same Czech edit took 12.10 s fresh and 13.46 s cloned.
The run ended before checking output parity, and the device logs gave no
cause for the process death. Add `-e cleanupPrefillProbe true` to reproduce
the separate fresh and clone groups.
[LiteRT-LM 0.19.0 conversation implementation](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.19.0/runtime/conversation/conversation.cc#L929-L959)

These small controlled inputs exercise text cleanup. The measurement covers
neither keyboard insertion nor battery discharge.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#measuresGpuCleanupPhases' -e cleanupPhaseProbe true -e semanticModel qwen3-17b-editing com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

#### GPU memory with a smaller cleanup context

Huawei YAL-L21 ran the same four synthetic edits with Qwen3 1.7B, the
production prompt and greedy decoding. Each run used a fresh process, USB
power, no active default network and a separate compiled cache for its context
size. The order was 4,096 then 2,048 tokens with empty caches, followed by
2,048 then 4,096 with the populated caches. This controls the app-owned cache
state. The operating system's file cache was left in place.

| Cache and context | Peak sampled process PSS | GPU initialization | First text, median of three short edits | All four edits, generation wall / process CPU |
| --- | ---: | ---: | ---: | ---: |
| Empty, 4,096 | 3.09 GiB | 29.597 s | 11.534 s | 61.736 / 7.026 s |
| Empty, 2,048 | 2.64 GiB | 21.863 s | 10.975 s | 58.143 / 6.782 s |
| Populated, 4,096 | 3.19 GiB | 12.924 s | 11.526 s | 61.818 / 7.050 s |
| Populated, 2,048 | 2.68 GiB | 12.146 s | 10.964 s | 58.199 / 6.951 s |

`dumpsys meminfo -s PID` sampled the process about every two seconds.
It includes graphics PSS. The in-process `Debug.getPss()` readings at
initialization describe a different counter. The peak difference was
460 MiB with empty caches and 522 MiB with populated caches. Timings exclude
file verification. Each mode's compiled cache occupied about 826 MiB.

All four applied-output hashes matched on every run. Three of the four text
checks met their expected result. The Czech reset with the long prior draft
missed in both modes. The probe applies the first response directly. The
production whole-draft path also asks the model to confirm a reset. The
context limit covers input and output tokens. The trials establish parity
for the supplied inputs, including a long tail paired with a short command.
Production retains 4,096 tokens for full-sized chunks, tails and responses.
The probe measures cleanup in isolation under USB power. [LiteRT-LM 0.19.0 context settings](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.19.0/kotlin/java/com/google/ai/edge/litertlm/Config.kt)

The debug APK SHA-256 was
`5563ce03867e290a6a966cf98cbec779af1db24334f17866babfe10b3b7ff0ab`.
The test APK SHA-256 was
`20765f4b4a72ae1dfdf6e29071bb7cd72d3e6d25391c8f57da42c5718f897b02`.
All four JUnit invocations completed and the original APKs and settings
were verified after the test. Use `cleanupContextWindow` in both modes so
each uses the isolated cache and logs output hashes and expected-match flags.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#measuresGpuCleanupPhases' -e cleanupPhaseProbe true -e cleanupContextWindow 2048 -e semanticModel qwen3-17b-editing com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Full dictation with a nearly full draft tail

The paired Qwen3 1.7B probe on Huawei YAL-L21 used the production prompt,
request limits and `SemanticDraft.edit` response handling at both context
sizes. It used synthetic Czech passages, one fresh process and empty
compiled cache per size, USB power, and no active default network. Each
request contained nearly 1,000 UTF-8 bytes of the old tail and nearly
1,000 bytes of new speech. The cases expect an edit to the visible tail
or a literal append. An earlier prefix lies outside the visible tail.

| Case and input size | 4,096 tokens | 2,048 tokens |
| --- | --- | --- |
| Change a room number and add a passage, 994 / 961 bytes | Complete new passage. The edited prior text failed exact comparison. 2,165 tokens, 71.305 s. | Reached 2,048 tokens. Edit validation rejected the response after 54.992 s. |
| Append 80 identifiers literally, 993 / 983 bytes | Exact original draft and all 80 identifiers in order. 3,416 tokens, 138.435 s. | Native call failed after 27 ms with no occupied tokens reported. |

Times start before the first conversation and include response handling.
Token counts are the highest final position reported by any conversation
for that case. The first 2,048-token case reached the configured limit.
The second logged `LiteRtLmJniException` and an observed token count of
zero. The probe did not identify a native stop reason for that call.
Both runs completed. Exact output checks and failures are in the
`full_case` rows. The larger window can complete edits that need more
than 2,048 tokens, including the exact literal append in this run.
Production uses 4,096 tokens. [LiteRT-LM context handling](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.19.0/runtime/conversation/conversation.cc#L77-L96)

Debug APK SHA-256 `5563ce03867e290a6a966cf98cbec779af1db24334f17866babfe10b3b7ff0ab`.
Test APK SHA-256 `754592cb1eb4c9ea4c355e89a8a6c09683209fac5d21e8e6009569865599b3b1`.
The original APKs and settings were verified after restoration. The probe
uses text input. Microphone, editor insertion and battery discharge are
separate checks.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#measuresGpuCleanupPhases' -e cleanupPhaseProbe true -e cleanupFullContext true -e cleanupContextWindow 4096 -e semanticModel qwen3-17b-editing com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Repeat with `cleanupContextWindow` set to `2048`.

#### GPU cache when switching cleanup models

Qwen3 1.7B and 0.6B both install a file named `model.litertlm`.
LiteRT-LM 0.19.0 looks for a cache identified by the model file's metadata.
On a miss it removes stale files in that directory by model basename and
cache suffix. A shared cache directory can therefore lose a model's compiled
program and weights when the other model starts. The updated engine puts
each model's compiled files in its own Android cache directory.
[LiteRT-LM 0.19.0 cache lookup and cleanup](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.19.0/runtime/executor/executor_settings_base.cc#L396-L482)

The probe starts with an empty app-owned test cache for each build and runs
Qwen3 1.7B, 0.6B, 1.7B and 0.6B in separate processes. It checks the installed
model before timing initialization and runs the same Czech reset after each
open. The result compares the exact generated text by SHA-256 and checks
whether the model change removed or rewrote the other model's GPU cache files.
The two builds use the same instrumentation APK and production cleanup engine.

On Huawei YAL-L21 with no default network and USB attached, every switch
with the shared cache removed the other model's two GPU cache files.
The updated build retained all four files with the same sizes and modification
times on both return visits. The two model caches totaled 1,166,990,544 bytes.
Each table cell contains one observation per build.

| Model and measurement | Shared cache | Per-model cache |
| --- | ---: | ---: |
| Qwen3 1.7B first initialization | 28.264 s | 27.938 s |
| Qwen3 1.7B initialization after switching back | 22.295 s | 12.502 s |
| Qwen3 1.7B initialization through edit after switching back | 35.694 s | 26.048 s |
| Qwen3 0.6B first initialization | 9.438 s | 9.208 s |
| Qwen3 0.6B initialization after switching back | 9.279 s | 6.083 s |
| Qwen3 0.6B initialization through edit after switching back | 17.413 s | 14.291 s |

Both builds produced the same exact text per model in all eight runs.
Qwen3 1.7B returned `OK`. Qwen3 0.6B left the spoken reset in the draft.
File verification ran before the timer. These measurements cover the native
cleanup path on supplied text. Editor insertion and battery use were outside
the probe. Teardown restored both original APKs, radios and preferences.

Baseline debug APK SHA-256
`4b674458f0152db7c08778ded8d3bf9e251f42e533415c8f71a7fff4c3eff297`.
Updated debug APK SHA-256
`48d43a9877168450697e9639f92cedf1b6b8d0e1906126ba6d88c515e9a67a3c`.

```powershell
adb -s DEVICE shell am instrument -w -e cleanupSwitchCache isolated -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#measuresCleanupModelSwitchInitialization' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

Repeat with model IDs `qwen3-06b-editing`, `qwen3-17b-editing` and
`qwen3-06b-editing` in that order, keeping the same test cache between
invocations. Use `cleanupSwitchCache shared` on the baseline APK.
Android may evict either cache. After an upgrade, each model rebuilds its
cache in the new directory on first use. Legacy cache files are still
reclaimable by Android.

#### Recovering an echoed whole-draft replacement

On Huawei YAL-L21 with USB power and no default network, Qwen3 1.7B returned
`replace_draft` with the entire Czech spoken instruction, including the
words asking to discard the draft. The request contained the bounded tail
of a long draft. A fresh conversation with the same utterance and an empty
draft returned `replace_draft` with exactly `hotovo`. Native generation took
23.53 s with the tail and 12.79 s without it.

The first fix retried once when a whole-draft replacement echoed the full
spoken input and there was an existing draft. That retry required another
whole-draft replacement with different, nonblank text. An unconfirmed final
edit follows the existing editor rollback and explicit Copy flow.

On the revised debug APK (SHA-256
`21c6d0bab5cbcffd9727e2426a7f262692277eba4bbe21ade4919a4d4ba13230`),
the installed Qwen3 1.7B passed all eight edit cases. The Czech
long-draft case returned exactly `hotovo` in 35.72 s through
`SemanticEngine.editDraft`. These tests supplied text directly to the
editing engine.

Qwen3 0.6B failed the first English correction assertion and stopped its
suite. A separate direct GPU run with the same draft and utterance
returned `append` with `The meeting is at six.`, retaining the prior
sentence about five. The new retry checks only whole-draft replacements.

```powershell
adb -s DEVICE shell am instrument -w -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#installedLocalModelAppliesCorrectionsAndRespectsLiteralCommands' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Distinguishing a correction from additional dictation

On the USB-powered Huawei YAL-L21 with no default network, eight fixed Czech
and English text requests used a nonempty existing draft. Four requests
corrected a time or day, two added a separate sentence, and two dictated
literal words resembling a correction. The test required the expected edit
operation and text, with exact wording for quoted text. Qwen3 0.6B ran
each prompt variant against the production prompt on the same GPU engine.
Case order alternated which prompt ran first. Wall time covers opening,
generating and closing the conversation with the model already loaded.

| Qwen3 0.6B prompt | Correct edits | Median edit time |
| --- | ---: | ---: |
| Production across the three paired runs | 5 of 8 per run | 5.42 to 6.00 s |
| Move the existing correction example to the end | 4 of 8 | 5.38 s |
| Add correction and append examples | 4 of 8 | 7.51 s |
| Shorter instructions with the same contrast examples | 2 of 8 | 3.99 s |

Production preserved all four append and literal controls and corrected one
of the four time or day changes in each run. None of the variants corrected
the reported meeting time case. The extra examples fixed the English date
change and changed the casing and punctuation of a Czech literal. The
shorter variant rejected a valid Czech addition. A separate decision-only
prompt labeled all eight requests as corrections, including the four append
and literal controls. Its 2.87 s median measures classification alone.
The test changes apply only to instrumentation.

Qwen3 1.7B with the production prompt matched 6 of 8 cases at a median
of 13.83 s. It handled all four corrections, the English addition and
the English literal. For the Czech addition about a film it returned
`replace_tail` with only the new sentence. For the Czech literal it
returned `replace_tail` with a modified time for the existing meeting.
The application combines this operation with the unseen portion of the
draft. In both short fixtures the entire prior draft was visible, so
applying the response would replace it. The probe measured the raw
responses against fixed text inputs.

```powershell
adb -s DEVICE shell am instrument -w -e semanticModel qwen3-06b-editing -e tailCorrectionComparison recent -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesTailCorrectionWithIntentionalAppend' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

Use `contrast`, `focused`, or `decision` in place of `recent` to repeat
the other probes. Use `production` with `-e semanticModel qwen3-17b-editing`
for the larger model. Read the `matched` field in each row to evaluate the
operation and text.

#### Protecting existing text during additions and quotations

The Huawei ran the same eight requests on Qwen3 1.7B with the `preserve`
prompt. That variant adds an instruction to preserve the previous text and
two Czech examples with a nonempty draft, one for an addition and one for
quoted words. It matched 6 of 8 cases at a median of 17.55 s by returning
`append` for both of the original Czech failures. It classified the genuine
Czech time correction as an addition and the English quotation as a
whole-draft replacement.

The `balanced` variant adds a Czech example of a short correction and says
that a correction can omit the subject. It matched 6 of 8 cases at a median
of 21.29 s. All four real corrections and both additions matched. It
classified the English quotation as a whole-draft replacement and the
Czech quotation as a tail replacement. The separate `decision` prompt on
Qwen3 1.7B labeled all eight inputs as corrections, including the four
additions and quotations. Its median classification time was 7.74 s.
These results cover model responses to fixed texts on USB power with no
default network.

The `paired_literal` variant uses the `balanced` instructions and gives
the English quotation example an existing draft to preserve. It matched
all eight cases at a median of 20.23 s (19.17 to 36.89 s). The original
Qwen3 1.7B prompt matched six in a separate run with a median of 13.83 s.
These are text-to-edit timings with the model loaded. They exclude audio
capture and field insertion.

A separate six-case set exercises automatic Czech, exact `/stop` in both
languages, an English addition with the same time, and a Czech addition to
a draft that exceeds the visible tail. `paired_literal` matched three of
six with a median of 23.41 s. Both literal commands and the English addition
matched. Automatic Czech duplicated an existing sentence on append. Production
also matched three of six, with a median of 13.28 s. It handled that addition
but classified the English literal `/stop` as `replace_draft`; the text was
correct and applying that operation would erase the existing draft. Both
prompts returned only a fragment for the automatic Czech correction and
selected `replace_tail` for the long Czech addition. Applying these responses
would remove earlier text from the visible tail. The candidate introduced a
new duplication and the application keeps the current production prompt.

Use `preserve`, `balanced`, or `paired_literal` as `tailCorrectionComparison`
with `-e semanticModel qwen3-17b-editing` to repeat these runs. Add
`-e tailCorrectionHoldout true` to use the six new cases with either
`production` or `paired_literal`.

#### Checking destructive edits before applying them

The native `SemanticEngine.editDraft` test reproduced the literal `/stop`
failure with an installed Qwen3 1.7B on the USB-powered Huawei and no default
network. The method returned only `/stop` after 12.66 s. The expected result
was `Please keep the current draft. /stop`.

When there is an existing draft and the model proposes a whole-draft
replacement, the engine now checks the same utterance in a fresh conversation
with an empty draft. An append result preserves the preceding draft when both
responses agree on nonblank text distinct from the utterance. An agreed reset
keeps the original presentation, with one optional terminal period allowed
when comparing the two results. An echoed reset still requires a nonblank
replacement from the fresh conversation. Other disagreements or whitespace-only
replacements use the existing rollback and explicit Copy flow. Both responses
can still agree on the wrong scope of a reset, such as a restart within a single
utterance. The check also leaves the separate `replace_tail` operation unchanged.

The final debug APK (SHA-256
`4b278b043cfd49ba844f11e04a74ad745c9cfd96566e0fbdcd18b7e17bae2c9f`)
passed all nine native edit cases on Huawei with Qwen3 1.7B. The literal
`/stop` preserved the prior sentence and took 25.35 s. The long English and
Czech reset cases took 42.61 and 67.67 s and returned `OK` and `hotovo`.
The same suite covers one time correction, one in-utterance restart and one
literal-command control per language. These are text-to-edit timings from
a single run. Microphone capture, field insertion and battery discharge
are outside this measurement.

#### Comparing a shorter reset confirmation

On the USB-powered Huawei with no default network, the same loaded Qwen3 1.7B
compared the current prompt with a shorter prompt about the scope of a reset.
Each pair used the same synthetic text and an empty draft. Prompt order
alternated between cases. Times include opening, generating and closing a
fresh conversation.

| Prompt | Correct operation and text | Median |
| --- | ---: | ---: |
| Current | 4 of 7 | 13.23 s |
| Shorter | 3 of 7 | 7.37 s |

Both prompts handled the two genuine resets with replacements and the English
literal `/stop`. The shorter prompt classified the Czech literal `/stop` as
`replace_draft`. It used the unsupported operation name `replace` for the
English restart limited to the current utterance. Both prompts missed the
Czech scoped restart and returned text for the clear-only request. The app
keeps the current confirmation prompt.

The same two scoped restarts also ran through the current prompt with older,
unrelated invoice text in the draft. In both languages, the model returned
`replace_tail` containing only text about the new delivery. Applying either
response would lose the invoice sentence. The existing confirmation checks
only `replace_draft`, so it would not run in these cases. This probe inspects
raw responses and supplies text directly to the model.

```powershell
adb -s DEVICE shell am instrument -w -e draftConfirmationScope true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesWholeDraftConfirmationScope' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

Read the `draft_confirmation` rows for model results. JUnit completion checks
that the probe ran.

#### Reviewing a substantially shortened draft tail

A JVM regression test gives `SemanticDraft.edit` a long draft tail and a
model response that replaces it with a short paraphrase of new speech. The
previous policy applied the replacement without flagging it. The candidate
flags it for review, so the existing editor flow keeps the recognized
transcript and offers **Use shorter edit**. Controls cover a date correction,
removal of one sentence, and a valid correction after a draft prefix outside
the model's visible tail. The regression test supplies the model response.

#### Comparing edits with an exact target

The paired Huawei probe used the installed Qwen3 1.7B with USB power and no
default network. Both arms applied the model responses through
`SemanticDraft.edit`, including the existing whole-draft confirmation.
The experimental prompt requested an exact, unique `source` substring for
changes to older text. The probe rejected missing or repeated sources and
preserved everything outside a matched substring. It alternated prompt order
between cases on the same loaded engine.

| Prompt | Correct final draft | Median edit time |
| --- | ---: | ---: |
| Current | 4 of 8 | 15.37 s |
| Exact substring | 3 of 8 | 23.71 s |

Both scoped restarts reproduced the loss of the older invoice sentence under
the current prompt. The experimental replies targeted words found only in the
new utterance, so both were rejected. An actual English time correction changed
only `five` to `six`, preserving the earlier sentence about the laptop. The
Czech time correction tried to target the new word `šest`. The experimental
prompt also regressed the Czech literal `/stop` and the Czech long-draft reset.
Those failures rule out adopting this variant.

```powershell
adb -s DEVICE shell am instrument -w -e targetedDraftEdits true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesTargetedDraftEdits' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

Read the `targeted_edit` rows for accuracy. The inputs are synthetic texts,
and the times cover draft editing through the model. JUnit completion checks
that the probe ran.

#### Checking proposed tail replacements

Two more probes ran the same Qwen3 1.7B on Huawei YAL-L21 with USB connected
and no default network. Both used the production prompt first and ran a
separate check only when it proposed replacing a nonempty draft tail. The
first check could approve the replacement or return an addition. The second
could return an addition or target an exact, unique phrase in the prior
draft. Only that phrase would be changed.

| Case | Production | Approval check | Exact phrase check |
| --- | --- | --- | --- |
| English restart within the new utterance | Dropped the invoice sentence | Correct | Rejected an inexact target for the invoice sentence |
| Czech restart within the new utterance | Dropped the invoice sentence | Dropped the invoice sentence | Rejected a target present only in the new utterance |
| English correction of a prior meeting time | Dropped the laptop sentence | Dropped the laptop sentence | Correct |
| Czech correction of a prior meeting time | Dropped the preparation sentence | Dropped the preparation sentence | Correct |

For these four cases, median edit time with an initialized engine was 13.92 s
in production, 22.69 s with approval, and 28.77 s with the exact phrase check.
Each figure summarizes four distinct inputs in a single run of that path.
The two literal `/stop` controls matched exactly in the production and
approval paths. The approval path also returned the requested replacement
for both whole-draft reset controls. These runs evaluated the checks in isolation.

```powershell
adb -s DEVICE shell am instrument -w -e tailReplacementGuard true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesTargetedDraftEdits' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
adb -s DEVICE shell am instrument -w -e tailReplacementGuard span -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesTargetedDraftEdits' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

Read `matched` and `result` in the logged rows. The exact phrase probe runs
only the four cases above and reports a rejected edit with an empty result.
These probes use supplied text and do not exercise editor insertion.

#### Distinguishing a new sentence from an earlier correction

The next local recovery check saw only the current utterance. It could recover
a new passage when the proposed replacement agreed with the speaker's final
wording. On the same offline Huawei with Qwen3 1.7B, the prototype matched all
four results above. The two scoped restarts took 34.86 s and 38.46 s with an
initialized engine. The two exact prior corrections took 26.12 s and 27.37 s.
After restoring the previous app build, the retained probe again matched all
four results. The restarts took 66.39 s and 51.56 s, and the prior corrections
took 26.16 s and 27.30 s.

An integration through `SemanticEngine.editDraft` reproduced those four
results and both short time corrections. Its first implementation kept the
old meeting time alongside the corrected time in a compound utterance. A
follow-up matched six of nine exact results. It rejected the compound
utterance with the new sentence last, omitted the new sentence when it came
first, and duplicated `Monday.` in a single-word correction. The candidate
was removed from the app's editing path. The runs used supplied text, no
default network, and a USB-powered Huawei YAL-L21. They did not test
microphone capture, editor insertion, or power draw.

The compound probe inspected the model's first response with the same draft
and both utterance orders. With the addition last, the first response
replaced the tail with only the passport sentence. With the addition first,
it returned only the corrected meeting time. The exact phrase check could
recover the preceding laptop sentence in the second case, but the passport
instruction was already missing from the proposal. The first case's
inexact source phrase was rejected. Neither order produced the complete
expected draft. A later check that depends on the primary proposal cannot
recover information that proposal does not contain.

```powershell
adb -s DEVICE shell am instrument -w -e tailReplacementGuard recover -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesTargetedDraftEdits' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
adb -s DEVICE shell am instrument -w -e tailReplacementGuard compound -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesTargetedDraftEdits' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

#### Separate correction and addition in one response

With Qwen3 1.7B on the same offline Huawei, the probe requested a source
phrase, its replacement, and a separate addition directly from the original
utterance. It matched two of eight expected drafts exactly. Both compound
English cases preserved the requested content, with one missing period. Both
compound Czech cases lost the new sentence and kept the old date. The exact
source check rejected two self-corrections where the target existed only in
the current utterance. The literal `/stop` was preserved.

Providing individual sentences and explaining which requests belong in the
addition produced three exact matches. The Czech case with the additional
sentence first then passed. One English correction targeted the new time in
place of the original time, and the other Czech case repeated the correction
in place of the addition. A separate trial requested one role per sentence.
Its four-field response exceeded the parser's three-field limit, so it had no
valid applied-result score. Raw responses still showed wrong prior targets
and reversed edit and copy roles. Dictation keeps the existing editing path.

```powershell
adb -s DEVICE shell am instrument -w -e separateDraftActions true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#measuresSeparateCorrectionAndAddition' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
adb -s DEVICE shell am instrument -w -e separateDraftActions true -e separateDraftPassages true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#measuresSeparateCorrectionAndAddition' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

### Cancelling obsolete live cleanup at Stop

The paired probe on Huawei YAL-L21 used the same Qwen3 1.7B weights and GPU
configuration with USB power and no default network. It submitted a changed
final transcript after the first output from a controlled long preview. It
checks the native terminal outcome, the order of both edits and publication
of only the final `OK`.

| Measurement | Previous APK | Cancel obsolete preview |
| --- | ---: | ---: |
| Native preview termination after final submission | 13.838 s | 0.120 s |
| Process CPU from final submission to preview termination | 6.946 s | 0.036 s |
| Final edit queue time | 13.851 s | 0.134 s |
| Final submission to cleaned text | 26.503 s | 12.791 s |

The original run finished the obsolete preview normally and failed the
cancellation assertion. The candidate received the native cancellation
callback and passed. These are one run per APK from the existing queue
through LiteRT-LM. The controlled preview is a long generation prompt. The
timings cover neither microphone capture nor insertion through accessibility.
Process CPU is measured for the whole app during the indicated interval.
The candidate APK SHA-256 was
`c3eb9f7c79f175f2228e271af55c47be3fe196ddda54f4b2e1e5830d9ebe72e2`.

On that APK the separate native bridge regression passed cancellation after
the first streamed text and immediately after submission. In a 33.125-second
Zipformer replay with Qwen3 1.7B, the final correction produced `O K` in both
builds. The strict `OK` check still fails for this combination.

The candidate passed the same paced PCM replay with Nemotron and Qwen3 0.6B.
The in-memory editor received 54 raw updates and three cleanup publications.
The result was `OK` with the surrounding text and caret preserved. The
simulated Stop to final text took 7.611 s. This test supplies the final spoken
correction as text after ASR.

```powershell
adb -s DEVICE shell am instrument -w -e staleCleanupProbe true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#finalCleanupCancelsAnObsoleteNativePreview' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Cancelling an incompatible edit during recording

The paired Huawei YAL-L21 test used Qwen3 1.7B on the GPU with USB power
and no default network. After the first text callback from a synthetic
English dictation, it submitted a revised transcript to the live worker.
The first words changed, so the first edit could no longer update the
draft. Both builds used the same production prompt and weights. Runs
started at thermal status 0 in baseline, candidate, candidate, baseline
order. Times start at the revised submission and exclude model loading.

| Measurement across two runs per build | Baseline | Cancel during recording |
| --- | ---: | ---: |
| First edit terminated | 5.828–5.866 s | 0.100–0.110 s |
| Process CPU until first edit terminated | 2.930–2.953 s | 0.040–0.052 s |
| Revised edit started | 5.854–5.883 s | 0.114 s |
| Revised result published | 18.446–18.484 s | 12.716–12.758 s |

Both candidate runs received native cancellation before the revised edit
started. Each published only `OK` while the worker was open for previews,
then reused the same edit when the identical transcript was submitted at
Stop. The JVM regression fails on the previous worker because the revised
preview cannot start while the old edit is suspended. The existing controls
still cover exact append, Stop and Cancel. These timings end at the worker's
publication callback. They do not measure writing to an Android editor.

The separate external-editor check stopped before recording on both
builds. Android showed the accessibility service enabled and still binding,
with no bound service. Launching the candidate app before the test did not
clear that condition. Both builds also ran the existing 33.125-second
Nemotron replay with Qwen3 0.6B. The final correction returned
`unsupported` in both runs, so that replay did not provide an editor
latency comparison. The original APKs and settings were verified after
restoration. All device tests used USB power.

Baseline and candidate debug APK SHA-256 values were
`5563ce03867e290a6a966cf98cbec779af1db24334f17866babfe10b3b7ff0ab`
and `358098e14e658034c4a8b7d9cf4bee1d0e24dc6fcca14baab752405a80a031ab`.
Use `baseline` on the prior app and `candidate` on the new app.

```powershell
adb -s DEVICE shell am instrument -w -e staleLiveCleanupProbe candidate -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#finalCleanupCancelsAnObsoleteNativePreview' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Rapid revisions during live cleanup

When a changed hypothesis cancels an active preview edit, the worker allows
up to 320 ms after cancellation drains for newer hypotheses to replace the
queued preview. The initial preview has no extra wait. Stop, final submission
and cancellation wake the wait immediately. Final cleanup still edits the
final transcript or reuses its exact text and language match.

The Huawei YAL-L21 test used a loaded Qwen3 1.7B GPU engine and synthetic
English text on USB power. It offered an incompatible intermediate revision,
waited for the first native edit's terminal callback, then offered the latest
revision 160 ms later. Both arms used the same APK, weights and production
prompt. Only the revision wait differed. Runs alternated in baseline,
candidate, candidate, baseline order. Times start at the intermediate offer.

| Measurement | No revision wait | 320 ms revision window |
| --- | ---: | ---: |
| Intermediate edits started per run | 1 | 0 |
| Latest edit started | 0.297 s, 11.612 s | 0.356 s, 0.455 s |
| Latest edit published | 24.191–24.374 s | 12.997–13.087 s |
| App process CPU through publication | 1.053–1.136 s | 0.814–0.839 s |

All four runs published `OK` before Stop and reused the result for an
identical final request, ignoring optional terminal punctuation in the
assertion. The timings cover text delivered to the worker. They exclude
engine initialization, microphone capture, editor writes and battery draw.
A single incompatible revision can still incur the bounded wait. The
original app and instrumentation APKs and settings were verified after
restoration.

The JVM regression failed without the wait because a third edit started.
It passed with the wait, and a separate test verified final submission
across Stop with a deliberately long revision window.

The debug APK SHA-256 was
`e245cf0f7e0d15b2c80eedad02efa0cb8595fe76f7a2996adb5321a158187080`.
The test APK SHA-256 was
`1a521bef11789756ba5cc50dcc5738d7a5af72d1f548fda7feef1f69e651c1a1`.

```powershell
adb -s DEVICE shell am instrument -w -e staleLiveCleanupProbe candidate -e cleanupRevisionBurst candidate -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#finalCleanupCancelsAnObsoleteNativePreview' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Set `cleanupRevisionBurst` to `baseline` to repeat the no-wait arm.

### Orukeet latency and language switching on Huawei

The 671,476,984-byte Orukeet INT8 model ran on the Huawei YAL-L21, Android 10,
using the same pinned English and Czech clips as the automatic recognition test.
One SHA-256 check took 0.864 s during the thread comparison. The verified
session reopened six native recognizers without starting another SHA-256 check.
The repository tests separately cover cancellation after lease acquisition and
rejection of a damaged file at the next verification.

The thread comparison loaded one recognizer at a time in order 1, 2, 4, 4, 2, 1.
Figures are the median of two runs at each setting. The phone was powered by USB.

| Threads | English decode | Czech decode | English process CPU | Czech process CPU |
| --- | ---: | ---: | ---: | ---: |
| 1 | 696 ms | 1,897 ms | 700 ms | 1,903 ms |
| 2 | 405 ms | 1,073 ms | 841 ms | 2,222 ms |
| 4 | 334 ms | 877 ms | 1,462 ms | 3,845 ms |

The production path uses two threads on devices with at least two available
processors. Both 3.845 s English and 10.560 s Czech outputs matched their word
references at all three settings. Full output was identical between thread
settings. One synthetic clip joins the two recordings with a 400 ms gap. That
clip had 11 word edits out of 28 reference words at every setting. Running the
two languages in separate utterances has stronger evidence than switching
within one utterance.

On the final build, Orukeet in automatic mode loaded in 2.80 s, then decoded
the complete English and Czech clips in 0.40 s and 1.09 s respectively. Using
Whisper Base first, the production final-routing code selected installed Orukeet
for Czech, English and Czech in three consecutive tests. Recognition took
6.38 s, 5.84 s and 6.28 s from entry to final routing. The trimmed Czech
clip differed by one word in both repetitions. The English clip matched.
These durations exclude recording, keyboard insertion and optional text cleanup.
Process CPU is not a battery measurement.

In the English acoustic test, the phone played the public clip through its
speaker. Orukeet recognized the expected phrase fragments in 5.220 s of audio
from the real microphone. Decoding took 0.482 s after opening the model. Media
volume was restored to its previous value. This test bypasses the floating
microphone control and keyboard insertion.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetCpuThreadComparison' -e orukeetThreadProbe true com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#installedLanguageDetectorSwitchesBetweenCzechAndEnglishRoutes' -e detectorModel whisper-base-lid -e routeCzechModel orukeet-v0-1-0-int8 -e routeEnglishModel orukeet-v0-1-0-int8 com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#phoneMicrophoneCapturesThePublicPhraseFromItsSpeaker' -e acousticLoopback true -e acousticModel orukeet-v0-1-0-int8 com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Three threads on a longer bilingual input

On the Huawei, the thread probe ran the 62-word late-handoff fixture through
the production Orukeet decoder with two and three threads. Three English
passages separated by 1.3-second gaps precede the Czech passage at +10 dB.
The probe uses the speech gate's decoder range and reopens the model for
each trial. The order was 2, 3, 3, 2, 2, 3, 3, 2. Verification took 771 ms
once. These are medians of four trials per thread count.

| Phase | Two threads | Three threads |
| --- | ---: | ---: |
| Native model open | 2,543 ms | 2,549 ms |
| English decode | 406 ms | 370 ms |
| Czech decode | 1,067 ms | 1,024 ms |
| Bilingual decode | 2,628 ms | 2,416 ms |
| Bilingual decode, process CPU | 5,554 ms | 8,013 ms |

Both counts returned identical results for every trial. The two single-language
clips matched their references. The bilingual transcript had one edit in 62
words. The third thread saved about 0.21 s on the bilingual decode and used 44%
more process CPU during that phase. Opening the model still took about 2.55 s.
The production default stays at two threads. The test decoded pinned PCM on USB
with no default network. It skipped the microphone, detector and editor.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetThreadProbe true -e orukeetHandoffThreads true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetCpuThreadComparison' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Long Parakeet dictation with a biased pause

The duration-limited chunker now ranks candidate frames by energy around
their own mean. The JVM regression places a constant offset of either
sign in a known quiet frame. The old chunker picked a voiced frame at
sample 319,840. The candidate kept the split at sample 256,160.

On the offline Huawei YAL-L21, the paired native Parakeet v3 probe joined
four English passages and the pinned Czech passage, with an 800 ms pause
between languages. It added either no offset or a constant offset of
±0.03125 of full scale to the pause. The input, model files and search
settings matched between builds. With either offset the old build chose
14.310 s, before the pause at 16.140 to 16.940 s, and made eight word edits.
The candidate chose 16.930 s and matched all 79 reference words for all
three inputs. The no-offset control also matched all words on the old build.
The paired test APK SHA-256 was
`460e7fb5d30cfa99a8a192d1691c1d0f6ee0beaaa7a6c64bdfe533d19dfb0097`.
The original and candidate app APK SHA-256 values were
`774459f0cbf6f72aa0d3d3862eb42b605a680e03b2eab780579c91f83bf4f201`
and `62f909331d5ca320631456d310e2cd937c6603ee2f6b274b5aa59dc1da7d7574`.

The follow-up required exact word matches for all three Parakeet inputs
and ran the Orukeet constant-offset regression. In both language orders,
Orukeet found the same split with and without the offset and made one edit
in 28 words in each case. Both instrumented tests passed in 27.050 s.
The final test APK SHA-256 was
`1e861545d3f6ba600be7d9c3dd5e777fdf46340bf8c0d4412fa2c4615e7593e8`.
All 255 JVM tests, Android lint, and debug, test and release assembly passed.
This was a native test with constructed digital input on USB. The original
APKs, dictation preferences and network settings were restored.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetBiasedPause true -e orukeetOffsetProbe true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#keepsTheParakeetBilingualSplitInsideABiasedPause,cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetKeepsTheBilingualPauseWithAConstantSignalOffset' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Orukeet switches languages across a pause

On Huawei YAL-L21 (Android 10, USB powered), both versions used the same
installed Orukeet INT8 weights and two CPU threads. The test replayed the
same audio in order baseline, candidate, candidate, baseline. The candidate
opens another decoder stream at a quiet pause once each side contains enough
audible activity. The decoder retains its 20-second range limit.

| Mixed fixture | Reference words | Word edits before → after | Median decode before → after |
| --- | ---: | ---: | ---: |
| English → Czech | 28 | 11 → 1 | 1,483 → 1,503 ms |
| Czech → English | 28 | 5 → 1 | 1,499 → 1,432 ms |
| Different English → Czech clips | 35 | 1 → 0 | 1,652 → 1,692 ms |

All four English-only and Czech-only controls kept zero word edits. The
mixed fixtures join separate recordings with a gap and represent a
between-clause switch. Continuous code-switching inside a sentence remains
unverified.

On 24 additional FLEURS clips, 23 normalized transcripts were identical
between versions. Czech went from 40 to 39 word edits in 190 reference
words, and English stayed at 38 in 260. Total decode was 27.68 s before and
27.63 s after, for 276.54 s of audio. Both versions used almost the same
process CPU on the sample. The manifest hash for this paired run is
`60ce2973c98ddefe51a527e815f5d4a3f1899750468e4c27adebc8dc07e97b69`.
These are controlled USB-powered measurements.

In the speaker-to-microphone test the English phrase survived, but the exact
Czech ending failed on all three acoustic runs. One paired capture produced
one segment with zero of 11 distinct Czech reference words in either
version. Another produced two segments and retained 10 of 11 with the
candidate versus zero with the baseline on the same recorded audio. Decoding
that capture without the normal speech trim retained five. This leaves
reliable mixed-language microphone capture open. The test kept audio in RAM
and restored the prior media volume.

Use the three existing fixtures `parakeet-en.wav`, `parakeet-cs.wav`, and
`asr-fixture.wav` described above. Convert
`dev/11623716445377240888.wav` from the same pinned Czech dev archive with the
existing FFmpeg command, then copy it to `files/orukeet-extra-cs.wav`.
The A/B fixture test checks all four hashes. For the FLEURS comparison, run
the existing 24-case benchmark twice with Orukeet. Add
`-e orukeetUnsplit true` for the baseline.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetQuietPausesPreserveBothLanguages' -e orukeetPauseProbe true com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#phoneMicrophoneCapturesThePublicPhraseFromItsSpeaker' -e acousticLoopback true -e acousticMixed true -e acousticModel orukeet-v0-1-0-int8 com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Orukeet retains a pause through brief noise

A 900 ms pause window may contain up to two active 20 ms frames with 300 ms
of quiet on each side. The regression test covers a 40 ms disturbance, a
60 ms disturbance, a disturbance near speech, and a clean 880 ms pause. The
40 ms case failed with the previous classifier.
An acoustic run exposed an extra split inside the Czech clause when the
fallback competed with a qualifying uninterrupted pause. The candidate is
now used only when the normal pause scan finds no break. A unit case checks
the precedence when a recording has both kinds of pause.

On the Huawei, a controlled 20 ms tone in the middle of a one-second pause
between the trimmed public English and Czech clips caused the strict
classifier to use one decoder stream. That run had 11 word edits. With
click tolerance enabled, the same input used two streams and matched all
28 reference words. The original clean pause checks, automatic Czech and
English recognition, and Czech → English → Czech routing also passed.

The speaker-to-microphone fixture exposed an early candidate that added a
third segment and retained only five distinct Czech reference words where the
strict two-segment run retained ten on the same capture. With clean pauses
given precedence, the final candidate and strict classifier both used two
segments and retained ten of 11 on the same new capture. The exact Czech
ending still failed. The phone stayed USB powered, and the test restored media
volume after playback.

```powershell
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetSwitchesLanguagesEvenWithAClickInThePause' -e orukeetPauseProbe true com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#phoneMicrophoneCapturesThePublicPhraseFromItsSpeaker' -e acousticLoopback true -e acousticClick true -e acousticMixed true -e acousticModel orukeet-v0-1-0-int8 com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Orukeet pause detection with a constant signal offset

The Huawei replay uses the same pinned English and Czech clips in both
orders, separated by 1.3 seconds of silence. The test adds a constant
0.02 offset to every sample in the second arm of each pair. The offset
exceeds Orukeet's pause threshold even during silence. The pause detector
now measures fluctuations around the mean of each 20 ms frame. The
recognizer still receives the original test samples.

On Preview 63, the offset removed the split in both orders. Without the
offset, each order had two segments and one word edit in 28 words. With
the offset, the English-first replay had one edit and the Czech-first
replay had two. The fixed build kept two segments and one edit in all
four cases. The cuts stayed inside the inserted pause at sample 72,000
and 107,200 respectively, with and without the offset. The existing
brief-noise test also passed with zero word edits after the split.

A separate paced PCM test in the editor chose Orukeet for Czech and
Zipformer for English, with one and zero word edits. It passed preview,
Cancel and Undo. Both builds chose the same models through the physical
microphone. The Czech accuracy assertion failed on separate takes on both
builds, with four edits on Preview 63 and seven on the fixed build. Each
English take matched all 17 words. These separate captures do not isolate
the effect of the change on microphone accuracy. The bilingual replay
uses public PCM and a synthetic offset. All runs were offline and on USB.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetOffsetProbe true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetKeepsTheBilingualPauseWithAConstantSignalOffset' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Floating microphone with Orukeet and language routing on Huawei

The Huawei YAL-L21 (Android 10) ran the debug APK with SHA-256
`89724b2a62030bceffb8f9a67688c69602faf82cea9b95c265cc04349dcc5ad9`.
Android showed the real accessibility service as bound. A temporary separate
app presented two native `EditText` fields with Gboard. The microphone
captured the public English and Czech clips described above through the
phone's speaker at media volume 10 of 15. Czech playback used a 10 dB gain.
Text cleanup was off. Each run started with `Keep: ` in the focused field
and `Leave this alone.` in the other field.

| Configuration | English | Czech |
| --- | --- | --- |
| Manual Zipformer English | Partial text appeared while recording. Stop retained the insertion, and Undo restored the original field text. | Outside this model's language support. |
| Orukeet v0.1.0 INT8, automatic language | The field received all 17 reference words after Stop. Android reported no default network. | The field received the full sentence after Stop, with one substitution, `mimorádné` for `mimořádné`. |
| Whisper Base detector with English → Zipformer and Czech → Orukeet, no default network | All 17 reference words appeared before Stop and remained after Stop. | The field kept its original text until Stop, then received the sentence with one substitution, `mimotřádné` for `mimořádné`. |

The prefix and the second field stayed intact throughout. Both routed utterances
ran with the routes enabled and Orukeet selected as the default speech model.
Afterward, Wi-Fi and media volume were restored, the temporary routes and
detector selection were removed, Zipformer was reselected, and Android reported
the floating microphone service disabled and unbound. The editor app was removed.
These are single-utterance acoustic checks while attached to USB. Battery
discharge, precise interactive latency and language changes within the same
recording were outside this run.

### Contextual edits in a separate app while recording

The offline Huawei YAL-L21 (Android 10) used Gboard and the floating
microphone over two native text fields in a separate package. The test
waits for the raw English transcript at the caret, then requires
`cancel the appointment` while the Finish recording button is still
visible. Finish must keep the correction. Undo must restore `Before After`
and caret offset 7 without changing the second field.

With Zipformer English and Qwen3 1.7B, a paced PCM test reached the raw
text in 6.26 s and the correction in 50.89 s from the microphone tap.
Finish and Undo passed. On the same build with speaker playback through
the phone microphone, the raw text appeared in 6.30 s, but additional
words appeared while recording and the expected correction was absent
at the test deadline.

Raw and corrected writes now share the editor lock. A correction that waits
for an active write is resolved against the latest transcript before it can
reach the field. The unit test covers a compatible extension, a conflicting
hypothesis and Stop. On the changed debug APK at SHA-256
`8774cf904082972d5c6dff0c5127299944333e42da56b5adf71fef6a3c1f97b5`,
the paced PCM check reached raw text in 6.28 s and the correction in 31.26 s.
Two speaker-to-microphone repeats reached raw text in 6.33 s and 6.30 s and
the correction in 30.68 s and 30.91 s, respectively. Finish and Undo passed
in the separate instrumentation package in all three runs. This sample
cannot establish that the earlier extra words are fixed or isolate the effect
of the lock on latency.

An experimental Orukeet and Qwen3 0.6B pairing also inserted raw text before
Finish. The direct exact-words input and the routed exact-words input both
missed the expected edit. In the routed restart check, the field changed
while recording, but the edit kept the meeting time the speaker asked to
discard.

The external-editor check now launches a fixture activity from the separate
instrumentation APK. Enable the accessibility service and microphone
permission and install Zipformer English and Qwen3 1.7B before running it.
Stage `files/raw-english-restart.wav`. The 16 kHz, mono, signed 16-bit fixture
was generated on Windows using Microsoft David Desktop at rate -1 with the
sentence “Write exactly the words cancel the appointment.” Its SHA-256 is
`c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab`.
This is a workflow check using an instruction similar to the model's examples.
Both device paths ran on USB and had no default network.

```powershell
adb -s DEVICE shell am instrument -w -e externalLiveCleanup true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#revisesAnExternalEditorBeforeStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `routedPcmReplay` to play the same file through the phone speaker into
its microphone. The opt-in test temporarily selects the two models and
restores the original saved configuration afterward.

#### Retest of Preview 8 in a separate native editor

The Huawei YAL-L21 ran the Preview 8 source at `4f62369`, using USB
power and no active default network. Start the test with the Selia Speak
accessibility service off. Enable it once the log shows
`external_live_cleanup stage=waiting_for_service`. The two earlier
attempts enabled the service before instrumentation and timed out before
recording. Enabling it after the editor was ready produced a bound service
and completed dictation in both follow-up runs. A separate cold launch of
the app with no instrumentation also bound the service after enabling it.

| Input to the recognizer | Original words at the caret | Corrected text before Stop |
| --- | ---: | ---: |
| Pinned PCM at the recorder's read cadence | 6.292 s | 30.793 s |
| Built-in speaker to the hardware microphone at media volume 10/15 | 6.284 s | 31.352 s |

Both runs used Zipformer English and Qwen3 1.7B. Times start at the tap
on the floating microphone. Each inserted only `cancel the appointment`
after the contextual edit, kept it on Stop, and restored the original
text and caret on Undo. The other field stayed unchanged. The debug APK
SHA-256 was
`358098e14e658034c4a8b7d9cf4bee1d0e24dc6fcca14baab752405a80a031ab`.
The original packages, settings and media volume were restored. These
two runs cover one spoken instruction and one external Android editor.

#### Keeping the original transcript during a delayed editor write

Add `-e externalPendingCleanupWrite true` to the external editor command
above. The separate editor accepts the cleaned live text and delays applying
it. The test stops dictation, chooses **Use original transcript**, and then
releases the editor's write without changing focus. It checks that the
original normalized words reach the caret and that Undo restores the original
text and selection. The second field must stay unchanged.

The candidate passed this check on the offline Huawei YAL-L21 with USB
power, Gboard, Zipformer English, and Qwen3 1.7B. The runner saw the original
words 134 ms after the editor applied the delayed correction. The full test
took 33.602 s. The debug APK SHA-256 was
`5563ce03867e290a6a966cf98cbec779af1db24334f17866babfe10b3b7ff0ab`.
This check uses paced PCM and verifies the Android editor handoff.

#### Keeping the original transcript after cleanup fails

The Huawei YAL-L21 test used a separate native editor, Zipformer English,
the pinned instruction fixture at the recorder's PCM16 read cadence, and
no default network. The debug test forces an exception before submitting
the final edit. This exercises the editor recovery after recognition.
It does not measure a failure inside native generation.

On the Preview 9 behavior with the same debug injection, **Use original
transcript** disappeared immediately after the failure. On the candidate
it stayed available. Tapping the action committed the recognized words
at the caret. Undo restored the text and caret, and the second field
stayed unchanged.

A separate run first observed the offered action and then let it expire.
Copy appeared 8.916 s after tapping Stop and contained the complete
recognized passage. Dismissing it left the original editor text and
caret. In the caret-change case, the action disappeared and Selia kept
both the field text and the user's new cursor position. With the injected
failure off, the usual live correction reached the external editor after
29.826 s, then committed and passed Undo.

The debug APK SHA-256 was
`7c7ccc84312b398b7265d4423e0b3b95833e186ce96b5fb0df6b59619d8c8009`.
The original packages and settings matched after restoration. The phone
was powered over USB.

With the same fixture and service setup, repeat with `insert`, `copy`
or `move`. The latter two check expiry and a changed cursor.

```powershell
adb -s DEVICE shell am instrument -w -e externalLiveCleanup true -e routedPcmReplay true -e externalCleanupFailure insert -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#revisesAnExternalEditorBeforeStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Contextual editing from Orukeet phrases

Orukeet sends cumulative phrase previews to the same local editing worker
as streaming recognizers. This includes direct dictation and phrase previews
after a language route is selected. Below 6 GiB of RAM, Orukeet displays
raw phrases during recording when paired with Qwen3 1.7B. Qwen starts
editing once final recognition releases Orukeet.

On the Huawei YAL-L21 with 5.5 GiB RAM, the external editor test used paced
PCM and Gboard with the phone on USB and no default network. In the first
prototype, Orukeet and Qwen3 1.7B ran together. The raw phrase appeared
at 6.297 s, the process reached 3,449,907 KiB sampled PSS, and the test
logged a Gboard restart before it could complete. The log does not identify
the cause of that restart.

With the memory guard in place, the same pairing showed the raw phrase at
6.294 s. Qwen initialized and edited after Stop. The field held exactly
the expected words after commit. Undo restored the original text and caret,
and the unrelated field was still intact. The highest sampled PSS was
3,096,090 KiB. This run used debug APK SHA-256
`8a71774fb09d79c36c633dc92345127ca15f93d283da442fa31d7d431a0cd182`.
With Qwen3 0.6B, the original test phrase appeared at 6.322 s and the
editing model completed an edit about 20 s after the tap, but the
expected wording did not appear before Stop.

On the same final debug APK, the Zipformer English and Qwen3 1.7B
control reached raw text at 6.366 s and the expected edit at 32.041 s.
That edit appeared before Stop in the external field. Commit and Undo passed.

Add `-e externalSpeechModel orukeet-v0-1-0-int8` to the external editor
command above. For the memory-guarded pairing, add
`-e externalCleanupAfterStop true`. The app uses the installed model
selected by `-e semanticModel` during the test and restores the original
setting in teardown.

For the spoken discard check, add `-e externalScratchDraft true` and stage
`files/raw-english-scratch.wav`. Generate the same WAV format and Windows
voice as above with “The report is due tomorrow. Scratch that. Only write
ready.” Its SHA-256 is
`f8c5a7885abfb5daa6b4d2fc04c6634a69c84e5dd7452af32d78bddd4da5bfa7`.
The check looks for the earlier statement in the editor, then requires
`ready` as the entire dictated text before Stop and after commit. With
Orukeet and Qwen3 0.6B, the earlier statement was visible at 9.144 s.
The editing model finished at about 19.3 s, but the expected replacement
did not appear before the test deadline.

#### Time and memory for the first live edit

The Huawei replayed the same paced PCM in the same external editor with
Zipformer English and Qwen3 1.7B. Each completed run began in a fresh app
process with the existing GPU cache. Both arms showed raw text, applied the
expected edit before Finish, and restored the original field and caret with
Undo. The prototype started cleanup verification when the energy gate saw
speech onset and handed all original blocks to Zipformer.

| From the microphone tap or within the named phase | Current, two runs | Prepare at speech onset, two runs |
| --- | ---: | ---: |
| Start cleanup verification | 2.66 s | 1.35–1.41 s |
| Verify cleanup model | 1.14–1.15 s | 1.23–1.24 s |
| Initialize the engine | 13.55–13.73 s | 13.41–13.54 s |
| First successful edit, after initialization | 13.86–13.98 s | 13.69–13.70 s |
| Complete raw phrase in the editor | 6.26–6.27 s | 6.28–6.37 s |
| Corrected phrase in the editor | 31.54–31.66 s | 29.93–30.02 s |
| Highest sampled process PSS | 2.90–2.99 GiB | 3.14 GiB |

One additional attempt ended before recording when Android failed to bind
the accessibility service. These rows exclude that attempt. Android
`dumpsys meminfo -s` sampled PSS every few seconds with the phone on USB.
The short gain and higher observed memory peak ruled out adopting the
early preparation prototype. These runs do not measure battery discharge.

With the same paced PCM and Qwen3 0.6B, the first model edit finished
16.67 s after the tap and sampled PSS reached 2.53 GiB. The expected
text never appeared in the editor before the test deadline, so this is
an inference timing and a failed workflow check. Qwen3 1.7B remains
the default cleanup model.

With the prototype removed, the debug APK at SHA-256
`34ba153de397cc8cf14d93e7cc342749c7d8d2f9a98d1c7f25514b9b3ec145e2`
also passed the speaker-to-microphone check with Qwen3 1.7B. The raw phrase
appeared at 6.66 s and the correction at 31.47 s. Engine initialization
took 13.14 s and the edit took 14.01 s. The sampled process PSS reached
3.03 GiB. Finish and Undo passed in the same external editor.

Add `-e externalCleanupTiming true` to the external-editor command above
to log `live_cleanup_prepare` and `live_cleanup_edit` under `SeliaSpeakQA`.
The phase records contain timings only. The test can also select an installed
cleanup model with `-e semanticModel MODEL_ID`.

#### Retaining the cleanup engine between edits

The Huawei YAL-L21 ran four native comparisons in reopen, retain, retain,
reopen order. Each run used a fresh app process, the existing Qwen3 1.7B
GPU cache, USB power and no default network. The first edit took supplied
Czech text and returned exactly `OK`. The second fed the pinned
`raw-english-restart.wav` fixture to Zipformer English in 100 ms PCM16
blocks at recording pace. The exact raw transcript hash matched across
all four runs, and the second edit always returned `cancel the appointment`.

| Measurement across two runs per mode | Reopen after recognition | Retain during recognition |
| --- | ---: | ---: |
| Second streamed recognition, including verification and model open | 7.87–7.93 s | 7.89 s |
| Second cleanup initialization | 12.82–13.39 s | 0 ms |
| Second cleanup including initialization | 26.07–26.56 s | 12.54–12.61 s |
| Process CPU during second cleanup | 14.44–14.93 s | 1.22–1.34 s |
| Process PSS after the first three seconds of the second recognition | 222–264 MiB | 3.14–3.29 GiB |

`dumpsys meminfo -s PID` sampled PSS every roughly two seconds. After
closing the first engine, the next sample still included GPU allocations.
The later reopen samples show the footprint after those allocations cleared.
In both modes the test held the same verified-file lease across both edits
and submitted the second edit after recognition. The live editor can start
cleanup earlier. These timings therefore isolate the cost of opening an
engine again. Latency from the microphone tap to an edited result requires
a separate editor test.

On the 5.5 GiB Huawei, retention held over 3 GiB while the next phrase was
being recognized. Retention remains an opt-in test. The two short edits
ran in isolation. Memory pressure from a keyboard and another foreground
app, model switches, and battery discharge require separate checks.

Debug APK SHA-256
`7c7ccc84312b398b7265d4423e0b3b95833e186ce96b5fb0df6b59619d8c8009`.
Test APK SHA-256
`d35881011887a91eeec7de5463c3689aadef01aa909de470e85b43388bc29b10`.
All four JUnit invocations passed. The original APKs and settings were
verified after restoration.

Install Zipformer English and Qwen3 1.7B, and stage
`files/raw-english-restart.wav` as in the external-editor check.
Repeat with `cleanupReuseProbe` set to `retain`.

```powershell
adb -s DEVICE shell am instrument -w -e cleanupReuseProbe reopen -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesCleanupEngineReuseAcrossDictations' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Preparing Orukeet during recording

On the same Huawei YAL-L21 with USB power, an opt-in instrumentation test fed
the pinned English and Czech clips at real-time pace. Each clip ran twice
per mode in alternating order. The baseline verified and opened Orukeet
after Stop. The candidate started both after the speech gate detected an
onset. Both modes decoded the same final trimmed samples.

| Clip | Recording | Stop to result, baseline | Stop to result, preparation |
| --- | ---: | ---: | ---: |
| English | 3.85 s | 4.36 s | 0.58 s |
| Czech | 10.56 s | 4.38 s | 0.72 s |

Times are the medians of two runs per mode. The transcript and language
result matched exactly across both modes for each clip. The Czech model
finished loading about 4.2 s before Stop. The English model finished loading
98 to 215 ms after Stop. Cancellation while waiting for final audio released
the native recognizer slot, and the test reopened the same model. The process
PSS snapshot immediately after cancellation stayed near 795,000 KiB. Native
slot release alone does not show that Android has reclaimed resident pages.

On the installed debug APK (SHA-256
`42cac8afb7d270eb2d9d87016ff7ec88f1eb283aa15ed347285a8f98baf9a7b5`),
the floating microphone captured the English clip from the phone's speaker.
Stop inserted all 17 reference words and
preserved the second editor's text. Before playback, process PSS was
109,381 KiB. It rose to 814,265 KiB while recording with the model loaded
and dropped to 159,168 KiB after the insertion. A second recording was
cancelled with the model loaded at 815,590 KiB. Both fields kept their
previous text and selection. Process PSS fell to 462,034 KiB during
teardown and later to 118,399 KiB in the same process. These are individual
snapshots from `dumpsys meminfo -s`.

This change applies when Orukeet is selected directly in automatic language
mode. On the same build, the Whisper Base routing test selected Orukeet for
Czech, Zipformer for English, then Orukeet for Czech again. That run took
6.35 s, 3.96 s and 6.27 s respectively from final recognition entry.
The preparation replay measures
recognition latency and excludes the microphone and editor. It does not
measure battery discharge.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetPreparationProbe true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetPreparationMovesWorkBeforeStopAndReleasesOnCancel' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

### Direct Orukeet phrase previews on Huawei

The same Huawei YAL-L21 used Gboard and a separate Android editor with
`Before After` and the caret between the words. The phone played the pinned
public WAVs through its speaker at volume 10 of 15. Czech playback used a
10 dB gain. Orukeet ran directly in automatic mode with live preview on and
language routing and text cleanup off. The phone had no default network and
remained connected via USB. The previous APK kept the field intact after
English playback and inserted the English text after Stop.

The candidate APK at SHA-256
`3f609fe5b26bc406d280edd2774a6f384588014c1fdb40968d7e6abf06c4de5b`
showed English text 4.98 and 7.21 s after playback began on two runs. The
Czech-only run showed text after 9.32 s, before its clip finished. Cancel
restored `Before After` and caret offset 7. Stop and Undo on the first
English run also restored the original text and caret.

In one recording, the English preview appeared after 4.97 s. Czech text
joined it 9.42 s after the Czech clip began. The red Stop control was still
visible with both languages in the editor. The final transcript preserved
the surrounding text and both languages, with an extra `s` before `soudu`.
After a prolonged wait before Stop, one committed English transcript
contained additional words. The capture was not retained, so the source
of the extra words remains unknown.
The packaged instrumentation test also passed on the same APK and phone.
It observed all three previews while recording, committed the English and
mixed transcripts, and restored the original text and caret after Undo or
Cancel. In its mixed case, Stop to acknowledged final text took 2.06 s.
These speaker-playback observations do not establish error rates, processing
latency across phones, or power use on battery.

On the same APK, the dashboard replay passed with pinned file input and
with physical microphone input. With VoxLingua enabled, separate Czech,
English, and Czech recordings selected Orukeet, Zipformer, and Orukeet in
that order. The microphone transcripts had two, zero, and one word edits.
The test also selected Orukeet and Zipformer directly from the model library
and restored the original settings after both runs.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetOverlayPreview true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#previewsEnglishAndCzechThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Orukeet recovery after a long quiet hold

On the same offline Huawei on USB, the speaker played the pinned English
clip and stopped. The microphone continued recording for 12 and 20 seconds.
The full and trimmed inputs each returned all 17 reference words, ignoring
case and punctuation. The extra words from the earlier editor run did not
reappear. This replay exercises microphone capture and direct recognition.

The same WAV followed by 20 seconds of seeded low-frequency noise exposed
a redundant recovery decode. Both builds produced the same 17 words.
Orukeet now checks proposed recovery audio for two consecutive 32 ms Silero
windows scoring at least 0.50. It checks the original samples first and uses
a separate higher-gain pass for weak speech. The primary decode is unchanged.

| Same digital input | Previous APK | Silero check | Recovery disabled on both |
| --- | ---: | ---: | ---: |
| Ordinary speech trim | 3.836 s | 2.867 s | 2.511 s and 2.482 s |
| Full input | 3.786 s | 2.771 s | 2.372 s and 2.375 s |

These are individual timings with Orukeet loaded. One attenuated 875 ms
English ending passed the speech check. The existing no-gap Czech to English
fixture still recovered the omitted English clause, reducing errors from 18
to 5 on each paired run. The quiet-speech regression retained the Czech ending,
the English continuation after noise, and the short continuation. After it
trimmed the noise, VoxLingua received the same input as in the clean control.
The candidate APK SHA-256 was
`594de0455422c51fc58b3a0b129aff51b2ea57009b4e1505565fa146d1e6e8c5`.
Editor insertion latency and battery discharge were outside this replay.

Both no-gap speaker loopbacks passed on this APK. Each pair used the same
microphone capture with recovery disabled and enabled. Czech to English
improved from 11 to 0 word edits and decoded in 1.607 s with recovery.
English to Czech improved from 11 to 1 and decoded in 1.724 s. Both retained
the expected Czech phrase. See the omitted-opening test below for the
playback levels and runner.

Five public environmental sounds also left all 17 words intact across all
30 decode variants on each build. The runner added each sound after ten
seconds of silence and scaled it to a peak of 0.20. Use vacuum, typing,
rain, washing machine, and clock WAVs
`1-100210-A-36`, `1-137-A-32`, `1-17367-A-10`, `1-21896-A-35`, and
`1-21934-A-38` from the [pinned ESC-50 audio](https://github.com/karolpiczak/ESC-50/tree/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6/audio).
Place the resampled WAVs in `files/orukeet-tail-noise` and use the
hash-checked corpus flag. Put the pinned English clip in `files/parakeet-en.wav`
for either invocation.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetQuietHold true -e orukeetQuietHoldAfterPlayback true -e orukeetQuietHoldSeconds 20 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesOrukeetAfterLongQuietHold' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
ffmpeg -i SOURCE.wav -ac 1 -ar 16000 -map_metadata -1 -fflags +bitexact -flags:a +bitexact -c:a pcm_s16le OUTPUT.wav
adb -s DEVICE shell am instrument -w -e orukeetQuietHold true -e orukeetQuietHoldNoiseCorpus true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesOrukeetAfterLongQuietHold' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Constant signal offset in Orukeet's recovery check

Orukeet's quick activity check now subtracts each frame's mean before
deciding whether an undecoded region might contain speech. Its native
decoder still receives the original samples. The JVM regression rejects
flat positive and negative offsets, admits 600 ms of varying signal on
the same offsets, and rejects one sample less. The old check failed on
the positive offset.

On the offline USB-powered Huawei YAL-L21, both builds decoded the
pinned English fixture followed by four seconds of silence. The probe
applied zero, positive 0.02 and negative 0.02 offsets to the same PCM.
It ran two passes with recovery and two without at each offset. The old
activity check accepted the two offset tails. The new check rejected
all three tails. Both builds returned all 17 reference words with one
native decode in all 12 conditions. With recovery enabled, the four
nonzero-offset runs took 786 to 835 ms before and 756 to 764 ms after.
The recovery-disabled runs also became faster by a similar amount, so
the timing comparison does not isolate a speed or CPU saving.

Both builds also retained the split in both bilingual orders, with one
word edit out of 28 at each tested offset. In the separate no-pause
case, recovery reduced the error count from 18 to 5 in both builds.
All three tests passed on each APK. These are prerecorded and synthetic
inputs. They do not explain the earlier extra words in the acoustic editor
or establish battery savings.

Baseline and new app APK SHA-256 values were
`51aba5affc8cf73807ffd239c6faf2d3b072f6d154e00b1b12533248bba85d5a` and
`ef7a3f9ffe18c3adf5c41a4ef40504a8f70ad99acbbae1fc0bf842e861b9d74f`.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetOffsetTailProbe true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#measuresOrukeetRecoveryWithAnOffsetQuietTail' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Recovery when Orukeet preparation fails

The Android 9 Robolectric service test starts dictation and invalidates the
installed marker before delivering speech. The old service kept recording
without reporting the failure. The fixed service displays the model
verification error, stops the recorder and preserves the editor contents.
The test holds the old reader open, confirms that a retry waits for release,
then opens a new recording after the release. The test uses a controlled
audio source and never modifies the Huawei model files.

The same debug build passed 147 JVM tests and both native replays on Huawei
with USB attached. The prepared Orukeet run returned the final transcript
553–571 ms after Stop in English and 745–787 ms after Stop in Czech. The
routed replay selected Orukeet, Zipformer and Orukeet for Czech, English
and Czech. It completed in 6,093, 3,621 and 5,968 ms from final recognition
entry, with one, zero and one word edits. The device replays used the pinned
audio files and covered successful recognition and native release.

### Preparing a routed Orukeet model

On Huawei YAL-L21 with USB attached, the test played the pinned Czech
fixture twice with a 250 ms gap, feeding 4,096 samples at a time. The same
21.37-second input ran twice per condition in alternating order. The
preparation path used the production gate and routing worker. The gate
confirmed the 10-second routing window at 13.31 s, after later speech made
the whole window safe to retain.

| Condition | Stop to transcript | Process CPU over the whole replay |
| --- | ---: | ---: |
| Verify, detect and load after Stop | 7.43–7.47 s | 10.30–10.44 s |
| Verify, detect and load before Stop | 1.96 s in both runs | 10.74–10.77 s |

Whisper Base selected Czech and Orukeet returned the same transcript in all
four runs. Changing one sample in the final window discarded the prepared
result, and the test then reopened Orukeet to verify release of the native
slot. This is a replay of one recording. It covers the gate and routing
worker, and excludes the microphone, the editor and battery discharge.

The same build passed 148 JVM tests and the two device editor checks. The
separate Czech → English → Czech routing replay selected Orukeet, Zipformer
and Orukeet, with one, zero and one word edits.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetRoutedWindowProbe true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#routedOrukeetCanPrepareOnceTheFinalLanguageWindowIsAvailable' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

#### Preparing Orukeet when all routes use batch models

On Huawei YAL-L21, the floating microphone recorded the pinned Czech fixture
twice per dictation with a 250 ms gap, at media volume 10 of 15. The settings
used an empty selection, live preview enabled, a single Czech route to Orukeet,
VoxLingua, and cleanup off. Both builds left the editor untouched before Stop
and restored the original text and caret with Undo.

The baseline APK `f65f7e5c94d8f66d2c63ab32f8cddda53905ebe46a431f53a1c3aa38d8cde7ae`
began detection at Stop. Its retained Stop-to-insertion sample was 6.08 s,
with two word edits in 22 words. Stop through Undo restoration took 6.38 and
6.21 s across the two captures. On APK
`3cfc96fc8df5a2fcdff8c97f0d4c9d6c66c891e9a9cd2d41bb2b4c54db5e3c1a`,
Orukeet opened about 4.4 and 4.6 s before Stop. Insertion took 2.317 and 2.304 s,
with two and one word edits. The second recording had an incorrect final word.
Stop through Undo restoration took 2.413 and 2.424 s. One measurement while
the prepared recognizer was open showed 809,723 KiB of process PSS. The
captures were separate recordings of the same playback on USB with no default
network.

A separate mixed-route replay held the native detector slot to make VoxLingua
temporarily unavailable during preparation. The previous build failed the test
by requesting the final audio while handling that preparation failure. With the
fix, preparation returns while the slot is still busy. Once the slot is free,
Stop makes a fresh decision and selects Orukeet. Successful preparation on the
identical PCM and routing window returns the same model, language, and
transcript as that Stop path. The regression passed on Huawei YAL-L21 with
no default network. It uses a controlled slot conflict and digital PCM.

The same debug APK (`9c30270f7f9e9afa3f10cf5d00d6bfb11bad040506ed9288bc4e13eafee6396c`)
passed the [reverse editor handoff](#optional-fallback-when-the-language-checks-disagree)
with fallback off. Android confirmed the built-in microphone was active.
Orukeet wrote the Czech preview at 10.526 s. After Stop, Zipformer wrote
both English passages in 3.980 s, with nine extra words before them.
A fresh decode of the same captured samples matched the editor. Undo
restored the original text and caret. The phone was on USB with no default
network, and this recording exercised the normal path without slot contention.
Two shorter Czech recordings with only the batch route also passed on that
APK. Both verified Orukeet before Stop and restored the editor with Undo.
Insertion took 4.684 and 4.454 s after Stop. Each transcript had one word
edit in 11, including a last-word error in the first run.

```powershell
adb -s DEVICE shell am instrument -w -e batchRoutePreparation true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#transcribesLongCzechDictationWithOnlyABatchRoute' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e batchRoutePreparation true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#routedPreparationRetriesWhenTheDetectorBecomesAvailableAtStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Unavailable streaming route

The Huawei YAL-L21 kept its Czech route to Orukeet and English route to
Zipformer. The test temporarily hid Zipformer's installation marker.
The baseline dashboard still described live transcription, and the floating
microphone opened Orukeet for a live preview. The updated dashboard showed
transcription after Stop and marked the English model as unavailable after
activity recreation. The updated service prepared Orukeet, kept the editor
unchanged while recording, then committed Czech text. The controlled PCM replay
had one edit in 22 reference words. Undo restored the original text and caret.
With the same fixture played through the built-in speaker and recorded through
the microphone, all 22 words matched and insertion took 2.474 s after Stop.
An earlier acoustic attempt stopped before capture because the Start control
was unavailable. The passing run started after reinstalling the same debug
APK with the existing app data.

With the Zipformer marker restored, the controlled PCM test showed live Czech
text from Orukeet and live English text from Zipformer. The committed Czech
result had one word edit, and the English result had zero. Undo restored the
text and caret for both recordings, and Cancel restored them after a Czech
preview.

The current dashboard test checks that Orukeet still previews phrases
with the Zipformer marker hidden. The batch-only replay now explicitly
turns Live Preview off. See [Orukeet with batch routes](#orukeet-with-batch-routes).

```powershell
adb -s DEVICE shell am instrument -w -e unavailableStreamingRoute true -e class 'cz.localvoice.app.DashboardInstrumentedTest#describesOrukeetTimingWhenTheStreamingRouteIsUnavailable' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e batchRoutePreparation true -e unavailableStreamingRoute true -e routedOrukeetPreview true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#transcribesLongCzechDictationWithOnlyABatchRoute' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOrukeetPreview true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `-e routedPcmReplay true` for speaker playback and microphone capture.
The phone was USB-powered with no default network. Test teardown verified the
original APKs, settings and Zipformer readiness marker by SHA-256.
The baseline debug APK hash was
`b7dffacee59acb9254eae6e2cec01d4842f25a9a9d076506acbc7369d585e720`.
The updated debug APK hash was
`317061c44fa24c012984268682da62bc3cc6cfdc2a54d56694b3c1208c606867`.

#### Batch route cancellation

The cancellation test waited for the native Orukeet preparation marker, then
tapped Cancel with the original editor text and caret intact. The Ready control
returned in 286 ms with the same text and selection. A single Start tap began
the next recording. A new preparation marker and a successful Orukeet decode
confirmed that the native slot was reusable. The second recording took 2.447 s
from Stop to insertion. It had two word edits in 22 reference words, and its
last word differed from the reference. Undo restored the editor. The Huawei ran on USB without a
default network.

```powershell
adb -s DEVICE shell am instrument -w -e batchRouteCancel true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#cancelReleasesThePreparedBatchRouteAndRestartsDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Short routed Czech recordings

The physical Huawei compared two builds with VoxLingua, a single Czech route
to Orukeet, live preview on, cleanup off and no default network. Each recorded
the pinned Czech fixture twice using the built-in speaker and microphone.
On the baseline, Stop to committed text took 5.243 and 5.030 s, with one and
zero word edits out of 11. The updated build verified the Orukeet files
before both Stops. Insertion took 4.508 and 4.510 s, with one word edit per
recording. One changed the final word. Both builds selected Czech and
Orukeet, kept the editor untouched until Stop and restored its text and
caret with Undo. The recordings use the same playback source and separate
microphone captures. The phone was on USB.

The baseline debug APK SHA-256 was
`3cfc96fc8df5a2fcdff8c97f0d4c9d6c66c891e9a9cd2d41bb2b4c54db5e3c1a`.
The updated debug APK SHA-256 was
`01aa909c7a9e0622db2438556d2a080f16b343983d93e59c34aa98fe3bf6a2d2`.
On the updated build the long batch cancellation test also passed.
After Cancel, the editor and microphone control were ready in 364 ms.
The next recording prepared Orukeet and committed in 2.317 s after Stop,
with two word edits in 22 words and the expected last word.
The mixed-route control used Zipformer for English, Orukeet for Czech and
Zipformer for English. Both English transcripts matched all 17 words.
Czech had one word edit in 11 words and the expected last word.
Stage the pinned `files/parakeet-cs.wav`. Add `-e shortBatchBaseline true`
when measuring a build without the early verification marker.

```powershell
adb -s DEVICE shell am instrument -w -e shortBatchRoute true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#verifiesTheOnlyBatchRouteDuringShortDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

On Huawei YAL-L21 with USB attached and no active network, Whisper Base chose
Czech at both the initial and final language checks. The test replayed the first
eight seconds of the same clip at recording speed, twice per condition.

| Orukeet file verification | Stop to transcript | Process CPU over the whole replay |
| --- | ---: | ---: |
| After Stop | 5.773–5.775 s | 9.774–9.781 s |
| During recording | 5.116–5.121 s | 9.521–9.636 s |

Each run verified Orukeet once and produced the same transcript. The earlier
file check finished 1.88–1.97 s before Stop. The final language decision still
ran at Stop, before opening the recognizer. The timing applies to this clip
and device. It excludes microphone capture, text insertion and power use.
The same build also passed the long-window replay, including a candidate
verification failure followed by a different final route. Three separate
recordings selected Orukeet, Zipformer and Orukeet again, with one, zero and
one word edits respectively.

Use `dev/10156394800443028290.wav` from the [pinned Czech FLEURS dev
archive](https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/cs_cz/audio/dev.tar.gz).
Use the same FFmpeg conversion as the Czech model fixture and place the result at
`files/routed-warm-cs-10156394800443028290.wav`. The test checks its SHA-256.
Install Whisper Base (language detection), Orukeet and Zipformer first.

```powershell
adb -s DEVICE shell am instrument -w -e routedWarmProbe true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#routedOrukeetCanVerifyDuringShortRecordings' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### VoxLingua and Orukeet timing on the same Czech clip

On Huawei YAL-L21 with USB attached and no default network, VoxLingua
selected Czech on the 10.561-second pinned `parakeet-cs.wav` clip. The test
replayed it at recording speed, twice per condition. The selected model and
transcript matched exactly across all four runs.

| Orukeet file verification | Stop to transcript | Process CPU over the whole replay |
| --- | ---: | ---: |
| After Stop | 4.374–4.377 s | 6.180–6.207 s |
| During recording | 3.829–3.869 s | 6.192–6.211 s |

The final detector call took 0.513–0.562 s. Opening Orukeet took
2.654–2.685 s. Decoding and closing it took 0.621–0.629 s. The model was
verified once per session. These durations came from the same replay on
debug APK SHA-256
`c523cad18036708f4aaee43e3fc265ff1854507c7e2aeb47b679f8d6c29ebe0f`.
They exclude the microphone, editor insertion, and battery discharge.

On the first eight seconds of that same recording, VoxLingua selected
Slovak in the final window. Strict Czech/English routing rejected it.
With automatic fallback enabled and Orukeet selected as the direct model,
the recovered result matched direct Orukeet exactly on the same samples.
The diagnostic now exposes the detector's language in the rejection
and distinguishes an unavailable configured model from an unmatched route.
The replay verified the Slovak label in the rejection. The
[floating microphone test](#unmatched-language-through-the-floating-microphone)
separately observed the Android message from a recording.

```powershell
adb -s DEVICE shell am instrument -w -e routedWarmProbe true -e routedWarmDetector voxlingua107-ecapa-int8-lid -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#routedOrukeetCanVerifyDuringShortRecordings' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Opening the only batch model during short routed dictation

When Orukeet is the only possible recognizer, the batch worker can open it
after the speech prefix while recording continues. This path requires
VoxLingua, cleanup off, a free native slot and memory for both operations.
Stop still classifies the final audio and applies the saved route. If the
worker lacks memory to run the detector with Orukeet open, final recognition
can release the early model and continue through the ordinary route.
For a long recording, the worker can classify the full 10-second opening
while the user speaks. It reuses that label only when the exact samples
match the final routing window.

The Huawei YAL-L21 replayed the same Czech PCM twice on each build through
the floating button and native editor. The test stopped at the same playback
boundary and checked preparation after the run. The two builds committed
the same normalized transcript in all four runs (one edit in 11 words) and
restored the field and caret with Undo. VoxLingua selected Czech each time.

| Build | Start to Stop | Stop to insertion |
| --- | ---: | ---: |
| Before preopening | 11.901–11.932 s | 4.503–4.675 s |
| Early open | 11.893–11.939 s | 1.809–1.942 s |

With speaker playback and the hardware microphone, the new build preopened
Orukeet and then selected Czech on both recordings. It inserted text in
2.010 and 1.790 s after Stop. Both transcripts matched all 11 reference
words and both passed Undo. All tests ran with no default network and USB
attached.

A separate paced run canceled after Orukeet and the opening check were ready.
The original field and Ready control returned after 375 ms. The next
dictation opened Orukeet, reused the exact opening label at Stop and wrote
the 22-word reference with one edit after 2.327 s. Undo restored the field.

Baseline debug APK SHA-256
`a4c76a3303d763fb33e3e754eabb7dd891a214a10e30a9abc0d86eb7b1f9b731`.
Updated debug APK SHA-256
`a8751eb9da75cd001b6c69462d01c83e2272ce13340fc26afec847008bf0e5d2`.

```powershell
adb -s DEVICE shell am instrument -w -e shortBatchRoute true -e shortBatchEarlyOpen true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#verifiesTheOnlyBatchRouteDuringShortDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e batchRouteCancel true -e shortBatchEarlyOpen true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#cancelReleasesThePreparedBatchRouteAndRestartsDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `shortBatchEarlyOpen` on the baseline. Omit `routedPcmReplay` for the
speaker-to-microphone check.

### Routed Orukeet through the physical microphone

The Huawei ran the debug APK with SHA-256
`61ae631a6c256b494bb8c9a485ba80ee96beb46dd0cc4d93c696e3d98cbe0c57`.
Whisper Base routed Czech to Orukeet and English to Zipformer. Live
preview was enabled, and text cleanup was disabled. A permission-free
test editor played the pinned Czech fixture through the phone speaker
three times, with 10 dB gain and a 250 ms gap between copies. Its audio
track reported 514,880 frames at 16 kHz. Media volume was 10 of 15.

The normal floating microphone recorded with Gboard showing. The focused
editor remained unchanged while listening. Process PSS was 90,364 KiB
before recording, 830,269 KiB while listening before Stop and
127,148 KiB after insertion. This supports early Orukeet loading. The
process maps did not expose the model path, so no exact model-open
timestamp was captured.

Stop inserted 33 words, with three substitutions and no insertions or
deletions. The second field remained intact. The editor retained the
original prefix and suffix, but the inserted final period touched the
following word. A separate `FieldInsertionInstrumentedTest` run passed
both tests on the same Huawei with the fix installed. The real Android
editor received `Before Hotovo. After` with the caret just after the
period. The phone remained on USB and Wi-Fi during the acoustic run.

A later run of all three field insertion tests passed on the Huawei in
2.707 seconds. With `smith@example.org` in a native Android email field,
the test supplied the dictated prefix `john.` at the start. The
accessibility write produced exactly `john.smith@example.org` at the
field's length limit, with the caret after the inserted prefix. This
check supplies text directly to the insertion path.

### Whisper detector CPU threads on Huawei

The three installed Whisper detectors each ran the two pinned clips with
the routing gate's speech onset, using up to three seconds for the
prefix and ten seconds for the final window. The order was 1, 2, 4, 4, 2,
1 threads, with a fresh native detector per run and one integrity check per
model. All thread settings returned the same four labels for each model.
The final windows identified both languages correctly. For example, Whisper
Base classified the short Czech prefix as Slovenian in all three modes,
then identified Czech in the final window.

| Detector | English final, 1 → 2 threads | Czech final, 1 → 2 threads | Czech final process CPU, 1 → 2 → 4 threads |
| --- | ---: | ---: | ---: |
| Tiny | 363 → 223 ms | 462 → 290 ms | 462 → 532 → 790 ms |
| Base | 717 → 407 ms | 896 → 513 ms | 895 → 972 → 1,384 ms |
| Small | 2,297 → 1,287 ms | 2,786 → 1,506 ms | 2,786 → 2,944 → 4,031 ms |

These are two-run medians of native detection with an already open detector.
The separate Base integrity check took 285 ms. Base initialization took a
median of 849 ms with one thread and 813 ms with two. The app uses two
threads when at least two processors are available. Four threads consistently
used substantially more process CPU. All measurements were on USB power.

The production default was then tested against the one-thread build on the
24 pinned FLEURS clips selected above. The manifest SHA-256 was
`2c0bcbc0b9431bebd16653c05364cd3e516850557b253c8943279babaea67200`.
All 72 pairs of prefix label, final label and configured route matched. All
three detectors routed 12 of 12 English clips. Czech remained at 7 of 12 for
Tiny, 9 of 12 for Base and 10 of 12 for Small.

The installed build also routed the two separate fixtures in order
Czech → English → Czech, opening Orukeet → Zipformer → Orukeet with
Whisper Base. The three times from final recognition entry were
6.74, 4.00 and 6.28 s with one thread, and 6.13, 3.61 and 5.87 s with two.
Each Czech result differed from its reference by one word, and English
matched after case and punctuation normalization. This test uses digital
audio and runs each case once in each build.

```powershell
adb -s DEVICE shell am instrument -w -e routingThreadProbe true -e detectorModel whisper-base-lid -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#compareDetectorThreadsOnSameAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakRoutePower:I '*:S'
```

### Orukeet power workload on Huawei

The opt-in Orukeet mode ran two pairs of 20-second windows on the same
dashboard at fixed brightness. Idle used 198–264 ms of process CPU per
window. Orukeet used 4,856–4,941 ms, including integrity verification, native
initialization and one transcription of the 3.845-second English fixture.
The workload holds the recognizer during a clip-length wait and then
transcribes prerecorded audio. Microphone capture, routing, field insertion
and the timing of production preparation are outside this workload.

All four stages had 40 gauge samples spanning about 19.6 seconds. Huawei
reported USB connected and `NOT_CHARGING`, a 735,000 µAh charge counter that
stayed the same throughout, and no remaining-energy value. This run
establishes process CPU for the workload. Battery discharge remains
unmeasured.

```powershell
adb -s DEVICE shell am instrument -w -e powerBenchmark true -e powerOrukeet true -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#recordBatteryGaugeAndProcessCpuForRepresentativeWorkloads' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakPower:I '*:S'
```

For a physically unplugged run, use this same mode with
`-e powerBatteryOnly true` and the disconnect/reconnect procedure above.

### Longer routing windows on Huawei

The final-only probe used the same 24 FLEURS clips and a separate held-out set
of 24 clips. Routes were Czech to Orukeet and English to Zipformer. The
held-out manifest also included the three pinned German, Spanish and French
Parakeet clips plus six Slovak controls. The Slovak clips were the first six
distinct sentences sorted by SHA-256 of the WAV basename in the pinned
`sk_sk` development split, after filtering to at least 192,000 source
samples. The test marked these rows as `CONTROL` and left the languages
unconfigured. The manifest SHA-256 was
`5f03b45a1c66eedd9dfbb9841446000a67906e3a26f09fd9cf40a7deba4faabf`.

| Detector | Czech, first set | Czech, holdout | Unconfigured holdout rejected |
| --- | ---: | ---: | ---: |
| Tiny | 7/12 | 7/12 | 8/9 |
| Base | 9/12 | 10/12 | 9/9 |
| Small | 10/12 | 10/12 | 8/9 |

All three detected and routed all 24 English clips across the two sets.
Tiny and Small assigned the same Slovak control to Czech on the initial
check. After an initial missing route, the experiment tried up to 20 seconds
only when the trimmed recording contained more than the current 10-second
window. The 17 second checks included ten Czech cases and seven Slovak
controls. All still had no configured route. Each extra check took
424–2,500 ms with an already loaded detector. The app keeps its 10-second
final window. These are digital replays on USB power.

```powershell
adb -s DEVICE shell am instrument -w -e languageCorpus true -e lidFinalOnly true -e lidExtendedSeconds 20 -e lidHoldout true -e lidSlovakControls true -e routeCzechModel orukeet-v0-1-0-int8 -e detectorModel whisper-base-lid -e class cz.localvoice.app.LanguageCorpusInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakLid:I '*:S'
```

Repeat with Tiny and Small or omit the two holdout flags for the first set.

### Ranked language scores on Windows

The portable sherpa-onnx 2.0.3 CPU runtime evaluated the first and held-out
Czech and English sets above and the six Slovak controls. It used the same
Whisper Base and Small model files, verified against the catalog hashes.
The probe read all 99 scores from the
[offline recognizer result](https://github.com/k2-fsa/sherpa-onnx/pull/4143)
with `top_k_langs=99` and `max_tokens_per_second=0`. It checked the winning
label against the standalone detector for each window. Compared with the
Huawei labels, Base agreed on 51/54 clips and Small agreed on 54/54.

| Model | Czech first set, top 1 | Czech holdout, top 1 | Czech misses with Czech ranked second | Additional correct routes in the probe |
| --- | ---: | ---: | ---: | ---: |
| Base | 10/12 | 9/12 | 0/5 | 0 |
| Small | 10/12 | 10/12 | 4/4 | 1 |

The experimental rule considered another language only when the winner had
no configured route. It required the best configured candidate to score at
least 0.15 and lie within 0.10 of the winner. All 24 English clips already
routed correctly. The rule added no wrong routes on the six Slovak controls.
Small already misrouted one Slovak clip to Czech as its first choice.
Forcing a choice between Czech and English would also remove the refusal
for the other out-of-route clips.

This sample supports further testing of Small's scores. The app still uses
the standalone Android detector's single label. The probe used the Windows
offline recognition API and does not measure Android latency or power.

### Orukeet Czech and English in one microphone recording

The Huawei YAL-L21 ran the debug APK with SHA-256
`c491e751012052f36bf591259eb6cba1dadf67a31a36d9541cd2732a3e0780d3`.
Orukeet was selected directly in automatic language mode. Android reported
no default network. A separate native test editor played public audio at
media volume 10 of 15. The actual floating microphone recorded it into a
focused `EditText` with Gboard visible.

The isolated Czech control used the pinned 10.56-second FLEURS clip above
with 10 dB of playback gain. The mixed fixture joined the pinned English
clip and that Czech clip with 1.3 seconds of digital silence, for a total
of 15.705 s. The mixed PCM WAV SHA-256 was
`eb604a93972a40aae66baf4eec7fa58051fc2c03b3515a5c2779ef34274c0e2c`.

| Recording | Words in reference | Normalized word edits |
| --- | ---: | ---: |
| Czech control | 11 | 0 |
| English → Czech, run 1 | 28 | 1 |
| English → Czech, run 2 | 28 | 1 |

Each run preserved the original prefix until Stop and left the second field
intact. Both mixed runs preserved all 17 English words and ended with
`rozhodnutí soudu`. The only substitution was a misspelling of
`mimořádné`. These are two repetitions of one speaker playback fixture
with a deliberate pause. Continuous language changes without a pause and
the physical handoff between two distinct recognition models remain outside
this run.

A separate trial played the Czech clip, cancelled the recording, then
started again. The host automation returned from the second tap about
3.2 s after returning from Cancel. At that point the field still contained
its original prefix and the new recording was active. Playing Czech again
and pressing Stop produced all 11 words with one substitution, `soud`
for `soudu`. The second field remained intact. This exercises restart
with the automation delay.

### Orukeet language changes without an inserted pause

Huawei replayed FLEURS clips `11809492102821246284.wav` (Czech,
11 words) and `2074231104398719826.wav` (English, 18 words) from the
same pinned test sets. After PCM conversion, the probe trimmed each clip
to the first and last 20 ms frames at or above 0.005 RMS, with one extra
frame at each edge. It replayed both orders with zero or 1,300 ms of
inserted silence, plus the two isolated clips. The manifest SHA-256 was
`07d712992687557091c1c09f2cded259d5522a63bb2fd0855effa571a3f6519b`.

| Playback | Word edits / reference words |
| --- | ---: |
| Czech alone | 1/11 |
| English alone | 4/18 |
| Czech to English, no inserted pause | 18/29 |
| English to Czech, no inserted pause | 6/29 |
| Czech to English, 1,300 ms pause | 5/29 |
| English to Czech, 1,300 ms pause | 5/29 |

Without an inserted pause, the Czech-first replay dropped the English
clause in both runs. The longer gap retained both clauses in both orders.
The cropped English control already lost its final three words. The
untrimmed English source had two edits instead of four. Adding digital
silence to the cropped clip did not recover its ending.

A separate replay reconstructed the normal speech-gate window in the fixture
generator and compared it with 180, 300 and 520 ms of additional original
audio. The English clip had 4, 4, 5 and 4 edits respectively. The Czech control had zero
edits in every window. The base English decode took 631–633 ms and the
longest took 685–693 ms. These results do not justify adding a longer
fixed tail to each dictation.

Both switch directions were decoded twice through `LocalRecognizer`
with Orukeet's pause handling enabled. The mixed clips took
1.22–1.34 s to decode, with the model already loaded. Verification took
0.90–1.03 s and initialization took 2.80–2.84 s across the three runs.
These timings cover prerecorded audio with USB connected. The mixed
clips join separate speakers and do not establish accuracy during live
code-switching within a sentence.

### Recovering an omitted Orukeet suffix

On Huawei YAL-L21 with USB power and no active network, Orukeet used the
[pinned runtime's token times and durations](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/csrc/offline-recognizer-transducer-impl.h#L62-L70)
to identify audio left after the last emitted token. The candidate tried one
suffix per recording, with a 120 ms margin and at least 600 ms of nonquiet
audio. Both versions used the same pause handling. Paired tests alternated run
order while keeping one loaded engine.

| Replay set | Cases | Reference words | Word edits before and after | Transcripts changed |
| --- | ---: | ---: | ---: | ---: |
| Initial single-language clips | 24 | 496 | 79 to 79 | 0 |
| Initial Czech and English joins | 14 | 598 | 117 to 100 | 2 |
| Held-out single-language clips | 24 | 485 | 63 to 63 | 0 |
| Held-out Czech and English joins | 14 | 578 | 203 to 145 | 6 |
| Held-out clips with added noise at the end | 2 | 55 | 10 to 10 | 0 |

No replay had more word errors with recovery enabled. The eight replays
with changed text took 0.28 to 0.83 s longer to decode. Combined process CPU
for the mixed replays rose from 113.96 to 125.70 s. The added noise produced
no extra text in the two tested clips and still increased decode time.
These runs use prerecorded audio and a loaded model. They measure neither
microphone-to-field latency nor battery use.

The controls used the following male clips from the pinned FLEURS test split,
with ascending basename SHA-256 order within each set and no shared sentences
between the sets in the same language. The first Czech archive did not match
its upstream hash and excluded some eligible files from selection. Reextracting
the exact measured clips from the checksum-verified upstream archives reproduced
both manifests byte for byte, including every WAV hash and word reference.
The manifest SHA-256 values were
`f4cae821d0e2ab2cee108fe6300780d55e4807135cfed423aa533cf7a6428804`
and `fbe019546e4d18882cebaf3da29016d9d85bb3e124f739e2968696bcd815ac98`.

```text
Initial Czech
13554727674844885849 11809492102821246284 10536307417697686214 1544660163287330398
15302610517069551557 10711023240788463910 15929511839221767915 1112606162691901039
15279740809336498560 14771877705683285336 10881072138919672622 15840311616237035465

Initial English
2074231104398719826 1722118868151836971 13070914954918539330 5381110210154713971
5904418145588789259 16702780028313283623 11426556553252626005 11766033532714442721
1003119935936341070 6351367445025505944 8613346643514615014 13542330409815692480

Held-out Czech
15967338749941539194 1091883522718107402 14590978652208460860 13235121381305817419
16138035954406315958 16256536238872208520 15400682589196331483 1107437217543355531
11336970616988680660 14958714590510576151 15438020825882821255 11528935900823465953

Held-out English
9622275213947999273 17476880836582943567 14836289886440749215 10471564175308895403
9113447011736256545 10536763405165824117 7912552494860461835 5407053594615190090
5910253289107526048 941860798944293989 14240553912561192306 8395660467583137383
```

The initial mixed pairs used the two clips from the previous section and
the first and last remaining clips in each language. Holdout pairs used
positions 1, 6 and 12 in each language. Both orders used zero or 200 ms of
inserted silence. Each set also tested its first pair with 1,300 ms.

For the regression test, convert the two pinned clips used in the previous
section and copy them as
`files/orukeet-tail-probe/cs-11809492102821246284.wav` and
`files/orukeet-tail-probe/en-2074231104398719826.wav`. Install Orukeet.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetTailRecovery true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetRecoversAnOmittedClauseWithoutAnInsertedPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

On the final app build, both repetitions of the regression had 18 word
edits with recovery off and five with recovery on. Three nearby tests also
passed on Huawei without a network. They cover clean pauses, a click in a
pause with recovery disabled, and Czech to English to Czech routing over
three separate recordings.

### Suffix-only retries after language routing refuses a clip

Whisper Base on the Huawei reproduced the 24-clip set and the 33-clip
holdout with the recorded manifest hashes. The first 10 seconds routed
9/12 and 10/12 Czech clips. All 24 English clips chose Zipformer and all
nine unconfigured controls in the holdout were refused.

On an initially refused clip, the same loaded detector tried the final
4, 6 and 8 seconds of gated audio when that window omitted a nonempty
prefix. Four and six seconds recovered the same Czech clip from the
first set. The holdout recovered no Czech clips. A 4-second window and a
6-second window each incorrectly assigned a different Slovak clip to
Czech. The app keeps the first-window routing rule.

```powershell
adb -s DEVICE shell am instrument -w -e languageCorpus true -e lidFinalOnly true -e lidSuffixSeconds 4,6,8 -e lidHoldout true -e lidSlovakControls true -e routeCzechModel orukeet-v0-1-0-int8 -e detectorModel whisper-base-lid -e class cz.localvoice.app.LanguageCorpusInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakLid:I '*:S'
```

Omit the two holdout flags for the first set.

### Deferred streaming load at speech onset

A prototype waited for a speech onset before verifying and loading
Nemotron. An isolated test editor on the Huawei opened the actual floating
microphone without playing a clip. In a paired sample taken approximately
eight seconds after the tap, process CPU was 8.00 s on the original build
and 0.46 s on the prototype. Process PSS above its pre-tap sample was
744.1 MiB and 2.1 MiB respectively. The phone remained on USB. These were
process measurements, without a battery-discharge measurement.

The same editor then played the pinned Czech recording through the phone
speaker at volume 11 of 15 and with 10 dB gain. The first field update
arrived 4.38 s after playback started on the original build and 7.07 and
7.29 s in two prototype runs. Stop completed insertion and Undo restored
the original field. The second field remained unchanged. One prototype
run inserted extra words during the quiet period before Stop.

The digital comparison used the same 16 kHz Czech PCM with two seconds
of silence before the clip and one second after it. The two streams used
the same loaded Nemotron with the Czech hint and the same 4,096-sample
capture chunks. The prototype retained a bounded lead-in and decoded
three word edits against two when streaming all samples from the start.
The prototype was reverted due to the accuracy loss and later preview.
No shipping power saving or Samsung timing is inferred from these runs.

### Live PCM buffer reuse on Huawei

The microphone callback now forwards the PCM16 block held by the recording.
Direct streaming reuses its conversion buffer for blocks of the same size.
Stop still reads every captured block in order.

On Huawei, a synthetic workload of 3,515 blocks of 4,096 samples produced
the same checksum with both conversion paths. Creating one `FloatArray`
per block used 57,589,760 bytes of array payload across the run. Reusing the
buffer used 16,384 bytes. These counts exclude array headers, the shared
PCM16 capture blocks and native inference. They describe payload allocated
over the run, separate from peak RAM or battery discharge.

The prerecorded Czech clip matched at all 42 Nemotron partial reads and
at Stop. The English clip matched at all 16 Zipformer partial reads and at
Stop. A separate Czech, English, Czech replay selected Orukeet, Zipformer,
then Orukeet with 1, 0 and 1 word edits. All three device tests passed on
Android 10 over USB. This run used prerecorded PCM and synthetic samples.

```powershell
adb -s DEVICE shell am instrument -w -e pcmRelayAllocation true -e pcmRelayReplay true -e routeCzechModel orukeet-v0-1-0-int8 -e detectorModel whisper-base-lid -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#measurePcmRelayBufferReuseWithoutInference,cz.localvoice.app.RecognitionModelInstrumentedTest#pcm16RelayMatchesFloatPreviewAndFinalOnTheSameSamples,cz.localvoice.app.RecognitionModelInstrumentedTest#installedLanguageDetectorSwitchesBetweenCzechAndEnglishRoutes' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

### Full model verification on Huawei

Model verification now reads sequentially into a buffer of up to 128 KiB.
The baseline used 8 KiB reads through a buffered wrapper. Both builds
check the pinned size and hash each file to EOF before granting the lease.
The buffer is scoped to one file check. Both builds in this comparison ran
a full SHA-256 check on the first use of each model in a dictation.

On Huawei Android 10 with USB attached, the same instrumentation APK
ran baseline, candidate, candidate, then baseline. Each run warmed both
installed models once and measured five full verifications per model.
The following medians cover ten checks per build and model. Native model
loading and inference are outside this measurement.

| Installed model | Elapsed, baseline to candidate | Process CPU, baseline to candidate |
| --- | ---: | ---: |
| Orukeet INT8, 671,476,984 bytes | 838 to 553 ms | 846 to 559.5 ms |
| Qwen3 1.7B, 977,184,032 bytes | 1,200 to 767 ms | 1,201.5 to 769.5 ms |

The candidate passed the Czech, English, Czech routing replay with Orukeet,
Zipformer, then Orukeet and 1, 0 and 1 word edits. The separate Qwen3 1.7B
test passed all seven preset English and Czech corrections and literal
dictation cases. On this run, its first edit including engine load took
49.1 s after file verification. The six subsequent edits took 12.3–13.3 s.
Battery discharge and Samsung timing were not measured.

```powershell
adb -s DEVICE shell am instrument -w -e verifyBenchmark true -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#measureInstalledModelVerification' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

#### Reusing recent verification during dictation

The first runtime check reads the pinned files and checks their SHA-256
hashes. With a new lease, the process can reuse the check for 60 seconds
when the installation marker and file versions still match. The version
includes the device, inode, size, modification time and status change time.
Files changed in the current clock second get a full check. The process
keeps at most eight results. Explicit verification, model benchmarks and
installation read and hash the files. A storage fault that leaves metadata
unchanged may only be detected by the next full check.

The timings below cover a verified lease for each model, including the
marker and file checks. The benchmark warms both models once, then measures
five repeat checks per model. It runs without loading a native engine.
Huawei YAL-L21 on Android 10 ran both builds on USB power with no default
network. Times are medians in milliseconds at the timers' 1 ms resolution.

| Installed model | Elapsed, baseline to updated | Process CPU, baseline to updated |
| --- | ---: | ---: |
| Orukeet INT8, 671,476,984 bytes | 539 to 1 ms | 544 to 1 ms |
| Qwen3 1.7B, 977,184,032 bytes | 766 to 1 ms | 774 to 1 ms |

The integrity test reused unchanged files and then rewrote one file while
preserving both its size and modification time. The provisional check
rejected it and kept the installation marker. The definitive check rejected
it and removed the marker. Another run replaced the file with a different
inode of the same size and modification time. Both the runtime check and
explicit verification rejected it.

The updated build passed the pinned Czech, English, Czech replay with
VoxLingua. It selected Orukeet, Zipformer, then Orukeet, with one, zero, and
one word edits. The Orukeet trial also passed while a dictation held a lease
for its files. The trial preserved the dictation settings. Device teardown
verified the original APKs and preferences.

Baseline debug APK SHA-256
`317061c44fa24c012984268682da62bc3cc6cfdc2a54d56694b3c1208c606867`.
Updated debug APK SHA-256
`4b674458f0152db7c08778ded8d3bf9e251f42e533415c8f71a7fff4c3eff297`.

```powershell
adb -s DEVICE shell am instrument -w -e verifyBenchmark true -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#measureInstalledModelVerification' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#rejectsChangedFilesAfterARecentVerification' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Model trial with a prepared dictation lease

On the Huawei, the trial first decoded the pinned English fixture in Orukeet.
The test then used the real dictation file owner to verify and hold the same
model before calling the production trial transcription again with identical
PCM. On baseline APK
`01aa909c7a9e0622db2438556d2a080f16b343983d93e59c34aa98fe3bf6a2d2`
the second trial stopped at model verification. On updated APK
`2d1512d0f27a1f55534aae43c7619350f577ab688748eacfc36c5f87168d126c`
both trials returned identical text matching all 17 reference words.
The test checked that saved dictation settings were equal before and after.
It used prerecorded PCM, USB power and no default network.

The repository regression verifies that a remaining reader blocks deletion
and download, even after the first reader closes. Changing one file to
different bytes of the same size is rejected by a new verification while
another lease is active. A provisional check leaves the ready marker in
place. A normal check removes it and releases its own read lease.

```powershell
adb -s DEVICE shell am instrument -w -e tryModelReplay true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#modelTrialUsesItsOwnChoiceWithoutChangingDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Model availability checks during routing

Route selection checks the files and ready marker for the chosen model.
The previous selection scanned all 11 speech models before making the same
choice. In these builds each dictation still ran a full SHA-256 check on
first use.

The installed debug APK, SHA-256
`f6941c7a61fb447f053e1618c2b82ada77d5c45a5a2ee041e01ce972f183113b`,
ran both selection paths on Huawei YAL-L21 (Android 10, USB connected).
Each batch ran 100 cycles of three decisions: Czech to Orukeet, English to
Zipformer, and an unmatched Slovak label to automatic Orukeet. Both paths
agreed on all choices. The figures are medians of four warmed batches per
path divided by 300 choices per batch.

| Selection cost per choice | Previous catalog scan | Selected model only |
| --- | ---: | ---: |
| Elapsed time | 1.49 ms | 0.22 ms |
| Process CPU time | 2.07 ms | 0.32 ms |

The benchmark covers selection and file metadata checks. It does not
measure hashing, inference, microphone-to-text latency, or battery discharge.

The same build passed the saved-routing test with VoxLingua and no
default network. The Huawei played both pinned fixtures through its speaker
and recorded them through its microphone. Manual Czech and English each had
zero word edits. The next three recordings routed Czech, English, and Czech
to Orukeet, Zipformer, and Orukeet with 1/11, 0/17, and 1/11 word edits.
Final recognition took 4.81 s, 2.44 s, and 4.69 s from entry into the
final recognition path. The two settings files matched their pre-test hashes.

```powershell
adb -s DEVICE shell am instrument -w -e routeReadinessProbe true -e class 'cz.localvoice.app.DictationPowerInstrumentedTest#measuresModelReadinessDuringRouteSelection' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e savedRoutingCheck true -e savedRoutingMicrophone true -e savedRoutingDetector voxlingua107-ecapa-int8-lid -e class 'cz.localvoice.app.DashboardInstrumentedTest#savedModelSelectionsAndLanguageRoutesDriveNativeDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

#### Czech and English routing through the floating microphone

The opt-in overlay test runs English, Czech, then English through the
speaker and physical microphone. It uses VoxLingua with Czech assigned to
Orukeet and English to Zipformer. Moonshine Tiny English is the direct
model. It supports only English and finishes after Stop. Automatic fallback
is off. The test checks both English previews before Stop and all three final
insertions in an Android editor with the keyboard open. Each Undo must restore
the original text and caret.

On the USB-powered Huawei YAL-L21 with no default network, the full sequence
passed. Both English transcripts matched all 17 reference words and Czech
matched all 11. The final English preview arrived 6.465 s after starting
dictation, including the fixture's playback lead time. Stop to commit took
0.537 s for the final English recording and 4.755 s for Czech. An earlier
run inserted Czech with one word edit and failed the boundary-word check.
These are separate recordings of two pinned speaker fixtures. Both settings
files matched their original hashes afterward. The debug APK SHA-256 was
`47599799017218392abb4d7f6001540bc9c9d0e5fbcbeaf31db7533fdf9d2c0a`.

On the diagnostic build used below, both English recordings again matched
all 17 words. Czech reached the editor in 4.797 s after Stop with two
word edits, including the last word. The test failed its Czech accuracy
check after all three recordings and Undo checks finished. Both settings
files again matched their original hashes. A separate
[paired audio test](#isolating-the-end-of-the-czech-speech-window) checked
whether retaining the recorded suffix helps the last word.

Stage both pinned `parakeet-en.wav` and `parakeet-cs.wav` files. Install the
four models, accept the disclosure, and grant microphone permission.
Use the built-in speaker at media volume 10 of 15. After the test reports
`routed_overlay stage=waiting_for_service`, enable the accessibility service
and keep the temporary editor open. On this Huawei, reinstalling the same
debug APK cleared a stale accessibility binding after the first attempt.

Preview 8 at `4f62369` repeated the routing check with Orukeet phrase
previews enabled. Both offline Huawei runs started instrumentation with
the service off and enabled it after `routed_overlay stage=waiting_for_service`.
Both displayed the Czech preview and restored the original editor with Cancel.
VoxLingua selected Orukeet for final Czech and Zipformer for final English
in both runs. The test checked the inserted text and Undo for both languages.

| Input on USB-powered Huawei YAL-L21 | Czech and its boundary words | English | Strict test |
| --- | --- | --- | --- |
| Built-in speaker to hardware microphone, media volume 10/15 | 1 edit in 11 words. First word matched. Last word differed. | 0 edits in 17 words | Failed the Czech last-word check |
| Pinned PCM at the recorder's read cadence | 1 edit in 11 words. Both boundary words matched. | 0 edits in 17 words | Passed |

During the acoustic run the first Czech prefix was classified as Japanese.
The longer preview window recovered Czech before Stop, and the final check
confirmed Czech. The two runs verify both final model choices. The unmatched
Czech ending is still reproducible from the microphone and the recordings
do not establish population accuracy. The debug APK SHA-256 was
`358098e14e658034c4a8b7d9cf4bee1d0e24dc6fcca14baab752405a80a031ab`.
The original packages, settings and media volume were restored.

A separate WebView app on the same APK also received the pinned Czech
fixture through the hardware microphone. VoxLingua selected the Czech
Orukeet route, and the HTML input received live text. The final result
matched all 11 reference words after case and punctuation normalization.
The test confirmed the preview after 11.730 s and the final text 1.691 s
after Stop. Undo restored the text and caret, and the password field
stayed protected. This was one HTML input test.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e webDictation true -e webDictationLanguage cs -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesDictationIntoALocalWebEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Orukeet preview on a mixed language route

With live preview enabled, Orukeet can show phrases if the early detector
selects its route. The historical runs below also had a streaming route.
An inconclusive prefix can show one preview if the existing 10-second
window confirms Orukeet during recording. Stop still uses the final audio.
Add `-e routedOrukeetPreview true` to the test above to check Czech text
before Stop, restore the editor with Cancel, then check final insertion,
Undo and the English route. Use `-e routedDetector whisper-base-lid` to
exercise the same test with Whisper Base. The default detector is VoxLingua.

On the USB-powered Huawei YAL-L21 without a default network, the previous
APK `a4dbdaf62a1000225a6dd930c7b205ef0f447f1f8016ed6a9e95a98249beab1d`
passed the English control and reached Orukeet preparation for Czech.
The check for Czech preview text before Stop timed out. On a separate
two-phrase Czech playback, that APK committed at 2.949 s after Stop with
three word edits in 22 words and missed the last word.

Experimental builds continued to show routing errors on the microphone
fixtures. VoxLingua returned Faroese on the first three seconds of one
Czech capture. A six-second retry returned Basque on that same capture
and did not recover two English runs either. Android showed an active
built-in microphone patch during the Czech capture. The extra retry was
removed. In a separate Czech capture, Whisper Base selected English and
opened Zipformer. These playback runs did not establish a successful Czech
preview, its Cancel behavior, or a comparable Stop latency on the candidate.

The candidate APK `7ee6afd41d0a26c008aedd2a90d35e529b22c7cff2163755178b4f86685bb3f1`
passed the Huawei dashboard routing test in 26.208 s. That test checked
the timing labels, saved the Czech and English routes, and ran native Czech,
English and Czech dictation on the pinned digital inputs. The saved
preference hashes matched afterward. This run used digital replay and
the phone had an active default network.

```powershell
adb -s DEVICE shell am instrument -w -e savedRoutingCheck true -e class 'cz.localvoice.app.DashboardInstrumentedTest#savedModelSelectionsAndLanguageRoutesDriveNativeDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Short batch dictation alongside a streaming route

With Czech assigned to streaming Nemotron and English to batch Parakeet TDT
v3, the Huawei debug relay supplied the same pinned English PCM to the
floating microphone on both builds. Live Preview was enabled. VoxLingua
identified the 50,304-sample prefix as English, and the editor stayed unchanged
before Stop. The baseline reused that prefix choice and skipped final language
detection. The updated build classified the final window and selected the
same English route. Both builds wrote all 17 reference words with the correct
caret, and Undo restored the field. Insertion took 5.363 s on the baseline and
5.283 s on the updated build in these individual runs.

The focused test failed on the baseline because the final detector event was
missing. It passed on the updated build. The debug APK hashes were
`73113ce399200f556ffb62309431d55b6983857ea56480b17c029dc2c09bbd7b` and
`26be07c72366156f5544410973f48082cad3fc929b982b7c14e0352af926d3c1`.
The phone was on USB without a default network. The paired regression uses
paced PCM through Android's editor and the production routing service.

The updated build also passed with the phone's speaker and microphone at
media volume 10 of 15. VoxLingua classified the final window as English.
Parakeet inserted all 17 words 5.074 s after Stop, and Undo restored the text
and caret. The test finished in 12.272 s. Device settings and APKs were restored.

A separate paced PCM control on the updated build showed Orukeet's Czech
preview before Cancel and before Stop. Zipformer showed the English preview
before Stop. The final Czech transcript had one edit in 11 words, with both
boundary words correct. English matched all 17 words. Cancel and Undo restored
the original text and caret. This control finished in 34.916 s on Huawei.

Stage `files/parakeet-en.wav` and use the same keyboard, permissions and
service setup as the floating-microphone routing test above. Install
Moonshine Tiny, Nemotron, Parakeet TDT v3 and VoxLingua before running.

```powershell
adb -s DEVICE shell am instrument -w -e shortMixedBatch true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#rechecksTheShortBatchRouteAtStopWhenAnotherRouteStreams' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `routedPcmReplay` for the speaker and microphone run.

#### Orukeet with batch routes

The original test build
`34ba153de397cc8cf14d93e7cc342749c7d8d2f9a98d1c7f25514b9b3ec145e2`
proceeded to recording with Czech assigned to Orukeet and English to
Parakeet TDT v3, then timed out waiting for Czech preview text. With an
installed Orukeet route, Live Preview now enables phrase previews without
a separate streaming model. An initial label for a batch model that has
no preview leaves its route decision to Stop in this configuration.
Orukeet can still prepare during longer recordings when Live Preview is
off. With a selection in the editor, replacement still occurs after Stop.

The test uses the two pinned fixtures above. It checks the visible Czech
preview and Cancel, then commits Czech and English with their configured
model and restores the original text and caret with Undo. The English
field must remain unchanged before Stop.

On debug APK
`3edc3b8f8a6015659cb09700a93b90213b655b4642eb091d364f6f7d2ad05898`,
the offline Huawei YAL-L21 showed Czech at 10.798 s on the Cancel
recording and 9.847 s on the Stop recording. Czech used Orukeet with one
word edit out of 11. English used Parakeet TDT v3 and matched all 17
words. Stop to insertion took 1.759 s for Czech and 5.075 s for English.
Cancel and both Undo checks passed with the original caret. This run
fed pinned PCM at the real recording cadence with USB attached.
The Zipformer control on the same APK also passed. It showed English
before Stop at 6.271 s and committed in 0.527 s after Stop, with zero
English edits and one Czech edit.
The dashboard also passed after hiding the English Zipformer marker.
It displayed the Czech phrase timing and kept the missing English model
visible. The test restored the marker and configuration.
With Live Preview off, a long Czech Cancel restored the editor in 282 ms.
The next recording prepared Orukeet again and committed 2.397 s after Stop.
Two short Czech recordings verified the files before Stop and committed
in 4.529 and 4.486 s. The editor stayed unchanged during these recordings.
The delayed final write test with preview off also passed through the
physical microphone, including rollback before Copy.

Speaker-to-microphone runs on an intermediate app and on the final APK
selected both configured models. The early Czech labels were incorrect,
and the 10-second route picked Czech and showed an Orukeet preview before
Stop. The final build showed the preview at 15.599 s before Cancel and
14.814 s before Stop. English had zero word edits on both builds. Czech
had five and eight edits out of 11, respectively, and failed the accuracy
check in both runs. Cancel and Undo restored the editor. The recordings
used the built-in speaker and microphone with the phone on USB and no
default network. These runs do not establish reliable acoustic accuracy.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOrukeetPreview true -e routedEnglishModel parakeet-tdt-v3-int8 -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `routedPcmReplay` to test the captured microphone signal using
speaker playback. This covers separate Czech and English recordings.

#### Paired routing windows on the same microphone capture

The Huawei YAL-L21 played the pinned English and Czech fixtures three
times each through its built-in speaker at media volume 10 of 15. The
test held all six recordings in memory. Each detector received the same
microphone input. The test replayed the actual capture chunk sizes through
the production prefix reader. It also classified up to six seconds
starting at the same sample, and the production final routing window for
each detector. Two digital controls used the same playback gain and
silence padding. Android showed the built-in microphone as an active
input for `VOICE_RECOGNITION`. The device was on USB without a default
network. The candidate APK SHA-256 was
`7ee6afd41d0a26c008aedd2a90d35e529b22c7cff2163755178b4f86685bb3f1`.

| Input | VoxLingua prefix / six seconds / final | Whisper Base prefix / six seconds / final | Orukeet word edits |
| --- | --- | --- | ---: |
| English digital | en / en / en | en / en / en | 0 of 17 |
| Czech digital | cs / sk / cs | fi / cs / cs | 2 of 11 |
| English microphone | 0/3 / 1/3 / 1/3 correct | 3/3 / 3/3 / 3/3 correct | 17, 17, 4 of 17 |
| Czech microphone | 0/3 / 0/3 / 0/3 correct | 0/3 / 0/3 / 0/3 correct | 11, 11, 11 of 11 |

Both speech ranges started at the first sample on all six microphone
captures. The digital ranges started at 0.440 s for English and 2.640 s
for Czech, including the speaker's leading padding. Czech RMS ranged
from 0.199 to 0.309 across microphone captures and was 0.076 on the
digital control. The test completed in 82.188 s. It verified the digital
transcripts and recorded all 48 detector decisions. It does not require
the microphone labels to match.

A separate audible-loopback check played four seconds of digital silence.
The microphone capture crossed the ordinary speech gate from sample zero.
Its highest 20 ms RMS was 0.561 of full scale. The existing quiet-speech
Silero check did not confirm speech, yet Orukeet returned six words on
the ordinary path. Neither spoken control in that run matched a route,
and the audible-English assertion failed. The evidence establishes
degraded input during this speaker-to-microphone setup and an ordinary
gate false positive relative to the supplied stimulus. It leaves the
noise source and the result with a human speaker unresolved. Neither
detector change nor a six-second window recovered Czech on these samples.

The repeat with `quietAcousticAdmissionProbe=true` checked the existing
Orukeet retry VAD against the same ordinary-gate span in each case.
It accepted both digital speech controls, the microphone capture
with silent playback and the microphone capture with click playback.
The ordinary path returned three and five words on the two acoustic
controls. This repeat had an active default network and used the already
installed local models. The spoken captures recovered. VoxLingua selected
Zipformer for English and Orukeet for Czech, with one word edit each.
The Czech capture RMS was 0.035. The audible-English assertion passed
and the run finished in 46.582 s. The retry VAD did not distinguish the
controls in this setup, so this probe adds no speech-admission rule.

The floating-microphone rerun timed out waiting for the Czech preview.
VoxLingua labeled the first window Basque. A second run removed the
initial interval identified by the digital energy gate from the Czech
playback WAV and kept the rest of the phrase. VoxLingua labeled that
microphone prefix Shona, and the preview assertion again timed out.
The unmodified playback remains the default in the overlay test.

```powershell
adb -s DEVICE shell am instrument -w -e pairedRoutingWindows true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesRoutingWindowsOnPairedMicrophoneAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e quietAcoustic true -e quietPlaybackDb 0 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#measuresQuietSpeechThroughTheHardwareMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e quietAcoustic true -e quietPlaybackDb 0 -e quietAcousticAdmissionProbe true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#measuresQuietSpeechThroughTheHardwareMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOrukeetPreview true -e routedCzechTrimLead true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Paired repeat and live editor verification

On 2026-12-03, the same offline Huawei repeated the paired test at media
volume 10 of 15, with USB connected. Android reported an active 16 kHz
`VOICE_RECOGNITION` capture patched to the built-in microphone. All 48
detector results were recorded. The digital controls reproduced the
earlier labels and word-edit counts. The paired test passed in 79.902 s.

| Microphone input | VoxLingua prefix / six seconds / final correct | Whisper Base prefix / six seconds / final correct | Orukeet edits per recording |
| --- | --- | --- | --- |
| English | 3/3 / 3/3 / 3/3 | 3/3 / 3/3 / 3/3 | 1, 0, 0 of 17 |
| Czech | 3/3 / 3/3 / 3/3 | 0/3 / 3/3 / 3/3 | 0, 1, 2 of 11 |

Both routing starts were at 3.08 s for each Czech capture. Czech capture
RMS was 0.0330 to 0.0347 of full scale, compared with 0.199 to 0.309 in
the earlier degraded batch. Each of those degraded captures started its
routing window at sample zero and had 11 word edits. The repeat shows
capture quality varied and that Whisper Base missed the short Czech
windows even on these intelligible captures. The source of the degraded
signal remains unresolved.

The separate floating-microphone run used `routedOrukeetPreview=true`.
VoxLingua first returned `ja` on the Czech Cancel recording and then `cs`
on the six-second retry. Orukeet showed preview text and Cancel restored
the editor text and caret. The next Czech recording selected Orukeet at
preview and Stop. English selected Zipformer at preview and Stop. Both
final results reached the editor and passed Undo. The test finished in
40.479 s and failed its Czech accuracy assertion because Orukeet missed
the final word. The Czech transcript had one edit in 11 words. The
English transcript matched all 17 words. Both runs restored the original
APKs and preference checksums.

The app and test APK SHA-256 values were
`53f22e51e6e2b46e145db57ff97eeb90a0172458fca31fb38c332e5ec061dd53` and
`e6adc6a3e631e906ff8dfc9ab8235e49a870fed50532100b69e8208de19dff99`.

#### Paused preview routing on paired microphone captures

The probe adds three Czech runs with a 2.6-second hold after playback to
the paired routing test above. The Huawei YAL-L21 was on USB with no
default network. Android reported an active built-in microphone patch.
It played the same pinned English and Czech clips through its speaker at
volume 10 of 15, with the existing Czech gain. The test replays the
captured chunk boundaries in memory. It scores the first window available
during a pause using the same sample range rules as final VoxLingua
detection. A window needs another second after the prefix, five to less
than ten seconds in the gate's routing range, and 800 ms after the last
active frame, including gate padding.

| Microphone input | VoxLingua prefix / six seconds / final correct | VoxLingua pause window correct / available | Orukeet edits per recording |
| --- | --- | --- | --- |
| English | 3/3 / 3/3 / 3/3 | None available | 0, 0, 0 of 17 |
| Czech | 3/3 / 3/3 / 3/3 | 2/2, available for 2/3 | 0, 0, 2 of 11 |
| Czech with hold | 2/3 / 3/3 / 3/3 | 3/3, available for 3/3 | 3, 1, 2 of 11 |

VoxLingua returned `ja` on the only incorrect Czech prefix. The fixed
six-second window, pause window and final window all returned `cs` on
that recording. The pause window was available 10.752 s after capture
started and 3.768 s before it ended. Warm inference took 269 ms wall
time and 489 ms process CPU. The two pause windows on Czech runs without
the hold were available 1.088 s before capture ended. Both had already
been identified correctly at the prefix. These times exclude window
selection, model initialization, recognition and the editor write.

Whisper Base classified 1/6 Czech microphone prefixes correctly and
6/6 in both later windows. It classified all English microphone windows
correctly. The digital controls had zero English edits and two Czech
edits in Orukeet. VoxLingua returned `sk` on the fixed six-second Czech
digital window and `cs` on its prefix, pause and final windows.

The test completed in 133.332 s with all 99 input, ASR and detector rows.
It measures detection on repeated playback of two clips. The pause
window remains diagnostic pending evidence that it can recover unknown
prefixes on more voices and produce a visible preview before Stop.
The debug APK SHA-256 was
`c0fc5381127d3cf3664cb23bb1b4268612aa67eb43a1ebc0e522b9fa968d075a`.

```powershell
adb -s DEVICE shell am instrument -w -e pairedRoutingWindows true -e pauseRoutingProbe true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesRoutingWindowsOnPairedMicrophoneAudio' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Recovering a missing live route

With VoxLingua and live preview enabled, an opening without a usable
configured route gets one more check after at least six seconds of audio
from the routing start. The check keeps the original lead-in and every
sample consumed for the preview. Stop confirms the language on the final
audio. The optional language-change fallback takes its starting language
from the opening check.

The paired digital probe on the offline USB-powered Huawei used the
57 pinned FLEURS and control inputs above, with 4,096-sample reads and
both Czech and English routes installed. Later windows were tried only
after the opening produced no usable route.

| Outcome | Opening | Six-second retry | Eight-second comparison |
| --- | ---: | ---: | ---: |
| Correct Czech route | 16/24 | 18/24 | 18/24 |
| Correct English route | 21/24 | 24/24 | 24/24 |
| Unconfigured inputs without a route | 9/9 | 9/9 | 9/9 |

Seventeen inputs supplied a six-second retry window, including six of
the nine control inputs. Warm six-second inference took 182–199 ms. This
excludes collection time and native engine initialization. The final
unpadded ten-second probe selected 22/24 Czech and 24/24 English routes.

The test in the separate WebView replayed two of the pinned fixtures at
the recorder's PCM16 read cadence. The old build labeled the openings
`hr` and `af` and both results appeared after Stop. The new build found
`cs` and `en` on the longer window and inserted both previews before Stop.
The test checks the final model and language, word edits against the old
build's counts, surrounding text, and the original text and caret after
Undo. These are replay checks.

| Replay with the same PCM16 | Original word edits | New word edits | Original Stop to result | New Stop to result |
| --- | ---: | ---: | ---: | ---: |
| Czech, Orukeet | 8 | 8 | 5.549 s | 2.126 s |
| English, Zipformer | 18 | 16 | 3.924 s | 0.959 s |

The test checked for live text after each complete fixture had been fed,
11.807 s after Start in Czech and 17.795 s in English. These are confirmation
times that include fixture duration. The original build failed the live-text
assertion in both cases and passed the final-result and Undo checks.

Four controls used the Huawei speaker and microphone with the original
`parakeet-cs.wav` and `parakeet-en.wav` fixtures in the separate WebView.
The opening chose the correct language in all four, and each showed
text before Stop and passed Undo and the password-field check. The three
Czech runs had one word edit each out of 11. The English run had zero out
of 17. Confirmation after Stop took 1.739–1.963 s in Czech and 0.698 s in
English. The app ran without an active default network. USB remained connected.

The debug APK SHA-256 for the editor checks was
`961cb8dcd11918480c4a8adc2d4b947de6edf3b8dea5ffa0306b35ebbf399ea6`.

For the WebView replay, copy `cs-15929511839221767915.wav` from the held-out
corpus to `files/retry-cs.wav`. Copy `en-11766033532714442721.wav` from
the first corpus to `files/retry-en.wav`. The test checks their hashes.
Use the existing WebView service and microphone setup.

```powershell
adb -s DEVICE shell am instrument -w -e languageCorpus true -e lidLiveRetryProbe true -e detectorModel voxlingua107-ecapa-int8-lid -e routeCzechModel orukeet-v0-1-0-int8 -e class cz.localvoice.app.LanguageCorpusInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e webDictation true -e webDictationRetryReplay true -e webDictationLanguage cs -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesDictationIntoALocalWebEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Add `-e lidHoldout true -e lidSlovakControls true` for the held-out corpus
or set `webDictationLanguage` to `en` for the English editor replay.

#### Twenty dictations with alternating languages

Run the routed overlay test with 10 English and Czech pairs in succession.
It uses the same native editor, keyboard, service and app process for the
whole run. VoxLingua routes English to Zipformer and Czech to Orukeet with
text cleanup off. The phone's speaker plays the pinned `parakeet-en.wav`
and `parakeet-cs.wav` recordings and the real microphone records them.
The test taps Stop as soon as the device finishes playing each recording.
It checks for a recognizable preview just before Stop, checks the final
model, text and caret, then verifies that Undo restores the field before
the next recording. An absent preview is recorded as a timing outcome.

On the Huawei YAL-L21 with no default network and USB connected, two
20-dictation runs kept the same process through each run. All 40
dictations inserted text using the configured model and language. Undo
restored the text and caret in every case. The first run used Orukeet
for Czech and took 208.5 s. The second used Parakeet TDT v3 and took
242.2 s. Each run captured fresh microphone audio from the same clips.

Both runs failed the strict Czech transcript check. Orukeet changed the
last word on attempts 4, 8, 10, 14 and 16. Parakeet changed the last word
on attempts 4, 16 and 18. Across 110 reference words per model, Orukeet
made 11 word edits and Parakeet made four. English matched all 17
normalized words on every attempt with either Czech model.

| Route | Matched transcript | Recognizable text before Stop | Stop to insertion, median / longest | First five / last five median |
| --- | ---: | ---: | ---: | ---: |
| English, Zipformer in the Orukeet run | 10/10 | 0/10 | 1.621 / 1.907 s | 1.607 / 1.634 s (+1.7%) |
| Czech, Orukeet | 5/10 | 7/10 | 1.801 / 2.823 s | 1.959 / 1.760 s (−10.2%) |
| English, Zipformer in the Parakeet run | 10/10 | 0/10 | 1.611 / 1.752 s | 1.596 / 1.625 s (+1.8%) |
| Czech, Parakeet TDT v3 | 7/10 | 0/10 | 5.116 / 5.966 s | 5.136 / 5.095 s (−0.8%) |

The preview check used the expected fragments and caret immediately before
Stop. In the first series, the English opening language decision took
4.165–4.318 s from Listening. The Zipformer stream opened another
1.380–1.479 s later, about 0.63–0.88 s after the test pressed Stop.
The Stop estimates subtract the monotonic Stop-to-insertion durations
from the wall-clock insertion log times. The Czech opening language
check returned Czech on the six-second retry three times with Orukeet
and twice with Parakeet. Ready-state process PSS ranged from 108 to
966 MiB across both runs. Android reported thermal status 0 at all 40
samples. Both properties were sampled after Undo. Battery discharge,
peak memory and continuous thermal behavior remain open.
[Android thermal status](https://developer.android.com/reference/android/os/PowerManager#getCurrentThermalStatus())

The app and test APK SHA-256 values were respectively
`961cb8dcd11918480c4a8adc2d4b947de6edf3b8dea5ffa0306b35ebbf399ea6` and
`02cf34412b29e1f2d4635d8e32a4fba680d910d6fc2047d7dc21fbd2ce921dba`.

Stage both pinned WAVs and install VoxLingua, Zipformer, Orukeet and
Moonshine Tiny. Moonshine Tiny is the direct model in the test settings.
Accept the accessibility disclosure and grant microphone permission. Use
the same setup as the routed overlay test. The test restores the previous
dictation settings.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOverlaySoak true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S' | Select-String '^routed_soak '
```

Install Parakeet TDT v3 and add `-e routedCzechModel parakeet-tdt-v3-int8`
for the second configuration. Stream the log to a file during the run if
the device log buffer is small.

#### Acoustic routing on the Preview 30 source build

The same offline Huawei YAL-L21 ran ten alternating English and Czech
pairs, followed by the mixed recording and the English control from
[the short language-change test](#short-language-changes-at-stop).
The phone played the pinned WAVs at media volume 10 of 15. Android audio
policy showed an active 16 kHz `VOICE_RECOGNITION` input patched from its
built-in microphone during the alternating run. USB supplied power.

All 20 alternating recordings used their assigned model. All 20 committed
to the editor and Undo restored its exact text and caret. The run kept one
app process for 202.130 s. Five Czech transcripts failed the assertion,
and their last words differed from the reference. One Czech transcript
matched every word.

| Route | Total word edits | Expected phrase visible before Stop | Any text before Stop | Stop to insertion, median / longest |
| --- | ---: | ---: | ---: | ---: |
| English, Zipformer | 0/170 | 8/10 | 10/10 | 0.850 / 0.980 s |
| Czech, Orukeet | 12/110 | 5/10 | 5/10 | 1.982 / 2.523 s |

The mixed run showed an English Zipformer preview. At Stop, VoxLingua
found Czech in the final 32,000 samples and selected automatic Orukeet.
The committed transcript kept both language passages and both boundary
words, with one edit in 39 words. The English control stayed on Zipformer
and matched all 51 words. Stop to editor took 5.810 s and 1.039 s,
respectively. Both recordings passed Undo. The mixed and control test
passed in 37.016 s.

In a separate run, three new routed Czech captures were replayed with
both models on the exact samples and bounds from each editor insertion.
Orukeet reproduced the editor text each time, with four edits in 33 words
and the correct final word in two of three captures. Parakeet TDT v3
matched all 33 words on the same inputs. Keeping the rest of the recorded
tail recovered none of the missed endings and caused a new final-word
error on another capture. The Orukeet editor test failed the strict
assertion on one recording. These comparisons repeat one Czech sentence.

A final editor run assigned Czech to Parakeet TDT v3 and kept Zipformer
for English. The English, Czech, English sequence switched between the
assigned models, matched all 45 reference words, and passed Undo in
32.147 s. Czech text was committed after Stop in this batch route.
Run the preceding overlay command with
`-e routedCzechModel parakeet-tdt-v3-int8` in place of
`-e routedOverlaySoak true` to reproduce this sequence.

The debug APK SHA-256 was
`8ab461d9a8886ae2573d770b8b0fb244eb39ad4e98b113ed270d7af21ea2401e`.
The tests used the unmodified microphone data and cover repeated playback
on one phone. Live human dictation and battery discharge remain unmeasured.

#### Routed editor coverage across 24 different recordings

The Preview 33 source build routed the pinned 24-case FLEURS benchmark
through the floating microphone on Huawei YAL-L21. It alternated English
and Czech recordings with live preview on, English assigned to Zipformer,
Czech assigned to Orukeet, and VoxLingua selecting routes. Both automatic
fallback options and text cleanup were off.

The phone played each clip through its speaker at media volume 10 of 15.
The test capped playback gain at 10 dB and peak amplitude at 0.75. Android
audio policy showed an active `VOICE_RECOGNITION` input on the built-in
microphone during the test. The phone was on USB and had no active default
network. The host retained complete case records for 14 clips before its
first test session was interrupted. A fresh process covered the remaining
10 and passed its assignment, insertion and Undo assertions.

| Reference language | Assigned final route | Inserted | Text visible at Stop | Word edits on inserts | Median Stop to insert |
| --- | ---: | ---: | ---: | ---: | ---: |
| English | 11/12 | 12/12 | 10/12 | 115/260 | 1.009 s |
| Czech | 9/12 | 9/12 | 7/12 | 56/138 | 2.113 s |

Undo restored the exact editor text and caret after all 21 insertions.
VoxLingua classified one English recording as Czech and the Czech route
inserted a result with 20 edits in 20 reference words. Three Czech
recordings ended with unassigned Slovenian, Slovak and Polish labels.
Those cases restored the original editor without insertion. Two had
provisional text before Stop. Counting the 52 missing reference words
as deletions gives 223 edits over all 450 reference words.

Five selected clips also ran as paced PCM on the same phone and through
the same editor and settings. Undo passed after every digital insertion.
The test reported one failed assignment after checking all five.

| Fixture | Acoustic final label and edits | Digital final label and edits |
| --- | --- | --- |
| `en-2074231104398719826.wav` | `en`, 11/18 | `en`, 5/18 |
| `en-13070914954918539330.wav` | `cs`, 20/20 | `en`, 6/20 |
| `cs-4844243567685415206.wav` | `sl`, no insertion | `sl`, no insertion |
| `cs-10536307417697686214.wav` | `sk`, no insertion | `cs`, 11/21 |
| `cs-8367686648003318435.wav` | `pl`, no insertion | `cs`, 7/15 |

Three acoustic routing failures disappeared with direct PCM. The Czech
clip labeled Slovenian reproduced the refusal on both paths. These
five comparisons were selected from the acoustic observations.

The debug APK SHA-256 was
`42da23985f252a71999be3eeb6ca8f6c597583776b17561cb4d30bd2f79e4a69`.
The shared test APK for the remaining ten cases and the digital control
was `e1a1f1c0d8cacfb7f138ece1f2957af1c813f809b391314f7a4859f80aed2b4b`.
These controlled male read-speech recordings cover one acoustic setup,
one editor and one phone. They do not measure spontaneous dictation,
cleanup, other editors or unplugged battery use.

Stage `files/asr-benchmark` using the pinned [model measurement
fixtures](#comparable-czech-and-english-model-measurements).
The TSV reference column uses the original transcript from column three
of each FLEURS row. Write UTF-8 with LF and a final newline to reproduce
the pinned manifest. The test checks the manifest and each WAV hash.
Use `routedCorpusFixtures` with comma-separated WAV basenames to replay
specific cases. `routedPcmReplay true` feeds the same scaled WAV samples
through the live stream without speaker playback.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOverlayCorpus true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S' | Select-String '^routed_corpus '
```

The Preview 67 follow-up used source `1219838` and the same pinned corpus,
strict routing, and acoustic setup on the USB-connected Huawei without Wi-Fi
or mobile data. The harness recorded 18 outcomes. On its 19th recording,
`en-6351367445025505944.wav`, VoxLingua chose English and the service selected
Zipformer, but the test failed to observe valid editor text and caret. The
five later recordings did not run.

| Reference language | Completed cases | Inserted on the assigned route | Visible text at Stop | Word edits on inserts | Median Stop to insert |
| --- | ---: | ---: | ---: | ---: | ---: |
| English | 9 | 9 | 8 | 87/192 | 0.952 s |
| Czech | 9 | 7 | 7 | 36/105 | 1.950 s |

Undo restored all 16 inserts. The other two completed cases restored the field
without an insert. `cs-4844243567685415206.wav` produced unassigned Slovenian
and Luxembourgish labels in the final checks. `cs-10536307417697686214.wav`
showed Czech preview text, then produced an unassigned Slovak label at Stop.
The debug APK SHA-256 was
`a37339d75a92711c28144cb10a00c31720aa399ef0673832867cf3dcda9b5dd9`.
This incomplete run cannot establish a full-corpus comparison.

The Preview 68 source build reproduced the editor failure on the same
English fixture. Zipformer wrote the transcript between `Before ` and
`After`, with a collapsed caret just before the suffix. The preceding
code point was `U+002C` (comma), so the comma and `After` were contiguous.
The field evidence identified a missing separator after punctuation.

After the spacing fix, the same offline acoustic test passed on Huawei.
VoxLingua chose English, Zipformer inserted the result with the expected
suffix separator and caret, and Undo restored the original editor. The
test observed insertion 713 ms after Stop and counted 6 edits over 12
reference words. The debug APK SHA-256 was
`92d1def7c00ecaa5d059760c7405cbd8c7cdfa62e2ebe5a9ab6a638e91b033bc`.
Two JVM assertions for the separator failed before the fix and passed
after it. This establishes the spacing fix; the recording still has
recognition errors.

#### Full acoustic corpus with explicit local fallback

Source `d81b2fc` completed all 24 pinned recordings on the offline Huawei
with the same speaker volume and editor. The configuration used VoxLingua,
English Zipformer, Czech Orukeet and the opt-in automatic Orukeet fallback.
Text cleanup was off. The phone was connected to USB.

| Reference language | Assigned route | Local fallback | Insert and Undo | Visible text at Stop | Word edits | Median Stop to insert |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| English | 12/12 | 0 | 12/12 | 11/12 | 103/260 | 0.983 s |
| Czech | 10/12 | 2 | 12/12 | 8/12 | 98/190 | 2.106 s |

The two Czech fallback cases used Orukeet in automatic language mode.
`cs-4844243567685415206.wav` had 14 edits in 16 words and
`cs-9505050723297396822.wav` had 21 in 24. Undo restored the exact editor
text and caret in all 24 cases. These are new microphone captures. They
show successful insertion with fallback enabled and 201 word edits over
450 reference words. They do not measure the effect of fallback on the
same captured samples or show that fallback corrected the detected language.

Use the corpus command above with `-e routedCorpusFallback true` for this
configuration. The initial attempt reached no recordings because Huawei left
the service unbound. Reinstalling the same debug and test packages with the
service off, then enabling it after `stage=waiting_for_service`, allowed the
test to start.

#### Paired routing and recognizer comparison

On the offline Huawei YAL-L21, the test recorded one speaker playback for
each of four Czech and three English clips from the pinned FLEURS corpus.
It used both the digital playback PCM and the microphone capture. All 14
inputs passed the ordinary speech gate. Android reported an active built-in
microphone patch at 16 kHz with the `VOICE_RECOGNITION` source. The phone
was on USB power at media volume 10 of 15.

For each input, production finalization used the same samples and speech
bounds in strict routing, routing with automatic Orukeet fallback, direct
selection of the assigned model, and direct selection of the alternative.
The test ran without live preview or cleanup. Models can apply their own
decode bounds within the shared capture. The recordings stayed in memory.

| Source | Language | Strict routing | Routing with fallback | Direct assigned model | Direct Parakeet |
| --- | --- | ---: | ---: | ---: | ---: |
| Digital | Czech | 30/74 (1 refused) | 22/74 | 22/74 | 26/74 |
| Microphone | Czech | 60/74 (2 refused) | 44/74 | 44/74 | 43/74 |
| Digital | English | 15/49 | 15/49 | 15/49 | 1/49 |
| Microphone | English | 22/49 | 22/49 | 22/49 | 6/49 |

The table counts word edits per reference word, including whole-utterance
deletions on strict refusal. The direct assigned models were Czech Orukeet
and English Zipformer. The alternatives were Czech Parakeet TDT v3 and
English Parakeet TDT v2. English routing chose Zipformer on all six inputs.
Parakeet v2 improved all three microphone scores. Czech scores varied by
clip, with two results worse, one better and one tied on microphone PCM.

On `cs-4844243567685415206.wav`, both sources started with `sl` and the
retry stayed unassigned. On `cs-10536307417697686214.wav`, the digital
input selected `cs` and the microphone capture returned `sk`.
`cs-9505050723297396822.wav` reached the Czech route on both sources,
with Orukeet at 3 edits digitally and 23 on the microphone samples. The
microphone transcript had substantial errors even on the Czech route.
This targeted sample measures failure mechanisms on these recordings.

Stage the pinned bilingual manifest and clips as above, grant microphone
access, and install VoxLingua, Orukeet, Zipformer and both Parakeet models.

```powershell
adb -s DEVICE shell am instrument -w -e pairedFinalRoutes true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesFinalRoutesOnTheSameMicrophoneCaptures' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakAsrBench:I SeliaSpeakRouting:D '*:S'
```

#### Parakeet v2 as the English editor route

With the same debug app and pin, a separate English editor run used
Parakeet TDT v2 in the `en` route. VoxLingua selected it on all 12 English
clips. Every result reached the editor with the expected caret, and all
12 Undo operations restored the initial text and selection.

| English model | Word edits / 260 words | Insert and Undo | Visible text at Stop | Median Stop to insert |
| --- | ---: | ---: | ---: | ---: |
| Zipformer, alternating bilingual run above | 103 | 12/12 | 11/12 | 0.983 s |
| Parakeet v2, English-only repeat | 25 | 12/12 | 0/12 | 5.628 s |

Both runs used new microphone captures on the same offline Huawei at
media volume 10 of 15, with the same English playback fixtures. The
Parakeet run omitted the interleaved Czech captures. This measures the
accuracy and waiting time observed for each route on this setup. The
paired experiment above compares model output with identical PCM on three
English clips. USB supplied power in both editor runs.

The paired and English editor runs used debug app SHA-256
`92d1def7c00ecaa5d059760c7405cbd8c7cdfa62e2ebe5a9ab6a638e91b033bc` and
test APK SHA-256
`8513c1650f6da658a97fd3264249fdc357ceebcbdeb1b5b986e0dd8d1b059ccc`.
For the editor run, use the routed corpus command with
`-e routedEnglishModel parakeet-tdt-v2-int8`, `-e routedCorpusFallback true`
and `-e routedCorpusFixtures` set to the comma-separated English basenames
from the pinned manifest.

#### Preparing Parakeet v2 during routed dictation

Source `7e8e2a4` can open Parakeet v2 while the microphone records after
VoxLingua selects its configured English route from the opening audio.
It uses the native recognition lock and checks available memory. Final
VoxLingua routing uses the complete recording. A different final route
closes the prepared model before opening the selected model.

The Huawei replay compared fresh and prepared Parakeet on identical
English PCM and required the same route and exact recognition result.
The Czech control resolved to Orukeet while Parakeet was open. After
Parakeet closed, the final path reused that route and decoded with Orukeet.
The separate floating-microphone PCM test cancelled after the log confirmed
that Parakeet had opened. Cancel restored the original editor. The next
dictation also prepared Parakeet and inserted all 17 reference words with
zero edits. Undo restored the text and caret.

The 12 English speaker-to-microphone editor cases ran again on Huawei
without an active network at media volume 10 of 15. Every case selected
Parakeet v2. Logs confirmed preparation before Stop on ten recordings and
reuse of the prepared model on eleven. The first case used the ordinary
load after Stop. The phone was connected to USB.

| Parakeet v2 route | Word edits / 260 words | Insert and Undo | Median Stop to insert | Stop to insert range |
| --- | ---: | ---: | ---: | ---: |
| Load after Stop, previous run | 25 | 12/12 | 5.628 s | 4.080 to 7.106 s |
| Prepare during capture | 24 | 12/12 | 3.090 s | 2.115 to 6.413 s |

These editor timings come from separate microphone captures of the same
playback fixtures. Both runs displayed results after Stop. The candidate
debug APK SHA-256 was
`b9a02fd05f61381d13576a69d28782c6e679767f77735cdc71c4f5bccdbbb439`.
Use the English editor command above for the timing run.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetPreparedRoute true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#preparedParakeetFollowsTheFinalRouteAndMatchesFreshRecognition' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOverlayCorpus true -e routedCorpusFallback true -e routedEnglishModel parakeet-tdt-v2-int8 -e routedPcmReplay true -e routedParakeetCancel true -e routedCorpusFixtures 'en-16702780028313283623.wav' -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preparing Parakeet v3 during routed dictation

The configured Parakeet v3 route can now initialize while the microphone
records, using the same preparation path as v2. An opening or retry matched
to an installed Parakeet route can prepare the model. Stop still resolves
the route from the completed capture. A different final model is opened
after the prepared one closes. Preparation requires VoxLingua, sufficient
available memory, and local semantic cleanup disabled.

The Huawei comparison used all 12 Czech FLEURS clips and three interleaved
English clips (`en-2074231104398719826.wav`, `en-5381110210154713971.wav`,
and `en-16702780028313283623.wav`). The instrumented editor used Czech
Parakeet v3, English Parakeet v2, VoxLingua, and the explicit Orukeet
fallback. Separate acoustic takes used the built-in speaker and microphone
at media volume 10 of 15, with no default network and USB power.

The Preview 71 control inserted all 15 results and restored the editor
and caret on Undo. Ten Czech recordings chose v3 and two chose the fallback.
The first candidate run inserted 14 results. One Czech input chose v3
but left the editor unchanged, and the test failed. Across the nine Czech
fixtures that inserted with v3 in both runs, median Stop to insertion was
5.176 s on the control and 2.691 s on the candidate. Total process CPU
through insertion was 71.55 s and 69.65 s, respectively, including the test.
The lower post-Stop time reflects model preparation moving into recording.
These USB runs provide no battery discharge measurement.

The candidate replay audit repeated the failing
`cs-8627142321407447397.wav` three times through the microphone. Each repeat
used prepared v3, inserted a transcript and passed Undo. A freshly opened
v3 decoded the same captured PCM and bounds for each repeat and produced
exactly the same normalized words as the editor. The original missing
insertion did not recur in the targeted audit. Its cause is still open.

The repeat of the full 15-case candidate run inserted every result and
restored the editor and caret on Undo. It chose the same models by fixture
as the control. Seven Czech recognizers finished initialization before
Stop. Nine final Czech checks ran with v3 already open.

| Result | Preview 71 control | Candidate repeat |
| --- | ---: | ---: |
| Median Stop to insert, ten Czech v3 assignments | 5.299 s | 2.665 s |
| Process CPU through insertion, same ten assignments | 78.96 s | 76.94 s |
| Czech word edits, including the two fallback cases | 92/190 | 101/190 |
| English word edits, three v2 controls | 3/47 | 1/47 |
| Median Stop to insert, three English controls | 2.345 s | 2.530 s |

These are separate microphone captures of the same public playback.
The benchmark checks the intended routes, insertion and Undo. The word
counts show variability in acoustic Czech recognition and do not show
an accuracy gain from preparing the model.

The repeat's largest Czech error difference was
`cs-11809492102821246284.wav`, with two edits in the control and nine in
the candidate. Three further microphone takes all inserted and passed
Undo. Each matched the normalized output of a freshly opened v3 on its
own exact capture. Android audio policy reported the built-in microphone,
speaker and the voice-recognition source during the corpus repeat.

The native parity test used identical PCM to compare prepared and freshly
opened Parakeet v2 and v3. It required exact result equality and exercised
the final choice with the other model open in both directions. The editor
replay with automatic fallback off cancelled after v3 finished preparing,
then prepared v3 again, inserted the next result, and passed Undo. Astra's
independent source review found no confirmed regression in the preparation,
final routing, and cancellation paths.

The control app APK SHA-256 was
`7bfd94b65918b471de38a0420e0124d516874998f39d5aa5e7823271079c2458`.
The candidate app APK SHA-256 was
`36d058ddbcfc7bb33103864a1e5e33057873b662035204b23c1565bdd345c176`.
The control and first run used test APK SHA-256
`21079726e4dc0e14b95be41266b2fa07a10948020ceaa80c4973bce9a4cdd42f`.
The later tests used test APK SHA-256
`4efd0f2c173163e78c447dad453d8b1fe514c688e16313a51ca2cacedd67b3ee`.
Use the routed corpus command above with `-e routedCorpusFallback true`,
`-e routedCzechModel parakeet-tdt-v3-int8`,
`-e routedEnglishModel parakeet-tdt-v2-int8` and
`-e routedCorpusFixtures` listing all Czech filenames and the three
English filenames above. For the targeted audit, select one fixture
and add `-e routedPreparedReplayAudit true`.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetPreparedRoute true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#preparedParakeetFollowsTheFinalRouteAndMatchesFreshRecognition' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOverlayCorpus true -e routedCzechModel parakeet-tdt-v3-int8 -e routedEnglishModel parakeet-tdt-v2-int8 -e routedPcmReplay true -e routedParakeetCancel true -e routedCorpusFixtures 'cs-17255481229945333283.wav' -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Retrying a refused route and testing automatic fallback

The Preview 33 source build reproduced the refused Czech recording with
the production speech gate and detector windows on Huawei. VoxLingua
labeled the opening `sl`. The last four, six, and eight seconds returned
`no`, `mn`, and `sl`, respectively. Whisper Base returned `bg` for its
opening window. Each label was unconfigured in this test.

The native probe ran all 24 pinned Czech and English inputs plus 12
genuine Slovak and 12 genuine Slovenian controls. It used the same
playback gain cap as the routed editor corpus, converted samples to
PCM16, and added one second of silence. All 48 inputs passed speech
admission. Each suffix candidate affects only a VoxLingua opening that
has no assigned route.

| Policy | Czech correctly routed | English correctly routed | Unconfigured recordings assigned an enabled route |
| --- | ---: | ---: | ---: |
| VoxLingua opening | 10/12 | 12/12 | 0/24 |
| VoxLingua plus a 4, 6, or 8 second suffix | 11/12 | 12/12 | 0/24 |
| Whisper Base opening | 8/12 | 12/12 | 1/24 |

All three suffix lengths recovered the same other Czech clip
`cs-9505050723297396822.wav`. Whisper Base also failed to recover either
VoxLingua refusal and assigned one Slovak control to Czech. Median
inference time with loaded detectors was 313 ms for the VoxLingua opening
and 641 ms for Whisper Base. The extra VoxLingua suffix checks took
median 121, 183, and 249 ms.

A separate editor comparison enabled the existing Orukeet automatic
fallback for `cs-4844243567685415206.wav`. The final label stayed Slovenian
on both paths. Automatic Orukeet showed provisional text and committed
after Stop in 2.412 s with 6 edits over 16 reference words on digital PCM.
The speaker-to-microphone take committed after 2.089 s with 14 edits over
16 words. The English control stayed on Zipformer in both runs. Undo
restored the text and caret after all four insertions. The option
prevented a discarded recording, while the acoustic Czech transcript
still had substantial errors. Both editor invocations passed the route,
insertion and Undo checks on USB with no active default network. The
speaker run used media volume 10 of 15.

Use the pinned bilingual benchmark and prepare `files/routing-unconfigured`
from the same FLEURS revision. Select the first 12 distinct male sentence
IDs from each of the `sk_sk` and `sl_si` development splits in SHA-256
basename order, keeping source sample counts from 64,000 through 224,000.
Convert with the same bitexact settings and write `cases.tsv` in Slovak
then Slovenian order. The manifest SHA-256 is
`c89691153e8800ec89e7fa7d98e315161fb63a3de2b0b0d48cf06ba58d3bf325`.

```powershell
adb -s DEVICE shell am instrument -w -e finalLanguageWindowProbe true -e routingControlsSha256 c89691153e8800ec89e7fa7d98e315161fb63a3de2b0b0d48cf06ba58d3bf325 -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesFinalLanguageWindowsAfterRoutingRefusal' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOverlayCorpus true -e routedCorpusFallback true -e routedPcmReplay true -e routedCorpusFixtures 'cs-4844243567685415206.wav,en-5381110210154713971.wav' -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `routedPcmReplay` for the microphone path. The probe APK SHA-256 was
`a0ebe08ce6aad426690974797168f89af79400d6a735101c24da4cfd0c4746bd`.
The editor test APK SHA-256 was
`9fb147e0403b69aa89eb449ec5f34f1eba84f2789088cf4f957ef2d787e2d311`.

#### Short English opening with Zipformer

On the Huawei, the pinned 57-clip detector probe labeled 18/24 English
clips as English from two seconds of the routed prefix. All 24 Czech and
nine unconfigured clips avoided an English label. A two-second window alone
correctly labeled 11/24 Czech clips. The normal opening labeled 16/24
Czech and 21/24 English. The app uses the two-second result only for the
configured English Zipformer preview. Other results continue through
the normal window. An early Zipformer route gets a final language check.

The paired acoustic runs repeated the same two public microphone fixtures
from the 20-dictation test. For both candidates, all 20 dictations used
the specified model and language and restored the original editor with
Undo. All ten English final transcripts matched the 17-word reference
in each run.

| Opening policy | English partial before Stop | English expected phrase before Stop | English Stop to insertion, median / longest | Czech expected phrase before Stop |
| --- | ---: | ---: | ---: | ---: |
| Normal window | 0/10 | 0/10 | 1.621 / 1.907 s | 7/10 |
| Two seconds, detector opened on demand | Not recorded | 0/10 | 0.961 / 1.219 s | 10/10 |
| Two seconds, detector prepared during capture | 10/10 | 6/10 | 0.911 / 1.094 s | 9/10 |

The prepared run used an additional editor snapshot to count any valid
partial before Stop. In the baseline, the stream opened after Stop on
all ten English attempts. The strict Czech transcript check passed 6/10
for on-demand detection and 7/10 for prepared detection. It failed the
whole test run on the remaining Czech endings. The prepared run took
200.6 s, kept one app process and reported thermal status 0 after each
Undo. The two candidate runs used USB power without a default network.
They leave energy use and performance on other voices open.

A separate English speaker-to-microphone check used the same prepared
build and the WebView in the test package. The test confirmed the preview
before Stop, matched all 17 words, restored the field and caret with Undo,
and checked that the floating microphone hid on password focus.
Stop to confirmed insertion took 1.126 s.

The on-demand debug app SHA-256 was
`265649437a9beff5714fe8c6ca3aefa1e845e1b1642846772c3ef89728f08282`.
The prepared app and test APK SHA-256 values were
`bf8aa64eaec5ab1fca73cabecdf908b6fc9334f256c48b5b4a0278f9b127740b` and
`71a5d8262b9d25f842e6758959f63a844dc695214bdce09008dcd29a1cea4de2`.
Run the same `routedOverlaySoak` command above. For the digital probe, use
`lidCompareShortPrefix true` in the pinned corpus command and repeat with
`lidHoldout true` and `lidSlovakControls true`.

#### Checking Stop when the expected preview phrase is absent

The Preview 56 source build ran two speaker-to-microphone repeats on the Huawei
YAL-L21 at media volume 10 of 15, with Gboard, USB power and no default network.
The opt-in audit skips the separate Cancel take. It checks the editor at the end
of playback, then uses Stop and checks the final model, transcript, caret and
Undo even if the expected preview phrase was missing.

| Fixture | Expected phrase visible at Stop, elapsed from Start | Final word edits | Stop to insertion |
| --- | --- | ---: | ---: |
| Czech | Yes at 11.829 s and 11.823 s | 1/11 in both | 1.845 s and 2.006 s |
| English | Absent at 5.011 s and 4.981 s | 0/17 in both | 1.013 s and 0.886 s |

VoxLingua returned `ja` for both two-second Czech checks and `cs` for both
normal openings. The previews and final Czech dictations used Orukeet. Both
early English checks returned `en`. The Zipformer stream opened about 440 ms
before each Stop checkpoint. The second English run had seven preview words in
the editor by Stop. The audit reports the missing expected phrase as a failure
after the correct final insertions and Undo. This distinguishes a partial draft
from an absent or incorrect final route. Two fixture repeats do not establish
preview latency on spontaneous speech or other devices.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedPreviewAudit true -e routedDetector voxlingua107-ecapa-int8-lid -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### First words from a buffered Zipformer opening

The original build gave the complete buffered opening to Zipformer before
publishing any text. The candidate publishes after feeding the lead-in and
first second of the routed window, then feeds the rest into the same stream.
The early language check and the final routing check receive the same audio.

On the offline Huawei YAL-L21 on USB, a paced PCM replay ran in baseline,
candidate, candidate, baseline order. Both arms used the pinned English and
Czech fixtures and the same instrumentation APK. The first-write times start
at the test's listening marker and end after the application's preview write.
The expected-phrase times start at the tap and end when the test observes the
phrase in the editor.

| English measurement | Baseline | Split opening |
| --- | ---: | ---: |
| Readiness verification | 121 and 113 ms | 103 and 89 ms |
| Open the model | 1,389 and 1,422 ms | 1,369 and 1,375 ms |
| Listening marker to first preview write | 4.561 and 4.528 s | 4.435 and 4.434 s |
| Start to expected phrase | 5.093 and 5.099 s | 5.040 and 4.948 s |
| Stop to final insertion | 0.935 and 0.847 s | 0.940 and 0.942 s |

The first candidate write contained seven characters. The baseline first
write contained 29. Processing the full opening, including the intervening
write on the candidate, took 388 to 417 ms versus 320 to 321 ms on the
baseline. All four runs committed the same 17 English words, used the Czech
Orukeet route with one edit in 11 words, and passed Undo and the Czech Cancel
check. Model opening remained the largest measured setup cost.

The timed APKs included temporary phase logging. One additional baseline
acoustic run matched the English phrase before Stop and committed all
17 words. Its Czech run selected the expected model but missed the live
phrase and finished with six edits. Three setup attempts stopped before
recording with the accessibility service stuck in binding. Reinstalling
the debug APK and enabling the service after the test editor opened let
the next run proceed.

The final debug build without phase logging passed the speaker-to-microphone
audit with Gboard at media volume 10 of 15 and no default network. Czech
had the expected preview at 11.732 s and committed with 0 of 11 word edits
in 1.772 s after Stop. English had nine preview words with the expected
phrase at 5.149 s and committed with 0 of 17 word edits in 0.867 s.
Both used their assigned models and passed Undo. The one acoustic repeat
confirms the editor path. The paced comparison supplies the timing evidence.
There was no unplugged energy measurement.

The final debug APK SHA-256 was
`13e6d290a332c4d011984592df5d9189b09d872f35570b752c25d0ad7b8dc4ac`.

Run the same overlay test with `routedOrukeetPreview=true` and
`routedPcmReplay=true` in place of `routedPreviewAudit=true` for paced PCM,
expected phrases, final insertion, Undo, and Cancel.

#### Repeated routing and Czech accuracy on the Preview 57 source build

The offline Huawei YAL-L21 ran the [20-dictation acoustic test](#twenty-dictations-with-alternating-languages)
with Gboard and media volume 10 of 15. Ten English and ten Czech
recordings alternated in one process over 200.732 s on USB power.
Every recording used the assigned model, committed to the editor, and
restored the exact text and caret with Undo.

| Route | Word edits | Final assertion passed | Any text before Stop | Expected phrase before Stop | Stop to insertion, median / longest |
| --- | ---: | ---: | ---: | ---: | ---: |
| English, Zipformer | 0/170 | 10/10 | 10/10 | 2/10 | 0.946 / 1.108 s |
| Czech, Orukeet | 12/110 | 4/10 | 10/10 | 10/10 | 1.763 / 1.910 s |

The suite failed its accuracy assertion. Six Czech takes changed the last
word. Ready-state PSS sampled after Undo ranged from 259,006 to 925,461 KiB.
All 20 thermal snapshots reported status 0. The independent timings in
the preceding section use paired PCM. Comparing phrase counts across these
acoustic runs would also include differences in the microphone captures.

The ending audit collected three fresh Czech takes and replayed the exact
samples and bounds from each final editor insertion. Orukeet reproduced
every committed transcript with 4 edits in 33 words. The third take
changed the final word even when decoded with the captured tail, an
equally long silent tail, or the full recording. On the first take,
adding either tail changed a correct final word. Parakeet TDT v3 used the
same production spans and matched all 33 words. This is a comparison on
three takes of one sentence. It supports the existing Parakeet route as
an option when a user prefers batch transcription.

The same build also reran the pinned Czech refusal and English control
with paced PCM. VoxLingua returned Slovenian for the opening and Norwegian
for the final retry on the Czech clip. The strict route left the editor
unchanged. With automatic fallback enabled, Orukeet showed provisional
text, committed with 7 edits in 16 words 2.356 s after Stop, and passed
Undo. The English control kept Zipformer and had 1 edit in 12 words in
both configurations, with successful Undo. These outcomes distinguish a
detector error from the strict route's expected refusal.

The debug APK and instrumentation APK SHA-256 values were respectively
`13e6d290a332c4d011984592df5d9189b09d872f35570b752c25d0ad7b8dc4ac` and
`88b2cb3813213b30fcff37bc1008f2be05fa93e792d83bc407dcadf045492480`.
Use the [existing corpus command](#retrying-a-refused-route-and-testing-automatic-fallback)
with and without `routedCorpusFallback=true` to reproduce the refusal
and fallback. Run the existing overlay command with
`routedCzechEndingAudit=true` and
`routedCzechReplayModel=parakeet-tdt-v3-int8` for the ending audit.
Unplugged discharge remains unmeasured.

#### Alternating microphone dictation on the Preview 84 source

On the offline Huawei YAL-L21, the [alternating speaker-to-microphone test](#twenty-dictations-with-alternating-languages)
used the pinned Czech and English WAVs at media volume 10 of 15. Android
audio policy reported an active 16 kHz `VOICE_RECOGNITION` client and an
active built-in speaker and microphone patch during capture. VoxLingua
selected the assigned model and the real editor checked insertion and Undo.
Each series used a single app process on USB power and left cleanup off.

The debug APK was built from the same app source as tag
`v0.1.0-preview.84`. Its SHA-256 was
`3aa82ddb2dc529bef1f07fa4f8b936b0963a11764b4f1826f54fb1603a637417`.
The test APK SHA-256 was
`a6be60ffc0c2b4eafedbf9a18166aedc7cf547704d7a4226774f7ddc4feaef`.
The test exercised the debug build through its production dictation path.

All 40 recordings used their expected route, inserted text at the caret and
passed Undo. The Orukeet run completed in 201.144 s and failed the strict
Czech accuracy assertion. The Parakeet run passed in 208.128 s. The Czech
assertion requires `kácení`, `soudu` and at most two word edits.

| Route | Word edits | Exact / accepted | Any text before Stop | Stop to insertion, median / longest |
| --- | ---: | ---: | ---: | ---: |
| English Zipformer, Orukeet series | 0/170 | 10/10 / 10/10 | 10/10 | 0.911 / 1.037 s |
| Czech Orukeet | 8/110 | 3/10 / 6/10 | 9/10 | 1.824 / 2.221 s |
| English Zipformer, Parakeet series | 0/170 | 10/10 / 10/10 | 10/10 | 0.897 / 1.111 s |
| Czech Parakeet TDT v3 | 1/110 | 9/10 / 10/10 | 0/10 | 2.487 / 3.112 s |

Orukeet missed four Czech endings. Parakeet kept all ten endings. The
series used separate microphone captures of one clip per language. They
support a timing and accuracy trade-off on this setup. They do not measure
a decoder change on identical PCM or generalize to other speakers.
Ready-state PSS ranged from 113 to 967 MiB. All 40 thermal samples after
Undo reported status 0. Unplugged power use remains unmeasured.

A host log timestamp error interrupted an unscored setup before its settings
teardown. The original dictation configuration could not be recovered. The
measured runs backed up and restored the configuration available after that
attempt. APKs, Wi-Fi, volume and accessibility settings were restored.

#### First-phrase preview with routed Parakeet TDT v3

The debug probe uses the recognizer already prepared for the Czech route to
decode one phrase during capture. Stop still checks the final language and
transcribes the full speech range. The offline Huawei used VoxLingua and the
same pinned Czech PCM delivered at the microphone reader's pace. Each arm ran
three Czech recordings between two English Zipformer controls. Stop followed
fixture delivery in both arms. A different amount of trailing silence could
be captured before the tap. Both runs passed and restored the device state.

| Czech measurement | Prepared model only | First-phrase preview |
| --- | ---: | ---: |
| Matching preview observed before Stop | 0/3 | 3/3 |
| Final word edits | 3/33 | 3/33 |
| Median Stop to editor commit | 2.557 s | 2.493 s |
| Process CPU from Start through commit, sum | 21.128 s | 24.878 s |

All six normalized Czech transcripts had the same hash and retained the last
word. The four English controls matched all 17 words independently. The editor
check verified Undo each time. This comparison observed the Czech preview at
the end of playback. CPU includes the instrumentation and rose 17.7% across
the three Czech replays. The phone was on USB.

A separate prototype also tried saving up to six seconds of preview audio
for exact-input reuse. It recorded no reuse in three Czech replays and used
25.315 s of process CPU in total. The retained debug probe measures the
single-phrase path with a fresh final decode.

Stage `parakeet-en.wav` and `parakeet-cs.wav`. Enable the accessibility service
after `routed_overlay stage=waiting_for_service` appears. Use the same command
with `-e parakeetPhraseProbe candidate` for the preview arm.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedPcmReplay true -e routedCzechModel parakeet-tdt-v3-int8 -e parakeetPhraseProbe baseline -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

In the follow-up on the same offline Huawei, the first matching Czech editor
text was observed 10.786, 10.432, and 10.465 s after requesting Start. The
test polled the editor during playback. All three final transcripts matched
the normalized full-clip transcript from the first comparison. Stop-to-insertion
took 2.417 to 2.477 s. Both English controls matched all 17 words and Undo
restored the editor each time.

Run separately with `-e parakeetPhraseProbe interrupt` to tap Cancel and Stop
while the preview is decoding. The test replays the first 8.8 s of the pinned
Czech clip, including the complete utterance and padding, then taps the
floating control. It asserts that the service handled the tap between entry
to and return from phrase decoding. Cancel must preserve the text and caret.
The test observes Start after decoding finishes and immediately starts the
next Czech session. Stop must commit a Czech result including the last spoken
word, select Parakeet v3, and offer Undo.

On the original service a restart tap was lost after Cancel. The strengthened
test reproduced the underlying race: Start was already visible while the
cancelled preview still ran. The fix waits for recorder, recognizer, and
editor rollback to finish before showing Start. On the fixed build, Cancel
was handled with 562 ms left in phrase decoding. Start and the restored
editor were observed 792 ms after the tap and the next Czech recording
started. Stop was handled with 175 ms left in phrase decoding. It inserted
all 11 reference words in 2.119 s, and Undo restored the text and caret.
Both English controls matched all 17 words. These timings and word counts
cover the shortened replay on the USB-connected device. Battery discharge
and transient accessibility interruption during this race remain unmeasured.
The existing prepared Orukeet cancel control also passed on the fixed build.
Its next Czech recording selected Orukeet, retained the first and last words
with one word edit, and restored the editor after Undo.

#### Parakeet TDT v3 sensitivity to a late impulse

The offline Huawei used one loaded Parakeet v3 recognizer and the pinned
Czech clip, amplified and quantized to PCM16 as in the overlay replay. The
test decoded each candidate twice, reversing the order on the second pass.
The 8.8-second prefix contains the same utterance used in the interruption
test. The full clip has a late impulse at 10.06 s. The test removes or
restores just 40 ms around it and holds the decoder start constant.

| Input | Samples decoded | Word edits in each pass (11 words) | Decode wall time |
| --- | ---: | ---: | ---: |
| Ordinary gate on the full clip | 128,960 | 1 | 1.503 to 1.553 s |
| Ordinary gate on the 8.8-second prefix | 98,240 | 0 | 1.139 to 1.143 s |
| Silence after 8.8 s, original bounds | 128,960 | 1 | 1.500 to 1.529 s |
| Just the impulse silenced, original bounds | 128,960 | 1 | 1.505 to 1.506 s |
| Only the impulse retained after 8.8 s, original bounds | 128,960 | 0 | 1.501 to 1.512 s |
| Just the impulse silenced, ordinary gate | 98,240 | 0 | 1.141 to 1.158 s |

All variants preserved the correct final word. The impulse extended the
ordinary gate's endpoint by 30,720 samples (1.92 s). Silencing it and
recalculating the endpoint removed the word error and shortened decoding.
Keeping the original endpoint produced both transcript outcomes as the
trailing waveform changed. An exploratory run that muted from 8.3 s also
produced zero edits at the original bounds. The endpoint and tail content
both matter on this clip. A production check needs separate evidence that
it keeps quiet final words and speech resumed after a pause.

Stage the pinned `files/parakeet-cs.wav` and install the Czech Parakeet v3
model. This probe uses only the public replay and records no microphone
audio. Its time covers the loaded decoder call and its normalization, with
no routing, editor or battery measurement.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetV3Tail true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesParakeetV3TrailingAudioOnTheSameCzechSpeech' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Guarded Parakeet TDT v3 endpoint

The final dictation path checks an isolated burst of up to two 20 ms frames
after a one-second pause. It applies the ordinary speech gate to the prefix
and lets Silero inspect every discarded sample at original and boosted gain.
Any possible speech preserves the original range. Earlier one-second pauses
also preserve the range. An earlier experimental cut changed words in two
Czech clauses separated by a pause even though the edit count stayed at four.

The check uses the retained speech start and runs only for ordinary Parakeet
v3 captures of up to 20 seconds. An explicit language split or adjusted
quiet opening uses the existing decode path. Routing resolves before the
check, and the original PCM stays intact.

The USB-connected, offline Huawei replay includes the original impulse,
30 extra seconds of leading silence, a quiet final word, and resumed
speech. On the below-threshold Czech continuation the energy rule proposed
a trim, then Silero retained the complete input. That recording's baseline
already missed the quiet clause. The second Czech clause and the raw Czech
to English control kept their exact baseline transcripts with the final
pause check. The raw bilingual Parakeet control had 19 edits in 28 words.
The isolated impulse case improved from one edit to zero edits in 11 words
in both passes. Decode plus the endpoint check took 1.214 to 1.228 s,
compared with 1.502 to 1.589 s for decoding with the original range. The
30-second leading-silence control also matched all 11 words after trimming.

The corpus arm uses the pinned [Czech development subset](#czech-decoder-search-on-identical-digital-and-microphone-inputs)
with 12 recordings and 198 reference words. It decodes the original
recording, the recording with the same late impulse appended, and the
guarded version of the recording with the impulse. It checks every input
hash, compares full normalized transcripts, and gates regressions in edit
counts and the final word.

The 12 clean recordings totaled 33 edits. The added impulse raised that
to 40. The guard restored the exact clean transcript for one recording,
reducing its edits from eight to six. The other 11 kept their exact noisy
baseline transcripts. Total edits with the guard were 38. This corpus is
read speech with a synthetic tail. Unplugged power remains unmeasured.

The routed editor test replayed three full Czech inputs with the original
impulse and two English controls. VoxLingua selected the Czech Parakeet v3
and English Zipformer routes as configured. The Czech attempts inserted
all 33 reference words and took 2.085 to 2.228 s from Stop to insertion.
The earlier run of the same replay without the guard had three edits and
took 2.473 to 2.598 s. Both English controls matched all 17 words. Undo
restored the text and caret after every insertion. The route and editor
test ran with the experimental phrase preview disabled.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetV3EndGuard true -e parakeetV3EndCorpus true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesGuardedParakeetV3EndWithQuietAndResumedSpeech' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Parakeet v3 across a bilingual pause

With live preview, VoxLingua and the optional language-change fallback
enabled, the router checks both sides of a pause in a capture that fits in
one Parakeet v3 input window. A split requires two distinct configured
languages. The app decodes the two ranges with one Parakeet session. If
the language check fails or either segment cannot be transcribed, the
normal full-audio path remains available.

The offline Huawei YAL-L21 replayed the pinned Czech and English fixtures
in both orders with a one-second gap. With Parakeet alone, one native
decode needed 17 word edits for Czech then English and 21 for English then
Czech. Two decodes at the confirmed pause needed zero edits out of 28 in
both orders. Each comparison ran twice with alternating order.

The configured routing test uses Parakeet v3 for Czech and as fallback,
and Zipformer for English. The Czech-first baseline needed 17 edits with
Parakeet. The English-first baseline stayed on Zipformer and needed 15.
With the option enabled, both selected Parakeet and matched all 28 words.
The English-first comparison includes switching the ASR model. These
are replays of fixed phrases with a pause on a USB-powered phone.

The floating microphone replay inserted all 28 words in each order.
Undo restored the text and caret. The English-first PCM replay took
6.975 s from Stop to insertion, including the switch from Zipformer to
Parakeet.

A check through the Huawei speaker and microphone reproduced a separate
route error. VoxLingua labeled the Czech opening Slovak at Stop, then
identified English in the suffix. That path skipped pause confirmation
and needed 18 word edits. After applying pause confirmation to the
resolved fallback route, both spoken orders inserted all 28 words and
Undo restored the editor. Stop to insert took 3.658 s for Czech first
and 6.684 s for English first. The repeated captures used the same
playback fixtures at media volume 10 of 15, with separate microphone
recordings. Spontaneous speech and battery discharge remain unmeasured.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetV3BilingualPause true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesParakeetV3AcrossABilingualPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e parakeetSplitOverlay true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsBothLanguagesAcrossAParakeetPauseInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `-e routedPcmReplay true` for the speaker and microphone test.

On the Preview 114 source, the offline Huawei repeated both microphone
orders with the one-second pause. Each inserted all 28 words and Undo
restored the text and caret. Stop to Ready took 3.506 s for Czech first
and 6.442 s for English first. The English-first preview showed the
English quote using Zipformer. The first detector check after the pause
labeled the ending Japanese. The retry identified Czech, and Stop
switched to Parakeet v3. Czech appeared in that editor only after Stop.

#### Short gaps in routed Czech and English

An offline Huawei YAL-L21 sweep joined the same two public phrases after
trimming their edges with 20 ms of padding. It supplied the expected preview
language to the normal final router. Zero denotes no inserted silence, with
natural quiet still possible at the junction. Preview 89 produced the
following results for each 28-word reference.

| Inserted gap | Czech then English | English then Czech |
| ---: | --- | --- |
| 0 ms | 18 word edits | Refused after the full window returned Polish |
| 120 ms | 18 word edits | Refused after the full window returned Polish |
| 240 ms | 18 word edits | 11 word edits with Zipformer |
| 1,000 ms | 0 word edits | 0 word edits |

Parakeet produced all 28 words for all eight digital inputs when the test
supplied the known junction, including the capture's leading padding. The
router has to infer that boundary and the test supplies it only to the
comparison decode.

A shorter-pause candidate found both clauses on the digital inputs with
120 and 240 ms gaps. On the built-in speaker and microphone at volume 10
of 15, one 20 ms candidate selected an internal pause in the English-first
fixture with no inserted gap. It needed six word edits. A tighter context
did not resolve this reliably, yielding six edits in both acoustic orders
in one run. A 120 ms candidate with 240 ms inserted silence needed three
word edits for Czech first and zero for English first in a repeat. The
ends of both transcripts matched and Undo restored text and caret. A
separate Preview 89 playback run with the same 240 ms files needed 13 and
18 edits. The microphone recordings differed between builds. In particular,
the Preview 89 Czech-first opening needed a preview detection retry. The
strict exact-transcript test still failed with the candidate. The shipped
routing stays at Preview 89 behavior while short-gap boundary confirmation
is investigated.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetV3BilingualPause true -e parakeetV3JunctionSweep true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesParakeetV3AcrossABilingualPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e parakeetSplitOverlay true -e parakeetJunctionMs 240 -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsBothLanguagesAcrossAParakeetPauseInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Comparing boundaries on the same microphone recording

The offline Huawei YAL-L21 replayed the same two public phrases through
its built-in speaker and recorded them with `AudioCapture`. The gain,
pregap, and fixture trimming matched the short-gap sweep above. Before
decoding, the test aligned each recorded phrase to the digital playback's
energy envelope in 10 ms frames. It required two distinct correlation
peaks with delays within 30 ms of each other and checked the alignment
against delayed digital playback and silence.

The final router received the fixture's opening language as its preview
hint. The Parakeet comparisons used identical recorded samples and the
same speech-gate span for the whole decode and for every proposed cut.
The routing path selected its own model and span. A supplied cut is a
diagnostic reference. It does not show that the app can locate the cut.

Two runs each exercised four recordings. Each row gives the ranges across
both runs for the same 28 reference words. The timing is from the final
router call through recognition in the second run, excluding capture
and editor insertion.

| Speech order | Inserted gap | Routed edits | Whole Parakeet edits | Parakeet edits at the aligned boundary | Routed time |
| --- | ---: | ---: | ---: | ---: | ---: |
| Czech then English | 0 ms | 18 | 18 | 0–1 | 6.045 s |
| Czech then English | 240 ms | 0 | 18 | 0 | 5.413 s |
| English then Czech | 0 ms | 11 | 18–19 | 0–1 | 3.141 s |
| English then Czech | 240 ms | 13–14 | 18 | 0 | 3.050 s |

Both orders with no inserted silence had a zero-edit cut within 80 ms
of the aligned boundary on all four captures. Only Czech first with
240 ms of inserted silence triggered the shipped pause split. It put
the cut 30 ms before the aligned boundary on both captures. This isolates
an opportunity in choosing the split on these fixtures. It does not
generalize to spontaneous bilingual speech.

VoxLingua scored three-second windows at half-second intervals across
the second run's recordings. The first window with the second language
as its top label was centered 45–160 ms before the aligned boundary for
Czech first and 1,180–1,560 ms after it for English first. The scan did
not locate the cut precisely. It took 1.283–1.383 s with
the detector already open. The two suites ran in 120.761 and 127.454 s
over USB. Neither run measured battery-only discharge.

```powershell
adb -s DEVICE shell am instrument -w -e parakeetV3BilingualPause true -e parakeetV3AcousticJunction true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesParakeetV3AcrossABilingualPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Stage the pinned `files/parakeet-cs.wav` and `files/parakeet-en.wav` and
install Parakeet v3, Zipformer English and VoxLingua. Grant microphone
access and use the built-in speaker. The test logs alignment, language
scores, and word-edit counts. Recordings stay in memory.

#### Recovering a missing clause from Parakeet token timing

A temporary debug build made two more speaker-to-microphone recordings
on the offline Huawei with no inserted gap. Parakeet v3's first pass
returned only the 11-word Czech clause in both orders. The English audio
had no decoded tokens. The probe retried a leading or trailing interval
with at least two seconds outside the emitted token timestamps and a
120 ms margin. It kept the first pass and attached the retry in spoken
order. It did not pass the known language boundary to the retry.

| Speech order | Retried interval | First pass | After retry | Extra decode time |
| --- | --- | ---: | ---: | ---: |
| Czech then English | Trailing | 18 edits / 28 | 1 edit / 28 | 718 ms |
| English then Czech | Leading | 18 edits / 28 | 1 edit / 28 | 710 ms |

This was a two-capture probe with Parakeet selected directly. It leaves
model choice, same-language controls, noise rejection and editor behavior
open. Preview 89 does not perform this retry.

#### Routed recovery of a missing clause in the editor

The configured Parakeet v3 fallback now checks separate leading and trailing
VoxLingua windows when the existing pause split is unavailable. The final
decode can retry one missing edge only after the two configured languages
are confirmed and Silero detects speech in that edge. An unsuccessful
retry keeps the primary transcript. A prepared Parakeet route can confirm
its provisional language with a longer opening window.

On the offline Huawei, start and Stop used the floating mic, and both
orders inserted at the caret and passed Undo. The baseline and candidate
used the same two public playback clips on separate microphone captures.
Both references contain 28 words.

| Speech order | Baseline word edits | Candidate word edits | Baseline Stop to commit | Candidate Stop to commit |
| --- | ---: | ---: | ---: | ---: |
| Czech then English | 13 | 1 | 3.770 s | 3.887 s |
| English then Czech | 11 | 0 | 1.065 s | 6.540 s |

Both baseline captures ended on English Zipformer. The candidate selected
Parakeet v3 and recovered the ending or opening respectively. In the first
order it substituted `jsou` for `soudu`. A Czech-only control had seven word
edits, and replaying its exact microphone PCM with the ordinary Parakeet
path returned identical words. The English-only control stayed on Zipformer
and matched all reference words. The candidate device suite passed in
54.086 seconds. Earlier acoustic captures varied in their opening detection
and Czech word accuracy.

The candidate replayed both zero-gap inputs as PCM through the same editor
path. It inserted both clauses and passed Undo in each order, with one
Czech word edit per recording. In the English-first replay, the full
window said Polish and the short ending said Slovak. A longer disjoint
ending confirmed Czech, and the opening confirmed English. The Czech-only
and English-only controls both matched every reference word. The run
passed in 56.496 seconds. The existing one-second-pause replay still
selected the pause in both orders, inserted all 28 words, and passed Undo
in 42.449 seconds.

Run the floating-mic command above with `-e parakeetJunctionMs 0` and
`-e parakeetEdgeOverlay true`. Omit `routedPcmReplay` for the microphone path.
These clips come from two separate speakers. Single-speaker spontaneous
code-switching and battery-only costs remain open.

#### Decoding deadlines for a bilingual preview

The Preview 114 microphone test recorded when each PCM chunk reached the
recorder and when the editor was sampled just before the existing Stop
tap. After Undo, it decoded only the audio available at each recorded
cutoff. The recognizer was already open, and the same recording supplied
the input for each strategy. In two runs, every whole-prefix decode with
at most two word edits took longer than the time remaining before Stop.
This held in both orders with edge recovery alone and with the warmed
final routing and recovery logic.

The second run also timed a cached opening. It approximated the seam from
the known fixture length and decoded only the subsequent audio for each
cutoff. For Czech first, the best result within the accuracy limit had one
edit and an estimated 103 ms to spare. For English first, it had two edits
and 390 ms to spare. The later one-edit English-first result had 55 ms to
spare. These estimates serialize opening and ending decoding and exclude
the time to identify the seam from live speech, queue inference, and write
to the editor. They establish the available compute margin for this capture.

Add `-e parakeetCausalPreviewAudit true -e auditEditorUpdates true` to the
zero-gap microphone command above. Add `-e parakeetCachedOpeningAudit true`
to include the fixture-seam comparison. The Huawei stayed offline and
connected to USB. These replays leave live editor insertion, unknown-seam
accuracy, and battery drain unverified.

The follow-up estimated a seam without using fixture lengths. After a
three-second opening check, VoxLingua classified 1.5-second windows about
every half-second. Two consecutive labels on a different configured
route triggered a split near the quietest frame between the windows.
The timing model included the measured Parakeet open time and both
decodes. Each attempt used only PCM received by its cutoff. It did not
publish the experimental result to the editor.

On one offline Huawei microphone take per order, the estimated switch
decisions were ready 2.49 and 2.82 seconds before the editor was sampled
for Stop. The best estimates within the deadline still had 5 of 28 word
edits for Czech first and 22 of 28 for English first. The best later
results had 3 and 20 edits, respectively. Neither met the two-edit
limit. Separate Czech-only and English-only detector controls found no
switch. The real editor still showed a wrong-language ending during
the English-first preview. After Stop, both orders committed through
Parakeet with one and zero edits, respectively, and passed Undo.

Run the zero-gap microphone audit with `-e parakeetAcousticSeamAudit true`
to reproduce the experiment. The direction labels alone cannot place the
split accurately enough on these captures. The Huawei stayed connected
to USB.

#### Live phrases when the opening route is Parakeet v3

The local overlay test played the same public Czech and English clips in
both orders through the offline Huawei's speaker and microphone. It used
a one-second gap between clips and 1.5 seconds of ending silence, then
read the actual editor before tapping Stop. It configured VoxLingua,
Czech Parakeet v3, English Zipformer, Parakeet v3 as the language-change
fallback, live preview on and cleanup off.

The previous build left the Czech-first preview empty and showed only
English in the other order. Opening Parakeet for both routes produced
both languages before Stop, but increased Stop to ready for the short
English control from 1.60 to 4.71 seconds. That approach was discarded.

The change uses the Parakeet instance already selected for the opening.
In the Czech-first take the editor contained both languages before Stop
with one word edit out of 28. Stop committed all 28 words and Undo
restored the text and caret. A second Czech-first take displayed both
languages and Cancel restored the text and caret. The next recording
committed successfully. The English-first preview showed the English
opening and the final text contained both languages with zero edits.
The short English control kept Zipformer and matched all 17 words.

Czech-first Stop to ready was 3.77 seconds in the previous build and
3.56 seconds with phrase preview. The app process used 9.05 and 11.02
CPU seconds across recording and Stop, respectively. These are single
microphone takes per build, including instrumentation in the same process.
The phone was connected to USB.

Use the floating-mic command above with `-e parakeetJunctionMs 1000`,
`-e requireCzechFirstLive true` and `-e auditEditorUpdates true`. The
test checks the editor at the end of playback with Stop still visible,
then verifies full final text, Undo and Cancel. It also checks the
configured English route and the Czech final result against a separate
decode of the same captured PCM.

With the same clips joined without inserted silence, the Czech-first
preview showed the Czech clause. The English-first preview still
appended incorrect words from the Czech audio. Both final transcripts
kept the two languages with one and zero edits, respectively.

#### Holding an English preview at a continuous language change

The Preview 115 baseline digital replay showed the complete 17-word
English opening at 6.255 seconds. Without a pause before Czech, Zipformer
then added a wrong-language suffix starting at 8.064 seconds. Nine editor
updates carried some of the suffix. Four extra words remained before Stop.

A debug-only experiment checked rolling 1.5-second audio windows with
VoxLingua. It initially held back the last English word as well as the
incorrect suffix. Checking that a recent, whole English hypothesis also
appeared at the next checkpoint recovered the last word. On the same
digital replay, all 17 words appeared by 6.681 seconds and none of the
observed editor updates contained the suffix. Two Czech labels among
three consecutive non-English windows, with confirmed speech, suspended
Zipformer 3.226 seconds before Stop. This experiment kept the English
preview visible through Stop. Parakeet then inserted both languages with
one word edit, the same count as the original final route.

The microphone repeat showed all 17 English words in the editor before
Stop and committed all 28 words after Stop. The English test with trailing
noise stayed on Zipformer and committed all 34 words in both the digital
and microphone runs. The long digital English control retained 48 of 51
words in the last preview and all 51 after Stop. Its app process used
5.688 CPU seconds during recording before the change and 7.027 with the
guard. These are individual runs with instrumentation in the app process.
The phone stayed offline on USB. Battery-only cost remains unmeasured.

#### Trying a local recognizer handoff while the mic is open

The next debug variant closed Zipformer at the confirmed language
change and used the last released token timestamp to start FastConformer
Czech on the captured audio. The first FastConformer pass used 47,744
samples and took 49 ms after a 988 ms model open. Czech appeared in the
editor 2.443 seconds before Stop on the digital replay. The last preview
before Stop kept all 17 English words and 10 of 11 Czech words. It
omitted “Kácení”. Parakeet committed both languages with one word edit
and Undo restored the field. The app process used 7.702 CPU seconds
during recording compared with 4.940 in the original digital run.

On one speaker-to-microphone take the Czech preview appeared 1.402
seconds before Stop. Its last text had two word substitutions, “count”
for “country” and “kcení” for “Kácení”. The final editor text matched
all 28 reference words and Undo restored the field. The test stopped
before running the acoustic controls because it required Parakeet to log
opening recovery and the recognizer logged ending recovery instead.
Neither handoff experiment is enabled in the release build.

On a separate, level-matched FLEURS replay, both the original and the
preview guard chose Parakeet v3 after Stop and left the editor empty.
A fresh Parakeet decode over the captured speech range returned zero
characters on both runs. The capture matched the replayed PCM
sample for sample over the fixture. Splitting at the known fixture
junction returned text with nine word edits across 33 reference words.
The application cannot use that junction during a recording.
The guard reduced the mixed preview's distance from the English opening
from 20 to 10 word edits. A separate 34-word English recording finished
with nine edits in both modes. Its preview went from nine to eleven
edits, and recording CPU time rose from 5.320 to 6.352 seconds.

A repeat still left the editor empty after Stop. In direct decodes of
that capture, adding 20 or 120 ms of silence to each end kept the
result empty. Adding 320 ms yielded 94 characters with 20 word edits.
Splitting at the audio midpoint also returned an empty result.

#### Recovering a blank bilingual transcript with a checked split

The same captured FLEURS input stayed empty with 0.5×, 2× and 4×
gain, a split at the quietest 20 ms frame, two-path Parakeet decoding
and a full Orukeet decode. A scan of adjacent two-second VoxLingua
windows found a split at capture sample 90,400. The junction was at
sample 91,200 in the source clip and 99,200 in the padded capture.
The scan used no fixture position. Independent Parakeet
decodes on the two sides yielded ten word edits across 33 reference
words. Two lower-ranked cuts yielded 15 edits and an empty result.

The final route now retains the confirmed opening and ending labels.
When the unsplit multilingual Parakeet decode is empty and memory
permits, the app checks up to 15 candidate cuts against those labels.
It ranks matches by the weaker language score, checks for sustained
speech on both sides, and retries the best cut with the same model.
Both pieces must yield text. Cancellation and an unusable retry
leave the existing editor recovery behavior in place.

On the offline Huawei YAL-L21, the editor replay verified the same
PCM and route and committed both languages with ten word edits.
Undo restored the original text and caret. The extra recovery took
3.726 s and Stop to ready took 10.462 s in that run. It applies only
to the blank confirmed bilingual route. The English preview still
showed an incorrect suffix while the final decode was pending. The
phone used USB, so these timings give no battery-only measurement.

With a one-second pause in the speaker-to-microphone controls, both
language orders committed and Undo passed. Czech first had one edit
in 28 words and English first had none. The Czech-first Cancel
restored the text and caret. The 11-word Czech, 17-word English and
51-word English controls matched their references. The Czech control
also matched a separate decode of its captured PCM. The new retry
did not run in these controls.

To run the regression, stage the pinned FLEURS clips named in
`FloatingDictationPowerInstrumentedTest.kt`, enable the accessibility
service in the test editor, and use the bilingual selector with
`-e parakeetSplitOverlay true -e parakeetBlankRecovery true
-e routedPcmReplay true`. The test checks the actual inserted editor
text, route, recovery event and Undo.

#### Recovering a blank Orukeet result after a confirmed language change

When Orukeet is selected as the language-change fallback, English
Zipformer now checks the language of new live text before publishing it.
If the live English route and final Czech check confirm the change
and Orukeet returns an empty transcript, Selia uses the same checked
split as Parakeet. Orukeet retries within the admitted speech range
after its first pass with extra lead-in. The language detector closes
before the two pieces are decoded.

On the offline Huawei YAL-L21, Preview 120 displayed invented words
after the English opening in the 33-word FLEURS replay. At Stop it
selected Orukeet, then restored the field without a transcript. With the
new routing, the last live preview retained only the English portion.
Orukeet recovered both languages at capture sample 90,400 with five word
edits. Undo restored the text and caret. Stop to ready took 8.722 s over
USB. The Parakeet v3 replay control still committed both languages with
ten edits and passed Undo.

Three speaker-to-microphone controls used the same Orukeet fallback
setting, with pure English, English followed by noise, and repeated
English followed by noise. Both builds committed all 68 reference words
without edits and kept Zipformer as the final model. Stop to result was
466, 1,138 and 1,530 ms on Preview 120 and 496, 1,175 and 1,495 ms on
the candidate. Total app process CPU from Start through the final result
was 19.972 s and 21.078 s respectively (+5.5%). Each setting had one
USB run per control. Battery discharge was not measured.

In the separate four-model comparison, Parakeet made ten edits on
the production cut and nine on the known junction. Orukeet made five
on the production cut and seven on the known junction. This fixture
shows that a known boundary alone does not remove the remaining errors.

Add `-e orukeetBlankRecovery true` to the bilingual editor and replay
selector above to exercise the Orukeet fallback. The boundary
comparison uses the same three pinned clips and
`RecognitionModelInstrumentedTest#comparesDecodersAtTheKnownBlankRecoveryBoundary`
with `-e blankRecoveryBoundary true`. It also needs the installed
Zipformer, FastConformer, Orukeet and Parakeet v3 models.
For the microphone controls, run
`FloatingDictationPowerInstrumentedTest#keepsEnglishOnItsAssignedRouteInTheEditor`
with `-e englishRoutingEditor true -e englishTailAudit orukeet
-e auditEditorUpdates true`.

#### Preparing Orukeet after a live language change

When the continuous preview confirms a different assigned language and the
live route would choose Orukeet, the worker closes Zipformer and can open
Orukeet while capture continues. Cleanup and insufficient memory disable
this preparation. Stop routes the full recording and either uses the
open model or releases it before opening the final model. The same
confirmed speech range governs blank recovery in both paths. The recovery
search reuses VoxLingua results for identical two-second windows that
occur on opposite sides of different candidate cuts.

On the Huawei, the two Preview 121 PCM replays took 8.477 and 8.577 s
from Stop to ready. The first two warm preparation runs took 5.325 and
5.348 s. After limiting preparation to installed routes and isolating
the uncertain preview path, the same replay took 5.462 s. Every run
used cut 90,400 and inserted the same text with five edits across 33
reference words. App process CPU across both stages was 17.47 and
17.54 s on Preview 121 and 16.57 s in the final build. The three
English microphone controls kept Zipformer and committed all 68 reference
words. The Parakeet control kept the same 10 edits and passed Undo.
These are USB results.

The Orukeet replay accepts `-e cancelWarmOrukeet true` to cancel with
Orukeet loaded, check restoration of the editor and run the same dictation
again. With `-e failWarmDetector true`, the test rejects the first
prepared routing check and verifies that the full Stop path recovers the
transcript. The combined run restored the editor on Cancel, prepared a
new model, and inserted the same transcript after the injected detector
failure. The process used 812 MiB PSS while Orukeet was prepared.

#### Protecting the live English preview between pauses

The guard applies to a routed English Zipformer preview with VoxLingua,
an installed Parakeet v3 or Orukeet language-change fallback and an assigned
alternate language. It checks rolling 1.5-second speech windows at
roughly 750 ms intervals. It releases short, retained hypotheses from
English windows. An unchanged hypothesis from the preceding English
check can still be released after an ambiguous window. A revision
invalidates the discarded words. Two matching alternate labels among
the last three checks, plus confirmed speech, suspend the English
preview. A pause resets the votes. Stop uses the full capture for
final routing.

On the offline Huawei YAL-L21 no-pause replay, the original code
wrote nine editor updates with an incorrect suffix and showed four
extra words just before Stop. With the guard enabled in ordinary
configuration, all observed preview writes were English prefixes.
The complete 17-word opening appeared at 6.563 s, compared with
6.287 s originally. The speaker-to-microphone take also showed the
complete opening before Stop with zero incorrect suffix updates.
Parakeet's final text had one edit in 28 words on each take. Undo
restored the editor text and caret.
With a one-second pause, the microphone controls kept both languages
in the final text in each order. Cancel restored the Czech-first
editor. The Czech control and the short and long English controls
matched their references.

An intermediate 1-second schedule consumed less recording CPU on
the long English replay but lost four words of the English opening
on the bilingual replay. The 750 ms experiment's long English
preview showed 48 correct words before Stop, compared with 50
originally. For those 48 shared words, the observed delay was
605 ms at the median and 1,132 ms at p95. The final result matched
all 51 words. Recording CPU was 7.043 s compared with 5.809 s.
These are individual replay runs on USB.

The editor regression uses `FloatingDictationPowerInstrumentedTest#keepsBothLanguagesAcrossAParakeetPauseInTheEditor`
with `-e parakeetSplitOverlay true -e zipformerContinuousGuard true
-e parakeetEdgeOverlay true -e parakeetJunctionMs 0
-e auditEditorUpdates true`. The English preview, full bilingual
commit, chosen model, and restored editor are checked. Add
`-e routedPcmReplay true` to replay the same samples.

#### Retesting the Czech preview handoff against Preview 117

The offline Huawei YAL-L21 replay showed all 17 English words and no
Czech before Stop on Preview 117. The final Parakeet transcript had one
edit across 28 reference words. The new editor assertion failed on the
missing Czech preview. The same test verified Undo and the unchanged
English and Czech controls.

An experimental handoff closed Zipformer and opened the installed
FastConformer Czech model. It started reading 640 ms before the last
released English token timestamp. The first Czech update appeared 2.476 s
before Stop on digital replay. One editor snapshot matched all 28
reference words, and Cancel restored the text and caret. A subsequent
editor update made the Czech ending shorter and less accurate before Stop.

Limiting the decode to detected speech still produced an extra word
and errors at the language boundary on a microphone capture. Czech
appeared 1.586 s before Stop, and the sampled preview had three word
edits. Another microphone capture kept the English preview throughout.
Both final transcripts used Parakeet and had one word edit.

Rechecking the Czech language before extending the draft reduced
updates. In a digital replay, the six continuation labels were
`sk, sk, bs, sk, cs, tt`; only the fifth extended the preview.
Thirteen starts from 480 ms before to 480 ms after the proposed cut
were decoded on the same captured PCM and to the same endpoint.
None improved on the two word edits at the proposed cut. The
experimental live handoff stayed outside the release. All recordings
used public fixtures and the phone remained on USB.

#### Testing one smaller bilingual recognizer

The opt-in test
`RecognitionModelInstrumentedTest#comparesCompactBilingualRecognitionOnAudioPrefixes`
compares Parakeet v3 INT8 and a pinned [TranscribePsy 250M EU INT8
export](https://huggingface.co/pantinor/transcribepsy-250m-eu-sherpa/tree/6a233aada1e8888233c788e9c8a1632db8f814ff).
Both use sherpa-onnx's offline NeMo transducer with one CPU thread.
The phone runs Parakeet, TranscribePsy, TranscribePsy and Parakeet in
that order. Model verification happens before the open timer. Each
model transcribes the same public PCM in both language orders without
a split or a language hint. The test also measures prefixes ending one
second and half a second before playback ends.

| Model | Open time | Full mixed decode | Edits in both full orders |
| --- | ---: | ---: | ---: |
| Parakeet v3 INT8 | 2.59 to 2.78 s | 2.03 to 2.07 s | 18/28 |
| TranscribePsy 250M EU INT8 | 2.15 to 2.25 s | 1.11 to 1.19 s | 2/28 |

Parakeet's unsplit result omitted English. The app can recover missing
speech through its existing final routing. TranscribePsy transcribed
the half-second-short English-first prefix with zero edits and the
Czech-first prefix with one. Those
decodes took 1.06 to 1.09 s, so starting them at that cutoff would
finish after playback ends, before any cost of writing to the editor.
TranscribePsy matched the English-only control and made one edit in
the Czech-only control. Parakeet matched both controls.
After the full mixed decodes, the measured app PSS was 649 to 654 MiB
for TranscribePsy and 1,003 to 1,173 MiB for Parakeet. These are app
process samples in one test sequence, including allocator reuse.

On the separate 33-word FLEURS recording from the blank-result
regression, both compact-model runs instead produced
`<unk> he said. července`, with 30 edits. Raw Parakeet preserved most
of the English and had 15 edits. The app's routed final decode
recovered both languages with 10 edits, and Undo restored the text
and caret. The compact model stayed outside the app catalog.

Pass `-e psyOfflinePreview true` and stage the four verified files
listed in the test under `files/models/catalog-v1/transcribepsy-eu-probe`.
Use the ordinary ready marker with the same hashes and sizes. Stage
`parakeet-en.wav` and `parakeet-cs.wav` in the test app's files directory.
Add `-e psyHeldOut true` and the three pinned inputs in
`shortBilingualRecoveryFixture` to include the FLEURS case.
The opt-in model lives in the test catalog only. The comparison measures
native inference on Huawei over USB. Live publication, microphone
accuracy, and battery-only use remain open.

#### Automatic Nemotron in the editor

The direct Automatic Nemotron route used the existing streaming engine
on the offline Huawei. The test read the editor near Stop, then checked
the committed text and verified that Undo restored the text and caret.
It used the same continuous clips in both language orders, plus the
level-matched FLEURS recording from the blank-result regression.

| Input | PCM preview / final edits | Microphone preview / final edits | Reference words |
| --- | ---: | ---: | ---: |
| English then Czech | 6 / 5 | 6 / 5 | 28 |
| Czech then English | 4 / 4 | 15 / 15 | 28 |
| English | 1 / 0 | 1 / 0 | 17 |
| Czech | 4 / 5 | 5 / 3 | 11 |
| Mixed FLEURS | 11 / 11 | 10 / 10 | 33 |

These are preview reads taken before the Stop tap. The next editor
write could still finish a word in that interval. Both languages
appeared before Stop in each bilingual capture. The PCM English-first
preview omitted the first five Czech words. In the microphone
Czech-first run, the recognizer omitted the first English sentence.
Stop to ready for the Czech-first microphone take was 1,065 ms.
The English-first microphone take took 1,505 ms. All runs used USB.
Silence left the field empty in both test modes.

Run `transcribesBothLanguageOrdersWithoutAnInsertedPause` below with
`-e continuousBilingualModel nemotron-3-5-streaming-560ms-int8
-e auditEditorUpdates true`. Add `-e routedPcmReplay true` for PCM.
`-e nemotronHeldOut true` adds the pinned FLEURS fixture from
`shortBilingualRecoveryFixture`. This measures recognition quality
separately from successful commit and Undo.

With the same PCM and the already-loaded model, the native test
opened fresh streams on either side of the known fixture junction.
The intact English-first recording had five edits in 28 words.
The separate English opening had one edit, and the fresh Czech
streams had eight, six, seven and five edits in 11 words from
offsets of −640, −320, 0 and +160 ms. Opening a fresh stream
recovered some omitted Czech words and increased the combined edit
count. The Czech passes took 3.58 to 3.86 s. The intact stream
produced the fewest combined edits at the tested cuts.

Run `RecognitionModelInstrumentedTest#comparesFreshNemotronStreamsAtTheFixtureLanguageBoundary`
with `-e nemotronFreshStream true` and the same two public files.

#### Rechecking the language of ongoing speech

The Zipformer preview skipped VoxLingua indefinitely when its words
stayed the same after publication and no competing language vote
was pending. The regression keeps the recognized English words
constant while voiced audio continues and the detector reports Czech.
An unchanged preview becomes eligible for another language check
three seconds after the last voiced check. The existing speech gate,
language votes and speech confirmation still govern a suspension.
Short utterances can end before a second vote.

The no-pause Huawei editor regression still kept the complete
17-word English opening visible before Stop. The final Parakeet
commit had one edit in 28 words on PCM and no edits on the
microphone take. Undo restored the text and caret.
Short and long English and English with trailing noise matched their
references after Stop in both runs. The Czech-only microphone
control had 12 edits across 11 reference words. It took the direct
Czech Parakeet path, and replaying its captured PCM through that
model returned the same words.

#### Showing the first Czech phrase after a confirmed pause

With live preview on, English assigned to Zipformer, Czech assigned to
FastConformer, VoxLingua detection, Parakeet v3 language-change fallback
and cleanup off, Selia can show the first Czech phrase after a confirmed
pause while recording. It uses the latest English hypothesis from before
speech resumed when the last voiced check identified English. Otherwise
it keeps the published opening. It closes the English stream and detector
before opening the configured Czech recognizer. The Czech preview includes
120 ms of audio before the first active frame and stops at a pause or the
six-second phrase limit. Stop still routes and decodes the full recording.
The provisional result is used only in the editor.

The Huawei replay used an English clip, a one-second gap, a Czech clip,
and 1.5 seconds of ending silence. Before the change, the last preview
contained 16 of 17 English words and no Czech. The initial prototype
added Czech with a clipped first word. Keeping the last English hypothesis
before the pause and the Czech lead-in gave all 28 words before Stop.
The final Parakeet text also matched all 28 words. The test matched the
full captured PCM against the fixture, then checked Undo. Cancel after a
second bilingual preview restored the original text and caret.

| Huawei editor capture | Before Stop | Stop to ready | Recording CPU |
| --- | --- | ---: | ---: |
| Preview 118, identical PCM | English only, 16 of 17 words | 7.106 s | 5.889 s |
| Candidate, identical PCM | 28 of 28 words, 0.991 s before Stop | 6.889 s | 7.136 s |
| Candidate, speaker into microphone | 28 of 28 words, 0.624 s before Stop | 7.172 s | 7.435 s |

The microphone take also matched the full final text and passed Undo.
The microphone Cancel repeat restored the field. The recordings used
USB with no default network. These are individual captures of public
fixtures. They cover one English-to-Czech transition with a pause.
The paired PCM run added 1.247 CPU seconds during recording. Stop during
the Czech model's startup was outside these measurements.

Run the existing Parakeet overlay test with `-e parakeetSplitOverlay true
-e requireFastConformerPausePreview true -e parakeetJunctionMs 1000
-e auditEditorUpdates true`. Use `-e routedPcmReplay true` for identical
PCM. The Czech FastConformer model must be installed. The test observes
both languages before Stop and checks the actual final recognition route,
the editor text and the English and Czech controls.

#### Keeping a confirmed Czech phrase with Orukeet at Stop

With Orukeet as the fallback, the English preview can now publish the
first confirmed Czech phrase using FastConformer. If the final language
window has no assigned route, Stop can reuse a confirmed six-second live
window. The full window must match the captured samples, cover the
remaining voiced audio and follow a pause with independently confirmed
English speech. End padding does not count as new speech. Stop still
decodes the complete recording with the selected model.

On the offline Huawei, Preview 122 identified Czech during the live
retry. Stop labelled its shorter window Slovak and committed the mixed
recording through English Zipformer, with 13 edits in 28 reference words.
The same PCM with the change showed all 28 words 992 ms before Stop. Stop
verified the live samples, selected Orukeet and committed both languages
with one Czech spelling edit. Stop to ready was 3.701 s on Preview 122
and 6.368 s with the bilingual decode. Recording CPU was 5.694 and
7.035 s respectively. The Cancel repeat restored the text and caret.
On the speaker-to-microphone take, all 28 words appeared 609 ms before
Stop. The final Czech label was assigned directly, and Orukeet committed
both languages with the same spelling edit in 6.184 s. Both runs used USB.

Add `-e orukeetPauseHandoff true` to the FastConformer pause replay
above. It checks the complete live text, the Orukeet route, the
matching-samples event and the final text in the editor. The JVM test
also rejects changed samples, preview overflow, an assigned Stop
language, an unconfirmed opening and speech beyond the live window.

#### Preparing Orukeet during the confirmed Czech preview

After confirming the pause-based English-to-Czech handoff, the app verifies
the selected Orukeet fallback while FastConformer prepares the Czech
preview. It opens Orukeet after FastConformer releases the native slot.
Stop still routes and decodes the complete recording. A prepared Orukeet
can decode even when the route has an optional Czech retry. FastConformer
reopens only after Orukeet closes and only if the confirmed ending range
matches an actual empty final clause.

On the offline USB-powered Huawei YAL-L21, the reference build took
6.121 and 6.124 seconds from Stop to editor ready. The prepared build
took 4.624 and 4.631 seconds. The runs alternated builds in ABBA order
with the same replayed PCM. Both builds displayed the same preview
about 12.75 seconds after recording began and committed identical
bilingual text with one spelling edit in 28 words. The prepared runs logged one final decode
with Orukeet already open and retained the eligible Czech retry. The
nonempty ending did not trigger that retry. Cancel restored the text
and caret after Orukeet startup began.

The two reference runs used 15.143 and 15.050 process CPU seconds during
recording and Stop. The prepared runs used 14.929 and 14.875 seconds.
The model preparation moved CPU work into recording. The second reference
test's log lookup timed out after the editor commit. Its separately
captured trace contains the expected matching-samples event. The prepared
test now checks the pause and warmup events directly in the app process.
A repeat with these checks took 4.663 seconds and used the same route
and transcript.

Run the preceding pause test with an explicit one-second gap and add
`-e requireWarmOrukeetPause true` on the prepared build. The PCM arm
checks the exact recording and the armed ending retry. The test samples
the first Stop on its normal schedule, then waits for the warmup event
only in the separate Cancel check. These timings do not measure battery
discharge.

#### Keeping a confirmed pause when the combined language is unassigned

When a routing window has no assigned language, Selia can still confirm
the opening and ending languages separately. If a live preview already
identified the opening and routing selects the Parakeet v3 fallback,
Selia also checks the longest pause in a bounded window before the
ending. It uses the pause
only when the adjacent audio confirms both expected languages. If the
split fails, the same full recording still goes through Parakeet's edge
and blank recovery.

On Huawei YAL-L21, the same untrimmed English-to-Czech PCM replay first
identified English in the preview and labeled the combined opening
Polish at Stop. The previous build then confirmed English and Czech
at the edges, but made four word edits in the final 28-word transcript.
The new route confirmed the pause at sample 79,360 and committed all
28 words in the editor on each candidate run. Undo restored the text
and caret. Stop to ready took 7.343 s on the previous build and 7.572 s
on the final candidate. The same test injects a failure during the
optional pause check and verifies that the confirmed edge route stays
available. These were individual USB runs.

The no-pause regression still used the blank-recovery grid at sample
90,400 and kept its previous ten edits across 33 words. Undo passed.
Speaker-to-microphone controls with a one-second pause also committed
all 28 words in each language order and passed Undo.

The earlier short-pause experiment applied an energy trim to the Czech
fixture before recording. It removed 600 ms at the beginning and 400 ms
at the end. Moving the final split earlier in that replay did not recover
“Pacient” at any of the eight checked cuts on Parakeet, FastConformer or
Orukeet. A separate Orukeet decode of the untouched Czech fixture
matched all 11 words. The new editor regression uses the untouched Czech
audio and compares the full normalized output.

Stage the pinned `parakeet-en.wav` and
`cs-14629680071068666837.wav` in the app's files directory. Use
`FloatingDictationPowerInstrumentedTest#keepsBothLanguagesAcrossAParakeetPauseInTheEditor`
with `-e parakeetSplitOverlay true -e requireFastConformerPausePreview true
-e parakeetUnmatchedPause true -e routedPcmReplay true`. The English
route uses Zipformer and the Czech route uses FastConformer. The final
decode uses Parakeet v3.

#### Testing a shorter language retry after a pause

The Huawei window probe fed the production pause detector the same bytes
for every candidate duration. Each input started with the pinned English
quote and a one-second pause. The endings were the pinned English and
Czech fixtures and 69 FLEURS clips. The test confirmed a Czech label with
the sustained-speech check used by live routing. Missing windows lacked
enough audio after onset, including the trailing silence.

| Input | Endings | Completed 3 s windows | Confirmed as Czech |
| --- | ---: | ---: | ---: |
| Czech PCM | 7 | 7 | 7 |
| English, Slovak, Slovenian and Polish PCM | 64 | 62 | 0 |
| Czech speaker into microphone | 2 | 2 | 1 |
| English, Slovak, Slovenian and Polish speaker into microphone | 5 | 5 | 0 |

The two-second window confirmed three of the seven Czech PCM endings.
The three-second window also confirmed the four that received another
label at two seconds. On the microphone, the weekday fixture changed
from Japanese at two seconds to Czech at three. The other Czech clip
changed from Czech to Polish, so the two-second confirmation still
matters. The median process CPU for the extra three-second call was
160 ms across the 60 non-Czech inputs that would have reached it.

An editor experiment inserted a three-second retry between the existing
two- and six-second checks. Both builds replayed the same Czech ending,
`cs-14629680071068666837.wav`, after the English opening. Preview 119
showed 16 English words and no Czech. The candidate showed all 17 English
words and made three edits in the 11-word Czech ending. The first
bilingual write reached the editor 726 ms before Stop. It omitted
“Pacient” and transcribed “ebola” as “aplo”.

Both builds committed the same final Parakeet text, which omitted
“Pacient byl”. Word counts here use lowercase words with punctuation
removed on both sides. The experimental editor test failed in both
builds because its reference still contained punctuation and capitalization.
Recounting the captured editor text still puts the candidate preview above
the two-edit limit. The English and Czech controls committed their expected
words. In the paired mixed replay, recording CPU was 5.050 s and 6.251 s,
and Stop to ready was 9.328 s and 9.480 s. These are individual USB runs.
The three-second retry remains an experiment. Battery use is unmeasured.

Stage the pinned `parakeet-en.wav` and `parakeet-cs.wav`, plus
`short-full-routing` and `polish-routing` with their existing verified
manifests. Install VoxLingua. The optional microphone arm adds seven
speaker-to-microphone captures. Read the `SeliaSpeakAsrBench` log for
the label, speech check, capture position and timing of each window.

```powershell
adb -s DEVICE shell am instrument -w -e resumedLanguageWindows true -e resumedLanguageMicrophone true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesResumedLanguageWindowsAfterAPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### English words inserted into the editor

The offline Huawei used the saved route combination of English Zipformer,
Czech Orukeet and VoxLingua. Both language-change fallback and semantic
editing were off. The test read the provisional and committed editor text,
verified the final English route, and used Undo to check text and caret
restoration. An early window classified the traffic clip as Yiddish on
one capture. The longer preview window and final check both selected
English. The error in the field came from recognition on the English route.

A repeat decoded the same captured PCM with the English-only Parakeet
TDT v2 after observing each normal Zipformer commit. Parakeet used the
ordinary speech range and a fresh model session. Its measured batch time
includes model setup. Zipformer's time starts at Stop after live decoding.

| Public fixture | Zipformer edits and Stop to commit | Parakeet v2 edits and batch time |
| --- | ---: | ---: |
| Country quote | 0, 1.139 s | 0, 4.370 s |
| Traffic flow | 5, 0.948 s | 3, 5.161 s |
| Genetic variation | 0, 0.948 s | 0, 3.714 s |

Zipformer committed “studying traffic float” and “per cent circantine”
on the repeat. Parakeet returned “studying traffic flow” and “100%
certainty”. The three Parakeet edits count the written percentage against
the three spoken words. Zipformer kept all three final outputs on its
assigned English route. The country quote had an extra comma after “Ask”
and the genetic variation sentence lacked its final period.

With Parakeet v2 assigned to English, a separate microphone run inserted
the same three Parakeet outputs into the editor and passed Undo. The model
showed zero words before Stop on all three.

| Fixture | Zipformer word edits | Parakeet v2 word edits | Zipformer Stop to commit | Parakeet v2 Stop to commit |
| --- | ---: | ---: | ---: | ---: |
| Public Kennedy excerpt | 0 | 0 | 1.139 s | 3.898 s |
| Traffic | 5 | 3 | 0.948 s | 3.404 s |
| Genetic variation | 0 | 0 | 0.948 s | 1.731 s |

These editor timings came from separate captures at media volume 10/15.
The same-PCM comparison above isolates the lexical quality difference.

Stage `parakeet-en.wav` and the English FLEURS test archive members
`test/12741024238657315067.wav` and `test/10335587906469246566.wav` as
`files/en-traffic.wav` and `files/en-research.wav` after the same
bitexact 16 kHz PCM16 conversion used above. The
[pinned archive](https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/en_us/audio/test.tar.gz)
has SHA-256 `d9c2e37b41aacd41bc283554a0a82b5476b36887049774ecb2819dcaaa55a356`.
The research clip is nearly silent at source level. Playback applies 80×
gain to that clip. An initial run at its source level made no editor
insertion. The repeated test ran in 45.694 seconds with the phone on USB.

A snapshot run captured the test editor before and after Stop. The
keyboard displayed Czech while the text and the selected speech route
stayed English. Four seconds of room sound with silent playback left the
editor unchanged while listening and after Stop, with no transient text
event. `Altano` did not appear in these captures.

```powershell
adb -s DEVICE shell am instrument -w -e englishRoutingEditor true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsEnglishOnItsAssignedRouteInTheEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Add `-e englishEditorModel parakeet-tdt-v2-int8` for the Parakeet editor
route, or `-e editorScreenshots true` to capture the public fixture's test
editor in the app cache.

##### English quote followed by silence or noise

The Huawei replayed only the pinned English quote through its built-in
speaker into the real microphone. The three inputs were the quote followed
by four seconds of silence, the same input followed by three seconds of
seeded noise, and the quote repeated before the same silence and noise.
Each run read the visible text before Stop and after commit, checked the
final route and all recognized words, and verified Undo.

| English input | Final word edits, assigned / fallback | Stop to commit, assigned / fallback |
| --- | ---: | ---: |
| Quote, then silence | 0/17 / 0/17 | 1.099 / 0.746 s |
| Quote, silence, then noise | 0/17 / 0/17 | 1.196 / 1.666 s |
| Repeated quote, silence, then noise | 0/34 / 0/34 | 1.183 / 1.601 s |

With the saved VoxLingua route pair, English Zipformer produced the live
and final text in both modes. The captured text matched before and after
Stop in all six takes, including Zipformer's extra comma after `Ask`.
With fallback on, VoxLingua labeled the late noise windows `nn` and `cy`.
Neither was assigned, so Stop retained English. The reported `Altano`
tail did not occur. Wi-Fi was off, the media stream was 10/15, and USB
supplied power. Each mode used fresh microphone captures.

Use the English editor command above with `-e englishTailAudit assigned`.
This needs only the pinned `files/parakeet-en.wav` WAV. Use
`-e englishTailAudit fallback` to enable confirmed language-change fallback
with installed Parakeet v3 for the same three inputs.

With Welsh and Norwegian Nynorsk assigned and Whisper Base set as the
language-change fallback, Preview 90 switched to Whisper after classifying
the noise as Welsh. The editor kept all 17 English words, but Stop to Ready
took 4.928 s. The regression failed its route assertion.

The late fallback now needs sustained speech in the same tail range that
produced the candidate language. Silero must return six consecutive 512-sample
windows in the inclusive confidence interval 0.90 to 1.0, using the original
gain or an independent amplified pass. The comparison uses the positive
probability encodings. During the pilot, the Huawei logged an accepted
score of 0.037314862 with the floating-point threshold, despite that
threshold being 0.90 in the compiled code. The cause of that discrepancy
is unverified. In the next run both noisy tails still received `cy` from
VoxLingua. Both kept Zipformer and committed the full English reference
in 1.519 and 1.374 s. The same test passed again on the final debug build,
with 1.448 and 1.386 s to Ready. Undo passed. The baseline and candidate
used fresh microphone captures. This check covers the late fallback branch
after an established opening route.

On the same final debug build, the existing English-to-Czech editor replay
still confirmed Czech at the end and switched to automatic Orukeet.
The field contained all 62 reference words with zero edits and Undo
restored the original text and caret. This control used pinned PCM.

Add `-e englishTailAudit configured` with installed Whisper Base to reproduce
the regression. The test requires an actual noise-triggered route rejection
and exact final words before checking Undo.

##### Native English decoder comparison

On the offline Huawei, 12 of 24 pinned English FLEURS recordings passed
the ordinary energy gate at source volume. Each decoder saw the same
trimmed samples from those 12 cases (243 reference words). Greedy Zipformer
made 96 edits. Its two- and four-path search variants made 94 and 92 with
longer decode time, and both kept the `traffic float` error. Nemotron with
an explicit English hint made 43 edits and recognized `traffic flow`.
Two Nemotron threads produced identical text to one in both runs.
Total decode wall time fell from 61.34 and 63.23 s to 39.50 and 39.61 s.
Accumulated process CPU rose from 61.34 and 63.26 s to 92.13 and 92.47 s.
These are paired file decodes with models loaded, on USB power. The
search and thread candidates were left out of the app.

#### A middle window after a refused route

The offline Huawei YAL-L21 ran the pinned 48-clip Czech, English, Slovak
and Slovenian comparison on USB. Every input passed the speech gate.
The baseline models the strict final choice, including the four-second
suffix check only when the production route would run it. After a
refusal, the candidate checks a distinct four-second window centered
inside the admitted routing span. It considers the highest-scoring
language across all 107 VoxLingua labels.

| Policy or detector | Correct Czech / 12 | Correct English / 12 | Slovak or Slovenian assigned to Czech or English / 24 | Loaded opening, median |
| --- | ---: | ---: | ---: | ---: |
| VoxLingua, current final policy | 11 | 12 | 0 | 308 ms |
| VoxLingua, plus middle window after refusal | 11 | 12 | 0 | 308 ms |
| Whisper Base | 8 | 12 | 1 | 644 ms |
| Whisper Small | 10 | 12 | 1 | 1,848 ms |

The middle check ran on 22 inputs and changed zero decisions. It took a
median of 124 ms and at most 128 ms. The problematic Czech clip
`cs-4844243567685415206.wav` still scored Slovenian in the middle.
The production suffix retry had recovered the other missing Czech
opening, `cs-9505050723297396822.wav`. These timings exclude native
session setup and editor work.

Whisper Small correctly identified the first clip in the direct test.
In a separate strict routed editor run on the same recorded inputs,
it selected Czech and Orukeet at Stop. The transcript had 7 edits in
16 words and arrived after 6.881 s. The English control kept Zipformer,
with 1 edit in 12 words and 6.474 s after Stop. Neither clip had text
visible before Stop. Undo restored the text and caret for both. In the
48-clip test, Whisper Small also assigned one real Slovak clip to Czech.
The comparison supports retaining the current routing policy.

Run the [pinned detector benchmark](#retrying-a-refused-route-and-testing-automatic-fallback)
with `-e finalLanguageInteriorProbe true` to repeat the comparison.
Use the paired editor command there with fallback off and
`-e routedDetector whisper-small-lid` to repeat the editor test.
The app and test APK SHA-256 values were respectively
`13e6d290a332c4d011984592df5d9189b09d872f35570b752c25d0ad7b8dc4ac` and
`fc10b8b574d12834e9ff86d692ea38974d8b576ce61b4a2952045aca0e9b6faa`.

#### Routing windows shorter than one second

The Huawei YAL-L21 played four excerpts from the two pinned Czech and
English fixtures through its speaker at media volume 10 of 15. It
captured each excerpt with `AudioRecord` and compared the recording
with the digital playback samples. All eight inputs passed the energy
gate and had final routing windows of 0.56 to 0.96 seconds. The phone
was on USB with no active default network. The final test ran on APK
`a1347656d551cf28e7137b153d57a95cb0ad5bd348fcfe0e8995f02cee13eff7`
in 39.280 seconds.

| Input sent to VoxLingua | Correct label in the final run |
| --- | ---: |
| Current final window | 0/8, all returned no label |
| One second with real surrounding audio | 1/8 |
| Up to 800 ms of real audio on each side | 1/8 |

Both added-context variants misidentified every other input. Neither
got a correct label in the initial run. The existing one-second minimum
remains in place. Strict routing rejected all eight final windows.
With automatic fallback enabled, the production recognizer selected
Orukeet for all eight. It returned `ask` for the first English excerpt
digitally and through the microphone. For the Czech digital excerpts,
one output was unrelated English and one was empty. The Czech microphone
results differed from their digital counterparts by two and three word
edits. Those edit counts measure agreement between inputs. The excerpts
can cut through words and do not provide a short-phrase accuracy score.
Microphone transcripts were kept out of the logs.

The Advanced settings help now explains how automatic fallback can try
a short recording, and the message for an unknown language explains the
option. The fallback still requires explicit opt-in. The dashboard test
verified the help on-device, selected and enabled the fallback, recreated
the activity, and checked the saved Czech, English, and Czech model
selections with full digital fixtures. It passed in 24.855 seconds.

```powershell
adb -s DEVICE shell am instrument -w -e pairedShortRouting true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#comparesShortRoutingWithRecordedContext' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Routed live preview in a real editor with controlled PCM

The Huawei YAL-L21 ran the production accessibility service, local models
and a focused Android text field with Gboard. The test started the real
`AudioRecord` reader and substituted pinned fixture samples at its read
cadence, before the same chunks reached live preview and the final capture.
The one-shot substitution runs only in debug. The release bytecode neither
claims the callback in the service nor invokes it in the reader.

With USB attached and no active default network, VoxLingua chose Orukeet
for both Czech recordings and Zipformer for English. The test observed
each preview while Stop was still available. Czech Cancel restored the
original text and caret. Czech and English Stop committed the expected
transcripts, and Undo restored the original text and caret in both cases.

| Recording | Selected model | First editor preview after Start | Stop to committed text | Word edits |
| --- | --- | ---: | ---: | ---: |
| Czech, Cancel | Orukeet | 11.023 s | — | — |
| Czech, Stop | Orukeet | 10.537 s | 4.529 s | 1 of 11 |
| English, Stop | Zipformer | 6.254 s | 0.552 s | 0 of 17 |

The test passed in 111.493 s, including setup. After enabling the
accessibility service, opening the keyboard with a tap on the test editor
was necessary on this run. The debug APK SHA-256 was
`198b91a55120f3b64fbbc38c25636c71fba2695b9f97e83ac5f3ecd48517ef05`.
These timings include the delivery cadence of the fixture. The test
does not measure microphone audio quality or battery discharge.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOrukeetPreview true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Reusing Orukeet at Stop when the final route agrees

The same Huawei replay compared the previous APK
`198b91a55120f3b64fbbc38c25636c71fba2695b9f97e83ac5f3ecd48517ef05`,
the first candidate
`afc52b09821d202dc6a1611334a07188d02e85890287d335e153203b42c30e0f`,
and the final APK
`7dbf103df156f9de31775fe1fe83bb590793a9bcc986debba494266b55daae5d`.
All runs used VoxLingua, Orukeet for Czech, Zipformer for English,
live preview on, cleanup off, USB power, and no active default network.
The new path sent the same final audio window to VoxLingua while
Orukeet remained open. It decoded from the saved audio with that
recognizer when the route stayed on Orukeet. The final build checks
available memory before waiting for the capture and again before detection.

| Recording | Previous Stop to committed text | First candidate / final build | Word edits in each run |
| --- | ---: | ---: | ---: |
| Czech | 4.538 s | 1.744 s / 1.763 s | 1 of 11 |
| English | 0.560 s | 0.518 s / 0.557 s | 0 of 17 |

All three measured runs passed live preview, Cancel, final insertion, and
Undo. The final Czech preview arrived 10.490 s after Start. The highest
sampled process RSS watermarks were 1,463,504 KiB, 1,265,644 KiB, and
1,268,932 KiB respectively. One repeat without reinstalling timed out
before the floating mic appeared. Android reported an unbound service,
and reinstalling the final APK before the next run restored the binding.
These runs use one device. Battery discharge and the low-memory branch
remain unverified.

A separate native test compared both final paths on identical inputs.
The kept Orukeet route produced the same Czech result as a fresh native
recognizer. With English input, the final language check chose Zipformer
while Orukeet was still open. After Orukeet closed, Zipformer opened and
matched the ordinary English result. The test required the forwarded
language choice to avoid a second final detector call.

```powershell
adb -s DEVICE shell am instrument -w -e voxLinguaCheck true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#voxLinguaRoutesCzechAndEnglishAndReleasesTheNativeSlot' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Reusing routed Orukeet with cleanup enabled

The routed Orukeet preview publishes raw phrases. Qwen3 begins only after
final recognition has released Orukeet. With Qwen3 1.7B selected, the
updated path can keep Orukeet open through the final VoxLingua check and
reuse it when the route agrees and the memory check passes.

Huawei YAL-L21 exercised the floating microphone and Android editor. The
debug relay supplied identical pinned Czech PCM twice per build. The
configuration assigned Czech to Orukeet and English to Zipformer, with
cleanup and live preview enabled. The phone stayed on USB with no default
network.

| Build | Stop to Use original transcript | Stop to original text committed |
| --- | ---: | ---: |
| Close and reopen Orukeet | 4.435 s / 4.509 s | 4.638 s / 4.714 s |
| Keep Orukeet open | 1.782 s / 1.722 s | 1.983 s / 2.013 s |

All four normalized transcript hashes matched, with one word edit in 11.
Use original transcript kept the recognized text, and Undo restored the
surrounding field text and caret. The updated build logged both final
VoxLingua checks while Orukeet was open. The app APK hashes were
`5748d317eb7b4c40b2fdd22e91ea2e30013cb05da61d0ede668eac85ede72df4`
and `adf1ac514f24d6e4dd25c72588580dc45b9fc7fbc6779ac9030c1c9149884b77`.
This timing covers access to the original transcript before completion
of Qwen generation.

The acoustic rerun used the built-in speaker and microphone at media
volume 10 of 15. The original-transcript action appeared after 1.770 s,
and Undo restored the text and caret. The strict Czech check failed with
two word edits, including a wrong last word. A fresh Orukeet recognizer
reproduced the editor transcript on the exact captured samples and
production span. Starting 20 ms earlier recovered all 11 words on this
capture. Parakeet TDT v3 also matched all 11 on the original span. The
acoustic run measures one sentence on this setup.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOrukeetPreview true -e routedOrukeetCleanup true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Install Qwen3 1.7B alongside the models for the routed preview. Add
`-e routedCleanupBaseline true` on the previous APK. For the acoustic
audit, omit `-e routedPcmReplay true` and add
`-e routedCzechEndingAudit true -e routedCzechReplayModel parakeet-tdt-v3-int8`.

#### Choosing the original transcript before final recognition

With text cleanup enabled, Stop now offers **Use original transcript** while
recognition finishes. Choosing it early uses the final ASR result and skips
the final cleanup edit. The service cancels any current cleanup work and
continues applying the existing editor and Undo checks.

On the Huawei YAL-L21, both builds routed the same debug PCM fixture through
VoxLingua and Orukeet with Qwen3 1.7B cleanup selected. Both used the actual
floating control and a focused Android editor. On the baseline the action
first became available after final recognition. The candidate logged the
tap before the final route result and skipped the final edit. Both committed
the same normalized transcript with one word edit in 11 words. Undo restored
the text and caret.

| Measured from Stop | Baseline | Updated |
| --- | ---: | ---: |
| First observed original-transcript action | 1.846 s | 0.242 s |
| Original text committed | 2.165 s | 1.819 s |

These are single observations per build. The phone was on USB power with
no default network. The replay covers the editor path using controlled
PCM and does not measure microphone audio quality or battery discharge.
Two additional runs on the updated build chose the original transcript
after final recognition. Both committed the same normalized text and restored
the field and caret with Undo. Teardown restored the APKs and settings and
removed the temporary fixtures.
The baseline debug APK SHA-256 was
`48d43a9877168450697e9639f92cedf1b6b8d0e1906126ba6d88c515e9a67a3c`.
The updated debug APK SHA-256 was
`34efe840e0cce9fa80540f95b1b8199a43e2a725bc906d5e52e8bee4d84e2019`.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedOrukeetPreview true -e routedOrukeetCleanup true -e routedPcmReplay true -e routedEarlyOriginal true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Process CPU after an Orukeet preview

On the USB-powered Huawei YAL-L21 with no default network, the in-app
benchmark compared the final recognition paths in the same process.
Both paths used the same pinned Czech PCM, verified model files, and a
new Orukeet recognizer that had decoded the same provisional phrase.
Timing started after that phrase and covered final routing, decoding,
and native closure. The reopen path closed the preview recognizer,
detected the language with VoxLingua, and opened Orukeet again. The
reuse path checked the same audio with VoxLingua while keeping Orukeet.

| Path | Elapsed time, median (range) | Process CPU time, median (range) |
| --- | ---: | ---: |
| Close and reopen | 4.142 s (4.069 to 4.178) | 5.384 s (5.250 to 5.444) |
| Keep Orukeet open | 1.417 s (1.385 to 1.450) | 2.628 s (2.562 to 2.669) |

One warm-up pair was excluded. Four measured pairs alternated the order
of the two paths. All ten results picked Czech and returned the same
transcript, with one word edit in 11. The run passed in 61.292 seconds
on APK SHA-256
`a1347656d551cf28e7137b153d57a95cb0ad5bd348fcfe0e8995f02cee13eff7`.
Independent source review confirmed that both paths use the same final
audio and timing boundaries. These times cover native finalization
when sufficient memory was available. Microphone collection, the
memory check, editor updates, and battery discharge are outside the
measurement.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetReuseCpu true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#comparesProcessCpuWhenKeepingOrukeetForTheFinalRoute' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S' | Select-String '^routed_stop_cpu '
```

#### Reusing VoxLingua for two final windows with Orukeet open

When Orukeet is already open at Stop and routing checks the beginning and
ending of the recording, those checks now share one VoxLingua session.
The scope closes before decoding or switching recognizers. It opens lazily,
so a matching prepared window still needs no inference.

On Huawei YAL-L21, both test modes used an already open Orukeet and the
same PCM samples, verified files and final routing rules. Both fixtures
opened with English. The Czech ending kept Orukeet and decoded the
recording. The English ending selected Zipformer. Its subsequent decode
was verified separately and excluded from the timing. The first pair
per fixture was a warm-up. Four measured pairs alternated order.

| Ending | Median elapsed, two opens / shared session | Median process CPU, two opens / shared session | Median paired elapsed saving |
| --- | ---: | ---: | ---: |
| Czech | 1,984 / 1,819 ms | 3,595 / 3,443 ms | 161 ms |
| English | 714 / 561 ms | 1,043 / 889 ms | 151 ms |

Across all five pairs per fixture, the language score arrays, routing
decisions and results matched exactly. The test counted two opens versus
one, with matched closes in both modes. It also checked that no detector
remained open at Orukeet decode. The Czech fixture had two word edits.
Zipformer's English result matched the reference. The phone had no
default network and was on USB power. This measures the native final
path, outside microphone capture, editor writes and battery discharge.

The debug APK SHA-256 was
`09c1f8d01fb4d3795d14cea409728cdf97e42844c29160ff8a68a9aeb424e547`
and the test APK SHA-256 was
`318a50f45083c48fda219ece6530b41a2e16157470c3d3f42da569f8d91ed8eb`.
Stage the pinned `parakeet-en.wav` and `context-cleanup/cs-weekday.wav` in
the app's files directory.

On the same build, a separate dashboard test changed the saved models and
routes and recreated the activity. It played two pinned clips through the
Huawei's built-in speaker and recorded them with its physical microphone.
The manually selected models were Orukeet for Czech (1 edit in 11 words)
and Zipformer for English (0 in 17). With VoxLingua routing enabled,
three subsequent recordings selected Parakeet TDT v3, Zipformer and
Parakeet TDT v3 for Czech, English and Czech. All 39 routed words matched.
That check exercised the saved settings and native recognition. It did
not drive the floating editor controls.

```powershell
adb -s DEVICE shell am instrument -w -e finalOpeningRecovery true -e finalOpeningWithOrukeet true -e finalOpeningCompareReuse true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#checksTheEndingAfterRecoveringTheOpeningRoute' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S' | Select-String '^orukeet_vox_reuse '
adb -s DEVICE shell am instrument -w -e savedRoutingCheck true -e savedRoutingMicrophone true -e savedCzechRouteModel parakeet-tdt-v3-int8 -e class 'cz.localvoice.app.DashboardInstrumentedTest#savedModelSelectionsAndLanguageRoutesDriveNativeDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Unmatched language through the floating microphone

With only English assigned to Zipformer and automatic fallback off, the
Huawei recorded the pinned Czech clip through its speaker and microphone.
Android delivered Selia Speak's localized message naming Czech. The
focused editor kept its original text and caret, and the microphone
returned to Ready. The following English recording showed a live preview,
matched all 17 reference words after Stop, and could be undone. Both
settings files matched their initial hashes after the test.

The opt-in test passed twice on Huawei YAL-L21 with USB power and no default
network. The second run captured the Czech label in the Android notification
event and measured 0.562 s from Stop to the English insertion. This was the
debug APK with SHA-256
`c523cad18036708f4aaee43e3fc265ff1854507c7e2aeb47b679f8d6c29ebe0f`.
Use the same fixtures, microphone permission, disclosure, media volume, and
service setup as above. The negative case needs Moonshine Tiny English,
Zipformer, and VoxLingua installed.

```powershell
adb -s DEVICE shell am instrument -w -e unmatchedOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#explainsAnUnmatchedRouteAndKeepsTheEditorReady' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Confirming a one-time local retry

With only English assigned to Zipformer and automatic fallback off, the
baseline on Huawei rejected the pinned Czech recording even with the
separately selected automatic Orukeet model installed. The editor kept
its text and caret. The following English recording used Zipformer,
matched all 17 reference words and passed Undo.

The candidate offers **Transcribe this recording** with the installed
automatic model. It uses the captured speech and validates the editor
and configuration before and after the retry. The choice applies to
that recording. An unavailable assigned model keeps its own error.

The offline Huawei acoustic run accepted the retry with Orukeet automatic.
The Czech transcript kept its first and last words and had two edits in
11 words. Declining preserved the editor and caret. Undo after accepting
restored both, and the same setting routed the next English recording to
Zipformer with zero edits. A separate acoustic repeat reached Orukeet and
inserted text but had 11 word edits. That run failed the word assertion.
Both runs used USB power and speaker playback at media volume 10/15.

With the same pinned audio replayed at the recorder boundary, accepting
the retry produced one Czech word edit. On this run the offer appeared
1.021 s after Stop and the editor showed the insertion and Undo 9.941 s
after the choice. Cancel left the editor intact. Moving the caret during
the offer dismissed it and preserved the new caret location and the
original text. Both actions left the language configuration intact. With
no automatic model selected, the Czech replay still showed the route error
and preserved the editor. English used Zipformer and passed Undo in both runs.

Stage the same pinned Czech and English fixtures and install Orukeet
alongside the models above. The test temporarily selects it as a separate
automatic model and leaves automatic fallback off.

```powershell
adb -s DEVICE shell am instrument -w -e unmatchedOverlay true -e unmatchedOverlayRecovery candidate -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#explainsAnUnmatchedRouteAndKeepsTheEditorReady' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `routedPcmReplay` to play the fixtures through the phone speaker into
its microphone. Use `unmatchedOverlayRecovery baseline` with the original
app and updated instrumentation to check the rejection with the model
installed. Set neither recovery mode to check rejection without a selected
automatic model.

#### Live Orukeet fallback after unmatched routing checks

On the Huawei YAL-L21 with USB power and no default network, the same paced
Czech PCM entered the floating microphone path in Preview 20 and the
candidate. Only English was assigned, to Zipformer. The separate automatic
Orukeet fallback was enabled. VoxLingua returned `cs` for the opening window
and `sk` for the retry. Neither language had a route. The candidate then
opened Orukeet and wrote into the focused editor while Stop was visible.

| Build | Start to first Czech preview | Start to Stop | Stop to editor commit | Czech edits |
| --- | ---: | ---: | ---: | ---: |
| Preview 20 | No preview | 11.886 s | 5.134 s | 1/11 |
| Candidate | 12.634 s | 12.653 s | 1.761 s | 1/11 |

The final normalized Czech text had the same SHA-256 in both runs
(`68dc3a34c6600e6d8330f827b495ebddb1f624c9599d61a913b7493658dfdcc0`).
Final detection returned `cs` and automatic Orukeet committed the text.
Undo restored the text and caret. A separate candidate recording showed the
preview after 13.281 s, and Cancel restored the editor in 0.409 s. The
English control showed live text, selected its configured Zipformer route
at Stop, and matched all 17 reference words on both builds.

With fallback disabled, the candidate preserved the editor and caret when
recognition reported an unassigned Czech route. The next English recording
showed live text, matched all 17 words, and passed Undo in the same test.
That control used the phone's speaker and microphone.

With fallback enabled, one speaker-to-microphone run opened automatic
Orukeet but timed out waiting for the expected preview words on its first
recording. That run did not reach Stop. A second run with the same app APK
showed Czech text at 13.587 s and 12.884 s. Cancel restored the editor after
the first recording. The second committed in 1.866 s after Stop with one
word edit in 11, and Undo restored the text and caret. The English control
again matched 17 of 17 words on Zipformer.

The candidate test waited for matching text before Stop, accounting for the
longer recording. These timings describe one fixture and device. The paired
comparison replaced captured frames with pinned PCM, and does not measure
the delay for spontaneous speech or battery discharge. Baseline debug APK
SHA-256 was `a8751eb9da75cd001b6c69462d01c83e2272ce13340fc26afec847008bf0e5d2`.
Candidate debug APK SHA-256 was
`88153a5ddaf75cee439fc1c1972984990d780cb72190daa322df864473265596`.

Use the same installed models, public WAV fixtures, and overlay setup as the
separate fallback test. Use `baseline` with the Preview 20 app APK and the
same instrumentation APK to verify the absence of the Czech preview.
Omit `routedPcmReplay` to capture the fixture through the microphone.

```powershell
adb -s DEVICE shell am instrument -w -e unmatchedOverlayFallback true -e handoffDetector voxlingua107-ecapa-int8-lid -e unmatchedFallbackPreview candidate -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#recoversAnUnmatchedRouteWithTheSeparateFallback' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Live fallback when every assigned model waits for Stop

The Huawei YAL-L21 assigned English to the batch Parakeet TDT v2 model
and used VoxLingua with a separate Orukeet fallback for unassigned languages.
The first Czech recording used the pinned fixture as paced PCM. On the
`67cdae6` debug build, Stop was visible but the editor never showed the
expected fallback preview. The corresponding JVM readiness check also
failed before the fix.

The dashboard and microphone now include an installed Orukeet fallback
when determining live preview availability with VoxLingua. The new
readiness test covers a missing fallback or detector, disabled fallback,
a Whisper detector and a fallback that only transcribes after Stop.

On the candidate, the opening and retry detected Czech and Slovak.
Neither language had an assignment. The editor showed the Orukeet draft
while Stop was visible. Cancel restored the original editor and caret.
On the second Czech recording, Stop committed the automatic Orukeet result
with one edit in 11 words. The English control kept the editor unchanged
while recording and committed all 17 words through its assigned Parakeet.
Undo restored the text and caret after both insertions.

Speaker-to-microphone playback also passed on the candidate. Android
audio policy showed an active `VOICE_RECOGNITION` recording through the
built-in microphone. The Czech Orukeet draft appeared 13.010 s after Start
and committed 1.762 s after Stop, with the same one-word edit. The English
Parakeet control again matched every word. Cancel and Undo restored the
editor. The first acoustic attempt had stopped at setup because Android
left the accessibility service in Binding. Reinstalling the same debug
APK cleared that state before the test above.

The baseline debug APK SHA-256 was
`15e6b8d3f39e6e5ba8b0e1aee72843cb917955fe8979a6f514ed022fde6cdfde`.
The candidate was
`32407786fcd0996c6c3b63bc5d1617fcdac91edbc4a781444d1e7c7e09642604`.
Both used test APK
`fb5681009dbd44b24e1bf474747c54311d1c42c13733a5bfef4a192f9140cc1c`.
The phone was on USB and had no default network.

Add `-e fallbackAfterBatchRoute true` to the fallback preview command
above. Install Parakeet TDT v2 in addition to Orukeet and VoxLingua.

#### Verifying fallback files during the longer preview window

When the first unassigned language is supported by the enabled Orukeet
fallback, the service can verify its files while collecting the longer
VoxLingua window. The retry still chooses the preview route before any
speech recognizer opens. Stop checks the final recording independently.

The paired Huawei YAL-L21 test above ran with the same paced PCM, the same
instrumentation APK, USB power, and no default network. Each run started
a fresh process. The order was baseline, candidate, candidate, baseline.
The baseline had the Preview 21 behavior with the same timing diagnostics.
The first Czech take exercised Cancel with cold file verification. The
second exercised Stop and Undo with verification already cached.

| Measurement | Baseline, two runs | Candidate, two runs |
| --- | ---: | ---: |
| Start to first Czech preview, cold verification | 13.164 s, 13.437 s | 12.596 s, 12.633 s |
| File verification after the six-second retry, cold | 571 ms, 720 ms | 0 ms, 0 ms |
| Process CPU to first Czech preview, cold | 7.195 s, 7.277 s | 7.379 s, 7.401 s |
| Start to Czech preview, cached verification | 12.616 s, 12.602 s | 12.540 s, 12.642 s |
| Stop to Czech editor commit, cached verification | 1.738 s, 1.651 s | 1.785 s, 1.715 s |

Early verification took 803 and 812 ms and completed before both longer
checks. Opening Orukeet after the retry still took 2.76 to 2.85 s across
the four cold runs. All four runs passed. They committed the same normalized
Czech transcript hash as above, with one edit in 11 words. The English
control stayed on Zipformer and matched all 17 reference words. Cancel and
Undo restored the original editor and caret. The process CPU readings
include app and test activity. They do not measure unplugged discharge.

Baseline debug APK SHA-256 was
`3261ebb4c199657a95897a1e8623a0bdaf2965d4c5baee113d396f8175ad49cf`.
Candidate debug APK SHA-256 was
`190319ebd8719c6115543bd702af30440319700b48f54bdee46b066c00386caf`.
The shared instrumentation APK SHA-256 was
`0bc6bfb855450115c69add22b266f67025373ba6c3b23e77d316cfdb26bdf10f`.

The same candidate and test APKs later passed the speaker-to-microphone
test on the offline Huawei. The Czech previews arrived at 12.853 s and
12.831 s. Cancel restored the editor after the first recording. Stop to
commit took 1.923 s on the second recording, with one edit in 11 words
at the last word. Undo restored the text and caret. The following English
recording selected Zipformer and matched all 17 words. The phone was on USB
power. The test declined the optional Play Protect upload of the test APK
and verified restoration of both installed APKs and device settings.

#### Opening the fallback before the longer preview check

A debug pilot opened Orukeet after the first unmatched VoxLingua result,
while microphone capture continued. It closed the first detector to release
the native slot and ran the longer language check with Orukeet already open.
The longer check and Stop kept authority over the preview and final routes.
The comparison used one paced replay per mode on the offline Huawei YAL-L21
on USB power, with the same app and test APKs in both modes.

| Measurement | Preview 22 behavior | Pilot |
| --- | ---: | ---: |
| First Czech preview in a fresh process | 12.582 s | 10.606 s |
| Czech preview on the next recording | 12.615 s | 9.970 s |
| Process CPU to first Czech preview in a fresh process | 7.470 s | 7.048 s |
| Stop to Czech editor commit | 1.674 s | 1.834 s |

Both runs passed Cancel and Undo, committed the same normalized Czech
transcript with one edit in 11 words, and kept all 17 English words on
the Zipformer route. A separate pair stopped on the same first five seconds
of the Czech fixture. The test requested Stop 36 ms after native opening
began and 2.793 s before it returned. The pilot reused the open engine to
check final language and insert the result in 3.747 s after Stop. The
control took 3.876 s. Both restored the editor and caret with Undo.

A third pair added Whisper Base as the configured Slovak route. The longer
window returned `sk` in both modes. Whisper Base waits for Stop, so the
pilot closed its unused Orukeet instance. The final window returned `cs`
and the app opened Orukeet again for automatic Czech recognition. Both modes
committed the same normalized text. Process CPU through editor restoration
rose from 8.788 s to 11.521 s. Stop to commit took 4.708 s and 4.677 s.
That extra native opening makes general preopening unsuitable for mixed
routes. The pilot was removed after measurement. Its debug app APK SHA-256
was `d77e7ea2664ecd6c407d673447ba547b4f8eca456441bdf6202bf4e960b50104`.

For production regression checks, add `-e shortFallbackStop true` to the
paced replay command above to check Stop after fallback file verification
and before the full retry window. Run separately with
`-e fallbackCompetingRoute true` and Whisper Base ASR installed to check
the configured Slovak batch route during the preview retry and a fresh
final route after Stop. The controls assert the original editor before Stop,
the expected insertion, and Undo. Both passed against the Preview 22 debug
APK on Huawei. CPU time does not measure battery use.

#### Early opening when every route uses Orukeet

When Orukeet is the only configured recognizer, the VoxLingua retry can
collect more speech while Orukeet opens. This requires an enabled Orukeet
fallback, an unmatched first label that Orukeet supports, cleanup off and
enough available memory. The retry still chooses the live route. Stop checks
the final capture and can reuse the open recognizer.

One paired paced replay on the offline Huawei YAL-L21 compared Preview 22
and the new path. Both used English assigned to Orukeet and automatic
Orukeet fallback for unassigned languages. Both went through the floating
microphone controls and the same test editor. Power was connected over USB.

| Measurement | Preview 22 | Early opening |
| --- | ---: | ---: |
| Stop to commit on the five-second Czech input | 3.985 s | 3.710 s |
| First Czech preview on the next recording, followed by Cancel | 12.571 s | 10.053 s |
| Czech preview on the full recording, followed by Stop | 12.541 s | 10.025 s |
| Process CPU to the full Czech preview | 6.296 s | 6.256 s |
| Stop to full Czech commit | 1.728 s | 1.803 s |
| Process CPU from Start through Undo on the full Czech recording | 9.327 s | 9.524 s |

The short test requested Stop 117 ms after Orukeet began opening. The final
VoxLingua check ran with Orukeet open. The two full Czech runs committed the
same normalized transcript with one word edit in 11. Both routed English to
Orukeet with zero edits in 17 words. Cancel and Undo restored the text and caret.

The competing-route replay with Slovak assigned to Whisper Base and English
to Zipformer did not open Orukeet early. The retry picked the assigned Slovak
route. The final window picked Czech and the fallback committed the same
normalized Czech result. The following English dictation selected Zipformer
and Undo restored the test editor.

Use the paced fallback replay above with `-e soleOrukeetFallback candidate`
and `-e shortFallbackStop true`. Use `-e soleOrukeetFallback baseline` with
Preview 22 and the same test APK. The baseline debug APK SHA-256 was
`190319ebd8719c6115543bd702af30440319700b48f54bdee46b066c00386caf`, the
candidate was `e65f6dd7b5ba0e0645cbd81f6be7c237da586007692a8a24a1bc2bd7c102c5ce`,
and the shared test APK was
`deb2d4add3e98ce16ceada2c02e1d89b49f64e04ba1d1afbd1a40be652c3021a`.

The final debug build repeated the same replay successfully. It showed the
two Czech previews after 10.140 s and 10.017 s. The short and full Stop times
were 3.605 s and 1.726 s. The normalized full Czech transcript hash matched
the first pair. The final debug APK SHA-256 was
`6c5a3762eafe37175aadd77d045823d3fe700801726a3128c857cd2d1fae9ccb`.

The built-in speaker and microphone gave inconsistent Czech captures at
media volume 10 of 15. In the first candidate capture, both windows returned
`cs`. Early opening ran, matching preview text appeared after 10.950 s and
Cancel restored the editor in 0.361 s. The next capture returned `la` and
`mi` and did not open early. Its preview failed the two-anchor assertion.
Preview 22 also missed the Czech preview assertion, with `cy`
and `en` for the two windows. Both suites stopped at the preview assertion
before testing the full sequence. These runs establish a microphone preview
and Cancel on the candidate and leave the acoustic latency comparison open.

#### Busy language detector through the floating microphone

The Huawei YAL-L21 played the pinned English sample through its speaker
and recorded it with the floating microphone. The test held a repository
lease on VoxLingua to make verification unavailable. For each of the two
busy recordings, it observed the preview failure in the service process
before touching Stop and confirmed that the editor and caret were still
in their original state.

Releasing the lease before Stop let final recognition select Zipformer
and insert all 17 normalized reference words. Undo restored the original
text and selection. Keeping the lease through Stop produced the localized
detector error, preserved the editor and returned the microphone to Ready.
The next recording showed a live preview and inserted all 17 words.
The test passed over USB without a default network. Both preference files
matched their original hashes.

The updated shared-read build holds a real VoxLingua engine to occupy the
process speech slot. Releasing it before Stop again yielded all 17 words.
Keeping it open through Stop produced the detector error and kept the editor
intact. The next recording inserted all 17 words with live preview available.
The Czech and English routing check ran afterward in the same process.
Both English transcripts matched all 17 reference words and the Czech recording
had one word edit in 11. The harness waits for the previous editor window to
close before the next test opens one.

Use the same setup as the unmatched-language test. Stage the pinned
`files/parakeet-en.wav` fixture and enable the service after the
`routed_overlay stage=waiting_for_service` log entry.

```powershell
adb -s DEVICE shell am instrument -w -e busyRoutedDetector true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#aBusyDetectorLeavesTheRecordingRunningUntilStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Alternative language detection on Huawei

The same 24 FLEURS test clips and 33 held-out clips used the production
speech gate and a final window capped at ten seconds. The optional
`lidExportWindows` flag exported the exact float samples given to Whisper
Base. A separate Android instrumentation APK replayed those windows through
the INT8 [VoxLingua107 ECAPA export](https://huggingface.co/krut42/voice-lid-ecapa-voxlingua107/tree/f050aac33e6908a2da7a74f6dde9790b79b69673)
with ONNX Runtime Android 1.27.0 and two CPU threads. The 26,602,386-byte
graph matched the pinned SHA-256. The same two configured route labels were
used for both detectors.

| Detector | Czech, first set / holdout | English | Unconfigured clips refused | Median inference | Median process CPU |
| --- | ---: | ---: | ---: | ---: | ---: |
| Whisper Base | 9/12 / 10/12 | 24/24 | 9/9 | 655 ms | 1,214 ms |
| VoxLingua107 INT8 | 11/12 / 11/12 | 24/24 | 9/9 | 271 ms | 533 ms |

VoxLingua107 identified all six Slovak clips correctly. It labeled the
Spanish control as Galician, which still had no configured route. It missed
two Czech clips. This covers loaded detector inference on the same samples
over USB. Native loading, live prefix results, actual microphone routing and
battery discharge require separate measurements.

The isolated APK ran with the official ONNX Runtime library and its matching
Java bridge. A separate packaging attempt using Selia's bundled sherpa
library and the 1.23.2 Java bridge failed to resolve `OrtGetApiBase`.
On arm64 the library exports the symbol at `VERS_1.27.1` and that bridge
requires `VERS_1.23.2`.

#### VoxLingua with Selia's bundled ONNX Runtime

A standalone Android C probe compiled against the official 1.27.0 C API
header and linked against the runtime in Selia's debug APK. Both arm64 and
x86_64 builds require `OrtGetApiBase@VERS_1.27.1`. On the Huawei YAL-L21 the
arm64 probe loaded the runtime from the installed app's native library
directory. Its SHA-256 matched the APK copy, and the runtime reported 1.27.1
and accepted C API version 27. The probe used one model session with two CPU
threads and no active network. The C probe and model were staged separately
from the app. No second runtime was needed on the phone.
[Official Android 1.27.0 package](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/)

The probe ran each 16 kHz float32 input three times. All labels and scores
repeated exactly. Setup and session creation took 267 to 268 ms in two
process runs. The model and labels matched the pinned export hashes.

| Input | Detected language | Czech / Slovak log probability | Inference in the second run |
| --- | --- | ---: | ---: |
| Czech fixture, normal trim from 2.14 s, 6.08 s long | Slovak | −0.781 / −0.613 | 177 to 204 ms |
| Same fixture, first 10 s | Czech | −0.641 / −0.756 | 298 to 336 ms |
| Same fixture, 800 ms of original audio added on both sides of the normal trim | Czech | −0.552 / −0.860 | 233 to 239 ms |
| Same fixture, first 3 s from the normal trim | Czech | −0.607 / −2.037 | 85 to 87 ms |
| Czech development clip `10168382795836113523.wav`, whole 9.12 s | Czech | −0.040 / −4.605 | 272 to 281 ms |
| Pinned English fixture, whole 3.85 s | English | −32.335 / −25.190 | 110 to 115 ms |

The first four rows vary context around one public recording. They do not
measure whether changing the window would help Czech speakers generally or
preserve refusal of unconfigured languages. A paired follow-up selected 12
Czech and 12 Slovak male recordings from the pinned FLEURS development splits.
It took the first distinct sentence IDs in filename SHA-256 order after
filtering to 4–14 seconds. Both audio archives matched the pinned hashes.
The compiled app `SpeechGate` produced the original final windows. The
comparison added up to 800 ms of original audio on each side within the same
10-second cap, or kept just the first three seconds of the original window.

| Digital inputs | Window | Czech recognized | Slovak recognized | Slovak assigned to a Czech or English route |
| --- | --- | ---: | ---: | ---: |
| Original level | Final gate | 11/12 | 5/5 | 0/5 |
| Original level | Final gate with context | 12/12 | 5/5 | 0/5 |
| Original level | First 3 s of gate | 10/12 | 4/5 | 0/5 |
| Peak normalized to 0.25 | Final gate | 11/12 | 12/12 | 0/12 |
| Peak normalized to 0.25 | Final gate with context | 12/12 | 12/12 | 0/12 |
| Peak normalized to 0.25 | First 3 s of gate | 10/12 | 11/12 | 0/12 |

At original level the production gate rejected seven Slovak recordings before
classification. Peak normalization passed all 24 clips, then applied the same
window choices. The Czech median inference time increased from 257 to 297 ms
at original level with the longer window. These are separate digital
measurements of one detector, and the normalized measurements use the same
speakers as the original-level measurements.

A separate debug instrumentation APK also ran inside the installed Selia
process on the Huawei. The APK contained its C JNI shim and no ONNX Runtime
binary. In one process Zipformer transcribed the pinned English fixture
before the shim opened VoxLingua. In another process VoxLingua ran first,
Zipformer produced the same expected transcript, and VoxLingua opened a
fresh session afterward. Both orders returned Czech for the padded Czech
fixture and English for the English fixture. The shim counted one loaded
ONNX Runtime instance, version 1.27.1. Android reported no active network
before and after the two tests. All arm64 shim ELF load segments had 16 KiB
alignment. This does not exercise shipping this shim in Selia's APK.

Opus's source review noted that a correct first-three-second label can be
replaced by an incorrect final label with the unpadded test window. Only
the link step ran for x86_64, and the phone stayed on USB.

#### VoxLingua in the Android model catalog

VoxLingua107 INT8 is an optional detector under **Advanced settings**. The
model repository downloads and verifies the ONNX graph and ordered labels.
The Android build links the small JNI bridge to the exact ONNX Runtime that
sherpa-onnx already ships. The debug APK and release bundle contain one ORT
library per ABI. The debug shims are 7,976 bytes on arm64 and 8,216 bytes on
x86_64 before ZIP compression. Both require `OrtGetApiBase@VERS_1.27.1`
and have 16 KiB ELF load alignment. Both builds include the ONNX Runtime
MIT notice. [Android 16 KiB alignment guidance](https://developer.android.com/guide/practices/page-sizes)

For VoxLingua, final routing can add up to 800 ms of original audio on each
side while preserving the 10-second cap. The cap also lets a prepared
10-second route reuse the same final window. The speech recognizer still
receives the normal speech-gated audio. A final window shorter than one
second receives no extra context and returns no label, so the configured
automatic fallback can apply. A live preview gets another language check
only when at least one second of unpadded context was added. A regression
case keeps the live result when only the added context would cross that threshold.

On Huawei, the instrumented case downloaded the catalog pack, exercised
a native open failure, accepted the one-second input boundary, rejected
input above ten seconds, and routed Czech and English to Orukeet and
Zipformer. The case passed again without a default network. After the
detector closed, both speech recognizers opened and transcribed normally.

```powershell
adb -s DEVICE shell am instrument -w -e voxLinguaCheck true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#voxLinguaRoutesCzechAndEnglishAndReleasesTheNativeSlot' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Use the pinned Czech and English WAV fixtures and installed Orukeet and
Zipformer models. Add `-e downloadMissingModels true` for the initial model
install over the network. The dashboard routing test accepts
`-e savedRoutingDetector voxlingua107-ecapa-int8-lid` to select VoxLingua.

On the same build and without a network, the dashboard persisted the chosen
detector and Czech and English routes. Both the VoxLingua and Whisper Base
cases routed Czech, English, Czech to Orukeet, Zipformer, Orukeet and produced
one, zero, and one word edits. The saved preference file hash matched before
and after the tests. Each detector ran one sequence with the pinned WAV
samples. Elapsed time from the start of final recognition, including model
verification, initialization, and transcription, was 4.33 to 4.42 s for
Czech and 2.31 s for English with VoxLingua. Whisper Base took 5.66 to 5.81 s
for Czech and 3.67 s for English. These are individual timings on USB power.

The detector workload replay used the same English prefix and final PCM
for both models with the network disconnected. In the two runs per model
that kept the model verification lease across both detections, VoxLingua
used 1.06 s of process CPU and 0.67 s elapsed. Whisper Base used 3.95 to
3.99 s of process CPU and 2.83 s elapsed. These times include verification,
two detector opens and both inferences. They measure process work on USB
power. They do not establish battery discharge or savings during live speech.

With `-e savedRoutingMicrophone true`, the dashboard replay recorded the
public fixtures through the Huawei speaker and microphone at media volume
10 of 15. Both runs routed Czech, English, Czech to Orukeet, Zipformer,
Orukeet. The first run had one, zero, and one word edits. The run after
the final-preview guard change had zero, zero, and two word edits, and
took 4.79 to 4.82 s for Czech and 2.49 s for English from entry into final
recognition. Android reported no default network and both runs restored
the original settings. The replay exercises recording and final routing,
with the floating service disabled. It does not exercise a person's voice,
editor insertion, or battery discharge. x86_64 has build and ELF evidence only.

#### Floating microphone routing and placement

On the Huawei YAL-L21 (Android 10), the real accessibility service ran
against two native editor fields with Gboard and no default network.
The phone played the pinned English and Czech fixtures through its speaker
at media volume 10 of 15, with 10 and 14 dB of gain respectively. Text cleanup
was off. The timings below start at the Stop tap and end when Undo is
available after insertion.

| Configuration | Language | Text before Stop | Word edits | Stop to commit |
| --- | --- | --- | ---: | ---: |
| VoxLingua → Zipformer | English | Yes | 0 | 1.24 s |
| VoxLingua → Orukeet | Czech | No | 1 | 4.77 s |
| Nemotron, automatic | English | Yes | 0 | 1.87 s |
| Nemotron, automatic | Czech | Yes | 3 | 1.04 s |

Each case preserved the surrounding text and second field. Undo restored the
original text and caret. At lower playback gain, the routed tests sometimes
returned no usable language or no speech, preserving the field. At the higher
gain no case appended a spurious `/stop` fragment. These are individual
acoustic replays on USB power. They do not measure battery discharge, a
person's voice, or word error rate across a corpus.

Dragging the compact button in a real editor saved distinct portrait and
landscape locations. Rotating back and forth restored both. Android reported
a touch target of 144 physical pixels at a density of 3.0, or 48 dp.

**Appearance → Place and resize microphone** opened Gboard automatically on
the same Huawei in both orientations. Android reported the Selia placement
field as the input target. In portrait the actual button could be dragged
over Gboard's microphone control. Pulling the real resize handle changed
its size from 70% to 115%. After moving the landscape button and returning
to portrait, the portrait placement was restored. Android's audio log
reported no new Selia recording during the tap, drag or resize.
With rotation locked to portrait, closing the final landscape screen
using **Done** restored the original rotation and hid Gboard.
On a later build, the physical Huawei opened placement at `ROTATION_270`,
switched to `ROTATION_0` with the system keyboard visible, then returned
to `ROTATION_270` after **Done**. The test restored the phone's original
system rotation settings. Android lets device manufacturers swap the
default quarter-turn mapping.
[Android display rotation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/wm/DisplayRotation.java#403)

`DashboardInstrumentedTest#placementKeepsItsEditingOrientationAndReturnsToTheEntryRotationAfterRecreation`
recreates the activity while the system keyboard is open. The opt-in run takes
`-e placementRecreation true` and `-e placementEntryRotation 0` (portrait) or
`3` (reverse landscape) on Huawei YAL-L21. Before the fix, one run lost the
editing rotation and the other failed to restore the entry rotation. The fixed
debug APK (SHA-256 `2cd0566a99df7ade76f00e362b6bf3f4d4d0c47a8f719193e2792f52a053d659`)
passed both directions, `0 → 1 → 1 → 0` and `3 → 0 → 0 → 3`. The keyboard
reopened after recreation and closed on **Done**. The activity restored its
previous orientation policy and soft input mode. Both runs restored the phone's
rotation settings and left the app preference files byte-identical.

#### Focus lookup during live dictation

In two diagnostic builds, one before and one after the focus change, the
Huawei replayed the same 5.35 s English speaker fixture into the in-app
practice field. Both runs used Zipformer, Gboard, media volume 10 of 15, and
no default network. The previous lookup examined Gboard before the editor.
One keyboard lookup took 1,987 ms, including the root and focus queries.
Choreographer reported skips of 121, 92, and 35 frames during that replay.
With lookups restricted to the input-focused editor window, the maximum
of 52 measured queries was 17 ms and Choreographer issued no skip warning
in the same replay. The last pre-Stop capture showed the full transcript,
compared with the first word in the previous run.

The debug APK without timing logs also put a live preview and final text
at the caret in a separate Android app with two native text fields. Undo
restored the first field and its caret, and the second field was unchanged.
The Robolectric regression fails on the previous implementation because the
microphone stays visible over an editable window after a noneditable dialog
takes input focus. The comparison is a single replay per diagnostic build.
It does not measure frame time distributions or battery discharge.

#### Contextual text cleanup on Huawei

The opt-in Qwen3 1.7B test supplies text directly to the production cleanup
engine. The prior model instructions returned a single word from the
reported Czech sentence and dropped words in two control sentences. The
updated instructions kept those sentences complete, repaired `na úterí`
to `na úterý`, corrected `in the mourning` to `in the morning` in context,
and preserved the intentional literal `/stop`. The final prompt passed six
of seven contextual cases. The strict Czech case still failed because
`napalované` remained where the reference expects `naplánováno` or
`naplánované`. The separate native correction test passed all seven checks,
including replacing the utterance with `OK` and retaining only the requested
words in Czech and English literal dictation.

The runs used USB power. The revised 1.7B run took 27.8 s on the first
case including model initialization and about 13 to 16 s on the measured
warm cases. One snapshot during the 1.7B prompt trials showed 3.1 GiB of
process PSS and Android reported critical memory pressure. A separate
snapshot during the correction regression reported 3.1 GiB total, including
2.9 GiB attributed to graphics. These are text-only measurements on the
Huawei. They do not establish live contextual cleanup latency or battery use.

A follow-up on the same Huawei replayed all seven contextual cases in
Qwen3 1.7B with the same decoding settings. The original still passed six.
Changing both the instructions and the Czech example repaired the verb but
left `na úterí` and changed the valid CD sentence to `Archivní CD bylo
naplavené v dílně`. Changing only the instructions reproduced the original
miss. Changing only the example repaired the verb, preserved the CD
sentence and generated the invalid form `na úterci`. The original
instructions and APK were restored after the comparison.

The later build at APK SHA-256
`1467f959313f45a694ee416b2f80def69ac2da7281af4c3f02980abf754f994b`
ran each of `cs_weekday` and `cs_literal_command` in a separate process
with no default network. Qwen3 1.7B reproduced the verb miss in 43.43 s
including model initialization, and returned `/stop` exactly when
dictated as literal text. These checks supplied text directly to cleanup.

On a fresh offline Huawei run, Qwen3 1.7B with the original examples again
passed six of seven cases. The first case took 27.91 s including model
initialization. Later cases took 12.61 to 15.63 s. Two single-inference
examples were tested separately on the first case. An electricity-meter
example produced `napalované na úterí`. An example contrasting legitimate
DVD burning with scheduled vaccination produced `napalované na úterci`.
Both lost the original weekday correction, so the original app APK was
restored.

The extended cases found the same verb error with the language hint
omitted and with `na úterý` already correct in the input. The engine also
left `vodu z plamene` where the surrounding sentence describes a spring.
It preserved the legitimate candle flame, an exact date and amount, and
an ambiguous binoculars sentence. These checks use supplied text. They
do not establish microphone-to-editor behavior or battery discharge.

Qwen3 0.6B ran the same cases with the original instructions and passed
three. It left the original verb and the English homophone unchanged,
replaced the meeting with a training session in the automatic-language
case, and removed the slash from literal `/stop`. This comparison used
text inputs on USB power.

A test-only second pass used a fresh conversation on the same loaded
Qwen3 1.7B GPU engine and could propose one replacement for an unchanged
word. On the offline, USB-powered Huawei, the first pass satisfied three
of the six extended checks. The recheck satisfied one of six. It left all
three required repairs unresolved, kept the date and `847 Kč` intact, and
changed `plamene` to `plamenné` in the valid candle sentence and `souseda`
to `soused` in the ambiguous sentence. It added 5.52 to 7.94 s per case
after the first pass. An exact literal `/stop` control skipped the recheck
and passed. The app continues to use a single cleanup pass.

An opt-in single-pass span experiment asked Qwen3 1.7B to return one exact
replacement span, keep the input, or extract the requested literal quote.
The evaluator rejected nonunique source text and changes to digit groups.
On the offline Huawei, the shorter prompt passed 4 of 15 text cases.
It passed 3 of the 13 cases also used in the recorded production run
(9 of 13). It preserved the reported dialogue and valid CD sentence, but
left the introductory words before literal `/stop` and failed all three
variants of the Czech scheduling repair. After 14.057 s of initialization,
individual cases took 9.134–13.563 s. The experiment is confined to tests.

Use `-e contextualIndependent true` to select six cases covering a spring
and a flame, a date and amount, ambiguous text, reported dialogue, and a
spoken-word repair next to a time. This mode checks that the selected inputs
are absent from the instructions and examples loaded for the run. Use the
same flag for the baseline and the candidate. Combine it with
`-e contextualAll true` to check the full suite against the loaded prompt.

The pinned Gemma 4 E2B export ran the same span experiment on the offline
Huawei GPU. Six of the 13 shared cases and seven of all 15 passed. The earlier
full-passage Gemma run passed 11 of the 13 shared cases. The span experiment
kept both exact literals and the date and amount. It missed the intended
verb in all three scheduling cases and changed the ambiguous sentence.
Initialization took 55.346 s. The 15 edits took 4.840–10.328 s each, with a
7.357 s median after initialization.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualHoldout true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualHoldout true -e contextualRecheck true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualAll true -e contextualSpanEdits true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

On the offline Huawei on USB, the same seven text cases rejected three
single-pass prompt variants. Times are from one run per prompt. First-case
timing starts after file verification and includes loading the model. The
warm median uses the other six cases.

| Prompt | Cases passed | First case | Warm median |
| --- | ---: | ---: | ---: |
| Production | 6 of 7 | 28.13 s | 13.86 s |
| Shorter instructions and a Czech scheduling example | 5 of 7 | 28.20 s | 13.66 s |
| Czech instructions without examples for an empty draft | 4 of 7 | 22.73 s | 8.70 s |
| Added example contrasting DVD burning with scheduling | 6 of 7 | 30.09 s | 16.38 s |

The shorter instructions repaired the verb but wrote `na úterků` and changed
the CD sentence to a scheduling statement. The Czech instructions left the
verb and the English homophone unchanged and kept the introductory request
before `/stop`. The DVD example still left the verb unchanged. The production
prompt and debug APK were restored.

#### Bounded thinking on the installed Qwen3 1.7B

The offline Huawei YAL-L21 compared the production prompt with a 48-token
thinking budget on the same loaded GPU engine. Both used the pinned INT4
weights, the same examples and greedy sampling. The probe alternated which
mode ran first. The thinking mode removed `/no_think` and used the Qwen3
thought channel delimiters from the pinned runtime.
[LiteRT-LM 0.19.0 Qwen3 metadata](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.19.0/models/qwen3/LlmMetadataProto.pbtext#L91-L95)

Both modes passed two of four cases. Both kept `/stop` and the valid CD
sentence, and neither repaired the spring sentence. Production corrected
the weekday but left the wrong verb. The thinking mode returned a response
the existing edit parser rejected for that sentence. With the engine
already loaded, the thinking mode took 21.17 to 24.90 s, adding 6.71 to
7.38 s per case. These are text probes under USB power. The app continues
to use the production prompt and decoding settings.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualThinkingBudget 48 -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Comparing contextual editing models

Huawei YAL-L21 ran all 13 fixed Czech and English text cases per model with
USB power and no default network. Each case started with an empty draft.
Exact checks covered literal output such as `/stop`, and the other checks
allowed the listed equivalent wording and optional final periods.

| Model | Accepted cases | First edit including initialization | Median of the next 12 edits |
| --- | ---: | ---: | ---: |
| Qwen3 0.6B | 6 of 13 | 15.85 s | 6.04 s |
| Qwen3 1.7B | 9 of 13 | 41.76 s | 14.24 s |
| Qwen2.5 1.5B, GPU | 10 of 13 | 75.66 s | 18.28 s |
| Gemma 4 E2B, GPU | 11 of 13 | 63.76 s | 8.05 s |

Both Qwen3 runs used the production engine configuration and completed with
failed assertions. Qwen3 1.7B preserved literal `/stop`, corrected the
weekday in the scheduling sentence and retained the incorrect verb in all
three variants. It also missed the context-dependent repair of `plamene`
to `pramene`. Qwen3 0.6B also removed the slash in the literal case and
changed a meeting to a training session. Qwen2.5 fixed the weekday and
verb in all three variants. It copied the wrong quoted words from the prompt,
changed a valid sentence about burning a CD, and missed the spring repair.
Its GPU engine initialized in 56.55 s and the first edit took another 19.11 s.
Gemma corrected all three scheduling variants and preserved both literal
requests. It changed the valid CD sentence and missed the spring repair. Its
GPU engine initialized in 53.67 s and the first edit took another 10.09 s.
These timings cover editing supplied text after model verification.

Removing the final Czech scheduling example or replacing it with one that
contrasts burning a file to disk and scheduling a review gave the same
outputs across all 13 Gemma cases. Both versions preserved the CD sentence
and passed 8 cases. They missed all three repairs of the scheduling sentence,
the weekday correction in automatic language mode, and the spring repair.
Their warm edit medians were 7.92 and 7.96 s. Both reused Gemma's GPU cache
from the earlier run and initialized in 4.97 and 3.82 s, respectively.

A paired Gemma 4 E2B GPU run on the offline, USB-powered Huawei used the
same full-passage proposal with and without a second conversation that
judged the change. Both variants passed 12 of 15 text cases. The judge
accepted all nine changed proposals, including the incorrect rewrite of
the valid CD sentence. It left the missed spring and signature repairs
unresolved. It also accepted both seeded errors, changing 18 to 19 hours
and dropping a negation. The judge added a median of 2.868 s across
the nine judged cases. GPU initialization took 55.339 s. The test failed
three text checks and both seeded controls. This variant stays confined
to instrumentation.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualAll true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

For an alternative, stage its exact `.litertlm` file in
`files/cleanup-candidates/<model-id>.litertlm` inside the debug app. Use
`qwen25-15b` or `gemma-4-e2b` as the model ID. The test checks size and
SHA-256 before opening the GPU engine and uses a separate model cache.
It keeps the editing examples, sampler and response parser. It removes the
Qwen3-specific `/no_think` line and keeps thinking disabled.
Run Gemma with `-e contextualLastExample drop` or
`-e contextualLastExample contrast` to repeat the example comparisons.
To repeat the paired proposal check, use `-e semanticModel gemma-4-e2b`,
`-e contextualIndependent true`, and `-e contextualVerifyProposal true`
with the same `contextualAll` invocation.

The newer Qwen3 1.7B INT8 GPU export was tested with the production prompt
and sampler. Its file was verified at 1,754,890,240 bytes and SHA-256
`e40599625f3e446d6522674586a40566d6a3a117af608f6e9ea46ac86d326461`.
[Pinned INT8 export](https://huggingface.co/litert-community/Qwen3-1.7B/blob/ebb4eef4c07c0ecf019fa3cf7b501771d44ca21f/Qwen3_1.7B.litertlm)

On the Huawei with LiteRT-LM 0.19.0 and no default network, the GPU engine
initialized in 68.277 s with a fresh cache and 6.649 s with that cache reused.
Both instrumentation processes died during the first edit without returning
text. Android recorded process PSS around 3.1 GiB in both runs. The cause of
the process deaths is unverified. This phone reports less than 6 GiB of RAM,
below the minimum for the app's CPU cleanup path. There is no accuracy result
for this export on Huawei.
After removing the test export and its cache, the installed INT4 model
passed the exact `/stop` regression in a fresh process in 27.674 s total.

To reproduce the GPU probe, stage the pinned file as
`files/cleanup-candidates/qwen3-17b-int8.litertlm` and run:

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e semanticModel qwen3-17b-int8 -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```
[Qwen2.5 download](https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/tree/60257f9f1d00ca1f24cc5ce3b829b4139be1ca2b) |
[Gemma download](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/2e12bfd869b2962984f97a1f2a26807316d534cc)

#### Qwen3.5 0.8B on Huawei

The probe uses the pinned [Qwen3.5 0.8B text exports](https://huggingface.co/litert-community/Qwen3.5-0.8B/tree/7c656dc9e84b135df6b702e54fbe14a05c67abb8)
and the app's bundled LiteRT-LM 0.19.0. It starts a fresh engine and process
for each case because the pinned runtime can retain recurrent state across
conversations on the same engine. The comparison uses the production
editing schema, examples and greedy sampler with thinking off.

On Huawei YAL-L21 with USB power and no default network, the GPU export
initialized in 29.652 s with 809,466 KiB of process PSS after initialization.
Android reported that the test process ended during the first Czech edit.
It returned no text, so this run provides no accuracy result. The cause
of the process exit was unverified. In the baseline run, Qwen3 1.7B
corrected the weekday but kept the unintended verb in 28.116 s, including
engine initialization and excluding file verification.

The paired CPU run completed all four cases. Each model passed two of four.
Both preserved `/stop` exactly and kept the correct CD sentence. Neither
repaired the scheduling verb or changed `plamene` to `pramene`. The tested
sentences were checked against the loaded instructions and examples.

| Case | Expected result met by both | Qwen3 1.7B GPU | Qwen3.5 0.8B CPU |
| --- | --- | ---: | ---: |
| Scheduling verb and weekday | No | 27.991 s | 27.031 s |
| Exact `/stop` | Yes | 26.321 s | 21.993 s |
| Unchanged CD sentence | Yes | 28.604 s | 21.362 s |
| Spring homophone | No | 28.882 s | 23.940 s |

The table adds initialization and editing wall time and excludes file
verification. Model order alternated. The CPU export used 35.376–42.309 s
of process CPU time during editing alone. The 1.7B rows used 14.191–15.486 s
including initialization and editing. These are isolated text tests on USB
power. Live editor updates, microphone capture and unplugged discharge need
separate measurements. The app keeps its current model.

Stage `Qwen3.5-0.8B_int8_gpu_composite_v0190.litertlm` as
`files/cleanup-candidates/qwen35-08b-gpu.litertlm`. For CPU, stage
`Qwen3.5-0.8B_int8.litertlm` as `files/cleanup-candidates/qwen35-08b-cpu.litertlm`
and select `qwen35-08b-cpu`. Run each case in a separate invocation. The
test checks the file size and SHA-256 before initialization. The four case
IDs are `cs_weekday`, `cs_literal_command`, `cs_keeps_context` and `cs_spring`.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualIndependent true -e contextualCase cs_weekday -e semanticModel qwen35-08b-gpu -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Updating long dictation on the same cleanup engine

When a transcript grows, the engine can reuse the edited draft through
an unchanged sequence of complete input chunks. Reuse requires the exact
chunk text, boundaries and language. The remaining passage still goes
through the existing edit and confirmation rules. The session keeps one
prefix in memory and clears it on a backend change or engine close.

The Huawei YAL-L21 test used a loaded Qwen3 1.7B GPU engine with USB power
and no default network. It edited one Czech passage, extended its ending,
then revised its opening. Each input contained two chunks. This is one
paired run per APK. CPU time covers the app process during each edit.

| Request | Before | With reuse | Process CPU before / with reuse |
| --- | ---: | ---: | ---: |
| First passage | 51.913 s | 51.954 s | 10.112 / 11.397 s |
| Extended ending | 52.925 s | 20.280 s | 11.567 / 3.702 s |
| Revised opening | 43.807 s | 43.610 s | 7.214 / 6.912 s |

All three output hashes matched their baseline equivalents. The candidate
also matched a full native replay of the extended passage on the same
engine. The model's outputs were shorter than the inputs in these cases.
The timings cover processing supplied text after engine initialization.
The optimization does not apply to a short, single-chunk edit or a new
cleanup engine. Battery discharge remains unmeasured.

The candidate was also checked with the short Czech microphone fixture
below. The editor kept `napalované` and committed 29.039 s after Stop.
The separate **Use original transcript** check passed. It committed the
original 412 ms after the tap, and Undo restored the text and caret.

Baseline debug APK SHA-256
`cb1fe151d0472029af249433a3d2de1f62b93b0f65fe3bf5b9a4a0a6440d93bd`.
Candidate debug APK SHA-256
`2be938476e6d6d8f51baad2bf683dfb4897122933b5b56ccdccabd4e11d1cc8d`.

```powershell
adb -s DEVICE shell am instrument -w -e cleanupPrefixProbe true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#updatesLongCzechDictationOnTheSameEngine' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Fidelity of long passages

The fixed 963-character Czech passage splits into 895 and 68 characters.
On the Huawei YAL-L21 with no default network and USB power, Qwen3 1.7B
returned a valid `append` with 272 characters for the first chunk and
68 characters for the second. The joined result had 341 characters and
102 word edits against the 152-word reference. This locates the loss in
the first model response.

A replay of that first Qwen response confirmed that it starts with the
end of the second sentence, then jumps to the Wednesday passage. It
changes the first retained word and skips complete intervening sentences.
The response is neither an exact substring nor an exact prefix of the
input. This check captures the response to the fixed synthetic fixture
before the app assembles the draft.

The paired test used the same loaded GPU engine, production edit
application, and alternating prompt order. Explicit instructions to
preserve every sentence produced 87 characters and 142 word edits on the
same Czech passage. Both prompts matched the prior weekday correction, exact
`/stop`, and reported dialogue checks. Both differed by one word from the
80-word English correction reference.

A separate run added `append_original` for text requiring no correction.
The model chose `replace_draft` followed by `replace_tail` for both the
original Czech passage and a version with `rámo` in place of `ráno`.
The final result was 68 characters in both cases. The English case
failed validation because the model returned nonempty text with
`append_original`. All three short controls still matched.

A third run numbered the sentences and required a string for every
sentence ID. An empty string copied the corresponding input sentence.
Missing, duplicate, or unknown keys invalidated the response. Both Czech
results had 963 characters and differed by one word from the reference.
The three cases took 79.157 s for the original Czech passage, 114.934 s
for the Czech typo variant, and 19.745 s for English. The English result
differed by two words from the reference. The production timings for
the original Czech and English cases were 51.972 s and 25.276 s in the
separate paired run. Czech app process CPU was 32.785 s for numbered
sentences versus 11.309 s for production. The timings are single
observations and exclude model initialization.

The numbered prompt demonstrates the same Czech typo and English
homophone patterns used in the test. The aggregate word edit counts
do not identify the changed words. This mode does not exercise literal
text, prior edits, or reported dialogue.

A follow-up on the same USB-powered Huawei with Wi-Fi and mobile data
disabled let the model return only changed sentence IDs. Omitted
sentences were copied directly from the input. The original 963-character
Czech passage differed by one word in both the numbered and sparse runs.
On the same loaded engine, the numbered run took 78.837 s wall time and
33.287 s app process CPU. The sparse run took 70.911 s and 27.944 s.
This was one pair in fixed order. The sparse response still supplied 14
replacement values for 14 sentences in the first chunk.

The sparse variant missed all three intended corrections, including
`chlebá` to `chleba`, which was absent from its examples. The English
homophone, rehearsed Czech typo, and unseen Czech typo differed from
their references by two, one, and two words respectively. The assertions
failed. This variant also omits the prior-edit, literal, and reported
dialogue cases.

On the offline Huawei, a paired Qwen3 1.7B run changed the new-text
limit from 1,000 to 384 UTF-8 bytes and kept the 1,000-byte draft lookback.
The same loaded GPU engine processed the original Czech passage first
with the default limit. It returned 341 characters and made 102 word
edits. The smaller sections produced 30 characters and made 147 edits
against the same 152-word reference. That run took 48.072 s compared
with 52.252 s for the baseline, excluding initialization.

The smaller sections also missed both intended repairs. The long
Czech typo case made 147 word edits and the English homophone case
made 66. The prior-draft correction, exact `/stop`, and reported
dialogue controls passed. The shorter limit remains test-only.

With the original section size and draft lookback, the pinned Gemma 4 E2B
GPU export passed the 80-word English homophone case, the prior correction,
exact `/stop`, and the reported dialogue. On the original Czech passage it
returned 894 characters for the first 895-character section. Its second
`append` returned 963 characters for just 68 new characters. The joined
result made 142 word edits. The unseen Czech typo case made 143 edits
and missed the intended correction. Both Czech results had 1,858 characters.
Initialization took 52.323 s. The two Czech edits took 95.970 s and
93.201 s after initialization.

A one-case replay verified that the second response contained an exact
copy of the visible draft followed by the new section. The app already
holds that draft, so applying the response verbatim duplicates it.

For an automatic continuation, the editor now appends only the newly
dictated section when the response exactly repeats the visible draft
and that section. The focused JVM regression failed on the old assembly
logic. It passed with the fix, including an intentional repeated sentence,
a correction, and an echo that retains trailing whitespace. On Huawei
the same Czech replay returned 963 characters with zero word edits in
95.598 s after initialization. This check supplied text directly to
cleanup. Qwen's first-section truncation and Gemma's missed Czech word
correction remain open.

Two follow-up probes used Qwen3 1.7B on the offline, USB-powered Huawei
with the production sampler, 1,000-byte sections and draft lookback. The
exact-span variant kept the production prompts for prior-draft edits and
adapted the same examples to an append with an optional replacement span.
The host applied only an exact, uniquely matched source span.

The paired clean Czech baseline made 102 word edits. The exact-span
variant proposed a 431-character source with 14 characters of replacement
text, and validation rejected the response. On the Czech typo variant it
returned all 963 characters but left the typo unchanged. Both prompts
also missed the same repair in the standalone Czech sentence. The
exact-span variant passed both forms of literal `/stop`, reported dialogue,
and an explicit draft reset. It missed the English correction and replaced
the prior meeting sentence with only the updated weekday phrase. This
assertion suite failed.

The two-field variant changed only explicit literal instructions and
the corresponding example operation. The same Czech passage produced
84 of 963 characters and 141 word edits. Its typo variant had the same
loss and missed the repair. The English homophone also remained, with
one word edit against the reference. The prior-draft correction, reset,
reported dialogue, and both forms of literal `/stop` matched. The
assertion suite failed. Both variants remain test-only.

```powershell
adb -s DEVICE shell am instrument -w -e cleanupFidelityProbe true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesFullPassageCleanupFidelity' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Add `-e cleanupFidelityCopy true` for the copy-option variant or
`-e cleanupFidelitySentences true` for the numbered-sentence variant.
Use `-e cleanupFidelitySparse true` for the paired sparse run or
`-e cleanupFidelityShortChunks true` for the smaller-section run.
To repeat the Gemma comparison, stage the pinned export as
`files/cleanup-candidates/gemma-4-e2b.litertlm` and add
`-e cleanupFidelityGemma true`. Add `-e cleanupFidelityInspectEcho true`
to select the original Czech case and report the exact echo check.
Add `-e cleanupFidelityInspectLoss true` to the default Qwen command to
inspect the first response to the synthetic Czech passage.
Add `-e cleanupFidelityEditSpans true` for the exact-span comparison or
`-e cleanupFidelitySeparateLiteral true` for the two-field comparison
with a separate literal operation.
These probes are available only in the instrumentation suite.

#### Choosing one accent correction without regenerating the passage

The offline Huawei used the same loaded Qwen3 1.7B GPU engine for production
and a bounded choice experiment, alternating their order by case. The app
generated options by removing one Unicode combining mark from a unique word
in each chunk. The model returned a single option ID, kept the text, or
delegated an explicit editing request to the production prompt. The probe
checked exact output and logged the selected replacement to identify which
arm produced each edit.

| Input | Production | Accent choices |
| --- | --- | --- |
| Clean Czech passage | 341 characters and 102 word edits, 52.13 s | All 963 characters matched exactly, 35.85 s |
| `chlebá` in the same passage | 341 characters and 102 word edits, 51.50 s | 963 characters, missed repair and changed a valid word, 35.95 s |
| `cěstě` in the same passage | Invalid response, 141.33 s | 963 characters, missed repair and changed a valid word, 35.97 s |

Both typo trials chose **keep** for the chunk containing the error and
changed `krátkou` to `kratkou` in the following chunk. The candidate kept
the prior-draft correction, the quoted `/stop` request, and the explicit
draft reset as spoken. It changed a correctly accented word in reported
dialogue. Both arms missed the exact long quotation. Production matched
four of eight cases exactly. Accent choices matched one of eight.

The long passages offered 98 or 99 options in the first chunk. A second
run reduced the input to one sentence per case and offered 3 to 11 choices.
Neither typo was corrected. On the bread sentence the model also changed
`polévka` to `polevka`. On the clean sentence it changed `může` to `můze`.
Production preserved the clean sentence and missed both typos. The short
candidate took 6.52 to 8.60 s per case. Production took 14.99 to 15.82 s.

Both opt-in runs completed and failed their exact-output assertions. Keep
this approach in instrumentation. Each case used one paired input on USB.
The times exclude engine initialization (13.44 s for the full suite and
12.84 s for the short suite) and cover supplied text through the native
model. They do not measure microphone capture, editor updates, or discharge.

Add `-e cleanupFidelityAccentChoices true` to the command above for the full
suite. Also add `-e cleanupFidelityAccentLocal true` for the short suite.
The test APK SHA-256 values were
`fceef11fc0b613252d4d96f87bb2aaeb5e5d7a630e70ddfa8271b2d2730ac180`
and `13c991ed79f169fdb523a97713199189c5acc3836d7e7212f99f74a504fe6160`,
respectively.

#### Keeping a long transcript when cleanup proposes a large cut

An `append` that removes more than half of a chunk with at least 160
trimmed characters needs review. This compares sizes and does not infer a
command. The service leaves the recognized text intact during preview.
At Stop it inserts the original and offers **Use shorter edit** for the
same unchanged field. A field that cannot accept the original offers
explicit Copy choices. Confirmed whole-draft replacements clear review
flags from earlier chunks.

An earlier prototype let Qwen approve a large cut in a second conversation.
On the Huawei, the prototype still returned 341 characters for the same
963-character passage. When supplied five shortened proposals, it approved
all five, including two reported-dialogue controls. The app does not use this
second inference.

The offline, USB-powered Huawei editor test replayed the pinned English
PCM and supplied a deterministic shorter cleanup result. It verified that
the editor kept the recognized words until a physical tap on **Use shorter
edit**. Undo restored the surrounding text and the selected range at offsets
`7..15`. The app and test APK SHA-256 values were
`de2aaa489f7a90514c2cbed0ca0c69a3331349c15415dd83af7803057a7c6793`
and `f33d9f7f13083e7d0417860fe29279b07fd9801bf0c7ef7cf72d2ac5cc3bd478`.
The editor test used PCM replay, while the separate native test supplied text.
The native Qwen3 1.7B run flagged the 341-character proposal from the
963-character passage after 51.991 seconds on the loaded engine. It also
passed the Czech literal `/stop`, English literal `#desk-2`, and Czech reset
controls without opening a review choice. This guards the demonstrated cut.
It does not measure small omissions or improve word-choice accuracy.

With the staged English WAV from the original-transcript editor test, run:

```powershell
adb -s DEVICE shell am instrument -w -e shortenedCleanupOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsFullTranscriptUntilTheUserChoosesTheShorterEdit' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e cleanupShorteningGuard true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#keepsLongDictationWhenCleanupOmitsItsOpening' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Contextual cleanup through the floating microphone

The opt-in editor test replays the same synthetic Czech WAV twice through the
phone speaker and captures it with the microphone. It uses direct Orukeet
with live preview, then enables Qwen3 1.7B for the second pass. It checks for
the spoken error in the raw previews and the committed text with cleanup off.
With cleanup on, it checks for the complete corrected sentence. Both passes
check the existing prefix, suffix, caret, and Undo. It logs timing and match
flags only. Separate microphone captures can vary.

On Huawei YAL-L21 with USB power and no default network, both previews showed
`napalované`. The control committed the spoken error in 0.985 s after Stop.
With Qwen3 1.7B selected, the editor still contained the error after 30.366 s.
Undo restored the original text and caret in both passes. The test therefore
failed the contextual repair assertion. These are one pair of timings on
the APK with SHA-256
`594de0455422c51fc58b3a0b129aff51b2ea57009b4e1505565fa146d1e6e8c5`.

Two current-build runs on the same Huawei reproduced the failed full
repair. With cleanup enabled, the field kept `napalované` and committed
30.687 and 30.715 s after Stop. The second result contained `na úterý`.
An independent capture without cleanup also contained `na úterý`, so
the correct weekday does not establish an effect from cleanup. That
control committed 0.490 s after Stop.

With `contextualKeepOriginal true`, the test tapped **Use original
transcript** while cleanup was running. The next editor read confirmed
the original transcript 228 ms after the tap and 866 ms after Stop.
Undo restored the prior text and caret. Both app preference hashes
matched their pre-test values. These runs used USB power and no default
network. The debug APK SHA-256 was
`3cfc96fc8df5a2fcdff8c97f0d4c9d6c66c891e9a9cd2d41bb2b4c54db5e3c1a`.

Use a 16 kHz mono PCM WAV containing `Kácení bylo napalované na úterí.`
The source was generated locally with the installed Microsoft Jakub
`cs-CZ` voice through `SynthesizeTextToStreamAsync`. Save the returned
stream directly to preserve the original WAV header. Its duration is 3.110 s.
The test adds half a second of silence before it and one second after it.
Place it at `files/context-cleanup/cs-weekday.wav`. Its SHA-256 is
`08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a`.
[Windows speech synthesis](https://learn.microsoft.com/en-us/uwp/api/windows.media.speechsynthesis.speechsynthesizer)

Install Orukeet and Qwen3 1.7B, grant microphone access, accept the accessibility
disclosure, and set an audible volume. On Huawei Android 10, start with the
service off. Enable it once the log reports `stage=waiting_for_service` and
return to the test editor. The test restores its saved dictation settings
after the run if they still match the test's configuration.

```powershell
adb -s DEVICE shell am instrument -w -e contextualOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#cleansCzechRecognitionErrorsAfterStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

Add `-e contextualOverlayPhases true` to record verification, initialization,
and editing times in separate fields for the final cleanup. This debug probe
reports durations only and does not keep the engine loaded for another take.
With this flag, the offline Huawei took 1.198 s for file verification,
13.205 s for initialization and 15.672 s to edit the recognized text.
The field committed 31.950 s after Stop. It contained the corrected weekday
and the original incorrect verb, so the full-repair assertion failed again.

The direct Orukeet path now starts verification of the enabled cleanup model
after speech is detected and the recognizer is ready. The comparison used one
debug APK on the offline Huawei on USB power. Add
`-e contextualOverlayDeferVerification true` to defer the check until Stop
for the control. The test replayed the same pinned audio in four runs, with
the control first and last. Each pair below lists the two observations.

| Measurement | Deferred to Stop | Started during recording |
| --- | ---: | ---: |
| Verification after Stop | 1.186 s, 1.253 s | 0.138 s, 0.018 s |
| Stop to editor commit | 31.146 s, 30.627 s | 29.369 s, 29.344 s |

The last run in each mode logged the first raw preview at 5.361 s with the
deferred check and 5.375 s with the concurrent check, timed from the Start
action. The four final edits preserved the weekday and the incorrect verb.
The accuracy assertion continues to report the missing contextual repair.
These are timings from reproduced speaker-to-microphone inputs.

With the concurrent check active, the `contextualKeepOriginal` run also
passed. The original transcript committed 296 ms after the touch, or 768 ms
after Stop, and Undo restored the original field and caret.

The same debug APK, SHA-256
`5748d317eb7b4c40b2fdd22e91ea2e30013cb05da61d0ede668eac85ede72df4`,
passed the saved-routing dashboard test with VoxLingua and the physical
microphone on the offline Huawei. The two manual switches selected Orukeet
and Zipformer with two and zero word edits. VoxLingua then detected Czech,
English, and Czech, and the configured models made zero, zero, and one word
edit respectively. Final recognition took 4.763 s, 2.450 s, and 4.815 s
for the routed clips, including verification and model startup.

#### Czech contextual editing with identical PCM

Two debug runs on the offline Huawei replayed the pinned Czech WAV in
capture-sized PCM chunks while the floating microphone and editor ran.
Each run tested the same fixture with Qwen3 1.7B disabled and then enabled.
The raw preview in both arms included `napalované`. The unedited final
already contained `na úterý`. Stop to editor commit took 0.691 s and
0.637 s without cleanup, and 29.271 s and 29.556 s with cleanup. The
cleaned results kept `napalované` and both runs failed the full repair
assertion after Undo restored the text and caret. This replay bypasses
the variable speaker-to-microphone signal.

On the second run, the live cleanup worker began the first edit after
Stop. The Huawei has less than 6 GiB of RAM, so this Orukeet and Qwen3
1.7B pairing shows raw text during recording. Model verification completed
while listening. The worker spent 13.281 s initializing, 14.817 s editing,
and 0.236 s closing the engine. Debug APK SHA-256
`d343d58650803e7c8196f93969e37ef0b52555078960e3ca38ca0f4eccf12150`.
Test APK SHA-256
`d949d7359168f8f72ac2d30e99b12a80cf945bcf6e46c34cfcdec9cbaa1faf9a`.

```powershell
adb -s DEVICE shell am instrument -w -e contextualOverlay true -e contextualOverlayPhases true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#cleansCzechRecognitionErrorsAfterStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### A smaller context for live Czech editing with Orukeet

The offline Huawei YAL-L21 compared the current 4,096-token editor after Stop
with a debug-only 2,048-token prototype that can run Qwen3 1.7B alongside
Orukeet. Both used the same Czech PCM replay, external editor, production
prompt and response handling. The test verifies that the standard
configuration defers cleanup on this device. The unedited editor text
matched byte for byte after trimming outer whitespace in all measured runs.

| Workflow and cache | Initialize | Edit | Highest sampled app PSS |
| --- | ---: | ---: | ---: |
| Current after Stop, existing cache | 13.420 s | 13.493 s | 3,091,427 KiB |
| Compact live, empty cache | 34.050 s | Reached test deadline | 3,024,859 KiB |
| Compact live, populated cache | 13.216 s | 13.230 s | 3,273,151 KiB |

The current workflow inserted lowercase `ok` 28.859 s after Stop and Undo
restored the text and caret. The exact `OK` check failed. The first
attempt with the compact context kept the unedited preview through the
45-second check after raw text appeared. With its cache populated, the
engine completed an edit about 33 seconds from the tap. The editor held a
four-character result at the deadline, which differed even after
normalization. Both compact runs failed the before-Stop check and ended
before the final commit check. Peak sampled app PSS in the populated live
run exceeded the control by 181,724 KiB. Gboard's process ID was stable
across the samples. These measurements cover the complete configurations.
They do not isolate context size from concurrent recognition and cache state.
The prototype remains debug-only.

Generate `Zítra pošlu zprávu. Vlastně napiš jen OK.` with the installed
Microsoft Jakub `cs-CZ` voice via WinRT. Save the original mono 16 kHz PCM16
stream to `files/context-cleanup/cs-restart.wav`. The duration is 4.375 s
and SHA-256 is `b4575a298c01a12a7ef62c8e706032adabd116db96fd34a6352131ddce084669`.
Use an offline test device that defers live editing for this pair of models
and enable the service when the editor opens. This is a fixed PCM editor
test on USB power. Physical microphone input and battery discharge are
separate checks. Repeat with `externalCompactCzech live`. The compact mode
uses the isolated `cache/qa-compact-live` directory.

```powershell
adb -s DEVICE shell am instrument -w -e externalLiveCleanup true -e routedPcmReplay true -e externalCompactCzech baseline -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#revisesAnExternalEditorBeforeStop' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Gemma 3 270M CPU cleanup on Huawei

The offline Huawei used LiteRT-LM 0.19.0 and the 304,005,120-byte INT8
Gemma 3 270M export. The staged file matched the SHA-256 published in
the original export metadata. The test kept the editing examples and
parser, removed the Qwen-specific `/no_think` line and used the CPU backend.
It checked that all 15 Czech and English inputs were absent from the
loaded prompt and examples. [Original export](https://huggingface.co/litert-community/gemma-3-270m-it/tree/9d2093270fb5aa49a986b49b5779d763dde7b630) |
[Byte-identical staged copy and terms](https://huggingface.co/moonlauncher/moon-models/tree/bbf238fa1804f295ea05df88502ac97a4732db30)

Initialization took 1.044 s with a process PSS reading of 769,799 KiB.
The first edit took 5.033 s after initialization. The next 14 edits took
5.242 s at the median. App process CPU across all edits ranged from
16.367 to 23.297 s per edit. These measurements cover supplied text on
USB power.

The model passed four checks. It preserved the candle flame, date and
amount, ambiguous binoculars sentence, and reported dialogue. Four of
the other responses failed edit validation. It kept the wrong scheduling
verb and weekday, returned both literal requests with their introductions,
and changed `pošleme` to `pošle` in a sentence whose wording had to stay
intact. JUnit failed the accuracy assertion. The export stays in the test
comparison. Live insertion, battery use and the GPU backend were unmeasured.

Stage the file as `files/cleanup-candidates/gemma3-270m.litertlm`. The
test checks its size and SHA-256 before engine initialization.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualAll true -e contextualIndependent true -e contextualBackend cpu -e semanticModel gemma3-270m -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Restoring the original transcript after cleanup

The editor test records one synthetic English clip twice with direct Orukeet.
The first pass checks the recognized script and the absence of the recovery
button. The second enables Qwen3 1.7B and checks the cleaned words. It taps
**Use original transcript** by screen coordinates and checks the recovered
words, surrounding text, and caret. **Undo** must then restore the
pre-dictation text and caret. Word comparisons ignore case and punctuation.
The two microphone captures can vary. The raw checks accept one word edit
and require the complete ending.

The test passed on a USB-powered Huawei YAL-L21 with no default network.
Cleanup committed in 29.099 s after Stop. The editor showed the original
dictation 261 ms after the touch event was sent. The original dictation
settings and accessibility state were verified after the run. The APK
SHA-256 was
`47599799017218392abb4d7f6001540bc9c9d0e5fbcbeaf31db7533fdf9d2c0a`.
This measures one English case based on an existing prompt example. An
earlier `Never mind, just say OK` acoustic control kept the restart in the
cleaned output. That case failed the correction assertion.

The current test starts with `selected` highlighted in `Before selected After`.
It checks the words, surrounding text and caret after recovery. **Undo** must
restore the original text and the exact selection at offsets `7..15`. A second
cleanup pass moves the caret after the cleaned text appears. Both recovery
and Undo controls must disappear while the editor text stays intact.

Both cases passed on Huawei with USB power and no default network using the
debug APK with SHA-256
`2cd0566a99df7ade76f00e362b6bf3f4d4d0c47a8f719193e2792f52a053d659`.
Across three successful cleanup passes, Stop to insertion took 28.562 to
29.958 s. The two successful physical recovery taps showed the original text
156 and 243 ms after the tap was sent. App preferences matched their original
hashes after the run. These timings cover one pinned English fixture.

On the Preview 91 debug APKs listed in the [Huawei routing check](#preview-91-offline-routing-and-keyboard-cpu-on-huawei),
the same offline microphone test passed in 125.265 s. The control passed the
raw-transcript check and committed 1.011 s after Stop. With Qwen3 1.7B
enabled, the field contained only the normalized words `cancel the appointment`
after 29.635, 28.915 and 28.471 s in recording order. The test confirmed
original-transcript recovery and Undo of the original selection, the Copy
offer and Undo after an editor rejection, and preservation of the cleaned text
when the caret moved. All recordings ran in one instrumentation process
with the existing disk caches. These are first and subsequent dictations,
with no controlled empty-cache comparison.

Stage the 16 kHz mono PCM WAV as `files/raw-english-restart.wav`. Generate
`Write exactly the words cancel the appointment.` with Microsoft David
Desktop at rate −1 using Windows `System.Speech`. The reference clip is
3.585 s with SHA-256
`c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab`.
Use the same installed models, microphone permission, accessibility
disclosure, and Huawei service setup as the preceding test.

```powershell
adb -s DEVICE shell am instrument -w -e rawRecoveryOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#restoresOriginalTranscriptAfterCleanupAndKeepsUndo' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Copying the original after an editor refuses recovery

The offline Huawei used the same pinned English speaker fixture, Orukeet
and Qwen3 1.7B. The native editor started with the word `selected`
highlighted at offsets `7..15`. Cleanup committed the shortened text.
The test then caused the editor to reject the **Use original transcript**
write. The Preview 47 source build kept the cleaned field and caret but
timed out waiting for **Copy original**.

The candidate now offers **Copy original** if the cleaned field still
matches after the failed write. The recovery stores only the raw dictation
for this action. The rejected-write test passed and Undo restored the
original text and the full selection. This assertion checks the offer and
its editor state. The length-limited test below exercises the shared copy
action.

The same candidate also passed a write delivered after the acknowledgement
deadline and the 40-character editor control. Undo restored the original
text and selection in both. The length-limited control tapped **Copy
original** and verified the dictated words and sensitive clipboard flag.
The test APK SHA-256 for these controls was
`46a25c63a23e790bb541e32ae637176f1be1ed381b4f29671502d7848961835c`.

Baseline and candidate used the same test APK SHA-256
`15ed70eb928d488a4a7118bbadd91be95f3e3eb38c68eea0c59139cd5f34595e`.
Candidate debug APK SHA-256 was
`e5fcc5328efa6d69143ccaf58f5e6727c4fed1b543983cbc7e7269a71d2696cd`.

Use the preceding raw recovery command with
`-e rawRecoveryRejectedWrite true`. Use `-e rawRecoveryDelayedWrite true`
instead for the delayed acknowledgement case.

#### Copying the original after a length-limited insertion

A Huawei test replays the pinned English fixture into the capture path
with Orukeet and Qwen3 1.7B. A native editor limits text to 40 characters.
The three-word cleanup result fits between the existing prefix and suffix.
The unedited recognition does not fit. Preview 42 inserted the edited
result but failed the check for **Copy original**.

The fixed build copied the recognized speech without the surrounding field
text, marked it sensitive, and left both the edited field and caret intact.
Undo restored `Before selected After` with the original selection at
`7..15`. An earlier diagnostic read `wr` for the first spoken word
`write`. The test accepts either first word with the same complete ending.
It checks the physical clipboard only when initially empty and clears its
own identified fixture clip. The device was offline and USB-powered.

```powershell
adb -s DEVICE shell am instrument -w -e rawRecoveryOversize true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#offersOriginalCopyWhenOnlyTheCleanedTextFits' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Stage `files/raw-english-restart.wav` as in the preceding check. On Huawei,
enable the accessibility service after the test starts.

#### Showing the transcript while cleanup runs after Stop

On Huawei YAL-L21 with no default network, the normal floating microphone used
VoxLingua to select Orukeet for the same English fixture. Live preview was on.
The field still contained its original text immediately before Stop because
the test route only transcribes after Stop. The previous APK failed the check
for a visible transcript while the processing control was showing.

On the updated debug APK (SHA-256
`2dd604e63fde4da614e5754f4bed99cba8908cc636113ea2d0f460c71ef42b10`), the
transcript appeared after 4.248 and 4.584 s from Stop with Qwen3 1.7B enabled.
The first recording committed the cleaned text after 33.106 s and passed the
original transcript and Undo checks. Cancelling the second restored the
original text and caret. A separate test delayed an accepted editor write
until after the acknowledgement timeout. When the editor released the write,
Selia restored the original text and caret. The delay was controlled by the
debug test editor, which is absent from the release manifest. These are timings
for one synthetic fixture played through the physical speaker and microphone.
The selected-text recovery test also passed on the same build, including Undo
restoring the selection and moving the caret dismissing the recovery controls.

The current test uses Parakeet TDT v3 for English because it transcribes
after Stop with Live Preview on. On the final APK in
[Orukeet with batch routes](#orukeet-with-batch-routes), the Huawei
speaker-to-microphone check passed. Raw text appeared at 4.009 s and
4.938 s after Stop while Qwen3 1.7B cleanup was running. The cleaned
English text committed at 33.262 s. Use original transcript, Undo and
Cancel during processing restored the expected text and caret.

```powershell
adb -s DEVICE shell am instrument -w -e previewAfterStopOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#showsBatchTranscriptWhileCleanupRuns' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e delayedStopPreviewOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#restoresTheEditorWhenBatchPreviewAcknowledgementTimesOut' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Recovering the transcript when the post-Stop preview times out

The Huawei YAL-L21 played the pinned `raw-english-restart.wav` fixture
through its built-in speaker and recorded it through the microphone.
VoxLingua chose Parakeet TDT v3 for English with live preview and cleanup
enabled. The debug editor accepted the draft after Stop and applied it
1,300 ms later. This exceeds the one-second acknowledgement deadline and
lands within the additional one-second check for the accepted write.

On Preview 10's app code, the test observed the delayed write and failed
because Copy never appeared. The candidate restored the original editor
text and caret before offering the recognized text in Copy. The test
observed the provisional timeout branch, checked the copied words against
the fixture, and confirmed the editor was still restored after dismissing
the dialog.

Three controls passed on the same APK. When the editor immediately refused
the draft, cleanup still committed `cancel the appointment`. The user could
recover the original wording, and Undo restored the text and caret. When
an accepted final write arrived late on the Orukeet route, the original
field was restored before Copy opened. With normal acknowledgements, the
draft appeared while cleanup ran, the corrected text committed, and the
original-transcript, Undo and Cancel actions restored the expected field.

The phone used USB power and no default network. The write delay was
controlled by the debug editor. Rollback applies to an observed write
while the original field still matches. Debug APK SHA-256
`75c836d539c3aaa5d81b436d76a6ff83e73f6c408995008360ac9c95a2f54a60`.
All four JUnit invocations passed. The original APKs and settings were
verified after restoration.

To run the refusal control with the same fixture and service setup, use:

```powershell
adb -s DEVICE shell am instrument -w -e previewAfterStopOverlay true -e rejectStopPreviewOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#showsBatchTranscriptWhileCleanupRuns' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Pressing Stop while a live editor write is pending

Huawei YAL-L21 used Gboard and the real microphone to record the pinned
English fixture played at media volume 10/15. VoxLingua routed the
dictation to Zipformer. Cleanup was off. The debug editor accepted a
preview update during a second playback and released the write 1,300 ms
later. The test pressed Stop when the editor announced acceptance.

With Preview 12's dictation code, the test observed the late write and
never found an Undo action because dictation was cancelled. On the fixed
build, it observed processing 132 ms after the editor announcement.
Zipformer committed the entire first passage, and Undo restored the
original surrounding text and caret. Stop ended capture partway through
the second playback, so the test scores only the complete first passage.
The phone used USB power and had no default network.

```powershell
adb -s DEVICE shell am instrument -w -e delayedLiveWriteOverlay true -e stopDuringLatePreview true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsRecordingWhenTheEditorAcknowledgesALiveWriteLate' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The original control on that build cancelled dictation and restored the
original text and caret when the preview reached the editor after the
one-second acknowledgement deadline. The runner restored the installed
APKs, preferences, network settings and media volume.

Fixed debug app SHA-256
`396eea8bcbb2e5c09b9dc54ecc0b96130a17cdf2a11ed8247e8cc0f39b61c31e`.
Debug test APK SHA-256
`fe7aaad0e1d0d781bfaa0e882027b2ff9e1cbaf420fb6a386b8e09c480c39a3c`.

#### Keeping a recording after the editor acknowledges a live write late

On the offline Huawei YAL-L21 with USB power, the same pinned English
speaker fixture and editor delayed the first preview by 1,300 ms. Preview
51's source build cancelled recording and the test lost the Stop control.
The fixed build confirmed both the delayed text and its caret within the
existing settling window, then paused further preview writes. Stop used
the recording and committed all 17 reference words through Zipformer.
Undo restored the surrounding text and caret. A separate Cancel run
restored the editor after the late preview. With Stop pressed while the
write was still pending, processing began 132 ms after the editor accepted
it, and Undo restored the field after the commit.
The separate late final-write control still restored the editor before
offering the recognized words to copy.

For Stop after the acknowledgement, omit `stopDuringLatePreview` in the
command above. For Cancel after the acknowledgement, replace that option
with `-e cancelAfterLatePreview true`. Use the same pinned English WAV,
installed VoxLingua and Zipformer, and the same media volume. These are
single acoustic replays in the debug editor on the Huawei.

Fixed debug app SHA-256
`423d54472d3c027093b0867c990933501a0fb35a726e1addac9b37ac96f3f36c`.

#### Retrying Undo after an editor refuses the write

On the offline Huawei YAL-L21 with USB power, Zipformer inserted all 17
English reference words from the speaker fixture. The editor refused
the first Undo write. Preview 52's source build removed Undo while the
inserted text and caret still matched. The updated build kept the action
available and the second tap restored the original text and caret. An
accepted write consumes Undo before waiting for its acknowledgement.
An immediate refusal keeps the original eight-second deadline and
rechecks the field.

This test uses the same pinned English WAV, VoxLingua and Zipformer as
the delayed preview check. Add `-e rejectFirstUndo true` to that command
and omit `stopDuringLatePreview`. Debug app SHA-256
`f0173d03505e807b039dfd9618cbbcbaa91d436187a39b64bbeb0c486cc32151`.

#### A final editor write after its acknowledgement deadline

The Huawei replayed the pinned English fixture through its speaker and
microphone with no default network. VoxLingua selected Orukeet and the app
sent the result to the focused debug editor. The editor accepted the final
write, then applied it after 1,300 ms, beyond the one-second acknowledgement
window. On the baseline the Copy dialog appeared and the late insertion
remained in the field after dismissing it.

The updated APK (`0885380d3709a60309574ee35926d723873c65bc4da520084e723706d5e2b629`)
observed the late write in the same field. The test checked the original text
and caret before dismissing Copy, and confirmed the dialog still displayed the
recognized words. Settlement uses a second one-second window and checks field
ownership throughout. The delayed-write fixture is present in the debug build
for this test.

In isolated routing controls, both APKs selected Orukeet for Czech and
Zipformer for English, inserted text, and restored the editor with Undo.
The baseline made one Czech word edit and the updated build made zero.
English matched on both. In two combined runs after the delayed-write case,
the updated APK made one Czech edit at the end of the sentence and missed
the strict Czech phrase check. The delayed-write test passed both times.
Those results cover the pinned speaker fixtures on this phone.

```powershell
adb -s DEVICE shell am instrument -w -e delayedFinalWriteOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#rollsBackALateFinalWriteBeforeOfferingCopy' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### A live preview that exceeds the field limit

On Huawei YAL-L21 with no default network, Zipformer transcribed the pinned
English fixture from the built-in speaker and microphone into the floating
dictation session. The multiline test editor held 100,000 characters and
reported no length limit to Android accessibility. The baseline service
cancelled recording when the preview exceeded Selia Speak's field limit.
The Stop control disappeared before the test could request a final result.
The baseline debug APK SHA-256 was
`efb8d04bcbc098c1e4b89ec953817f9ce04ae8dda8a4957040961443b92bdd28`.

On the updated debug APK
`54f628c29a0d63a9513f739cae478e3c9ee8392ec019bf0956c3a608dd6bd3cb`,
Stop remained available. The Copy dialog contained all 17 normalized
reference words. Dismissing it kept the original 100,000 characters and
caret. The control case with an editor-reported limit of 12 characters also
passed. Both cases dismiss the dialog without writing to the clipboard.

On the same APK the floating dictation test routed English, Czech and
English to Zipformer, Orukeet and Zipformer. Both English transcripts
matched their references. Orukeet made two edits in the 11-word Czech
reference, including the last word, so that accuracy check failed.
With the Czech assignment changed to Parakeet TDT v3, a separate speaker
playback run selected the three configured models and matched all 45
reference words. Both runs restored the editor and caret through Undo.
These are separate microphone captures of two pinned source clips.
The dashboard test also selected models in the catalog, saved the bilingual
preset with the Parakeet assignment, recreated the activity and verified
native transcription from the saved routes using the pinned WAV samples.
It passed on the same phone without a default network. Both preference
files matched their original hashes after testing.

Stage the pinned `files/parakeet-en.wav` and use the same service setup as
the [floating routing check](#czech-and-english-routing-through-the-floating-microphone).
Use `appFieldLimit true` for the multiline editor. Omit it for the
editor-reported limit.

```powershell
adb -s DEVICE shell am instrument -w -e limitedStreamingField true -e appFieldLimit true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsStreamingWhenAnEditorCannotFitThePreview' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preserving text outside Android's editor snapshot

Android's native editor can expose only the first 100,000 UTF-16 code
units to accessibility, or 99,999 to avoid splitting a surrogate pair.
On Huawei YAL-L21, the old build used the clipped snapshot to replace
the complete field. Replacing five selected characters with three reduced
the 100,011-unit document to 99,998 units and erased the hidden suffix.
[Android clipping code](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r47/core/java/android/text/TextUtils.java#L1978-L2012)

The fix offers Copy if a snapshot reaches either ambiguous length and
limits direct writes to 99,998 code units. The four native insertion tests
passed on the Huawei, including both clipping cases, a successful 99,998-unit
write, and rejection of a write extending past that length. The service
recognized the real end caret as a Copy target even beyond the exposed text
and noticed when it moved one code unit. The 100,000-unit floating microphone
case above also passed on the same APK with no default network. Copy offered
all 17 normalized reference words and dismissal preserved the text and caret.
The debug APK SHA-256 was
`04c8dbcd63388df24977f0756e41e074bca2a7425a402a5dbc317b0f0d9269af`.

```powershell
adb -s DEVICE shell am instrument -w -e class cz.localvoice.app.FieldInsertionInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Library comparison behavior

On the offline Huawei, the dashboard's live-model browser was opened with
VoxLingua routing and a batch-only Parakeet TDT v3 assignment. Both builds
excluded Parakeet from the live filter. The Preview 54 build also excluded
Orukeet. The fixed build showed Orukeet's row for the same search.
The first bilingual model selection also now enables dictation. The JVM
regression failed on the previous settings code and passed with the fix.
The existing settings test still verifies that changing an already selected
model preserves a manual pause and the saved routes.

```powershell
adb -s DEVICE shell am instrument -w -e routedLiveBrowser true -e class 'cz.localvoice.app.DashboardInstrumentedTest#routedLiveModelBrowserIncludesOrukeetPhrasePreviews' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The language filter can require several languages at once. On the Huawei,
applying Czech and English with Gboard open reduced the speech model list
from 11 entries to seven. The Apply and Cancel buttons stayed above the
keyboard. The dashboard tests also exercise cancelling an edit to the filter,
both measured grades on Orukeet, and speed sorting with a single language.
The settings files matched their original hashes after the tests.

The public T3 Code browser supports several language filters, comparison by
size, accuracy or reference hardware speed, and sample recording for the
active model. Its local catalog is generated from Handy and uses pinned
desktop GGUF files. Selia uses the same comparison concept with Android
measurements and keeps model tests separate from activation.
[T3 Code browser](https://github.com/pingdotgg/t3code/blob/533019332e149b2fc31021483bbc63c5c0677a49/apps/web/src/components/settings/speechModelBrowser.ts) |
[Catalog generation](https://github.com/pingdotgg/t3code/blob/533019332e149b2fc31021483bbc63c5c0677a49/apps/server/scripts/speech-catalog.ts)

Speed and accuracy sorting require a selected language and a shared test
protocol. Speed additionally requires the same reference device. Measured
cards identify that device and label the timing as decode time. A model trial
passes its own model and language to a temporary local session while preserving
dictation settings. The architecture review also identified
same-utterance bilingual capture, native runtimes on target Galaxy devices,
unplugged battery trials, and cold and warm end-to-end cleanup latency as
gates for a whole-app score.

The six catalog recognizers were replayed in separate processes on Huawei
using the original 24 clips and manifest from the comparable benchmark
above. Orukeet decoded each clip twice, with identical normalized results
between repeats. The others decoded once. All summary thermal statuses
were 0. Decode time per 30 seconds uses total decode time divided by total
audio duration, multiplied by 30. These are whole-file measurements with
the model loaded and USB connected.

| Model | Czech WER / decode seconds | English WER / decode seconds |
| --- | ---: | ---: |
| Orukeet v0.1.0 INT8 | 20.53% / 3.08 s | 15.00% / 3.01 s |
| Parakeet TDT v3 INT8 | 26.84% / 5.87 s | 11.92% / 5.87 s |
| Parakeet TDT v2 INT8 | Unsupported | 4.62% / 5.82 s |
| Zipformer English INT8 | Unsupported | 31.92% / 3.33 s |
| Whisper Base INT8 | 82.63% / 11.78 s | 8.85% / 7.17 s |
| Nemotron 3.5 Streaming 560 ms INT8 | 33.16% / 14.92 s | 14.23% / 14.74 s |

### Expanded English models on Huawei

On Huawei YAL-L21 with Android 10, `ExpandedSpeechModelsInstrumentedTest`
downloaded and verified Parakeet Unified 560 ms INT8 (663,048,978 bytes)
and Moonshine Tiny Quantized (44,256,550 bytes) through `ModelRepository`.
Both transcribed the pinned English fixture at `files/parakeet-en.wav`.
Parakeet returned a nonempty hypothesis before Stop and the same final result
from chunked audio and whole-file playback. This checks inference on one
public fixture. It provides no model grade, battery measurement, or overall
device performance rating.

On 8 December 2026 the same phone decoded the six English clips of the
pinned short routing set (`cases.tsv` SHA-256
`289bb5f0b31bf5614e14e710157666380f64b646ea71784ce630df6c0117b80b`, 70
reference words) with `measureSelectedRecognizersOnPinnedCases`. Parakeet
Unified took 18.6 to 27.4 s per 2.7 to 4.0 s clip, about 6.9 times slower
than real time, and returned text for one clip. It cannot provide live
English text on this phone. Parakeet TDT v2 made 16 word edits in 70 words
at 0.19 times real time. Zipformer returned no text for these whole-file
short clips in this harness, so that row says nothing about its live use.

### In-app Test mode on Huawei

The 12-case Huawei Android 10 suite checked the dashboard, the two new
recognizers, and the Orukeet trial. It verified that the practice field and
model trial action stay hidden until Developer options enables Test mode,
that the setting survives activity recreation, and that disabling it discards
the practice draft. The trial used the real microphone and the phone speaker
to replay the pinned English fixture through Orukeet. The default dictation
model was Zipformer, and the saved dictation configuration matched before
and after the test. The suite also verified appearance persistence.

After renaming the catalog to Models, four cases passed again on Huawei with
Wi-Fi off and Android reporting no default network before and after the run.
They covered the real-microphone Orukeet trial, the Orukeet fixture replay,
and both newly installed English recognizers. The catalog heading was also
inspected on the device. Wi-Fi and media volume were restored afterward.

### Saved model choices and language routes on Huawei

The debug APK with SHA-256
`b200b20f942abb1b799eac28bdf6a2c47b133379beeca9f7f2ae07662576bc1a`
ran on the Huawei YAL-L21 with Android 10. Android reported no default
network before and after the two-case run. The dashboard test selected Orukeet
and then Zipformer in the model library. From the dashboard it selected Whisper
Base, saved both routes and enabled routing. It read the persisted settings after activity
recreation and fed pinned Czech, English and Czech audio to `DictationRecognition`.
Each Czech clip selected Orukeet and had one word edit. The English
clip selected Zipformer and matched all 17 words. The separate detector replay
matched these outcomes. The test restored the original settings and Wi-Fi
was reconnected after the run.

Complete onboarding before running the dashboard case. Stage the two pinned
fixtures, install the three models, and disable the floating microphone service.

```powershell
adb -s DEVICE shell am instrument -w -e savedRoutingCheck true -e savedRoutingDetector whisper-base-lid -e class 'cz.localvoice.app.DashboardInstrumentedTest#savedModelSelectionsAndLanguageRoutesDriveNativeDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

From entry into final recognition on this run, manual Orukeet took 4.36 s and
manual Zipformer took 2.12 s. Recognition with the detector took 5.41–5.56 s
for Czech and 3.45 s for English. These times use prerecorded audio and include
model verification and initialization. The run did not exercise floating
microphone capture, editor insertion or battery discharge.

Add `-e savedRoutingMicrophone true` to record the same fixtures through the
production microphone capture path. Grant microphone access in the normal
setup flow and make the phone speaker audible. The case still requires the
expected model and route for every recording. It logs the detector label, actual
route, and word edits before checking them. Both modes restore the original
configuration value even when a check fails.

On the Huawei with no default network, the control passed all five checks
using the WAV samples directly. Through the phone's speaker and microphone,
both English recordings used Zipformer with one edit out of 17 words each.
Direct Orukeet made three edits on the 11-word Czech fixture. The first routed
Czech recording chose Orukeet through the Czech route and had 11 edits. The
second was labeled Bosnian by Whisper Base, had no configured route, and used
the automatic Orukeet fallback with 11 edits. The acoustic case reported three
failed checks. An earlier acoustic trial of the same Czech fixture yielded one
edit with direct Orukeet, so the loopback varied across captures. These
results do not establish accuracy for someone speaking into the phone. The
configuration file SHA-256 matched before and after each mode, including the
failed acoustic check.

After the focused-window fix, the Huawei ran the same dashboard case with
`-e savedRoutingMicrophone true -e savedRoutingDetector voxlingua107-ecapa-int8-lid`.
The installed debug APK SHA-256 was
`f37530e855c814b175e1c8135071f3d1aa7de828c0c66579337ca205592171fc`.
Android reported no default network before and after the run. The dashboard
selected Orukeet and Zipformer, then saved and reloaded the VoxLingua routes.
All five speaker-to-microphone checks passed.

| Selection | Language | Selected model | Word edits | Final recognition |
| --- | --- | --- | ---: | ---: |
| Manual | Czech | Orukeet | 1/11 | 5.06 s |
| Manual | English | Zipformer | 0/17 | 2.15 s |
| Automatic route | Czech | Orukeet | 1/11 | 5.19 s |
| Automatic route | English | Zipformer | 0/17 | 2.50 s |
| Automatic route | Czech | Orukeet | 1/11 | 4.91 s |

The test measured from entry into final recognition, including model
verification and initialization. It ran with the floating service disabled
and the USB cable connected. Both settings file hashes matched after the test.

The echoed-draft fix build (SHA-256
`21c6d0bab5cbcffd9727e2426a7f262692277eba4bbe21ade4919a4d4ba13230`)
passed the same five physical microphone checks with the default Whisper
Base detector and no default network. The speaker played the pinned
fixtures at volume 10 of 15. The two manual selections chose Orukeet and
Zipformer with one and zero word edits. Three subsequent recordings
routed Czech, English and Czech to Orukeet, Zipformer and Orukeet with
one, zero and zero edits. Final recognition took 5.93 s, 3.62 s and
5.89 s for the routed clips. The dashboard test exercised saved selections,
activity recreation and native recognition on captured PCM.

The whole-draft confirmation build (SHA-256
`4b278b043cfd49ba844f11e04a74ad745c9cfd96566e0fbdcd18b7e17bae2c9f`)
passed all five physical microphone checks with VoxLingua on the same Huawei.
The two manual selections chose Orukeet for Czech and Zipformer for English,
with one and zero word edits. VoxLingua chose Czech, English, and Czech for
the next three clips. The correct recognizers returned two, zero, and zero
word edits in 5.51 s, 2.43 s, and 4.69 s after entry into final recognition.
The phone had no default network and used its speaker at volume 10 of 15.
The two settings files matched their pre-test hashes after the replay.

#### Selecting models and dictating in a separate app

On the offline Huawei YAL-L21 with Gboard, the test selected Orukeet and then
Zipformer from the ordinary model library and tapped Start and Stop in a native
editor in the separate test package. The app opened the selected model for each
recording, as checked by its ASR file verification and the committed transcript.
The paired replay used the same pinned `files/parakeet-en.wav` at each take.
With the caret after `Before`, Preview 55 inserted `BeforeAsk…`. The fix inserted
the separating space for both models, retained all 17 reference words and put
the caret at the end. Undo restored the exact original text and caret. The JVM
regression also checks successive unpunctuated dictations and the field length
boundary, with URL, email, punctuation and existing spaces as controls.

A separate speaker-to-microphone run on the fixed build selected both models
from the library again. Using the same English clip at volume 10 of 15, both
inserted all 17 reference words between the original words, preserved the
surrounding text and passed Undo. The phone had no default network and was on
USB power throughout both modes.

Complete onboarding and accept disclosure, grant microphone access and install
Orukeet and Zipformer. Enable the accessibility service once `manual_external
stage=waiting_for_service` appears. Use the same command without
`manualModelsAfterWord` to insert between words. Add `manualModelsMicrophone`
with value `true` and audible media volume to use the speaker and microphone.
If the Huawei leaves the service in `Binding services` after a previous
instrumentation run, reinstall the same debug app and test APKs with the
service off before starting the next run.

The Preview 61 source build repeated both model selections in the offline
external editor. With pinned PCM both inserted all 17 words after `Before`
and Undo restored the text and caret. In the separate speaker-to-microphone
run Orukeet passed. Zipformer inserted an extra `to` at the start and the
exact transcript assertion failed after Undo restored the field. The first
setup attempt had stopped before recording because Android left the service
unbound. Reinstalling the debug APKs and enabling the service after the
external editor opened allowed the next run to record.

The Preview 67 source build (`a2715f8`) repeated the acoustic path on the
offline Huawei with the caret after `Before`. The test selected Orukeet
and then Zipformer from the library, observed only the selected ASR model
verification during each take, and matched all 17 words for both. Both
insertions included the space, finished at the expected caret, and passed
Undo. This run used the same public English clip, Gboard and USB power.

```powershell
adb -s DEVICE shell am instrument -w -e manualModelsExternal true -e manualModelsAfterWord true -e class 'cz.localvoice.app.DashboardInstrumentedTest#manualModelSelectionsDictateIntoAnExternalEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Using a catalog model directly and restoring language routing

On the offline Huawei YAL-L21, the Models screen started with routing enabled.
VoxLingua assigned Czech and English to Orukeet, and Orukeet was also the
implicit fallback. The test chose **Use without language routing** on English
Zipformer. The saved setting disabled routing and kept Orukeet as the fallback.
The floating microphone then verified only Zipformer and inserted all 17 English
reference words into a separate app's editor.

The test returned to Advanced settings and turned routing back on. VoxLingua
identified English and the original route selected Orukeet. The direct default
remained Zipformer, and the detector, routes and fallback were still saved. The
editor again received all 17 words. Undo restored the exact field and caret after
both dictations. The Huawei used its speaker at 10 of 15, its hardware microphone,
and USB power. The instrumentation completed the two dictations in 18.790 s.

The ordinary Models selection check separately replayed pinned PCM for
Orukeet, Zipformer and Orukeet with routing off. All three inserted the exact
expected words and passed Undo. The two device runs restored and verified the
original APKs, dictation settings, Wi-Fi, volume and accessibility settings.
JVM checks also cover a stale selection, an unavailable selected model, a
missing previous fallback, and leaving a previously unusable fallback inactive.
All 267 JVM tests, Android lint, and debug, test and release assembly passed.

Use the [existing editor setup](#selecting-models-and-dictating-in-a-separate-app),
with VoxLingua also installed. This check uses the pinned English fixture for
both recordings and verifies restoration of the saved Czech assignment.

```powershell
adb -s DEVICE shell am instrument -w -e manualModelsExternal true -e manualModelsFromRouting true -e manualModelsAfterWord true -e manualModelsMicrophone true -e class 'cz.localvoice.app.DashboardInstrumentedTest#manualModelSelectionsDictateIntoAnExternalEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Switching back to a previously used model

On the Huawei YAL-L21, the test selected Orukeet, Zipformer, then Orukeet
again through the model library. Each take checked that only the selected
ASR model files were verified and that all 17 normalized English words
reached the separate editor with the expected spacing and caret. Undo
restored the original field and caret. All three takes passed with the
phone speaker and microphone and again with the pinned PCM replay.

The same acoustic run used VoxLingua next. The successive English, Czech
and English recordings selected Zipformer, Orukeet and Zipformer. Both
English recordings matched all 17 words. The Czech take had one word edit
in 11 words and missed the final word, so the accuracy assertion failed
after Undo restored the editor. The replay with `routedPcmReplay=true`
and `routedOrukeetPreview=true` also selected the expected Czech and
English routes. The Czech result had one edit and kept both the first and
last words. English had zero edits. Cancel after a Czech preview and
Undo after each completed replay restored the field and caret. Both
replay tests passed in 64.277 s.

Android reported no default network before, during the acoustic run, and
after both runs. The phone stayed on USB and used Gboard. Acoustic media
volume was 10 of 15. The original APKs and settings hashes matched after
each run. Results cover the pinned recordings and this device.

The app source was `7fabebf`. App APK SHA-256 was
`2068dac14c561645b65429a3dfe5c85f39eef39aeeb3c93e4dd083a9e861c5e9`.
The test APK SHA-256 was
`c7323d0a860df9a6cb96472e35793fc40ec79556bcca79c4cb7f9f3ba50bb79a`.

The routing reuse build at `73adf44` repeated both checks with USB power
and no default network. VoxLingua routed the acoustic English, Czech
and English fixtures to Zipformer, Parakeet TDT v3 and Zipformer.
All 45 reference words matched. Undo restored the text and caret after
all three recordings. JUnit took 33.765 s.

In the first manual switch run Orukeet inserted all 17 expected English
words and four extra words. Undo restored the editor before the exact
transcript assertion failed, before switching to Zipformer. A second run
on the same app APK used the optional audit below. All three recordings
matched the reference and passed Undo. For both Orukeet takes the audit
replayed each recording's actual decode range with and without omission
recovery. All four replay transcripts matched the editor and neither
take used recovery. The first failing recording was not available for
replay, so the extra words have no confirmed source. The audit keeps audio
in memory and logs ranges, counts and recovery decisions.

```powershell
adb -s DEVICE shell am instrument -w -e manualModelsExternal true -e manualModelsAfterWord true -e manualModelsMicrophone true -e manualModelsOrukeetAudit true -e class 'cz.localvoice.app.DashboardInstrumentedTest#manualModelSelectionsDictateIntoAnExternalEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The app and audit test APK SHA-256 values were
`71ec0e710ad565061069887dfbf514b573d3379ff3d9f86f70006c476a0418c0` and
`799435b49a69a1c0fc4038ad7a3be48d3e9c44a0530b1e8145fb93cbb7babb3c`.

The same app APK completed a seven-recording series with
`-e manualModelsAuditRounds 3`. The test alternated Orukeet and Zipformer
in one editor and retained any transcript failures through the end of
the series. All 119 reference words matched across four Orukeet and three
Zipformer takes. All seven passed Undo. The four Orukeet captures matched
their editor text in both replay modes, and none used omission recovery.
The prior extra words did not recur. These runs repeat one public phrase
and do not establish an error rate for general speech.

JUnit completed in 74.481 s on the offline USB-powered Huawei at media
volume 10/15. The first attempt stopped after three correct takes because
the benchmark tried to select the model that was already active. The
final test alternates the model on every switch. The test APK SHA-256 was
`c7bc87331b7f46a585f3a6ccaa7b938c73693814b7231fa9a920f17ba4dee`.

The Preview 114 source repeated model switching with a 12-second hold
in the external editor. The first pair heard the English quote and silence.
The second pair heard the quote, four seconds of silence and eight seconds
of seeded noise. The last take repeated the quiet Orukeet control. Orukeet
and Zipformer preserved all 17 reference words in the last preview and
after commit in all five takes. Undo restored the text and caret each time.
Both Orukeet decodes of each captured range matched the editor, and the
omission retry added no words. In the noisy Orukeet take the decode range
included most of the hold. The reported extra words did not recur.

Add `-e manualModelsTailAudit true -e manualModelsAuditRounds 2` to the
manual model command above. The offline USB-powered Huawei completed the
test in 114.665 s at media volume 10/15.

#### Routing with an unavailable default model

On the offline Huawei, the test temporarily hid only the Moonshine default
model's readiness marker after saving the Czech and English routes. VoxLingua,
Zipformer and Parakeet TDT v3 were installed. Neither automatic fallback option
used the default. The Preview 45 build opened the dashboard on the first Start
tap and did not begin recording. The focused JVM case also failed when enabling
routing with the default files unavailable.

That build checks the default files when dictation runs directly or an enabled
fallback uses that model. A default selected explicitly by name as the fallback
has the same installation requirement. Re-enabling direct dictation with its
default missing still fails. Switching back to direct mode in that situation
pauses dictation. The JVM test covers both fallback settings, choosing a
separate fallback, and leaving routing enabled when that separate model is
removed from the settings.

On the final debug APK, the dashboard test resumed the paused routed mode
with the marker hidden. It showed **Ready to dictate** and kept **Change
default speech model** available. The final debug APK SHA-256 was
`aad92ca0dc9da573e97becde8797a1a744fda186cf016df4ef342a79f8e079e0`.

The floating microphone run on that build selected Zipformer, Parakeet TDT v3
and Zipformer for three speaker-to-microphone recordings in English, Czech
and English. All three reached the editor and passed Undo. Both English
transcripts matched all 17 normalized words. The Czech transcript changed the
last word and failed the strict accuracy assertion with one edit in 11 words.
With `-e routedPcmReplay true`, the same build ran both tests in one invocation
and passed. All 45 normalized words matched through the recorder callback.
The model marker and both settings files matched their starting hashes.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e unavailableRoutedDefault true -e routedCzechModel parakeet-tdt-v3-int8 -e class 'cz.localvoice.app.DashboardInstrumentedTest#resumesRoutingWithTheUnusedDefaultUnavailable,cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Keeping assigned routes active when the default fallback disappears

With Orukeet as the implicit fallback, the Preview 85 source build opened the
dashboard on Start when the test hid Orukeet's readiness marker. The floating
microphone test timed out waiting for the recording control. The fixed build
records first and checks the files for the model selected by language routing.
The dashboard reflects active routing readiness. Activation after pausing still
checks the configured fallback's availability.

The fixed build passed both checks on the offline Huawei in 22.715 s. The
dashboard showed Ready and could pause dictation. The microphone test named
Orukeet as the unavailable fallback on a Czech take and preserved the editor.
The next English take used Zipformer, matched all 17 reference words, and passed
Undo. The test restored the original APKs, model readiness marker, preferences,
Wi-Fi, volume and accessibility settings. The runs used USB power. The fixed
debug APK and instrumentation APK SHA-256 values were
`3deca8109059c95a35b3ecbb6b04861759cf74eb36c50c58a56072bfec206432` and
`7d123cdc23f41473521101539d86f3985e0f4b6c14cbbf20c69c8374050e6dc1`.

```powershell
adb -s DEVICE shell am instrument -w -e missingFallbackOverlay true -e missingImplicitFallback true -e class 'cz.localvoice.app.DashboardInstrumentedTest#activeRoutingShowsReadyWhenTheImplicitFallbackIsUnavailable,cz.localvoice.app.FloatingDictationPowerInstrumentedTest#namesTheUnavailableFallbackAndKeepsTheAssignedRouteReady' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Timing shown for language routes

On Huawei YAL-L21 without a default network, the dashboard test confirmed
that the Czech Parakeet route showed **After recording** and the English
Zipformer route showed **Live text after language detection** before
routing was enabled. Turning off live preview changed the English row to
**After recording**. Each route exposes its model and timing together in
the accessibility tree. The older build failed the Czech timing assertion.

After enabling routing and recreating the dashboard, the test found
**Default speech model** and **Change default speech model**. The route
list retained both assignments and their timing. Route add and remove
controls appear when routing is off. When routing is on, the switch
explains how to edit assignments.

The final APK SHA-256 was
`a4dbdaf62a1000225a6dd930c7b205ef0f447f1f8016ed6a9e95a98249beab1d`.
After activity recreation, the saved VoxLingua routes selected Parakeet,
Zipformer and Parakeet on the pinned Czech, English and Czech WAVs. All
39 reference words matched. The earlier direct Orukeet check had one
word edit in Czech. The direct Zipformer check matched English.

The same APK passed the floating microphone test with the phone's speaker
and microphone. It routed English, Czech and English to Zipformer,
Parakeet and Zipformer. All 45 reference words matched and Undo restored
the editor after each dictation. Both runs restored the saved settings.

```powershell
adb -s DEVICE shell am instrument -w -e savedRoutingCheck true -e savedCzechRouteModel parakeet-tdt-v3-int8 -e class 'cz.localvoice.app.DashboardInstrumentedTest#savedModelSelectionsAndLanguageRoutesDriveNativeDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Public model benchmark and Czech + English preset on Huawei

Four dashboard cases passed on the Huawei YAL-L21 with Android 10 and no
default network. The ordinary catalog opened **Benchmark model** with Test
mode off. Orukeet captured the pinned English fixture through the physical
microphone and displayed the transcript, recording duration, and time from
Stop to result. The test compared the selected dictation model and routes
before and after the benchmark. A separate case confirmed that Test mode
alone exposes the practice field and that turning it off discards the draft.

The benchmark also retains a stopped result if the same activity pauses and
resumes during recognition. On the Huawei, the test tapped Stop, observed
the processing message, and took the activity through stop and resume before
checking the English transcript and timings. The old build lost the dialog
at that transition. This check also compared saved dictation settings before
and after the trial.

```powershell
adb -s DEVICE shell am instrument -w -e trialMicrophone true -e trialPauseResume true -e class 'cz.localvoice.app.DashboardInstrumentedTest#tryingAnInstalledModelDoesNotChangeDictationSettings' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

In normal mode, **Compare with another model** ran Orukeet and Parakeet
TDT v3 on one Czech recording. The Huawei played the pinned Czech fixture
through its built-in speaker and captured it through the built-in
microphone. The test checked that both recognizers received identical
samples and speech bounds, and that both transcripts and their individual
times appeared in the dialog. A simulated failure in the second
recognizer left the first transcript visible. The test also returned
the dialog to a single model and checked that dictation settings matched
the original configuration. The phone was on USB with no default
network. Install both models, stage the pinned `files/parakeet-cs.wav`,
grant microphone access and use audible built-in speaker playback.

```powershell
adb -s DEVICE shell am instrument -w -e compareModelsMicrophone true -e class 'cz.localvoice.app.DashboardInstrumentedTest#comparesInstalledModelsOnOneRecordingWithoutChangingDictation' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The Czech + English case started with a German assignment and no selected
detector. The preset selected the installed Whisper Base detector, assigned
Czech to Orukeet and English to Zipformer, and kept the German assignment.
After the activity was recreated, the native replay selected Orukeet,
Zipformer and Orukeet in that order. The English fixture matched all 17
reference words and the Czech fixture differed by one word each time.

The opt-in benchmark automation temporarily enabled Test mode and used the
same visible catalog dialog. It compared the following 20-second windows in
forward and reverse order. Speaker playback used the pinned 3.845-second
English WAV at media volume 10 of 15. The active case verified the displayed
transcript in both rounds. All values are from the test app process.

| Workload | Process CPU per 20 s | Elapsed work |
| --- | ---: | ---: |
| Idle dialog | 98–102 ms | No active work |
| Built-in speaker only | 154–181 ms | 4.93 s |
| Speaker, microphone, Orukeet, visible transcript | 6.74–6.93 s | 9.05–9.17 s |

The active workload includes fixture playback, Compose instrumentation,
model verification, model initialization, and text rendering. The phone
reported USB connected and charging throughout. The battery-gauge values
therefore describe net battery current with external power. Measuring
unplugged idle and dictation discharge still requires physical access.
[Android battery properties](https://developer.android.com/reference/android/os/BatteryManager#BATTERY_PROPERTY_CURRENT_NOW)

```powershell
adb -s DEVICE shell am instrument -w -e powerAcoustic true -e class 'cz.localvoice.app.DashboardInstrumentedTest#measuresVisibleOrukeetTrialAgainstSpeakerAndIdle' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

To run on battery power, omit `-w`, add `-e powerBatteryOnly true`, and
disconnect USB after the `Waiting for physical discharge` log appears.
Keep the phone unlocked so the test dialog remains in the foreground.
Reconnect after both rounds to read the `SeliaSpeakPower` logs.

### Validating an unplugged measurement run

Use the stages whose `run_id` has a matching
`event=completed battery_only=true` record. A phase row is provisional
until both rounds complete. Check that the retrieved rows have all the
`stage_index` values from 1 through the completion record's `stages` count.
A run with missing stages, `event=invalid`, a missing completion record,
or only `battery_only=false` rows gives no unplugged result.

The local overlay benchmark requires cloud transcription and cleanup to be
off. Add `-e powerOverlayAssertLocalTraffic true` to check the app UID's
Android network byte counters from before opening the editor through both
rounds. The report adds `-local` before `-power.txt` or `-discharge.txt`.
A passing traffic check includes `event=app_network_traffic tx_bytes=0 rx_bytes=0`
with the completed run's ID. Check that the device has a validated default
network separately to exercise the local path while a network is available.
This evidence covers traffic attributed to the app UID during the measured
interval. [Android TrafficStats](https://developer.android.com/reference/android/net/TrafficStats#getUidTxBytes(int))

In the bilingual keyboard benchmark, match the evidence rows to each
`stage_index` using `for_stage` and the same `run_id`. Each dictation
has a `dictation_transcript` row with word-edit and boundary-word checks,
a timing row with `undo_verified=true`, and a model-verification row.
Each routed dictation also has a `verified_route` row for the observed
final model and language. The transcript row can be written before a
failed assertion, so judge it only with the completed report. These rows
contain counts and checks without the transcript itself.

For a run that requests a report file, the meter checks that it can reopen
the exact report before announcing completion. On Huawei Android 10, an
unwritable report path previously returned success and logged
`event=completed` without creating a report. The regression checks that
this now fails the run and that a separate workload failure remains the
primary error. A writable path produced exactly one terminal record in
both the completed and invalid cases.
[Android 10 AtomicFile implementation](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-10.0.0_r47/core/java/android/util/AtomicFile.java)

The completion record validates power conditions for the run. Sensor
readings marked `unsupported` still give no data for that property.
The sampler targets one current reading every 500 ms. `coverage_ms` sums
intervals shorter than one second when both adjacent samples contain a
valid reading. Mean current is duration-weighted over those intervals.
The charge integral uses the same intervals. If none qualify, both values
are `unsupported`.

For the [14-stage bilingual keyboard benchmark](#measuring-two-different-language-routes-in-the-same-keyboard-run),
validate the saved report after retrieval:

```powershell
uv run --python 3.12 --no-project python scripts/qa/check_power_report.py .reference/tmp/floating-dictation-bilingual-recent-discharge.txt
```

The checker verifies a single run, the two complete stage orders, the
discharging state at each boundary, usable current telemetry per stage,
and the expected transcript, model verification, route and Undo evidence.
It rejects current coverage longer than the reported sample count can
support under the sampler's gap limit.
It also checks that each reported mean current and integral can come from
the same weighted sum after both values are rounded.
It requires exact English words and allows at most one Czech word edit.
It checks each charge counter delta against the stage's two snapshots.
Every unplugged stage must report a nonzero mean current with the same
polarity. With positive current, all 14 stages must have charge counter
readings and their deltas must sum to a loss.
The summary reports coverage, the sampled current integral and the charge
counter delta. It flags a disagreement in direction between the two.
Current stays in raw device units until polarity and scale are calibrated.
Each round shows the workload mean minus its control mean over sampled
intervals. The controls are paused dictation for keyboard idle and speaker
playback of the same clip for active dictation.
[Android battery current convention](https://developer.android.com/reference/android/os/BatteryManager#BATTERY_PROPERTY_CURRENT_NOW)
A passing check establishes report completeness. Gauge calibration and the
physical power setup must be verified separately. `--usb-diagnostic` checks
the wired report format and evidence while labeling it as a USB diagnostic.

On 3 December 2026, the USB run at `e821c34` completed the first six stages.
Direct and routed English matched all 17 words and passed Undo. The first
Czech take had two edits in 11 words and missed the final word, above the
one-edit tolerance. The report ended with `event=invalid battery_only=false
stages=6`. The checker rejected that actual report in both modes. The
positive battery path of the checker was tested with synthetic records.
No physically unplugged result was obtained.

On Huawei, the calculation test used a sequence of valid readings with
gaps of one and four seconds. The previous code counted 6,040 ms of
coverage. The corrected code counted 1,040 ms, the two intervals that
contained usable measurements. A gap on its own returned no mean or
integral. This checks the calculation on supplied timestamps.

The test waits for Android to report zero external sources and a discharging
battery. It checks the state at stage boundaries and each sample, and
remembers any power connection event delivered during the run. A connection
followed by another disconnect can invalidate earlier stages with the same ID.
[Android battery state monitoring](https://developer.android.com/training/monitoring-device-state/battery-monitoring)

On the Huawei YAL-L21 (Android 10), starting the acoustic benchmark without
`-w` over USB and with no active network produced `battery_only=false`, all six
stage indices and a completion record with `stages=6`. The model trial displayed
the expected English phrases on both runs. Process CPU time per 20-second
stage was 147 to 221 ms in the idle dialog, 187 to 197 ms with speaker playback,
and 7.15 to 7.68 s for the visible Orukeet trial. These are USB diagnostic
timings. Running without `-w` in battery-only mode while leaving USB connected
produced `event=invalid battery_only=true stages=0` after 60 seconds. The
positive battery path still needs a run with the cable physically removed.

### Measuring the floating microphone through the keyboard

The opt-in overlay benchmark opens a debug-only Android editor and the
system keyboard. The editor runs in a separate process so its accessibility
callbacks behave like those of another app. The benchmark uses the actual
floating microphone to record the pinned English clip through the phone's
speaker and microphone. It checks the final text, clicks the service's Undo
control, and waits for the original editor text and selection before recording
the dictation timing row. The 20-second stages cover idle with the keyboard and
floating microphone visible, speaker playback alone, and dictation with the
selected model.
The second round reverses the order.
The gauge describes the whole phone. Process CPU includes the Selia Speak
service and the test running in the same process.

Prepare the pinned `files/parakeet-en.wav` fixture and an audible media
volume. Grant microphone access and accept the accessibility disclosure.
The command below temporarily enables direct Orukeet dictation with cleanup
off. Use `powerOverlayModel` to select another installed English-capable
model. Omit it to use the current direct dictation configuration with cleanup
off. Leave app settings alone during the benchmark. The test restores the
saved configuration when its temporary value is still current.

On Huawei Android 10, start with the accessibility service off. Starting
instrumentation with the service already enabled can leave it stuck in Binding.

```powershell
adb -s DEVICE shell 'setsid am instrument -w -e powerOverlay true -e powerOverlayModel orukeet-v0-1-0-int8 -e powerBatteryOnly true -e class cz.localvoice.app.FloatingDictationPowerInstrumentedTest#measureBatteryThroughTheKeyboardAndFloatingMicrophone com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner </dev/null >/data/local/tmp/selia-floating-power-run.log 2>&1 &'
```

After `overlay_waiting` appears in the `SeliaSpeakPower` log, enable the
Selia Speak accessibility service in Android settings and return to the
temporary test editor from Recent apps. Keep it in the foreground with the
keyboard visible and leave the phone alone during the stages. Once the log
reports `Waiting for physical discharge`, unplug USB. The test applies its
temporary dictation settings only after detecting battery discharge, so the
floating microphone may appear after unplugging. Leave the editor
open until both rounds have completed. After reconnecting, read the
latest report and check its run ID and all six stages using the validation
above. The harness saves only gauge readings, timings and stage markers
after sampling finishes.

```powershell
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cat cache/floating-dictation-discharge.txt
```

Keep `-w` so Android supplies UI automation. The device-side `setsid`
process keeps the instrumentation separate from the host ADB command.
Omit `-e powerBatteryOnly true` only for a USB diagnostic. The USB diagnostic
writes `cache/floating-dictation-power.txt` so it can be compared with the
unplugged report. If the service was off before testing, turn it back off
after the run.

A rejected direct battery run on Huawei cleared the stale discharge report
and preserved the USB report byte for byte. The previous runner deleted the
USB report at the same model check. This exercised preflight only.

On Huawei YAL-L21 with Gboard and no default network, the USB Zipformer
and Orukeet diagnostics each completed six stages and confirmed both
insertions in the editor. Orukeet was selected through the Models screen,
and its report was read after the detached Android test finished. Across
the two 20-second Orukeet stages per workload, the main process used
94–189 ms of CPU with the microphone button idle, 133–186 ms with speaker
playback only, and 5.35–5.58 s during dictation. Each dictation completed
in 6.12–6.14 s including the public clip played into the microphone.
The recorded USB power status was charging. These timings and whole-phone
gauge readings do not establish battery discharge. A detached
battery-only run with USB left connected waited 60 seconds and saved
`event=invalid battery_only=true stages=0`. The corresponding run with
the cable physically removed remains unverified.

The later opt-in model setup completed all six USB stages on the current
Huawei build (`830edb3296e448da7a22d908cb97604e7ecbf940c3e2123ef815aeb22773b2f7`).
The test enabled Orukeet temporarily and confirmed both English insertions
through the real editor. The two 20-second samples used 143–178 ms of process
CPU in keyboard idle, 186–201 ms for speaker playback, and 4.93–5.33 s during
dictation. Both dictation workloads took 6.04 s, including speaker playback and
waiting for confirmed insertion. The six-stage report was
marked `battery_only=false`. Both preference files matched their pre-test
hashes after instrumentation finished.
With the same temporary Orukeet setup and `powerBatteryOnly true`, the
connected phone reached the 60-second guard and saved
`event=invalid battery_only=true stages=0`. Its preference files again
matched byte for byte. The device ended with its prior accessibility,
media volume and network settings.

A later Huawei test requested temporary direct Zipformer dictation while
the saved configuration used routing. With USB connected, the saved
configuration's SHA-256 matched before the test, while the editor waited
for physical discharge, and after the 60-second timeout. The report
recorded `event=invalid battery_only=true stages=0`. The test observed
the USB rejection path before applying any temporary dictation settings.
It did not observe the disconnected path.

With `powerOverlayAssertLocalTraffic true` in place of `powerBatteryOnly true`,
the same build completed six USB stages. Both Zipformer dictations matched
all 17 reference words and restored the editor and caret with Undo. Stop to
insertion took 662 and 494 ms. App UID traffic counters reported zero bytes
sent and received. Both runs restored the original APKs and matched the
pre-test preference hashes. The instrumentation APK SHA-256 was
`a1b912a26d50741cf365bd66a66b61c0957b2bad80e003d9b12a10bbe0abf430`.

On 3 December 2026, two USB runs used the same `e190ab0` app APK, pinned
English clip, Orukeet model, live preview, and speaker volume 10 of 15.
With `powerOverlayCompareIdle true`, each run completed all eight stages
and both dictations matched all 17 reference words. The previous test
cleared the editor directly and recorded `undo_verified=false` twice.
The updated test clicked Undo and verified restoration of the empty editor
and caret twice. Its report recorded `undo_verified=true` for both stages.
Stop to insertion took 946 and 857 ms. The Stop timer still ends before
Undo, while the full dictation workload now includes Undo and restoration.
These runs verify direct editor recovery on USB power.

#### Comparing direct and routed dictation with the same model

Add `powerOverlayCompareDetector` to the overlay benchmark to compare
direct and routed dictation in one run. Both modes use the same speech
model, English language hint when the model supports one, and pinned
English fixture. The two rounds reverse idle, speaker-only, direct and
routed workloads. Each dictation checks all 17 normalized words and uses
Undo to restore the editor text and selection before the next workload.

The USB diagnostic on Huawei YAL-L21 used Zipformer and the local
VoxLingua detector with live preview enabled and no default network.
The app reported Zipformer for preview and final text in both routed
recordings. The test passed, the eight stage rows shared run ID
`531f9d8b-6893-4a51-8ba8-dc93919199d3`, and both preference files
matched their original hashes.

| Workload | Work elapsed, rounds 1 / 2 | Process CPU over 20 s, rounds 1 / 2 |
| --- | ---: | ---: |
| Idle with the keyboard and microphone button visible | 0.001 / 0.001 s | 171 / 106 ms |
| Speaker only | 4.99 / 4.94 s | 199 / 154 ms |
| Direct Zipformer | 5.85 / 5.76 s | 3.86 / 3.68 s |
| VoxLingua routed to Zipformer | 6.88 / 6.86 s | 3.46 / 3.41 s |

The dictation timings include playback, insertion and Undo. App process
CPU includes the test and all recognition work. These USB-powered runs
measure two repetitions of the complete workflows on one public clip.
The phone reported charging throughout.

```powershell
adb -s DEVICE shell am instrument -w -e powerOverlay true -e powerOverlayModel zipformer-en-streaming -e powerOverlayCompareDetector voxlingua107-ecapa-int8-lid -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#measureBatteryThroughTheKeyboardAndFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cat cache/floating-dictation-routing-power.txt
```

For physical battery measurement, use the detached command above with
these model and detector options and `powerBatteryOnly true`. Reconnect
after both rounds and read `cache/floating-dictation-routing-discharge.txt`.
Apply the same stage and power validity checks to all eight rows.
With USB left connected, the paired battery test wrote
`event=invalid battery_only=true stages=0` after its 60-second guard.
The USB report and both preference files kept their original hashes.

With `powerOverlayCompareIdle true` and the corrected gauge coverage rule,
both rounds passed on Huawei YAL-L21 without a default network. Run
`fb2f7d22-0400-4c61-ab91-098106199da7` completed all ten stages with 40 valid
readings and 19,605 to 19,662 ms of coverage per stage. Paused idle used
123 and 124 ms of process CPU per 20-second stage. Ready idle used 136 and
88 ms. Each of the four dictations matched all 17 normalized words. Undo
restored the empty editor and its selection. From Stop to the confirmed
editor read, direct Zipformer took 512 and 535 ms. Zipformer with VoxLingua
routing took 1,750 and 2,028 ms. Every stage reported USB power and
`battery_only=false`.

#### Measuring two different language routes in the same keyboard run

Add `powerOverlayCompareCzechModel` to the comparison. The detector must
support both Czech and English, and the two installed speech models must
be distinct. The Czech speaker control and routed recording use the
same pinned `parakeet-cs.wav` samples at +10 dB. The routed tests confirm
the final model and language for the current recording, check the text,
and verify Undo. English must match all 17 normalized words, and Czech
allows one word edit out of 11. Both rounds use 20-second stages and the
second reverses their order. With the paused idle control this yields
14 stages. Settings are restored after the run.

On Huawei YAL-L21 with no default network, VoxLingua routed English to
Zipformer and Czech to Orukeet at Stop on the debug app APK with SHA-256
`c0fc5381127d3cf3664cb23bb1b4268612aa67eb43a1ebc0e522b9fa968d075a`.
The first Czech prefix was labeled Japanese. The final check chose Czech,
and the editor text had one edit and a different final word.
Stop to confirmed insertion took 5.529 s, and Undo passed. On the second
Czech recording, both language checks selected Czech and Orukeet wrote
the result to the editor. It had two edits and a different final word.
The strict text check stopped the run at seven completed stages and
reported `event=invalid`. These rows are provisional.

Repeating the full test with Czech assigned to Parakeet TDT v3 completed
all 14 stages under run ID `01c757ce-c097-44b5-9452-a97d7d153fc7`.
The app and playback levels were the same. Both routed English recordings
used Zipformer and matched all 17 words. Both routed Czech recordings used
Parakeet. They had one and zero edits, respectively, and retained both
boundary words. Undo restored the text and caret after each dictation.
These are separate acoustic captures on one phone.

| Workload | Process CPU per 20 s, rounds 1 / 2 | Stop to confirmed editor insertion, rounds 1 / 2 |
| --- | ---: | ---: |
| Paused with keyboard visible | 185 / 110 ms | |
| Ready with keyboard visible | 123 / 85 ms | |
| English speaker control | 166 / 131 ms | |
| Direct English, Zipformer | 3,861 / 3,647 ms | 557 / 599 ms |
| Routed English, Zipformer | 3,291 / 3,283 ms | 1,777 / 1,695 ms |
| Czech speaker control | 149 / 130 ms | |
| Routed Czech, Parakeet TDT v3 | 7,651 / 6,682 ms | 6,345 / 5,477 ms |

Process CPU includes the instrumentation. The paired speaker controls are
the clips used for each language. The Czech clip is longer than the
English clip. Each stage recorded 40 valid current readings, covering
19,599 to 19,630 ms.

The phone reported USB power and charging. Over the seven provisional
Orukeet stages, the reported current integral summed to +3.734 µAh and
the charge counter changes summed to −4,000 µAh. The completed Parakeet
run reported +8.133 µAh and −9,000 µAh for those same columns across all
14 stages. The magnitude and sign disagree in both runs. The energy
counter reported unsupported. Treat these columns as raw device
diagnostics. Unplugged consumption and gauge calibration remain open.
[Android battery current and charge properties](https://developer.android.com/reference/android/os/BatteryManager#BATTERY_PROPERTY_CURRENT_NOW)

```powershell
adb -s DEVICE shell am instrument -w -e powerOverlay true -e powerOverlayCompareIdle true -e powerOverlayModel zipformer-en-streaming -e powerOverlayCompareDetector voxlingua107-ecapa-int8-lid -e powerOverlayCompareCzechModel orukeet-v0-1-0-int8 -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#measureBatteryThroughTheKeyboardAndFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cat cache/floating-dictation-bilingual-power.txt
```

Stage both pinned WAVs and use the service setup above. Pass
`parakeet-tdt-v3-int8` as the Czech model to reproduce the completed run.
For an unplugged run, use the detached command with these options and `powerBatteryOnly true`.
Keep the phone unplugged and the editor open for both rounds. Read
`cache/floating-dictation-bilingual-discharge.txt` after reconnecting and
verify all 14 stages against the completion record for that specific run.
The test clears the previous report for the chosen mode before checking
the installed models. In a separate Huawei regression check, both builds
rejected an invalid Czech model ID at validation. The old build left
the seeded report in place, and the updated build removed it.

#### Replaying the Czech ending from the keyboard benchmark

For USB diagnostics, add `-e routedCzechEndingAudit true` and optionally
`-e routedCzechReplayModel orukeet-v0-1-0-int8` with Parakeet TDT v3 as the
configured Czech route. The test replays the same microphone samples after
the measured Czech workload. It compares the production range with the full
capture and logs only counts and match flags. The run writes a separate
`-ending-audit-power.txt` report. The later stages can inherit load from
these replays, so use the ordinary run for power comparisons.

On 3 December 2026 on Huawei YAL-L21, the first Czech take had one word edit
in 11. Undo restored the editor. Parakeet had already received all 186,880
captured samples. Every Parakeet replay matched the editor, including the
incorrect final word. Orukeet made 15 edits and also missed the final word
on the same audio. This take gives no evidence that extending the capture
range or switching its model would recover the ending.

Parakeet matched all 11 words on the second take. It retained the ending
with the production range, the captured tail, and the full capture. Adding
zero samples to the production range through the end of the capture caused
one edit at the last word. On the production range, Orukeet made one edit
and retained the ending. Both Czech dictations selected the configured
Parakeet route and passed Undo. The earlier capture with two edits was not
retained for replay.

Run `52dfa7c7-c113-449d-b285-d6be30fa62a7` completed all 14 stages with no
default network. English matched all 17 words in each direct and routed
recording, and both routed English recordings selected Zipformer. All six
dictations passed Undo. The report checker verified all 14 stages in USB
mode with at least 98.0% current sample coverage. Unplugged power remains
unmeasured.

The focused routed editor test on the same offline Huawei also compared
Orukeet with recovery disabled and with both recovery and pause splitting
disabled. Each comparison reused the exact microphone samples and range from
Parakeet's final decode. The two English controls matched all 17 words.
All three Czech insertions exceeded the test's two-edit limit. Parakeet's
replay reproduced each insertion with the whole capture already in range.

| Czech capture | Parakeet edits | Orukeet edits, default / no recovery / neither |
| --- | ---: | ---: |
| 1 | 7 | 2 / 2 / 2 |
| 2 | 3 | 10 / 1 / 1 |
| 3 | 5 | 6 / 6 / 6 |

On capture 2 Orukeet took one segment and retried its ending. The retry added
nine words to the 11-word primary result. Turning off that retry removed the
nine words on identical PCM. The first and third captures used one decode in
all modes. This isolates an unwanted addition on one capture to the ending
retry. The cause of the primary recognizer's errors remains open.

A second run captured three new takes with Parakeet at one, zero and one
word edits. The first still failed the required ending word. On the second
take Orukeet returned 16 words and five edits in two segments, unchanged
with recovery off. Decoding the identical 175,040 samples in one segment
returned 11 words with one edit. The repeat exercised pause splitting as a
separate cause of added text. It produced no ending retry, so an experimental
probe that muted just the retry interval yielded no measurement and was
removed. Disabling either mechanism globally would affect the existing
successful bilingual and omitted-clause controls.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedCzechModel parakeet-tdt-v3-int8 -e routedCzechEndingAudit true -e routedCzechReplayModel orukeet-v0-1-0-int8 -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

##### Comparing the exact Orukeet ending retry

On 3 December 2026 the Huawei YAL-L21 ran the [omitted-clause regression](#recovering-an-omitted-orukeet-suffix)
offline, on USB, and replayed the pinned `files/parakeet-cs.wav` at +10 dB
through the built-in speaker and microphone. The speaker volume was 10 of 15.
The probe compares each original capture with and without recovery. When a
retry returns text, it also sets just those samples to zero in an equal-length
copy and decodes that copy with recovery off. The log records sample ranges
and word counts. The captured PCM and recognized text stay in phone memory.

With an 800 ms hold after playback, Orukeet's primary decode of all 202,560
samples matched all 11 Czech words. Its ending retry decoded samples
`[149120, 202560)` and appended nine words, none present in the primary
transcript. Muting the retry interval still produced all 11 correct words in
the primary decode. The other four captures, with holds of 0, 1,600, 3,200
and 6,400 ms, had 10, 10, 3 and 11 word edits with recovery on or off on the
normal speech ranges. The full 3,200 ms capture also triggered an empty retry.
An earlier run with five immediate stops had one or two word edits per
capture and produced no nonempty retry.

On the Czech-to-English positive control, the ending retry decoded samples
`[104320, 200960)` and reduced the edits from 18 to 5. Muting the interval
left the primary transcript unchanged there too. A successful mask check
therefore cannot distinguish omitted speech from extra words. The prior
retry is reproduced for one new microphone capture. The cause within that
audio and a guard that retains real speech remain unverified.

Stage the same pinned WAVs as the omitted-clause test and include the Czech
playback fixture to run the microphone comparison. JUnit passed in 118.418 s.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetTailRecovery true -e orukeetTailAcousticEvidence true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#orukeetRecoversAnOmittedClauseWithoutAnInsertedPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

A follow-up on the same offline Huawei recorded eight new takes, four with
an 800 ms hold. It rescored each nonempty retry interval with fresh Silero
state at original and 16× gain. With original gain these were the positions
of the last token and the inclusive end of the last window scoring at least
0.50, measured from the start of the retry at 16 kHz.

| Input | Word edits before and after the retry | Last token sample | Last active sample |
| --- | ---: | ---: | ---: |
| Pinned Czech-to-English control | 18 to 5 | 81,920 | 96,639 |
| Microphone, 800 ms hold, take 7 | 6 to 11 | 35,840 | 24,063 |
| Microphone, 6,400 ms hold, take 8 | 11 to 16 | 110,079 | 113,151 |

The first unwanted retry placed its last token 736 ms after the last voiced
window. The second showed a long run of high scores and placed its last token
within the detected voice activity. The first result gives a case for testing
whether nearby voice activity supports the last token. The source of the
activity in the second take remains unknown. The microphone
run passed in 171.099 s. For the extended diagnostic, also stage the pinned
`files/parakeet-en.wav` to supply a short spoken ending at one-sixteenth gain.

A second offline run tested a fresh Silero pass over up to 500 ms on either
side of the final retry token. On the full-gain bilingual control the probe
kept the retry and its five word edits. At 75% gain the current recognizer
selected no ending retry and still had 18 edits. The one-sixteenth-gain
spoken ending passed the existing speech check on its own. This is a VAD
control and does not establish that the candidate preserves a quiet retry.

Eight new microphone takes produced no nonempty ending retry. Four supplied
candidate ranges. Three reached ASR and returned no words, and one returned
no decode result. The first primary decode had three edits. The other seven had
11 each, so the primary recognition errors in those captures arose before
the proposed check. The candidate therefore passed the positive control and
has no paired result for a harmful retry. The run passed in 161.015 s. Both
device runs verified restoration of app APKs and settings hashes.

The [paired Czech capture audit](#comparing-the-same-czech-samples-before-and-after-trimming)
then ran on the same offline Huawei with USB connected. The test decoded
the source WAV, the digital buffer sent to the speaker at +10 dB, and four
shared microphone captures. During an active capture, Android audio policy
reported the built-in microphone with `VOICE_RECOGNITION` as its source.

| Complete input | Orukeet edits | Nemotron edits |
| --- | ---: | ---: |
| Source WAV | 0 | 2 |
| Digital playback buffer | 0 | 2 |
| Microphone, take 1 | 2 | 4 |
| Microphone, take 2 | 11 | 5 |
| Microphone, take 3 | 11 | 11 |
| Microphone, take 4 | 11 | 9 |

Each input used the same 11-word reference. The gate kept the complete
microphone recording in all four cases, and replaying each of those ranges
gave the same edit count as decoding it full. Orukeet also had the same
edit counts with pause splitting and omission recovery disabled. These
captures already degraded in the speaker-to-microphone path. This test
cannot separate speaker distortion, recording processing and ambient sound.
JUnit completed in 143.464 s with the digital control passing. Loaded-model
decode times for the four full microphone captures ranged from 1.25 to 2.08 s
for Orukeet and 5.86 to 5.91 s for Nemotron. The times exclude recording and
model setup.

##### Confirming speech before Orukeet's first pause

An audible sound before speech can satisfy the energy threshold and create
a separate decode. If a pause proposes a first segment of up to 20 seconds,
Orukeet checks it with the bundled Silero model. If the check finds no speech,
Orukeet decodes the first two segments together, retaining every sample and
the 20-second chunk limit. If VAD cannot complete the check, it keeps the
original split.

On the offline Huawei YAL-L21, the pinned ESC-50 snoring clip followed by
1.3 seconds of silence and the pinned Czech WAV reproduced one error in
the last word. On identical PCM, the speech check merged the initial split
and retained all 11 words. The check fixed both repetitions with omission
recovery disabled. The ordinary recognition call also matched the reference.
Across ten noise cases, clean Czech, English to Czech, and repeated Czech,
the other twelve cases kept their word-edit counts. The two speech-join
controls retained two decodes. The mixed control matched all 28 words.
The separate constant-offset probe passed in both language orders with one
edit in 28 words, both with and without the offset.

Two repetitions per case yielded 42.58 s versus 45.49 s total wall time and
85.60 s versus 89.00 s process CPU. The five merged cases added 264 ms of
wall time per replay on average. These results time inference with the model
already loaded. They leave live-preview latency, the earlier microphone
failures, and unplugged power open.

Use the inputs and SHA-256 values in
`RecognitionModelInstrumentedTest.comparesOrukeetPauseDecodingWithLeadingNoise`.
Convert the [pinned ESC-50 WAVs](https://github.com/karolpiczak/ESC-50/tree/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6/audio)
to 16 kHz mono PCM16 as above and stage them under `files/orukeet-leading`.
The test scales each noise prefix to a peak of 0.20.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetLeadingNoise true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#comparesOrukeetPauseDecodingWithLeadingNoise' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Preview 61 Czech and English power diagnostic

The Preview 61 source build at `c1e98e5` ran the 14-stage comparison above
on Huawei YAL-L21 with no default network, Gboard, and speaker volume
10 of 15. It used Zipformer for direct and routed English, and VoxLingua
with Parakeet TDT v3 for routed Czech. Live preview was enabled and
text cleanup was disabled. The debug app and test APK SHA-256 values were
`17d626b7533ed694283479c3608bb8477e5a816ed0474cd08d298b2e4e9c0201` and
`0c4436506c234860e103959d7e5501ccb47bf2a011719938cca77047c6354228`.

The first round verified the speech and detector files, matched all 17
English words in both dictations, and selected the assigned Czech model.
The Czech recording had one edit in 11 words, at the end of the sentence.
Undo restored the text and caret after each dictation. The first seven
stages recorded 40 current readings each.

| Workload, first round | Process CPU per 20 s | Stop to confirmed editor insertion |
| --- | ---: | ---: |
| Paused with the keyboard visible | 108 ms | |
| Ready with the keyboard visible | 119 ms | |
| English speaker control | 175 ms | |
| Direct English, Zipformer | 3,878 ms | 500 ms |
| Routed English, Zipformer | 4,206 ms | 952 ms |
| Czech speaker control | 154 ms | |
| Routed Czech, Parakeet TDT v3 | 9,164 ms | 7,146 ms |

On the next Czech take Parakeet reached the editor with two edits and
an incorrect last word. The test stopped at the one-edit accuracy limit.
Run `14682cd9-b508-4fb7-934f-7655029690e8` ended with
`event=invalid battery_only=false stages=7`. These rows are provisional.
USB supplied power throughout. The energy counter was unsupported, and
the current integral and charge-counter delta disagreed. This run gives
no unplugged power or energy measurement.

#### Matching model-file checks across power stages

Earlier direct and routed stages could use different verification work.
The 60-second in-process cache could make a direct stage hash the speech
model and the next routed stage reuse its verified result, even with the
order reversed in the second round. The historical CPU rows describe the
observed workloads.

A paired run now clears the speech, detector and optional formatter entries
from that cache before each measured dictation. It leaves the system file
cache in its normal state. The repository records the path taken by the
first verification of each model. Each measured dictation must have a
matching `event=full_model_verification for_stage=...` row in the report.
The two English stages in each round must also agree on whether the optional
formatter was verified. The test checks the actual final model and language
in every routed stage, including the English-only comparison.

Both temporary configurations disable fallback. In a first Preview 46 USB
run, switching back from the routed stage restored a saved language-change
fallback into the direct configuration and stopped the run after five stages.
The benchmark now keeps fallback disabled for both arms and restores the
original configuration afterward.

Run `460a6354-09c7-4e58-901d-7040d51b7719` then completed all 14 stages
on the offline Huawei with the pinned speaker clips. The six dictation
stages confirmed full model-file verification, passed the transcript and
Undo checks, and used the assigned model in each routed recording. Horizon
was absent. Process CPU per 20-second stage was as follows.

| Workload | Round 1 | Round 2 |
| --- | ---: | ---: |
| Paused with the keyboard visible | 110 ms | 99 ms |
| Ready with the keyboard visible | 110 ms | 97 ms |
| Direct English, Zipformer | 3,851 ms | 3,666 ms |
| Routed English, Zipformer | 4,089 ms | 3,745 ms |
| Routed Czech, Parakeet TDT v3 | 8,476 ms | 8,285 ms |

The paired English stages took 563 and 606 ms from Stop to the editor
in direct mode, and 955 and 868 ms with routing. The debug app APK
SHA-256 was `15e6b8d3f39e6e5ba8b0e1aee72843cb917955fe8979a6f514ed022fde6cdfde`.
The test APK SHA-256 was
`18e2d25454ae9fbee9f18765088a6bf30d9cddf5537da2084dd8c31b9d3d3932`.

USB supplied power throughout. The summed current integral was +9.326 µAh
and the charge counter changes summed to −10,000 µAh. The energy counter
was unsupported. These readings give no usable estimate of unplugged
consumption.

The final test APK also completed both orders of the eight-stage
English-only comparison on the same offline Huawei
(`c020ebfd-d0c2-417d-8937-4e074a7f13c9`). All four dictations confirmed
full file verification and passed the transcript and Undo checks. Both
routed clips selected English Zipformer. Direct stages used 3,917 and
3,607 ms of process CPU, and routed stages used 4,018 and 3,903 ms.
Stop to editor took 568 and 501 ms directly and 826 and 814 ms with
routing. Horizon was absent in this run as well. Android reported
USB power and `NOT_CHARGING` throughout. The test APK SHA-256 was
`b8f68b77e2613ea2252e95180582fc232a9cd94c757a6dec7dd5f91f17dbb059`.

The same eight-stage comparison with the pinned Horizon model and tokenizer
installed completed on the offline Huawei in run
`b1856716-6d49-4fe3-9fe3-cd6f32cbd41d`. All four dictations verified both
Zipformer and Horizon from their files, matched the reference words and
passed Undo. The two routed recordings also verified VoxLingua and selected
English Zipformer. The report proves which files were verified. It does
not count formatter inference calls or check punctuation.

| Workload, 20 s per stage | Process CPU, rounds 1 / 2 | Stop to editor, rounds 1 / 2 |
| --- | ---: | ---: |
| Idle with the keyboard visible | 111 / 110 ms | |
| Speaker playback alone | 188 / 223 ms | |
| Direct English | 6,545 / 6,272 ms | 541 / 528 ms |
| Routed English | 5,763 / 5,773 ms | 926 / 917 ms |

These process timings describe the complete preview and insertion workloads.
They do not isolate formatter inference. Android reported USB power and
`NOT_CHARGING`. The current integral summed to −1.514 µAh and the charge
counter rose by 1,000 µAh. The energy counter was unsupported.
The debug APK SHA-256 was
`32407786fcd0996c6c3b63bc5d1617fcdac91edbc4a781444d1e7c7e09642604`.
The test APK SHA-256 was
`fb5681009dbd44b24e1bf474747c54311d1c42c13733a5bfef4a192f9140cc1c`.

#### Measuring recent model-file verification

Add `-e powerOverlayRecentVerification true` to a paired direct and routed
command above. Before each dictation stage, the test verifies the participating
installed model files outside the measured window. The recognizer still opens
normally. The test observes the first verification of each model used during
actual dictation and requires reuse. It keeps the original playback, route,
transcript and Undo assertions. This measures a stage with a recent file
verification, without including the earlier verification's CPU or energy.

A completed bilingual report uses `cache/floating-dictation-bilingual-recent-power.txt`
over USB or `cache/floating-dictation-bilingual-recent-discharge.txt` for an
unplugged run. Each of the six dictation stages has an
`event=recent_model_verification for_stage=...` record. The original mode
continues to require `event=full_model_verification` and saves a separate report.

On the Preview 67 source build (`a2715f8`), the Huawei YAL-L21 completed all
14 stages with recent verification, Gboard, no default network and volume
10 of 15. Run `20459252-e7da-490d-8a32-bfe70118c8e3` saved indices 1 through
14 and six matching verification records. The English stages used
Zipformer and matched all 17 reference words per recording. VoxLingua
routed both Czech recordings to Orukeet. They had one and zero edits in
11 words, with both boundary words correct on both. All six dictations
passed Undo. Horizon was absent.

| Workload, 20 s per stage | Process CPU, rounds 1 / 2 | Stop to editor, rounds 1 / 2 |
| --- | ---: | ---: |
| Paused with the keyboard visible | 112 / 111 ms | |
| Ready with the keyboard visible | 125 / 89 ms | |
| English speaker control | 195 / 134 ms | |
| Direct English, Zipformer | 3,867 / 3,506 ms | 579 / 518 ms |
| Routed English, Zipformer | 3,908 / 3,907 ms | 947 / 847 ms |
| Czech speaker control | 210 / 131 ms | |
| Routed Czech, Orukeet | 8,409 / 7,545 ms | 1,953 / 2,122 ms |

Every stage reported USB power and `battery_only=false`, including after
Android changed from charging to not charging. Gauge coverage was
19,599 to 19,633 ms per stage. The current integral summed to −0.601 µAh
and the charge counter deltas to +2,000 µAh. The readings disagree and
the energy property was unsupported. The CPU times include test code.
The debug app and test APK SHA-256 values were respectively
`a37339d75a92711c28144cb10a00c31720aa399ef0673832867cf3dcda9b5dd9`
and `6e222c3375595f1074ddc4b3d6945cb7dc228e8f90b6e7e7bb27a3b6f95bad3c`.

The same app and fixtures then completed all 14 stages with full verification
in run `5f159709-5659-4993-bf12-10050d7d6a71`. All six expected verification
records were present. Both Czech clips had one edit and both boundary words
were correct. All four English clips matched 17 words and each of the six
dictations passed Undo. In the two rounds, ready idle used 107 and 96 ms CPU
per 20 s. Direct Zipformer used 4,078 and 3,584 ms CPU with 508 and 577 ms
from Stop to the editor. Routed Zipformer used 4,018 and 3,968 ms CPU with
953 and 823 ms from Stop. Routed Orukeet used 8,144 and 8,924 ms CPU with
2,559 and 1,711 ms from Stop. The two file-verification modes ran in separate
sequential USB runs. The timings describe whole workloads on those captures.
Every full-verification stage reported USB power and `NOT_CHARGING`.
Gauge coverage was 19,598 to 19,625 ms per stage. The current integral
and charge counter deltas again disagreed (−2.127 µAh and +2,000 µAh).
The test APK SHA-256 was
`f5849e6aa53084b43d7dd4f6ee8b36133ebcf994efb67ada7e4dc085c58f30fc`.

#### Preview 74 keyboard idle and routed dictation on Huawei

The Preview 74 source build at `2e56c83` completed all 14 stages on
Huawei YAL-L21. The keyboard was open, live preview was enabled, and
cleanup was off. The phone played both pinned fixtures through its
speaker at media volume 10/15 and captured them with its microphone.
The benchmark used recent model-file verification outside the measured
stages. The device had no default network.

VoxLingua selected Zipformer for both routed English recordings and
Parakeet v3 for both routed Czech recordings. All four English
dictations matched the 17-word fixture. Both Czech dictations matched
all 11 words. All six restored the original editor and caret with Undo.

| Workload, 20 s per stage | Process CPU, rounds 1 / 2 | Stop to confirmed editor insertion, rounds 1 / 2 |
| --- | ---: | ---: |
| Paused with the keyboard open | 187 / 92 ms | |
| Ready with the keyboard open | 136 / 95 ms | |
| English speaker control | 189 / 107 ms | |
| Direct English, Zipformer | 3,889 / 3,571 ms | 506 / 454 ms |
| Routed English, Zipformer | 4,118 / 3,808 ms | 1,052 / 875 ms |
| Czech speaker control | 150 / 152 ms | |
| Routed Czech, Parakeet v3 | 6,852 / 7,347 ms | 2,550 / 2,712 ms |

JUnit completed in 285.579 s. The saved report for
`0df2ad25-b724-4cab-8cf6-a2d709780763` contained indices 1 through 14,
the reversed second round, six timing records and six expected
verification records. The terminal record reported
`event=completed battery_only=false stages=14`. The route and Czech
transcript checks were observed while the test ran. The final logcat
read had already dropped some of the earlier rows.

Process CPU includes instrumentation. This measures keyboard-ready
idle and dictation through the editor, with one public playback fixture
per language. Every stage showed USB power and `NOT_CHARGING`. Current
coverage ranged from 19,599 to 19,632 ms per stage. The summed current
integral was −1.998 µAh and the charge counter deltas summed to +2,000 µAh.
The energy counter was unsupported in every stage. These readings leave
unplugged energy consumption and gauge calibration open.

Reproduce the recent-verification power command above with
`powerOverlayCompareCzechModel parakeet-tdt-v3-int8`. The app and test APK
SHA-256 values were
`2e0c04ecfcaab33c62226bd144573b9fbfb502f412d99aec6dbcbd3189811143`
and `c0f41ada6755a5b58fe8399c76a226c7064ae7d96f5803a47c0b59b240e92255`.
The original APKs, preference files, accessibility, network and volume
settings were restored and verified.

#### Preview 75 saved routing and editor evidence

The same offline Huawei keyboard benchmark completed in 285.367 s with
Preview 75 app source at `218730e`. The app and instrumentation APK
SHA-256 values were
`774459f0cbf6f72aa0d3d3862eb42b605a680e03b2eab780579c91f83bf4f201`
and `05ab8588618a6c73cbc6404f000cef1501d0259ae8c102e93f5f7b3a7aecabf6`.

The retrieved report for `df5c810b-9b35-41f6-98ff-b744c62ee2b3` alone
contained all 14 stages in the expected order, six timing and verification
rows each, and the following results. All 90 reference words matched.
Each timing row confirmed Undo restored the editor and caret. The model
column comes from the four saved `verified_route` rows for routed stages
and from the verified direct model configuration for stages 4 and 11.

| Stage | Language | Model | Word edits | Stop to insertion |
| ---: | --- | --- | ---: | ---: |
| 4 | en | Zipformer, direct | 0 / 17 | 581 ms |
| 5 | en | Zipformer, routed | 0 / 17 | 954 ms |
| 7 | cs | Parakeet v3, routed | 0 / 11 | 2,922 ms |
| 8 | cs | Parakeet v3, routed | 0 / 11 | 2,552 ms |
| 10 | en | Zipformer, routed | 0 / 17 | 931 ms |
| 11 | en | Zipformer, direct | 0 / 17 | 463 ms |

An independent review checked the saved report against the benchmark source.
Validation used the saved report without logcat. Removing a route,
transcript or Undo timing row from a copy caused the completeness check
to fail. The report contained scalar results without the transcript.
Per 20-second stage, paused keyboard idle used 193 and 90 ms of process
CPU. Ready keyboard idle used 130 and 102 ms. Process CPU includes
instrumentation and report preparation.

Every stage started and ended on USB power with Android reporting
`NOT_CHARGING`. Current measurement coverage was 19,602 to 19,634 ms per
stage. The current integral summed to −1.941 µAh. The charge counter
increased by 2,000 µAh. The energy counter was unsupported in every stage.
The report ends with `event=completed battery_only=false stages=14`.
Unplugged battery consumption remains unverified. The original APKs,
preference files, accessibility, network and volume settings were verified
after restoration.

#### Local routes with Wi-Fi available on Huawei

The debug app at `c526c61` passed two acoustic manual selections in an
external editor with no default network at nine checks. The Models screen
selected Orukeet and then Zipformer. Each recording verified only the
selected recognizer, inserted all 17 reference words after `Before` and
restored the original text and caret with Undo. JUnit took 17.153 s.

The bilingual overlay run `f134ab75-da2c-4dd7-bea1-8f0c28f92788` completed
both orders and all 14 stages in 284.951 s. The phone played both public
fixtures through its speaker at 10 of 15 and recorded them with its
microphone. Live preview was on. Cloud profiles and cleanup were off.
VoxLingua selected English Zipformer and Czech Parakeet v3 both times
per language. Six dictations passed Undo and the recent model verification
checks. All 68 English reference words matched. One of the 22 Czech reference
words differed, at the end of the second Czech recording.

| Workload, 20 s per stage | Process CPU, rounds 1 / 2 | Stop to insertion, rounds 1 / 2 |
| --- | ---: | ---: |
| Paused with the keyboard open | 193 / 101 ms | |
| Ready with the keyboard open | 153 / 117 ms | |
| English speaker control | 191 / 123 ms | |
| Direct English, Zipformer | 3,832 / 3,605 ms | 512 / 484 ms |
| Routed English, Zipformer | 3,992 / 3,964 ms | 906 / 811 ms |
| Czech speaker control | 147 / 159 ms | |
| Routed Czech, Parakeet v3 | 7,493 / 7,074 ms | 2,899 / 2,511 ms |

All 112 connectivity checks observed validated Wi-Fi as the default network.
The same completed report recorded zero transmitted and received bytes for
the app UID. The device reported USB power at both boundaries of each stage.
Process CPU includes instrumentation. This run measures neither unplugged
battery consumption nor recognition accuracy across speakers.

Use the [acoustic manual selections command](#selecting-models-and-dictating-in-a-separate-app)
with `manualModelsMicrophone true` for the first check. Use the recent
bilingual power command with `powerOverlayAssertLocalTraffic true` and
validated Wi-Fi for the second. Its report is
`cache/floating-dictation-bilingual-recent-local-power.txt`.
A back-to-back setup left the accessibility service in Binding before
any measured stage. Reinstalling the same debug APKs with the service off
and starting the routing case separately resolved the setup failure.
Both original APKs, settings file hashes, accessibility, network toggles
and media volume were verified after restoration.

The app and test APK SHA-256 values were respectively
`f4a7284b8c404d2d3a8dc586b4220305d56c30d788a15f58ebd40e7771fbc027`
and `20970da2bcbc4ff7cfc9040ff6fba8fc104643a9c2094fcfbf3111920ebb4695`.

#### Preview 91 offline routing and keyboard CPU on Huawei

The Preview 91 source at `bea5da408d12e217ab236aa4fb5a2bcbfe4d6f04`
completed all 14 stages on Huawei YAL-L21 in 285.207 s. Gboard was open,
live preview was enabled, and cloud profiles and cleanup were off.
The phone played the pinned English and Czech clips through its speaker
at media volume 10/15 and captured them with its microphone. The phone had
no default network. Android recorded zero sent and received bytes for
the app UID during the run.

VoxLingua selected Zipformer for both routed English recordings and
Orukeet for both routed Czech recordings. All four English recordings
matched 17 normalized words each and both Czech recordings matched 11
each. Undo restored the text and caret after each of the six insertions.

| Workload, 20 s per stage | Process CPU, rounds 1 / 2 | Stop to confirmed editor insertion, rounds 1 / 2 |
| --- | ---: | ---: |
| Paused with the keyboard open | 177 / 90 ms | |
| Ready with the keyboard open | 132 / 119 ms | |
| English speaker control | 158 / 114 ms | |
| Direct English, Zipformer | 3,917 / 3,661 ms | 598 / 537 ms |
| Routed English, Zipformer | 3,922 / 3,809 ms | 1,087 / 851 ms |
| Czech speaker control | 161 / 135 ms | |
| Routed Czech, Orukeet | 8,694 / 8,708 ms | 1,829 / 1,903 ms |

Process CPU includes instrumentation. Recent file verification ran before
the measured stages. The test confirmed reuse of that verification during
each dictation. The English clip was shorter than the Czech clip.

Use the [paired bilingual command](#measuring-two-different-language-routes-in-the-same-keyboard-run)
with `-e powerOverlayRecentVerification true` and
`-e powerOverlayAssertLocalTraffic true`. The report is
`cache/floating-dictation-bilingual-recent-local-power.txt`.
The report checker accepted run `89ce547e-a50d-4b47-875d-39bb193f0eb3`
with `--usb-diagnostic` and rejected it in battery mode. All stages
reported USB power. Current coverage ranged from 19,598 to 19,625 ms per
stage. The current integral summed to +7.692 µAh and the charge counter
fell by 9,000 µAh. The energy property was unsupported. Unplugged
consumption remains unmeasured.

The debug app and test APK SHA-256 values were respectively
`f24e231cc899fa7f9c803cec0d1f2fa2e20eb351b6cfabd8ccf5e737d554fd26`
and `29894c247ab0168a3863993c0bba744c47d3bfeb16873b480a56ced8c0b91f10`.

The same APKs passed the [manual model selection test](#selecting-models-and-dictating-in-a-separate-app)
with `-e manualModelsAfterWord true` and `-e manualModelsMicrophone true`
in 22.531 s. It selected Orukeet, then Zipformer, then Orukeet in Models.
Each recording used the hardware microphone with the same public English
clip and no default network. Each verified only the selected model,
inserted all 17 normalized words after `Before`, and restored the field
and caret with Undo. The original APKs, preference file hashes,
accessibility settings, Wi-Fi and media volume matched after restoration.

#### Preview 104 microphone routing and keyboard CPU on Huawei

Two acoustic runs used the Preview 104 app source on Huawei YAL-L21 with
USB connected, Gboard open, and no active default network. The test played
the pinned English and Czech clips through the phone speaker at volume
10/15 and recorded them with the hardware microphone. Recent verification
was primed for both runs. The Czech recordings were separate microphone
takes of the same fixture.

With FastConformer assigned to Czech, run
`b38cff09-dc44-4b3f-bc6a-700fa32aa5a0` passed all fourteen stages. The four
English recordings matched all 17 words each. Both Czech recordings matched
all 11 words. The four routed takes selected the assigned Zipformer or
FastConformer model, and Undo restored the text and caret after all six
insertions. Android recorded zero sent and received bytes for the app UID.

| Workload, 20 s each | Process CPU, rounds 1 / 2 | Stop to accepted editor text, rounds 1 / 2 |
| --- | ---: | ---: |
| Dictation paused, keyboard open | 169 / 100 ms | |
| Dictation ready, keyboard open | 141 / 110 ms | |
| English playback only | 158 / 111 ms | |
| Direct English, Zipformer | 3,759 / 3,592 ms | 568 / 506 ms |
| Routed English, Zipformer | 3,882 / 3,880 ms | 882 / 845 ms |
| Czech playback only | 130 / 149 ms | |
| Routed Czech, FastConformer | 3,763 / 3,885 ms | 1,029 / 1,127 ms |

With Orukeet assigned to Czech, run
`93f5ad8a-2d4d-4d35-a276-5e08db7f111e` recorded seven complete stages. The
first Czech take took 8,588 ms of process CPU in its 20-second stage and
1,946 ms from Stop to insertion, with one edit in 11 words. On the second
take, the short preview window labeled the speech `ja`. The longer preview
and Stop checks recovered `cs` and selected Orukeet. The insertion had two
edits in 11 words, including the final word, above the one-edit limit. The
run recorded `event=invalid` and has no complete second round for comparison.

A separate focused audit replayed the same three new microphone captures
through the recognizers after each editor insertion. Orukeet reproduced
the inserted words with three, one, and one edits. Starting 20 ms earlier
reduced the first take to one edit but changed the previously correct last
word on both other takes. Full-recording Orukeet had one, two, and one edits.
FastConformer made three, five, and seven edits when given Orukeet's original
spans. The audit failed the editor criteria. These replays separate the
decode behavior from differences between microphone takes. FastConformer's
separate diagnostic used its normal production bounds.

The checker accepted the complete FastConformer report as a USB diagnostic
with at least 98.0% current coverage. The gauge reported a sampled current
integral of +8.151 µAh and charge counter change of −9,000 µAh. Those
measurements disagree while the phone is connected to USB. Process CPU
includes the test in the app process. Physical battery discharge and gauge
calibration remain unverified.

Use the [paired bilingual command](#measuring-two-different-language-routes-in-the-same-keyboard-run)
with `-e powerOverlayRecentVerification true` and
`-e powerOverlayAssertLocalTraffic true`. Select
`fastconformer-cs-ctc-int8` or `orukeet-v0-1-0-int8` with
`powerOverlayCompareCzechModel`.
For the focused audit, use
`FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone`
with `-e routedOverlay true -e routedCzechEndingAudit true`,
`-e routedCzechModel orukeet-v0-1-0-int8`, and
`-e routedCzechReplayModel fastconformer-cs-ctc-int8`.

#### Preview 118 microphone routing and keyboard CPU on Huawei

The Preview 118 source at `796f367` completed all 14 stages on Huawei
YAL-L21 with no default network, using the same two public clips and
settings as the Preview 104 FastConformer run above. Run
`58a94d39-f855-421f-ab70-392d30311681` used the speaker and the hardware
microphone. The four English insertions matched 17/17 words and the two
Czech insertions matched 11/11. Each routed take used the expected local
model, Zipformer for English or FastConformer for Czech. Undo restored
the text and caret after all six takes. The app UID reported zero sent
and received bytes. The device harness verified restoration of both
installed APKs and settings after the run.

| Workload, 20 s each | Process CPU, rounds 1 / 2 | Stop to accepted editor text, rounds 1 / 2 |
| --- | ---: | ---: |
| Dictation paused, keyboard open | 175 / 105 ms | |
| Dictation ready, keyboard open | 119 / 96 ms | |
| English playback only | 183 / 177 ms | |
| Direct English, Zipformer | 3,967 / 3,445 ms | 552 / 567 ms |
| Routed English, Zipformer | 3,672 / 3,925 ms | 707 / 877 ms |
| Czech playback only | 200 / 130 ms | |
| Routed Czech, FastConformer | 3,746 / 3,872 ms | 1,139 / 1,173 ms |

The checker verified the report in USB diagnostic mode. The minimum
current coverage rounded to 98.0%. It rejected the same file in battery
mode. All stages recorded USB power and Android's `NOT_CHARGING` status.
The raw sampled current integral was −1.247 device units × h and the
charge counter change was +2,000 µAh. The CPU measurements include the
test in the app process. This run measures no unplugged consumption.

### Automatic fallback for an unmatched language

On the Huawei YAL-L21 with no active network, Whisper Base labeled two Czech
development clips as Slovak and Polish. With fallback off, the Czech and
English routes returned a routing error for both clips. With fallback on,
Orukeet produced the same output as when selected directly in automatic mode.
The clips had three word edits out of 12 and zero out of nine, respectively.
This covers recovery in the native recognition path. It uses prerecorded
audio and does not exercise microphone capture or insertion into an editor.

Use `dev/1081527678450597686.wav` and `dev/10168382795836113523.wav` from the
[pinned FLEURS Czech development archive](https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/cs_cz/audio/dev.tar.gz).
Convert them using the Czech model fixture command and stage them at
`files/routing-fallback-cs.wav` and `files/routing-fallback-cs-pl.wav`.
Install the catalog Whisper Base language detector and Orukeet before running.

```powershell
adb -s DEVICE shell am instrument -w -e routingFallbackCheck true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#unmatchedDetectorCanUseLocalAutomaticRecognizer' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Choosing a separate fallback model

On Huawei YAL-L21 with no active network, the settings test selected Orukeet
in **Choose fallback model** and enabled automatic fallback with Zipformer
as the default. Recreating the activity preserved the chosen detector, routes,
default, and fallback. The Czech and English replays still used their
assigned models.

On the clipped Czech fixture, VoxLingua selected Slovak again. The separate
Orukeet fallback with Zipformer as the default returned exactly the same
result as direct Orukeet on identical samples. With fallback off, the
unmatched language produced a routing error.

A separate speaker-to-microphone test left only the English route configured.
It used Moonshine Tiny English as the direct model and Orukeet as the
explicit fallback. The Czech recording reached the editor with one word edit
out of 11. The following English recording matched all 17 words, showed a
live preview, and used the assigned route. Undo restored the editor after
both recordings. Each run restored the saved app settings to their original
hashes. The phone was powered over USB. The APK SHA-256 was
`e235c27f360ead7a11c2006d49b70b59670815fc7c980672aa9dfc667ad4eea1`.

Use the same pinned WAVs, installed models, permissions and Huawei service
setup as the [floating microphone routing test](#czech-and-english-routing-through-the-floating-microphone).

```powershell
adb -s DEVICE shell am instrument -w -e unmatchedOverlayFallback true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#recoversAnUnmatchedRouteWithTheSeparateFallback' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### FLEURS validation clips and quiet speech on Huawei

The Huawei YAL-L21 (Android 10) used debug APK SHA-256
`f37530e855c814b175e1c8135071f3d1aa7de828c0c66579337ca205592171fc`
with no default network. The test ran `SpeechGate` and the production final
recognition path on the 30 WAVs. Routing used VoxLingua with Czech assigned to
Orukeet and English to Zipformer. Automatic fallback was off. The comparison
used Orukeet directly with no language hint.

The original audio passed the voice gate in all 12 Czech, five of 12 English,
and five of six Slovak cases. The rejected English audio comprised six female
and one male clip. Each of the eight rejected clips passed the gate when the
test replayed it at 16× amplitude, about +24 dB. VoxLingua routed all Czech
and English clips that reached it correctly and labeled all six evaluated
Slovak clips as Slovak. None of the Slovak clips went to a recognizer.

| Audio reaching the recognizer | Orukeet directly | With language routing |
| --- | ---: | ---: |
| Czech, original, 12 clips | 17 / 177 word edits (9.60%) | 17 / 177 (9.60%) |
| English, original, five clips | 6 / 94 (6.38%) | 15 / 94 (15.96%) |
| English, boosted, seven clips | 9 / 158 (5.70%) | 35 / 158 (22.15%) |

Word edits ignore case and punctuation. For accepted clips the median final
recognition time was 4.05 s direct and 4.52 s routed in Czech. Across both
English input levels it was 4.11 s direct and 2.88 s routed. The timer includes
model verification and initialization and starts after the speech gate. The
test always ran routing first and used no preview, so these times do not
compare warmed live sessions. Amplification was a diagnostic step in the
test. These digital replays do not measure microphone gain, background noise
rejection or battery discharge.

A separate decoder run fed the same 12 English WAVs at their original level
directly to `LocalRecognizer`, including silence at the edges. It did not
run the speech gate or the language detector.

| Model | All 12 English clips | Seven quiet clips rejected by the gate |
| --- | ---: | ---: |
| Orukeet | 23 / 252 word edits (9.13%) | 17 / 158 (10.76%) |
| Zipformer | 161 / 252 (63.89%) | 145 / 158 (91.77%) |

Both models completed all 12 clips. The 104.62 s of audio took 10.51 s to
decode with Orukeet loaded and 11.69 s with Zipformer loaded. Parakeet Unified
returned no words for the first 7.80 s clip after 54.06 s and matched the
25-word reference for the second 9.90 s clip after 68.41 s. The optional
decoder benchmark was stopped after those two Parakeet cases. It has no
completed Parakeet aggregate. The test used USB power throughout.

Use `dev.tsv` and `audio/dev.tar.gz` from `cs_cz`, `en_us` and `sk_sk` in
the [pinned FLEURS release](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data).
Exclude sentence ID 1530 and keep recordings from 64,000 through 191,999 source
samples. Sort the rows by SHA-256 of the UTF-8 WAV basename. Take the first
12 male Czech rows, six female then six male English rows, and three female
then three male Slovak rows. Keep each sentence ID only once per language,
including across the two gender groups. The pinned Czech development and test
manifests contain only male labels.

Convert to 16 kHz mono PCM using FFmpeg 9.0.2 and the bitexact command from the
model measurements above. Prefix each original basename with `cs-`, `en-`
or `sk-`. In selection order, write `clips.tsv` with language, fixture basename,
gender label, converted WAV SHA-256 and the normalized transcription from
column four of the FLEURS manifest. Use UTF-8 with a final LF. Copy the manifest
and clips into `files/routing-fleurs-validation`. Install Orukeet, Zipformer
and VoxLingua before running.

```powershell
adb -s DEVICE shell am instrument -w -e fleursValidationRouting true -e fleursValidationSha256 494e545df923e160e65abb84359cd42ba766d574d8a5d4987895eb34e8c269d1 -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#compareAutomaticOrukeetAndRoutingOnFleursValidationClips' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaFleursRoute:I '*:S'
```

#### Leading audio in the live VoxLingua window

On the offline USB-powered Huawei YAL-L21, `fleursPrefixLead` replays the
same 30 validation WAVs at their original level. It uses the production
prefix reader with 4,096-sample chunks. The candidate runs detection at
the same point with up to 800 ms of real audio already buffered before
the normal window. Both variants run on one loaded VoxLingua session and
alternate order between recordings.

| Input | Reached detection | Current / with lead |
| --- | ---: | --- |
| Czech | 12/12 | 9/12 / 9/12 selected Czech |
| English | 5/12 | 5/5 / 5/5 selected English |
| Slovak | 5/6 | 5/5 / 5/5 refused by both configured routes |

All 22 label pairs matched exactly. The three Czech misses returned
Slovak, Bosnian and Croatian. The ordinary speech gate rejected seven
English clips and one Slovak clip before detection. Across the 22 pairs,
process CPU was 4.054 s for the current windows and 4.447 s with lead-in.
Wall time was 2.342 s and 2.460 s respectively. These are single-run sums
for loaded detector inference. They exclude verification, gate processing,
the editor and battery discharge. The longer window remains test-only.

The focused test passed in 5.217 s. Add `-e fleursPrefixLead true` to the
validation command above and read `prefix_lead` rows under `SeliaFleursRoute`.
This mode measures the detector prefix in place of transcribing each clip.

For the direct decoder run, use only the 12 English WAVs above. Place them
in `files/asr-benchmark` and write `cases.tsv` in the same clip order with
language, basename, WAV SHA-256, normalized word count and reference.
The manifest SHA-256 is
`4c029356985fa32af7ed2d4c5f7664a6ab9b2b1c4f671c2dabb90bdba1ffc0f8`.

```powershell
adb -s DEVICE shell am instrument -w -e asrBenchmark true -e benchmarkModels orukeet-v0-1-0-int8,zipformer-en-streaming -e benchmarkCases en:12 -e class cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Quiet speech recovery after Stop

Dictation and model trials try the ordinary energy gate first. If it finds
no speech, a lower energy check can admit the recording to the bundled
Silero VAD. The detector scores frames at 16× gain. Six consecutive
512-sample frames must score at least 0.90. It releases its native session
before the app passes confirmed audio to a recognizer. The gain is applied
to captured PCM only after confirmation. Language detection begins near
confirmed speech, even if the recording contains much earlier noise. Live
previews still use the ordinary gate. The bundled INT8 export is 212,860
bytes, SHA-256
`c36d490aff5ab924ca6c7aeec4d8f6bd3d22db6fa17611b9c5b17eae58ac3a20`.
[sherpa-onnx release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models)

On Huawei YAL-L21 with Android 10 and no default network, debug APK SHA-256
`db5fa93fcd9bdabb5f5feacdca5d466c9a78319b17ac613bcd5dcfb7f26ec43c`
recovered all 10 full quiet clips in the calibration corpus and all eight in
the held-out corpus. It rejected all 50 environmental recordings and both
runs of digital silence. The separate 1.5 s Czech excerpt still failed to
trigger recovery. All 71 inputs were below the ordinary gate. For the 18
accepted clips, the recovery stage took a median 37 ms, with a range of
28 to 76 ms. This includes detector initialization and excludes decoding.

The routed recognition check selected Orukeet for Czech (2 word edits of 11)
and Zipformer for English (10 of 25). The model trial using Orukeet produced
two Czech errors and one English error on the same original recordings.
Both recognition paths received quiet PCM from the pinned WAV files. Two
separate editor insertion cases passed on the same build. These checks do
not reproduce a quiet live microphone input or measure discharge off USB.

For reproducible device inputs, use FLEURS development audio at the revision
above and ESC-50 revision `33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6`. Convert
all audio to 16 kHz mono signed 16-bit PCM using FFmpeg 9.0.2. For normalized
inputs, multiply by the ratio of 0.0025 to the maximum 20 ms frame RMS,
where RMS is relative to full scale 32,768. Round each scaled sample to the
nearest integer, ties to even. Write a PCM WAV with a plain 44-byte header.
[ESC-50 source](https://github.com/karolpiczak/ESC-50/tree/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6)

* For noise, use the first basename in each selected fold and category, sorted
  in ascending lexical order. Categories in manifest order are `breathing`,
  `coughing`, `door_wood_knock`, `keyboard_typing`, `laughing`, `mouse_click`,
  `rain`, `vacuum_cleaner`, `washing_machine` and `wind`. Normalize the clips
  and name them `CATEGORY-FOLD.wav`. Use folds 1, 2 and 5 for the calibration
  corpus. Use folds 3 and 4 for the held-out corpus. Add `silence.wav` after
  these rows with 80,000 zero samples and source ID `digital-zero`.
* For the calibration corpus, keep the original level and use English
  WAVs 786465049904960526, 4014098458928768341,
  3811651886093426130, 17938133003986293739, 12256847595142167900,
  7138115560110965584 and 17605417583330616175. Normalize these Czech
  WAVs in order: 9393482181865594846, 6154907395530233505 and
  18305397309811335430. Normalize the first 24,000 samples of the first
  Czech recording separately and save it as `cs-short.wav`.
* For the held-out corpus, normalize English WAVs 9925774476761884993,
  6119070842754110164, 2444568678842868955, 12321487779760710676 and
  17646385371758249908. Normalize Czech WAVs 6890255835726280583,
  6860711092653382086 and
  7207726747038356745.

Name full speech clips `LANGUAGE-ID.wav` and use the numeric IDs as
sources. Use `9393482181865594846-first-1.5s` as the short clip source.
In each folder, write `clips.tsv` in UTF-8 with a final LF and columns
for kind (`noise`, `en` or `cs`), output WAV basename, source filename
or ID, and output WAV SHA-256. Put the calibration and held-out folders at
`files/quiet-corpus` and `files/quiet-holdout`. Install VoxLingua,
Orukeet and Zipformer for the recognition checks.

```powershell
adb -s DEVICE shell am instrument -w -e quietSpeech true -e quietSpeechSha256 2f86b0173430dfd2852c64301782bb87d31008d307ecea542b2b94324d3c3722 -e class cz.localvoice.app.QuietSpeechInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e quietSpeech true -e quietSpeechHoldout true -e quietSpeechSha256 dd1c4a20016685d5d241e667e100a472defd1d7ac20dc47e131caf211a6ed77d -e class cz.localvoice.app.QuietSpeechInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaQuietSpeech:I '*:S'
```

#### Experimental live preview for quiet routed speech

On the offline USB-powered Huawei YAL-L21, the debug replay supplied the
pinned English fixture at 2% of its original amplitude with 500 ms of leading
silence. The ordinary speech gate rejected it. The configuration assigned
English to Zipformer and Czech to Orukeet, with VoxLingua and Live Preview on.
The Preview 2 source build kept the editor unchanged until Stop, then committed
all 17 reference words in 3.013 s. The experimental build showed part of the
quiet sentence in the same editor 6.643 s after Start, before Stop, and
committed all 17 words 2.745 s after Stop. Undo restored the text and caret.

The experiment checks about three seconds of retained audio after a low-energy
onset. If that window fails, a second check can use about six seconds. The
ordinary preview reader continues when neither window yields a usable route.
The accepted quiet preview uses peak-limited gain in a separate buffer. Stop
still chooses a route from captured audio. If
ordinary speech follows, the debug path rechecks the earlier span before
adding it to final decoding. The first prototype showed the quiet preview but
discarded its entire 17-word sentence when a normal-volume sentence followed.
The revised build showed the quiet preview at 6.652 s and committed both
sentences with all 34 words intact 3.603 s after Stop. The later sentence
followed four seconds of silence. Undo restored the original editor.
In the noise control, Silero rejected six seconds of seeded noise and the
editor stayed unchanged until the normal-volume English sample. That sample
showed a preview and committed all 17 words 0.747 s after Stop. The test
restored the field with Undo and verified the original app settings afterward.

These initial replays used the debug APK with SHA-256
`d222f8e5e4ca11d4d7600fe23fb1e6423969806193fa0a339d16c4aecef80823`.
The final recheck now uses the same original sample window that passed VAD
for the preview. It extends gain only until a sustained low-confidence
pause of about 900 ms, with up to 500 ms of context. Continuing the gain
range requires both raw signal energy and VAD confidence. The gain stops
before the ordinary speech range, and later samples stay unchanged.
The check can still amplify background within the retained context.
The experiment is available only through debug instrumentation.

The paired noise-gap replay used the same PCM16 input in the Android editor.
The initial build amplified the middle of the four-second noise interval.
The corrected build preserved all 64,000 noise samples exactly, displayed
quiet speech at 6.678 s from Start and committed both sentences with zero
word edits 3.601 s after Stop. Both builds committed all 34 words and Undo
restored the field and caret. This deterministically tests decoder input.

A separate editor replay configured Czech to use Orukeet with no streaming
route configured. It supplied the pinned Czech WAV at 2% amplitude at the
recorder's own PCM16 read cadence. The previous build gated this preview on
having an installed streaming route, so it did not open a quiet Czech route.
The candidate selected Czech and Orukeet and used the VAD-confirmed opening to
produce a provisional preview. The editor showed the expected Czech words
before Stop at 11.091 s from Start. Stop selected Orukeet from the full
recording, with two word edits on the 11-word reference and a final write
after 4.837 s. Undo restored the text and caret. This and the English acoustic
editor control used APK SHA-256
`24cf433521fdc735288991e5e083cc55bbfba7acaf155503dd416796dda0929a`.
The English control at −21 dB showed text after 5.632 s and matched all 17
words. Both tests ran on Huawei with USB power and no default network.

Both quiet checks use the first detected low-energy onset. Room noise can use
both checks before a later quiet utterance starts. When ordinary speech
follows several quiet phrases, final gain is limited to the confirmed opening.
Later quiet phrases can receive less gain at Stop than in their previews.
The paired Czech replay using the same sample first at 2% amplitude and then
at full amplitude made 12 word edits against a 22-word reference with the
512 ms pause boundary. A trial that checked and amplified additional quiet
spans also made 12 edits and was reverted. The public WAV has a pause of
about 660 ms inside the first sentence. Extending the gain boundary to
896 ms reduced the Czech edits to two but amplified part of the seeded
English noise gap. Requiring raw energy in addition to the VAD score kept
the longer Czech opening and preserved the noise gap.

On debug APK SHA-256
`cb1fe151d0472029af249433a3d2de1f62b93b0f65fe3bf5b9a4a0a6440d93bd`,
the Czech decoder received 84,238 changed quiet samples, up from 37,025 in
the extra-span trial, with the same start at sample 55,680. The editor
showed the expected words at 11.271 s from Start and committed with two
edits at 5.980 s after Stop. The separate English replay again matched all
34 words and preserved all 64,000 noise samples exactly. Undo restored the
original editor and caret in both cases. Both were controlled PCM replays
on the offline Huawei with USB power. The preview remains an instrumentation
experiment.

Stage `files/parakeet-en.wav` and use the same keyboard, permissions and
service setup as the floating-microphone routing tests. Install Moonshine Tiny,
Zipformer, Orukeet and VoxLingua. Add `-e quietRoutedBaseline true` to run
without the experimental preview. Add `-e quietRoutedMixed true` for a later
normal-volume sentence, or `-e quietRoutedNoise true` for the seeded-noise control.
Use `-e quietRoutedGapNoise true` for quiet speech, one second of silence,
four seconds of seeded noise, then the same utterance at normal volume.
Use `-e quietRoutedMicDb -21` on the Huawei at media volume 10 of 15 to play
the pinned English WAV through its speaker and capture it with the service's
microphone. The test requires the quiet English route, visible text before
Stop, committed text, and Undo restoring the field and caret.
Use `-e quietRoutedLanguage cs` with `files/parakeet-cs.wav` to test the
quiet Czech route with Orukeet as the only assigned model. Combine it with
`-e quietRoutedMixed true` to test the transition to normal-volume speech.

```powershell
adb -s DEVICE shell am instrument -w -e quietRoutedOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#previewsQuietSpeechBeforeStopInARoutedEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Quiet microphone loopback on Huawei

On YAL-L21 with Android 10, the two pinned Czech and English clips played
through the built-in speaker at media volume 10 of 15. Android audio policy
showed the app's active `VOICE_RECOGNITION` input patched to the built-in
microphone. There was no default network. The tested debug APK was
`db5fa93fcd9bdabb5f5feacdca5d466c9a78319b17ac613bcd5dcfb7f26ec43c`.
The relative levels below apply to the English source and to the Czech
source boosted by 10 dB. The app compared the ordinary gate with the quiet
fallback, then used VoxLingua to route recognized speech.

| Relative playback | English, Zipformer | Czech, Orukeet |
| --- | --- | --- |
| 0 dB, two runs | 0 of 17 edits in both | 1 of 11 edits in both |
| −12 dB | 0 of 17 edits | 5 of 11 edits |
| −15 dB | 2 of 17 edits | 17 of 11 edits, including insertions |
| −18 dB | 6 of 17 edits | Ordinary gate passed, no configured route selected |
| −21 dB | 17 of 17 edits | No gate passed |
| −24 and −36 dB | No gate passed | No gate passed |

The quiet fallback recovered none of the acoustic inputs missed by the
ordinary gate. At 0 dB, final recognition including verification and
routing took 2.44 to 2.46 s for English and 4.74 to 4.82 s for Czech. In
the wide run, silence failed the ordinary gate. Four tone bursts passed
it even after subtracting the per-frame mean, failed the Silero check, and
produced no Orukeet words. A preliminary run had one positive ambient
control. Its cause was not isolated. This is a speaker-to-microphone test
with USB attached.

In a separate paired run at −15 dB relative to the boosted Czech clip, Orukeet
made 0 word edits on the full digital playback buffer and 2 after energy
trimming. The four full microphone recordings had 11 to 18 edits each.
Trimming those same recordings left 11 to 12 edits each. Nemotron with the
Czech hint made 4 to 6 edits on the full recordings and 5 to 7 on the trimmed
recordings. The microphone signal path already contributed to the loss on
these inputs. The experiment did not isolate the acoustic room, speaker, or
recorder processing from one another.

A later run used debug APK SHA-256
`a0367e4f10e114f975203fa6078decb961698d7807c5353054a18c7c5442a00a`
with the same hardware loopback, USB power and no default network. The test
replayed each microphone recording through the live prefix reader in its
original chunk sizes. At −21 dB, the English prefix passed quiet confirmation
after 49,152 of 83,200 samples. VoxLingua chose English and Zipformer. The
ordinary gate rejected the full recording, and quiet recovery followed by
routing and decoding matched all 17 words. Czech at −21 dB had no live
prefix and its recovered recording had no configured route. Both −24 dB
captures and the silence and tone-burst controls yielded no prefix or final
transcript. At 0 dB the ordinary path matched both reference transcripts.
At −18 dB the ordinary path made two English and 11 Czech word edits.
These observations vary from the earlier run and cover two fixed clips.

In two separate tests, the floating microphone captured the −21 dB English
clip from the Huawei speaker. Android audio policy confirmed the built-in
microphone was active during the repeat. The quiet route selected Zipformer
and the first field text appeared at 5.606 and 5.990 s from Start, with Stop
still visible. The final field had all 17 words at 3.106 and 3.060 s after
Stop. Undo restored the original text and caret in both runs. These tests
and the final noise-gap replay used debug APK SHA-256
`14e6362210972da77ed91e68797344691ca9bf1914f638b8b8dedc33b02ca7eb`.
Spontaneous speech and discharge on battery remain unverified.

The two-window check was also tested on fresh recordings from the same clips
and phone. At −21 dB, the original Czech run rejected the opening. The second
window in the candidate admitted speech after 98,304 samples, but VoxLingua
reported Māori (`mi`), which had no configured route. Both full captures
selected Czech and Orukeet after quiet recovery and made 11 word edits on the
11-word reference. English at −21 dB matched all 17 words in both runs. At
0 dB both languages matched their references in both runs. Silence and tone
bursts yielded no live prefix or final transcript in either run. These
were separate acoustic captures of the same stimulus.
In a separate −21 dB Czech run through the floating microphone itself, the
retry selected Czech and Orukeet. The provisional opening contained text
but the expected Czech phrase was absent before Stop. This run failed the
editor assertion. It used the same APK as the Czech PCM and English acoustic
editor tests above.

Stage the pinned fixtures and models used above, grant microphone access
in Android settings, use the built-in speaker, and disconnect networking.
Add `-e quietAcousticLivePrefix true` to replay the actual microphone
chunks through the experimental prefix reader.

```powershell
adb -s DEVICE shell am instrument -w -e quietAcoustic true -e quietPlaybackDb 0,-12,-24,-36 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#measuresQuietSpeechThroughTheHardwareMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e quietAcoustic true -e quietPlaybackDb 0,-15,-18,-21 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#measuresQuietSpeechThroughTheHardwareMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v brief -s SeliaQuietAcoustic:I '*:S'
adb -s DEVICE shell am instrument -w -e czechCaptureAudit true -e czechRelativePlaybackDb -15 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#compareCzechPlaybackBeforeAndAfterSpeechGate' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I '*:S'
```

The deterministic tail probe scales the pinned Czech fixture to a peak
20 ms RMS of 0.0025 and appends two seconds of seeded noise. The quiet
fallback rejects the noise alone. Appending it extends the decoder range
by 70,720 samples and the VoxLingua range by 56,640 samples. The noisy
Orukeet transcript differed from the clean transcript by two word edits
and retained the final word. A candidate that continued the Silero pass
after speech detection also retained the noise. That candidate was reverted.

```powershell
adb -s DEVICE shell am instrument -w -e quietSpeechTail true -e class 'cz.localvoice.app.QuietSpeechInstrumentedTest#comparesQuietSpeechWithNonSpeechTail' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaQuietSpeech:I '*:S'
```

Raw Silero scores on the same window-aligned splice isolated the effect of
prior speech on the reported noise tail. On the Huawei, each arm used the
same 62 complete 512-sample noise windows. A separate pinned English phrase
served as a later quiet-speech control, using the same normalization. The
table gives the longest consecutive run with confidence at least 0.90.

| Detector history | Noise | Later English speech |
| --- | ---: | ---: |
| Fresh detector | 0 | 45 |
| Immediately after Czech speech | 9 | 58 |
| Reset immediately before the suffix | 0 | 45 |
| After Czech speech and an additional 512 ms of silence | 7 | 58 |

The reset and fresh detector produced identical suffix scores in this
test. Silence alone still exceeded the six-window admission threshold
for the noise tail after Czech speech. This isolates detector history on
the test samples. [sherpa-onnx reset implementation](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/csrc/voice-activity-detector.cc#L146-L156)

```powershell
adb -s DEVICE shell am instrument -w -e quietSpeechHistory true -e class 'cz.localvoice.app.QuietSpeechInstrumentedTest#comparesSileroTailWithFreshAndResetDetector' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaQuietSpeech:I '*:S'
```

Quiet recovery now checks the final six seconds for an energy pause of
at least 512 ms before a possible trailing noise burst. The candidate
burst must be at least one second and its recheck covers at most three
seconds. Silero resets before scoring the burst and before scoring any
part of the pause the trim would discard. A score of 0.25 or higher
vetoes the trim. Exact digital silence can be discarded without a speech
score. The energy gate recomputes the kept prefix and the trim preserves
the original decoder and routing starts. VoxLingua's extra padding stops
before the rejected burst.

On Huawei YAL-L21 with no default network, debug APK SHA-256
`cb14064cc97ecbe237b05b8690f4fa3775b10cc7292ff51e01d61a600fb8b4b6`
produced the clean-control transcript with either a direct noise splice
or the same noise after an added 512 ms pause. The paused decoder input
ended at sample 130,240 instead of 209,152. The actual VoxLingua input
ended at 143,040 instead of 199,680. Both inputs ended at the same sample
as the clean control. The test compared the actual VoxLingua PCM against
the clean control and ran the detector, which selected Czech. The
bilingual control retained the Czech ending and
the full English phrase spoken after the noise. An 875 ms English
continuation also retained its first word. The paused recovery step took
119 ms, compared with 62 ms on the original build. These are individual
quiet-recovery timings before recognition, using pinned digital PCM.
The tail test uses both pinned `parakeet-cs.wav` and `parakeet-en.wav`
fixtures with Orukeet and VoxLingua installed.

The same APK recovered all 18 full quiet-speech recordings in the two
earlier corpora and rejected 50 environmental clips, both silences and
the short Czech excerpt. The corpus manifests matched the recorded
SHA-256 hashes. The Czech and English routing checks again selected
Orukeet and Zipformer, with 2 and 10 word edits respectively. Direct
Orukeet trials had two Czech edits and one English edit.

The saved routing test also passed with the VoxLingua detector on debug
APK `1467f959313f45a694ee416b2f80def69ac2da7281af4c3f02980abf754f994b`.
The default model switches used Orukeet for Czech and Zipformer for English.
After routing was configured and the activity was recreated, the native
fixture replay selected Orukeet, Zipformer, and Orukeet for Czech, English,
and Czech with 1, 0, and 1 word edits respectively. The test restored the
original saved configuration. This check used digital fixtures.

### Local routing of physical microphone recordings

On Huawei YAL-L21 with no active network, the phone played the pinned English
and Czech fixtures through its built-in speaker at media volume 10 of 15. The
foreground app recorded each fixture with its normal `AudioCapture` path.
The test passed the saved-in-memory PCM to the production final recognition
path with the Whisper Base language detector. The app APK SHA-256 was
`68db6bedd79701a3328421250e2f4477deeff1d2cf0ed4cbcb87b81ba6497764`.

| Recording | Model selected | Word edits | Capture end to transcript |
| --- | --- | ---: | ---: |
| English | Zipformer | 0 of 17 | 3.74 s |
| Czech | Orukeet | 1 of 11 | 6.40 s |
| English | Zipformer | 0 of 17 | 3.70 s |

Removing the Czech route made the same microphone recording return a routing
error. Enabling automatic fallback selected Orukeet without a language hint
and produced exactly the original routed result. The routing settings were
supplied by the test in memory. This run measures recognition after Stop.
It does not drive the floating microphone, insert text into an editor or
measure battery discharge.

Use `files/parakeet-en.wav` and `files/parakeet-cs.wav` from the pinned fixture
instructions above. Install Whisper Base for language detection, Zipformer
and Orukeet, grant microphone access in the normal app flow, and use the
built-in speaker at audible media volume.

```powershell
adb -s DEVICE shell am instrument -w -e acousticRouting true -e detectorModel whisper-base-lid -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#microphoneRecordingSwitchesLocalRoutesAndUsesOptInFallback' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Mixed-language speaker loopback on the same build

The separate Orukeet mixed test played the English fixture and then the
10 dB boosted Czech fixture in one continuous capture. Three runs on the same
Huawei failed the Czech phrase check for `rozhodnutí soudu`. The two diagnostic runs also
recorded the Czech fixture alone and decoded the estimated Czech suffix
from the mixed capture using a fresh decoder stream.

| Inserted silence | Decoder segments | Distinct Czech reference words found in the full result | Czech-only capture edits | Cropped Czech suffix edits |
| --- | ---: | ---: | ---: | ---: |
| 1,000 ms | 2 | 0 of 11 | Unmeasured | Unmeasured |
| 1,000 ms | 1 | 7 of 11 | 8 | 4 |
| 1,300 ms | 1 | 0 of 11 | 11 | 14 |

The isolated Czech recording had one edit in the separate routing test.
Cropping the mixed capture did not reliably restore the Czech sentence.
The results do not isolate a defect in the segmentation logic or establish
performance on a human speaker. The app and its microphone permissions were
unchanged during this check. Media volume and Wi-Fi were restored afterward.

```powershell
adb -s DEVICE shell am instrument -w -e acousticLoopback true -e acousticMixed true -e acousticDiagnostics true -e acousticGapMs 1300 -e acousticModel orukeet-v0-1-0-int8 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#phoneMicrophoneCapturesThePublicPhraseFromItsSpeaker' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Recovering an omitted Orukeet opening

The same Huawei replayed both language orders at media volume 10 of 15,
with the supplied English and Czech clips boosted by 10 and 14 dB
respectively. It ran on USB with no default network. With 1,300 ms of
inserted silence, each microphone capture had one edit in 28 words.
The English-first capture passed the Czech phrase check. The
Czech-first capture missed that check despite retaining the clause.

For the Czech-first probe without inserted silence, the test trimmed
each fixture with a 20 ms padding before joining them. In two baseline
captures, Orukeet returned the English part and omitted all 11 Czech
words. In the instrumented baseline the first token started 6.16 s
into the 9.82 s input. Decoding the cropped opening from the same
capture made one Czech word edit.

When Orukeet decodes a recording as one range and emits its first token
at least two seconds in, it can retry the untranscribed opening if it
contains enough activity. The existing suffix takes priority, and
the recognizer still tries at most one omitted range per recording.
Each final-build capture was decoded with and without recovery on the
same recorded PCM. Czech to English went from 11 to two edits and decoded
in 1.58 s. Its Czech phrase assertion still failed. English
to Czech went from 11 to zero edits and decoded in 1.56 s. Both durations
exclude model loading. The earlier suffix recovery test passed with 18
edits before and five after, and the
Czech-only, English-only and synthetic leading-hum controls kept identical
text with recovery on and off. The click-in-pause and offline VoxLingua
routing regressions also passed. These are fixture and speaker loopback
results, with human speech and unplugged measurements still pending.

```powershell
adb -s DEVICE shell am instrument -w -e acousticLoopback true -e acousticMixed true -e acousticDiagnostics true -e acousticGapMs 0 -e acousticCzechFirst true -e acousticEnglishGainDb 10 -e acousticCzechGainDb 14 -e acousticModel orukeet-v0-1-0-int8 -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#phoneMicrophoneCapturesThePublicPhraseFromItsSpeaker' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Both language orders through the floating microphone without inserted silence

The editor test selects direct automatic Orukeet with live preview on. It
trims the pinned clips with 20 ms of padding, applies English and Czech gains
of 10 and 14 dB respectively, and plays the clips back to back. It checks
visible text while Stop is available, verifies both clause openings in order
with at most three edits, and uses Undo to restore the original editor text
and caret. The engine replays the exact final samples and bounds in memory.

On Huawei YAL-L21, the first English-to-Czech capture had two edits in 28
words and failed the exact clause-opening check. On the repeat it passed
with one edit. Czech-to-English passed both times with one edit each.
The editor matched native replay and Undo passed in all four recordings.
Preview took 7.78 to 7.87 s from the Start tap. Insertion took 1.97 to 2.14 s
after Stop. Android showed an active built-in microphone in the second run.
The phone was on USB with no default network.

The digital playback samples gave one edit per order. Turning off omission
recovery on each exact microphone capture increased the count to 11 of 28.
In the repeat, removing the 120 ms safety margin at the recovery boundary
changed neither word-edit counts nor the clause-opening checks in either
order. The production margin stays in use. These paired fixed-fixture
comparisons leave spontaneous speech unverified.

The real editor test with digital PCM injected at the recorder initially
scored 11 edits for Czech-to-English. Replaying the same source outside the
editor isolated the difference to the exact zeros at the edges of the
decode span. The old build scored one edit for unpadded float audio and 12
with padding. The PCM16 versions scored two and 11 respectively. The decoder
retained an opening fragment in the failing PCM16 variant, and its token
timestamps had a 2.16 s interior gap. Edge recovery found no candidate.

An experimental cut of both exact-zero edges made padded and unpadded text
identical in the native probe. Both single-language controls matched their
references. In the editor, the change improved Czech-to-English from 11 to two
edits. English-to-Czech stayed at one edit but lost the expected Czech opening,
which failed the editor check. Cutting just one edge failed to recover the
Czech-to-English input.

```powershell
adb -s DEVICE shell am instrument -w -e continuousBilingualOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#transcribesBothLanguageOrdersWithoutAnInsertedPause' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell am instrument -w -e continuousBilingualFormats true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#comparesContinuousBilingualInputAcrossCaptureFormats' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For the controlled editor path, add `-e routedPcmReplay true` to the first
command. This mode supplies the pinned PCM to the running recorder callback.
The format parity check is an opt-in regression probe for the current failure.
Add `-e continuousBilingualProbeEdges true` to the second command to compare
the same quantized audio with neither edge, one edge, and both edges cut.

On the Preview 91 debug APKs listed in the [Huawei routing check](#preview-91-offline-routing-and-keyboard-cpu-on-huawei),
both orders passed through the physical microphone and editor in one
54.838 s test run. The two captures matched both expected clause openings,
and the editor matched a native replay of the exact captured samples and
decode span. Undo restored the text and caret in both takes.

| Language order | Editor word edits out of 28 | Same capture with omission recovery off | Stop to Ready |
| --- | ---: | ---: | ---: |
| English, then Czech | 1 | 11 | 2.047 s |
| Czech, then English | 2 | 11 | 1.940 s |

This run used the same pinned clips, no default network and USB power.
The original APKs, app preferences, accessibility state, Wi-Fi and media
volume matched after the cleanup and bilingual tests.

#### Recovering a voiced gap in the final Orukeet transcript

The final Orukeet decoder can retry a single unsplit segment with exact
zero samples on both edges. It keeps the existing edge-recovery path as
the first choice. The new retry requires a gap of at least two seconds
between consecutive token timestamps, enough audio energy inside the
gap, and valid Silero speech confirmation. The retry may use the existing
edge recovery once. It can insert one interior block between matching
word sequences. The surrounding words determine the insertion point.
The original text stays intact and an exact repeat of neighboring words
is rejected. Live previews keep their existing path.

On the Huawei, a paired check with 11 quantized inputs reproduced 11 word
edits in 28 words for Czech-to-English and reduced that count to two.
It retained both clause openings in order. The case took 0.996 s and one
native decode with the baseline, and 2.533 s and three decodes with the
retry. Both timings exclude model loading. The ten controls kept
the exact transcript, language result and number of native decodes.
They included the reverse order, recordings with a 1.3-second pause,
and monolingual samples. The separate format probe still failed on the
padded, unquantized Czech-to-English input with 12 word edits. The
Android recorder supplies PCM16.

The floating-microphone test also passed in both playback orders on the
Huawei. With PCM injected at the recorder callback, the restored Czech-to-English
text had two edits in 28 words. The built-in speaker and microphone run had
one edit for English-to-Czech and zero for Czech-to-English. Both paths
checked the live preview, matching final editor and replay text, and Undo
restoration. The phone used USB power with no default network. Spontaneous
language switching and unplugged energy use remain open.

Stage the same four pinned fixtures listed under
[Orukeet switches languages across a pause](#orukeet-switches-languages-across-a-pause).
Add `-e continuousBilingualInteriorProbe true` to the floating-microphone run
to compare final recognition with just the interior retry disabled. The log
indicates whether both input edges were zero and whether the words changed.
On a subsequent offline Huawei run, neither order had two zero edges.
The final words matched with and without interior recovery. English-to-Czech
had zero edits and Czech-to-English had one. The editor check and Undo passed
in both directions. This acoustic run exercises the existing edge recovery.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetVoicedGap true -e class 'cz.localvoice.app.RecognitionModelInstrumentedTest#recoversVoicedOrukeetGapWithoutChangingControlTranscripts' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Comparing Android microphone sources

The Huawei reported `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED=false`.
The test compared `VOICE_RECOGNITION`, the dictation source, with `MIC`.
Android reported a Huawei preprocessing effect during `MIC` captures and
an empty effect list on the sampled `VOICE_RECOGNITION` capture.
[Android audio source guidance](https://developer.android.com/media/platform/mediarecorder#creating-and-running-a-mediarecorder)

At media volume 10 of 15 with no network, both sources captured the same
Czech fixture and the same English–Czech join with 1,300 ms of silence.
Sources alternated in A/B/B/A order. Each fixture was recorded twice per
source and decoded on the same loaded Orukeet model.

| Audio source | Czech-only word edits, each run (11 words) | Mixed word edits, each run (28 words) | Czech reference words found in the mixed runs |
| --- | ---: | ---: | ---: |
| `VOICE_RECOGNITION` | 11, 4 | 11, 2 | 0, 9 of 11 |
| `MIC` | 1, 11 | 11, 11 | 0, 0 of 11 |

None of the mixed captures retained the exact Czech ending. The `MIC`
recordings had lower RMS and no samples at or above 0.999 full scale.
The `VOICE_RECOGNITION` recordings had seven to 14 such samples per capture.
The comparison leaves the dictation source at `VOICE_RECOGNITION`.

A second series tested only `VOICE_RECOGNITION` at media volume 7 of 15.
In both Czech-only and both mixed captures the full Czech sentence was
absent, giving 11 word edits apiece. The captured RMS overlapped the
volume-10 readings. The lower playback setting did not reliably reduce
the measured microphone signal level or recover the Czech text.
These are same-device speaker loopbacks on USB power. They leave human
speech, external-speaker tests and battery discharge unresolved.

```powershell
adb -s DEVICE shell am instrument -w -e compareMicrophoneSources true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#compareMicrophoneSourcesOnTheSameSpeakerFixtures' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For the lower-volume series, set media volume to 7 of 15 and add
`-e microphoneBaselineOnly true` to the same command.

#### Comparing the same Czech samples before and after trimming

On the Huawei YAL-L21 with USB power and no active network, the phone played
the pinned Czech fixture with 10 dB gain at media volume 10 of 15. Four
recordings used the normal microphone capture path. The same captured samples
went to Orukeet in automatic mode and Nemotron with Czech selected. The
comparison also used the original WAV and the digital samples sent to the
speaker. The test logged only signal statistics, word edits, and decode time.

| Input | Orukeet full / trimmed / trimmed without pause splitting and suffix recovery | Nemotron full / trimmed |
| --- | ---: | ---: |
| Original WAV | 0 / 1 / 1 | 2 / 2 |
| Boosted digital samples | 0 / 2 / 2 | 2 / 2 |
| Microphone 1 | 11 / 11 / 11 | 4 / 3 |
| Microphone 2 | 12 / 12 / 12 | 6 / 6 |
| Microphone 3 | 11 / 11 / 11 | 7 / 7 |
| Microphone 4 | 11 / 11 / 11 | 8 / 8 |

The values count word edits against an 11-word reference. The gate removed
the first 800 ms of microphone recording 1 and kept recordings 2 through 4
whole. Disabling Orukeet's pause splitting and suffix recovery did not change
the edit counts on the trimmed samples. The acoustic loss appeared even with
all captured samples passed to the recognizer. Nemotron recovered more of
the Czech phrase with the language supplied, but still had three to eight
edits on the trimmed audio. Decode time with the engine loaded was 1.06 to
1.71 s for Orukeet and 5.36 to 5.89 s for Nemotron on the trimmed captures.
The result does not isolate the contribution of the speaker, microphone,
room, or the selected recognition model. It also does not verify someone
speaking directly into the microphone. The app's capture and recognition
settings were unchanged.

Stage the pinned `files/parakeet-cs.wav`, install Orukeet and Nemotron, allow
microphone access, and set audible media volume before running the test.

```powershell
adb -s DEVICE shell am instrument -w -e czechCaptureAudit true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#compareCzechPlaybackBeforeAndAfterSpeechGate' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Isolating the end of the Czech speech window

After a routed Czech recording missed the last word, the Huawei recorded
the same public clip four more times at the same volume and gain. A paired
Orukeet replay kept the normal trim start and restored the captured suffix,
which the gate had shortened by 700–720 ms. It also decoded each capture
in full and with the usual trim.

| Four microphone captures | Total word edits | Correct last word |
| --- | ---: | ---: |
| Full capture | 3 | 1/4 |
| Normal trim | 4 | 1/4 |
| Normal trim start, captured suffix retained | 5 | 2/4 |

Restoring the suffix corrected one last word and added an error to a
different capture. The boosted digital playback also recovered its last
word with the suffix retained, while the original WAV lost its last word
in that mode. These results show that the decoder responds to the endpoint
and provide mixed evidence for keeping extra tail audio. The routed
recording used a separate capture, so its exact cause remains unverified.
The USB test passed
its pinned WAV control, and the phone had no default network.

```powershell
adb -s DEVICE shell am instrument -w -e czechCaptureAudit true -e czechTailAudit true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#compareCzechPlaybackBeforeAndAfterSpeechGate' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Orukeet and silence after the Czech ending

Two offline Huawei runs used the same pinned Czech fixture at +10 dB and
media volume 10 of 15. Each run made four independent microphone captures and
paired every decode on the same captured samples. The second run also compared
the recorded suffix with an equally long stretch of digital silence. The
matching microphone extensions were 700 to 720 ms long. The full digital WAV
decoded with zero word edits in both runs.

| Decoder input | First run edits / correct last word | Second run edits / correct last word |
| --- | ---: | ---: |
| Usual speech range | 3 / 3 of 4 | 7 / 1 of 4 |
| Usual range extended with captured audio | 4 / 2 of 4 | 5 / 2 of 4 |
| Usual range extended with equally long silence | | 4 / 2 of 4 |
| Usual range + 80 ms silence | 2 / 3 of 4 | 6 / 1 of 4 |
| Usual range + 240 ms silence | 3 / 2 of 4 | 4 / 2 of 4 |
| Usual range + 480 ms silence | 4 / 1 of 4 | 4 / 3 of 4 |

In the second run, both kinds of matched extension recovered the expected last
word on captures 2 and 3 and lost it on capture 1. The paired scores held when
pause splitting and omission recovery were disabled. The retained audio was
sufficient for the expected ending in those recovered cases. Decoder output
varied with the duration and contents of the extension. The exact cause of the
original routed editor miss remains unverified because that recording used a
separate capture.

```powershell
adb -s DEVICE shell am instrument -w -e czechCaptureAudit true -e czechTailAudit true -e czechTailPaddingAudit true -e class 'cz.localvoice.app.AcousticLoopbackInstrumentedTest#compareCzechPlaybackBeforeAndAfterSpeechGate' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

A follow-up compared 80 ms of digital silence with the usual speech range
on the 24 pinned FLEURS clips from **Comparable Czech and English model
measurements**. Both decodes used the same loaded model and the same trimmed
samples. Decode order alternated by clip.

| Language | Word edits, usual / padded | Correct last word, usual / padded | Clips improved / worsened |
| --- | ---: | ---: | ---: |
| Czech | 49 / 48 of 190 words | 7 / 7 of 12 | 2 / 1 |
| English | 46 / 45 of 260 words | 5 / 5 of 12 | 1 / 0 |

No clip changed whether its last word matched. Total decode wall time was
23.17 s for the usual range and 23.51 s with padding. This measures decoding
on one device. The small change in word edits, with one Czech regression
and no last-word gains, leaves the production speech range unchanged.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetEndpointPadding true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesOrukeetEndpointPaddingOnPinnedCases' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Orukeet input level on identical microphone recordings

The paired test uses the 24 verified Czech and English FLEURS files from
**Comparable Czech and English model measurements**. The phone plays each
case through its built-in speaker and records it once using the app capture
path. All three decodes share that capture and the same outer speech bounds.
The test compares the level after speech admission, half that amplitude, and
up to twice that amplitude. The raised mode uses the gain needed for a peak
of 0.98, bounded to 1× through 2×. The test rotates decode order by case on
one loaded Orukeet instance.

The usual speech gate and quiet-speech recovery run before this comparison.
Quiet recovery can amplify the captured signal before any of the three
decodes. A rejected recording contributes its reference words as deletions
in every mode. The timings cover decoding, including Orukeet's level-sensitive
pause splitting and omission recovery. The ending count compares the last
emitted word with the last reference word.

The Huawei YAL-L21 ran on USB with no active default network at media
volume 10 of 15. All 12 Czech clips and 11 English clips passed the usual
gate. The remaining English clip passed quiet recovery. Android reported
the built-in microphone on the active capture sampled during the test.

| Decoder input | Czech edits / 190 words | Czech endings / 12 | English edits / 260 words | English endings / 12 | Decode wall time, Czech / English |
| --- | ---: | ---: | ---: | ---: | ---: |
| After speech admission | 94 | 6 | 45 | 7 | 11.61 s / 13.30 s |
| Half amplitude | 95 | 6 | 41 | 8 | 11.16 s / 13.37 s |
| Raised amplitude | 96 | 6 | 45 | 8 | 11.28 s / 13.23 s |

Each level change corrected one Czech ending and lost another. The raised
mode increased the level on five Czech and ten English recordings. These
results support keeping the existing input level. This is a speaker-to-mic
sample with 12 male utterances per language on a single device.

The test keeps microphone samples in memory and writes only counts,
signal peaks and timings. Use the pinned manifest and audio setup above.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetMicrophoneGain true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesOrukeetGainOnIdenticalMicrophoneSamples' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cat cache/orukeet-microphone-gain.txt
```

#### Orukeet onset on identical recordings

This probe checks the 20 ms earlier start that restored a Czech ending
in the routed editor audit. For each of 12 Czech and 12 English FLEURS
clips, decode the gained source buffer and one built-in microphone capture
at the usual start and at starts 20 and 80 ms earlier. Each variant
keeps the same speech admission, PCM samples and end boundary. The
earlier start uses available recorded audio. Decode order rotates by clip
on one loaded Orukeet instance.

Huawei YAL-L21 completed all 144 decodes in a single instrumented run on
USB power with no default network. The speaker played at media volume 10
of 15, with gain capped at +10 dB and a peak of 0.75 in the source buffer.
Android reported the active built-in microphone. All Czech inputs passed
the ordinary speech gate. One English microphone input used quiet recovery.

| Input | Usual start, edits / correct endings | 20 ms earlier | 80 ms earlier |
| --- | ---: | ---: | ---: |
| Czech microphone, 190 words | 94 / 5 of 12 | 89 / 6 of 12 | 92 / 5 of 12 |
| English microphone, 260 words | 50 / 6 of 12 | 47 / 6 of 12 | 52 / 6 of 12 |
| Czech digital, 190 words | 42 / 8 of 12 | 41 / 8 of 12 | 44 / 8 of 12 |
| English digital, 260 words | 42 / 6 of 12 | 41 / 6 of 12 | 45 / 6 of 12 |

The 20 ms start improved five Czech microphone clips, worsened one,
and recovered two first words and one last word. It improved two Czech
digital clips and worsened five. At 80 ms, two English microphone clips
and two English digital clips gained errors. The results are mixed
across utterances. Both shifts stay in instrumentation.

Total loaded microphone decode wall time was 26.43, 25.86 and 26.11 s
for the three starts, respectively. Process CPU time was 55.07, 53.97 and
54.50 s. These are single-run decode measurements on read speech. They
exclude microphone collection, language detection, editor insertion and
battery discharge.

Prepare the first 12 distinct male sentences per language in WAV basename
SHA-256 order from the pinned FLEURS test archives. Stage the bitexact WAVs
and `cases.tsv` in `files/orukeet-onset-corpus`. As in the model benchmark,
write Czech rows first and English rows second. Use the original fourth
column of the metadata for the reference field, UTF-8 without BOM and LF
with a final newline. This manifest is
`b6bc0841a4cc7cfa1ec13922a616d32239c6695a2f89b66ec2c57743d5510f68`.
The test checks the manifest and each WAV. Install Orukeet, grant microphone
access, and use audible built-in speaker playback.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetOnsetSweep true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesOrukeetOnsetOnPinnedCases' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakAsrBench:I '*:S' | Select-String '^orukeet_onset_case '
```

#### Czech model comparison on identical microphone recordings

The Huawei played twelve Czech FLEURS test fixtures through its built-in
speaker at media volume 10 of 15. The playback gain was capped at +10 dB
and at a digital peak of 0.75. The pinned Czech route fixture played once
before the corpus and once after it. All 14 recordings passed the
ordinary speech gate. Each recognizer received the same captured samples
and speech bounds. The Nemotron route supplied the Czech hint.

| Model | Word edits on 190 corpus words | Correct last word | Total loaded decode time |
| --- | ---: | ---: | ---: |
| Orukeet v0.1.0 INT8 | 100 | 6/12 | 11.09 s |
| Parakeet TDT v3 INT8 | 86 | 7/12 | 22.11 s |
| Nemotron 3.5 Streaming 560 ms INT8 | 81 | 6/12 | 54.81 s |

Compared with Orukeet, Parakeet improved seven clips, tied four and
worsened one. It restored one incorrect ending and kept all six correct
endings. Orukeet and Parakeet both matched all 11 words in each of the
two route controls. Nemotron had three and four edits in those controls
and got both endings right. This sample establishes a speed and accuracy
tradeoff on the recorded Huawei inputs. Model startup, live preview and
power use are outside the decode timings. The phone was on USB with no
default network and the test kept microphone samples in memory.

Prepare the Czech FLEURS test clips from **Comparable Czech and English
model measurements**. Use only the first 12 distinct male Czech sentences
in basename SHA-256 order. In `cases.tsv`, use column four of the pinned
FLEURS TSV as the reference. This run's Czech-only manifest SHA-256 was
`552452d397dc111cf266e31a00115a784c54dfa55c9d58894f08895109042d29`.
Stage the pinned `files/parakeet-cs.wav` alongside `files/asr-benchmark`.

```powershell
adb -s DEVICE shell am instrument -w -e czechAcousticDecoders true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesCzechModelsOnTheSameMicrophoneCaptures' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakAsrBench:I '*:S'
```

The follow-up used the same pinned corpus and playback settings on the
offline Huawei. It compared Orukeet and Parakeet TDT v3 with the catalog's
Omnilingual CTC 300M INT8. All 14 captures passed the ordinary gate and
the test completed. One Orukeet row rolled out of logcat before collection.
Only the 11 corpus clips with rows for all three models enter this table.

| Model | Word edits on 174 reference words | Correct last word | Total loaded decode time | Process CPU during decode |
| --- | ---: | ---: | ---: | ---: |
| Orukeet v0.1.0 INT8 | 85 | 5/11 | 15.20 s | 30.47 s |
| Parakeet TDT v3 INT8 | 84 | 5/11 | 25.10 s | 25.12 s |
| Omnilingual CTC 300M INT8 | 98 | 5/11 | 84.79 s | 84.78 s |

The start and end controls had 1 and 11 edits with Orukeet, 2 and 9 with
Parakeet, and 4 and 12 with Omnilingual. The different scores on the same
playback fixture illustrate variation in the acoustic captures. Within each
capture every recognizer received the same samples and bounds. Omnilingual
had more edits and a longer decode time than either paired recognizer.
The phone was on USB, and the test kept recordings in memory.

Install Omnilingual CTC 300M INT8 from the model catalog and add
`-e czechAcousticOmnilingual true` to substitute it for Nemotron. Collect the
`SeliaSpeakAsrBench` log during the run to avoid losing early rows.

In a separate run through the floating microphone and keyboard editor,
VoxLingua selected Zipformer, Parakeet v3 and Zipformer for English,
Czech and English. Both English recordings matched all 17 words.
Parakeet inserted the Czech sentence in 5.62 s after Stop with one word
edit at the ending. The strict last-word check failed. Undo restored the
editor and the test restored the saved preferences. This recording
used the same public source as the route controls and a new microphone
capture. The result leaves Czech ending accuracy open in the ordinary
routed editor.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedCzechModel parakeet-tdt-v3-int8 -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Czech decoder search on identical digital and microphone inputs

On Huawei YAL-L21, the test replayed every clip once through the built-in
speaker at media volume 10/15. It capped digital gain at +10 dB and peak
amplitude at 0.75. The digital inputs used the same buffers as playback.
All 28 inputs, including the two controls per source, passed the ordinary
speech gate. All four decoder configurations received the same samples
and speech bounds for each input. Parakeet v3 used one thread in both modes,
and Whisper Base used the explicit Czech language hint.

| Model and search | Digital edits / 198 | Microphone edits / 198 | Correct microphone first / last words | Microphone wall time | Microphone process CPU |
| --- | ---: | ---: | ---: | ---: | ---: |
| Orukeet greedy | 30 | 49 | 8/12 and 8/12 | 11.555 s | 23.490 s |
| Parakeet v3 greedy | 36 | 46 | 9/12 and 7/12 | 21.108 s | 21.128 s |
| Parakeet v3 beam, two paths | 34 | 46 | 9/12 and 7/12 | 21.930 s | 21.927 s |
| Whisper Base greedy | 161 | 168 | 1/12 and 1/12 | 47.303 s | 47.292 s |

The table excludes the two controls. No decode returned an empty transcript.
On the microphone corpus, two-path search improved one case and worsened
one, with ten ties by word edit count. The two v3 modes both got all 11
words right in each microphone control. Orukeet made one edit in the first
control and zero in the second. Compared with Orukeet, greedy v3 improved
two microphone clips and worsened five, with five ties. Its aggregate
improvement was three edits.

Keep greedy v3 in normal dictation. Two-path search added 0.822 s of wall
time and 0.799 s of process CPU without reducing microphone errors. Orukeet
was faster on this sample and had similar microphone accuracy. Whisper Base
was slower and had more errors than either on both sources.
This was one fixed-order run with models already loaded for the decode
timers. The measurements cover recognition and text normalization, without
model loading, routing or editor insertion. The Huawei had no default
network and USB power stayed connected. Battery temperature was 27.0 °C
before and 30.0 °C afterward. These timings do not measure battery discharge.

Instrumentation passed in 414.167 s. All 112 rows matched the expected
fixture, source and model combinations. Debug APK SHA-256
`29c07da4d1072a34a3df170917d340691247f621775f29655d852a9490f2075d`.
Instrumentation APK SHA-256
`7bed4602a9fc7ea174a591acc27e9bdfa5f1a061eaded978f0c672fec2211d4`.
The original APKs, preference files, network settings and media volume
were restored and verified.

The corpus uses the pinned [FLEURS Czech development metadata and audio](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data/cs_cz)
under CC BY 4.0. Select the first 12 distinct sentence IDs in WAV basename
SHA-256 order, omitting the sentence of the pinned Czech control. The metadata
labels all development recordings in this subset `MALE`. The selection has
198 reference words and 130.140 s of audio. The metadata SHA-256 is
`0f49f3fadd4e4d44ef2b36fee059b48424a83bfb2f4f37d9774ac057b100e806`.
The development audio archive SHA-256 is
`a4befac721e3decca3e3a882dbf2e6731c49a73a2052de5926dd04865754d7b5`.

Use the bitexact WAV conversion and manifest layout from the model benchmark.
Use UTF-8 with LF, write the original sentence in the reference field, and
stage the files in `files/czech-search-corpus`. The manifest SHA-256 is
`8d26962dcedebf92127867dfacd80319b9fb5557e0eeb07da675792ea36d972f`.
Also stage the pinned `files/parakeet-cs.wav`, install Orukeet, Parakeet TDT v3,
and Whisper Base, and grant microphone access.

```powershell
adb -s DEVICE shell am instrument -w -e czechDecoderSearch true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesCzechDecoderSearchOnTheSameInputs' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cat cache/czech-decoder-search.log
```

#### Parakeet v3 thread comparison

The Huawei YAL-L21 test used the same pinned Czech development subset
and controls. It played each fixture once at volume 10/15 and kept
both the digital buffer and the microphone capture. All 28 inputs
passed the ordinary speech gate. The four passes used identical samples
and decoder bounds in thread order 1, 2, 2, 1. Each pass opened a fresh
recognizer with verified Parakeet v3 weights, the default CPU provider,
and greedy search. All four passed exact result equality for each input,
including punctuation and returned language.

| Input, 12 corpus clips per pass | Threads | Word edits / 198 | Decode wall, passes 1 / 2 | Process CPU, passes 1 / 2 |
| --- | ---: | ---: | ---: | ---: |
| Digital | 1 | 36 | 20.805 / 20.502 s | 20.833 / 20.531 s |
| Digital | 2 | 36 | 12.796 / 12.867 s | 26.615 / 26.815 s |
| Microphone | 1 | 48 | 21.410 / 21.154 s | 21.440 / 21.147 s |
| Microphone | 2 | 48 | 13.269 / 13.396 s | 27.613 / 27.816 s |

Two threads reduced microphone decode wall time by 36.7% to 38.0% and
increased process CPU time by 28.8% to 31.5%. The microphone controls
had zero and one edit in both modes. Model opening was measured
separately. It took 2.755 and 2.439 s on one thread and 2.443 and 2.501 s
on two. The first open was in the one-thread arm.

Keep the single-thread default given the added CPU work. This comparison
measured loaded-model decode and normalization, with no routing or editor
insertion. The phone had no default network, remained connected to USB
and warmed from 26.0 to 28.0 °C. Process CPU is a proxy for computation.
Unplugged battery consumption remains unverified.

JUnit completed in 342.179 s with 112 reported decodes and no empty result.
An independent review recomputed the counts and timings from the saved
report. The original APKs, dictation preferences, network settings and
media volume were restored and verified.
The app source was `8aa3699`. The app and instrumentation APK SHA-256
values were `774459f0cbf6f72aa0d3d3862eb42b605a680e03b2eab780579c91f83bf4f201`
and `11ec9f15970bcf90eda725898e003e70ab7b15cdac51e462ee9d2a72754d2b6d`.

```powershell
adb -s DEVICE shell am instrument -w -e czechThreadComparison true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesCzechDecoderSearchOnTheSameInputs' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE shell run-as com.majkeylab.seliaspeak cat cache/czech-parakeet-threads.log
```

#### Czech routing and transcription on 12 VoxPopuli speakers

On the USB-powered Huawei YAL-L21 without a default network, VoxLingua
selected the Czech route for all 12 digital inputs and all 12 microphone
captures. Each set included six speakers with the corpus label `female`
and six with `male`. All 24 inputs passed the ordinary speech gate.
Android audio policy showed an active built-in microphone patch during
capture. The phone's built-in speaker played every fixture once at media
volume 10 of 15. The test capped gain at +10 dB and digital peak at 0.75,
used that same gained buffer for the digital comparison and kept microphone
audio in memory.

| Input | Model | Word edits / 169 reference words | Correct last word | Loaded decode wall time | Process CPU time during decode |
| --- | --- | ---: | ---: | ---: | ---: |
| Digital | Orukeet v0.1.0 INT8 | 13 | 10/12 | 7.44 s | 15.85 s |
| Digital | Parakeet TDT v3 INT8 | 27 | 9/12 | 14.09 s | 14.10 s |
| Microphone | Orukeet v0.1.0 INT8 | 15 | 10/12 | 7.74 s | 16.45 s |
| Microphone | Parakeet TDT v3 INT8 | 17 | 10/12 | 14.73 s | 14.74 s |

Both models received the same bounded audio for each input. On the
microphone recordings, Parakeet made fewer edits on three clips, Orukeet
on two, and seven tied. The earlier 12-clip FLEURS microphone comparison
favored Parakeet on total edits. These results support keeping both
choices and the current preset order. This run measured one device and
one set of parliamentary speech. It did not test live human dictation,
editor insertion, model loading, or battery discharge. Process
CPU time covers every thread in the process during the decode interval.

Use the [pinned VoxPopuli Czech test split](https://huggingface.co/datasets/facebook/voxpopuli/tree/dd418dca2274d80c6de470b2e737fbba2eaad822/cs).
The Parquet file `test-00000-of-00001.parquet` has SHA-256
`32222da26f110b6398b0407877ca94b135dbbbf73421322b02a5322081e50cba`.
Keep clips lasting 4 through 9 seconds with at least seven reference words.
Choose the lowest SHA-256 of UTF-8 `audio_id` per speaker, then the six
lowest hashes for each of the two corpus labels. In alternating label order
starting with `female`, the selected one-based Parquet rows are 1028,
1034, 392, 288, 101, 93, 309, 28, 992, 1011, 842 and 251.
Save each row's `audio.bytes` as the source WAV and convert with FFmpeg
9.0.2 using `-map_metadata -1 -ac 1 -ar 16000 -c:a pcm_s16le -fflags +bitexact -flags:a +bitexact`.
Name the result `cs-NNNN.wav` using the zero-padded row number.
For `files/voxpopuli-cs-routing/cases.tsv`, write five tab-separated fields
per row in the order above: `cs`, filename, WAV SHA-256, word count and
reference. Build the reference from NFC-normalized, lowercased
`normalized_text` by replacing characters outside Unicode letter, mark and
number categories with spaces and joining words with single spaces.
Use UTF-8 without BOM and LF line endings with a final newline.

The test completed in 149.608 seconds on debug APK SHA-256
`a4dbdaf62a1000225a6dd930c7b205ef0f447f1f8016ed6a9e95a98249beab1d`.
Install VoxLingua, Orukeet, Parakeet TDT v3 and Zipformer English before
running. Grant microphone permission, select the built-in speaker and use
an audible media volume. Logs provide routing decisions, edit counts and
timings.

```powershell
adb -s DEVICE shell am instrument -w -e voxPopuliAcousticSha256 d93df0621804120c52a16b50b03d3217ed00cdac4e9a0238fe388e5dd98efb0e -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesCzechRoutingOnVoxPopuliCaptures' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakAsrBench:I '*:S' | Select-String '^vox_acoustic_'
```

#### Replaying the exact audio from the routed editor

The opt-in overlay audit records the PCM and span sent to the batch
recognizer in memory and checks that replaying them gives the same
normalized words as the editor. The observer runs in debug builds.
Logs contain model names, sample ranges and accuracy counts.
The debug APK SHA-256 was
`f28c038e2160fcdd07d32e5efd24208a88db6afede58cb958a83ff6e08e4ce4b`.

The Huawei played the pinned Czech source through its speaker and recorded
it with the floating microphone three times per configured model. Each
group used the same media volume, fixtures and routing detector as the
overlay benchmark above. The app supplied the exact production input
to the first replay. The variants changed one or both boundaries.

| Input | Orukeet edits / correct last word | Parakeet v3 edits / correct last word |
| --- | ---: | ---: |
| Exact batch input | 4 / 0 of 3 | 0 / 3 of 3 |
| Keep the 740 ms recorded suffix | 3 / 1 of 3 | 0 / 3 of 3 |
| Replace that suffix with 740 ms of silence | 4 / 0 of 3 | 1 / 3 of 3 |
| Start 20 ms earlier, same endpoint | 4 / 0 of 3 | 0 / 3 of 3 |
| Full capture | 5 / 0 of 3 | 2 / 3 of 3 |

All six exact replays matched the committed text. The recorded suffix
restored one Orukeet ending. Equal-length silence restored zero endings.
Preserving the whole recording added word errors in both groups.
The Parakeet accuracy check passed and the Orukeet check
failed on the Czech recordings. Both English fixtures matched their
references in both groups. Undo and preference restoration passed.
The phone remained on USB with no default network.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedCzechEndingAudit true -e routedCzechModel MODEL_ID -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

With `routedCzechModel=orukeet-v0-1-0-int8` and
`routedCzechReplayModel=parakeet-tdt-v3-int8`, a third run replayed each
Orukeet recording and its exact batch span through both models. Orukeet
reproduced the editor text on all three. It made three word edits in
33 reference words and got two endings right. Parakeet matched all
33 words, including the missed ending. The recordings repeat one
sentence and show a decoder-dependent difference on identical input.
The earlier Parakeet editor run still provides an example of an
incorrect ending with that model.

On the Preview 61 source build at `c1e98e5`, VoxLingua selected Parakeet
TDT v3 for all three new Czech captures. Both English controls selected
Zipformer and matched all 17 words. Each recording committed to the editor
and passed Undo. The test failed its Czech accuracy check on two takes.
The recorded PCM stayed in memory. Replaying the exact production span
reproduced the editor text each time.

| Decoder and input | Czech edits by take, 11 reference words each | Correct last word |
| --- | ---: | ---: |
| Parakeet TDT v3, production span | 2, 2, 0 | 1/3 |
| Parakeet TDT v3, full capture | 4, 2, 0 | 1/3 |
| Parakeet TDT v3, start 20 ms earlier | 3, 2, 1 | 0/3 |
| Orukeet, same production span | 6, 5, 1 | 1/3 |

The two missed endings already included the entire recorded tail.
Keeping all the recorded audio or switching the decoder did not restore
either ending. Starting 20 ms earlier changed a correct ending into an
incorrect one in the third capture. Both models separately matched all
11 Czech and 17 English words on the original digital WAVs. These
checks reproduce an error on speaker-to-microphone audio. They give no
evidence for a production change to the speech boundaries or the default
model. The Huawei stayed offline and on USB power.

#### Exact Orukeet ending replays and decoder controls

The audit now applies the same Orukeet start protection as production.
In one capture, the replay started at sample 16,320, 300 ms before the
ordinary cut. In both batches of three acoustic captures, the exact replay
matched the editor on all six. The Huawei stayed on USB with no default
network and used the pinned Czech WAV at media volume 10 of 15.

| Decode on the same captured samples | Edits, first batch | Edits, second batch | Correct final word |
| --- | ---: | ---: | ---: |
| Production Orukeet | 2, 5, 1 | 8, 2, 1 | 1/6 |
| Orukeet without omission recovery | 1, 5, 1 | 1, 2, 1 | 1/6 |
| Orukeet without pause splitting or omission recovery | 1, 0, 1 | 1, 2, 1 | 2/6 |
| Orukeet with remaining recorded audio | 2, 5, 1 | 8, 2, 2 | 2/6 |
| Orukeet with the same extension filled with silence | 2, 5, 2 | 9, 0, 2 | 1/6 |
| Parakeet TDT v3 on Orukeet's production span | 1, 7, 2 | 0, 0, 0 | 5/6 |

In the first batch, removing pause splitting recovered all 11 words on
the second capture. On the third, including 720 ms of actual recorded
audio recovered the ending. Adding silence of the same length did not.
In the second batch, the strict pause variant used one segment for each
capture and produced identical text to production. Turning off omission
recovery reduced one result from 18 words to 11 and from eight edits to
one. In that case the decode count dropped from two to one. The second
capture in that batch recovered its ending with 740 ms of silence. Its
recorded tail did not give the same improvement.

Both instrumented runs finished the comparisons and failed the unchanged
Czech accuracy assertion. All six Czech routes and four English controls
selected the expected models and passed Undo. The English controls had
zero edits. These replays cover repeats of one public Czech sentence.
The different failure modes leave the production settings in place.
The runs took 110.489 and 112.624 s. The app APK SHA-256 was
`2068dac14c561645b65429a3dfe5c85f39eef39aeeb3c93e4dd083a9e861c5e9`.
Test APK hashes were `db3585555610426a233bdc60980b7b6d4da8b6fe3e0114a2146c5106817388bf`
and `fb5c5155b11029e9c53103f85e22193423c8f749bf8f9392d4c21f0f8f11c19f`.
Install Parakeet TDT v3 and use the [editor replay command](#replaying-the-exact-audio-from-the-routed-editor) with
`-e routedCzechReplayModel parakeet-tdt-v3-int8`.

#### Which Orukeet recovery added text

Two acoustic bilingual captures on the offline Huawei reproduced the editor
text when replayed with the production span. Both directions had 2 word edits
with the current recovery and 11 edits with recovery disabled. Undo restored
text and caret in both directions. The English-to-Czech capture used ending
recovery and still missed the last word, so the accuracy test failed. The
Czech-to-English capture used opening recovery. A stricter Silero check for
opening recovery (six consecutive windows at 0.90 confidence) produced the
same words in both captures. These results leave the current thresholds in use.

The separate routed check failed before decoding. The initial English preview
was classified as Turkish and the retry as Portuguese. With the preview audit
enabled, the Czech capture was classified as Welsh before and after Stop,
including the four- and eight-second retries. The editor stayed unchanged.
Neither run reached the comparison for extra words on routed Czech speech.
All three runs used speaker playback, with USB connected and no default network.

#### Shortening or silencing the same captured ending

The Preview 62 source build at `6b9dc78` repeated the editor test on the
offline Huawei with Parakeet TDT v3 as the Czech route. Orukeet decoded the
same three Czech captures as a comparison. The test kept the same start
sample for each pair. It either removed the last 500, 1,000 or 1,500 ms of
the production range or replaced that interval with zeros while preserving
the range length. This changes terminal audio supplied to the recognizer,
including any pause splitting and recovery it performs. The test did not
align the actual end of the last word to each capture, so the changed
intervals may include speech.

| Input to the recognizer | Parakeet TDT v3 edits / correct last word | Orukeet edits / correct last word |
| --- | ---: | ---: |
| Production range | 3 / 2 of 3 | 5 / 0 of 3 |
| Shortened by 500 ms | 3 / 2 of 3 | 4 / 0 of 3 |
| Last 500 ms replaced with silence | 4 / 2 of 3 | 5 / 0 of 3 |
| Shortened by 1,000 ms | 2 / 2 of 3 | 6 / 0 of 3 |
| Last 1,000 ms replaced with silence | 6 / 2 of 3 | 5 / 0 of 3 |
| Shortened by 1,500 ms | 4 / 0 of 3 | 5 / 0 of 3 |
| Last 1,500 ms replaced with silence | 4 / 2 of 3 | 6 / 0 of 3 |

The three captures repeat one 11-word sentence. The Parakeet replays of
the production range reproduced the editor text with 0, 1 and 2 edits.
No variant corrected a missed last word. Shortening by 1,500 ms broke
both previously correct Parakeet endings. Both English controls selected
Zipformer and matched all 17 words. Undo restored the text and caret after
all five recordings. The Czech accuracy assertion failed on the third
capture after all replays completed. This USB diagnostic leaves the
production speech bounds unchanged.

The debug APK SHA-256 was
`f6227a7bf9ff0239d28f7f14b37093d718dd34973f1afb4d700b2e578bad1cb3`.
The test APK SHA-256 was
`0b3e8f30273ec84a98ea23170f73fd459495ae39d14dd9fa3c25661d02b97758`.

```powershell
adb -s DEVICE shell am instrument -w -e routedOverlay true -e routedCzechEndingAudit true -e routedCzechShorterTail true -e routedCzechModel parakeet-tdt-v3-int8 -e routedCzechReplayModel orukeet-v0-1-0-int8 -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesCzechAndEnglishThroughTheFloatingMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Shorter preceding context for Czech endings

On the offline USB-powered Huawei YAL-L21, both decoders received the same
PCM and Orukeet's production span. The test used the 12 pinned Czech
development clips from [the decoder search comparison](#czech-decoder-search-on-identical-digital-and-microphone-inputs),
with the same control utterance at the start and end. Source PCM matched
what went to the phone's speaker. The test took one microphone capture
per playback and kept it in memory. Media volume was 10 of 15.

For eligible inputs, another two decodes used the last two and four seconds
of that span. All three inputs ended at the same sample. The test simulated
replacing the baseline's last word only when both shorter decodes returned
the same last two words and their penultimate word matched the baseline.
The reference was used only to score the result.

| Decoder and source | Full-span word edits / 198 | Correct ending, full or proposed / 12 | Shorter windows compared | Added time, median |
| --- | ---: | ---: | ---: | ---: |
| Orukeet, digital | 30 | 9 | 11 | 0.609 s |
| Orukeet, microphone | 164 | 3 | 9 | 0.608 s |
| Parakeet TDT v3, digital | 33 | 9 | 11 | 1.138 s |
| Parakeet TDT v3, microphone | 154 | 3 | 10 | 1.133 s |

The simulated replacement changed none of the 56 transcripts, including the
controls. Neither shorter window independently recovered a wrong final word
on any corpus clip. They did lose some already-correct endings. Both models
missed the final word on both microphone controls and recognized it on both
digital controls. The microphone results were worse than in the earlier
search comparison. The cause of the acoustic degradation remains unknown.
Orukeet's segmentation and recovery also receive the shorter input, so
their effects and the effect of decoder context remain unresolved.
The app keeps its current decoding behavior.

Instrumentation passed in 313.685 s. The app and test APK SHA-256 values
were `53f22e51e6e2b46e145db57ff97eeb90a0172458fca31fb38c332e5ec061dd53` and
`1d5b651e5f67af29ec7c2170409c17aa070f3614099bdc9c0fdf3c064873c04f`.

```powershell
adb -s DEVICE shell am instrument -w -e czechEndingContext true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesCzechEndingsWithLessPrecedingContext' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakAsrBench:I '*:S' | Select-String '^czech_ending_context'
```

#### Search and recorded tail on the same microphone captures

This opt-in test takes one microphone recording per input through the
Huawei's built-in speaker. It compares Orukeet greedy search with a
two-path beam. Each uses the production transcript pipeline twice: once
with the speech gate's bounds and once keeping up to 500 ms more of the
recorded tail. The start of the input stays fixed. Tail changes can
affect both pause splitting and omission recovery. The logs report word
edits, exact matches on the last normalized word, and decode wall and
process CPU times. They contain no audio or transcript text.

Use the pinned 24-case FLEURS manifest and WAVs from the [model
measurements](#comparable-czech-and-english-model-measurements). The manifest SHA-256 is
`8aa48e7c884c7c95da94d43c054b0e462a621498c3a4837fdf745157ea8dcca2`.
Also stage `files/parakeet-cs.wav` and `files/parakeet-en.wav`. The test
alternates 12 Czech and 12 English cases, all male voices, with four
separate control recordings. It limits playback gain to 10 dB and peak
amplitude to 0.75. Playback appends 500 ms of silence, and the mic remains
active for another 600 ms. Both the first and last Czech controls must
pass the speech gate or quiet recovery. A rejected corpus capture counts as word
deletions for all four variants and has no decode timing.

The Huawei YAL-L21 ran on USB with no active default network. All 28
captures were eligible, one after quiet recovery. The quiet capture had
no additional samples available. The other 27 had the full extra 500 ms.
The table excludes the four controls. Decode times are sums across the
24 cases and exclude capture, model verification and startup.

| Decoder and endpoint | Czech edits / last word correct | English edits / last word correct | Decode wall / process CPU |
| --- | ---: | ---: | ---: |
| Greedy, speech gate | 102/190, 7/12 | 46/260, 7/12 | 25.17 / 52.53 s |
| Greedy, extended tail | 108/190, 6/12 | 47/260, 7/12 | 27.02 / 56.27 s |
| Two-path beam, speech gate | 100/190, 6/12 | 47/260, 7/12 | 27.19 / 58.35 s |
| Two-path beam, extended tail | 105/190, 6/12 | 44/260, 7/12 | 29.45 / 62.96 s |

Each alternative lost one Czech ending that the greedy control got
right and recovered zero missed endings. Each mode made two word edits
across the four controls. The repeated Czech control had zero edits at
the start and one each in the middle and at the end. Its last word was
wrong only at the end. Orukeet keeps its current search and endpoint
settings. This run measures speaker-to-microphone input on one phone.
It supplies no evidence about live contextual editing or battery discharge.

The debug APK SHA-256 was
`90f19beda68809cdfdfd20044f10e6890289424f04b3f20fc9dbf7ad2f14bd94`.
JUnit completed in 506.384 s and the original APKs and settings were restored.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetAcousticSearch true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesOrukeetSearchAndTailOnIdenticalMicrophoneCaptures' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakAsrBench:I '*:S' | Select-String '^orukeet_acoustic_search'
```

#### Dictation into fields of installed apps

On 8 December 2026 the offline Huawei YAL-L21 replayed the pinned
`parakeet-en.wav` PCM through the floating microphone into empty fields of
installed apps, with Zipformer English, live preview and no text cleanup.
The test waits until a field of the named package has focus, records, stops,
compares the 17 reference words, taps Undo and requires the empty field back.

| App and field | Result |
| --- | --- |
| YouTube search | 0 edits, live text, Undo restored |
| Chrome address bar | 0 edits, live text, Undo restored |
| Play Store search | 0 edits in 3 of 3 runs, Undo restored |
| Settings search, placeholder reported as hint | 0 edits, Undo restored |
| Google Drive search, placeholder reported as hint | 0 edits, Undo restored |
| Selia Weather city field, Jetpack Compose | Cancelled after the first word before the fix; 0 edits and Undo restored after it |
| The same Compose field after typing `Praha` | Dictation followed `Praha`, 0 edits, Undo restored `Praha` |

All but the Compose field were platform `EditText`s that report a caret. The
Compose field reported class `android.widget.EditText`, input type `TYPE_NULL`,
`ACTION_SET_TEXT` and selection `-1..-1` before and after every write. Selia
Speak treated non-empty text with an unknown caret as an unusable field, so
its second preview write saw a changed field and cancelled with "The active
text field changed". A field that already held text could not be dictated
into at all. Fields with that Compose signature and no caret now count as
having the caret at the end of their text, so dictation appends. An unknown
caret in any other non-empty field still blocks dictation; the existing unit
test for that rule passes beside a new one for the Compose case. The pause and
caret-change editor test passed afterwards, and Chrome passed again.

Three failures came from the test harness: delete keys or a tap reached the
field while dictation already ran, and Selia Speak cancelled as designed. In
one Chrome run the restored address bar was already focused, so the scripted
tap hit a suggestion and submitted an offline search; its queued page load
was cancelled. Notepad, Contacts, the Huawei browser, ChatGPT and T3 Code were
skipped because they hold personal data, an unaccepted agreement or an
active account.

Focus the field in the target app after `real_app stage=waiting_for_field`.
The test keeps any existing text and checks that the dictation follows it.
Add `-e realAppTrace true` to log every reported text and selection.

```powershell
adb -s DEVICE shell am instrument -w -e realAppPackage com.android.chrome -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#dictatesIntoAFieldOfAnInstalledApp' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Undo with Android's accessibility timeout

On an Android 16 emulator with Gboard, set **Time to take action** to
30 seconds. Replay the pinned English clip through the floating microphone in
Settings Search. Add `-e realAppExtendedUndo true` to the editor test and use
`com.google.android.settings.intelligence` as `realAppPackage`.

The candidate inserted all 17 words correctly. Undo restored the empty field
10.076 seconds after the test found the button, beyond the previous eight-second
timeout. The replay checks the Android setting and editor behavior. It uses
injected PCM and does not check spoken TalkBack output.

#### Dictation into Chromium WebView fields

Huawei YAL-L21, Android 10, and Android System WebView 157.0.8103.50.
The test opens the real keyboard in a local WebView, taps the floating
microphone, and plays pinned public speech through the built-in speaker
at media volume 10 of 15. The device is on USB with no active default
network. VoxLingua routes Czech to Orukeet and English to Zipformer.
Contextual cleanup is off for these editor compatibility checks.

On the previous build a plain `textarea` received dictation at its caret.
A separate probe applied Android's `ACTION_SET_TEXT` to formatted
`contenteditable` examples with and without `role="textbox"`. Both
actions succeeded and stripped the original bold and italic markup.
The `textarea` and the formatted `textbox` exposed the same input type
(`TYPE_NULL`), Android class (`android.widget.EditText`), and Chromium
role (`textField`). Chromium's editable-element replacement uses
`setInnerText`. Its Android accessibility bridge exposes the Chrome role
in the node extras. [Editable replacement](https://chromium.googlesource.com/chromium/src/+/fc9c86fd36d491f7019819aa66e2afaa41f6a720/third_party/blink/renderer/modules/accessibility/ax_node_object.cc#2914) · [Android bridge](https://chromium.googlesource.com/chromium/src/+/d514cf2f545b94f6d1f46fab1b957b9b66582429/content/public/android/java/src/org/chromium/content/browser/accessibility/WebContentsAccessibilityImpl.java#1913)

For eligible Chromium fields without an input type, Selia Speak shows
the transcript after Stop with an explicit Copy action. Typed text inputs
still receive direct writes. The test dismisses the Copy dialog without
changing the clipboard and checks the original field value and markup.
Chromium dispatches the accessibility paste action through WebContents,
where it uses the current focus. A preflight node check cannot bind that
paste to the inspected DOM field. [Chromium accessibility paste](https://chromium.googlesource.com/chromium/src/+/d514cf2f545b94f6d1f46fab1b957b9b66582429/content/public/android/java/src/org/chromium/content/browser/accessibility/WebContentsAccessibilityImpl.java#1096)

| Editor and spoken language | Result | Word edits | Stop to result |
| --- | --- | ---: | ---: |
| Typed input, English | Live text, final insertion and Undo | 0/17 | 0.676 s |
| Typed input, Czech | Live text, final insertion and Undo | 0/11 | 1.792 s |
| `textarea`, English | Complete Copy result, original value preserved | 0/17 | 2.864 s |
| Formatted editor, English | Complete Copy result, original markup preserved | 0/17 | 2.848 s |
| Formatted `textbox`, English | Complete Copy result, original markup preserved | 0/17 | 2.896 s |

Both typed runs verified surrounding text and the caret after Undo. The
test observed live text 6.322 s (English) and 11.730 s (Czech) after Start,
when it checked the field after playback. These are upper bounds for the
first preview. Each passing run verified that the microphone disappeared
in a password field. The debug app APK SHA-256 was
`752f0cc568b2675c57514f74c40f3ab18f3921224b510e586db4bd3acaf8d48b`.
These are single public utterances repeated through the phone speaker.
Another English attempt timed out before confirming live insertion.

With cleanup enabled, a separate offline Huawei test replayed the pinned
`raw-english-restart.wav` into the capture path. VoxLingua selected
Zipformer English, and Qwen3 1.7B reduced the spoken literal request to
the requested phrase with zero word edits. The formatted WebView opened
the secure Copy dialog 31.486 s after Stop and exposed **Copy edited**
and **Copy original**. Cancel preserved the field value and markup.
The phone check did not change the clipboard. The JVM regression verifies
both explicit copy actions, exact text, and the sensitive clipboard flag.

Stage the fixture as in the external-editor cleanup test and enable the
accessibility service after the test starts on Huawei.

```powershell
adb -s DEVICE shell am instrument -w -e webDictation true -e webDictationEditor rich -e webDictationCopyOriginal true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesDictationIntoALocalWebEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Repeating the WebView check in a separate app

In two of three traced runs with the original fixture, the WebView and
the accessibility service shared Selia Speak's process. The microphone
captured ordinary speech, VoxLingua chose English, and Zipformer produced
a preview. Android accepted the text replacement. The service observed
the new text and the end-of-field selection 5.013 and 5.018 s later.
It cancelled the provisional insertion and restored the original field.
The third run completed, with a similar five-second wait after Stop.
Android 10's accessibility interaction client gives its synchronous
requests up to five seconds and has special handling for same-thread
requests. [Android 10 accessibility interaction client](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android-10.0.0_r47/core/java/android/view/accessibility/AccessibilityInteractionClient.java)

The same traced service build completed five English runs in a WebView
hosted by the separate test package on the same offline Huawei. All five
showed live text, matched the 17-word reference, and restored the text
and caret with Undo. The test confirmed a preview 6.420 to 6.528 s after
Start, after speaker playback, and observed completion 0.601 to 0.721 s
after Stop. The longest observed write acknowledgement among those
repeats was under 100 ms. These measurements cover the tested WebView
fixture and Android configuration.

After removing the probes, the same debug app APK identified above ran
the external fixture with both language routes. The two English typed
runs had zero edits. Two Czech typed runs showed live text, finished
with one and two edits out of 11, and passed Undo. In a separate Czech
attempt VoxLingua labeled the initial 3.09 s `ja`, and no live text
appeared before the test timed out. The WebView change leaves the speech
routing policy in place. If a repeat misses live text, the test now still
checks Stop and Undo before reporting the live-preview failure.

In the external `textarea`, formatted editor and formatted `textbox`,
all three English Copy results matched 17/17 words and the fixture's
DOM check confirmed its original value and markup. Every passing case
checked the overlay after focusing a password field. The runner verified
the original test-device APKs and settings after the runs.

Install the debug app and test APKs, accept the accessibility disclosure,
grant microphone permission, and stage the pinned `files/parakeet-cs.wav`
and `files/parakeet-en.wav`. Install VoxLingua, Zipformer English and
Orukeet. Use an audible media volume. If the service is disabled, enable
it on the test device after `stage=waiting_for_service`.
Set `webDictationLanguage` to `en` or `cs` and `webDictationEditor` to
`input`, `textarea`, `rich`, or `textbox`.

```powershell
adb -s DEVICE shell am instrument -w -e webDictation true -e webDictationLanguage en -e webDictationEditor input -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesDictationIntoALocalWebEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -v raw -s SeliaSpeakQA:I SeliaSpeakRouting:D '*:S' | Select-String 'web_dictation|final model='
```

#### Selecting speech models with one WebView open

On the offline USB-powered Huawei YAL-L21, the Models screen selected
Orukeet, then Zipformer English, then Orukeet again. After each selection
the test returned to the same typed field in the external WebView. A
counter on the page confirmed that the document survived both returns.
The pinned English clip played through the phone speaker into the
microphone. Each of the three dictations verified only the selected ASR
model and inserted all 17 reference words at the caret. Undo restored
`Before After` and selection `7..7` each time. A fresh DOM check after
each Undo confirmed the original value and markup.

The native editor control repeated the same three selections with the
caret immediately after `Before`. All three insertions included the
separating space and all 17 words. Undo restored the text and caret.
On the same build, the existing English routing controls for the
formatted editor and `textarea` each offered all 17 words for Copy,
preserved the DOM, and hid the microphone in a password field. Stop to
the Copy dialog took 3.104 s and 3.014 s respectively.

Use the fixtures and device setup above. This variant uses direct model
selection with automatic language routing and contextual cleanup off.

```powershell
adb -s DEVICE shell am instrument -w -e manualModelsExternal true -e manualModelsMicrophone true -e manualModelsWebInput true -e class 'cz.localvoice.app.DashboardInstrumentedTest#manualModelSelectionsDictateIntoAnExternalEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### External speaker path calibration

The Huawei was on USB with no active network and its media stream at zero.
Windows sent one coded two-second buffer to the explicit Focusrite speaker
endpoint and then another to the explicit Realtek speaker endpoint. Both
Windows endpoints were active, unmuted and at a master level of 1.0. Windows
reported completion for both buffers. Playback completion establishes
delivery to the Windows endpoint, while microphone detection verifies the
physical path. [Windows playback buffer behavior](https://learn.microsoft.com/en-us/windows/win32/api/mmeapi/nf-mmeapi-waveoutwrite)

| Source | Marker slots found in the phone microphone |
| --- | ---: |
| Windows Focusrite speaker endpoint | 0 of 8 |
| Windows Realtek speaker endpoint | 0 of 8 |
| Huawei built-in speaker, positive control | 8 of 8 for each marker |

The external run captured 14.08 seconds. The phone's own speaker played
both markers at media volume 10 of 15 in the control run. The test also
recovered both markers from their generated PCM and rejected an all-zero
buffer. No acoustic capture was written to disk. The tested Windows outputs
did not establish a physical path, so the run produced no external-speaker
transcription score. Wi-Fi and media volume were restored afterward.

The opt-in test logs `ready id=PROBE_ID` under `SeliaSpeakExternal` after
the microphone starts. After that event, play the two marker sequences
`ABAABABB` and `BABBABAA` through separate outputs.
Use A = 713 Hz and B = 1,259 Hz. Each of the eight 250 ms slots contains
170 ms of tone followed by silence. The second sequence is the complement
of the first. Use `-e externalSpeakerSelfControl true` and an audible phone
media stream to run the built-in speaker control instead.

```powershell
adb -s DEVICE shell am instrument -w -e externalSpeakerProbe true -e externalSpeakerId speakercheck01 -e class 'cz.localvoice.app.ExternalSpeakerInstrumentedTest#measureWindowsSpeakerSignalAtThePhoneMicrophone' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Czech capture before playback and between known markers

The Huawei YAL-L21 ran offline on USB with media volume 10 of 15. The test
played the pinned Czech WAV at +10 dB through the built-in speaker. It added
different known tone sequences before and after the speech in three captures
per run. Android audio policy reported an active 16 kHz `VOICE_RECOGNITION`
input patched from `AUDIO_DEVICE_IN_BUILTIN_MIC` during a sampled capture.

The digital control decoded with one edit in 11 words. In the first run, two
of three microphone captures had usable markers. One recovered all eight
slots at both ends, with a spacing error of −5 ms. The two speech windows
still produced 11 word edits each. Normal trimming and a 100 Hz high-pass
filter did not improve those captures. In a nominal silence gap the measured
RMS was 0.0016 of full scale in one capture and 0.0701 in the other.

At the same volume, a follow-up could not locate any of the three marker
pairs. Its unmarked microphone capture had 593 samples at or above 0.999 of
full scale, compared to 18 in the first run. The test reported a failure
with an unavailable speech interval. A later run localized one of three
intervals. Its unmarked capture matched all 11 words before and after normal
trimming. The usable marked capture needed one edit with the known speech
window and two after normal trimming. Its energy envelope had a correlation
of 0.250 with the digital source at the best tested fixed lag. That score
has limited value for judging intelligibility and was dropped from the test.

The first 4,096 samples in the later run were read before starting each
playback. Their full-scale RMS values were 0.00164 for the unmarked capture
and 0.13313, 0.01043, and 0.03975 for the three marked captures. The 81-fold
spread in the first block precedes the corresponding stimulus. Capture
quality varied even with marker timing and a known digital input. The source
of the extra signal remains unknown.

A separate capture kept the media stream at zero and the harness played
neither the fixture nor the tones. Over 14.08 s the recorded signal had
RMS 0.17106 of full scale, a peak of 0.99997, and 50 samples at or above
0.999 of full scale. Neither tone sequence had any matching slots. This
confirms that elevated input can occur without test playback. The run
did not establish whether the signal came from the room or the capture
hardware and Android audio path. The app debug APK was
`6c5a3762eafe37175aadd77d045823d3fe700801726a3128c857cd2d1fae9ccb` and
the muted input test APK was
`dbe2e9c43724144a496be94b77396cc82de0ba94eac1bc9b5b396e0ff72c3d47`.

Stage the pinned `files/parakeet-cs.wav`, install Orukeet, and grant
microphone access. The test reports signal statistics and word-edit counts.
It keeps microphone samples in memory and does not log the recognized text.

```powershell
adb -s DEVICE shell am instrument -w -e czechPlaybackBoundaries true -e class 'cz.localvoice.app.ExternalSpeakerInstrumentedTest#comparesCzechCaptureWithKnownPlaybackBoundaries' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

For the muted control, set media volume to zero, run the external speaker
probe above without `externalSpeakerSelfControl`, and play no external
audio. Read `rms`, `peak`, and `clipped` in the `result` log entry.

#### Microphone capture at 16 and 48 kHz

The offline Huawei YAL-L21 requested mono PCM16 at 16 kHz and 48 kHz from
Android's built-in microphone with `VOICE_RECOGNITION`. It played the pinned
English and Czech weekday WAVs at media volume 10 of 15, with two captures
per clip and rate in alternating order. The test converted the 48 kHz PCM
to 16 kHz with a low-pass filter and checked the filter with a passband tone
and a tone above the output Nyquist limit. Both sets then used the same
energy gate, VoxLingua and Orukeet. Rates refer to the PCM delivered to the
test. Captures used the same phone speaker and took place sequentially.

VoxLingua returned the expected language for all eight microphone captures
and both digital controls. Orukeet transcribed both digital controls exactly.

| Fixture | 16 kHz word edits, rounds 1 and 2 | 48 kHz word edits, rounds 1 and 2 |
| --- | --- | --- |
| English, 17 words | 4, 0 | 0, 0 |
| Czech, 5 words | 0, 0 | 0, 1 |

With no fixture playback, the ordinary speech gate opened at both rates in
round 1. The input RMS was 0.0428 of full scale at 16 kHz and 0.0869 after
the 48 kHz conversion. The raw 48 kHz capture contained 273 clipped samples.
In round 2 the input RMS was approximately 0.0015 at both rates and
neither opened the gate. This documents variation in the captured signal
during the test. The recorder could still pick up sounds in the room.

The differences were concentrated in two captures. This pilot compares
end-to-end input paths and leaves the source of the raised input level open.
It gives no basis to change the app's capture rate. The test keeps audio in
memory and reports only aggregate signal and recognition metrics.

Stage the same pinned WAVs as for the short-language test. Install VoxLingua
and Orukeet, grant microphone access, and set audible media volume.

```powershell
adb -s DEVICE shell am instrument -w -e microphoneCaptureRates true -e class 'cz.localvoice.app.ExternalSpeakerInstrumentedTest#comparesMicrophoneCaptureRates' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Speech admission with no test playback

On the offline Huawei YAL-L21, the test interleaved six 6-second recordings
without test playback and three recordings of known speech from its built-in
speaker. It verified the built-in microphone at 16 kHz. The harness applied
Selia Speak's ordinary energy gate, a separate Silero speech check, and the
model trial's audio preparation and Orukeet decode to the same samples. It
kept the audio and transcripts in memory and logged only aggregate metrics.

In the first run the energy gate admitted all six recordings made without
playback. Silero reported speech in three. Orukeet returned no words in five
and one word in one, which Silero also admitted. The latter recording may
contain room speech. The generated 180 Hz tone and seeded low-pass noise
both passed the energy gate and neither passed Silero or yielded words.
The three microphone speech controls had 2, 0 and 1 word edits in Czech,
English and Czech respectively. The digital controls had 1 edit in Czech
and 0 in English. JUnit completed in 83.617 s.

A second run had an RMS of 0.00136 to 0.00145 of full scale across the six
recordings without playback. None of the recordings passed either speech
check or produced a transcript. The three microphone speech controls had 0,
0 and 1 edits. Mixing the loudest unplayed recording into the gated Czech
fixture kept the same one-edit result as the clean control, at both original
speech gain and +10 dB. This mix used the recorded background level. JUnit
completed in 82.129 s.

A third run had an unplayed background RMS of 0.00134 to 0.00140. Again,
neither speech check admitted any of those six recordings. The test used
the recording with the highest RMS as the background for two paired mixes.
It also amplified that same background from 0.00140 to 0.043 RMS before
mixing, to match the elevated level measured in the first run. It reused
the same gated Czech samples at each speech gain.

| Gain applied to the Czech speech | Clean edits | Background at recorded level | Same background at 0.043 RMS |
| --- | ---: | ---: | ---: |
| Original | 1 | 0 | 11 |
| +10 dB | 1 | 0 | 10 |

Both amplified-background mixtures passed the two speech checks, and neither
had clipped samples. Orukeet returned no words at the original speech gain
and six words at +10 dB. The three fresh microphone speech controls had 1,
0 and 1 edits. This digitally mixed control demonstrates sensitivity to the
background at the tested level. The amplified waveform differs from the
one recorded during the first run, so the cause of the original elevated
input remains open. JUnit completed in 83.302 s. All three runs verified the
restored APKs and settings hashes.

Stage the pinned `files/parakeet-cs.wav` and `files/parakeet-en.wav`, install
Orukeet, and grant microphone access. Use an audible media volume. The test
records only while its activity is open.

```powershell
adb -s DEVICE shell am instrument -w -e microphoneSpeechAdmission true -e class 'cz.localvoice.app.ExternalSpeakerInstrumentedTest#comparesSpeechAdmissionOnUnplayedMicrophoneInput' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

##### Paired background suppression on the same samples

Add `-e microphoneNoiseProfile true` to the speech-admission command. The
comparison decodes the original samples, the existing 100 Hz high-pass
output and a power-subtraction output with the same Orukeet model and
the same outer decode range. The last variant uses 32 ms Hann windows
with 16 ms overlap and a 10% amplitude floor. The test asserts that a
zero-noise profile reconstructs the input and that a matching profile
attenuates an isolated tone before comparing the speech fixtures.

For live microphone captures the profile comes from the preceding
recording without test playback. For the digital mixes the harness uses
a separate unplayed recording and scales its profile to the known
background level in the mix. A live recording does not provide that
level independently of the speech. The models and test inputs stay on
the device. Only edit counts, timing and signal statistics are logged.

Two offline runs on the USB-connected Huawei took 101.145 and 100.600 s.
Each scored 14 inputs, including three speaker-to-microphone controls.
The table gives word edits for the first and second run in that order.

| Input | Original | 100 Hz high-pass | Profile subtraction |
| --- | ---: | ---: | ---: |
| Czech, 0.043 RMS added background | 11, 11 | 11, 11 | 11, 11 |
| Czech at +10 dB, same added background | 8, 9 | 7, 10 | 9, 11 |
| First Czech microphone control | 0, 2 | 1, 1 | 0, 2 |
| Second Czech microphone control | 0, 0 | 1, 0 | 1, 2 |
| English microphone control | 0, 0 | 0, 0 | 0, 0 |
| English, 0.043 RMS added background | 0, 0 | 0, 0 | 0, 0 |

The original-gain Czech mixture produced zero recognized words in both
runs, even though subtraction reduced its RMS from 0.0543 to about 0.043.
Subtraction took 16.9 to 39.9 ms of wall time for profile estimation plus
filtering and regressed multiple Czech inputs. Both original-gain Czech
digital controls had one edit in every variant. The runs used fresh room
captures and paired variants within each run. They did not reproduce the
earlier elevated input directly from the microphone. Neither filter was
enabled in production. The restored APKs, app preferences, Wi-Fi and media
volume passed verification afterward.

##### Local routing and decoding as background rises

Use the same pinned `parakeet-cs.wav` and `parakeet-en.wav`. Install
VoxLingua, Orukeet, Parakeet TDT v3, Nemotron 3.5 Streaming 560 ms and
Zipformer English. The probe captures both fixtures through the built-in
speaker and microphone and two separate backgrounds without playback.
It mixes each background into the same trimmed Czech source at 0.010,
0.025 and 0.043 full-scale RMS. It also mixes 0.043 into the +10 dB Czech
source and the original-gain English source. The pure digital and
microphone controls do not receive added background.

VoxLingua sees each input's production routing window. The probe resolves
the label through the real selection policy with an in-memory Czech
Parakeet, English Zipformer and automatic Orukeet fallback configuration.
Each of the three tested speech models decodes the same outer sample
range for the corresponding input. Manual-language models receive the
fixture language so that a detector mistake cannot explain their word
edits. This separation tests the two stages without writing a transcript
to an editor or changing the installed settings.

```powershell
adb -s DEVICE shell am instrument -w -e localModelsUnderNoise true -e class 'cz.localvoice.app.ExternalSpeakerInstrumentedTest#comparesLocalRoutingAndDecodersAsBackgroundRises' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

The USB-powered Huawei YAL-L21 completed all 15 route decisions and 45
decodes offline in 116.269 s. Both unmodified digital controls and both
microphone controls reached their configured routes. The already-trimmed
Czech control reproduced the [Slovak label on the same decode audio](#voxlingua-with-selias-bundled-onnx-runtime)
and used the automatic fallback. At 0.025 RMS both Czech mixtures
selected Slovak. At 0.043 RMS the unboosted mixtures selected Japanese
and Polish. All four English inputs selected English.

| Czech input, first / second background where applicable | Orukeet edits | Parakeet v3 edits | Nemotron edits |
| --- | ---: | ---: | ---: |
| Unmodified digital fixture | 1 | 0 | 2 |
| Built-in microphone | 1 | 1 | 3 |
| 0.010 RMS background | 4 / 3 | 3 / 3 | 5 / 6 |
| 0.025 RMS background | 11 / 11 | 11 / 11 | 11 / 11 |
| 0.043 RMS background | 11 / 11 | 11 / 11 | 11 / 11 |
| +10 dB speech gain, 0.043 RMS background | 8 / 10 | 7 / 7 | 8 / 7 |

All three models returned zero words for both unboosted Czech 0.043 RMS
mixtures, even with an explicit Czech hint for Nemotron. The +10 dB
control amplified the known speech before adding the noise. It does not
show that amplifying an already noisy recording would recover those words.
All four English inputs had zero word edits across all models. Loaded
decode time totaled 8.62, 15.71 and 43.34 s for Orukeet, Parakeet and
Nemotron respectively. Process CPU totals were 17.47, 15.71 and 43.34 s.
The paired sample gives no basis to change the preset or automatic fallback.
It uses one fixture per language and measures neither model opening nor
battery drain. The original APKs, dictation settings, Wi-Fi, volume and
accessibility settings were verified after restoration.

##### Neural noise suppression on identical Huawei inputs

The Huawei YAL-L21 returned `false` from Android's
[`NoiseSuppressor.isAvailable()`](https://developer.android.com/reference/android/media/audiofx/NoiseSuppressor#isAvailable()).
Two offline runs then compared GTCRN and DPDFNet2 with the original PCM
using the bundled sherpa-onnx 1.13.6 runtime on one CPU thread.

Each run used the same 15 inputs for all three variants. Three were
unaltered digital controls, two were speaker-to-microphone recordings,
and ten were mixes made with that run's two independent recordings
without playback. Media volume was 10 of 15, with USB power. The test
gave each filter 100 ms of final silence and kept the original sample
count and input bounds for both VoxLingua and Orukeet. VoxLingua labels
went through the app's route selection with a temporary configuration. All
transcripts came from Orukeet in automatic mode.

| Result, rounds 1 / 2 | Original | GTCRN | DPDFNet2 |
| --- | ---: | ---: | ---: |
| Czech word edits, 121 reference words per round | 72 / 74 | 116 / 110 | 108 / 91 |
| Czech inputs labeled Czech, 11 per round | 7 / 5 | 7 / 6 | 5 / 4 |
| Czech microphone word edits, 11 reference words per round | 2 / 1 | 18 / 15 | 7 / 7 |
| English word edits, 68 reference words per round | 0 / 0 | 0 / 0 | 0 / 0 |
| Filter process CPU per 95.2 s of input | | 7.32 / 7.09 s | 27.27 / 26.96 s |

Both filters changed the clean Czech label from Czech to Slovak in both
runs. On the first run DPDFNet2 recovered the Czech label on both unboosted
0.043 RMS mixes. Each still had 11 word edits. Both filters worsened
Orukeet's Czech transcript on both microphone recordings. These results
keep both filters in instrumentation. The inputs repeat one utterance per
language. The CPU timings exclude opening the model and provide no battery
discharge measurement.

In addition to the pinned WAVs above, stage `files/gtcrn_simple.onnx`
and `files/dpdfnet2.onnx` from the [sherpa-onnx speech enhancement release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speech-enhancement-models).
The respective SHA-256 values are
`e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534`
and `ce35d6025fc71df0ef10d1540e1b7916837bbfe5f6896deb744508d2cad487a9`.
Keep VoxLingua, Orukeet, Parakeet TDT v3 and Zipformer installed.

```powershell
adb -s DEVICE shell am instrument -w -e localModelsUnderNoise true -e nativeNoiseEnhancement true -e class 'cz.localvoice.app.ExternalSpeakerInstrumentedTest#comparesLocalRoutingAndDecodersAsBackgroundRises' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Capture the `SeliaSpeakExternal` log throughout. Each run should include
two `native_noise_open` rows, 30 `native_noise_effect` rows, 45 route rows
and 45 decode rows. Match each suffixed case to its original case. The test
asserts the clean original controls and reports the measured comparisons
as counts. JUnit completion establishes that the probe ran.

##### No words recognized, then retry in the same editor

On the offline Huawei YAL-L21, the test opened an external editor with
its real Android keyboard. It started the floating microphone and fed
the production capture path silence, a 180 Hz tone that passes the
ordinary speech gate, and the pinned English fixture in sequence. The
audio substituted microphone samples through the existing debug replay
hook. The regular Orukeet recognizer returned no words for the tone.

The baseline reported `Dictation failed. Check the model and try again.`
after processing the tone. The candidate kept the silence notice distinct
and displayed the retry message for the empty transcript. The editor
contents and caret stayed intact after each empty recording. A new
recording inserted all 17 English reference words at the same caret,
and Undo restored the previous text and caret. JUnit completed in
14.767 s. The APKs, dictation settings, Wi-Fi and accessibility settings
matched their original values after restoration.

Stage the pinned `files/parakeet-en.wav`, install Orukeet, and grant
microphone access. Accept the accessibility disclosure, turn off both
cloud tasks and enable the local service when the test logs
`empty_recognition stage=waiting_for_service`.

```powershell
adb -s DEVICE shell am instrument -w -e emptyRecognitionOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsTheExternalFieldWhenRecognitionReturnsNoWords' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Formatting during the wait for contextual cleanup

On the offline Huawei YAL-L21, the floating microphone used direct Orukeet
with the Horizon formatter and Qwen3 1.7B enabled. Qwen's live edits are
deferred on this device. The test replays the pinned Czech PCM at the
capture boundary and lowercases the recognition hypothesis and removes its
final period to isolate formatting.

The external editor showed the capitalized preview while listening. It
held the capitalized text with the final period 629 ms after Stop while
**Use original transcript** was available. Choosing it inserted the exact
recognition result. Undo restored the previous text and caret, and the
second field stayed unchanged. This check covers the editor handoff and
original transcript. The test used USB power and bypassed the microphone.
It did not wait for a contextual correction.

Stage the pinned `context-cleanup/cs-weekday.wav` and install the models
above. Enable the microphone permission and accessibility service.

```powershell
adb -s DEVICE shell am instrument -w -e liveFormatterOverlay candidate -e formatterCleanupHandoff true -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#formatsLiveCzechInAnExternalEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

#### Memory and latency when live cleanup is active

Two prototypes formatted the first preview before a live Qwen edit. On the
Huawei, Gboard's process exited and the concurrent variant failed to complete
the Czech edit. The highest sampled app PSS was 2,990,451 KiB. The cause
of Gboard's exit remains unknown.

The second variant freed Horizon before loading Qwen and kept the formatted
preview for unchanged text. With Orukeet and Qwen3 0.6B, the Czech replay
showed the capitalized preview at 7.589 s and finished the native live edit
at about 22.5 s. Gboard kept its process ID. Stop and Undo passed. The test
checked capitalization and a nonempty editor commit. Czech edit quality and
punctuation before Stop remain unverified. The deferred Qwen3 1.7B workflow
passed the final punctuation and original-transcript checks.

Zipformer and Qwen3 1.7B inserted the exact expected English words before
Stop and passed Undo in both the Preview 31 control and the second variant.
The single pair showed the correction at 30.096 s for Preview 31 and
32.403 s for the variant. The highest sampled app PSS was 3,026,917 KiB
and 3,321,632 KiB, respectively. All editor runs used pinned PCM replays and
USB power. Both prototypes were rejected.

A separate native probe on the same Huawei compared Horizon with the
[pinned MiniLM punctuation and casing export](https://huggingface.co/ldenoue/punctuator-multilingual-minilm-v2/blob/ae4b535bff7058bf0c3abcaacc23aef5e28dbb4e/onnx/model_quantized.onnx).
The MiniLM graph is 34,371,782 bytes, SHA-256
`0cf79a1938fce9534ca58680bf174212641efd78e66ea02931cc41e09b94175e`.
The probe used the ONNX Runtime from the sherpa AAR, two inference threads,
and fresh processes in Horizon, MiniLM, MiniLM, Horizon order. It checked the
output tensor shape for token IDs 100 through 115 with an all-ones attention
mask and zero token types where required.

| Graph | Session open | Mean of eight warm calls | Process peak RSS |
| --- | ---: | ---: | ---: |
| Horizon | 1,186–1,227 ms | 31.42–31.56 ms | 389,964–390,408 KiB |
| MiniLM | 310–317 ms | 8.02–8.29 ms | 73,340–73,716 KiB |

These are standalone graph measurements with synthetic tokens.

#### MiniLM text quality and mapped Horizon weights

Both graphs ran on the Huawei with the app's bundled ARM64 ONNX Runtime
and two CPU threads. The Windows reference tokenizers prepared inputs for
the same 18 [formatting cases](ALTERNATIVES.md#czech-and-english-punctuation-on-huawei)
and two additional Orukeet transcripts. A separate native app test decoded
the original public Czech and English WAVs and passed both word checks.
The probe removed capitalization and sentence punctuation from those two
outputs to test restoration. The MiniLM tokenizer from the pinned revision
had SHA-256 `ecc567c8331b086dc3954c7bfd262f874578f375e9ca1efda78b95aa1d13475c`.

The probe applied the same rendering rules to both models and read MiniLM's
punctuation and casing labels independently. Both kept the word sequence,
the literal `/stop` cases, the date and amount, and the URL. Horizon matched
17 of the 18 references. MiniLM matched the five unchanged controls and
missed all 13 cases that needed edits. It missed initial capitals and
sentence endings and inserted a period where the Czech reference calls for
a clause comma. The median of 19 warm model calls was 29.59–30.18 ms for
Horizon and 7.05–7.10 ms for MiniLM, across two fresh processes per graph.
[MiniLM output labels](https://huggingface.co/ldenoue/punctuator-multilingual-minilm-v2/blob/ae4b535bff7058bf0c3abcaacc23aef5e28dbb4e/config.json)

The follow-up saved the Horizon graph as an optimized ORT file on the same
device. Two conversions yielded the same 268,715,592-byte file with SHA-256
`303f1249d9755635666de5d7271017651938af737b89b19351199ab5760e6425`.
For memory mapping, the probe passed a read-only mapping to
`CreateSessionFromArray`, enabled `session.use_ort_model_bytes_directly`
and `session.use_ort_model_bytes_for_initializers`, and kept the mapping
alive through session release. [ONNX Runtime model loading](https://onnxruntime.ai/docs/performance/model-optimizations/ort-format-models.html#load-ort-format-model-from-an-in-memory-byte-array)

| Horizon loading mode | Session open | Median warm call | PSS after 20 inputs | Private dirty memory after 20 inputs |
| --- | ---: | ---: | ---: | ---: |
| ONNX path | 1,237–1,238 ms | 29.45–29.65 ms | 294,817–294,954 KiB | 279,112–279,120 KiB |
| ORT path | 1,225–1,231 ms | 29.18–31.50 ms | 291,426–291,491 KiB | 275,456–275,468 KiB |
| Mapped ORT | 670–691 ms | 29.27–29.56 ms | 367,065–367,168 KiB | 179,340–179,376 KiB |
| Mapped ORT with `session.disable_prepacking=1` | 463–466 ms | 63.35–65.21 ms | 201,125–201,432 KiB | 13,416–13,436 KiB |

Each loading mode ran twice in forward and reverse order with the same
20 Horizon token sequences. All class IDs matched the ONNX control. The
maximum RSS observed for loading the ORT path was 649,840 KiB, compared
with 390,408 KiB for the ONNX path and 203,636 KiB for mapped ORT with
prepacking disabled. Disabling the CPU arena on the original ONNX graph
saved less than 1 MiB of PSS after inference. Disabling prepacking on that
graph alone saved less than 1 MiB and increased warm median latency.
These are standalone measurements on USB power. The following replay
also exercises mapped ORT with live cleanup in the app on ARM64.

#### Mapped Horizon in the external editor

An experimental Android build loaded the same mapped ORT file with
prepacking disabled. The formatter ran on interim English recognition while
the Qwen3 1.7B cleanup path remained active. Both modes used direct Zipformer,
the same 3.585-second `raw-english-restart.wav`, and the same external native
editor with Gboard. The fixture SHA-256 is
`c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab`.
The test ran a fresh app process for each trial, in current path, mapped,
mapped, current path order. Both modes verified the staged ORT and tokenizer
before recording, warming the OS file cache. The mapped arm passed lowercase
text to the formatter to isolate capitalization. Qwen received the original
recognition text. The current path used the unformatted recognition preview
while waiting for Qwen.

| Trial | First observed text from Start | Known phrase before cleanup | Contextual edit from Start | Process CPU through observed edit | Highest sampled app PSS |
| --- | ---: | ---: | ---: | ---: | ---: |
| Current path 1 | 2,810 ms | 6,414 ms | 31,396 ms | 25,042 ms | 3,041,822 KiB |
| Mapped 1 | 2,843 ms | 6,303 ms | 30,819 ms | 26,337 ms | 3,237,635 KiB |
| Mapped 2 | 2,756 ms | 6,312 ms | 31,219 ms | 26,933 ms | 3,254,187 KiB |
| Current path 2 | 2,792 ms | 6,318 ms | 30,803 ms | 24,510 ms | 3,015,501 KiB |

All four trials matched the same hash of the normalized complete preview and
showed `cancel the appointment` before Stop. Each preserved surrounding
editor text and the second field. Stop committed the expected words, and Undo
restored the original field and caret. Both mapped runs passed the check that
the preview started with a capital letter before the contextual edit.
Native mapped loading took 673 and 777 ms. Gboard kept the same process ID
in all samples. PSS was sampled roughly every four seconds.

This compares the cost of adding live formatting to the current cleanup path.
On this fixture the first text and contextual edit arrived in similar time,
with about 7.5% more process CPU and roughly 200 MiB more sampled app PSS.
Qwen initialization took 12.8–13.4 s and its native edit took 13.7–14.0 s
across the four trials. The experiment ran with injected PCM over USB. Exact
punctuation, longer and mixed-language dictation, microphone capture,
x86_64 execution and unplugged energy remain unverified for this variant.
The experimental loader was left out of the release build.

#### Current editor timing for Gemma on Huawei

The offline Huawei used automatic Orukeet with preview enabled, then
Gemma 4 E2B after Stop. The debug test replayed the pinned English and
Czech retraction fixtures through the real floating microphone and
external editor. Each run used a fresh app process and the existing
GPU cache. Before Stop, the editor showed raw text. Both runs committed
`OK` or `okay`, restored the field and caret with Undo, and left the
other editor field intact.

| Phase | English | Czech |
| --- | ---: | ---: |
| Stop to verified editor commit | 19.364 s | 18.299 s |
| Process CPU during that interval | 11.534 s | 10.523 s |
| Wait for verified file lease | 1 ms | 4 ms |
| Initialize the editing engine | 6.405 s | 5.551 s |
| Edit | 10.261 s | 10.546 s |
| Close the editing engine | 0.800 s | 0.479 s |

Initialization and editing accounted for about 86% and 88% of the two
intervals. The final edit reused the model file lease prepared by the
recording worker.
These are one take per language, with a different spoken fixture in
each. Process CPU includes instrumentation in the app process. The
test measures local work and editor latency on USB power.
[English trace](../.reference/huawei-return-paused/gemma-editor-phases-en-trace.log) |
[Czech trace](../.reference/huawei-return-paused/gemma-editor-phases-cs-trace.log) |
[English device record](../.reference/huawei-return-paused/gemma-editor-phases-en-device.txt) |
[Czech device record](../.reference/huawei-return-paused/gemma-editor-phases-cs-device.txt)

A separate native probe initialized Gemma on the GPU with the model's
existing cache, production conversation settings and speculative
decoding. It ran the same English retraction text twice in fresh
conversations on that engine. Both returned the same accepted edit.
The engine initialized in 5.282 s. The first generation took 10.654 s
and 2.643 s of process CPU. The repeat took 9.001 s and 1.311 s of
process CPU.

LiteRT-LM counted 1,240 input tokens and 11 output tokens in both
trials. Dividing the token counts by the reported rates gives an
estimated 8.3 s of input prefill and 2.3 s of output decoding on the
first trial, and 8.0 s and 0.9 s on the repeat. Reopening only the
conversation still processed the full input prompt. These estimates
come from an instrumented native test supplied with text. The editor
test measured all work from Stop, including final recognition.
Both editor tests and the native test passed. The runner verified
the original APKs, preferences, corpus and accessibility settings
after each run.
[Native trace](../.reference/huawei-return-paused/gemma-native-short-repeat-trace.log) |
[JUnit output](../.reference/huawei-return-paused/gemma-native-short-repeat-test.log) |
[APK hashes and restoration](../.reference/huawei-return-paused/gemma-native-short-repeat-device.txt)

#### Showing the corrected text before Gemma closes

The final result previously arrived with the cleanup worker's completion,
after the native engine closed. The editor now receives the text when the
edit finishes. The worker keeps the native lock through teardown. In the
initial implementation measured below, the service waited for teardown
before showing Undo or accepting another recording.
A JVM test held the worker in teardown. It failed on the previous code
and passed with the separate result. The suite also checked worker failure
and cancellation. All 291 JVM tests, lint, both debug APK builds and
release assembly passed. The two editor runs used the debug build.

On the offline Huawei, one replay per language used the same fixtures and
settings as the timing run above. Both corrected texts were visible in
the external editor before the engine finished closing. Undo was observed
after close and restored the original text and caret in both runs.

| From Stop | English | Czech |
| --- | ---: | ---: |
| Corrected text visible | 17.878 s | 17.604 s |
| Native close completed | 18.224 s | 18.070 s |
| Commit with Undo available | 19.183 s | 18.799 s |

The engine spent 0.358 and 0.481 s closing. The text was visible 0.346 and
0.466 s before close completed. The observations include editor polling.
They establish ordering on these two takes. Process CPU through Undo was
13.402 and 13.084 s with the extra polling used to detect the corrected text.
These runs do not establish a CPU saving.

On this Huawei, the short edits still spend about one second finishing
recognition after Stop, about six seconds initializing Gemma, and about
ten seconds editing. On phones below 6 GiB with Orukeet, the app opens
Gemma after recognition so the two large models do not have to stay
resident together. Longer ordinary passages also take time to generate
because the editor returns the entire revised passage.
[English trace](../.reference/huawei-return-paused/gemma-editor-early-text-en-trace.log) |
[Czech trace](../.reference/huawei-return-paused/gemma-editor-early-text-cs-trace.log) |
[English device record](../.reference/huawei-return-paused/gemma-editor-early-text-en-device.txt) |
[Czech device record](../.reference/huawei-return-paused/gemma-editor-early-text-cs-device.txt)

#### Keeping a committed edit while the engine closes

The initial early-text change left Cancel visible while the service was
waiting for Gemma to close. Once the editor acknowledges the final write,
the service now offers Undo and tracks the live worker in the existing
cleanup drain. A new recording can start only after that worker releases
the native lock. Teardown errors are logged without transcript content.

The debug editor test held Gemma before close on the offline Huawei and
replayed the same English retraction fixture on both builds. With the
initial implementation, the corrected editor text was present but the
test timed out waiting for Undo and found Cancel. With the fix, Undo
restored the text and caret while Gemma was still open. A Start tap during
that interval did not start a capture. After the test released Gemma, the
next recording started and Cancel restored the editor again. The fixed
run passed, along with all 291 JVM tests, lint, both debug APK builds and
release assembly. The runner verified that it restored the handset after
both tests.
[Failing JUnit run](../.reference/huawei-return-paused/gemma-editor-close-window-baseline-test.log) |
[Passing trace](../.reference/huawei-return-paused/gemma-editor-close-window-fixed-trace.log) |
[APK hashes and restoration](../.reference/huawei-return-paused/gemma-editor-close-window-fixed-device.txt)

#### Reducing contextual cleanup time on Huawei

An opt-in probe ran the 15 independent inputs from
`contextRepairsRecognitionErrorsWithoutChangingLiteralText` on the same
initialized Qwen3 1.7B GPU engine. On an empty draft, the candidate dropped
the two examples with prior dictated text and the instructions specific to
editing outside the current passage. It kept the other seven examples and
the same sampler, request schema and result parser. It alternated which
configuration ran first for each input. Neither configuration included any
of the 15 complete inputs in its instructions or examples.

| On the loaded engine | Current prompt | Empty-draft prompt |
| --- | ---: | ---: |
| Accepted cases | 10/15 | 10/15 |
| Median time to first native text | 11.700 s | 11.521 s |
| Median time through validated result | 14.817 s | 14.115 s |
| Median app CPU during one edit | 1.696 s | 1.623 s |

The paired median saving was 186 ms to first text and 218 ms through
validation. All previously accepted cases still passed, including literal
`/stop`, the date and amount, and reported dialogue. On the automatic
Czech scheduling input, both prompts missed the verb, and the shorter
one also lost the weekday correction. The shorter prompt failed the quality check.
The one JUnit invocation passed its baseline-regression assertion. These
timings cover supplied text on USB power and exclude the 12.826 s model
initialization, microphone capture and editor updates.

#### Short replies for unchanged passages

On the offline Huawei YAL-L21, both prompts used one loaded Qwen3 1.7B GPU
engine. The candidate replaced the ordinary-speech instruction and one
example so the model could return `{"op":"keep","text":""}` for text that
needed no changes. The test applied that response as an append of the exact
input. Both prompts saw the same eight Czech and English inputs in alternating
order. None appeared verbatim in the instructions or examples. They covered
unseen repairs, literal `/stop`, a date and amount, reported speech and two
correct paragraphs that required exact preservation.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualKeep true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

`SeliaSpeakQA` logs the chosen operation, the expected-text match, exact input
preservation and per-edit wall and process CPU times. Edit time includes opening
the conversation and applying the response. The run starts with an empty
draft and covers supplied text on USB power.

| Case | Current prompt | Short-reply prompt |
| --- | ---: | ---: |
| Accepted inputs | 7/8 | 6/8 |
| Czech scheduling correction | 16.684 s, correct | 12.402 s, missed |
| Unchanged Czech paragraph | 44.884 s | 58.005 s |
| Unchanged English paragraph | 23.331 s | 26.155 s |

The model chose `keep` once. It returned the unchanged `na úterí` where
the current prompt produced `na úterý`. Both prompts preserved the two
paragraphs character for character, returned literal `/stop`, and missed
`plamene` to `pramene`. The paired median difference was 1 ms faster for the
candidate, with one timed edit per prompt and input. Engine initialization
took 13.638 s before the timed edits. The opt-in JUnit run completed all 16
edits and failed on the Czech scheduling regression. The candidate stays
out of the app.

#### CPU cleanup with a static prompt cache

The Huawei also ran a standalone ARM64 CPU comparison with
[llama.cpp b12758](https://github.com/ggml-org/llama.cpp/tree/5a09582d80600fb5b0a8966e870061bddc8a3732)
and the [Qwen3 1.7B Q4_K_M GGUF export](https://huggingface.co/ggml-org/Qwen3-1.7B-GGUF/tree/daeb8e2d528a760970442092f6bf1e55c3b659eb).
The 1,282,439,264-byte weight file had SHA-256
`d2387ca2dbfee2ffabce7120d3770dadca0b293052bc2f0e138fdc940d9bc7b5`.
The NDK 28.2 build targeted Android API 28 and Armv8.2 dot product with
KleidiAI. Each fresh process used four CPU threads and a 2,048-token context.
The probe rendered the app's full instructions and nine examples with
Qwen3's chat template and used greedy generation with thinking disabled.
The GGUF and production LiteRT-LM quantizations differ.

A seed run cached 951 tokens containing only the static instructions,
examples and the opening user-turn marker. Generating that 108,969,521-byte
cache took 20.98 s. Its SHA-256 was unchanged after the probes, which loaded
it read-only. The timed commands used `llama-completion --no-conversation
--no-escape --no-warmup`, with `--prompt-cache FILE --prompt-cache-ro` for
the cached runs and `--load-mode mmap --no-repack` for the mapped arm.

| Input | Repacked, no cache | Repacked, cached | Mapped without repacking, cached |
| --- | ---: | ---: | ---: |
| English homophone | 22.70 s | 8.77 s | 4.45 s, 4.53 s |
| Czech literal `/stop` | 23.26 s | 8.64 s | 6.83 s, 4.26 s |
| Czech scheduling words | 24.07 s | 9.77 s | 5.34 s |

The repacked mode dropped the English sentence opening with or without the
cache. The mapped mode kept the full sentence and corrected the homophone.
It also preserved literal `/stop`. Five RSS samples during the broader
mapped run reached at most 1,534,324 KiB, versus 2,444,120 KiB RSS in one
repacked snapshot. These are sampled standalone process readings.

With the same 15 text inputs as the LiteRT-LM comparison, the mapped
mode passed 9 of 15, versus 10 of 15 for the current model. It failed the
same five word-choice cases and additionally mistook reported Czech
dialogue for a command, dropping its surrounding sentence. A repeat with
repacking still disabled and no prompt cache produced the same incorrect
reply in 46.79 s. Wall time for the 15 cached requests from
process start through response was 4.43–12.96 s (7.45 s median). Process CPU
time was 15.18–48.86 s (27.06 s median). The LiteRT-LM timings above start
after engine initialization. The CPU measurements cover standalone text
with warm file caches over USB. Microphone capture, keyboard behavior and
battery discharge remain unverified for this runtime. Preview 31 uses
LiteRT-LM.

## Retracting words inside one spoken input

With Qwen3 1.7B on the offline Huawei YAL-L21 GPU, the production prompt kept
all of `Tell him I will be late. Actually, never mind, just say OK.` (11 word
edits against `OK`). It already reduced the Czech `Napiš mu, že přijdu pozdě.
Vlastně nic, napiš jen OK.` to `OK`. The prompt now tells the model that a
retraction such as never mind or forget that, followed by just say or just
write, keeps only the words after it. No example or instruction contains a
test input.

| Probe input set, paired per case | Production | With the retraction sentence |
| --- | ---: | ---: |
| Matched cases | 6/7 | 7/7 |
| English never mind, just say OK | 11 edits | 0 edits |
| Never mind the rain, we will still go | kept | kept |
| Median wall time per edit | 14.3 s | 16.6 s |

The paired comparison alternated which prompt ran first. The candidate was
slower in all seven pairs, by 0.9–10.6 s (median 2.3 s). Prefix caching or
temperature may contribute; the cause is unresolved. The existing
`contextRepairsRecognitionErrorsWithoutChangingLiteralText` suite matched
6/7 inputs before and after the change with identical output text. Both
missed `cs_weekday`. Filler removal was measured separately: an instruction
to drop hesitation sounds changed one English case from 3 to 2 edits and
left the Czech case unchanged, so it was not adopted. On the same run the
long Czech passage lost most of its content with both prompts (102 edits in
152 words). Text cleanup stays experimental and off by default.

```powershell
adb -s DEVICE shell am instrument -w -e cleanupFidelityProbe true -e cleanupFidelitySelfCorrection true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesFullPassageCleanupFidelity' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

## Leaving the app while recording

Before Preview 127, a field that left the screen during recording cancelled
the session and discarded the speech. Now the microphone stops, the captured
speech is recognized, and the result is offered to copy because the original
target is gone. A field that stays focused but changes, such as a moved caret
or a password field, still cancels as before.

On the offline Huawei YAL-L21 with routing on and live preview, the test
opened the separate-process editor, played the pinned `parakeet-en.wav`
through the speaker at media volume 10/15, and pressed Home. The copy offer
appeared about 1.1 s after the preview write lost its target. Four of four
runs that bound the service offered all 17 words without an edit. The
existing `pausedDictationUnsubscribesFromTextAndResumingRestoresTheMicrophone`
check still reported `caret_change_cancelled=true` in two runs. An editor in
the same process as the service can block the main thread while the target
is checked, so this check uses the separate-process editor.

```powershell
adb -s DEVICE shell am instrument -w -e targetLostDictation true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#offersTheDictationWhenTheTargetDisappearsWhileRecording' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Start with the accessibility service off and enable it after
`target_lost_dictation stage=waiting_for_service` appears.

## Spoken correction cue

The optional cue uses the recognizer's sentence boundaries. A complete cue
sentence between a previous sentence and a restatement produces an alternative.
The app writes the recognized transcript and accepts the alternative only on
tap, through the same editor and selection checks as **Use shorter edit**.
The cue branch skips text generation. Quoted cue text, repeated cue
sentences, and a cue without the preceding sentence or restatement keep the
transcript. JVM tests configured for API 28 cover English and Czech text,
sentence boundaries, quotation, missing context, saving and clearing the cue.

On the offline Huawei YAL-L21, Orukeet decoded the synthetic English fixture
into a native editor with the previous selection `selected` between `Before`
and `After`. The editor showed the whole recognized dictation, including the
first invoice sentence, the obsolete time, the cue, and the replacement.
Tapping **Use shorter edit** left the invoice sentence and the corrected
review time at six. Undo restored the field and the noncollapsed selection.
The offer appeared 1,349 ms after Stop with pinned PCM and cleanup off. With
cleanup on and speaker playback through the hardware microphone at media
volume 10/15, the two runs showed the offer after 1,507 ms and 1,486 ms. The
second run used the final Unicode word boundary check. The device was on USB
power and ran debug builds. These timings include recognition and insertion.
The separate speaker control with the cue and cleanup off committed the
complete recognized text in 1,439 ms, offered only Undo, and restored the
same selection. The dashboard check saved the phrase, reopened it with the
saved value, then cleared it and verified the original settings digest.

Stage `files/correction-en.wav`, a 16 kHz, mono, PCM16 fixture with SHA-256
`924a88f531f640d1645557430e82d5517d88386d11e95ec6e6c4517f93e52eca`.
The fixture uses the offline Microsoft David Desktop voice and 600 ms of
silence between the four sentences: `The invoice is paid. The review starts
at five. Dictation correction. The review starts at six.`

```powershell
adb -s DEVICE shell am instrument -w -e correctionCueOverlay withCleanup -e correctionCueMicrophone true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#offersLastSentenceCorrectionOnlyWithTheConfiguredCue' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Enable the accessibility service after `oversize_original stage=waiting_for_service`
appears. Use `enabled` or `disabled` to run a control with the editing model off.
Omit `correctionCueMicrophone` for PCM replay. The first setup attempt left
the service binding without a microphone overlay. Installing both debug APKs
with the service off and enabling it after the editor opened restored the binding.

### Skipping live cleanup when the cue is present

The floating microphone keeps the raw preview when it recognizes the
configured cue. It drops a queued edit and cancels any active generation
for an earlier hypothesis. A later hypothesis without the cue can resume
live cleanup. Preparation already started on earlier words can finish.
The JVM regression checks cancellation, resumed editing, and reuse at Stop.

On the offline USB-powered Huawei YAL-L21, both builds routed the pinned
`parakeet-en.wav` through the hardware microphone to Orukeet in an external
WebView. Qwen3 0.6B was enabled and the short cue `Ask` appeared in a live
preview. Both builds committed all 17 words and Undo restored the field
and caret. The baseline requested semantic model
verification. The candidate made no such request. An earlier Zipformer
pair with Qwen3 1.7B requested verification in both builds, which can
happen before the cue appears in an interim hypothesis. This comparison
observes work started during dictation. It does not measure battery draw.

```powershell
adb -s DEVICE shell am instrument -w -e webDictation true -e webDictationCue candidate -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#routesDictationIntoALocalWebEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Use the [external WebView setup](#repeating-the-webview-check-in-a-separate-app)
with Orukeet and Qwen3 0.6B installed. Use `baseline` against the previous
app with the same test APK.

### Czech correction followed by English in the same editor

On the offline Huawei YAL-L21, the built-in speaker played a synthetic Czech
cue and then the pinned English fixture into the hardware microphone at media
volume 10/15. VoxLingua routed the two separate recordings to Orukeet (`cs`)
and Zipformer (`en`) with both automatic fallback options off. The test
replaced the selection `selected` in `Before selected After` each time.
It checked the final model and language for each recording.

The Czech transcript contained all the expected words before confirmation.
**Use shorter edit** removed the obsolete Tuesday sentence and the cue.
The rest of the field matched the original insertion character for character,
including the invoice sentence, the Thursday restatement, and the text on
both sides. The English control matched all 17 reference words and had no
correction offer. Undo restored the exact field and selection `7..15` after
both recordings. Stop to the observed Czech offer was 5,633 ms. Stop to the
English insertion with Undo was 2,909 ms. The test ran against Preview 66
source in a debug build with the phone on USB and contextual cleanup off.
The first attempt expired its five-second route-log wait. The passing test
waits for the editor commit before checking the final routing log.

Two complete runs passed. The second showed the offer at 5,504 ms and
the English insertion at 3,000 ms. Two other microphone runs selected
Czech Orukeet and failed the exact reference before confirming the edit.
The initial transcript in the first of those runs omitted `Faktura`.

The optional `routedCorrectionOnsetAudit` repeats decoding on the same captured
samples. On the second failure, the production range produced one word edit
and missed the first word. The full capture recovered the word with zero edits.
The audit also decoded the padded digital playback buffer with ordinary trim,
with just the original start restored, and with both ends restored. Ranges
below use exclusive ends at 16 kHz.

| Input | Samples used | First word correct | Word edits |
| --- | ---: | --- | ---: |
| Microphone, production trim | 15,040 to 136,320 | No | 1 |
| Microphone, full | 0 to 145,280 | Yes | 0 |
| Digital, ordinary trim | 10,560 to 131,840 | No | 1 |
| Digital, original start | 0 to 131,840 | Yes | 0 |
| Digital, full | 0 to 141,533 | No | 1 |

This establishes sensitivity to the start boundary for this fixture. Restoring
both boundaries is not a general remedy. The earlier paired onset corpus also
recorded regressions for a uniform shift, so production bounds are unchanged.

Stage the pinned `files/parakeet-en.wav` and `files/correction-cs.wav`. For
the Czech file, use the local Microsoft Jakub (`cs-CZ`) voice with the default
Windows `SpeechSynthesizer.SynthesizeTextToStreamAsync` settings. Synthesize
each sentence separately, including its period. The sentences are `Faktura je
zaplacená. Schůzka bude v úterý. Oprava diktátu. Schůzka bude ve čtvrtek.`
Retain each sentence from the first to the last sample with absolute value
above 16, inclusive. Join them with 9,600 zero samples between neighbors and
write mono 16 kHz PCM16 WAV. The 7.846 s fixture's SHA-256 is
`220a62b3f744e5d54b80c8f4f0768eb9915114bb6c40346588c1eba4eaccb94f`.

```powershell
adb -s DEVICE shell am instrument -w -e routedCorrectionCzechSha256 220a62b3f744e5d54b80c8f4f0768eb9915114bb6c40346588c1eba4eaccb94f -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#offersACzechCorrectionThenSwitchesToEnglishInTheSameEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Install the three models and enable the accessibility service after
`routed_correction_cue stage=waiting_for_service`. If the service remains in
Android's binding state, reinstall both debug APKs with the service off before
retrying. Add `-e routedCorrectionOnsetAudit true` to log sample ranges and
word-edit counts under `SeliaSpeakQA`, without transcript text. This is a
speaker-to-mic fixture check. Natural speech, code switching within one recording,
and battery discharge are separate checks.

#### Earlier speech before the ordinary trim

The padded digital cue lost 160 ms of source audio at its ordinary start.
That interval included five consecutive 20 ms frames above the ordinary
energy threshold. A short drop in energy separated them from the run that
admitted speech. A candidate checks up to 320 ms before the existing cut
for an 80 ms speech run, using the same centered energy threshold. It applies
the existing start padding to that run and keeps the original decode end.
The probe leaves speech admission and language routing unchanged. It pairs
the same PCM across variants and, where the start changes, also decodes the
extended range with the added prefix zeroed to control for length and timing.

The first Huawei pilot used the pinned cue WAV and three speaker-to-mic
captures. With the digital WAV, extending from sample 10,560 to 7,040 fixed
the first word and took the transcript from one word edit to zero. The end
stayed at 131,840. All three live captures already started at sample zero
and had zero edits. They did not exercise the candidate.

A repeat with the matched-length zero prefix kept the first-word error.
Keeping the recorded samples again recovered the word with zero edits.
On the pinned 24-case FLEURS set, the same bounds rule triggered on two
microphone captures. Both improved by word-edit count. The other 46 paired
inputs had identical word-edit counts and first-word results. The total
counts below are per source and language.

| Source | Reference words | Ordinary trim edits | Retained opening edits | Correct first word, both variants |
| --- | ---: | ---: | ---: | ---: |
| Czech digital | 190 | 48 | 48 | 10/12 |
| Czech microphone | 190 | 101 | 98 | 7/12 |
| English digital | 260 | 45 | 45 | 12/12 |
| English microphone | 260 | 70 | 68 | 10/12 |

For `cs-9505050723297396822.wav`, the three variants had 24, 21, and 14
edits. For `en-13070914954918539330.wav`, they had 14, 12, and 15. The last
number is the matched-length zero prefix. The added samples are necessary
for recovering the Czech cue word in its controlled comparison. Different
decode alignment can also change the result, as the FLEURS controls show.

The production change uses this rule only in Orukeet's final batch decode
with an ordinary onset and no explicit language split. The retained range
does not feed the detector or change when recording qualifies as speech.
On the production-code build, two of three cue captures missed the first
word under the ordinary trim. Both recovered it when the earlier recorded
samples were retained, with zero word edits. Matched-length zero prefixes
still missed it on both captures. The remaining capture already had zero
edits. The exact-word assertion through the final batch entry point passed.
The floating microphone test also passed with the correction and Undo in the
same editor, followed by English on Zipformer. The ordinary-trim control
decoded from that exact Czech recording still missed the first word. The
Czech edit offer appeared 5,371 ms after Stop. The subsequent English text
and Undo appeared after 2,813 ms.

Use the prepared cue WAV above and the [pinned onset corpus](#orukeet-onset-on-identical-recordings).
The `cue` run also sends its digital fixture through the ordinary batch
entry point and asserts the exact expected words.

```powershell
adb -s DEVICE shell am instrument -w -e orukeetOnsetGuard cue -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#comparesOrukeetWithSpeechBeforeTheTrim' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Replace `cue` with `corpus` for the 24-case comparison. The tests use
USB power, public or synthetic inputs, and offline inference. They do not
measure unplugged battery use or establish general first-word accuracy.

## Frozen Czech and English comparison on Huawei

A Huawei YAL-L21 on Android 10 ran 200 offline editor attempts on USB.
The 40 inputs consisted of 24 single-language controls and 16 Czech
and English combinations. The Czech recordings had earlier
single-language results. The English recordings and mixed pairings
were held out. The
[frozen manifest](../.reference/fixtures/heldout-bilingual-v1/cases.tsv)
and the [acceptance plan](../plan.md#frozen-czech-and-english-acceptance-comparison)
pin the inputs, order and gates.

The three digital PCM arms used the same debug app and test APKs.
The microphone arms used the same locally test-signed release app
and test APKs, the Huawei speaker at volume 8 of 15 and the Huawei
microphone. Their app SHA-256 was
`8f7ea4ea491e6888b0308390c8b23b0dd6f4c0fbcfa0a1a2207a3ddb7591e75d`
and their instrumentation SHA-256 was
`c925aaa9a9727eda508c52afd9723655f7617a3604a6ab6cdcdb5fe428d2dc4d`.
The original APKs, settings and fixtures were restored and verified
after the runs. In the digital fallback-enabled arm, all eight
paused inputs used Orukeet, and none of the 24 controls switched to
it. At release, missing inserts count as word deletions.

| Mode | Inserts with Undo | Control edits / 492 words | Mixed edits / 492 words | Zero-added-pause edits / 252 words | Mixed low coverage / 16 | Mixed median Stop (s) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Digital, fallback disabled | 40/40 | 79 | 280 | 145 | 16 | 1.149 |
| Digital, fallback enabled | 40/40 | 78 | 126 | 111 | 5 | 4.068 |
| Digital, direct Orukeet | 40/40 | 22 | 34 | 19 | 1 | 2.043 |
| Microphone, fallback enabled | 29/40 | 294 | 308 | 101 | 13 | 2.614 |
| Microphone, direct Orukeet | 25/40 | 393 | 204 | 74 | 7 | 2.030 |

CPU is Android process time, including in-process instrumentation.
Recording time runs from the Start tap to Stop. Post-Stop time ends
when the editor outcome is observed, including polling before an empty
result. The table counts every attempt. Its deltas subtract the
fallback-enabled statistics from the direct statistics. Each mode ran
once in a fixed order on the same handset.

| Mode | Group | Ready CPU (ms per 10 s) | Recording CPU median / sum (s) | Post-Stop CPU median / sum (s) |
| --- | --- | ---: | ---: | ---: |
| Digital, fallback disabled | control | 56 | 3.061 / 84.981 | 1.100 / 27.039 |
| Digital, fallback disabled | mixed | 56 | 3.747 / 65.424 | 1.385 / 24.986 |
| Digital, fallback enabled | control | 57 | 3.461 / 99.328 | 1.273 / 30.810 |
| Digital, fallback enabled | mixed | 57 | 3.980 / 82.907 | 5.891 / 82.961 |
| Digital, direct Orukeet | control | 67 | 5.210 / 127.277 | 1.835 / 38.846 |
| Digital, direct Orukeet | mixed | 67 | 6.049 / 99.459 | 3.529 / 54.756 |
| Microphone, fallback enabled | control | 236 | 2.425 / 61.633 | 1.265 / 38.747 |
| Microphone, fallback enabled | mixed | 236 | 2.553 / 62.647 | 4.442 / 76.121 |
| Microphone, direct Orukeet | control | 265 | 5.035 / 124.653 | 3.252 / 80.217 |
| Microphone, direct Orukeet | mixed | 265 | 5.974 / 95.316 | 3.508 / 60.889 |
| Digital, direct minus fallback enabled | control | +10 | +1.749 / +27.949 | +0.562 / +8.036 |
| Digital, direct minus fallback enabled | mixed | +10 | +2.069 / +16.552 | -2.363 / -28.205 |
| Microphone, direct minus fallback enabled | control | +29 | +2.610 / +63.020 | +1.987 / +41.470 |
| Microphone, direct minus fallback enabled | mixed | +29 | +3.421 / +32.669 | -0.934 / -15.232 |

Both release modes exceeded the fixed 20% WER limit without added
pauses. The routed arm scored 40.1% and direct Orukeet scored 29.4%.
The checker and the independent review of the plan agree on recording
that limit for this handset and retiring this cohort.

Fallback with routing passed the digital control gate. It missed the
release gates for 40 inserts with Undo, 15% mixed WER and phrase
coverage. The direct release also missed the 40-insert gate. It had
seven low-coverage mixed takes against a limit of one. Its 2.030 s
median mixed Stop passed the 5.0 s limit. Its control WER was 79.9%
versus 59.8% with fallback enabled and its control median Stop was
16.502 s versus 1.079 s. Both differences exceeded the direct
comparison margins.

The comparison guides configuration evaluation. An application rating
requires independent evidence beyond these recordings and this handset.
The microphone runs used new captures, and every language switch also
changed the recorded speaker.

Direct Orukeet made fewer edits in eight of the 16 microphone pairs,
the same number in six, and more in two. The
[trace index](../.reference/huawei-return-paused/README.md#frozen-bilingual-configuration-comparison)
links each run and the [scorer output](../.reference/huawei-return-paused/heldout-v1-summary.txt).

The release trace recorded a missing-route dialog for each of the
eleven routed attempts without an insertion. The harness cancelled
each dialog and verified editor restoration. All fifteen direct
attempts without an insertion reached the Undo wait limit. Four had
nonempty live text. The release traces do not expose the cause of the
direct failures.

In the separate
[same-capture diagnosis](../.reference/huawei-return-paused/README.md#same-capture-diagnosis-outside-the-acceptance-set),
the Huawei's ordinary gate accepted all four speaker-to-microphone
inputs. VoxLingua rejected all four for the configured routes after
labeling them `mi`, `is`, `pt` and `fo`. On identical PCM, direct
Orukeet returned a blank English result and unrelated words in the
other three cases. Both modes returned text on the digital controls.
The benchmark ran production final recognition without a live model
or editor, so it reproduces the failure before insertion on these
inputs. It does not distinguish the speaker, Android audio processing,
and ambient sound.

## Review

Independent core review found stale AudioCapture cleanup and cancellation missing
between batch-ASR chunks. Per-recording resource ownership and coroutine checks
address both; the real-method ownership regression passes. Opus added coverage
for reusing a live cleanup result at Stop and for multilingual chunk boundaries.
Daybreak verified the sensitive-field and download fixes by reading the source.
These reviews did not measure power, prove native inference can be interrupted,
or exercise every editor.

Languages beyond the measured samples are declared by the models.

## Current candidate routing and workload on Huawei

The offline Huawei YAL-L21 ran four fixed PCM fixtures through its
accessibility overlay and external editor. The debug APK carried production
patch `809c2f1c555853c2b9fc2e277a8bc6367ac55f3a` at base `f8e5ee1`.
Language-change fallback ran off once and on twice, in that order. The
English and Czech-only controls and both mixed orders committed and passed
Undo in all 12 takes. Both mixed fixtures had one second of added pause.

| Fixture | Fallback | Final model | Edits | Recording CPU | Post-Stop CPU | Stop to editor | Userspace instructions |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| English | Off | Zipformer | 0/17 | 3.664 s | 0.964 s | 0.881 s | 13.89 to 14.03 billion |
| English | On 1 | Zipformer | 0/17 | 3.562 s | 0.396 s | 0.490 s | 13.60 to 13.64 billion |
| English | On 2 | Zipformer | 0/17 | 3.488 s | 0.472 s | 0.540 s | 13.51 to 13.54 billion |
| English then Czech | Off | Zipformer | 13/15 | 3.992 s | 1.247 s | 1.032 s | 17.87 to 17.96 billion |
| English then Czech | On 1 | Zipformer | 12/15 | 4.006 s | 1.966 s | 1.785 s | 21.59 to 21.69 billion |
| English then Czech | On 2 | Zipformer | 12/15 | 3.993 s | 1.910 s | 1.730 s | 21.55 to 21.62 billion |
| Czech then English | Off | Zipformer | 13/15 | 2.156 s | 3.415 s | 3.175 s | 19.53 to 19.63 billion |
| Czech then English | On 1 | Orukeet | 7/15 | 2.036 s | 6.649 s | 5.887 s | 29.23 to 29.27 billion |
| Czech then English | On 2 | Orukeet | 7/15 | 1.975 s | 6.345 s | 5.390 s | 29.15 to 29.18 billion |
| Czech only, three phrases | Off | FastConformer | 8/26 | 2.138 s | 1.552 s | 1.220 s | 12.73 to 12.79 billion |
| Czech only, three phrases | On 1 | FastConformer | 8/26 | 2.593 s | 1.907 s | 1.386 s | 16.28 to 16.33 billion |
| Czech only, three phrases | On 2 | FastConformer | 8/26 | 2.675 s | 1.880 s | 1.433 s | 16.26 to 16.32 billion |

Both enabled Czech-first runs prepared FastConformer for Czech, detected
English with that model open after Stop, and decoded the final text with
Orukeet. The English-first runs detected `ka` on the two-second Czech window
after the pause, then `en` on the final opening check. Zipformer kept the
final route. The long Czech control exercised extra detection and stayed
on FastConformer in both enabled runs.

The three ten-second Ready windows used 50, 92 and 149 ms of app-process CPU.
The instruction range includes the intervals contained in the recording
and editor span at its lower bound and all overlapping 200 ms intervals at
its upper bound. CPU includes the in-process test instrumentation. The
phone stayed connected to USB. These measurements cover computation.
Battery discharge, spontaneous bilingual speech and live microphone
accuracy remain outside this run.

[Routing and CPU trace](../.reference/huawei-return-paused/current-candidate-routes-cpu-v2-trace.log),
[hardware counters](../.reference/huawei-return-paused/current-candidate-routes-cpu-v2-simpleperf.csv),
[JUnit output](../.reference/huawei-return-paused/current-candidate-routes-cpu-v2-test.log)
and [APK identities and handset restoration](../.reference/huawei-return-paused/current-candidate-routes-cpu-v2-device.txt).
The matrix took 185.606 s. The first launch stopped before the first case
because the English fixture was absent. The successful run staged the
pinned English fixture and removed it afterwards.

### Reusing verified VoxLingua files during a live pause check

The continuous Zipformer preview verifies VoxLingua before it sets up the
detector. Checks after a pause now reuse that verified detector within the
same recording. A pause check that opens its own detector still verifies
the files. The change removes a repeated call into the session verifier.
The session already reused its file lease, so this call did not hash the
files again.

The offline Huawei repeated rows 9, 13, 14 and 44 from the preceding
workload run, once with fallback off and twice with it on. The 12
same-input takes kept their preview and final routes, the preview and
committed words, and Undo. Both builds made two live pause checks with
the continuous Zipformer detector. Both checks returned `ka` on 32,000
samples. Those candidate checks each skipped the repeated verifier call.

Median Stop to editor was 1.410 s before and 1.409 s after the change.
Median process CPU while recording was 3.082 s and 3.032 s. Median
process CPU after Stop was 1.894 s and 1.897 s. The two takes that used
the changed path ranged from 21.55 to 21.69 billion userspace instructions
before and 21.68 to 21.87 billion after. These were successive USB runs
with in-process instrumentation. They establish the same observed
outputs and do not resolve the cost of the skipped call.

All 303 JVM tests, debug and release lint, both debug APK builds, the
release build and the Huawei instrumentation test passed. The original handset APKs, settings,
corpus, accessibility service and offline network state were verified.
[Comparison](../.reference/huawei-return-paused/skip-redundant-live-verification-summary.txt) |
[Candidate trace](../.reference/huawei-return-paused/skip-redundant-live-verification-trace.log) |
[Hardware counters](../.reference/huawei-return-paused/skip-redundant-live-verification-simpleperf.csv) |
[APK identities and handset restoration](../.reference/huawei-return-paused/skip-redundant-live-verification-device.txt)

### Reusing speech confirmation for a matching live ending

Zipformer can retain the Czech language and speech confirmation from its
post-pause window. At Stop, the window must start at or after the identified
pause and its samples must exactly match the final capture. Silero starts at
the first sample of the tested span and resets its state for each gain, so
repeating it on that slice supplies the same input. Stop still checks speech
in the opening and validates the language change. Endings without live speech
confirmation use their usual checks.

Two debug builds ran the same pinned English-to-Czech PCM, with a
one-second pause, through the offline Huawei editor. Both retained the
96,000-sample live Czech window starting at sample 83,840 and used the
prepared Orukeet to decode once. Both showed the same mixed preview and
inserted the same text with one edit in 28 words. The baseline's repeated
Silero check took 29.990 ms. The candidate skipped that call.
The four single-language controls kept their final models and exact text
with zero edits. All ten committed takes passed Undo. Both cancel takes
restored the original text and caret. The runner verified the original
APKs, preferences, corpus and accessibility settings after each build.

| Mixed recording | Baseline | Candidate |
| --- | ---: | ---: |
| Recording CPU | 8.136 s | 8.152 s |
| CPU after Stop | 6.781 s | 6.487 s |
| Stop to editor ready | 4.672 s | 4.565 s |

These single USB runs measure the app process, including instrumentation.
They isolate the removed check, while the full Stop and CPU differences
include normal run-to-run variation.

Both modified JVM cases failed with the redundant recheck and passed with
the change. Their controls include changed PCM, preview overflow and
missing speech in the opening. All 303 JVM tests, debug and release lint,
and the app, test and release builds passed.

[Baseline trace](../.reference/huawei-return-paused/matched-ending-speech-baseline-trace.log) |
[Baseline result](../.reference/huawei-return-paused/matched-ending-speech-baseline-test.log) |
[Baseline APKs and restoration](../.reference/huawei-return-paused/matched-ending-speech-baseline-device.txt) |
[Candidate trace](../.reference/huawei-return-paused/matched-ending-speech-candidate-trace.log) |
[Candidate result](../.reference/huawei-return-paused/matched-ending-speech-candidate-test.log) |
[Candidate APKs and restoration](../.reference/huawei-return-paused/matched-ending-speech-candidate-device.txt)

### Audio and app CPU during editor dictation on Huawei

On the offline Huawei YAL-L21 with USB connected, the current debug build
ran rows 9 and 43 of the editor matrix with language-change fallback off
once and on twice, in that order. Each arm began with ten seconds in Ready
with the keyboard visible. The test kept the microphone capture path active
and replaced its input with pinned PCM. Every take committed and Undo
restored the text and caret.

| Workload | Fallback | Final model | Edits / words | Stop to editor | App CPU during recording | App CPU after Stop | Audio service and HAL CPU during recording |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| English | Off | Zipformer | 0/17 | 0.868 s | 3.677 s | 1.008 s | 0.75 to 0.95 s |
| English | On 1 | Zipformer | 0/17 | 0.421 s | 3.437 s | 0.351 s | 0.74 to 0.89 s |
| English | On 2 | Zipformer | 0/17 | 0.538 s | 3.486 s | 0.417 s | 0.77 to 0.91 s |
| English, Czech, English | Off | Zipformer | 16/54 | 0.833 s | 9.031 s | 1.162 s | 2.97 to 3.10 s |
| English, Czech, English | On 1 | Orukeet | 1/54 | 3.507 s | 12.529 s | 6.198 s | 2.92 to 3.03 s |
| English, Czech, English | On 2 | Orukeet | 1/54 | 3.543 s | 11.836 s | 6.253 s | 2.96 to 3.07 s |

The app used 50, 151 and 195 ms of CPU in the three ten-second Ready
windows. The audio service and Huawei's audio HAL together used at most
80 ms of CPU per Ready window. English recordings lasted 6.5 to 6.6 s.
Mixed recordings lasted about 22.4 s. On this mixed input, enabling fallback
added 7.896 to 8.534 s of app CPU from recording start to editor ready.
The audio-service and HAL ranges overlapped across all three mixed takes.

App CPU comes from the test's phase markers and includes in-process
instrumentation. The shell sampler read `/proc/<pid>/stat` at 100 ticks per
second and checked PID and process start time across each interval. CPU
ranges use the nearest complete sample batches inside and outside each
phase. All 21 app measurements agreed with the corresponding `/proc`
bounds within two ticks. The sampler also recorded the editor process,
keyboard, `system_server`, SurfaceFlinger and whole-device busy ticks.
These counters include unrelated work. The sampling batches took a median
138 ms, and the sampler and its children used 3.87 to 4.47 s of CPU per
ten-second Ready window. Whole-device totals therefore describe the
instrumented run. This test provides no estimate of battery drain or
acoustic recognition accuracy.

The instrumentation passed in 130.356 s. Original APKs, settings and
fixtures were verified after restoration. Selia Speak was bound and the
handset had no active default network. The staged audio and sampler files
were removed.
[Phase totals](../.reference/huawei-return-paused/system-cpu-with-editor-summary.tsv) |
[Raw counters](../.reference/huawei-return-paused/system-cpu-with-editor-counters.csv) |
[Editor and routing trace](../.reference/huawei-return-paused/system-cpu-with-editor-trace.log) |
[JUnit result](../.reference/huawei-return-paused/system-cpu-with-editor-test.log) |
[APK identities and handset restoration](../.reference/huawei-return-paused/system-cpu-with-editor-device.txt)

### Changing the English route on the current Huawei build

The current debug app changed the English route from Orukeet to Zipformer
in Settings and kept FastConformer assigned to Czech. The offline Huawei
YAL-L21 played the pinned clips through its speaker at volume 8 of 15 and
recorded through its microphone. Live preview was off. The final decode
observer confirmed the model and language for all three WebView takes.

| Final model | Edits / words | Stop to editor | Start to editor CPU |
| --- | ---: | ---: | ---: |
| Orukeet, English | 0/17 | 5.491 s | 6.927 s |
| Zipformer, English | 0/17 | 2.832 s | 3.582 s |
| FastConformer, Czech | 1/11 | 1.033 s | 2.935 s |

All three takes inserted text and Undo restored the text and caret. The
Czech take wrote “kcení” for “kácení” and failed the exact-text assertion.
The English takes used separate microphone captures of the same clip in
fixed order. CPU is Android process time including instrumentation.

Two local release builds used versionCode 134 so the original Huawei
installation could be restored at the same version. Both instrumentation
runs stopped before opening the editor. The first runner called a Kotlin
method with the original parameter order after R8 had reordered it in the
app. Preserving `kotlin.jvm.internal.Intrinsics` in the second local build
resolved that call. The runner then stopped on a missing
`androidx.tracing.Trace` class. These attempts collected no release
transcripts. The evaluation APK with versionCode 136 was kept separate.

The original app APK, test APK, preference and corpus hashes matched after
restoration. The handset remained offline with Selia Speak bound, and the
two staged WAV files were removed.
[Debug trace](../.reference/huawei-return-paused/current-debug136-route-settings-trace.log) |
[JUnit output](../.reference/huawei-return-paused/current-debug136-route-settings-test.log) |
[APK identities and restoration](../.reference/huawei-return-paused/current-debug136-route-settings-device.txt) |
[Release runner errors](../.reference/huawei-return-paused/current-release134-runner-errors.log)

### Production build in a standalone editor

The offline Huawei ran the same non-debuggable APK that the first
instrumentation attempt could not start, SHA-256
`790f1e01987e33636ef81cbfa807c33e1950a011d842f85b8ce690e9836e3bff`.
This local build displayed Preview 136 and used versionCode 134 so the
original handset installation could be restored at the same version.
The separate editor played the pinned public clips through the Huawei
speaker at volume 8 of 15. Selia Speak recorded the microphone and wrote
into an ordinary Android EditText. The editor logged its own text
changes. No instrumentation ran inside the dictation app.

The test configured English Zipformer, Czech FastConformer, VoxLingua
and Orukeet fallback on language change. Live preview was on and cleanup
was off. The mixed WAV joined the same English clip and the pinned Czech
clip with one second of added silence. Its SHA-256 was
`e2cb3b59caf530b146fe742980f32a4712cd1e3baa567eb11b5bd1a1d3751286`.

| Input | Final word edits | Approximate Stop to insertion | Undo |
| --- | ---: | ---: | --- |
| English | 0/17 | 1.2 s | Text and caret restored |
| English then Czech | 13/28 | 5.7 s | Text and caret restored |

The mixed preview reached the opening Czech words before Stop. The final
kept the 17 English words and replaced the Czech clause with
misrecognized words. The release editor trace establishes the resulting
text and contains no final-model observation. Stop timing starts at the
device timestamp sampled just before sending the tap.

In each take Undo returned `Before After`. A follow-up keystroke produced
`Before QAfter` at offset 8, confirming that the insertion point was
restored to offset 7. The test editor was removed. The original app,
preferences, corpus and bound accessibility service were restored.
[APK and restoration](../.reference/huawei-return-paused/standalone-release134-device.txt) |
[English editor trace](../.reference/huawei-return-paused/standalone-release134-editor-trace.log) |
[Mixed console excerpt](../.reference/huawei-return-paused/standalone-release134-mixed-excerpt.txt)

## Evaluation APK on Huawei

The offline Huawei YAL-L21 ran the [evaluation APK](../.reference/independent-dictation-check/README.md)
with SHA-256 `0363ec529abe2a7325d8e39db24a18b6ba1390f0033753cdcf8ba60f0ae9cdad`.
The test played the pinned English and Czech clips through the phone
speaker at volume 8 of 15, with a one-second pause. It used the real
microphone and an editor in the test APK. The configured routes were
Zipformer for English, FastConformer for Czech, VoxLingua as detector and
Orukeet on language change.

| Order | Preview edits / 28 | Final edits / 28 | Stop to editor | Undo |
| --- | ---: | ---: | ---: | --- |
| English to Czech | 2 | 11 | 6.703 s | Restored text and caret |
| Czech to English | 18 | 1 | 5.036 s | Restored text and caret |

The English-to-Czech recording failed the existing two-edit gate. Its
English opening was exact after Stop, and none of the reference Czech
words survived. Before Stop, the preview had kept ten of the eleven
Czech words. The Czech-to-English recording passed. The timings end at
the first editor observation with Undo available. The release logs
confirm the editor outcome, and the final native model is unknown. These
two recordings use two speakers and the phone's own speaker output.
Independent bilingual speech and physical Android 11+ remain untested.

The runner restored the original APKs, preferences, corpus and
accessibility settings. Wi-Fi was off and there was no default network
after restoration. [Editor trace](../.reference/huawei-return-paused/independent-apk-huawei-paused-trace.log),
[JUnit result](../.reference/huawei-return-paused/independent-apk-huawei-paused-test.log)
and [APK hashes and restoration](../.reference/huawei-return-paused/independent-apk-huawei-paused-device.txt).

### Replaying the Czech clause on identical audio

The debug follow-up played the same pair of clips three times in each
order. All six takes selected Orukeet at Stop. The batch observer matched
the microphone PCM. Both native clauses were nonempty in each take, and
VoxLingua labeled three-second windows on each side of the split in the
expected order. Reopening Orukeet and decoding the same bounds reproduced
the inserted words in all six takes. Its English clause was exact in
every replay.

| Order | Take | Orukeet Czech edits | FastConformer Czech edits | Parakeet v3 Czech edits |
| --- | ---: | ---: | ---: | ---: |
| English to Czech | 1 | 2 | 0 | 1 |
| Czech to English | 1 | 1 | 0 | 1 |
| English to Czech | 2 | 13 | 0 | 15 |
| Czech to English | 2 | 1 | 1 | 1 |
| English to Czech | 3 | 4 | 0 | 7 |
| Czech to English | 3 | 1 | 1 | 1 |
| Total / 66 Czech reference words | | 22 | 2 | 26 |

Orukeet reproduced the worst Czech result on samples `77920..182079`,
even when it decoded that clause alone. FastConformer decoded all 11
Czech words on the identical interval. The opening, split and editor
write did not account for the difference between the decoders. This
isolates the failure in the debug recording. The separate Release take
has no saved PCM or final model observation to repeat that attribution.

All six editor takes passed Undo. The two English-to-Czech takes with
13 and 4 edits failed the existing two-edit gate. The diagnostic took
210.698 s. These were six captures of one phrase pair. The broader
[matched Czech ending comparison](#comparing-decoders-on-the-same-captured-czech-endings)
includes individual regressions with FastConformer. The production
decoder selection stayed the same.

The original Huawei state was verified after restoration. [Route and replay trace](../.reference/huawei-return-paused/independent-apk-huawei-paused-diagnostic-trace.log),
[JUnit result](../.reference/huawei-return-paused/independent-apk-huawei-paused-diagnostic-test.log)
and [APK hashes and restoration](../.reference/huawei-return-paused/independent-apk-huawei-paused-diagnostic-device.txt).

#### Checking agreement between Czech decoders

One hypothesis for a nonempty Czech clause is to calculate the word
edit distance between the Orukeet and FastConformer transcripts, then
divide by the number of FastConformer words. Both decoders would use
the same samples and bounds. If both transcripts contain words and the
ratio is at least 0.80, score the FastConformer transcript as the
candidate. This ratio can exceed 1 when there are insertions.

A retrospective check used 59 same-range pairs with text in the logs.
It included 48 pause and gated comparisons from 24 inputs in the
[decoder stability probe](../.reference/preview125-decoder-stability/README.md),
five [earlier editor pairs](../.reference/preview125-reference-clauses/README.md)
and the six pairs above. At 0.80, six pairs selected FastConformer.
Five had fewer reference edits and one tied. The 13-edit case had a
ratio of 1.18, while the 4-edit case missed the threshold at 0.36. The
digital `cs-17601571562489382698.wav` pause control went from three to
five edits with FastConformer and had a ratio of 0.60. Several pairs
share a capture or sentence. The threshold was chosen after inspecting
these results.

Keep the threshold fixed for the next paired test. Use Czech clauses
from independently spoken bilingual recordings, including both language
orders and Czech-only controls. Compare each selected transcript with
Orukeet on identical recorded intervals and the actual spoken reference.
Any selected regression rejects the hypothesis. If no pair qualifies,
the test provides no evidence for the rule. A gain with no regressions
warrants an editor and workload test. The rule would need a second decode
before it could choose, and the previous [stability probe](../.reference/preview125-decoder-stability/README.md#results-on-huawei)
measured a 1.062 s FastConformer open on this handset. The rule is a test
hypothesis and has not run in production.

The fixed 0.80 rule was then applied to 13 additional same-range pairs
from five archived Huawei microphone traces. Each eligible Orukeet replay
matched the editor. Three other pairs were excluded because the replay
differed from the editor. The eligible set contains 12 mixed captures in
both orders and one Czech-only control, with four different Czech
utterances. Two Czech endings received an Amharic label on the separate
VoxLingua check, despite the known Czech reference.

On these ranges, always choosing FastConformer would have reduced the
total from 27 to 15 Czech word edits, with nine better results and four
ties. The fixed rule selected zero pairs. The highest disagreement ratio
was 0.5714. This set shows how often the fixed rule misses gains on these
recordings. The earlier digital and microphone regressions still apply
to replacing every Czech clause. The stand-alone release failure has no
saved PCM and supplies no paired decoder result. Decoder selection remains
unchanged. [Per-capture audit](../.reference/huawei-return-paused/decoder-agreement-extra-captures.tsv)

## Microphone capability on Android 16

The review asked whether the accessibility service keeps microphone access
on Android 11 and later without a foreground service. On an Android 16
(API 36) `google_apis` x86_64 emulator, the debug app was installed with
microphone access granted, the service enabled and Android Settings in the
foreground. `dumpsys activity processes` reported the app process at
`curProcState=5` with `curCapability=LCMNFUAT`. `M` is the foreground
microphone capability. The emulator could not show the floating microphone
in the device panel, so recording through it on Android 16 remains
unverified. TalkBack, edge-to-edge insets and OEM keyboards also remain
unverified on Android 11 and later.

```powershell
adb -s EMULATOR shell settings put secure enabled_accessibility_services com.majkeylab.seliaspeak/cz.localvoice.app.VoiceAccessibilityService
adb -s EMULATOR shell settings put secure accessibility_enabled 1
adb -s EMULATOR shell am start -a android.settings.SETTINGS
adb -s EMULATOR shell dumpsys activity processes com.majkeylab.seliaspeak
```

## Restricted settings for an APK installed from a file

On the same Android 16 emulator, the debug APK was opened from the Files
app and installed by `com.google.android.packageinstaller`. Turning on the
service in Accessibility settings showed "App was denied access". App info
then offered **Allow restricted settings** in its ⋮ menu, and choosing it
showed "Restricted settings allowed for Selia Speak". Google's help and
Kaspersky's Czech guide describe the same path; the menu item appears only
after Android has blocked the toggle once.

The setup screen now shows this path while the service is off on Android 13
and later, unless Google Play installed the app. Android exposes no public
API for the restriction itself, so an `adb install` also shows the hint.
In English and Czech the hint appeared under the access button and
disappeared once the service was enabled. The microphone help now shows
only while microphone access is missing.

After restricted settings were allowed, the toggle showed Android's normal
full-control consent dialog. With the disclosure accepted and Zipformer
English downloaded and selected in the app, the floating microphone appeared
above Gboard in Settings search. A tap started a `VOICE_RECOGNITION` capture
at 16 kHz that `dumpsys audio` reported as not silenced. The status bar
showed the microphone indicator and the bubble switched to Stop and Cancel.
Stop released the capture and the field stayed empty. The emulator's host
microphone carried no speech, so recognition through the bubble on Android
16 remains unverified.

## Labels and large text on Huawei, 10 December

On the Huawei YAL-L21 with Android 10, accessibility dumps of the
dashboard, both model catalogs and the expanded catalog filters listed no
clickable or toggleable control without text or a description on itself or
a descendant. The floating microphone, Cancel, Undo, original transcript and
resize controls each set a description in `VoiceAccessibilityService`.
This checks labels only. Spoken TalkBack order and gestures remain untested.

At a font scale of 1.3 the dashboard, setup checklist, catalog filters and
cleanup card wrapped without clipping. "Speech recognition" wrapped to two
lines in the catalog tabs. The row now uses its tallest label's height, so
both halves stay equal.

`uiautomator dump` on this phone set `enabled_accessibility_services` to
null and `accessibility_enabled` to 0. Re-enable the service afterwards and
check that `dumpsys accessibility` lists it as bound.

## One gate for cleanup warm-up and speech engines

A second review of the warm-up guard found three more ways to load a large
speech engine beside Gemma on a phone below 6 GiB: accepting a retry after an
unconfigured language, choosing on-device transcription from a cloud
recording, and cancelling during a native decode. All three open the engine
through `DictationRecognition.openSpeechModel`, so the gate now sits there.
`NativeModelGate` records each open speech engine until its native release
and the cleanup model the dashboard prepares. Preparation waits until no
incompatible engine is open, and opening an engine waits until an
incompatible preparation ends. The earlier session flag is gone. JVM tests
cover both directions, a compatible small model and the wait in
`openSpeechModel`.

On the Huawei the Settings search dictation committed 17/17 words with Undo
on this build, and `defersCleanupWarmupWhenTheDashboardLeavesDuringVerification`
passed with `-e cleanupWarmupVisibility true`.

The same review found an echo case in chunks that split a word: 666 `日`
characters cleaned in two halves grew to 999 when the model repeated the
first half. Echo stripping now counts literal copies of the tail in such
chunks and in tails without words. The JVM regression fails on the previous
code.

## Memory each speech model adds on Huawei

`ModelMemoryInstrumentedTest` opens one installed speech model through
`DictationRecognition.openSpeechModel` in a fresh process, transcribes the
pinned 3.8 s `parakeet-en.wav` (FastConformer: the pinned 10-word Czech
`raw-czech-never-mind.wav`) and logs `VmHWM` minus `VmRSS` before loading.
The Huawei YAL-L21 ran each model once on 10 December, all on USB power.
Every run returned text.

| Model | Added peak memory | Card shows |
| --- | ---: | ---: |
| FastConformer Czech INT8 | 63,992 KiB | 70 MB |
| Zipformer English INT8 | 137,576 KiB | 140 MB |
| Moonshine Tiny English Quantized | 141,408 KiB | 140 MB |
| Whisper Base INT8 | 379,556 KiB | 390 MB |
| Parakeet TDT 0.6B v2 INT8 | 741,492 KiB | 760 MB |
| Orukeet v0.1.0 INT8 | 754,196 KiB | 770 MB |
| Parakeet TDT 0.6B v3 INT8 | 754,288 KiB | 770 MB |
| Nemotron 3.5 Streaming 560 ms INT8 | 781,988 KiB | 800 MB |
| Parakeet Unified English 560 ms INT8 | 783,652 KiB | 800 MB |

The catalog shows these as memory to transcribe a short clip on this phone.
Offline models encode the whole recording, so longer dictations can use
more. Omnilingual, Whisper Tiny and Small and the language detectors were
not measured this way and still show "not measured". The cleanup models were
measured later; see [Memory each cleanup model adds on Huawei](#memory-each-cleanup-model-adds-on-huawei).

```powershell
adb -s DEVICE shell am instrument -w -e memoryModel MODEL_ID -e class cz.localvoice.app.ModelMemoryInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakMemory:I
```

## Release APK without x86_64 libraries

Preview 134's release APK was 72,966,846 bytes and carried both arm64-v8a
and x86_64 native libraries. The x86_64 copies of LiteRT-LM, ONNX Runtime
and sherpa-onnx took about 22 MB compressed and serve only emulators. Release
builds now package arm64-v8a only; debug builds keep x86_64 for emulators.
The unsigned release APK fell to 51,200,510 bytes, 30% smaller. Its five
arm64 libraries have the same SHA-256 as those in the published Preview 134.
Signed with the debug key and installed over the debug build on the Huawei,
the release build launched, reported `primaryCpuAbi=arm64-v8a` and showed
Ready to dictate. The debug test APK cannot instrument a release build
because internal names differ by variant, so the dictation test ran on the
debug build.

## TalkBack on Huawei

On 10 December TalkBack 17.1 was enabled next to the Selia Speak service on
the Huawei YAL-L21. The first injected right swipe placed accessibility focus
on the dashboard's "Ready to dictate" heading, the first item in reading
order. The next ten `adb shell input swipe` gestures, at 120, 250 and 400 ms,
did not move focus. Huawei also showed a persistent "You're in TalkBack mode"
banner. Injected gestures are therefore not a reliable TalkBack driver on this
phone. The earlier label dump found a label for every clickable control it
inspected.

On 11 December the current debug build ran with TalkBack 17.1 and Selia
Speak both bound and Android touch exploration enabled. After dismissing
the TalkBack tutorial, the test used Android's accessibility actions to
focus and click **Start dictation**, **Finish recording** and **Undo the
last insertion** while Gboard and the test editor were open. The bound
Selia service acknowledged two accessibility feedback interruptions, one
during recording and one before Undo. English Zipformer inserted all 17
words from the pinned PCM replay. Undo restored the original text and
selection at `7..15`. The test passed in 29.212 s.

In a separate probe, injected double taps in the editor after focusing
Start did not start the recorder. The passing test uses direct accessibility
actions. The manual navigation order, spoken announcements and physical
gestures remain unverified. Both runs restored the original APKs,
preferences, accessibility settings and touch exploration state. Selia
Speak was again the only enabled and bound service.

Use the [capture interruption setup](#recovering-speech-after-recording-is-interrupted)
with TalkBack enabled. Dismiss its tutorial if it opens and keep the
keyboard visible in the test editor. Run the existing test with both flags.

```powershell
adb -s DEVICE shell am instrument -w -e interruptedCaptureOverlay feedback -e talkBackOverlay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#keepsCapturedSpeechWhenRecordingIsInterrupted' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

[Accessibility action trace](../.reference/huawei-return-paused/talkback-overlay-actions-trace.log) |
[JUnit result](../.reference/huawei-return-paused/talkback-overlay-actions-test.log) |
[Accessibility state and APKs](../.reference/huawei-return-paused/talkback-overlay-actions-device.txt) |
[Injected gesture result](../.reference/huawei-return-paused/talkback-overlay-double-tap-test.log)

## R8 shrinking for release APKs

Release builds now run R8. Native code in sherpa-onnx and LiteRT-LM reads
fields and calls methods by name, and neither library ships keep rules, so
both packages are kept whole. App classes are kept too, so release stack
traces stay readable. R8 shrinks the remaining libraries. The unsigned
release APK fell from 51,200,514 to 27,890,447 bytes. Its dex code fell
from 28,642,988 bytes in three files to 5,337,248 bytes in one.

On the Huawei YAL-L21 a release build with R8 and an otherwise identical
build without it were both signed with the debug key. Each had a discarded
warm-up launch and then 16 cold launches in two alternating rounds, with
`am force-stop` before each `am start -W`.

| Build | Median TotalTime | Range |
| --- | ---: | ---: |
| Without R8 | 459 ms | 452 to 518 ms |
| With R8 | 322 ms | 315 to 346 ms |

The test APK cannot instrument a build that R8 has shrunk, because R8
removes Kotlin standard library methods that only the tests call. A
verification build with the same keep rules plus whole Kotlin, kotlinx,
AndroidX and org.json packages passed the native checks on the Huawei:
streaming Zipformer, Parakeet in Czech and English, VoxLingua routing, live
dictation with local cleanup, and all nine Gemma 4 E2B correction cases.
Five model-free UI and storage classes passed 22 tests. Seven
`DashboardInstrumentedTest` cases fail on this phone with or without R8,
because language routing is on and the dashboard offers "Change default
speech model" instead of the button those tests look for. They pass on the
clean emulators in CI.

The shipped configuration, signed with the debug key, opened the
dashboard, the model catalog and the practice field. A recording started,
showed Cancel and Stop, stopped and returned the floating microphone to
ready with the field unchanged. Logcat showed no crash. The original debug
APKs, settings and files were restored, and the Selia Speak service was
bound again.

## Model-free instrumented tests in CI

On fresh Android 9 and Android 16 emulators the whole instrumented suite ran
205 tests: 24 passed, 175 opt-in probes were skipped and 6 failed because
they need downloaded models or the phone's speaker. CI now runs the six
classes that pass without models on API 28 and API 36:
`CloudSettingsInstrumentedTest`, `DashboardInstrumentedTest`,
`DictationPowerInstrumentedTest`, `FieldInsertionInstrumentedTest`,
`LocalPipelineInstrumentedTest` and `SemanticTextInstrumentedTest`. Locally
they passed 46 of 46 in 81 s on Android 9. On Android 16 the four
`FieldInsertionInstrumentedTest` cases first failed because a System UI
"not responding" dialog from the slow software-rendered emulator held focus.
With the dialog closed they passed twice, so the CI job closes system
dialogs before running the tests.

## No network traffic from the Preview 136 build

The Preview 136 release APK, R8 included, was signed with the debug key and
installed over the Huawei's existing models. Wi-Fi was on with a validated
default network. After `dumpsys netstats --poll`, the app UID's Wi-Fi totals
stayed at 5,602,888,765 received and 59,632,321 sent bytes, the history
from earlier model downloads, across about four minutes of use: the
dashboard, two recordings in the practice field with language routing on,
and both model catalog tabs. The room was quiet, so both recordings ended
without inserting text; the check covers starting, capturing and stopping a
recording, not a transcription. Logcat showed no crash. Wi-Fi, Test mode, the
original APKs and the Selia Speak service were restored afterwards.

## Memory each cleanup model adds on Huawei

`ModelMemoryInstrumentedTest#measuresPeakMemoryWhileAModelCleansText` loads
one cleanup model in a fresh process on the GPU and makes one short English
edit. It records peak RSS (`VmHWM`) minus RSS before loading, the same
measure as for speech models. Each model ran twice on the Huawei YAL-L21.

| Model | Run 1 | Run 2 | Load and edit |
| --- | ---: | ---: | ---: |
| Gemma 4 E2B | 2,804,968 KiB | 3,233,668 KiB | 17.8 s, 17.7 s |
| Qwen3 1.7B | 3,199,196 KiB | 3,217,576 KiB | 30.5 s, 29.8 s |
| Qwen3 0.6B | 2,478,184 KiB | 2,483,748 KiB | 13.7 s, 13.3 s |

Cleanup cards show the higher run: about 3.3 GB, 3.3 GB and 2.5 GB. Sizes of
1 GB and more are now shown in GB. A first attempt sampled PSS from
`/proc/self/smaps_rollup` every 100 ms and peaked at only 0.4 to 0.6 GB,
while peak RSS reached 2.7 to 3.4 GB. Loading reads the memory-mapped model
file, and those pages count toward peak RSS, so the sampled PSS missed the
loading peak. The earlier host-sampled PSS of 3.04 GiB for Gemma agrees
with peak RSS. Qwen3 0.6B kept the original sentence and appended the
correction in this edit; correction accuracy is covered by the cleanup
suites above.

```powershell
adb -s DEVICE shell am instrument -w -e memoryModel gemma-4-e2b-editing -e class cz.localvoice.app.ModelMemoryInstrumentedTest com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
adb -s DEVICE logcat -d -s SeliaSpeakMemory:I
```

## Catalog and dashboard fixes after the Preview 136 review

Recommendations now use the models that the catalog filters leave visible.
A JVM test removes Orukeet, the overall Czech winner at 20.53% WER, and
checks that Parakeet v3 at 26.84% is recommended instead. Before the change
a filter that hid the winner left no recommendation at all.

The Parakeet Unified card keeps its live recognition label and now adds, in
the error color, that on the Huawei YAL-L21 it decoded about 6.9 times slower
than speech and could not show live text there. The figure comes from
[Expanded English models on Huawei](#expanded-english-models-on-huawei). A
JVM test allows such notes only for streaming speech models slower than real
time. The card was checked on the Huawei.

`DashboardInstrumentedTest` opened the model library only through the
"Choose speech model" or "Change speech model" button. With language routing
on, the dashboard labels the same button "Change default speech model", so
seven cases failed on the Huawei. The helper now accepts all three labels.
The class passed 24 of 24 on the Huawei with routing on. The original APKs
and the bound service were restored afterwards.
