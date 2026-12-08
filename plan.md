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

## Goals and status

Status as of 2026-12-08. Update a row whenever its status changes.

| Goal | Status |
| --- | --- |
| Android 9+, keeps the user's own keyboard | Done. Verified on Huawei YAL-L21 (Android 10) and Android 9 and 16 emulators. |
| Floating microphone over the keyboard: tap to start, tap to stop | Done. Placement and size are adjustable. |
| Local model catalog: search, language filters, size, error rates, recommendations | Done. Unmeasured values are labeled, never invented. |
| Several installed models, one selected; hidden advanced language routing | Done. Czech + English preset; mixed Czech/English accuracy is still weak. |
| Live text while speaking, for models that stream | Done for streaming models. |
| Rambler-style local cleanup, e.g. "nvm just say ok" gives "ok" | Works with Gemma 4 E2B in English and Czech. Experimental and off by default; 15 to 25 s after Stop on the Huawei. |
| Free and local by default, strong privacy and security | Done. Optional cloud providers exist; whether to hide them waits for the user. |
| Proprietary license; GitHub repo and Google Play | GitHub repo and pre-releases done. Play listing is a draft; upload waits for the user. |
| Proprietary license in the user's other repos | 9 of 10 done. [SeliaLists #31](https://github.com/Majkey25/selia-lists/pull/31) is still open and needs another maintainer's approval. |
| Windows, Linux and macOS apps with a shortcut | Later stage. Not started. |
| Quality bar: 9.8/10 before calling the app finished | Not reached. Do not put the PC to sleep until it is. |

## Open work

* Cleanup speed after Stop on mid-range phones.
* Mixed Czech and English recognition accuracy.
* Unplugged battery measurement (needs the user to unplug the Huawei).
* Speech recognized through the floating microphone on Android 11+. On the Android 16 emulator the bubble shows over Gboard and capture starts and stops, but no speech was fed in. TalkBack and OEM keyboards are untested.
* Play store listing text and screenshots are stale.

## Waiting for the user

* Battery test with the Huawei unplugged.
* Google Play upload: needs a versionCode bump and the user's Play Console login.
* Draft PR or merge of `feat/local-dictation-preview/30-11-2026` into `main`.
* Whether to trust verified model files by size and modification time.
* Whether to hide cloud providers.

## Release channel

Push `feat/local-dictation-preview/30-11-2026`, wait for CI, sign the release
APK with the local preview signing script, and publish a GitHub pre-release
`v0.1.0-preview.N` with the APK and `SHA256SUMS.txt`. Latest published:
[Preview 132](https://github.com/Majkey25/selia-speak/releases/tag/v0.1.0-preview.132) (2026-12-08).

Device testing uses the connected Huawei. Start the emulator only when a
check truly needs it, and stop it afterwards.

## Log

* 2026-12-08: plan created from the thread history.
* 2026-12-08: Preview 132 published. It adds restricted-settings guidance for APKs installed from a file on Android 13+, and drops an echoed draft around a corrected cleanup section.
* 2026-12-08: dashboard polish on the Huawei. Cloud providers and Appearance got their own icons; Pause dictation shows only once the floating microphone can run. Model browser chip rows wrap instead of scrolling sideways, so every filter and sort option is visible.
