# Pace Player

An unofficial Android TV app for watching [One Pace](https://onepace.net), built for the TV remote.

Using onepace.net in a TV browser with a remote is slow and fiddly. Pace Player gives you a fast, couch-friendly app instead: browse every arc, pick an episode, and it plays in a native full-screen player. It also runs on Android phones and tablets.

> **Not affiliated with the One Pace team.** This is a fan-made client. All content, titles, descriptions and artwork come from onepace.net and its video hosts. Please support the project through its [official channels](https://onepace.carrd.co/).

## Features

- **Made for the remote:** every screen works with the D-pad, OK and Back.
- **Home screen:** a "Continue Watching" row and all arcs, with a large backdrop and a description that follow your selection.
- **Arc screen:** a Start/Continue button and the full episode list with thumbnails, durations, descriptions and progress bars.
- **Player:** Left/Right skips 10 s, OK pauses, and Back hides the controls and then exits. It remembers where you stopped and counts down to the next episode, continuing into the next arc.
- **All 17 site languages:** Español (Latinoamérica), Português (Brasil), Français, Deutsch, Italiano, Polski, Čeština, Suomi, Türkçe, Ελληνικά, Русский, עברית, العربية, 日本語, 简体中文 and 繁體中文, plus English. Titles and descriptions are translated, and each episode plays in your language when it exists there. Otherwise it falls back to English.
- **Versions:** Subtitles, Dub, Dub + closed captions, or Dub + dubtitles, at 1080p, 720p or 480p.
- **Skip opening:** in arcs that still have the opening (like Water 7), press ▲ or the *Skip opening* button during the first minutes to jump ahead (90 s by default, adjustable in Settings). After you use it once in an arc, later episodes of that arc skip it automatically, and ◀ takes you back. You can switch this to button-only or off in Settings.
- **Offline downloads:** hold OK on an episode and choose *Download for offline*, or *Download this and the rest of the arc*. Downloads keep going with the app closed (progress is in the notifications), show up in a *Downloaded* row on the home screen, and play without internet. Download quality is set separately in Settings (720p by default, about 0.25 GB per episode).
- **Sync with Google:** Settings → *Sync with Google* signs in with a code at google.com/device (works the same on TV and phone). Watched episodes and resume points are kept in a small file in the app's hidden folder of your own Google Drive, and merged across devices (newest wins per episode). Needs the `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` secrets from a Google Cloud OAuth client of type *TVs and Limited Input devices*, with the Google Drive API enabled.
- **Episode options:** hold OK on an episode to mark it watched or unwatched, mark everything up to it as watched, or play it from the start.
- **Always current:** new releases on onepace.net appear without an app update. Press Refresh to check right away.

## Install

1. Download `PacePlayer.apk` from the [Releases](../../releases) page.
2. To get it onto an Android TV / Google TV, use the **Downloader** app (enter the APK's download link), a USB stick with a file manager, or **Send Files to TV**. Allow that app to install unknown apps when asked.
3. Or use adb: `adb connect <tv-ip>` and then `adb install PacePlayer.apk`.

Updating: install the new APK over the old one. Your watch progress is kept.

## How it works

The site has no public API and sits behind Cloudflare, so the app uses a small invisible WebView:

1. **Catalog:** it loads `https://onepace.net/<lang>/watch` and runs [`extract.js`](app/src/main/assets/extract.js) on the page to read arcs, episodes and their download links. The English page is always loaded as the complete base. When another language is selected, that language's page is merged on top for translated text and extra versions. The result is cached on the device, so later launches are instant.
2. **Playback:** when you pick an episode, the app opens the site's own `/go/<episode>?lang=..&type=..&res=..` link. It waits for the redirect to Pixeldrain and plays the direct file (`/api/file/<id>`) with Media3 ExoPlayer. Resolved links are cached and looked up again if they stop working.

Images load with Coil and share the WebView's cookies and user agent.

### If the site changes

The episode list depends on onepace.net's page layout. If the app suddenly can't load the list after a site update, the fix is almost always in `extract.js`. It is plain JavaScript you can test in any browser's console on the watch page.

## Building

You need JDK 17+ and the Android SDK (or just Android Studio).

```bash
./gradlew assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

In Android Studio, open the folder, let it sync, and choose **Build > Build APK(s)**.

Every push builds the APK through GitHub Actions; it's in the run's artifacts. Pushing a tag like `v1.2` also creates a GitHub Release with the APK attached.

Releases are signed with a key stored in the repository secrets `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD`. That way every release installs over the previous one. Forks without these secrets still build, but with a throwaway key.

### Project layout

| File | What it does |
|---|---|
| `assets/extract.js` | Reads arcs/episodes/links from the watch page |
| `WebHelper.kt` | Hidden WebView: runs the extractor, follows `/go/` links to Pixeldrain |
| `Models.kt` | Data classes, parsing, merging English with a translation, languages and versions |
| `Store.kt` | Settings, watch progress, cached catalog and links (SharedPreferences) |
| `App.kt` | Image loader setup, picks the best link for the user's settings |
| `MainActivity.kt` | Home screen |
| `ArcActivity.kt` | Arc details and episode list |
| `PlayerActivity.kt` | Player, resume, auto-next, remote controls |
| `Ui.kt` | Adapters, settings dialogs, focus animation |

## Contributing

Issues and pull requests are welcome. Please test with a D-pad (an Android TV emulator works) since that's the main way the app is used.

## License

[MIT](LICENSE)
