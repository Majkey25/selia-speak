# Selia Speak plan

This is a living document. Any agent working on Selia Speak may edit it and
must keep it current in real time: update a status as soon as it changes,
record new user requirements and decisions when they arrive, and move
finished or dropped items to the log. Keep the original assignment section
verbatim so the founding idea is never lost.

Detailed evidence lives in [docs/QA.md](docs/QA.md), behavior in
[docs/SPEC.md](docs/SPEC.md) and user-facing setup in [README.md](README.md).

## Original assignment (verbatim)

From the T3 thread "Lokální Android speech-to-text aplikace"
(`c49f0b5a-cd34-4c5e-8022-b6bd80b2067d`).

### 2026-11-12, first message

> Chtěl budělat novou aplikaci, která bude fungovat prakticky úplně stejně jako aplikace phravia. Je to aplikace, přes kterou vlastně přes API Key se dokážu. vlastně připojit nám model na cloudu a vlastně když otevřu klávesnici, tak se mi ukáže floating ikoná, na kterou, když vlastně kliknu, tak začnu mluvit. A když na to kliknu znovu, tak přestanu mluvit. Líbí se mi ten ta simple věc, vlastně, jak to dokáže děl integrovat vlastně do telefonu. A chtěl bych to udělat úplně stejně. Totální kopie té aplikace je úplně stejně se všem všude jenom lepší UI, kvalitnější všechno, a aby to bylo fakt simple a hlavně, aby performance a sekurity byla fakt na mixovém místě. Ale chci mít možnost, aby se tam dali stáhnout lokální modely. úplně stejně jako to dělá T3 code, že tam můžeš najinstovat na tom daném zařízení vlastně konkrétní modely a ukazuje to tam ty dané jazyky, které asi vyberu, by to podporovalo, takže se tam vidí jednotlivé hodnocení a dokážu se na základě toho vybrat nejlepší jazyk. A celkově to dokáže doporučen a tak dál. A nainstelují si vlastně lokálně do telefonu jazyk a dokážu vlastně přesto potom tak jednoduše vlastně mluvit. A je to super. Takže to chci udělat. V budoucnu bych chtěl udělat i aplikaci na Windows a Linux a Apple, kde vlastně to bude fungovat stejně jako na předskláção zkratku se to vlastně zapne mikrofon. Podobně jak funguje třeba VoiceFlow. Já bych to chtěl hodně okopírovat VoiceFlow a Fraviu přesto, jak to vypadá, funguje, a chtěl bych to prostě udělat stejně dobře, ale lépe. Takže my za to založíme na to nový GitHub repozitář, vymysli nějaké jméno třeba selia Speak nebo selia Text. Uvidíš, co bude lepší, nebo klidně něco originálnějšího ještě, co moc neexistuje, aby se mohlo vytvořit a i aplikaci vyloženě na Google Play konzol a na developer konzol. Já už totiž několik aplikací na GitHub a i Google Play mám a chtěl bych to přijat taky na Google Play. Takže zatím začneme GitHubem a tím, že to zaregistrujeme na Google Play, dáme tam ikona a všechno a začne vlastně na to pracovat. Já mám tady připojený svůj telefon na testování Huavej, který je připojený přes USB debugging, takže můžeš to jména testovat a lokálně všechno udělat, aby to fungovalo. Chci, aby to mělo podporu Android 9 a víš a chci prostě, aby to fungovalo. Jednoduše, simple, kvalitně a nainstalovat prostě přes tu aplikaci, jednoduše lokální, prostě speech to text model a přes něj prostě potom mluvit. A je to vložňát telefonu. Protože ty telefonuční doby jsou tak prostě dobré, že to dokážou rozjet, tak prostě udělat možnost, jak rozjet tady ty modely a lokálně vlastně mluvit přesto. Zdarma, o to jde, že je to zdarma všechno, protože to běží lokálně, že jo? První, vytvoř plán a až odsouhlasím název a všechno, tak potom teprv můžeš začít implementovat. Takže zatím si prostě zkus scriptnout data aplikace hravia a voice flow tak, aby to fungovalo prostě stejně a lépe. S tím, že to není cloud, všechno běží lokálně. Takže tak. A na GitHub chci mít licenci proprietary, což jako open source licence, ale prostě hej, je to moje, jestli něco chceš, tak mi zaplat chápeš. Takže tak. A taky zkontroluj, že všechny moje ostatní Google aplikace, které mám na GitHub, mají taky proprietary licenci, protože tam chci mít taky proprietary licenci.

> taky se podivej jestli uz neco takoveho neexistuje

### 2026-11-12, model catalog

> lokalne chci zvladat vsehcny jazyky podle vsech ndostupnych lokalni modelu podobne jako t3code uzivatel sui v menu navoli bude tam search bar a uzivatel prodle filtru jazyla atd si vyfiltruje hodici modely a podle hodnoceni chybovosti si a velikosti modelu si vybere nejlepsi

### 2026-11-12, name, dashboard, routing, live text and Rambler

> Selia speak it is
>
> Představují si aplikaci úplně jednoduše. Užívatel ji otevře, udělá se rychlý onboarding a vlastně dostane ho to do dashboard, kde vidí, jestli aplikace funguje, nefunguje, jak je vybraný model a tak dále. Jediné, co na prakticky může udělat, je zastavit aplikaci, upravit oprávnění a vybrat si model. A, nebo neinstalovat. Můžeme neinstalovat víc zároveň, ale vybraný funkční může být jeden jeden. Jo. Samozřejmě tam může si stáhnout a ještě nastavit to, že tam bude model, který bude rozlišovat, jakým jazykem mluví. A pak to vybere ten model si nainstalovaných, který je nejlepší, protože ne si chcou once nastavit, jako je pokročilé nastavení. Protože ne každý model umí automatické rozpoznávání jazyka, takže tam je potřeba potom ve filtraci a ve filtrování taky říct, který model ráno umí rozpoznávat víc jazyků a který ne. Takže podle toho se nastaví vlastně i automatický, to je automatické rozpoznávání na zaké toho, co je to model, nebo manuální zase si uživatel nastaví pro konkrétní, anebo rozšířené možnosti, kde si uživatel prostě nastaví Kde si nastaví více modelů zároveň a nastaví si vlastně model, který tam bude také dostupný, nebo vlastně rozpoznávání toho jazyka, to znamená místy všel input přímo do modelu, tak vlastně prvních několik věc zjistí, co je to za jazyk a pak na základě jazyka to zvolí jeden z těch instalových modelů to si už života nastavek a rozšířené nastavení, ale to je prostě pro pokročilé a bude to schované. Každopádně, úplně jednoduše, člověk se najde jazyk, najde model, nainsoluje si ho a pak se může zvolit nebo ne. Jakmile ho zvolí, tak už je to funkční, vlastně nastaví se tam tu pomoucí okno stejně jako v aplikaci Pravia a ostatních aplikacích, nastaví lokaci, kde to chce mít, vždycky se to zobrazí při zobrazení klávesnice a je to hotové. Vždycky jenom zmářit tlačítko, mluví a hned se o to vlastně přepíše do textu. Ideálně by bylo. Kdyby modely, které to podporují, tak mohlo v reálném čase tam ten text skákat a v reálném čase se tam mohl měnit v té klávesnici, nebo prostě v tom textu. Bylo by to super, když vlastně uživatel mluví tak aby už rovnou viděl ten přepis a před jeho očima se tam upravovalo vlastně na základě toho, co říkám. A také bylo super, kdyby ty modely uměly a ta aplikace to podporovala vlastně ten Rambler feature, že je vlastně od Google ten přepis, který sluje Lambr. Rambler. To dokáže vlastně dělat to, když uživatel řekne něco a pak se opraví a řekne, že to vlastně myslel jinak, tak v tom textu zůstane jenom ta opravená verze. To znamená tady ta featura, že vlastně ten modulátor dokáže reálně reagovat na to, co uživatel řekne a když se opraví, tak se to opraví v tom textu. A reálně tam jenom to, co ten uživatel chce. Takže když se bude patnáct mluvit, a pak řekneš, že to blbozi, to všechno zahodí a jinou napíše jednoduchu odpověď ok, tak to tam napíše jenom ok a nebude tam dávat tu patnáctový přepis, který ten co dobu byl. Víš, co a reálně předčasně se to uvidí a bude se to přepisovat. Bylo by se bylo, že to bylo takhle pokročilé a fungovalo to prostě takto hezky.

### 2026-11-14, review, UI and local Rambler

> review the code fix bugs and make the ui better
>
> Alslo make the rumbler/text cleanup work yk what I mean the live text correction based on the context and also when user says like nvm just say ok it will just say ok yk smth like htis https://support.google.com/pixelphone/answer/17468539?hl=en also voiceflow app has it I think
>
> I want to have it the same but... locally I love how t3code lets you locally download multiple models but i want it for my phone keyboard...

### Later directives

* 2026-12-07: "use all available models for this job only those who are acvtually inteligent i want to save openai sub for a bit so it lasts longer"
* 2026-12-07: "Continue untill fully done"
* Early December: "Cintinue enhancing the app anf inishing all the features and push them everywhere"
* Early December: "If you think this app is complete with all the features and you would score it 9.8/10 than ok finish it and put this pc to sleep. But i dont think its there"
* 2026-12-08: "you do not need me those things that need me we will do after the app is complete"
* 2026-12-08: "Continue until complete do not stop"
* 2026-12-08: keep this plan in the project and update it in real time.
* 2026-12-10: "pojdme tu apliakci dodelat tak at je scored 9.5 vice po vsech strankach neprestavej dokud to tak nebude mas k dispozici vsechny modely pouzij fable astra a sol cokoliv hlavne to uz podjme dodelat podle puvodniho zadani ktere najde v tomto chatu"
* 2026-12-10: "vse postupne nasazuj a aktualizuj"
* 2026-12-10: "jestlize potrebujes novejsi telefon tak si zapni emulator ale vypni ho a odstran jak ho nebudes potrebovat"
* 2026-12-10: "mer jen to co je meritelne nahrani do play bude v budoucnu a mereni baterie nejde zmerit..." Battery discharge and the Play upload are out of scope for the rating; measure only what can be measured here.

## Goals and status

Status as of 2026-12-10. Update a row whenever its status changes.

| Goal | Status |
| --- | --- |
| Android 9+, keeps the user's own keyboard | Done. Verified on Huawei YAL-L21 (Android 10) and Android 9 and 16 emulators. |
| Floating microphone over the keyboard: tap to start, tap to stop | Done. Placement and size are adjustable. |
| Local model catalog: search, language filters, size, error rates, recommendations | Done. Unmeasured values are labeled, never invented. |
| Several installed models, one selected; hidden advanced language routing | Done. Czech + English preset; mixed Czech/English accuracy is still weak. |
| Live text while speaking, for models that stream | Done for streaming models. |
| Rambler-style local cleanup, e.g. "nvm just say ok" gives "ok" | Works with Gemma 4 E2B in English and Czech. Experimental and off by default. On the 5.5 GiB Huawei, corrected text appeared about 18 s after Stop for the short retraction fixtures. Orukeet finishes in about 1 s, Gemma opens in about 6 s, and the edit takes about 10 s. Longer passages add generation time. |
| Free and local by default, strong privacy and security | Done. Optional cloud providers exist; whether to hide them waits for the user. |
| Proprietary license; GitHub repo and Google Play | Proprietary license restored on 2026-12-10 after commit 955f6e6 had replaced it with MIT on this branch. GitHub repo and pre-releases done; versionCode follows the preview number from 133. Play internal testing has version 1 (0.1.0) from 16 November; newer uploads and the listing refresh wait for the user's Play Console login. |
| Proprietary license in the user's other repos | 9 of 10 done. [SeliaLists #31](https://github.com/Majkey25/selia-lists/pull/31) is still open and needs another maintainer's approval. |
| Windows, Linux and macOS apps with a shortcut | Later stage. Not started. |
| Quality bar: 9.5/10 on every dimension (2026-12-10 request), counting only what can be measured here | Not reached. Independent reviews on 2026-12-10: Fable 6.6 then 7.1, Sol 7.5. After Preview 136: Fable 7.7, Sol 8.0; language routing (5.5 to 5.7) and cleanup (5.7 to 7.0) score lowest. Do not put the PC to sleep until it is. |

## Open work

* Mixed Czech and English recognition accuracy. Both configurations
  exceeded the zero-added-pause WER limit on the Huawei microphone.
  The [frozen comparison](#frozen-czech-and-english-acceptance-comparison)
  is complete. Further acceptance evidence needs a new cohort,
  natural speech from a bilingual speaker and another handset.
  The [independent dictation check](.reference/independent-dictation-check/README.md)
  pins a local test-signed release and specifies how to record
  the live microphone and editor results.
* Speech recognition on Android 11+. The Android 16 emulator passed a Settings Search replay with Gboard, Zipformer live preview, all 17 reference words, and Undo. Physical microphone input on Android 11 and later, TalkBack and OEM keyboards are untested.
* Play listing: English and Czech text, five screenshots and a 1024x500 feature graphic in each language are in `store/`. Uploading them waits for the user.

## Waiting for the user

* Later, by the user's decision: Google Play upload of a current preview and the listing from `store/`, with the user's Play Console login.
* Not measurable here, by the user's decision: unplugged battery discharge.
* Draft PR or merge of `feat/local-dictation-preview/30-11-2026` into `main`.
* Whether to trust verified model files by size and modification time.
* Whether to hide cloud providers.

## Release channel

Push `feat/local-dictation-preview/30-11-2026`, wait for CI, sign the release
APK with the local preview signing script, and publish a GitHub pre-release
`v0.1.0-preview.N` with the APK and `SHA256SUMS.txt`. Set `versionCode` and
`versionName` in `app/build.gradle.kts` to the preview number first. Latest
published: [Preview 136](https://github.com/Majkey25/selia-speak/releases/tag/v0.1.0-preview.136) (2026-12-10).

Device testing uses the connected Huawei. Start the emulator only when a
check truly needs it, and stop it afterwards.

## Log

* 2026-12-08: plan created from the thread history.
* 2026-12-08: Preview 132 published. It adds restricted-settings guidance for APKs installed from a file on Android 13+, and drops an echoed draft around a corrected cleanup section.
* 2026-12-08: dashboard polish on the Huawei. Cloud providers and Appearance got their own icons; Pause dictation shows only once the floating microphone can run. Model browser chip rows wrap instead of scrolling sideways, so every filter and sort option is visible.
* 2026-12-08: recovered all 46 recognition rows from the earlier Huawei replay with a non-debuggable APK signed with the test certificate. The recorded result for the eight mixed clips was 49 edits in 154 words, down from 102. All 38 controls kept their routes and transcripts. The final instrumentation status was not recorded.
* 2026-12-08: fixed the cleanup warm-up check when routing is off. A Robolectric service test uses the Huawei's RAM size and confirms that active Orukeet still waits during Gemma warm-up and that Zipformer can start with the Orukeet route saved. All 284 JVM tests, Android lint, and both debug APK builds passed. The offline Huawei native test also passed with Czech routed to Orukeet and English to Zipformer. The separate editor test timed out before recording because the accessibility service did not bind after instrumentation started. The original Huawei packages and settings were verified after restoration.
* 2026-12-08: the same debug build passed the offline Huawei editor replay after starting instrumentation with the service disabled and enabling it once the test editor was ready. VoxLingua routed English to Parakeet v2 (0 of 14 word edits) and Czech to FastConformer (2 of 11). Undo restored text and caret for both recordings. The phone's original APKs and settings were verified after restoration.
* 2026-12-08: completed the 14-stage Huawei USB diagnostic with English Parakeet v2, Czech FastConformer, and VoxLingua. All six speaker-to-microphone dictations matched the reference and passed Undo. The validator accepted the USB report and rejected it in battery mode. The same source also built an unsigned release APK and passed release lint with 0 errors and 24 warnings.
* 2026-12-08: the Android 16 Settings Search test passed after enabling the accessibility service from the test runner. The field kept its existing text, previewed the replayed speech, appended all 17 words after Stop and restored the original text with Undo.
* 2026-12-08: fixed cleanup warm-up starting after the dashboard went into the background. The Huawei reproduced the failure with Gemma verification held until the activity stopped. The fixed build deferred warm-up until the dashboard returned. The same device test, all 284 JVM tests, both debug builds and lint passed.
* 2026-12-08: the local test-signed release passed two offline Huawei microphone tests. Replacing the English route in Settings preserved both English takes (17 words each) and the Czech take (11 words). Both mixed language orders committed 28 of 28 words with Undo. Stop to editor took 4.754 s and 5.001 s. The Czech-first live preview was empty. The phone's original APKs and settings were restored.
* 2026-12-08: the candidate reuses FastConformer for the first Czech phrase. The Huawei showed all 11 Czech words before Stop in the Czech-first take, with one final spelling edit and successful Undo. The English-first control showed both languages before Stop but failed the final accuracy gate with 12 edits. That take's PCM was unavailable for replay. The candidate is uncommitted pending the mixed accuracy and lifecycle checks.
* 2026-12-08: the paired Huawei debug audit passed all six mixed microphone takes with five edits in 168 words and successful Undo. Orukeet replay reproduced all six editor transcripts. On the exact Czech clauses, FastConformer made zero edits in 66 words while Orukeet and Parakeet v3 made five each. This confirms a decoder spelling difference on the pinned sentence. The 12-edit release failure did not recur.
* 2026-12-08: fixed the Czech-first route missing English across a zero-gap switch. The Huawei replay switched from FastConformer to Orukeet after disjoint language checks and improved from 15 to 5 edits in 22 words. The preview stopped before the English ending. Both Czech-only final controls matched the baseline. The zero-gap test still exceeded two edits, while the paused fixture passed both orders with one edit each and complete Czech-first opening preview.
* 2026-12-08: verified the Czech preview lifecycle on Huawei with a decoded preview held before publication. Cancel restored text and caret in 405 ms, and the next recording committed all 11 Czech words after Stop and passed Undo. The English controls before and after each committed all 17 words through Zipformer. This verifies the editor and recognizer handoff after decode.
* 2026-12-08: compared five decoder combinations at the known junction on eight zero-gap Huawei replays. Whole Orukeet made 49 edits in 154 words, split Orukeet made 44 and the configured Zipformer plus FastConformer made 62. The Czech-first Hebrew-family result was 5 edits whole, 6 split with Orukeet and 7 with the configured models. Orukeet open took 3.046 s in this run. Production routing stayed unchanged.
* 2026-12-08: the Czech-first zero-gap replay prepared Orukeet after two agreeing live ending checks and reused it at Stop. Stop to editor fell from 5.255 s to 2.409 s. All four preview and final transcripts matched the cold fallback run, with no warm-up on the Czech-only controls. The mixed replay still had five word edits, above the two-edit limit.
* 2026-12-08: Cancel after Orukeet opened restored the external editor's text and caret in 263 ms on Huawei. No final decode ran. The next recording used FastConformer, committed all 11 Czech words and passed Undo. Cancel during the native open remains unmeasured.
* 2026-12-08: the same eight no-pause Huawei PCM replays produced 49 whole-input edits with Orukeet, 74 with raw Parakeet v3, 72 with Nemotron 3.5 and 123 with Whisper Base. Exact fixture splits gave 44 edits with Orukeet or Parakeet v3, with two cases worse in each arm. Whisper language hints lowered its split result from 70 to 66 edits. Production routing stayed unchanged.
* 2026-12-08: reproduced Stop discarding a confirmed English phrase after the speaker returned to Czech. The candidate matched the live window against captured PCM, kept Orukeet and retried its missing Czech opening. The same Huawei replay improved from 19 to 11 edits in 28 words and preserved all three phrases. Stop to editor increased from 2.341 s to 2.688 to 2.913 s. The Czech-only control stayed on FastConformer. The mixed test still failed its 10-edit limit.
* 2026-12-08: fixed the reverse case on Huawei. Stop now retains Orukeet when the confirmed live Czech window matches the recording and separate later speech confirms the return to English. The same replay went from 17 to 1 edits in 54 words and from 4.957 to 3.512 s after Stop. The English-only control stayed on Zipformer and Undo passed.
* 2026-12-08: two Huawei speaker-to-microphone takes verified the English, Czech, English switch, with 1 and 2 edits in 54 words. Orukeet decoded the captured PCM and Undo restored text and caret. Both English-only controls stayed on Zipformer. Stop to editor took 3.434 and 3.730 s on the mixed takes.
* 2026-12-08: the local test-signed, non-debuggable release passed the English, Czech, English speaker-to-microphone test on Huawei with 2 edits in 54 words and 3.351 s from Stop to editor. English-only scored 5 edits in 43 words. Undo passed in both. The test verified editor behavior without native routing logs.
* 2026-12-10: the Huawei Stop-only candidate preserved Czech, English and Czech in the same paused replay twice. The route changed from FastConformer to Orukeet and edits fell from 20 to 10 of 28. Stop to editor took 5.987 and 6.769 s. A Czech control exercised the new detector check and kept FastConformer in both runs. Two other paused cases still missed the route, so the matrix gate failed. All 287 JVM tests, lint and both debug APK builds passed. The original Huawei APKs, settings and bound accessibility service were verified after restoration. The USB report still fails battery-mode validation.
* 2026-12-10: the short-tail paused route now corroborates the middle phrase and both Czech edges. On Huawei, row 38 selected Orukeet and went from 22 to 6 edits in 24 words in both enabled replays. Stop to insertion took 6.970 and 6.389 s. Row 42 kept its result, the Czech control stayed on FastConformer, and Undo passed all nine takes. The candidate detector audit still refused four unconfigured-language controls and row 36. All 287 JVM tests, lint and both debug APK builds passed. The original Huawei state was checked after restoration. Battery discharge and the independent quality rating remain open.
* 2026-12-10: completed all 129 Huawei debug replays on USB with the same candidate APK. The enabled runs chose identical routes, sent 15 of 17 paused recordings to Orukeet and kept all ten one-language routes. Paused edits fell from 252 to 108 of 397 words in both enabled runs. The acceptance checker rejected row 36 and flagged low phrase coverage on rows 14, 22 and 40. In row 28, the switch to Orukeet replaced a partial FastConformer commit with no commit. Undo passed on all 112 commits. Original APKs, settings and corpus were verified after restoration.
* 2026-12-10: fixed the row 28 blank Orukeet result after the Czech-to-English switch. The second language was too short for the usual three-second minimum on each side of the split. A retry with the existing two-second VoxLingua windows recovered both phrases and committed 7/19 edits twice, with Stop to editor in 5.985 and 5.040 s. Three neighboring controls kept their routes and edit scores. All 12 takes passed Undo, and all 287 JVM tests, lint and both debug APK builds passed.
* 2026-12-10: the local test-signed release passed both microphone orders with a pause and lost the Czech phrase in one English-first take without a pause. A debug take reproduced 11/28 edits on Zipformer after the final detector returned `ha`. Direct Orukeet on the identical captured PCM scored 2/28. The candidate retains matching live evidence for an unconfigured Stop label when the final window overlaps the opening. The routing regression and all 288 JVM tests passed, with both debug and release builds and lint. The branch did not fire in the candidate microphone replays. All six chose Orukeet and passed Undo, with one result over the two-edit limit. The candidate release passed both no-pause takes with 0 and 1 edits. In the baseline release Settings test, both English takes were exact; one Czech word failed the control assertion. The original Huawei state was verified after restoration.
* 2026-12-10: verified the continuous-change recovery on Huawei with real native preview inference and scripted Stop labels. The saved Czech window matched the capture. Prepared and cold Stop both used Orukeet and produced the same text with two edits. Simulated overflow discarded the live evidence and kept Zipformer. In 36 external-editor replays, all ten one-language controls kept their routes and all takes passed Undo. The two mixed controls scored two and one edits with fallback on in both runs. The median control Stop increase was 306.5 ms and 277 ms against the 300 ms limit. The original Huawei APKs, settings and corpus were verified after restoration. Battery discharge and independent sign-off remain open.
* 2026-12-10: compared four installed language detectors on 432 paired PCM windows from nine Huawei fixtures. All three Whisper variants correctly labeled the 28 English middle windows. None recovered row 36 through its own configured policy, and Tiny mislabeled a Czech-only middle as English. Combining VoxLingua and Tiny on the known cuts separated four mixed positives from five controls in this set. Automatic routing still needs broader evidence. Accepting the existing recovery dialog inserted the same Orukeet transcript in three row 36 takes, with 10/21 edits and successful Undo. Debug instrumentation and lint passed. Both runs restored the original Huawei state.
* 2026-12-10: used process CPU time and hardware instruction counts to assess workload cost without sampling the Huawei battery gauge. Ready used 61 to 148 ms of CPU per 10 s. In the same Czech, English, Czech replay, enabling fallback used 9.79 to 10.51 s of CPU and about 39 to 41 billion userspace instructions, up from 3.70 s and about 12 billion. It reduced edits from 20 to 10 of 28. Most extra CPU time came after Stop. All 12 replays passed Undo. The original Huawei state was restored. These are workload measurements, and independent quality sign-off remains open.
* 2026-12-10: measured Stop phases on three mixed editor replays and a Czech control on the same Huawei app build. Native Orukeet opening took 2.69 to 2.84 s on both Czech-first cases. Full verification took 0.55 to 0.72 s on row 38 and cached verification took 2 to 3 ms on row 42. Each used the confirmed route without a second detector pass. The English-first return already had Orukeet open about 2.1 s before Stop and inserted in 3.50 to 3.51 s. All 12 runs passed Undo. The original Huawei state was restored.
* 2026-12-10: fixed two Stop boundaries that discarded an already confirmed English window in Czech-first dictation. The same Huawei replay retained Orukeet and improved from 19 to 11 edits in 28 words at both checkpoints. Stop took 6.172 and 5.420 s on the corrected route. The next Czech control stayed on FastConformer with 7/15 edits and all editor Undo checks passed. All 288 JVM tests, debug and release builds and lint passed. Both runs restored the original Huawei state.
* 2026-12-10: verified the current local test-signed release and debug model replacement through Settings on the offline Huawei. Both English takes per build matched all 17 words. Debug confirmed native Orukeet, Zipformer and FastConformer choices. In release, the English change from Orukeet to Zipformer reduced process CPU from 6.394 to 3.327 s, with live preview off. Both editor tests failed the Czech exact-text check. A separate FastConformer run reproduced 9 and 6 edits on 11-word raw microphone captures, and 0 and 1 edits with speaker playback raised 10 dB. The digital controls were exact. All editor Undo checks passed, and the original Huawei state was restored. Production code was unchanged in these tests.
* 2026-12-10: compared digital gain on identical FastConformer inputs across seven Czech fixtures on Huawei. On the weaker microphone captures, both the 10 dB arm and the app's quiet gain helper changed 18 to 19 edits in 62 words. Neither helped any of the 21 digital or microphone inputs. Stronger speaker playback before capture lowered the original microphone total to 14 edits, matching the digital control's edit count. The benchmark completed 63 decodes, debug instrumentation and lint passed, and the original Huawei state was restored. The app's gain policy was unchanged.
* 2026-12-10: compared 16 and 48 kHz Android capture requests on the seven Czech fixtures. Requesting 48 kHz lowered FastConformer edits from 23 to 19 of 62, counting one forced decode after ordinary speech rejection. Correct VoxLingua labels fell from 7/7 to 5/7. The test resampler used 514 ms of app CPU across 47.6 s of audio. This supports retaining 16 kHz. The current Windows outputs did not provide a verified external-speaker path, so the benchmark used the phone speaker. Debug instrumentation and lint passed and the device state was restored.
* 2026-12-10: paired new Czech VoxPopuli and English FLEURS combinations in the Huawei editor with the same PCM. Enabling language-change fallback selected Orukeet in all eight mixed replays and reduced edits from 109 to 23 in 214 reference words. All four single-language controls kept their routes. Their combined edits rose from eight to nine. Median Stop to editor on the six paused mixed inputs rose from 2.278 to 5.162 s. All 24 takes passed Undo. The app code stayed unchanged, and the device was restored.
* 2026-12-10: fixed the pause search missing English after a longer Czech opening. The debug test reproduced both misses and showed that Orukeet recovered all English words on the exact PCM. The local test-signed release improved the two targeted recordings from 29 to 3 edits in 55 words. Stop to editor took 5.357 and 5.440 s. Across all eight mixed recordings, edits fell from 56 to 30 in 214 words. All 12 release takes passed Undo. One Czech-first case with zero added pause still garbled English. One English-only debug take triggered an existing false switch. All 288 JVM tests, both builds and lint passed. The original Huawei state was restored.
* 2026-12-10: preserved earlier confirmed language pauses before checking the later window. The reviewer's two-pause regression failed before the change and passed after it. On Huawei both later pauses still selected Orukeet with three edits in 55 words and all English words present. The Czech control stayed on FastConformer. All three inserts passed Undo, and the runner restored the original handset state.
* 2026-12-10: closed the frozen Huawei comparison after 200 attempts. The release microphone runs missed the zero-added-pause WER limit and editor gate in both modes. Model recommendations remain open pending independent evidence. The handset was restored and passed to the radar test.
* 2026-12-10: rechecked [cloud consent and local recovery](docs/QA.md#consent-recheck-on-the-10-december-routing-candidate) on the current Huawei debug build. All ten editor scenarios, the Keystore check and 14 JVM cloud tests passed. In both unmatched-route cases, the existing confirmation used Orukeet locally, inserted all 17 words and made no call to the injected transport. Undo and the original handset state were verified.
* 2026-12-10: measured [Gemma editor latency and native phases](docs/QA.md#current-editor-timing-for-gemma-on-huawei). Stop to verified commit with Undo took 19.364 s in English and 18.299 s in Czech, with 11.534 and 10.523 s of app process CPU. The final edit waited at most 4 ms for verified files. The native repeat showed that prefill cost about 8 s on a fresh conversation, compared with about 1 to 2 s for output decoding. Both editor tests passed Undo and the original handset state was verified.
* 2026-12-10: [delivered the corrected text before Gemma closed](docs/QA.md#showing-the-corrected-text-before-gemma-closes). Both Huawei takes showed the expected correction during teardown and offered Undo only after native release. All 291 JVM tests, lint and both debug builds passed. The remaining cleanup latency is a known limit for Orukeet with Gemma on the Huawei.
* 2026-12-10: fixed the review finding that Cancel outlasted the committed text. The [blocked-close test](docs/QA.md#keeping-a-committed-edit-while-the-engine-closes) reproduced it on Huawei. With the fix, Undo worked while Gemma was still open, Start remained blocked until release, and the next dictation started and cancelled normally. The handset was restored and passed to Intoniva QA.
* 2026-12-10: built and verified the signature of the [independent evaluation APK](.reference/independent-dictation-check/README.md). The exact APK ran on the offline Huawei in both orders with a one-second pause. Both recordings inserted text and passed Undo. English to Czech scored 11/28 edits and missed the two-edit gate. Czech to English scored 1/28. The original handset state was restored. Independent live dictation remains pending. [Huawei check](docs/QA.md#evaluation-apk-on-huawei)
* 2026-12-10: [isolated the Czech errors in the debug follow-up](docs/QA.md#replaying-the-czech-clause-on-identical-audio). Stop chose Orukeet in all six takes. All six replays matched the editor, and the English clauses were exact. On the same Czech ranges, Orukeet made 22 edits in 66 reference words, FastConformer 2 and Parakeet v3 26. Two takes failed the accuracy gate and all six passed Undo. The data cover one phrase pair and leave the production policy unchanged. The handset was restored and passed to Intoniva.
* 2026-12-10: independently checked the proposed [decoder agreement rule](docs/QA.md#checking-agreement-between-czech-decoders) on 59 stored pairs. Its threshold was chosen after looking at the data. A new paired test needs recordings from independent bilingual speakers before any decoder policy or settings change.
* 2026-12-10: committed the routing and cleanup work from 8 to 10 December. Fable scored the app 6.6/10 and Sol 7.5/10 against the original assignment. Both found the MIT license, which was then restored to the proprietary terms. Astra's code review found four bugs and one risk. All five were fixed with regression tests that fail on the previous code: echo stripping at word boundaries and spoken repetitions, the Czech recovery path ignoring saved English evidence, the warm-up guard counting an unreachable default model, and a warm-up/dictation overlap in split screen. 292 JVM tests, debug and release lint and all builds passed. On the Huawei the Settings search dictation committed 17/17 words and Undo restored the field. versionCode now follows the preview number, and CI also lints and builds the release and test APKs.
* 2026-12-10: Preview 133 published. Astra's second review found three more warm-up overlap paths and a contiguous-chunk echo; one gate at native model open now covers all paths, with JVM tests and a passing Huawei dictation and warm-up test. The catalog tabs share one row, the model card is shorter, a manifest test pins permissions, backup and cleartext, and labels and 130% text were checked on the Huawei. The repository now has the English and Czech Play listing and five English screenshots. Preview 134 carries these changes.
* 2026-12-10: Preview 134 published; Fable re-scored the app at 7.1 (was 6.6). Measured on the Huawei, one fresh process per model, the peak memory each installed speech model adds while transcribing a short clip: FastConformer 70 MB, Zipformer and Moonshine 140 MB, Whisper Base 390 MB, the Parakeet family, Orukeet and Nemotron 760 to 800 MB. Catalog cards show these instead of "not measured".
* 2026-12-10: Preview 135 prepared: measured memory on cards, model names without INT8 or Quantized, "Word error rate" spelled out, and release APKs with arm64 libraries only (73.0 to 51.2 MB, libraries byte-identical). R8 shrinking was considered and deferred: native code needs keep rules and the debug test APK cannot instrument a release build for verification.
* 2026-12-10: added English and Czech 1024x500 Play feature graphics rendered from `store/feature-graphic.html`. CI now runs the six model-free instrumented test classes on Android 9 and Android 16 emulators; locally they passed 46/46 on both after a System UI dialog was closed on Android 16. The local emulators were deleted afterwards.
* 2026-12-10: [R8 now shrinks release APKs](docs/QA.md#r8-shrinking-for-release-apks): 51.2 to 27.9 MB, and Huawei cold start from a 459 to a 322 ms median over 16 launches each. Native paths passed on an instrumentable R8 build; the shipped configuration passed a dashboard, catalog and practice-field recording check without crashes. The handset was restored.
* 2026-12-10: Preview 136 published (27.9 MB, R8, catalog tab labels clear of the divider) after CI passed verify and both emulator jobs; the downloaded APK matched its checksum. With Wi-Fi validated, the Preview 136 build sent and received [zero bytes](docs/QA.md#no-network-traffic-from-the-preview-136-build) across two recordings and both catalogs. After the Preview 136 tag, cleanup model cards gained [measured memory](docs/QA.md#memory-each-cleanup-model-adds-on-huawei): about 3.3 GB for Gemma 4 E2B and Qwen3 1.7B and 2.5 GB for Qwen3 0.6B. This ships in the next preview. CI device jobs got their own dependency cache after Maven Central rate-limited two runs.

## Frozen Czech and English acceptance comparison

The production source is frozen at app patch ID
`ba776b71574e22d85a32e84556dcd9ad8d436e5f`. The held-out manifest has
SHA-256 `a6bafa38aa0aef733822d83cc63a27876ebefdf1f53d8c9e0a227eb0697efa9b`.
The eight Czech VoxPopuli clips have prior single-language results and
were excluded from the mixed tuning cohort. The eight FLEURS English
clips come from the pinned test archive already used in QA. Selection
excluded 131 observed recording IDs and their English sentences, then
kept four female and four male recordings, between four and eight
seconds, by SHA-256 order of file name within each group. This holds out
the English audio and new language pairings.

Pair the sorted English and Czech lists by index in both orders. Add no
extra pause to the first four pairs and add one second to the last four.
Keep eight single clips and four same-language joins per language as
controls. Each arm has 40 takes. Run fallback on, direct Orukeet, and
fallback off with digital PCM. Run fallback on and direct Orukeet in the
locally test-signed release through the Huawei speaker and microphone.
Each arm starts with ten seconds of editor-ready CPU observation.
Record process CPU at Start, Stop, and observed editor commit. These
are workload measurements, including instrumentation in the same process.

The fallback-on release gate is 40 commits with Undo, mixed WER at
most 15%, zero-added-pause WER at most 20%, median mixed Stop to editor
at most 5.0 s, and at most one mixed take with less than half of either
phrase matched in order. Evaluate phrase coverage at the transcript
division with the fewest combined word edits; use the least favorable
coverage when divisions tie. Count missing commits as deletions. In
digital controls, require at most one switch to Orukeet, no more than
two added word edits overall and median Stop latency within 300 ms of
fallback off. The release measures editor text and latency. Debug
routing records the selected native model at Stop. Debug direct mode
checks the saved direct configuration and the verified model files for
each take.

If both configurations fail the zero-added-pause gate, record that
limit and stop tuning this cohort. Otherwise prefer direct Orukeet if
its mixed WER is within two percentage points of fallback on, its
control WER within three points and its control median Stop latency
within 1.5 s, and it clears the zero-added-pause and editor gates. Keep
routing if direct Orukeet misses that comparison and routing passes
all gates. Treat any other result as inconclusive. Repeat a whole arm
only after an infrastructure failure. The comparison can decide the
next configuration to evaluate. An application rating needs independent
evidence beyond these recordings and this handset.

### Completed comparison

The production patch and manifest remained frozen. The microphone arms
used identical release APKs, with original handset state verified
afterwards. [QA results](docs/QA.md#frozen-czech-and-english-comparison-on-huawei)
and the [scorer output](.reference/huawei-return-paused/heldout-v1-summary.txt)
record the checks.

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

The separate [same-capture diagnostic](.reference/huawei-return-paused/README.md#same-capture-diagnosis-outside-the-acceptance-set)
reproduced a route refusal and a blank direct decode on the same
English microphone PCM before the editor. The digital control produced
text in both modes. Physical verification needs an independently
audible source or live dictation to separate handset loopback from
real speech capture.
