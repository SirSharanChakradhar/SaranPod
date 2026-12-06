# SaranPod — an iOS 27 / Liquid Glass iPod home for the TrimUI Brick

A tiny Android launcher (one Activity, one canvas View, no libraries) for the Brick running GammaOS
(Android 14, 1024x768, 1 GB RAM, no touch). Looks like the "iPod in Liquid Glass" concepts:
a frosted glass menu over the album art, an Apple-Music style Now Playing, an iOS icon grid,
and a Control Centre made of glass widget tiles.

It does not play music itself: it shows and controls whatever is playing (Symfonium) through
Android's media sessions.

| Home | Lock screen |
|---|---|
| ![Home](screenshots/home.jpg) | ![Lock screen](screenshots/lock.jpg) |
| **Now Playing (Full screen)** | **Widgets** |
| ![Now Playing full screen](screenshots/now-playing-full.jpg) | ![Widgets](screenshots/widgets.jpg) |
| **Apps** | **Control Centre** |
| ![Apps](screenshots/apps.jpg) | ![Control Centre](screenshots/control-centre.jpg) |
| **Now Playing (Lyrics)** | **Now Playing (Classic)** |
| ![Now Playing lyrics](screenshots/now-playing-lyrics.jpg) | ![Now Playing classic](screenshots/now-playing-classic.jpg) |
| **Settings** | |
| ![Settings](screenshots/settings.jpg) | |

Pairs nicely with Symfonium's community "Apple Music style (iOS 27)" theme:

![Symfonium with the iOS 27 style](screenshots/symfonium-ios27-style.jpg)

## Screens

- **Hello / Lock**: "hello" in English, Telugu, Tamil, Hindi, French, Spanish on a cold start; lock screen
  (time, date, charging, mini player) after the screen has been off for 5 s. A unlocks.
- **Home**: glass menu, clock, iOS 27 dock (press down past the last menu item).
- **Widgets** (press LEFT on Home, like the iPhone Today view): iOS widget grid of 204 px squares:
  large music, medium weather (Open-Meteo, no key; set your city in `WX_PLACE/WX_LAT/WX_LON` in PodView.java), small analog clock, battery ring,
  calendar, moon phase, sleep timer, storage.
- **Now Playing**: four styles, picked in Settings: "Album widget" (art card with glass buttons),
  "Classic" (art left, controls right), "Full screen" (album widget edge to edge) or "Lyrics"
  (Apple Music big-screen look: art and controls left, time-synced lyrics scrolling on the right).
  Lyrics come from [LRCLIB](https://lrclib.net) (free, no key); songs without lyrics there say so.
- **Apps**: 5 or 4 per row (Settings), tinted glass tiles, Cuscon icons.
- **Settings** (SaranPod's own): Now Playing style, appearance, button hints (fade/always/off),
  hello, lock screen, apps per row, Android Settings.

Works with any player that publishes a media session (Symfonium, Gramophone, VLC...): it follows
whichever one is playing and prefers Symfonium when nothing is.

## Controls (TrimUI Brick buttons)

Each screen shows its main buttons as small chips at the top.

| Button | Home menu | Now Playing | Apps | Control Centre |
|---|---|---|---|---|
| D-pad | up/down move, right opens | moves the highlight between buttons (on the progress bar: left/right seek) | move in grid | move (on sliders up/down = value) |
| A | open | press the highlighted button | open app | toggle / open |
| B | — | back | back | back |
| X | Now Playing | shuffle | Now Playing | Now Playing |
| Y | Apps | love (favourite) | Apps | Apps |
| L1 / R1 | previous / next track | previous / next track | previous / next page | previous / next track |
| L2 / R2 | seek -10 s / +10 s | seek -10 s / +10 s | seek | seek |
| START | play / pause everywhere |||
| VOLUME +/- (hardware) | volume, Pod shows its own volume bar |||
| SELECT | open / close Control Centre everywhere |||
| HOME | back to the Pod menu |||

If A and B feel swapped, use GammaOS's own "ABXY" quick-settings tile (it swaps system-wide).
Every key press is logged: `adb logcat -s Pod`.

## Install

Download `SaranPOD.apk` from the Releases page and `adb install` it (or build it, below), then do the
one-time grants and make it the home screen. Made for the TrimUI Brick on GammaOS, but any Android 10+
device with a D-pad/gamepad and a 4:3 or wider landscape screen should work.

## Fonts

The look is designed around Apple's SF Pro. Apple's licence does not allow shipping it, so the release
uses the system font. To get the exact look, download SF Pro from developer.apple.com/fonts, put the
files listed in `app/assets/fonts/README.txt` there, and build.

## Build and install

    ./build.sh      # aapt2 + javac + d8, no Gradle. Needs JDK 17 + Android SDK (build-tools 34, platform 34);
                    # set ANDROID_BUILD, or JAVA_HOME and ANDROID_SDK, to where yours live
    adb install -r Pod.apk          # signs with a new pod.keystore on first build

One-time grants (done from adb on 2026-12-06):

    cmd notification allow_listener io.glasspod/io.glasspod.MediaListener   # see now playing
    appops set io.glasspod WRITE_SETTINGS allow                               # brightness
    pm grant io.glasspod android.permission.BLUETOOTH_CONNECT
    service call netpolicy 1 i32 <uid> i32 0   # GammaOS starts new apps with network REJECT_ALL; needed for weather
    magisk --sqlite "REPLACE INTO policies (uid,policy,until,logging,notification) VALUES(<uid>,2,0,0,0)"  # su for Wi-Fi/BT/lock

## Make it the home screen / undo

    cmd package set-home-activity io.glasspod/.MainActivity     # Pod
    cmd package set-home-activity com.leanbitlab.ltvL/.MainActivity   # back to LtvLauncher

## Why Java and not Rust

On Android every piece Pod needs (home intent, media sessions, package list, settings) is a Java API,
so a Rust app would still need a Java layer plus JNI and its own text rendering. Pod is already
lightweight: no AndroidX, no Compose, no libraries. The release APK is about 58 KB. If you add the SF Pro
fonts yourself it grows to about 8.5 MB, because the fonts are almost all of that size.
The glass is "baked" (blurred once into a 64 px bitmap and stretched), not a live shader.

## Credits

Developed by **Sharan Chakradhar** together with **Claude** (Anthropic's AI, Claude Opus 5.5),
which co-wrote the code, design and tooling.

Icons come from whatever icon pack you have installed (it reads Cuscon's appfilter if present);
weather from [Open-Meteo](https://open-meteo.com). Not affiliated with Apple; "iPod", "iOS" and
"SF Pro" are Apple trademarks used only to describe the style.

MIT licence, see `LICENSE`.
