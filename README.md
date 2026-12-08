# Link Generator

> Create launcher tiles for Android TV (Projectivy, etc.) that open any web page in your default browser, with custom name, icon and live preview.

Adds separate tiles to an Android TV launcher that open chosen web pages in the default browser.
Each tile gets its own name and icon (the site's favicon or an image from a URL you provide), with a live
preview before installing.

## Features

- One tile per page, each with its own name and icon in the launcher
- Icon from the site's favicon, or from any image URL you provide
- Banner (16:9) and square icon generated for launchers with different tile sizes
- Live preview while you type, before anything is installed
- Works entirely on the TV: no computer, account or hosting needed

## Install on your TV (3 steps)

1. Install the **Downloader** app (by AFTVnews) from the store and allow it to install apps
   from unknown sources when the system asks.
2. In Downloader, enter the code **4596159** (or the address
   `https://github.com/TomaszewskiLukasz/tv-link-tiles/releases/latest/download/LinkGenerator.apk`),
   download the file and tap **Install**.
   In Projectivy you can also enter the code under *Settings → Install 3rd party apps → Custom URL*.
3. Open **Link Generator**.

## Usage

1. Enter a page address. A preview of the tile appears next to the form (at the top on a phone).
2. Optional: a custom name, an image URL, and the name overlay on the banner.
3. Tap **Install** and confirm in the system dialog. The tile shows up in your launcher.
   The first time, the system asks you to allow Link Generator to install apps.

The same address with a new name or image updates the existing tile.

## Requirements

- Android TV / Google TV with Android 7.0 (API 24) or newer.
- A web browser installed on the TV (tiles open links in the default browser).

## New app version

Uninstall the old Link Generator and install the new one the same way as above (steps 1–3).
Tiles you already created stay, because they are separate apps.

## How it works

Launchers list apps, not shortcuts, so each tile is a tiny separate app. Link Generator takes its own APK
as a template, changes the package name and label, replaces the banner and icon, stores the URL in the
app's assets, signs the result on the device and hands it to the system installer. Opening a tile just
launches the URL in the browser.

## Build from source

Open the project in Android Studio (Gradle 8.2, JDK 17) and run *Build → Build APK*,
or from the command line: `gradle assembleDebug`.

## Limitations

- Each tile installation needs one confirmation in the system dialog; silent installs are not possible without root.
- Tiles are signed with a key generated on your device, so they are independent of this app's signature.
- Favicons and page titles are fetched over the network (favicons through Google's favicon service).

## License

MIT, see [LICENSE](LICENSE).
