# Privacy

Tiviate has no accounts, no ads and no tracking. Your playlists, logins and settings stay on your device.

Tiviate only connects to the servers you add (your playlists and TV guides), to GitHub to check for updates, and to the
services you turn on yourself (film details, subtitles, sports scores, an AI assistant).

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

## Reports to the developer

To help fix bugs, you can send a report from **Settings → About → Send a report to the developer**, or after Tiviate
closed unexpectedly. Nothing is sent unless you choose to, or you turned on **Send crash and problem reports
automatically** (off until you turn it on).

With that turned on, Tiviate also sends a report by itself when it notices a problem that is its own to fix, such as a
stream it can't decode or a broken search index, at most one such report a day. Problems on the provider's side (a
channel that is down, an account that is busy) are not sent.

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
