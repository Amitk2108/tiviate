# Privacy

Tiviate has no accounts, no ads and no tracking. Your playlists, logins and settings stay on your device (with
**Sync code** on, a copy locked on the device goes to a relay that can't open it; see below).

Tiviate only connects to the servers you add (your playlists and TV guides, a network folder for recordings, the demo channels if you try them), to GitHub to check for updates, and to the
services you turn on yourself (film details, subtitles, skip intro times, sports scores, an AI assistant, Trakt or Simkl).

## Sports scores

**Settings → Sports → Scores and fixtures from the internet** is off until you turn it on. While it's on, Tiviate asks
ESPN's public site API (site.api.espn.com) for the scoreboards of the leagues you picked, and, when you open them, a
league's standings, your followed teams' schedules and a game's details; team logos come from ESPN's image server
(a.espncdn.com). ESPN sees your IP address, the app and Android versions, and which leagues, teams, games and days are
asked for. Nothing about your channels, playlists or what you watch is sent. With **Sports alerts when Tiviate is closed**
on (off until you turn it on), the device asks for the scoreboards of the leagues your followed teams play in every
15 minutes in the background, the same way, while scores are on and a team is followed.

Today's scoreboard is also asked for when the player's options or multi-view look for the game on a channel ("This
game", "Live now"), when a game's reminder looks for the best channel ("Watch game"), and, with **Record my teams' games** on (off until you turn it on), when Tiviate opens, every hour
while it's open and at each background guide update, to book your teams' games. Matching a game to your channels
happens on the device.

## AI assistant ("Ask Tiviate")

The assistant is off until you choose an AI service in **Settings → AI assistant** and add your own key for it (Claude,
ChatGPT, Gemini, Grok, DeepSeek, Qwen, Kimi, GLM, MiniMax, Mistral, Groq, OpenRouter, Ollama on your own computer, or
another service you name). Tiviate has no AI service of its own and never sees your questions.

When you ask something, Tiviate sends it straight from your device to the service you chose, with:

- your question, the time, the screen you're on and the name of the channel playing;
- the names of the channels, groups, programmes, films, series, games, playlists and settings Tiviate looks up to answer
  it, and for "when does my subscription end?" the account's expiry date and connections in use;
- for "why isn't this playing?", what the player is doing and its recent log lines, with servers and addresses taken out.

With **Translate subtitles with AI** on (off until you turn it on), the subtitle lines on screen go to that service to be
translated. With **Live subtitles from the sound** on (a test, off until you turn it on), the sound of the channel you're
watching goes to the service's speech-to-text in short pieces while it plays. The conversation is kept on this device so it
can carry on after a restart; **New conversation** deletes it.

It never sends your logins, passwords, playlist or guide links, or the PIN. That service's own privacy policy applies to
what it receives, and its charges go to your account with it. Your key stays on this device: it isn't in backups or in
sync between devices. **Report this answer** sends the question and the answer to the developer as a report (see below).

## Skip intro times (IntroDB)

With **Settings → Playback → Skip intro times from IntroDB** on (off until you turn it on), Tiviate asks IntroDB
(introdb.app) for an episode's intro, recap and credits times when it plays. It sends the series' IMDb id (looked up on
TMDB with your own key), the season and the episode number, nothing else. Answers are kept on the device for a few days.
Like any web server, IntroDB sees the address the request comes from.

## Network folder for recordings

With **Settings → Recording → Save recordings to a network folder** on (off until you turn it on), a finished recording
is copied to the shared folder you name (SMB: a NAS, a router's drive or a computer), over Wi-Fi or Ethernet only, and
then played from there. It goes only to that server, normally on your home network; nothing goes to the developer or
anyone else. The server's name, the folder and the user name are in backups but don't sync to your other devices; the
password stays on this device only: it isn't in backups, in sync between devices, or in what the local AI server gives
out.

## Local AI server (MCP and REST)

**Settings → AI assistant → Local AI server** has two switches, **MCP server** and **Skill server (REST API)**, both off
until you turn them on. They let an AI app on another computer or phone on your home network read and change Tiviate's
setup. Nothing goes to the internet from Tiviate for this:

- it listens only on your Wi-Fi or Ethernet network (not mobile data), answers only devices on that local network, and
  runs only while Tiviate is open on screen;
- every request needs your fixed code (at least 6 digits); wrong codes lock it for longer and longer;
- the AI app can see what Tiviate's own assistant and phone page can: channels, groups, the TV guide, films and series,
  settings and a copy of your setup, but never playlist logins or links with logins in them, API keys, the PIN or the
  network folder password;
- a setup or backup it sends back is applied only after you say yes on the screen, and keeps this device's logins, keys
  and PIN.

What the AI app does with what it reads is up to that app and the AI service behind it; their own privacy policies
apply. Turn the switches off when you don't need them.

## Demo channels

**Try free demo channels** on the first screen adds a playlist of the Blender Foundation's open films. Like any playlist,
they play straight from where they are hosted (test-streams.mux.dev, download.blender.org and archive.org, which also
holds their pictures), and those servers see your IP address. Delete the Demo playlist and nothing more is asked.

## Trakt and Simkl

Nothing goes to Trakt or Simkl until you connect your own account in **Settings → API keys → Trakt and Simkl** (you
enter a code on their website; Tiviate never sees your password). Once connected, Tiviate sends that service, straight
from your device:

- the title, year and, with a TMDB key, the TMDB and IMDb ids of the films and series episodes (season and number) you
  play in the film player, with how far you got when you start, pause and stop them; live TV and recordings aren't sent;
- the films and episodes you choose **Mark watched** or **Mark season watched** for.

It reads back your watchlist and the films and episodes you watched, once a day and when you open Movies & Series, to
show them in Tiviate; that copy stays on this device. Your playlists, logins and links are never sent. The sign-in
(tokens) and any client ID you entered stay on this device: they aren't in backups or in sync between devices, and the
log never shows them. **Disconnect** ends the sign-in at the service where it allows that and deletes Tiviate's copy.
That service's own privacy policy applies to what it receives.

## Sync with a code

**Settings → Sync → Sync code** (off until you turn it on) keeps your setup the same on your devices without an account,
the way Brave's sync chain works. Your devices share a 16-character code; the code never leaves them (a one-time link
carries it only locked, see below).

- From the code (16 random characters), each device makes two things, with PBKDF2-SHA256 (100,000 rounds) and then
  HKDF-SHA256: a key, and a token that names your setup on the relay. They can't be worked out from each other, and
  neither gives the code away.
- Before your setup leaves the device it is compressed and locked with that key (AES-256-GCM). Only a device with the
  code can open it; the relay and the developer can't.
- The relay keeps, per code, only the locked setup, a version number, the date it was last used, and a keyed hash
  (HMAC-SHA256, with a secret only the relay has) of the token, not the token. Nothing in it says whose a setup is. Its code is public in this repository
  ([sync-relay/](sync-relay/src/index.js)); it runs on Cloudflare Workers with a Cloudflare D1 database, and logs nothing.
  Like any web server, Cloudflare sees the address a request comes from.
- What's in the locked setup: your playlists (names and servers), favourites, recent channels, own groups, profiles,
  hidden, renamed and renumbered channels, guide links, watch progress and watched marks, settings (with the film and
  subtitle keys you added), and the names of the devices that use the code (so you can see and remove them). Playlist logins
  (usernames, passwords, playlist links) are left out unless you turn on **Sync playlist logins**; your AI key and this
  device's own sync settings are never in it.
- A setup no device opened for 180 days is deleted. **Delete from the server** deletes it at once for all your devices.
  **Change the sync code** moves it to a new code and the old one stops working, for when a code got out.
- **Link a device with a one-time code** locks your sync code on the device with a key made from a short, random link code
  (the same PBKDF2 and HKDF steps, with their own salt) and leaves only those locked bytes on the relay, under a keyed hash
  of a token made from the link code. The relay deletes them when the new device fetches them, or after 10 minutes at
  the latest; it never sees the sync code or the link code.

## Reports to the developer

To help fix bugs, Tiviate sends a report to the developer by itself when it closed unexpectedly, and when it notices a
problem that is its own to fix, such as a stream it can't decode, a picture that jerks or freezes, or a broken search
index (at most one such report a day). It says so once, before the first one can be sent, and **Settings → About → Send
crash and problem reports automatically** turns it off at any time. Versions before 1.6.1 sent nothing by themselves
unless you turned this on.

Problems on the provider's side (a channel that is down, an account that is busy) are not sent by themselves. You can
also send a report yourself from **Settings → About → Send a report to the developer**.

A report holds:

- what you typed in the "What happened?" box, and the email or name you gave under "How can I reach you?" (only if you
  filled it in, so the developer can answer you);
- the Tiviate version, the Android version and the device's maker and model;
- Tiviate's own recent events: which channel or programme played, the archive links it tried (file names and times
  only), the answers servers gave (such as "HTTP 403"), playlist and guide updates, and errors;
- the end of the system log for Tiviate's process;
- if Tiviate crashed, the error that closed it.

Before anything leaves your device, logins and passwords are taken out, links are cut down to their server name (or,
for archive links, to their file name and times), and `password=`, `token=`, `key=` and `mac=` values are masked.

Reports go through a small relay whose code is public in this repository
([report-relay/](report-relay/src/index.js)). It files each report in the developer's private reports repository on
GitHub, where only the developer can read it, and keeps nothing itself. The relay runs on Cloudflare Workers, which
sees the address the report comes from, like any web server.

**Send logs** (Settings → About) works without the relay: it opens Android's share sheet, and you choose where the log
goes.

To have a report deleted, open an issue or write to the developer with its report number.
