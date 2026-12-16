# Read aloud

Listen to a paragraph, a message, or the visible part of an article without
copying it into another app. Read aloud is a separate, optional setting in
Selia Speak. You can keep using dictation with the reader turned off.

> Read aloud requires [version 142 or later](https://github.com/Majkey25/selia-speak/releases).
> Try a sample before enabling screen access.

## Choose a voice

1. Open **Read aloud** on the dashboard. In Czech, look for **Předčítání**.
   On first launch, choose **Get started**, then **Open dashboard**. You
   can try a voice without granting microphone access or installing a
   dictation model.
2. Use **Voice language** to find the language of the text you want to
   hear. Search by name or language code. Changing this filter leaves the
   current voice selected.
3. Choose an installed voice. For a downloadable pack, tap **Download**
   first, then select a voice from the pack. If the pack offers more than
   one, use **Choose speaker**.
4. Choose a **Reading speed** and tap **Play sample**. You can try voices
   before granting access to screen text.

| Voice source | Where speech is generated | What to check |
| --- | --- | --- |
| **Android offline voices** | Your phone's text-to-speech engine receives each passage. | Selia Speak lists voices the engine reports as installed and usable offline. The engine is separate software with its own data practices. |
| **Downloadable voices** | Selia Speak runs the installed voice pack on your phone. | Packs need storage and a connection for the initial download. Available voices depend on the language and build. |

Your speech-to-text model transcribes recordings. Reading uses a separate
text-to-speech voice. Selecting one leaves your dictation model, language
routes, and cleanup settings unchanged.

<p>
  <img src="../store/screenshots/en/6-read-aloud.png" width="37%" alt="English catalog with two local voice packs available to download">
  <img src="../store/screenshots/cs/6-read-aloud.png" width="37%" alt="Czech voice filter with Supertonic 3 installed, speaker F1, speed controls and a sample button">
</p>

## Which voice should I try?

| Pack | Download | Language choices | Speaker choices |
| --- | ---: | --- | ---: |
| [Supertonic 3](https://huggingface.co/Supertone/supertonic-3) | 145.3 MB | 31 languages including Czech, Slovak and English | 10 |
| [Kokoro 82M](https://huggingface.co/hexgrad/Kokoro-82M) | 162.8 MB | US and UK English, Brazilian Portuguese, Spanish, French, Hindi, Italian and Mandarin Chinese | 54 |

For Czech, search for `cs` or `čeština`. This build of Kokoro does not
support Czech. The language controls pronunciation. The speaker changes the
voice, and some combinations will sound more natural than others. Play the
sample to decide. These figures describe the [pack catalog](../app/src/main/java/cz/localvoice/app/LocalVoicesCatalog.kt),
not a rating or a guarantee of speech quality.

Keep the screen open during a download. If you leave or cancel, you can
resume the download or remove its files. The app checks file sizes and
SHA-256 hashes before use. You can listen without a connection once the
pack is installed. Each pack has its own license linked from the app.

## Listen in another app

Turn on **Show read aloud button** and read the accessibility explanation.
Choose **Agree and enable** to opt in. If the Android service is unavailable,
use **Review accessibility access** to enable it. Android lists the shared
service as **Selia Speak floating microphone**. In Czech, look for
**Plovoucí mikrofon Selia Speak**. Open another app and drag the floating
speaker button to a convenient spot.

<p>
  <img src="reader/voice.png" width="32%" alt="Czech selected with Supertonic 3 speaker F1 before turning on screen access">
  <img src="reader/access.png" width="32%" alt="Green speaker button on the left edge of Android Settings after enabling the service">
</p>

The two screenshots above show the debug app on an Android 16 emulator.

Tap the reading button and choose an action.

| Action | What happens |
| --- | --- |
| **Read screen** | Starts with the visible text the current app exposes through Android Accessibility. |
| **Start here** | Tap a block to start there. If the app supplies character positions, playback can start at the tapped word. Otherwise, it starts at the beginning of the block. Tap **Cancel** to leave selection mode. |
| **Stop reading** | Ends playback. You can start a new reading when you are ready. |

If the instructions cover the line you want, choose **Move up** or **Move down**
to place them at the opposite edge. For a long article, scroll to the next
part and start reading again.
The reader does not scroll the page or follow changes in the background.
Switching to another app or turning the screen off ends playback.

**What counts as visible text?** Android apps provide text in blocks and
choose their order. A block can extend beyond the visible lines. If the app
does not provide character positions, the reader may speak additional lines
in that block or stop before the end. One reading is limited to 10,000 UTF-16
code units, with up to 2,000 per block when positions are unavailable.

## Privacy and control

- The reader starts only at your request. It uses text made available by
  the current app through Android Accessibility. It takes no screenshots
  and performs no optical character recognition (OCR).
- Fields marked as passwords are skipped. Other visible content, including
  names, messages, or verification codes, may be spoken. Check the screen
  and audio output before starting, especially in public.
- Selia Speak processes passages in memory and keeps no reading history.
  Reading does not record audio or send screen text through dictation,
  text cleanup, or either cloud provider.
- An Android voice passes the text to the installed speech engine even
  when the voice works offline. To synthesize speech inside Selia Speak,
  choose a downloaded pack. Voice files may come from a different host
  than dictation models. Download requests do not include screen text.

Turn off **Show read aloud button** to disable reading and keep your voice
selection. Removing the selected pack also turns reading off. Manage Android
voices in the phone's text-to-speech settings. Disabling Selia Speak in
Android Accessibility revokes access for both the reader and the floating
microphone.

## If something sounds wrong

| Symptom | Try this |
| --- | --- |
| The switch is unavailable | Select an installed voice and try **Play sample**. A language filter alone does not choose a voice. |
| No Android voice appears | Check the phone's speech engine and install offline voice data for the language, or choose an available pack. |
| The sample works but the button is missing | Open another app on an unlocked phone and finish any dictation. Check the reader switch and Android accessibility service. |
| Text is skipped or read out of order | Try **Start here** on a different paragraph. Apps can group words, change their reading order, or expose no text at all. Scans and images without accessible text cannot be read. |
| Pronunciation is wrong | Select a voice for the language of the passage and play a sample. Dictation language detection does not select a reading voice. |

[Back to Selia Speak](../README.md) ·
[Privacy policy and deletion](https://majkey25.github.io/selia-speak/) ·
[Policy source for this branch](index.html)
