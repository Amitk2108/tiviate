# Privacy

Tiviate has no accounts, no ads and no tracking. Your playlists, logins and settings stay on your device.

Tiviate only connects to the servers you add (your playlists and TV guides), to GitHub to check for updates, and to the
services you turn on yourself (film details, subtitles, sports scores).

## Reports to the developer

To help fix bugs, you can send a report from **Settings → About → Send a report to the developer**, or after Tiviate
closed unexpectedly. Nothing is sent unless you choose to, or you turned on **Send crash reports automatically** (off
until you turn it on).

A report holds:

- what you typed in the "What happened?" box;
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
