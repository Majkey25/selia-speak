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
