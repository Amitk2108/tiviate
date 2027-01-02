<div align="center">

# TVphile

*Formerly Tiviate: same app, same code, same developer, new name (since 1.6.0).*

**A fast, modern live-TV player for Android TV, Fire TV, phones and tablets — for your own IPTV subscription.**

Free and open-source IPTV player · a TiviMate alternative where every feature is free

TV, phone and tablet · remote and touch · M3U links · Xtream Codes · Stalker portals · full TV guide · 41 languages · every feature free

[![GitHub stars](https://img.shields.io/github/stars/Amitk2108/tiviate?style=flat&logo=github&label=stars&color=yellow)](https://github.com/Amitk2108/tiviate/stargazers)
[![Downloads](https://img.shields.io/github/downloads/Amitk2108/tiviate/total?label=downloads&color=brightgreen)](https://github.com/Amitk2108/tiviate/releases)
[![Latest release](https://img.shields.io/github/v/release/Amitk2108/tiviate?label=latest&color=blue)](https://github.com/Amitk2108/tiviate/releases/latest)
[![Forks](https://img.shields.io/github/forks/Amitk2108/tiviate?style=flat&label=forks)](https://github.com/Amitk2108/tiviate/network/members)
[![Licence: GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-blue.svg)](LICENSE)
![Platform: Android TV · Fire TV · Phone · Tablet](https://img.shields.io/badge/platform-Android%20TV%20%C2%B7%20Fire%20TV%20%C2%B7%20Phone%20%C2%B7%20Tablet-3ddc84.svg)
![Min Android 7.0](https://img.shields.io/badge/Android-7.0%2B-informational.svg)
[![Made by Amit Kumar](https://img.shields.io/badge/made%20by-Amit%20Kumar-ff69b4.svg)](https://github.com/Amitk2108)
[![Follow @Amitk2108 on GitHub](https://img.shields.io/github/followers/Amitk2108?label=follow%20%40Amitk2108&style=social)](https://github.com/Amitk2108)

Used on thousands of TVs and phones. If TVphile is useful to you, **[give it a ⭐ on GitHub](https://github.com/Amitk2108/tiviate)**: it helps
others find it.

[![Watch TVphile in 60 seconds](docs/video/tiviate-launch.jpg)](https://amitk2108.github.io/tiviate/video/tiviate-launch.mp4)

**▶ [Watch TVphile in 60 seconds](https://amitk2108.github.io/tiviate/video/tiviate-launch.mp4)**

[Website](https://amitcoder.com/tvphile) · [Google Play](https://play.google.com/store/apps/details?id=com.amitdevstudio.couchwave) · [Download](#-download) · [Move to Google Play](#move-from-the-github-version-to-tvphile-on-google-play) · [Features](#-features) · [Screenshots](#-screenshots) · [Remote control](#-remote-control) · [Build](#-building-from-source) · [Community](#-community) · [Support](#-support-tvphile) · [Hire the developer](#-need-a-website-or-an-app) · [Contributing](CONTRIBUTING.md) · [Legal](#%EF%B8%8F-legal)

</div>

> [!NOTE]
> **Tiviate is now TVphile.** The old name was very close to another IPTV app's name, so to avoid confusion and a
> trademark problem before one could start, it is TVphile everywhere: here, on the [website](https://amitcoder.com/tvphile)
> and on [Google Play](https://play.google.com/store/apps/details?id=com.amitdevstudio.couchwave). Nothing else changed,
> and the GitHub version keeps updating itself. **On a device with Google Play?** Settings → *Move to TVphile on Google
> Play* moves everything to the Play version in one step ([guide with pictures](https://amitcoder.com/tvphile#move)).

> [!IMPORTANT]
> **TVphile is a player only.** It does not provide, sell, host or store any channels, playlists, streams or
> subscriptions, and it never did. You add the subscription you already have from your own provider.
> Everything you watch — channels, guide data and logos — comes straight from that provider to your TV.
> See [Legal](#%EF%B8%8F-legal).

---

## 📸 Screenshots

All screenshots were taken on an Android TV emulator with TVphile's **test playlist**: made-up channels
("Aurora News", "Beacon Sports"…), the project's own test video and a generated guide. No real broadcaster
content is shown. Movies & Series shows the Blender Foundation's open films (CC-BY) with drawn posters, and
Sports a made-up scoreboard. The Ask TVphile screenshot shows a real answer from Claude about TVphile's own settings.

<table>
  <tr>
    <td align="center" colspan="2"><img src="docs/screenshots/21-ask-tiviate.png" alt="Ask TVphile, the AI assistant"><br><sub><b>Ask TVphile</b> (new) — "make the subtitles bigger": done, with Undo and the setting one press away (here with Claude and your own key)</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/18-sports.png" alt="Sports with scores"><br><sub><b>Sports</b> (new) — live scores, your teams first, the channels that show each game</sub></td>
    <td align="center"><img src="docs/screenshots/20-settings-sports.png" alt="Settings, Sports"><br><sub><b>Settings → Sports</b> (new) — scores on or off, your leagues and teams</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/13-movies-series.png" alt="Movies & Series"><br><sub><b>Movies &amp; Series</b> — the highlighted title, Continue watching</sub></td>
    <td align="center"><img src="docs/screenshots/15-film-page.png" alt="A film's page"><br><sub><b>Film page</b> — ratings, cast, Resume, Trailer, My list</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/16-series-page.png" alt="A series' page"><br><sub><b>Series page</b> — seasons and episodes with pictures</sub></td>
    <td align="center"><img src="docs/screenshots/17-library-groups.png" alt="Manage groups"><br><sub><b>Manage groups</b> (new) — hide the films and series groups you don't want</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="docs/screenshots/19-app-icon.png" width="50%" alt="App icon"><br><sub><b>App icon</b> (new) — eight to choose from</sub></td>
  </tr>
</table>

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/02-tv-guide.png" alt="TV guide with live preview"><br><sub><b>TV guide</b> — live preview, minutes left, playing channel marked in green</sub></td>
    <td align="center"><img src="docs/screenshots/06-player-options.png" alt="Player options"><br><sub><b>Player options</b> (OK) — current value under every tile</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/03-groups.png" alt="Groups"><br><sub><b>Groups</b> (Left) — icons and channel counts</sub></td>
    <td align="center"><img src="docs/screenshots/05-fullscreen-info.png" alt="Info bar"><br><sub><b>Info bar</b> — now/next, progress, stream badges</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/07-channel-list.png" alt="Channel list"><br><sub><b>Channel list</b> with what's on now</sub></td>
    <td align="center"><img src="docs/screenshots/04-menu.png" alt="Side menu"><br><sub><b>Side menu</b> (Left again) — Search, TV, Settings</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/09-settings-playlists.png" alt="Playlists"><br><sub><b>Playlists</b> — account status, expiry, connections</sub></td>
    <td align="center"><img src="docs/screenshots/10-settings-appearance.png" alt="Appearance settings"><br><sub><b>Appearance</b> — colours, fonts, clock, screens</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/11-settings-playback.png" alt="Playback settings"><br><sub><b>Playback</b> — buffer, decoders, subtitles, surround</sub></td>
    <td align="center"><img src="docs/screenshots/12-about.png" alt="About"><br><sub><b>About</b> — who made it, licence and legal notice</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/01-welcome.png" alt="Welcome"><br><sub><b>First start</b> — add your playlist</sub></td>
    <td align="center"><img src="docs/screenshots/08-settings-general.png" alt="General settings"><br><sub><b>General settings</b></sub></td>
  </tr>
</table>

---

### 📱 On phones and tablets

<table>
  <tr>
    <td align="center"><img src="docs/img/phone-home.webp" width="200" alt="Phone: video on top, groups and channel list"><br><sub><b>Phone</b> — video, groups, channels</sub></td>
    <td align="center"><img src="docs/img/phone-guide.webp" width="200" alt="Phone TV guide"><br><sub><b>Touch TV guide</b></sub></td>
    <td align="center"><img src="docs/img/phone-programme.webp" width="200" alt="Programme details with Watch"><br><sub><b>Tap a programme</b> → Watch</sub></td>
    <td align="center"><img src="docs/img/phone-settings.webp" width="200" alt="Phone settings"><br><sub><b>Settings</b> on a phone</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="docs/img/phone-library.webp" width="200" alt="Movies & Series on a phone"><br><sub><b>Movies &amp; Series</b> on a phone (new)</sub></td>
    <td align="center" colspan="2"><img src="docs/img/phone-sports.webp" width="200" alt="Sports on a phone"><br><sub><b>Sports</b> with scores, at the top of Search (new)</sub></td>
  </tr>
  <tr>
    <td align="center" colspan="2"><img src="docs/img/tablet-home.webp" width="300" alt="Tablet held upright"><br><sub><b>Tablet</b> — what's next beside each channel</sub></td>
    <td align="center" colspan="2"><img src="docs/img/phone-options.webp" width="420" alt="Fullscreen with every player option"><br><sub><b>Fullscreen</b> — every player option, as on TV</sub></td>
  </tr>
</table>

---

## 📥 Download

**Android TV, Google TV, phones and tablets with Google Play:** get **[TVphile on Google Play](https://play.google.com/store/apps/details?id=com.amitdevstudio.couchwave)**,
which updates by itself. Already using the GitHub version there? *Settings → Move to TVphile on Google Play* moves
everything in one step ([guide with pictures](https://amitcoder.com/tvphile#move)).

**Fire TV and boxes without Google Play:** get the latest signed APK from the **[Releases page](https://github.com/Amitk2108/tiviate/releases)**
(`TVphile-<version>.apk`; `Tiviate.apk` is the same file, kept for old links). One APK runs on Fire TV (Fire OS 7 and 8), Android TV / Google TV boxes and
TVs, and Android phones and tablets. Each gets its own layout: the TV app with the remote, and touch layouts on
phones and tablets that change when you turn the device.

### Move from the GitHub version to TVphile on Google Play

On a device with Google Play, [TVphile on Google Play](https://play.google.com/store/apps/details?id=com.amitdevstudio.couchwave)
updates by itself. Moving takes a minute and keeps **everything**: playlists and logins, favourites, your own groups,
hidden, renamed and reordered channels, guide links, film and series progress, every setting (also your AI key, sync
setup and Trakt/Simkl sign-ins), audio and subtitle choices per channel and the app icon. Channels and the TV guide load
again from your provider; recordings stay on the device. Fire TV has no Google Play: keep the GitHub version there, it
keeps updating itself.

**Before you start:** the GitHub version must be 1.6.0 or newer (*Settings → About → Check for updates*), and so must
TVphile on Google Play (if Play still has an older one, the move page asks you to update it first, so nothing is left
behind).

1. In the GitHub version, open **Settings** and press **Move to TVphile on Google Play** at the top.
2. Press **1. Install TVphile from Google Play**, install it, and come back: step 1 now says *Installed*.
3. Press **2. Move my data to TVphile**. TVphile from Google Play opens and asks *Restore this backup?*: press **Restore**.
4. Check that everything is there, then press **3. Uninstall this copy** in the GitHub version and press **Uninstall** on
   its app page (both apps are called TVphile, so use this button to remove the right one).

<table>
  <tr>
    <td align="center"><img src="docs/move/1-settings.png" width="180" alt="Settings: Move to TVphile on Google Play at the top"><br><sub><b>1</b> · Settings</sub></td>
    <td align="center"><img src="docs/move/2-install.png" width="180" alt="Install TVphile from Google Play"><br><sub><b>2</b> · Install</sub></td>
    <td align="center"><img src="docs/move/3-move.png" width="180" alt="Installed: Move my data to TVphile"><br><sub><b>3</b> · Move my data</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/move/4-restore.png" width="180" alt="TVphile from Google Play asks: Restore this backup?"><br><sub><b>4</b> · Restore</sub></td>
    <td align="center"><img src="docs/move/5-done.png" width="180" alt="Everything is in TVphile from Google Play"><br><sub><b>5</b> · Done</sub></td>
    <td align="center"><img src="docs/move/6-uninstall.png" width="180" alt="Uninstall the GitHub copy from its app page"><br><sub><b>6</b> · Uninstall the old copy</sub></td>
  </tr>
</table>

On a TV the steps are the same with the remote (Settings is in the left menu). Another way: *Settings → Other → Back up
now* in the GitHub version, then *Restore a backup* in TVphile from Google Play. The same guide is on the
[website](https://amitcoder.com/tvphile#move).

### Install on a Fire TV or Android TV

**With the Downloader app (no computer):**
1. On the TV: *Settings → My Fire TV → Developer options* → turn on **Apps from unknown sources** (for
   Downloader). If Developer options is missing: *Settings → My Fire TV → About* → press OK on the device
   name 7 times.
2. Install **Downloader** from the Amazon Appstore, open it and enter the code **`5556077`** (or the address
   **`amitk2108.github.io/tiviate/apk`**). Both always download the newest TVphile.
3. Install, then open **TVphile** from your apps.

**With a computer (adb):**
1. On the TV, also turn on **ADB debugging**, and note the IP address (*Settings → My Fire TV → About → Network*).
2. On the computer:
   ```bash
   adb connect <TV-IP>:5555
   adb install -r Tiviate.apk
   ```
   Accept the "Allow USB debugging?" prompt on the TV the first time.

### First start

Pick how your provider gave you the playlist — **M3U link**, **Xtream Codes** (server, username,
password) or a **local `.m3u` file** — and TVphile loads the channels, groups and TV guide by itself.
Your login is saved on the TV only and can be edited or removed in *Settings → Playlists*.

Typing with the remote is slow: **Easier with your phone** on the same screen shows a QR code. Scan it with your
phone (same Wi-Fi), and send the login, a link or an M3U file from the phone; the playlist then loads on the TV.

Already set up on another TV or phone? **Restore with a sync code** on the first screen brings its playlists,
favorites, channel names and numbers and settings (see [Sync with a code](#-sync-with-a-code)).

No playlist yet? **Try free demo channels** on the same screen adds a *Demo* playlist of the Blender Foundation's open
films (CC BY), so you can see TVphile play first. Delete it like any other playlist.

---

## ✨ Features

Every feature is free. There is no premium version, no account, no activation and no ads.

### 🆕 Watch more
- **Catch-up**: programmes that already aired play from the provider's archive (↺ in the TV guide, a clock after the
  channel's name in the channel list); Huawei/ZTE
  `playseek` links, and an option to try catch-up on channels whose playlist doesn't announce it
- **Sports**: the games on now and later today from your TV guide, one OK from playing (or a reminder); turn on
  **scores and fixtures** (Settings → Sports, off by default) for live scores, yesterday to tomorrow, in the leagues
  you pick, with the channels that show each game (*SHOWING IT* / *MAYBE*), and follow your teams; football down to
  the lower divisions, cups and international tournaments, rugby, golf, NASCAR and more; **game details** (line-ups,
  goals and cards, form, the league table), **spoiler-free scores**, **best quality first** and a **preview** of a game
  while you choose (each off until you turn it on); your provider's **event channels** (LIVE EVENTS, PPV) named after
  their game, and **Live events only**; don't watch sports? **Show Sports** off takes it out of the menus
- **More in Sports** (most of it with scores on): **standings** for each league and a **My teams page** (record, place, the next
  two weeks), **team logos**, **live stats** in game details, and WNBA, CFL and PWHL; *Choose a channel* **remembers
  your pick** for the game or the team, and each channel says **why** it's suggested (your TV guide, its name, the team's
  own channel or a broadcaster ESPN lists); **Countries first** and **Look for games in** another playlist (Settings →
  Sports); **This game** in the player's options lists the other channels showing it; **Live now** in multi-view; a
  game's reminder offers **Watch game**; **Record this game** (hold OK on a game) and **Record my teams' games** (off by
  default)
- **Ask TVphile**: an AI assistant with your own key — see [Ask TVphile](#-ask-tvphile-ai-assistant) below
- **Radar**: what started in the last half hour and what starts in the next two, across your channels, by kind
  (sports, movies, series, news, kids, documentaries), from your own TV guide
- **Movies & Series** for Xtream accounts and M3U links from Xtream panels: a large picture of the highlighted
  title, rows (Continue watching, Recently added, My list, Favorites, one per group), search, sorting and genres;
  pages with backdrop, trailer, cast, seasons and episodes with pictures; resume where you stopped, **Continue
  watching offers the next episode** (hold OK to remove a card), the next episode plays by itself (with *Still
  watching?* after three in a row), skip intro (or **Skip intro, Skip recap and Next episode at the credits** from
  IntroDB, off by default), "New episodes" badges, **Notify me** on a series for a notification when a new episode comes,
  **hide the groups you don't want** or **put them in your own order**, and the
  sound and subtitles you chose are kept per title; **download** films and episodes, and a **Speed** button (0.5×–2×, with 1.1×, 1.15× and 1.2×; also for archive programmes)
  (both off until you turn them on)
- **Play from another playlist**: a channel that can't play plays from the same channel in your other playlists
- **Optional extras with your own free keys** ([how to get them](docs/API_KEYS.md)): IMDb and Rotten Tomatoes
  ratings, cast pages, **Top 10 today**, **Because you watched…** and subtitles from the internet
- **Trakt and Simkl** (nothing is sent until you connect your account with a code): films and episodes you play are
  marked watched there, your watchlist is a row in Movies & Series, and what you watched elsewhere shows as watched.
  TVphile uses Trakt but is not endorsed or certified by Trakt.
- **Recording**: the channel you watch, or programmes from the TV guide, to the device or a **USB drive**, starting
  early and ending late by the minutes you choose; or to a **network folder** (SMB: a NAS, a router's drive or a
  computer), where each recording is copied when it ends and plays from there
- **Rewind live TV** on any channel (off by default): TVphile keeps the last 15 minutes to 2 hours on the device
- **Profiles** (off by default): each person's own favourites, recent channels, Continue watching, My list and teams,
  and a **kids profile** that shows only the groups you choose and needs the PIN to leave
- **Multi-view**: up to **four channels** at once, as four equal pictures or **one big and three small** (*Make main
  picture* swaps them); the selected one has the sound; never more streams than your account allows; with sports
  scores on, **Live now** offers the games on now and their channels
- **Parental control**: a PIN for chosen channels, groups, **whole playlists** and Settings; stay unlocked for a while or ask every time,
  a pause after five wrong PINs, and a **recovery word** for a forgotten PIN
- **Reminders** for programmes still to come (1–15 minutes early, with a countdown; Settings lists them); **search**
  finds later programmes, the archive, films and series, keeps your recent searches and the programmes you watched
  (replay them from catch-up), with a **voice search** button where the device can listen
- **TV guide time offset** for guides in the wrong time zone
- **DRM channels**: Widevine, ClearKey and PlayReady from `#KODIPROP` lines (the provider's licence server or keys
  from your playlist), and **DASH (.mpd)** streams
- **ClearKey films and episodes in M3U** use the keys and request headers supplied with each title.
  Add `type="movie"` or `type="series"` to its `#EXTINF` line and put the title’s `#KODIPROP` lines before
  the DASH link. Include the season and episode in the name, for example `Show S01E02`. Use `type="live"`
  for a channel. These protected titles are available for streaming only.

- **Sports Mode** (a sports-first home with Live TV inside) and **sports alerts while TVphile is closed** (kick-offs, goals
  and results of your teams; off until you turn them on)
- **Quality copies as one channel**: "4K / FHD / HD / SD" copies of a channel as one row, your quality first, the others
  as its sources (off until you turn it on)
- **Trakt and Simkl**: connect with a code; what you watch is marked watched there, and your watchlist shows here

### 🤖 Ask TVphile (AI assistant)
Talk to TVphile in your own words, typed or spoken, and it does it — with **your own AI key**, so nothing goes through a
server of ours and there's still no account. Off until you turn it on.

- **Set up**: Settings → **AI assistant** → choose a service, add your key (on a TV you can send it from your phone),
  pick a model from the service's own list, then *Save and check*. Services: **Claude**, **ChatGPT (OpenAI)**,
  **Gemini**, **Grok**, **DeepSeek**, **Qwen**, **Kimi**, **GLM**, **MiniMax**, **Mistral**, **Groq**, **OpenRouter**
  (many AIs with one key), **Ollama on your own computer**, or any other OpenAI-compatible service by its address;
  when a service retires your model, TVphile moves to the model the service names or the newest of the same kind (if
  none works, *Choose another model* opens the list)
- **Open it** from the side menu (*Ask TVphile*), the ✨ next to the microphone in **Search** (or *Ask TVphile about…*
  when a search finds nothing), the **Ask TVphile** player option card — so any **remote button** can open it — or
  **from your phone**: *Type on your phone* shows a QR code; type or speak there (handy on Fire TV, where the remote's
  microphone belongs to Alexa) and the answer shows on the phone and the TV
- **Watch**: "play BBC One", "put channel 5 on", "the football tonight", "the channel I was watching before", "show
  BBC One and Sky News together" (multi-view), "yesterday's MasterChef from the archive", "start this from the beginning"
- **The player**: pause, skip forward or back, speed, reload, picture-in-picture, another link for the channel, open it
  in VLC, sound and subtitle tracks ("English sound", "subtitles off"), sleep timer ("turn off in 30 minutes")
- **Find out**: what's on now and later, what just started (Radar), games with scores and the channels showing them,
  "when does my subscription end?", "is there an update?"
- **Movies & Series**: find and play films and series ("play the next episode of Friends", "what was I watching?"),
  My list, recently added, categories; play your recordings
- **Remind and record**: "remind me when the news starts", "record every episode of MasterChef", cancel what hasn't
  started yet
- **Settings**: changes 130 of them in one sentence ("make the subtitles bigger", "hide Radar", "bigger buffer",
  "language German"), each with an **Undo** button; for the rest it says exactly where they are, with an **Open** button
- **Organise**: hide, show or rename channels and groups, and find channels **without a guide** and link the right one —
  each with **Undo**
- **"How do I…?"** answered about the whole app, in your language; **"why isn't this channel playing?"** answered from
  TVphile's own player log, with a button that sends the developer a report
- **AI subtitles** (each off until you turn it on): **translate subtitles** into your language as they appear, and, as a
  test, **live subtitles from the sound** with a service that has speech-to-text (OpenAI, Groq)
- **Remembers** the conversation after a restart (*New conversation* clears it)
- **Kept safe**: it never sees your logins, playlist links or PIN; it can't change the PIN, parental control, profiles or
  keys, and deletes nothing; locked Settings and channels still ask for the PIN; not in a kids profile. Your key stays
  on the device (not in backups). Each question costs a little on your AI account — a fast, cheap model works well.
  What is sent: [PRIVACY.md](PRIVACY.md)

### 🔐 Sync with a code
One setup on all your TVs, phones and tablets, across the internet, **without an account**: the way Brave's sync chain
works. *Settings → Sync → Sync code (encrypted)* → **Start syncing with a new code**. To add a device, choose
**Link a device with a one-time code** on one that syncs and type that short code on the new one (Settings → Sync → Sync
code, or **Restore with a sync code** on its first screen; on a TV it can come from your phone). It works once, within
10 minutes. The lasting sync code works there too.

- **Locked before it leaves the device.** From the code, each device makes a key and a separate token
  (PBKDF2-SHA256 with 100,000 rounds, then HKDF-SHA256). Your setup is compressed and encrypted with the key
  (AES-256-GCM) on the device; the server only ever gets those locked bytes. It files them under a keyed hash (HMAC) of
  the token, with a secret only the server has, so it can't open them, can't tell whose they are, and never sees the code.
- **Can someone guess or work out a code?** No. A code is 16 random characters from Android's secure random generator
  (about 10²⁴ possibilities), not made from your device, account or the time, so the public source code doesn't help
  anyone predict one. The server answers 60 requests a minute per address at most; guessing a code that way would take
  far longer than the age of the universe. Even a stolen copy of the server's database is no use for guessing, since it
  holds only keyed hashes and locked bytes.
- **One-time codes**: a link code is 10 characters, easy to type with a remote. The device that shows it locks the sync
  code with a key made from the link code (PBKDF2 + HKDF again, with its own salt) and leaves only those locked bytes on
  the server, for 10 minutes at most; the first device to fetch them removes them. A link code someone saw is useless
  once used or after 10 minutes, and the server never sees the sync code.
- **Everything syncs**: favorites, recent channels, your groups, hidden, renamed and renumbered channels, guide links,
  watch progress and all settings. Changes go to your other devices when an app opens, when you leave it and about
  half a minute after you change something.
- **Playlist logins stay on each device by default.** Turn on *Sync playlist logins* to send usernames, passwords
  and playlist links too, locked like the rest. Off, a new device gets the playlists and asks for their logins once.
- **You stay in control**: see the devices that use the code and remove one; **Change the sync code** if it got out
  (the old code stops working on every device at once); **Delete from the server** at any time. A setup no device
  opened for 180 days is deleted.
- **Open code**: the app side is [CloudSync.kt](app/src/main/java/app/tiviate/data/backup/CloudSync.kt), the whole
  server is about 100 lines in [sync-relay/](sync-relay/src/index.js) (a Cloudflare Worker). What it stores:
  [PRIVACY.md](PRIVACY.md#sync-with-a-code).

|  | Brave sync chain | TVphile sync code |
| --- | --- | --- |
| Account needed | No | No |
| How a device joins | A 24-word code or its QR code | A 10-character one-time code (or the 16-character sync code), typed or sent from a phone |
| Encrypted on the device before upload | Yes | Yes (AES-256-GCM, key made from the code) |
| The server can read your data | No | No: it keeps locked bytes and a keyed hash of a token |
| See and remove devices | Yes | Yes |
| A code that got out | Delete the chain and set it up again | *Change the sync code*: the old one stops at once |
| Passwords / logins | Optional | Playlist logins optional, off by default |
| Server code public | Yes | Yes ([sync-relay/](sync-relay/)) |

Rather not use a server at all? The same Wi-Fi, your own Google Drive, WebDAV or a synced folder still work as before.

### 🔌 Set up and control TVphile with an external AI (MCP)
Want to configure playlists, organise groups, fix missing TV guides or control playback from an AI assistant on your
computer or phone (Claude, OpenCode, Cursor, etc.)? TVphile includes an optional local **MCP server** (off by default).

1. On your TV or phone, open **Settings → AI assistant**, and under **Local AI server** turn on **MCP server**. If you haven't set a fixed code
   yet, TVphile asks you to choose one (6+ digits; also configurable in *Settings → Remote control → Fixed code*).
2. Note the **MCP URL** shown in Settings (for example `http://192.168.1.20:8787/mcp`).
3. Register the Streamable HTTP MCP endpoint in your AI client with header `Authorization: Bearer <your-fixed-code>`.
4. Prefer a skill / REST API instead of MCP? Turn on **Skill server (REST API)** in the same section — scan the QR
   code (or open `http://<TV-IP>:8787/skill.md` / [`docs/SKILL.md`](docs/SKILL.md)) to get the ready-to-use `SKILL.md`
   that consumes `GET /api/tools`, `POST /api/tools/{name}` and `GET /api/resources/{name}` with the same fixed code (an autogenerated OpenAPI 3.0.3 spec is also served live at `GET /openapi.json`).

You can then paste a prompt like:

```text
You are helping me configure TVphile, an IPTV player on my local network, using its MCP server.
Add my playlist (server http://provider.example:8080, username ..., password ...), hide groups I don't watch,
and check which channels are missing a TV guide. Keep everything on my local network and never print my password or PIN.
```

> [!NOTE]
> **Security:** The MCP server is off by default, listens only on Wi-Fi/Ethernet while TVphile is open in the foreground, requires a
> 6+ digit fixed code (sharing its exponential lockout with PhoneLink), strips playlist logins/API keys/PIN hashes from backups, and never exposes new privileges beyond what TVphile's
> phone page and built-in assistant already do. Restoring a backup or applying a synced setup always asks for
> explicit confirmation on the TV screen. Use it only on a network you trust and turn it off when you don't need it.

### 📱 Phones and tablets
- **Touch everywhere**: tap, long-press and scroll on every screen, with haptic feedback
- The layout follows the device: **TV**, **phone** or **tablet**, and changes when you turn it
- **Phones**: video on top, what's on now, and below it **Channels · This channel · TV guide** (the video keeps
  playing while you browse; tap a channel's logo for its programmes), and a bottom bar (Live, TV guide, Search,
  Settings); turn the phone for **fullscreen**, even with auto-rotate off if you like (Settings → Playback), or keep
  fullscreen upright with **Fullscreen stays upright**
- **Touch TV guide**: drag through time, tap a programme for details and *Watch*
- **Options** on the video opens every player option, as on TV
- **Tablets**: upright like a phone with what's next beside each channel; sideways like the TV app, with touch
- Works with **gesture navigation** and **three-button navigation**; edge to edge, clear of the camera cut-out
- **Car screens** (Android Automotive): steady taps on the option tiles while driving, and Back opens the TV guide on
  screens that never turn upright

### 📺 Playback
- Media3 (ExoPlayer) engine with **hardware decoding** and automatic software fallback
- **AC3 / E-AC3 / DTS** sound on TVs that can't decode it, through the bundled FFmpeg audio decoder
- **Keep playing in the background** on phones and tablets (off by default), with play/pause and stop in the notification
- **Fast channel start**; the last picture stays on screen while the next channel loads (or a black screen, if you prefer)
- **One video surface for the whole app** — no black flash between fullscreen and the guide; the picture glides between the two
- **Auto-reconnect** with backoff, a frozen-stream watchdog and clear error messages (channel down at the provider, account busy elsewhere, access denied, no connection, unsupported format) with *Try again / Next channel / Other player*
- **Buffer size** (small → very large), software video and audio decoders, tunnelled playback, refresh-rate matching,
  an **audio passthrough** switch and a **UDP proxy** (udpxy) for multicast channels
- **Pause live TV**, then *Back to live*
- **Audio tracks**, "use this language for all channels", **surround** preference; an HLS channel that shows only one
  sound track offers **Look for more sound tracks**
- **Subtitles**: per channel or for all channels, follow the TV's caption style or TVphile's own **size, position and
  background**, **closed captions (CC)** on channels that carry them; **English channels get subtitles by default**, Hindi and other channels don't (switchable)
- **Audio sync** (−500 to +500 ms), per channel or for all
- **Display mode** (Fit, Stretch, Fill, 16:9, 4:3) and **zoom**, per channel or for all
- **Video quality** (automatic or a fixed resolution), **stats** overlay (codec, bitrate, buffer, dropped frames)
- **Sleep timer**, **picture-in-picture** (option card, or on the Home button), always-open-in-another-player
- **Screen off** for music channels: the picture goes black, the sound goes on, any button brings it back
- **Android TV home screen rows**: your **Favorites** and **Recent** channels on the home screen; pick one to start watching it;
  films and episodes you haven't finished in the **Watch Next** row (off by default)

### 🧭 Browsing
- **TV guide** with a live preview, the programme on now, **minutes left**, descriptions and images; the playing channel has a **green "live" border**
- The guide **keeps up with the clock** and returns to *now*; past days kept (1–7) and the future as far as your provider publishes; **fetched again automatically** when it is about to run out
- **Groups column** (Left) with icons and channel counts, **side menu** (Left again), where the **playlist's name** switches to another one
- **Channel list** with what's on now, optional preview window, autoplay while browsing, "stay on the list"
- **Guide over the video** (overlay mode) as an option, or a **smaller video preview** for more rows of the guide
- **Favorites** (numbered from 1 if you like, sorted by your order, name or number), **Global favorites** (from all playlists), **Recent** channels (count and delay adjustable), **your own groups** (with channels from any of your playlists),
  and a **Catch-up** group with every channel that has an archive (off by default)
- **Search** over channels and the programmes on now, with the playing channel still in view
- **All channels in all playlists** as one group (Settings → Appearance), and the **channel list on its own** without the
  programmes or details beside it, if you prefer
- **Sports and Radar open at once**: they're prepared in the background from the TV guide on the device
- **Previous channel** key and option card, and up to three **Recent channel** cards after it; **peek** at the next/previous channel's programme from the info bar (Info, then Left/Right)
- Opens on the **last group** you used (Favorites, Recent, your own groups included); **no autoplay** on start — OK plays

### 🗂️ Organising
- **Long-press OK** on any channel: hide, rename / restore name, **your own channel number** (a taken one swaps), add to favorites, add to your groups, **assign the guide by hand** (with what's on now, or *No guide*), **guide time** for that channel, see the programme description
- **Organise from your phone**: hide, rename and move groups and channels from a phone on the same Wi-Fi, add a guide
  link, and copy the whole setup from one TV to another
- **Manage visibility** (with *Invert*), **reorder** channels and groups (and *Reset order*), hide or rename groups;
  **Show Favorites only**; remove several favourites one after another; remove a channel from Recent
- **Names editor**: strip prefixes and suffixes like `UK:` or `| FHD` from channel names; **tidier names** turn
  styled letters like ⓋⒾⓅ plain and hide separator rows like `##### UK SPORTS #####` (off by default)
- **Choose countries**: keep the countries you watch and hide the other countries' groups in one step
- **Sort**: playlist order, name, number, newest, most watched or your own order
- **Option cards**: choose which player options show and in what order

### 📥 Playlists and guide
- **M3U / M3U8 links**, **Xtream Codes** (account status, expiry with days left, connections), **Stalker portals**
  (the portal address and the MAC your provider registered, plus a serial number and device ID for portals that check
  them), **local `.m3u` files** with a built-in file browser; a single channel's own HLS link added as an M3U link
  becomes that one channel
- Several playlists; switch between them in Settings → Playlists (*Use this playlist*) or from the groups column;
  turn a playlist off, put them in your order, and update one when you switch to it
- **Update playlists** when TVphile starts, every day, week or month; the guide every 6/12/24 hours
- **XMLTV guides**: found automatically from the playlist, plus your own links (plain, `.gz`, `.xz`); rename, remove
  order and turn off sources, **clear guide data**, list the **channels without a guide**, leave out descriptions on big guides
- Channel matching by `tvg-id`, then by name; **match more loosely** (off by default): `&` as *and*, names one letter
  apart, and a channel without a guide takes its other copy's; or **match by channel id only** (off by default), for a
  guide made for your list
- **What to load** per account: Live TV, Movies and Series, so a live-only account skips thousands of films
- **Logos**: playlist logo → guide icon → letter tile (or the guide's first), pictures from your own **logos folder**; saved on the device, remembered links, pre-loaded, crisp on 4K screens
- Per-playlist and default **User-Agent**

### 🎨 Look and feel
- Modern TV design: accent glow focus, rounded panels, icons, pill switches, info chips
- **12 accent colours**, 3 backgrounds, **font size**, panel transparency, logo style, two-line names and titles
- **Choose the app icon**: eight styles (TV, retro TV, play buttons, satellite, mono and the classic one)
- Clock size, date and position, clock over the video; show or hide *All channels*, *Favorites* and *Recent*
- Animations on/off (everything stays light on low-memory TV boxes)
- **41 languages**, following the TV's language or chosen in Settings

### ⚙️ System
- Start TVphile when the TV turns on, open the last channel fullscreen on start, confirm exit
- **Remote buttons**: give any button your own action in fullscreen for a press, a double press and a hold (next /
  previous playlist included); advanced mode adds OK, the arrows and CH±, and holding Back for 5 seconds always brings
  the normal keys back
- **Loop lists**: Down on the last channel goes back to the first; **OK shows the info bar** if you like; headphone,
  Bluetooth and car steering-wheel **media buttons change channel** (optional)
- Keep the channel playing while Settings is open (a small picture beside the sections)
- **Search in Settings**: type a few words at the top of Settings to find a setting and go straight to it
- **What's new**: after an update, a short window lists what the new version brings (Settings → About turns it off)
- **Hold Back** on any screen to return to the player; optionally **Back in the TV guide returns to the channel**, and
  **Exit TVphile** is in the player options on every screen size
- **Air mouse and other pointers** on TV boxes: click in the TV guide, lists, option cards and text fields
- **Updates inside the app**: TVphile checks this project's GitHub Releases once a day (or when you choose
  *Check for updates*), shows what's new, downloads the APK and opens the installer; *Later* skips that
  version, and the check can be turned off
- **Backup and restore**: playlists (with their logins), favorites, recent channels, your own groups, hidden /
  renamed / reordered channels, guide links, where you stopped in films and episodes, watched marks and all settings in one file in `Download/Tiviate` (or TVphile's own folder on TVs that don't allow it); restore from
  the list, pick any backup file, or open one from a file manager, for example after reinstalling
- **Sync between devices** (Settings → Sync): playlists, favorites, groups, watch progress and settings stay the same on
  your TVs and phones, with no account with us: with a [sync code](#-sync-with-a-code) (end-to-end encrypted), over the same Wi-Fi (no server), through a hidden folder in your own
  Google Drive (with your own free key, see [API_KEYS.md](docs/API_KEYS.md)), a WebDAV folder (Nextcloud, a NAS) or a
  folder another app keeps in step (Syncthing, Dropbox, a USB drive); a change on one device and a different change on
  the other are both kept
- **Send a report to the developer** straight from Settings → About (add an email or a Reddit or GitHub name if you
  want an answer), and **automatic crash and problem reports**
  (off by default); or **Send logs** as a file. Links are cut down to their server and logins taken out
- **Automatic stream fallback**: when a channel fails as `.ts`, TVphile tries the `.m3u8` link (or the other
  way round) and remembers the one that worked
- **Quick start-up**: a baseline profile ships with the app, so it opens fast from the first launch
- No accounts, no ads, no analytics, no tracking. Besides the requests to your own provider, the update check and the online extras you
  use, problem reports go to the developer when the app crashes or a picture jerks or freezes, with logins taken out;
  Settings → About turns them off ([privacy policy](PRIVACY.md))

---

## 🎮 Remote control

Everything works with a basic Fire TV remote.

| Key | Fullscreen | Channel list | TV guide |
|---|---|---|---|
| **OK** | Player options (Channels, TV guide, Pause, Audio, Subtitles, Display, Zoom, Quality, Audio sync, Stats, Sleep…), or the channel list with *OK opens the channel list* on | Play the channel | Play in the preview; OK again → fullscreen |
| **Hold OK** | Player options | Channel menu (hide, rename, favorite, groups, guide) | Channel and programme menu |
| **Up / CH+** | Next channel | Move | Move (CH± pages); on the top row → *TV guide · This channel* (Left/Right switch) |
| **Down** | Player options (or previous channel, if you choose "Up and Down: change channel") | Move | Move |
| **CH−** | Previous channel in the list | — | Page |
| **Left** | Channel list with groups | Groups | Earlier programme; on *now* → groups, again → menu (with *Left goes back to aired programmes* on: aired programmes on channels with an archive, hold Left for groups) |
| **Right / Guide** | TV guide | — | Later programme (Guide: this channel's programmes, again → back to watching) |
| **Info** | Info bar; then Left/Right peek at other channels, OK switches | — | — |
| **Menu** | Player options | — | Channel and programme menu |
| **Last channel** | Previous channel | | |
| **Play / Pause** | Pause / resume | | |
| **FF / RW** | | | Jump ±2 hours |
| **0–9** | Go to a channel number | | |
| **Back** | TV guide | Close | Press twice to exit |
| **Hold Back** | Back to the player from any screen | | |

Any button can be given another job in Settings → Remote control → **Remote buttons** — for example opening
**Ask TVphile**.

---

## 🛠️ Building from source

Requirements: **JDK 17** and the **Android SDK** (compileSdk 36). Android Studio works too.

```bash
git clone https://github.com/Amitk2108/tiviate.git
cd tiviate
./gradlew :core:test :app:testDebugUnitTest   # unit tests (JVM)
./gradlew :app:connectedDebugAndroidTest      # UI tests on an Android TV emulator or device
./gradlew :app:assembleDebug                  # debug APK
./gradlew :app:assembleRelease                # signed release APK (needs keystore.properties)
```

- **Release signing:** `keystore.properties` (git-ignored) with `storeFile`, `storePassword`, `keyAlias`,
  `keyPassword`. Every update must be signed with the same key, or TVs refuse to install it over the old one.
- **Release build** is minified with R8 (`app/proguard-rules.pro`); classes loaded by name, like the FFmpeg
  renderer, have keep rules.
- **Google Play build (TVphile):** `./gradlew :app:bundleRelease -Pplay` builds the same code as **TVphile**, the
  version on Google Play: same name and icon, its own package, updates through Play, and the website instead of donation
  links. `-Pfdroid` builds the F-Droid version (updates left to F-Droid).
- **README screenshots:** `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=app.tiviate.ReadmeScreenshots -Pandroid.testInstrumentationRunnerArguments.screenshots=true`, then `adb pull /sdcard/tiviate-shots/ docs/screenshots/`.
- **Optional real-provider check:** `local.test.properties` (git-ignored) with `xtream.server`,
  `xtream.username`, `xtream.password` enables `RealProviderSyncTest`. Never commit it.

### Making a release

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` and add a section to [CHANGELOG.md](CHANGELOG.md).
2. Run the unit and emulator tests, then `./gradlew :app:assembleRelease`.
3. Rename `app/build/outputs/apk/release/app-release.apk` to `Tiviate-<version>.apk`.
4. Create a GitHub Release tagged `v<version>` and attach the APK twice: as `Tiviate-<version>.apk` and as
   `Tiviate.apk` (`gh release create v<version> Tiviate-<version>.apk Tiviate.apk --notes-file <notes>`). The
   unversioned copy keeps the Downloader code `5556077` (aftv.news) and address (`docs/apk/`) working: both lead
   to `releases/latest/download/Tiviate.apk`.

### Project layout

| Path | What's inside |
|---|---|
| `core/` | Pure Kotlin: streaming M3U, XMLTV and Xtream parsers, guide matching, names editor, stable channel keys |
| `app/src/main/java/app/tiviate/data/` | Room database (with migrations), sync (WorkManager), settings (DataStore), repositories |
| `app/src/main/java/app/tiviate/player/` | Media3 engine, reconnects, sleep timer, controller |
| `app/src/main/java/app/tiviate/ui/` | Compose for TV screens: guide, player, channel list, settings, organising, onboarding |
| `app/src/main/assets/i18n/` | Translations (one JSON file per language, keyed by the English text) |
| `docs/` | Design spec, implementation plans and screenshots |

### Tech stack

Kotlin · Jetpack Compose & Compose for TV · AndroidX Media3 (ExoPlayer) · Jellyfin FFmpeg decoder · Room ·
WorkManager · DataStore · Paging · OkHttp · Moshi · Coil · XZ for Java.

---

## 💬 Community

Questions, setup help and feature ideas: use **[GitHub Discussions](https://github.com/Amitk2108/tiviate/discussions)**
or join **[r/TVphile](https://www.reddit.com/r/TVphile/)** on Reddit (r/Tiviate stays open too).
Found a bug? Open a [GitHub issue](https://github.com/Amitk2108/tiviate/issues), or post it on r/TVphile with the
*Bug* flair. Please don't share playlists, links or logins in either place.

## ☕ Support TVphile

TVphile is free, with every feature, and stays that way. If it makes your TV evenings better, you can support
its development (also in the GitHub version: *Settings → About → Support TVphile*, and on the
[website](https://amitcoder.com/tvphile#support)):

- **PayPal**: [paypal.me/amitoo7](https://paypal.me/amitoo7)
- **UPI** (India): `amitk2108@ptyes`, or scan the code with any UPI app

<img src="docs/img/upi-qr.png" width="160" alt="UPI QR code for amitk2108@ptyes">

A ⭐ on GitHub and telling a friend help just as much. Thank you!

[![Donate with PayPal](https://img.shields.io/badge/Donate-PayPal-00457C?logo=paypal&logoColor=white)](https://paypal.me/amitoo7)

## 💼 Need a website or an app?

I'm Amit, the developer of TVphile. I also build for businesses: websites, Android and iOS apps, online stores and
custom software, plus SEO, Google Ads and Meta ads. You talk to me directly, and you see the price before you pay anything.

**[amitcoder.com](https://amitcoder.com/)** · [Services](https://amitcoder.com/services) · [My work](https://amitcoder.com/work) · [Contact](https://amitcoder.com/contact) · [amit@amitcoder.com](mailto:amit@amitcoder.com)

## 🤝 Contributing

Bug reports, ideas, translations and pull requests are welcome — see **[CONTRIBUTING.md](CONTRIBUTING.md)**.

## 👥 Maintainer and contributors

- **[Amit Kumar](https://github.com/Amitk2108)** (@Amitk2108): creator and maintainer
- **[Ricardo Simões](https://github.com/Ricardo-Simoes)** (@Ricardo-Simoes): European Portuguese translation ([#11](https://github.com/Amitk2108/tiviate/pull/11))
- **[yuxi1989](https://github.com/yuxi1989)** (@yuxi1989): channel switching that keeps the last picture, the TextureView option, hold-to-sweep seeking, catch-up recordings, and multi-source lists (a channel's repeats as its sources, one number for repeats), no zapping behind the channel menu, smooth held scrolling, Huawei/ZTE playseek and the catch-up guess ([#23](https://github.com/Amitk2108/tiviate/pull/23), [#24](https://github.com/Amitk2108/tiviate/pull/24), [#25](https://github.com/Amitk2108/tiviate/pull/25), [#26](https://github.com/Amitk2108/tiviate/pull/26), [#27](https://github.com/Amitk2108/tiviate/pull/27), [#28](https://github.com/Amitk2108/tiviate/pull/28), [#34](https://github.com/Amitk2108/tiviate/pull/34), [#35](https://github.com/Amitk2108/tiviate/pull/35), [#36](https://github.com/Amitk2108/tiviate/pull/36), [#39](https://github.com/Amitk2108/tiviate/pull/39))

[![Contributors](https://contrib.rocks/image?repo=Amitk2108/tiviate)](https://github.com/Amitk2108/tiviate/graphs/contributors)

## ⚖️ Legal

- **Player only.** TVphile is media-player software. It does not provide, sell, host, store, index or link
  to any channels, playlists, streams, subscriptions or other content, and has no servers of its own.
- **Your own subscription.** You add a playlist or login that you obtained yourself from your own provider.
  The channels, guide data and logos you see come directly from that provider. You are responsible for
  having the rights to the content you watch and for following the laws that apply where you live.
  The project does not support or endorse access to unauthorised streams.
- **Independent work.** TVphile is an independent open-source project. It is **not affiliated with,
  endorsed by or connected to TiviMate, AR Mobile Dev, or any IPTV provider or broadcaster.** It contains
  **no code, images, text, icons, colours or other assets** from TiviMate or any other proprietary player;
  its code, design and texts were written for this project. Features common to TV players (a guide, a
  channel list, favorites…) are general ideas, not anyone's property.
- **Trademarks.** TiviMate, Fire TV, Android TV, ESPN and other names are trademarks of their respective owners
  and are used here only to describe compatibility, comparison or where data comes from. TVphile is not
  affiliated with or endorsed by ESPN; its optional scores come from ESPN's public website.
  TVphile uses Trakt but is not endorsed or certified by Trakt.
- **Privacy.** No accounts, no analytics, no ads, no tracking. Problem reports can be turned off in Settings → About. Your playlist logins are stored only on your
  device, and the only network requests go to the addresses you entered (your provider, guide links and
  logo hosts) and, unless you turn it off, a daily update check with GitHub (`api.github.com`) that sends
  nothing about you. Only if you enter your own keys for TMDB, OMDb or OpenSubtitles (*Settings → API keys*),
  the names of titles you open are sent to those services to look them up. Only if you turn on *Settings → Sports →
  Scores and fixtures from the internet*, TVphile asks ESPN's public website for the scores and schedules of the
  leagues you picked, while Sports is on screen (on phones, the Search screen), when the player's options, multi-view
  or a game's reminder look for a game's channel, and, with *Record my teams' games* on, for today's games in the background. ESPN then
  sees your IP address, TVphile's and Android's versions and which leagues, teams, games and days are asked for;
  nothing about your playlists or channels is sent. Only if you turn on *Skip intro times from IntroDB*, an episode's
  IMDb id, season and number go to introdb.app. **Easier with your phone** serves a
  page on your home network only while its screen is open, and accepts nothing without the code shown on the TV; the
  optional **Local AI server** answers only devices on your Wi-Fi or Ethernet, while TVphile is open, with your fixed
  code. All of it: [PRIVACY.md](PRIVACY.md).
  Backup files contain your playlist logins: keep them private.
- **No warranty.** TVphile is provided "as is", without warranty of any kind (see sections 15–16 of the GPL).
- **Takedown or rights questions:** please open an issue on this repository.

## 📄 Licence

Copyright © 2026 **Amit Kumar** ([@Amitk2108](https://github.com/Amitk2108)).

TVphile is free software under the **GNU General Public License v3.0** — see [LICENSE](LICENSE). Third-party
components and their licences are listed in [NOTICE](NOTICE). (TVphile is GPL-3.0 because it ships the FFmpeg
audio decoder for AC3/E-AC3/DTS channels.)
