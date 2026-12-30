![Couch Browser: web video on your TV, with the pop-ups left outside](docs/hero.svg)

Couch Browser is a web browser for Android TV and Google TV. It's for watching video on websites that were never made for a TV: you get a mouse pointer you steer with the remote, and it blocks the ads, pop-ups and surprise redirects that usually come with those pages.

If the video on the page stutters, press one button and it opens in a proper TV player instead.

> **Early version.** So far it has only run on a virtual Android 14 device with a TV-sized screen, not on a real TV. If something breaks on yours, please [open an issue](https://github.com/soccer272/Android-TV-browser-/issues) and say which TV you have.

## What you get

- A pointer that starts slow, so you can hit small links, and speeds up when you hold the key. You can turn it off and jump between links instead.
- Every request a page makes is checked against ad and tracker lists with about 207,000 domains and 17,000 extra rules. The lists update themselves.
- Pages can't open new windows. When one tries to send you to another site, you stay put and get a small notice with an "Open anyway" button.
- Invisible layers over the play button are removed, so your first click counts.
- The TV player keeps Dolby sound intact if the stream has it, goes up to 4K if your TV can decode it, and tells you what's really playing.
- Eight bookmarks on the start screen. Hold OK on one to change it.

![The start screen: an address bar, a few settings and eight bookmarks](docs/start-screen.png)

## Using the remote

![Arrows move the pointer, OK clicks, holding OK opens the menu, Back goes back, Play/Pause opens a found stream in the TV player](docs/remote.svg)

A game controller works too. The left stick moves the pointer, the right stick scrolls, A clicks, B goes back, Y or Start opens the menu, and X opens a found stream in the TV player.

If a site doesn't work right, open the menu and switch blocking off for that site only.

![The TV player showing Big Buck Bunny in 4K, with buttons for quality and sound](docs/player.jpg)

*The TV player with a 4K stream of [Big Buck Bunny](https://peach.blender.org/) (© Blender Foundation, CC BY 3.0).*

## How the blocking works

![Files are checked against ad lists, jumps are only allowed after a click on a visible link, and videos can be opened in the TV player](docs/how-it-works.svg)

The second row does most of the work against pop-ups. Shady pages wait for you to click anything at all and then send you somewhere else. Android only knows that you clicked. This app also checks what you clicked on.

We test it against [Peter Lowe's ad server list](https://pgl.yoyo.org/adservers/), which the app doesn't include. It blocks 3,163 of those 3,572 domains, and none of the 60 ordinary video, player and page addresses in our test set.

We also opened the [extreme test at Can You Block It](https://canyoublockit.com/extreme-test/), which loads real pop-up ad networks, and clicked around on it. No pop-up opened and the page never jumped away.

Some ads will still get through. If a site cuts them into the video itself, no blocker can tell them apart from the film.

## Installing it

There's no ready-made download yet, so for now you build it yourself. You need JDK 17 and the Android SDK (platform 36).

```
git clone https://github.com/soccer272/Android-TV-browser-.git
cd Android-TV-browser-
./gradlew assembleDebug
```

On Windows, use `gradlew.bat assembleDebug`. The app ends up in `app/build/outputs/apk/debug/app-debug.apk`.

To get it onto the TV with adb:

1. On the TV, open Settings > System > About and press OK on the build number seven times. Then turn on USB or wireless debugging under Developer options.
2. Run these with your TV's address:

```
adb connect 192.168.1.50:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

You can also use the Downloader app. Run `python -m http.server 8000` in the folder with the APK, then open `http://<your PC's address>:8000/app-debug.apk` in Downloader. Stop the server when you're done.

It needs Android 10 or newer and runs on any TV chip.

## Settings worth changing on the TV

Update **Android System WebView** in the Play Store first. It's the engine behind this browser, and an old one leaves you with weaker blocking and known security holes.

**Private DNS** adds a second layer that also covers your other apps. Look under Settings > Network & Internet > Private DNS and enter `dns.adguard-dns.com`. Some Google TV versions hide the setting, but adb can still reach it:

```
adb shell settings put global private_dns_mode hostname
adb shell settings put global private_dns_specifier dns.adguard-dns.com
```

To undo it, set `private_dns_mode` back to `opportunistic`.

For Dolby, set the TV's digital sound output to Auto or Passthrough. PCM decodes everything before it reaches your speakers.

## About the sound

Most web video is plain stereo. The player has two modes:

- **Surround** passes Dolby Digital, Dolby Digital Plus and Atmos through untouched, if the stream has them and your setup accepts them.
- **Stereo** always sends two clean channels, which is what you want if your soundbar or receiver does its own upmixing.

Upmixed stereo isn't Atmos, and the app won't tell you it is. There's no volume booster either: Android's `LoudnessEnhancer` and `DynamicsProcessing` don't work on Dolby that is passed through. They'd force it to be decoded, and you'd lose the surround.

The app was made with the AWOL Vision Aetherion Max in mind. We haven't confirmed yet how that projector handles Dolby from sideloaded apps.

## Privacy and security

- There's no account and no tracking, and your history isn't sent anywhere.
- The app itself only contacts `small.oisd.nl`, `easylist.to` and `cdn.jsdelivr.net`, to update the filter lists. Android's WebView also uses Google Safe Browsing to warn about dangerous sites.
- Requests from web pages to your router, cameras and other devices at home are blocked, and so are video streams that lead there. You can still open your own devices by typing their address. Two gaps remain. Android doesn't tell the app when a server redirects part of a page, so a redirect to a home address isn't caught. An attacker who changes a site's DNS address at just the right moment (DNS rebinding) could also get around it. A strong password on your router and cameras covers both.
- When a video moves to the TV player, login tokens only go to the server they came from, and cookies only to the site you're on.
- Nothing plays with sound until you press something on the page, unless a site embeds a player that's allowed to start by itself.
- Pages can't start downloads, use the camera or microphone, or ask for your location.
- "Clear browsing data" in the menu wipes cookies, stored site data and history.

Found a security problem? Please report it privately under the repo's Security tab if that option is there. Otherwise open an issue that says you found one, without the details.

## What it doesn't do

It doesn't get around copy protection, and Netflix, Prime Video and the like are better off in their own apps. It doesn't come with any streaming sites or content. What you open is up to you, so stick to things you're allowed to watch.

Ads sent over WebSocket connections aren't filtered, because Android gives apps no way to see them. They're outside the home network protection too.

## For developers

```
./gradlew testDebugUnitTest lintDebug
node tools/guard-test.mjs /path/to/chrome
```

One test measures the blocking against Peter Lowe's list and skips itself if you don't have the file. To run it, save the [plain list of hostnames](https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext) as `app/src/test/resources/independent-ad-domains.txt`.

The second command runs the page script in a real Chrome against fake pop-ups, invisible layers and hidden streams. It needs Node 22 or newer.

| Folder in `app/src/main` | What's in it |
| --- | --- |
| `java/tv/couchbrowser/filter` | Reads the lists and decides what gets blocked |
| `java/tv/couchbrowser/nav` | Tells a link you wanted from one you didn't |
| `java/tv/couchbrowser/sniff` | Finds video streams and picks the best one |
| `java/tv/couchbrowser/web` | WebView setup |
| `java/tv/couchbrowser/player` | The TV player, built on Media3 |
| `java/tv/couchbrowser/ui` | Menu, bookmarks and pointer |
| `assets/js/guard.js` | Runs in every page before the page's own scripts |

Why WebView and not Firefox's engine with uBlock Origin? uBlock would block more, but the app would grow from a few megabytes to around 80 or more, and handing videos to the TV player would get harder. The filter code doesn't depend on WebView, so this can change later.

## License

[GPL-3.0](LICENSE). You can use it, change it and share it. If you share a changed version, share its source under the same license. The filter lists are other people's work with their own licenses, listed in [THIRD_PARTY.md](THIRD_PARTY.md).
