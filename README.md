# Look Up for Android

A Mac-style "Look Up" for Android: select any word in any app and get English meanings, Hindi explanations, examples and pronunciation in a small floating glass popup.

## Download

**[⬇ Download LookUp.apk](https://github.com/manozjinagal/lookup-android/releases/latest/download/LookUp.apk)** (stable: everything merged so far)

**[⬇ Preview APK](https://github.com/manozjinagal/lookup-android/releases/download/preview/LookUp-preview.apk)** (newest changes from the `latest` branch, before they reach stable)

Open the file on your phone and allow installing from this source when Android asks.

## Branches

- `latest`: all new work goes here first. Every push rebuilds the Preview APK.
- `main`: the stable version. Merging `latest` into `main` publishes a new stable APK. All builds are listed under [Releases](https://github.com/manozjinagal/lookup-android/releases).

## How to use

1. In any app, long-press a word to select it.
2. In the menu that appears, tap ⋮ (more), then **Look Up**.
3. A small glass popup opens with the meaning in English and Hindi, examples, and pronunciation. Scroll inside it; tap outside to close.

**Apps without Look Up in the menu** (many news apps): there's a separate build, [LookUp-tap.apk](https://github.com/manozjinagal/lookup-android/releases/latest/download/LookUp-tap.apk) (preview: [LookUp-tap-preview.apk](https://github.com/manozjinagal/lookup-android/releases/download/preview/LookUp-tap-preview.apk)). Once it's turned on, selecting a word in any app shows a small Look Up button next to it for a few seconds; nothing stays on screen otherwise. It needs an accessibility service, and Google Play Protect blocks sideloaded apps that have one on many phones ("App blocked to protect your device"), so the regular APK leaves it out. If Android calls it a restricted setting, go to App info → ⋮ → Allow restricted settings first.

Other ways in: share text to Look Up, or add the Look Up tile to Quick Settings, copy a word and tap the tile. Hindi words work too and show English meanings.

Needs internet. English definitions come from dictionaryapi.dev, and Hindi from Google Translate's free web endpoint, which isn't an official service and could stop working.
