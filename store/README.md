# Store assets

`icon-512.png` is generated from the native S-wave geometry.
Regenerate on Windows from the repository root:

```powershell
pwsh -NoProfile -File scripts/export-store-icon.ps1 -Destination "$PWD/store/icon-512.png"
```

The script checks the required 512 by 512 pixel dimensions.

## Google Play listing

[listing-en.md](listing-en.md) and [listing-cs.md](listing-cs.md) hold the
title, short description and full description. They fit Play's limits of
30, 80 and 4,000 characters. The copy featuring Read aloud is prepared for
the first version with that feature. Publish it only with the matching build.
Include a demonstration of the separate opt-in, reading from a selected
paragraph and stopping playback in the accessibility declaration. Review
the media playback foreground service declaration, the privacy policy and
Data safety answers alongside the app bundle. Keep test text fictional.

The original English phone screenshots in `screenshots/en` come from
a debug build of the Preview 133 source on a Huawei YAL-L21. They show
the floating microphone over Gboard on the
app's own placement screen, both model catalogs and Appearance. The
old dashboard and Android settings captures are archived in the previous
release. The current gallery contains no personal data. The
script below removes the status bar and widens each image with its own edge
columns, so it stays within Play's 2:1 limit without cutting app content.

```powershell
pwsh -NoProfile -File scripts/crop-store-screenshot.ps1 -Source raw.png -Destination store/screenshots/en/1-microphone.png
```

`screenshots/cs` holds the same screens in Czech, taken on an Android 16
emulator with a fresh install (one speech model, routing off) and the app
language set to Czech. Crop those with `-Top 130`.

The sixth screenshot in each language shows the new Read aloud screen.
These 1440 × 2880 RGB captures use the app's Compose layout rendered by
Robolectric's native graphics mode. English shows the available downloads.
Czech shows an installed Supertonic 3 pack, the selected speaker and the
sample button. The Android engine list is empty in this test environment.
These screenshots accompany the reader build only.

`feature-graphic-en.png` and `feature-graphic-cs.png` are the 1024 by 500
feature graphics, 24-bit PNG without alpha. Both are rendered from
[feature-graphic.html](feature-graphic.html), which crops the first
screenshot of each language. Regenerate from the `store` folder with Chrome:

```powershell
$chrome = "$env:ProgramFiles\Google\Chrome\Application\chrome.exe"
$page = "file:///$((Resolve-Path feature-graphic.html).Path -replace '\\', '/')"
& $chrome --headless=new --hide-scrollbars --force-device-scale-factor=1 --window-size=1024,500 --virtual-time-budget=5000 "--screenshot=$PWD\feature-graphic-en.png" "${page}?lang=en"
& $chrome --headless=new --hide-scrollbars --force-device-scale-factor=1 --window-size=1024,500 --virtual-time-budget=5000 "--screenshot=$PWD\feature-graphic-cs.png" "${page}?lang=cs"
```

The page loads the Manrope font from Google Fonts, so rendering needs a
network connection.
