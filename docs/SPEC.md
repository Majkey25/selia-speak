# DictaTap contract

## Primary flow

Introduction, permission disclosure, verified model installation, selection, then
a dashboard with status, stop/resume, permissions, and model selection.

The normal keyboard remains selected. The movable accessibility overlay requires
a visible keyboard, eligible focused field, accepted disclosure, and enabled
dictation. A tap toggles recording and holding supports push-to-talk. Cancel
and Undo are separate controls. Undo lasts eight seconds by default. Android
10 and later can extend it through **Time to take action**.
During placement, the resize handle reports the current size and offers
accessibility actions for each available direction, alongside dragging.

The idle microphone checks eligibility on focus, window and text changes.
During recording or processing, caret changes also check field ownership.
Starting a recording reads a fresh field snapshot.

Reported password, numeric and phone input types are refused. Some Compose editors
report no input type. Compatibility requires an editable Android EditText with a
text replacement action, plus every existing visibility, password and package
guard. Opaque numeric intent cannot be inferred and is not claimed to be blocked.
Such Compose editors can also report no caret. Their caret then counts as the
end of their text, so dictation appends. Any other non-empty field with an
unknown caret is refused.

## Ownership

* SpeakSettings owns bounded, versioned, atomically committed configuration.
* ModelCatalog owns compatible exports, capabilities, provenance, sizes, languages,
  and optional comparable evaluation records.
* ModelRepository owns installation, hashes, readiness, resumable partials,
  mutation exclusion, shared assets, deletion, and runtime leases.
  A runtime lease can reuse a successful SHA-256 check for up to one minute
  in the same process, or for as long as the model loaded from those files
  stays in memory. The repository checks the installation marker and file
  versions first. Explicit verification, installation and model benchmarks
  still check file hashes.
* DictationModelFiles holds a verified file lease across native opens in the
  same dictation and releases it when the session ends. A dictation and a
  model trial can verify the same installed files under independent read
  leases. Installation and deletion require all read leases to be closed.
* LocalRecognizer and SpeechLanguageDetector own native resources. One ASR or
  language detector holds the process speech slot. Orukeet can run a temporary
  VoxLingua check while holding that slot.
* SpeechEngineCache keeps the last speech model loaded for two minutes after a
  dictation, so the next one skips opening it. An idle model holds neither the
  speech slot nor a file lease. It is released early when Android asks for
  memory, when too little memory stays free for it, a language detector or a
  voice, when another speech model loads, when a cleanup model does not fit
  beside it, and when the model is deleted or the service stops. A model that failed in native code is never
  kept. Model trials always start without a loaded model.
* NativeMemory returns the pages of a closed speech, cleanup or voice model to
  Android. The C allocator otherwise keeps them in the process.
* DictationRecognition serializes recognition for the service and owns final
  language selection, preview reuse, and opening a replacement recognizer.
* VoiceAccessibilityService owns recording sessions, targets, provisional
  writes, cancellation, and final insertion.
* FieldDraft owns only the current dictation span and expected post-write field.
* LiveTextCleanup owns the preview queue and worker until native cleanup closes.
  Final editing uses a fresh worker when the preview worker has retired.
* SemanticEngine owns optional local text inference. Parsed output always passes
  through field guards; it has no direct document editing authority.
  LiteRT stores compiled files in a separate Android cache directory for each
  cleanup model. Model deletion also attempts to reclaim this disposable cache.

## Language selection

Normal mode uses one installed recognizer and a supported manual hint or automatic
transcription. A model that accepts no language hint receives none. Multilingual
recognition and explicit language identification are distinct.

The model catalog matches all search terms across a model's name, ID and
language aliases. The language pickers accept tags, English names, local
names and native names with or without accents. Search treats underscores
in tags as hyphens. The selected language keeps its original tag.

Voice packs and dictation models share a download rule. If a server
rejects a partial file's byte range with HTTP 416, retry that file once
from the beginning. Keep verified files in the same pack. A second failure
ends the attempt. A full response replaces the partial file. A partial
response must start at the expected byte. Check size and SHA-256 before
marking the installation ready.

Advanced routing waits for speech before collecting about three seconds of
context. It keeps a short lead-in while waiting, then closes the detector and
selects an explicitly configured installed recognizer. A streaming recognizer
replays the collected prefix. If Stop arrives before preview language detection
begins, the final route uses the trimmed recording already captured.
On live VoxLingua routes, the detector can prepare after about one second
of the ordinary opening window and stays loaded through the opening checks.
With an installed English Zipformer route, ordinary speech can start its
preview after a two-second English result. Other labels and the
language-change fallback use the usual three-second window.
An early Zipformer route always checks the final audio at Stop. The optional
language-change fallback can check the ending of a longer recording at Stop.
The app keeps recording when the prefix has no usable route. With VoxLingua
and live preview active, it can check once more after about six seconds and
preview with a configured model that supports it. If that check finds no
assigned language and the user enabled automatic fallback to Orukeet, Orukeet
can show provisional phrases. An unavailable assigned model still takes the
normal routing error path. At Stop, it checks up to ten
seconds of captured speech if the longer preview check recovered a route,
no route was selected, or at least a second of additional context is available.
It reuses a live result when the route still matches. With live preview off,
no text appears before Stop. DictaTap can still check the opening language while
recording to prepare the matching batch model early, and Stop checks the
language again.
The current detector exposes no confidence score.
The Whisper detector uses up to two CPU threads.

Advanced settings can select a separate installed fallback model with automatic
language selection. When automatic fallback is enabled and the final detector
result has no configured route, this model transcribes the recording without a
language hint. The fallback can also follow the default speech model when it
supports automatic language selection. Fallback is off by default. An assigned
model that becomes unavailable still reports a routing error.
An independent opt-in uses the selected automatic fallback when the initial
and final checks choose different configured languages. Both assigned models
and the fallback must be installed. The fallback must support both languages.
This applies when live preview is enabled and a streaming route is installed.
With VoxLingua and Orukeet, Stop can confirm a language change across a pause
in up to ten seconds of retained speech when no preview route is available.
Both sides must contain sustained speech in distinct assigned languages.
One side must agree with the language detected for the whole recording.
Stop can check up to six seconds at the end of a longer recording when the
final opening check agrees with the initial route or recovers a route after
an inconclusive preview. A prepared opening can be reused when its samples
match the final capture. A preopened Orukeet recognizer follows the same final
checks. If it cannot run the detector alongside recognition, it closes before
the app retries the final route with the detector alone.
When Stop uses a live post-pause window whose samples exactly match the final
capture, it also reuses the sustained speech check from preview. The opening
still needs its own speech check.
The ending window lies after the final opening window
and must contain at least two seconds between detected speech bounds for
VoxLingua or three seconds for Whisper. A different assigned language
can select the automatic fallback if the opening recognizer is bound to
the opening language or cannot handle the ending language. An unavailable or
inconclusive ending check keeps the opening route.

The session lease lets a second language check or a restarted recognizer or
cleanup engine reopen the same files. Native engines still close independently
and hold their own leases until they finish.

The speech gate permits a 3 dB dip in the last 40 ms of an otherwise clear
onset. For those quiet onsets, recognition keeps up to one extra second of
audio at each edge. The extra trailing audio does not count toward the final
language check.

## Recording and editing

Audio is mono 16 kHz PCM held in bounded RAM, with a 900-second ceiling. Native
streaming produces provisional text during recording. The bundled English formatter
restores casing and punctuation for the English Zipformer during preview and at Stop.
On Android 10 and later, AudioCapture checks for system silencing on the first
read and before Stop, and listens for changes to its own recording session.
An interruption ends capture once. Dictation can keep preceding audio. Model
trials report the interruption instead of timing a partial recording.
At Stop, Nemotron receives one additional 560 ms block of digital silence so
its last chunk can emit trailing tokens. Recording ends before this padding.
Batch transcription finishes after Stop.
A directly selected model that shows no live words starts loading with the
recording, so Stop only has to decode. If nothing was said, the loaded model
stays ready for the next attempt. If early loading fails, the recording
continues and Stop tries again. A failure of directly selected Orukeet ends
the recording at once with the reason.
With Orukeet selected directly, live preview on and no selected
text, the service decodes provisional phrases at pauses or after about six seconds of
continuous speech. After publishing a phrase, the same recognizer can prepare
one interior clause bounded by two clean pauses. It looks back up to 20 seconds
and prepares clauses of at most six seconds, retaining at most 120 seconds of
their audio in memory. Stop drops queued preview audio and determines the final
boundaries from the full trimmed recording. It reuses a prepared decode only
when the sample range and every sample match. It compares retained audio
directly against the capture and reuses the matched buffer for recovery.
The usual checks for missing speech still run. Overflow releases the preview
recognizer and uses the ordinary batch
path. If a field's reported length limit rejects a preview, the recording
continues to Stop. Cancellation waits for native release before restarting.
With live preview enabled, an empty selection, and a streaming model on
another route, an initial Orukeet route previews phrases using the same
bounded audio queue and editor safeguards as direct Orukeet. Stop routes the
full trimmed recording. With an ordinary speech-gate result, VoxLingua
selected, cleanup off, and enough available memory, Stop can run the final
language check while Orukeet stays loaded. The temporary detector closes
before Orukeet decodes. A route change closes Orukeet before the final
recognizer opens. An inconclusive prefix can show a provisional transcript
once the detector confirms Orukeet on the full 10-second routing window. At Stop
the service compares that window sample for sample
before using any prepared route or transcript. If the window is short or
has changed, Stop follows the ordinary routing path.
With live preview enabled and an empty selection, a batch-only Orukeet route
can also prepare from the full window during recording. It skips detection on
the initial short prefix and retries through the normal Stop path if preparation
fails. An already streaming route keeps its preview.
When every configured route and any enabled fallback point to Orukeet, the
service can verify its files after the initial prefix while it collects the
rest of the routing window. Stop reuses a completed verification. Abandoning
the preparation cancels an unfinished check. The detector still selects the
language and the final model from the existing routing policy.
Models that decode after Stop use two CPU threads when both are available.
Streaming models use one.
Orukeet opens a fresh decoder stream across qualifying quiet pauses of at
least 900 ms so separate clauses can use different languages. The model stays
loaded. Every sample is retained, and each native decode remains bounded to
20 seconds. A pause can contain up to two noisy 20 ms frames with at least
300 ms of quiet on each side. This fallback is considered when the recording
has no qualifying uninterrupted pause.
Orukeet can retry one omitted edge per final recording. It first considers
the suffix 120 ms after the last emitted token. For a recording decoded as
one range, it can also consider the opening if the first token starts at
least two seconds in. The candidate needs at least 600 ms of nonquiet audio.
A fresh Silero state checks the candidate for speech at its original level
and, if needed, at higher gain. If the detector fails, Orukeet can still
attempt the retry. The retry uses the loaded recognizer and splices the
result into its original position if it fits within the transcript limit.
An empty or failed retry leaves the first decode intact.

Semantic editing uses bounded UTF-8 chunks with a recent cleaned draft tail.
Chunk and tail boundaries follow platform ICU character boundaries without
normalizing the text. The tail starts at a word boundary when one fits. A single character cluster larger than the 1,000-byte
chunk budget fails explicitly rather than being split.
With native streaming and live previews, provisional recognition appears while
one cleanup worker processes complete hypotheses independently. Only the latest
pending hypothesis is retained. While recording, a completed edit can update an
exactly unchanged prefix in the same language when the newer text extends it at
a whitespace boundary. The remaining words come from the newest hypothesis.
Changes within that prefix or to its language cancel an incompatible edit
in progress. Stop submits the complete final transcript. If its text or language
differs from the running preview edit, Stop cancels it and waits for native
completion before starting the final edit. Matching text and language can reuse
the running edit.
Cancellation suppresses publication immediately. Local text generation requests
native cancellation and waits for its terminal callback before releasing the
conversation. If decoding begins after the first cancellation request, the
first streamed message triggers another request. Synchronous model loading,
conversation setup and native speech decoding release resources after returning.
On devices that report less than 6 GiB of RAM to Android, Nemotron streams raw
recognition and Gemma 4 E2B or Qwen3 1.7B starts cleanup after the recognizer closes. If final
language detection switches to Nemotron, the service first closes any existing
live cleanup worker for this combination and starts fresh cleanup after recognition.
After cancellation, a new dictation waits for field rollback and any remaining
cleanup work from the cancelled session. A replacement accessibility service
also waits for the old instance's native workers to finish.
Failed provisional cleanup is skipped without ending recording; failed final
cleanup is reported rather than replaced with an earlier successful hypothesis.
Orukeet phrase previews run any enabled text cleanup at Stop. In direct Orukeet
dictation, the service can verify the cleanup model's files while recording.
Speech and cleanup checks can run independently. Final cleanup reuses a
completed check from the same session and starts its engine after recognition.
Cancellation releases the verified files and cancels a check still in progress.
After Stop, the user can choose the original transcript while final recognition
is still running. This cancels cleanup work and uses the final recognized text.
Closing the keyboard while processing hides the microphone and its controls.
Processing can finish while the same eligible field stays focused and the
text and selection still match the dictation. A change to that target cancels
the pending insertion. With local dictation the finished text can be offered
to copy. If the field leaves the screen during local recording, the microphone
stops and the captured speech is processed the same way. A field that stays
focused but changes, such as a moved caret, still cancels. Reopening the
keyboard can show Undo for the remainder of its existing window.

With cloud transcription or cloud cleanup enabled, an automatic stop never
authorizes a send. A recording limit, interruption or hidden keyboard leaves
the recording pending only while the same eligible field stays focused and
unchanged. Finish and Cancel return with the keyboard. An explicit Finish
continues through the usual field, profile and consent checks. After one
minute without a decision, the service discards the recording. An unfinished
press cannot activate a different action when the control changes or reappears.
An Android request to interrupt accessibility feedback dismisses any pending
Copy dialog. Dictation and its Undo action continue to follow the current
editor state. Unbinding the service ends the recording and clears its controls.
It also cancels unfinished microphone gestures. Settings changes and editor
events cannot restore the overlay until the service reconnects.
Selected-text replacement also waits until Stop.
With live preview enabled and an empty selection, final recognition can update
the visible draft while cleanup runs. If a matching contextual edit is
unavailable, the formatter already used during recording can update the draft
with final punctuation before it closes. **Use original transcript** inserts
the unchanged recognition result. Both previews use the same target checks.
If the editor refuses a live write and a
fresh read confirms the same field, text and selection, capture continues
without further preview writes. Stop still processes and inserts the final
transcript using the normal target checks.
If final recognition returns no words or fails before producing a transcript,
DictaTap attempts to restore the original editor text and caret. The
missing-model message still names the required model. If the restored field
still matches, DictaTap offers the last acknowledged live preview in a copy dialog
and labels it as partial. Copying requires an explicit tap.
If an accepted write times out after Stop,
the service checks briefly for it in the same field and rolls back a matching
late write before offering Copy. A provisional write that times out offers the
recognized transcript. A rejected final write offers the finished text and,
when cleanup changed it, the original transcript.
After a successful insertion, the original remains available until Undo
expires or the field changes. If reinsertion exceeds the editor or app length
limit, **Copy original** writes only the recognized speech to the clipboard.
Copying leaves the field and the Undo deadline intact.

In ordinary prose, inserting a word at the end of another word before
existing whitespace leaves one separator on the left. The existing
whitespace on the right stays intact. A caret inside a word still allows
literal insertion.

Spoken line breaks are off by default. In a multiline prose field, the
optional command converts “new line” or “nový řádek” between dictated
words to one newline and “new paragraph” or “nový odstavec” to two.
This runs once at Stop. Single-line, password, URL, email and copy-only
targets keep the literal words. Cloud processing, a correction cue or a
text editing model takes precedence. The original transcript remains
available through the same recovery controls.

Operations append, replace that tail, replace the whole current draft, or report
unsupported editing. Global replacement affects only the current dictation.
Unseen older content stays outside tail replacements. Local cleanup checks
both the old tail and the new speech for text loss. When the proposal starts
with the unchanged tail, only the remainder counts toward the new speech.
For each trimmed input of at least 160 UTF-16 code units, a result shorter
than half its length requires review. This also covers a short nonempty
whole-draft proposal on the first input. The original transcript stays in
the field and **Use shorter edit** offers the proposal. A later whole-draft
reset confirmed independently can clear an earlier review.
A failed final cleanup leaves **Use original transcript** available for the
same accessibility timeout as Undo when the raw text fits the same eligible
field. Choosing it uses the usual target and write
checks. If no choice is made or the field cannot accept it, the service
rolls back the provisional draft if it still matches and offers the raw text
to copy. Moving the caret or leaving the target cancels the offer.

Transcripts are bounded to 50,000 UTF-16 code units. Parsers consume complete values and
reject malformed syntax, duplicate/unknown fields, and wrong types without echoing
private payloads in errors.

## Distribution

Minimum API 28. The namespace is `cz.localvoice.app` and the application ID
is `com.majkeylab.seliaspeak`. From Preview 133 the version code equals the
preview number. Release builds target arm64. GitHub pre-releases carry the
signed APK and its SHA-256 checksum. Google Play internal tests use an app bundle.
Production access remains gated by app setup and closed testing. Optional
cloud transcription and cleanup use providers and keys the user configures; DictaTap
accounts, hosted DictaTap inference, desktop clients, voice cloning, and acoustic
fine-tuning are outside this Android iteration.
