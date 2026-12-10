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
30, 80 and 4,000 characters. Every claim matches the README and the measured
results in [QA](../docs/QA.md).

`screenshots/en` holds five English phone screenshots from a debug build of
the Preview 133 source on a Huawei YAL-L21: the floating microphone over Gboard on the
app's own placement screen, the dashboard, both model catalogs and
Appearance. They show only Selia Speak screens and no personal data. The
script below removes the status bar and widens each image with its own edge
columns, so it stays within Play's 2:1 limit without cutting app content.

```powershell
pwsh -NoProfile -File scripts/crop-store-screenshot.ps1 -Source raw.png -Destination store/screenshots/en/1-microphone.png
```

`screenshots/cs` holds the same five screens in Czech, taken on an Android 16
emulator with a fresh install (one speech model, routing off) and the app
language set to Czech. Crop those with `-Top 130`.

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
