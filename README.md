# SaranPod — an iOS 27 / Liquid Glass iPod home for the TrimUI Brick

A tiny Android launcher (one Activity, one canvas View, no libraries) for the Brick running GammaOS
(Android 14, 1024x768, 1 GB RAM, no touch). Looks like the "iPod in Liquid Glass" concepts:
a frosted glass menu over the album art, an Apple-Music style Now Playing, an iOS icon grid,
and a Control Centre made of glass widget tiles.

It does not play music itself: it shows and controls whatever is playing (Symfonium) through
Android's media sessions.

## Screenshots

### v2: iOS 27 redesign (8 Dec 2026)

![Now Playing, iOS 27 style](screenshots/v2/now-playing-ios27.jpg)

| Home | Lock screen |
|---|---|
| ![Home](screenshots/v2/home.jpg) | ![Lock screen](screenshots/v2/lock.jpg) |
| **Music library** | **Album / playlist page** |
| ![Music library](screenshots/v2/library.jpg) | ![Playlist page](screenshots/v2/library-playlist.jpg) |
| **Now Playing (Full screen)** | **Now Playing (Classic)** |
| ![Now Playing full screen](screenshots/v2/now-playing-full.jpg) | ![Now Playing classic](screenshots/v2/now-playing-classic.jpg) |
| **Now Playing (Lyrics)** | **Now Playing (Album widget)** |
| ![Now Playing lyrics](screenshots/v2/now-playing-lyrics.jpg) | ![Now Playing album widget](screenshots/v2/now-playing-album.jpg) |
| **Apps** | **Control Centre** |
| ![Apps](screenshots/v2/apps.jpg) | ![Control Centre](screenshots/v2/control-centre.jpg) |
| **Widgets** | |
| ![Widgets](screenshots/v2/widgets.jpg) | |
| **Settings: a choice list** | **Settings: an on/off switch** |
| ![Settings choices](screenshots/v2/settings.jpg) | ![Settings switch](screenshots/v2/settings-switch.jpg) |
| **Home (Light appearance)** | **Apps (Light appearance)** |
| ![Home in light appearance](screenshots/v2/home-light.jpg) | ![Apps in light appearance](screenshots/v2/apps-light.jpg) |

### v1: first design (7 Dec 2026)

The original look, before the iOS 27 redesign.

| Home | Lock screen |
|---|---|
| ![v1 Home](screenshots/v1/home.jpg) | ![v1 Lock screen](screenshots/v1/lock.jpg) |
| **Now Playing (Full screen)** | **Now Playing (Classic)** |
| ![v1 Now Playing full screen](screenshots/v1/now-playing-full.jpg) | ![v1 Now Playing classic](screenshots/v1/now-playing-classic.jpg) |
| **Now Playing (Lyrics)** | **Apps** |
| ![v1 Now Playing lyrics](screenshots/v1/now-playing-lyrics.jpg) | ![v1 Apps](screenshots/v1/apps.jpg) |
| **Control Centre** | **Widgets** |
| ![v1 Control Centre](screenshots/v1/control-centre.jpg) | ![v1 Widgets](screenshots/v1/widgets.jpg) |
| **Settings** | |
| ![v1 Settings](screenshots/v1/settings.jpg) | |

Pairs nicely with Symfonium's community "Apple Music style (iOS 27)" theme:

![Symfonium with the iOS 27 style](screenshots/symfonium-ios27-style.jpg)

## Screens

- **Home** (iOS 27 + iPhone Duo): menu widget with battery and calendar widgets on the left, an
  extra-large Music widget (cover, song, quality, progress, controls, output) in the middle, and the
  time, Dock and battery in a rail down the right edge like the unfolded iPhone Duo. ▼ from the last
  menu row enters the Dock, ▲▼ move in it, ◀ goes back.
- **Apps** (iOS 27): icon grid with small shadowed labels, page dots in a glass capsule, and a floating
  capsule mini player with back / play / forward.
- **Control Centre** (iOS 27): round glass toggles, a square media module (cover, song, progress,
  controls, output), Sleep Timer and Wi-Fi as wide controls, full-capsule brightness and volume sliders,
  a Batteries-style ring, and storage.
- **Music library** (iOS 27): Apple Music red for icons, back links and the Play / Shuffle buttons;
  album and playlist pages in the iPad layout (big cover and title on the left, songs on the right);
  a floating capsule mini player under the list.
- **Widgets** (iOS 27): the chosen widget lifts with a soft shadow; Weather sits on its sky colour (blue by
  day, navy at night, grey for cloud and rain); Batteries ring with a little Brick; Calendar, Clock,
  Moon, Sleep Timer, Storage and a full-bleed Music widget.
- **Settings** (iOS 27, iPad style): sidebar with a name card and coloured icons; the right pane shows
  the selected setting with its choices as a checkmark list or an iOS switch. ▲▼ choose, ◀▶ or A change.
- **Hello / Lock**: "hello" in English, Telugu, Tamil, Hindi, French, Spanish on a cold start; lock screen
  (iOS 27 style: Liquid Glass clock, full album art without cropping, glass media player) after the
  screen has been off for 5 s. A unlocks.
- **Home**: glass menu, clock, iOS 27 dock (press down past the last menu item). When nothing is
  playing, the big clock and date (and the lock screen's clock, date, battery and icons) are drawn as
  Liquid Glass: the wallpaper seen through frosted letters with a bright rim and soft shadow.
- **Wallpapers**: four built-in gradients (Pastel, Midnight, Sunset, Aqua), plus any picture you copy to
  `Pictures/SaranPod` on the SD card. Pick one in Settings → Wallpaper.
- **Widgets** (press LEFT on Home, like the iPhone Today view): iOS widget grid of 204 px squares:
  large music, medium weather (Open-Meteo, no key; set your city in `WX_PLACE/WX_LAT/WX_LON` in PodView.java), small analog clock, battery ring,
  calendar, moon phase, sleep timer, storage.
- **Now Playing**: four styles, picked in Settings: "Album widget" (art card with glass buttons),
  "Classic" (art left, controls right), "Full screen" (album widget edge to edge) or "Lyrics"
  (Apple Music big-screen look: art and controls left, time-synced lyrics scrolling on the right).
  Lyrics come from [LRCLIB](https://lrclib.net) (free, no key); songs without lyrics there say so.
  Every style shows an Apple-Music-style quality badge ("Lossless 24-bit · 44.1 kHz", "Hi-Res Lossless",
  "AAC 256 kbps"...). For Symfonium it reads Symfonium's own song database (root), so streamed songs work
  too; for other players it finds the file in MediaStore and reads its format.
  Each style also shows where the sound is going: the Bluetooth device by name, 3.5 mm headphones, a USB
  DAC, HDMI or the speaker (it updates the moment you plug in or connect).
- **Apps**: 5 or 4 per row (Settings), tinted glass tiles, icons from any installed icon pack.
- **Music library**: the Music menu item opens big iPod-style lists (Playlists, Artists, Albums,
  Favourite Songs, Recently Played/Added, Genres, Shuffle All). It browses Symfonium through its
  media browser service (the one Android Auto uses) and asks Symfonium to play in the background.
  Picking a song inside an album or playlist plays the whole list from that song. ▲▼ choose,
  A / ▶ open, B / ◀ back, L1/R1 page. "Open Symfonium" is the last row.
  Album covers come from the same Navidrome/Subsonic server Symfonium uses (cover ids and the login
  are read from Symfonium's database with root; the login stays in memory). Albums and playlists open
  as iOS 27-style pages: cover beside the title, big Play and Shuffle buttons (◀ ▶ between them).
  Favourite Songs keeps playing through the list (SaranPod keeps that queue itself).
- **iOS 27 touches**: Glass setting (Clear → Tinted, like iOS 27's Liquid Glass slider), compact
  lock clock option, calmer glass highlights, battery percentage inside the battery icon.
- **Slide switch** (next to the power button): slide to lock (screen off), slide back to wake and
  unlock. TrimUI's `trimui_inputd` reports it as SW_TABLET_MODE on its virtual controller; SaranPod
  reads it with root and keeps the CPU awake for up to an hour while locked so it can still wake.
- **Settings** (SaranPod's own): Now Playing style, appearance, wallpaper, icon pack (any ADW/Nova-style
  pack, or the apps' own icons), button hints (fade/always/off), hello, lock screen, apps per row,
  Android Settings.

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
    pm grant io.glasspod android.permission.READ_MEDIA_IMAGES   # wallpapers from Pictures/SaranPod
    pm grant io.glasspod android.permission.READ_MEDIA_AUDIO    # quality badge for non-Symfonium players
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

Icons come from whichever icon pack you pick (Cuscon by default if it is installed);
weather from [Open-Meteo](https://open-meteo.com). Not affiliated with Apple; "iPod", "iOS" and
"SF Pro" are Apple trademarks used only to describe the style.

MIT licence, see `LICENSE`.
