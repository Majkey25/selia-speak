# Existing alternatives

Primary pages checked on 12 November 2026. These are publisher claims, not
independent accuracy, privacy or device benchmarks.

| Product | Relevant behavior | Difference from Selia Speak's brief |
| --- | --- | --- |
| [Phravia](https://phravia.com/) | Existing keyboard, floating microphone, cleanup, Android and Windows, local or cloud options, 75+ languages. Formerly named VoiceFlow. | Closest existing product. Local transcription is described as available where supported; it is not exclusively local. |
| [Wispr Flow](https://wisprflow.ai/android) | Floating microphone, existing keyboard, real-time self-corrections, 100+ languages. | Official Android FAQ requires Android 13+ and an internet connection. |
| [FUTO Voice Input](https://github.com/futo-org/voice-input) | Local Android dictation, Whisper/Parakeet/asr4all models, supported third-party keyboards. | Keyboard/API integration differs; its README lists Gboard and Samsung Keyboard as incompatible. Development focus has shifted toward FUTO Keyboard. |
| [Sayboard](https://github.com/ElishaAz/Sayboard) | Local Vosk voice keyboard with built-in model download and model import. | Uses a voice IME instead of the requested floating control alongside any existing keyboard. |

The opportunity is the requested combination: Android 9+, local-only processing,
an existing keyboard, clear model/language selection, and honest download size,
capability and benchmark information. These pages do not establish that this
combination is unique. No competitor source, artwork or product screenshots were
copied into Selia Speak.

## Fast dictated-text cleanup

Primary sources checked on 1 December 2026. Device timings are not comparable
across different processors, workloads or cleanup behavior.

* Google identifies Gemini 3.5 Transcribe as the speech model behind Gboard's
  Rambler. It produces formatted text directly from audio, handles spoken
  self-corrections and supports streaming in the API. Google Help lists basic
  cleanup, punctuation and capitalization offline. Full rewrites and complex
  voice editing require a connection. Gboard shows an animation during capture
  and inserts the finished text when the user stops. Google's published Rambler
  language list omits Czech, and the sources do not identify the offline model.
  The 80 MB quantized RNN-T Google published in 2019 was a standard English
  Gboard speech recognizer. [Transcribe](https://blog.google/innovation-and-ai/models-and-research/gemini-models/gemini-3-5-transcribe/) · [Rambler](https://support.google.com/gboard/answer/17468539) · [2019 recognizer](https://research.google/blog/an-all-neural-on-device-speech-recognizer/)
* Google separately published a 20 MB INT8 English grammar model for Gboard
  on Pixel 6. Its Transformer encoder and LSTM decoder learned to correct
  sentence prefixes as well as complete sentences. Google measured under
  22 ms for 60 input characters on the Pixel 6 CPU. Live Caption also documents
  updating punctuation only in the most recent part of the transcript and
  reusing earlier results when the underlying words stay the same.
  [Gboard grammar model](https://research.google/blog/grammar-correction-as-you-type-on-pixel-6/) · [Live Caption](https://research.google/blog/on-device-captioning-with-live-caption/)
* Phravia exposes independent transcription and cleanup choices, including
  on-device and cloud processing. Its official website, Play description and
  privacy policy do not name a fixed offline cleanup checkpoint. Wispr Flow
  documents cloud transcription. [Phravia Play listing](https://play.google.com/store/apps/details?id=com.omkar.voiceflow) · [Phravia privacy](https://phravia.com/privacy) · [Wispr Flow privacy](https://wisprflow.ai/privacy)
* Ramblr for Android defaults to Mumble Cleanup 2-Stage, an English Qwen2.5 0.5B
  fine-tune, and lists LFM2.5 350M as another local option. A separate 57 MB
  model streams preview text. ScribeKey uses an
  LFM2.5 350M fine-tune for English cleanup and includes a short input/output
  prompt. Its own benchmark reports 13.9% exact success on self-corrections.
  Umless Lite uses an English Qwen3.5 0.8B fine-tune and cut one example prompt
  from 575 to 77 tokens. These examples show what a narrow task and small prompt
  can do. They provide no Czech and English mixed-speech validation.
  [Ramblr](https://github.com/trevornk/ramblr) · [Mumble model](https://huggingface.co/amitashwini/mumble-cleanup-2stage) · [ScribeKey model](https://huggingface.co/scribekey/sotto-scribekey-350m-gguf) · [Umless model](https://huggingface.co/jatinbishla/Umless-Lite-0.8B-r3-GGUF)
* Superwhisper and Spokenly use Qwen3 0.6B derivatives trained for dictation
  cleanup. S1-mini is English-only and its Q4_K_M release is 462 MiB. Spokenly
  Cleanup 1's short input format can include surrounding text and the dictation.
  Its published language list omits Czech. Both provide an English reference
  for formatting and spoken corrections. Their claims supply no Huawei timing.
  [S1-mini model card](https://huggingface.co/superwhisper/s1-mini) · [Spokenly Cleanup 1 model card](https://huggingface.co/spokenly/cleanup-1)
* Fluid Speech Pro is a 0.63B Parakeet TDT derivative covering Czech and English.
  Its published 801 MB INT8 export works with the sherpa-onnx transducer API.
  The clean graphs reuse the standard weights and remove fillers and repeated
  words during recognition. The Huawei pilot confirmed filler removal. The
  clean graph kept both weekdays in a spoken correction, and both graphs
  omitted English in one mixed recording.
  [Device results](QA.md#fluid-speech-pro-clean-mode)
  [Fluid Speech Pro ONNX](https://huggingface.co/FluidVoice-Labs/fluid-speech-pro-onnx)
* CzechCore tested a 60.8M-parameter Czech grammar model with safety checks on
  Windows. Its full development run averaged 229 ms per sentence and found
  limited lexical correction. The checkpoint has a noncommercial license.
  The approach provides a Czech reference for bounded edits.
  [CzechCore report](https://github.com/Majkey25/CzechCore/blob/main/docs/RESEARCH_REPORT.md#51-complete-geccc-development-run)

### Czech and English punctuation on Huawei

The [pinned Horizon Labs small model](https://huggingface.co/Horizon-Labs/multilingual-punctuation-truecase-small/tree/7659418dcd2c0e44ecc6da3ea92e8443e3cf0f85)
classifies punctuation and casing after each word. The Apache 2.0 export uses
268,432,863 bytes for the quantized ONNX model and 34,363,286 bytes for its
tokenizer. Both checksums matched the publisher's manifest.

A Windows probe ran the actual export with ONNX Runtime 1.31.1 and the
published tokenizer. It lowercased the model input, then applied the last
subtoken's label only to eligible alphabetic words in the original text.
It preserved tokens containing punctuation or numbers, existing mixed case,
and the original spacing. For an unfinished preview it withheld punctuation
after the last word.

| Supplied cases | Exact expected text | First capital and trailing period control |
| --- | ---: | ---: |
| Czech | 8/9 | 4/9 |
| English | 7/7 | 3/7 |
| Czech and English in one passage | 2/2 | 0/2 |

The cases included existing punctuation, `18. 2. 2026`, `847 Kč`, `€47.50`,
literal `/stop`, a URL, and an unfinished Czech phrase extended with a city.
The candidate rendered `přijdeš dnes večer` as `Přijdeš dnes večer.` where
the reference ends with a question mark. It formatted the tree-felling
sentence while preserving the original words, including `napalované`.
The Windows two-thread median was 14.7 ms once the model and tokenizer
were loaded, across three repeats of each case on a Ryzen 5 3600.

The Huawei YAL-L21 ran the same token IDs with the app's bundled ARM64
ONNX Runtime 1.27.1 in a standalone process on USB power. All token labels
matched Windows in both thread configurations across three passes of each
short case and four longer bilingual prefixes.

| CPU inference with prepared token IDs | One thread | Two threads |
| --- | ---: | ---: |
| Session initialization | 1,211 ms | 1,213 ms |
| Short input, 7 to 30 tokens, warm median / p95 | 46.6 / 96.2 ms | 28.1 / 53.7 ms |
| 32 tokens, median | 101.7 ms | 56.5 ms |
| 64 tokens, median | 198.6 ms | 106.0 ms |
| 128 tokens, median | 437.9 ms | 226.0 ms |
| 256 tokens, median | 924.3 ms | 493.5 ms |
| Process CPU per short input, warm median | 46.6 ms | 49.8 ms |

The short-input statistics exclude the first inference. The two-thread
process used 303,711 KiB PSS after the longest case and peaked at 390,204 KiB
RSS. The sweep supports starting with a bounded recent window. It measures
classification on prepared tokens. The text-input probe below adds Android
tokenization and rendering.

#### Text to formatted text on Android

The standalone ARM64 probe now receives text directly. It runs the pinned
Metaspace and byte-fallback BPE tokenizer in Android Runtime, invokes the same
ONNX model through JNI, and applies the output labels to the original text.
The compact tokenizer table uses 9,462,731 bytes. The probe verifies the
published model, tokenizer and label config hashes before running.

On two fresh Huawei YAL-L21 processes, the token IDs and UTF-16 end offsets
matched Hugging Face Tokenizers 0.23.3 on all 342 cases. The controls include
surrogate pairs, combining marks, literal special tokens, repeated spaces,
length-changing lowercase and the 512-token limit. The same 17 formatting
cases passed in each run, with the same Czech question receiving a period.

| Two CPU threads on Huawei, USB power | Run 1 | Run 2 |
| --- | ---: | ---: |
| Load tokenizer | 296 ms | 303 ms |
| Initialize model | 1,174 ms | 1,143 ms |
| Tokenize one short input, warm median | 0.083 ms | 0.084 ms |
| Text to formatted text, warm median / p95 | 29.0 / 53.7 ms | 28.7 / 54.1 ms |
| Process PSS after the run | 349,059 KiB | 348,821 KiB |

Each warm timing used 53 runs of short inputs after excluding the first.
The Android probe measures lowercasing, tokenization, native inference and
rendering. Integration with the mic, editor writes, concurrent recognition
and actual battery use still need verification.

On Windows, use an existing Python environment with `tokenizers` 0.23.3,
JDK 17, Android SDK 36, Build Tools 36.0.0, NDK 28.2.13676358, and an ARM64
Android device over ADB. Create a task-owned directory for the pinned model
and results, then pass the device serial and Python executable.

```powershell
New-Item -ItemType Directory -Force .reference/tmp/formatter-proof
pwsh -NoProfile -File scripts/qa/formatter/run.ps1 -Serial DEVICE -Directory .reference/tmp/formatter-proof -Python PATH_TO_PYTHON
```

#### Live formatting in a separate Android editor

The opt-in debug test runs the formatter and Orukeet inside the Selia Speak
process. It drives the floating microphone in a focused native text field
belonging to the separate instrumentation package. Both arms lowercase the
first recognized letter and remove a trailing period at the test boundary.
The control writes that hypothesis directly. The candidate runs the local
formatter before writing, and checks the expected casing during recording
and the final period after Stop. Recognized words must survive in both arms.
Each arm verifies Stop and Undo, then starts another take and verifies Cancel.
The caret and neighboring field are checked after each take.

The Huawei YAL-L21 ran with no default network on USB power. On paced replay
of the same PCM, two control pairs and one formatter pair completed.

| Observation | Control, four takes | Formatter, two takes |
| --- | ---: | ---: |
| Tap to observed live insertion | 4.602 to 6.052 s | 4.718 and 5.698 s |
| Formatting call | Under 1 ms | 29 and 33 ms |
| Process PSS while listening with text in the editor | 824,860 to 850,249 KiB | 1,103,394 and 1,108,894 KiB |

The live hypothesis kept the recognized words, including `napalované`.
The elapsed preview includes recognizing the audio and observing the editor.
The PSS values are individual samples of the complete app process. The
formatter was loaded before recording. Two earlier replay attempts stopped
before recording with the accessibility service still binding. In a separate
candidate invocation after reinstalling the debug APK, it bound and both
takes completed. The speaker-to-microphone invocation reached the external
editor but timed out before recording while the service was binding.

The tested debug APK hash was
`2ef6c846e5045ad68d2b9f88f0c012da10a5cc724e80d203f812c2488fdbba35`.
The instrumentation APK hash was
`cb860165aeb0b6b117be8ee35272623767a622bf6983ffb8eb75ad382d426df2`.
APK inspection found one copy of ONNX Runtime per ABI. Formatter JNI exports
were present in the debug APK on both ABIs and absent from the release APK.

Stage the pinned `cs-weekday.wav` from
[the Czech acoustic test](QA.md#contextual-cleanup-through-the-floating-microphone)
at `files/context-cleanup/cs-weekday.wav` inside the debug app. For the
current candidate, install **Punctuation and capitalization** from the app.
For an offline test installation, stage `model_quantized.onnx` and
`tokenizer.pack` at `files/models/catalog-v1/horizon-punctuation-small/`
and pass `-e installFormatterFixture true`. The app verifies the staged files
through its model installer. Install both debug APKs and Orukeet, then
enable the service when the editor opens. On Huawei,
the instrumented run starts with the service disabled. Keep a file snapshot
of the debug app's preferences if interrupting an instrumented run, since
the test restores the temporary settings when it returns.

```powershell
adb -s DEVICE shell am instrument -w -e liveFormatterOverlay candidate -e routedPcmReplay true -e class 'cz.localvoice.app.FloatingDictationPowerInstrumentedTest#formatsLiveCzechInAnExternalEditor' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Set `liveFormatterOverlay` to `baseline` for the normalized control. Omit
`routedPcmReplay` for the built-in speaker and microphone path.

With the formatter installed through the model repository, the Huawei replay
showed Czech capitalization in the external editor after 6.074 s and 4.545 s
from Start. The Stop take committed the expected punctuation. Undo and Cancel
each restored the original editor text and caret. The pinned clip was supplied as
PCM over USB with Wi-Fi and mobile data off. The test normalized the initial
case and terminal punctuation of the recognizer output. The app used
1,103,826 and 1,150,138 KiB PSS at the two preview observations. The same
production tokenizer and JNI source matched 342 out of 342 token and offset
cases and 17 out of 18 formatted sentences in two standalone runs. The warm
medians were 28.6 to 31.9 ms and the p95 values were 54.1 to 54.4 ms.

For longer dictation, the formatter keeps completed portions while their source
and surrounding words match. A changed opening invalidates affected portions.
Each inference sees at most 200 characters and 64 tokens, including context. Where
an unusually long or token-heavy word prevents useful context, surrounding text
can still be formatted and the word is preserved.

The same native probe reproduced the old loss of capitalization beyond 200
characters on Huawei. With the windowed formatter, the 273-character Czech and
259-character English passages kept casing, preserved their words and added
terminal punctuation in final-text mode. Editing an earlier word preserved the revised
word. Extending a 1,598-character sample's draft used one inference window
instead of the twelve needed to format the initial draft. In two runs, initial
formatting took 888 to 903 ms and the extension took about 51 ms. These timings
measure text formatting with the model loaded, using USB power.

Preview 58 also reuses the last window's classifications when its token IDs
are unchanged. It formats the current text again, so capitalization edits
and terminal punctuation still take effect. On the offline Huawei, with
the same loaded model and 12 repetitions per case, median final-formatting
time fell from 29.90 to 0.34 ms for the unchanged Czech sentence and from
53.55 to 0.61 ms for the unchanged English passage. A capitalization-only
edit took 29.92 versus 0.34 ms and preserved `BRNĚ`. Replacing the word
with `olomouci` took 32.58 versus 32.65 ms. Both builds matched their
fresh-formatting reference text for every repeat. These are warmed formatter
calls on USB power. Contextual editing and time from Stop to insertion
were outside the benchmark.

On the same phone, paced Czech PCM replay into an external editor passed live
formatting, Stop, Undo and Cancel. A separate replay with contextual editing
enabled showed the formatted text 292 ms after Stop while the edit was
pending. **Use original transcript** restored the recognized wording, and
Undo restored the original editor text and caret. This check bypassed the
microphone signal and did not wait for a contextual edit.

```powershell
adb -s DEVICE shell am instrument -w -e formatterFinalization true -e class 'cz.localvoice.app.SpeechModelBenchmarkInstrumentedTest#measuresFormatterFinalization' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

To exercise the production editor path across the old limit, run the replay
command above with `-e longFormatterOverlay true`. The test repeats the Czech
audio to produce a long draft, checks live formatting and Stop, undoes the
result, then checks Cancel using the short recording.

<details>
<summary>Exact text cases</summary>

| Input | Expected formatting |
| --- | --- |
| přijdeš dnes večer | Přijdeš dnes večer? |
| až skončí porada pošli mi prosím zápis | Až skončí porada, pošli mi prosím zápis. |
| přijedu v úterý můžeš mě vyzvednout u nádraží | Přijedu v úterý. Můžeš mě vyzvednout u nádraží? |
| jana žije v brně ale pracuje v praze | Jana žije v Brně, ale pracuje v Praze. |
| kácení bylo napalované na úterý | Kácení bylo napalované na úterý. |
| `Zapiš přesně /stop.` | Same as input |
| Výměna proběhla 18. 2. 2026 a stála 847 Kč. | Same as input |
| zítra ráno pojedeme | Zítra ráno pojedeme |
| zítra ráno pojedeme do brna autobusem | Zítra ráno pojedeme do Brna autobusem. |
| can you pick me up at the station | Can you pick me up at the station? |
| although the office is closed please call anna | Although the office is closed, please call Anna. |
| the train is late can you wait for me | The train is late. Can you wait for me? |
| last monday i visited new york with daniel | Last Monday I visited New York with Daniel. |
| `Keep /stop and https://example.com/a-b.` | Same as input |
| The update costs €47.50. Please keep it. | Same as input |
| Hello, Lydia. Please call me tomorrow. | Same as input |
| zítra přijedu do prahy can you meet me at the station | Zítra přijedu do Prahy. Can you meet me at the station? |
| the train is late omlouvám se za zpoždění | The train is late. Omlouvám se za zpoždění. |

</details>

### Small-E-Czech word ranking on Windows

The 54,245,363-byte [Small-E-Czech checkpoint](https://huggingface.co/Seznam/small-e-czech/tree/c8d6237db871e7d4bbfa7634f7ad2123422040ca)
loaded all 13,549,057 parameters, including its trained ELECTRA discriminator.
The probe scored known word positions in supplied Czech sentences on two Ryzen
5 3600 CPU threads with PyTorch 2.11 and Transformers 5.2. It averaged
`log(sigmoid(-logit))` over the word's token pieces and
accepted a replacement only for alphabetic input with a score gain of at least
0.002. This rule came from the nine pilot cases and was frozen before scoring
eight separately written cases covering ice and flight, fence and fruit, a
door threshold and dust, and a fairy and villa.

With one supplied alternative per case, the probe passed 9 of 9 pilot cases
and 5 of 8 independent cases. The median for scoring a pair in the independent
set was 18.24 ms. Before the alphabetic restriction the model preferred `874`
over `847` in the amount control. With the restriction it still changed `prach`
to `práh` while wiping a shelf, and `vila` to `víla` for a house with windows.

Candidate generation used the first 100,000 rows of the pinned Czech
[FrequencyWords list](https://github.com/hermitdave/FrequencyWords/blob/525f9b560de45753a5ea01069454e72e9aa541c6/content/2018/cs/cs_full.txt).
Ranking up to 16 suggestions by string similarity produced four of the eight
expected repairs and the model chose two. Limiting suggestions to words with
at most one edit after removing diacritics, or two edits for words of at least
eight letters, produced all eight. Insertions, deletions, substitutions and
adjacent transpositions counted as edits. Frequency broke ties. The model chose
six of the eight repairs and preserved seven of nine correct inputs. It fixed
`napalované` to `naplánované` in the tree-felling sentence and preserved the
CD sentence. It still changed dust to `krach` and the villa to `víla`. Median
scoring time was 40.58 ms per candidate batch, excluding dictionary search.

These are Windows text probes with the suspected word supplied. Dictation would
also need to identify the word, preserve correct text, and handle punctuation
and spoken corrections. The measured ranking errors rule out shipping this
checkpoint as the live editor. Phone latency and battery use were unmeasured.

### Checking Czech wording against the recorded speech

The [pinned Czech FastConformer CTC export](https://huggingface.co/comodoro/stt_cs_fastconformer_ctc_small/tree/48972df9209ab874a6d885cf4845f6c2c8c07dae)
has a 21,056,872-byte INT8 graph, licensed CC BY 4.0, with SHA-256
`0fa9951a751e7938dba293de3c1cd6064a639f30a5b19ae720b24c59babea9fa`.
The probe used 16 kHz PCM and the [NeMo FastConformer log-mel settings](https://github.com/NVIDIA/NeMo/blob/v2.4.0/examples/asr/conf/fastconformer/fast-conformer_ctc_bpe.yaml#L81-L94):
80 bins, 25 ms windows, 10 ms stride and per-bin normalization. On Windows,
ONNX Runtime 1.32.0 decoded each recording and summed CTC path probabilities
for two supplied spellings of its transcript.

| Audio | Score difference favoring the spoken verb, natural log units | Greedy decode |
| --- | ---: | --- |
| Pinned synthetic sentence saying `napalované` | +53.607 | Kept `napalované`, emitted `na úterý` |
| Same voice saying `naplánováno` | +46.772 | All five normalized words correct |
| Same voice describing a burned CD | +33.062 | Garbled `CD` and doubled a consonant in `napalované` |
| Pinned public Czech clip saying `naplánováno` | +42.661 | All 11 normalized words correct |

Huawei YAL-L21 ran the app's bundled ARM64 ONNX Runtime 1.27.1 in a standalone
process, with two CPU threads and USB power. The pinned synthetic and public
recordings used 312 and 1,057 precomputed feature frames. Both hypotheses
matched the corresponding Windows decode in all six runs per input. The first
inferences took 49.14 and 157.08 ms. Medians of the next five were 42.62 and
149.82 ms wall time and 64.09 and 233.36 ms process CPU. Session initialization
took 1.076 and 1.086 s in separate processes. The mobile timings exclude
feature extraction, model file verification and editor insertion.

In the [Czech editor regression](QA.md#czech-contextual-editing-with-identical-pcm),
Preview 91 used the identical pinned synthetic recording with cleanup off and
on. Both results already had the correct weekday and both kept `napalované`.
The field committed 0.488 and 29.629 s after Stop, respectively. The cleanup
run spent 13.283 s initializing Qwen3 1.7B and 15.027 s applying the edit.
The full Czech repair assertion failed after Undo restored the field and caret.
#### Comparing 24 Czech recordings with Orukeet

The offline Huawei used the original 12 Czech FLEURS cases from the
[catalog benchmark](QA.md#comparable-czech-and-english-model-measurements)
and the next 12 distinct sentence IDs in the same SHA-256 basename
order. The pinned Czech split's 723 rows all have the `MALE` label. The
additional cases use different sentences. Speaker independence is unknown.
Rebuilding both historical language sets reproduced the published manifest
hash. The 24 Czech clips total 275.280 seconds and 417 reference words.
The Czech-only manifest SHA-256 is
`6628cdef64f18effad5ed377013acc9ebb86558c02b086f1daa4bb95d2a8b54d`.

The same Huawei used two CPU threads and two decodes per recording in each
configuration. Each configuration repeated its normalized hypotheses.
Orukeet ran through the app benchmark. The FastConformer ONNX probe ran
on precomputed log-mel inputs. The FastConformer sherpa-onnx probe ran
directly from the same WAVs, including its feature extraction and CTC decode.

| Configuration | Original set edits / 190 words | Additional set edits / 227 words | Total edits / 417 words | Wall / process CPU per 30 s of audio |
| --- | ---: | ---: | ---: | ---: |
| Orukeet, app benchmark | 39 | 43 | 82 | 3.042 / 6.163 s |
| FastConformer, prepared features | 40 | 40 | 80 | 0.433 / 0.669 s |
| FastConformer, WAV through sherpa-onnx 1.13.6 | 42 | 38 | 80 | 0.401 / 0.794 s |

Compared with Orukeet, the WAV probe had fewer edits on 11 recordings,
the same number on five and more on eight. The two FastConformer paths
had the same overall count with different errors. A separate calculation
reproduced the edit totals from each set of saved hypotheses. All three timings
exclude initial model load. The WAV probe loaded in 1.033 s with the
bundled Android JNI and app runtime classes in a standalone process.
These are sequential USB runs on one phone.

The upstream graph lacks the metadata sherpa-onnx requires. The WAV
probe added `model_type=nemo_ctc`, `vocab_size=513`,
`subsampling_factor=8` and `normalize_type=per_feature`, and mapped the
publisher's labels to their existing indices in a sherpa token file.
The derived graph and token file SHA-256 values were respectively
`f6abe3ba09694a880d6596f61e6b9ef9424593b9a924603b6a5c616ee2c42cc3` and
`cbe5c98a0f883e9f381311fcd3c024571f9185b761413330bb4fd99db0ee4bbd`.
[Pinned sherpa model reader](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.6/sherpa-onnx/csrc/offline-nemo-enc-dec-ctc-model.cc)

#### Keeping FastConformer's short Czech captures complete

On the offline Huawei, FastConformer made three, four and three edits in
three speaker-to-microphone recordings of the same Czech sentence. The
ordinary decoder span replay reproduced the editor text each time. Decoding
the complete captures matched all 11 words in each recording, including the
last word. Keeping only the remaining tail missed all three endings.

A paired check on 12 Czech FLEURS development sentences used the same audio
for each pair of input ranges. Keeping the full microphone capture reduced
edits from 75 to 39 of 198 reference words and preserved eight of 12 endings
instead of six. Five cases improved, six tied and one worsened. On the digital
versions, total edits fell from 39 to 36 and correct endings fell from nine
to seven. Warm microphone decode time totaled 1.498 s for the trimmed
inputs and 1.965 s for the complete captures. These timings exclude model
open, language detection and editor insertion.

Selia keeps complete ordinary FastConformer captures within one 29-second
decode window. Its floating microphone test passed twice on Huawei. Each run
routed three Czech captures to FastConformer and two English controls to
Zipformer. All five editor insertions matched their reference words, and Undo
restored the field and caret. A 29-second recording with one extra sample
reproduced a native failure before the minimum frame padding. The fix passed
the identical native test while preserving the original transcript.

The dashboard test downloaded both files from the app's public model URL on
a phone without FastConformer installed. The files matched the catalog hashes.
After selecting the default model in the dashboard, the two direct recordings
matched their reference words. With routing enabled, Czech, English and Czech
used FastConformer, Zipformer and FastConformer with zero word edits.

FastConformer is a Czech batch model. It shows text after Stop. The tests
used the built-in speaker and microphone with the phone on USB. Natural
speech across a wider range of speakers and battery discharge remain open.

### A single output token for local editing on Huawei

The opt-in test supplies the same 17 Czech sentences for each comparison. Eight
need a word replacement and nine should stay as supplied. The protected amount
and negation cases test preservation because the two possible facts are both
plausible from the sentence alone. The regular editor receives the original
sentence. The two shorter prompts also receive a preselected alternative.

The first prompt asks Qwen3 to choose `A` or `B` with a one-token output limit.
It runs both orders. The test applies a change only when both calls choose the
alternative. Disagreements keep the original. The report measures agreement
and preservation separately. The 0.6B model gave `B` in both orders for all
17 cases. The 1.7B model agreed in four cases and applied one correct edit.
The second prompt asks for a one-token decision on whether a proposed change
repairs an error. It applies the proposal only on an exact `1` response.
The 0.6B model kept every sentence in this mode. The 1.7B model repaired the
weekday in the meeting sentence and changed a valid amount from 847 to 874 Kč,
despite the instruction to preserve amounts. Both shorter prompts left
`napalované` in the tree-felling sentence.

Each mode opened a fresh GPU engine on the offline Huawei YAL-L21 on USB.
The table gives the median of the last 16 sentences after engine setup. The
rank timings include both passes. Recognition, locating a suspect word, and
finding its alternatives were outside these measurements.

| Model and mode | Repairs out of 8 | Preserved out of 9 | Warm median |
| --- | ---: | ---: | ---: |
| Qwen3 0.6B, regular editor | 1 | 9 | 7.59 s |
| Qwen3 0.6B, rank both orders | 0 | 9 | 1.69 s |
| Qwen3 0.6B, verify proposal | 0 | 9 | 0.87 s |
| Qwen3 1.7B, regular editor | 1 | 9 | 15.03 s |
| Qwen3 1.7B, rank both orders | 1 | 9 | 4.43 s |
| Qwen3 1.7B, verify proposal | 1 | 8 | 2.21 s |

Initialization took 6.17 to 6.46 s for the 0.6B model and 12.45 to 12.81 s for
the 1.7B model, after file verification. Both regular editors fixed the weekday
and left the tree-felling sentence unchanged. All six modes ran all 17 cases
and failed the full accuracy assertion. The shorter prompts remain test-only.

Run the test with `contextualWordChoice` set to `rewrite`, `rank`, or `verify`.
Use the installed `qwen3-06b-editing` or `qwen3-17b-editing` model.

```powershell
adb -s DEVICE shell am instrument -w -e contextualWordChoice rank -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#ranksSuppliedCzechWordAlternatives' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

As a Windows reference, the 60.8M-parameter Czech grammar model corrected one
of the same eight errors and preserved eight of nine controls with both one
and four search paths. It changed a correctly described burned CD to a painted
CD in both runs. The median for a warm sentence was 204 ms with one search
path and 456 ms with four on two Ryzen 5 3600 CPU threads. The local checkpoint's
SHA-256 matched the published weights. The test supplied space-separated
punctuation and tolerated optional final periods. It uses a noncommercial
checkpoint. [Czech grammar model](https://huggingface.co/ufal/transformer-base-geccc-mate)

### Smaller model for Czech and English disfluencies

The nine fixed text cases cover filler removal, restarts, literal filler quotes,
intentional emphasis, negation, and a protected date and amount. The opt-in
test gives the LFM candidates a compact instruction without examples and
requires an `append` result using the app's strict JSON schema. The installed
Qwen control uses its ordinary editor and prompt on the same passages.

On the offline Huawei YAL-L21 with LiteRT-LM 0.19.0, both pinned LFM2.5 350M
INT4 exports initialized and completed all nine requests. All nine responses
from each export failed the edit protocol. These runs give no evidence that
the model can remove the unwanted speech within the app's protocol. The
median wall time after the first request was 4.55 s on the CPU and 4.20 s on
the GPU. Initialization took 2.38 s on the CPU and 9.84 s on the GPU. These
are supplied-text tests under USB power, without recognition or editor writes.
The model remains outside the app catalog.

The shipped Qwen3 0.6B prompt preserved all five controls and missed all four
requested removals or restarts. Two revised prompts were also tested. The
0.6B revision left initial hesitations and did not resolve either restart.
The 1.7B revision passed 4 of 11 cases. It removed the English hesitation
and stutter but lost capitalization, kept the superseded time in an English
restart, and reduced deliberate sentence repetition to one occurrence. Both
revisions were rejected. The last two cases are separate holdouts for
preserving a surrounding sentence and preserving deliberate repetition while
removing a hesitation.

Download from the [pinned LiteRT-LM export](https://huggingface.co/litert-community/LFM2.5-350M/tree/74b2cb2cd4ff427da682b72e4e4c3a879a0ff972).
Stage `LFM2.5-350M_int4.litertlm` at
`files/cleanup-candidates/lfm350m-cpu.litertlm`, or stage
`LFM2.5-350M_int4_gpu_composite_v0190.litertlm` as `lfm350m-gpu.litertlm`
in the same directory. The test verifies both size and SHA-256.

```powershell
adb -s DEVICE shell am instrument -w -e contextualCleanup true -e contextualDisfluency true -e semanticModel lfm350m-cpu -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#contextRepairsRecognitionErrorsWithoutChangingLiteralText' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### A local editor limited to an explicit correction cue

The paired Huawei test supplies four Czech and English spoken corrections and
four texts to keep, including an ordinary apology, a visibly quoted cue, a
negative payment instruction with an amount, and an ambiguous sentence. The
general editor uses the installed model's production instructions. The candidate
uses the same model with a short instruction and asks it to identify an exact
span to remove near `promiň` or `sorry`. The test applies only an exact unique
span adjacent to the cue, leaves the replacement words as dictated, and retains
the input on rejection. Rejection still fails the test, even when keeping the
input is the correct outcome for that case.

| Model and request | Exact corrections / 4 | Controls kept / 4 | Rejected candidate replies | Warm median wall / process CPU |
| --- | ---: | ---: | ---: | ---: |
| Qwen3 0.6B, general editor | 0 | 4 | | 6.991 / 1.152 s |
| Qwen3 0.6B, short deletion | 1 | 4 | 7/8 | 2.465 / 0.703 s |
| Qwen3 1.7B, general editor | 0 | 4 | | 14.133 / 1.547 s |
| Qwen3 1.7B, short deletion | 0 | 4 | 7/8 | 5.535 / 1.043 s |
| Qwen3 0.6B, general editor, repeat | 0 | 4 | | 7.030 / 1.099 s |
| Qwen3 0.6B, separate cue and context | 0 | 4 | 0/8 | 1.868 / 0.371 s |

The first 0.6B trial rejected all eight proposals under a validator that required
the returned substring to include the cue. Taking an exact adjacent cue after
the proposed words recovered one Czech correction, `Přines zelenou složku.`
The other rejected replies included nonexistent spans and entire sentences.
The 1.7B result that passed validation removed `Drive to` along with the
superseded city, leaving `Bristol tonight.` A valid substring alone cannot
establish that a deletion preserves intent.

Feeding the words before, during and after the cue as separate fields preserved
the four controls. It skipped inference for the visible quotation and returned
an empty deletion for the other seven cases. All four requested edits still
failed. The short prompts remain opt-in tests.

The comparison uses warm, independent conversations on each installed GPU
engine in balanced order. Engine initialization took 5.919 to 6.226 s for
0.6B and 12.411 s for 1.7B, after verification. Median time includes incorrect
proposals and the quotation bypass in the separate-fields run. These are
supplied-text measurements with the phone offline and on USB. They exclude
ASR, editor writes and unplugged energy.

```powershell
adb -s DEVICE shell am instrument -w -e cueDeletionProbe true -e semanticModel qwen3-06b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesExplicitCueDeletion' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

Add `-e cueDeletionSplit true` to test separate fields.

#### Selecting a supplied correction

The numbered-choice variant proposes up to five cuts of whole words directly
before the cue and gives each result a number. The model emits one digit.
Zero keeps the original. Every option preserves the earlier sentences and
the replacement words. Three visibly quoted cases bypass the model. The six
correction cases include two distinctive phrases with a preceding sentence.
All six expected corrections were among the numbered results.

| Model and request | Exact corrections / 6 | Controls kept / 6 | Warm median wall / process CPU |
| --- | ---: | ---: | ---: |
| Qwen3 0.6B, general editor | 0 | 6 | 7.171 / 1.159 s |
| Qwen3 0.6B, numbered choice | 1 | 6 | 2.464 / 0.303 s |
| Qwen3 1.7B, general editor | 0 | 5 | 14.228 / 1.763 s |
| Qwen3 1.7B, numbered choice | 1 | 5 | 6.170 / 0.454 s |

The smaller model selected the exact Czech copy-count correction. In the
English review-time case both numbered-choice variants removed `the review`
and left `Start at six.` The larger model corrected the seat count. It also
deleted the mention of a guest from the ambiguous apology control. Both
variants failed the exact-output assertion and remain opt-in tests.

Three controls went through inference in the numbered-choice arm. Its timing
excludes the three quotation bypasses and model initialization, which took
6.402 s and 12.456 s after verification. Both comparisons supplied one text
passage at a time on the offline Huawei with USB power. Spoken cue recognition
and editor insertion still need separate tests.

```powershell
adb -s DEVICE shell am instrument -w -e cueDeletionProbe true -e cueDeletionChoose true -e semanticModel qwen3-06b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesExplicitCueDeletion' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Returning the words to keep

A second comparison asked each installed Qwen model to return the complete
new passage after a spoken correction, with the preceding draft available as
context. The test only accepted the original text or a result reconstructed by
removing one contiguous span at word boundaries within a sentence. The earlier
draft stayed unchanged in this arm. The comparator used the production prompt
and edit parser with the same draft and new speech. It scored the entire result,
including the earlier draft.

| Model and request | Exact corrections / 6 | Controls kept / 6 | Rejected replies | Warm median wall / process CPU |
| --- | ---: | ---: | ---: | ---: |
| Qwen3 0.6B, general editor | 0 | 5 | 1 | 7.314 / 1.279 s |
| Qwen3 0.6B, retained text | 2 | 2 | 7 | 2.802 / 0.530 s |
| Qwen3 1.7B, general editor | 0 | 4 | 1 | 14.096 / 1.605 s |
| Qwen3 1.7B, retained text | 0 | 4 | 2 | 7.492 / 1.215 s |

The 0.6B candidate fixed the Czech folder color and meeting place. It also
deleted the requested verb in `Výlet naplánuj na pondělí, vlastně na středu po
obědě` and left `Výlet na středu po obědě.` The 1.7B candidate removed
only `promiň` from the folder example, preserving both colors. It emitted an
escaped slash for the literal `/stop` control and changed the final punctuation
of a deliberate repetition. Both proposals failed validation. Neither candidate
passed the accuracy assertion, and both remain outside production.

The general 1.7B arm also lost the preceding draft in three Czech cases.
The test recorded the applied text for those cases. The native operation
responsible for the loss was not captured.

Both runs used the installed models on the offline Huawei YAL-L21 GPU with
USB power, one warmup per arm and balanced request order. Medians include
rejected outputs and cover a fresh native conversation through validation.
Model initialization took 6.704 s and 13.044 s, respectively, after
verification. The tests supplied text directly, without microphone capture,
editor insertion or battery discharge measurement.

```powershell
adb -s DEVICE shell am instrument -w -e retainedSpeechProbe true -e semanticModel qwen3-06b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesRetainedSpeechAfterSpokenCorrections' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

In the English ambiguous case, the general 0.6B model returned an append
containing the unchanged spoken words followed by the earlier draft.
The old assembler therefore repeated the earlier sentence. Preview 59
recognizes this exact echo at a chunk boundary and appends the spoken
words once. On Huawei, the focused test first asserted that the native
model returned the same echo on both builds. It then failed the old
assembler and passed the corrected one. A JVM test also checks that the
guard preserves deliberate repetition and an edited append.

```powershell
adb -s DEVICE shell am instrument -w -e retainedSpeechAppendEcho true -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesRetainedSpeechAfterSpokenCorrections' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

### Keeping earlier dictation when a replacement uses only new words

The longer Qwen model used `replace_tail` in all three Czech cases that
lost the earlier sentence. Two responses repeated the new passage exactly.
The third kept the corrected date and omitted the obsolete wording. In all
three, the replacement contained only words from the new passage.

Preview 60 marks such nonempty tail replacements for review when their
words appear in the new passage in the same order. The check allows differences
in casing, punctuation and omitted words. Selia keeps the full recognized
dictation and offers **Use shorter edit**. A complete replacement of one
previous word also needs confirmation if the result only uses words from
the new speech. Proposals that introduce different words can escape this
check, and it does not assess the correctness of recognition.

The offline Huawei used the same Qwen3 1.7B GPU model before and after the
change. The native operation and text matched on all seven paired inputs.
All three reproduced Czech losses and two additional Czech and English
invoice cases entered review on the candidate. Corrections to the Czech
invoice date and English meeting date, plus an ordinary append, produced
the exact expected text without review. The one-word control
kept its prior wording and echoed the correction request in both builds.
All nine candidate requests used one native generation each.

```powershell
adb -s DEVICE shell am instrument -w -e retainedSpeechTailLoss true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesRetainedSpeechAfterSpokenCorrections' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```

A separate editor replay on the same device injected a review-required
proposal after recognition. It observed the complete recognized text in
the field, applied the shorter text only on tap, and restored the original
text and selection with Undo. The model comparison supplied text directly.
The editor replay used pinned PCM and USB power.

### Reusing a shorter proposal when the final transcript matches

Preview 61 keeps a proposal that needs review if live cleanup finishes it.
When Stop supplies the same transcript and language, Selia offers that
proposal without running the editor model again. The last safe preview
stays available while dictating. Unit tests cover an edit that finishes
before Stop or while Stop waits, and changes to either text or language.

On the offline Huawei YAL-L21, both debug builds ran Qwen3 1.7B on the
same Czech text and produced the same `replace_tail` proposal. The previous
build ran two generations and waited 14.772 s from submitting the final
text to receiving the proposal. The new build ran one generation and
returned the cached proposal in 3 ms. This pair measures supplied text with
the live cleanup worker on USB power. It excludes speech recognition and
editor writes. Both builds kept the shorter proposal out of live preview.

```powershell
adb -s DEVICE shell am instrument -w -e retainedSpeechReuseShortened true -e semanticModel qwen3-17b-editing -e class 'cz.localvoice.app.SemanticModelInstrumentedTest#comparesRetainedSpeechAfterSpokenCorrections' com.majkeylab.seliaspeak.test/androidx.test.runner.AndroidJUnitRunner
```
