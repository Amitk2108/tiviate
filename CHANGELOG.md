# Changelog

All notable changes to Tiviate. Versions follow `versionName` in `app/build.gradle.kts`.

## 1.6.5 — 2027-01-02

### New
- **More room in the channel list** (by mail): a channel without guide programmes no longer shows an empty programme column.
- **Boxes that restart while channels change** (discussion #224): TVphile notices it at the next start. The second time within an
  hour it turns the software video decoder on and says so. Settings → Playback has the switch.
- **Live TV that is moved back shows the programme on screen** (PR #239 by universam1): its name and times in the info bar, marks
  in the seek bar where programmes begin, and **From the start** without an archive where the channel can be rewound that far. OK
  on a programme that aired starts it there too.
- **Lists whose links expire** (GitHub #240): when a channel won't start, its M3U list is loaded again in the background, at most
  every 30 minutes, and the channel starts by itself if it has a new link. Not for lists of more than 20,000 channels.

### Changed
- **The "Classic cable box" guide** (PR #232 by mfyameen) is darker and reaches every edge of the screen: seven rows, the channel's
  name beside its number, the playing channel under the preview, and a bar with the group and what the buttons do.
- **Fewer problem reports**: one bad moment in a channel that otherwise plays well, a hung player that a new one cured, a full
  disk or a lost connection during an update are written in the log, not sent.

### Fixed
- **Jerking on channels whose pictures are put back in order** (reports 749, 762, 774, 805, 861, 869): a slow decoder was kept
  waiting for pictures it couldn't give yet. It isn't any more, and a channel that still jerks goes on without the sorting.
- **HLS channels that stop after a few minutes** (GitHub #238) although the buffer says 5 s: their parts are a little shorter
  than their list says, and the difference counted as loaded. TVphile now counts what has really arrived.
- **Films with an odd picture size** (reports 585, 808), 720×405 for example, didn't play at all: Android's decoders refuse it.
- **Slow channels with a short restart time** (GitHub #230, reports 796, 797): "Restart a channel stuck loading after 5 s" now
  waits at least 15 s on channels that come in pieces (HLS and DASH). An .mpd link that is really an HLS list plays too.
- **A recording of the archive whose picture starts later than its sound** (reports 753, 779) is waited for, not started again and again.
- **Android's software decoder that takes pictures and gives none** (reports 810, 812): another decoder takes the channel.
- **The archive of protected DASH channels** (GitHub #244): the player was not told the stream's type.
- **After a damaged database** (reports 788, 863) the app starts again by itself and no longer closes on "connection is closed".
- **A damaged settings file** (report 864) closed the app at every start. It now begins with the default settings.
- **A recording that fills the storage** (report 818) stops while there is still 150 MB free, and says why.
- **Live channels whose sound is stamped far behind the picture** (report 874) never started. The second player takes them now.
- **TVphile stood still for seconds after the guide loaded** on big playlists (Google Play): channels are matched to their guide
  in the background now.
- **A film's page closed the app** when the cast names an actor twice.
- **The "Last channel" card** in the options cut the channel's name in half.
- **Upright fullscreen on phones** showed the stream's details but not the channel's and the programme's names.
- **The playlist sheet on phones** (GitHub #210) opens as the Audio and Groups sheets do. It slid up jerkily.
- **Stalker portals that refuse another device** (GitHub #142) say so, and where the Device ID is set.

## 1.6.4 — 2027-01-01

### New
- **Films and series of an M3U playlist** (Reddit, pruebasa and Expensive-Elk3791) show in Movies & Series, also without a
  panel's login. An Xtream panel's own film links leave Live TV; other film files (mkv, mp4, avi…) show in both places.
  Favourites, films in own groups and hidden, locked or kids groups stay on Live TV as they were. Settings → Playlists →
  What to load turns this off: with Movies or Series off, they are channels as before.
- **Zoom in steps of 5 %** (report 668).

### Changed
- **A new video decoder for each picture size** on Amlogic and Nvidia boxes and with Android's software decoders (reports
  642, 643, 647, 649, 680, 694, 695, 709, 717): the one kept from the channel before broke there. Other boxes learn it when it happens.

### Fixed
- **The Sports page closed the app** when a competition was listed in two seasons (reports 646 to 731).
- **Slow motion that never ended** (GitHub #224, Reddit, Christian3x): on a box a little too slow for a channel, 1.6.3 showed every late
  picture and never caught up. Pictures more than half a second late are left out again.
- **A jerking picture** (reports 651, 657, 660, 667) is started again once with a new decoder, and with both fields of an
  interlaced picture sent together, also in HLS. What helped is kept for the other channels.
- **A picture that stops while the sound goes on** (report 704): the new decoder gets both fields together. When the stream's own
  pictures are behind its sound (report 675), the decoder stays.
- **Channels without IDR pictures** (GitHub #241) get their own decoder, so they no longer break the next channel's picture.
- **The software decoder where it is too slow** (reports 672, 706): the device's own comes back.
- **Pictures far out of order** on MediaTek (reports 681, 682, 698): a fresh decoder first, another one only when that doesn't last.
- **The TV stayed in Dolby Vision or HDR** under the menus after a film (GitHub #231).
- **Damaged Dolby Digital sound** ended the channel (reports 644, 649, 663, 678): the damaged parts are now left out.
- **A second player that was only slow** (report 654) can be used again.
- **A player still starting** was taken for one that hangs (reports 703, 714).
- **Live lists of two servers behind one address** (reports 662, 710), while watching and recording, and recordings of
  channels whose list address stops after some minutes (GitHub #238).
- **Rewind with quick channel changes** (reports 540, 655): the buffer of the channel before went on writing.
- **Stalker portals** that stop after a day (GitHub #142) or give no channels at …/stalker_portal/c/ (report 656), and links refused once.
- **A guide update that never ended on slow boxes** (report 734): Android stops background work after 10 minutes, and each time it
  began with the first guide again, all day long, which held up channel changes. It now goes on with the guides it didn't get to.
- **Guide matching** needs far less memory with big guides (report 648), which closed the app.
- **Very long playlists** (report 699: 169,886 channels) closed the app while the guide was linked.
- **"Loop lists" in the guide** (Reddit, Djjubee): Up on the first channel reaches the last one, past the tabs.

## 1.6.3 — 2026-12-31

### New
- **Stalker portals show when the subscription ends** (Reddit, kaczi99), in Settings → Playlists, when the portal says so.
- **Growing jumps in films** (discussion #225): Left/Right on the picture jumps further the longer it is held or the
  quicker it is pressed, with the seek bar's own steps. One press jumps as before.
- **The bitrate in the info bar** (Reddit, Beneficial_Pool7643): measured from what comes in, next to the resolution and
  frame rate. "OK shows the info bar" in Settings opens it with OK.
- **Volume up and Volume down for the remote's buttons** (asked on the website), also for Left and Right in the advanced mode. Held, the
  volume keeps going.
- **The time of day when live TV is rewound** (universam1), next to how far behind live it is.

### Changed
- **The clock over the video** (discussion #229) sits closer to the corner, without a box: white with a dark shadow.
- **The info bar shows after a channel is picked from the list** (asked on the website), as it does with CH+ and CH−.
- **Hidden scores** (discussion #184): finished games are left out of Today, Tomorrow and My teams.
- **Fewer problem reports**: what the app cured by itself (a new decoder, its own sound decoder, fields sent together) is
  written in the log only. A report goes when the cure didn't help.

### Fixed
- **Assign guide** (Reddit, Djjubee; report 501): the focus fell to the channel list behind, so no guide could be picked.
- **Up on the first channel goes to the last one** also in long lists (Reddit, Djjubee).
- **A programme opened in the phone's guide** only dims the guide (GitHub #210), it no longer hides it.
- **Slow channels with a short restart time** (GitHub #230, reports 555, 556): "Restart a channel stuck loading after 5 s"
  threw away what was still arriving. While data comes in, a channel now gets 20 s.
- **The last picture stays longer** (Reddit, Beneficial_Pool7643): up to 10 seconds instead of 5 on slow channels.
- **Pictures out of order** (15 reports): fields are joined only where the channel has fields, and a stream whose own times
  are wrong no longer gets another decoder.
- **Frozen picture** (report 499): pictures left out as late, or a screen that is not there, don't count as a frozen decoder.
- **Stuck channels** (reports 500, 526, 542, 545, 561): the decoder that is really stuck is changed, not the other one; a
  software decoder that turns out too slow gives way to the device's again.
- **A recording whose first connection the server drops** (report 533) is tried three more times.
- **Jerky picture on some boxes** (reports 506, 513): the box's decoder gave single pictures too late, and the player left
  them out without a word. They are put back in their place now.
- **Boxes that are always a little late** (reports 514, 548) show up to 25 pictures a second instead of 10.
- **The remote hangs on some channels** (report 507): a decoder that never answers no longer holds the next channels. The
  player is made anew after 6 seconds, or at once when you leave the channel, with a fresh screen to draw on.
- **Channels that load and never show a picture** (reports 500, 532, 553, 564, 580, 584, 615, 621): on some boxes the
  decoder handed on from the last channel gave no picture. The channel gets a new one after 5 seconds, and every channel
  after it one of its own.
- **Black between channels of different picture sizes** (Reddit, Beneficial_Pool7643): the last picture stays until the new
  one has its size.
- **Check for updates** (Reddit, SignificanceWhole512): when GitHub's list doesn't answer, the release page is asked. A
  download that breaks goes on where it stopped, and one that is complete is not fetched again (reports 576, 577).
- **Recording a Stalker channel** (report 594) ended at 0 MB: the portal is now asked for the channel's link, also when
  the recording starts by itself.
- **Dolby channels without a keyframe** (GitHub #221) start after 3 seconds instead of 20, also with the sound passed through.
- **Interlaced channels lost pictures without a word** (reports 538, 580, 615, 622, 625, 634; SileC, discussion #208), on
  Amlogic boxes above all: two pictures meant for the same moment of the screen, and one of them was left out. On some
  channels that was every second one, on others a small jerk every few seconds. Each now gets a moment of its own.
- **Films match the refresh rate too** (GitHub #231), not only live channels.
- **A film no longer starts over** when the player has to be made anew (another speed, another decoder).
- **"Change details" keeps what was typed** (discussion #233) when a playlist couldn't be loaded.
- **The second player gets more time on slow boxes** (reports 579, 614): one slow answer no longer rules it out until the
  app starts again.
- **A sound track the app can't read for a moment** (reports 589, 625) reconnects instead of ending the channel.
- **Smoother lists while a playlist updates** (Reddit, Djjubee; report 501): the update leaves the processor to the screen,
  as the guide's already did.
- **A long rewind of live TV** (discussion #225, universam1) no longer reconnects and jumps back to live.

## 1.6.2 — 2026-12-30

### New
- **Long names scroll** (reports 493, 494): a name cut off with "…" scrolls by while its row is focused, so all of it can
  be read: channels and programmes in the channel list and the guide, groups, search results, episodes, the lists in
  Settings, and the info bar. Three times, then it rests; not with animations off, nor for names given two lines.
- **The last picture stays while the next channel loads** (Reddit, Beneficial_Pool7643): many TVs cleared the video on
  every switch, so it went through black. A still of the last picture now bridges it until the new channel's first one
  (5 seconds at most), also when zapping through several channels. Settings → Playback → "Black screen while switching
  channels" still gives black.

### Fixed
- **Channels play again after the second player hangs** (reports 489, 496): a second player (mpv) that stopped answering
  kept hold of the screen, and every channel after it failed with "unsupported format" for minutes. The usual player now
  gets a fresh screen at once, and a second player that wakes up later stays quiet.
- **Fewer reports about things the app can't change** (report 495): a recording that stops because the channel is
  protected or the server refused it is written in the log, not sent as a problem.

## 1.6.1 — 2026-12-30

### Fixed
- **`.ts` channels hand the video decoder whole pictures** (for the jerking picture in Reddit, GitHub #170, discussions
  #208 and #224, and reports 414, 416, 438, 490, 491): the decoder was handed each picture in pieces. TVphile reads these links so that streams without access
  unit delimiters play, and that cut every picture into two or three inputs, the first ones holding no picture at all.
  In the reports, channels at 24 to 30 fps played in full that way, while the ones that jerked had far more pieces a
  second and lost half of their pictures or more. A picture now reaches the decoder as one input, as Media3 gives it by
  default. Not confirmed yet on a TV that jerked. On interlaced channels a second field whose packet carries no time was
  dropped (androidx/media#3515), so half of every picture never arrived: it is kept now. And when a decoder gives a
  channel's pictures back out of order (#170), both fields of a picture go to it together before another decoder is
  tried. Settings → Playback → Advanced → "Whole pictures for the video decoder" turns all of this off.
- **A frozen picture gets a new hardware decoder first**: when the picture stopped while the sound played, the channel
  went straight to the software decoder, which is too slow for Full HD on many boxes. In the reports nearly all of these
  freezes came on a decoder kept from the channel before, so the channel now gets a new one, and the software one only
  if it freezes again (reports 467, 479, 488, 489).
- **One channel no longer takes the device's video decoder from all the others**: a decoder that gave one channel's
  pictures out of order was left out for every channel until the app was started again (discussion #224). It is now
  left out for that channel only.
- **Search on big playlists** (reports 485, 486): without statistics the database walked the whole playlist and asked
  the search index again for every channel. One search ran for 200 seconds, and the films and series lists stayed
  empty until it ended. The index is asked once.
- **A damaged database no longer takes every playlist with it** (reports 337, 483): when SQLite reported damage, the
  whole database was deleted and the app closed on "connection is closed". A database that is whole apart from its
  search index is now kept and the index is built again; one that is damaged has its playlists, favourites, groups and
  watch progress saved first, and they come back at the next start.
- **Second player (mpv)**: its first start on a device read every font, took longer than a second and a half and was
  given up as "stopped answering" (reports 482, 488). mpv now starts without the screen waiting for it and keeps a font
  cache, so the next starts are quick.
- **HLS channels without IDR frames** (GitHub #221, report 481): a channel whose sound decodes while no picture reaches
  the decoder is read the other way after a few seconds, not after the "stuck loading" time, and is remembered between
  runs.
- **Groups loop** in the guide's side menu and the channel panel: Down on the last group goes to the first and Up on
  the first to the last, with "Loop lists" on (Reddit).
- **A remote button set to a Favorites channel, and `tiviate://live`**, also work while the channel list or the options
  are open (discussion #184).
- **Sync**: a device joining with a code keeps its place if the app closes before the join ends, instead of joining as
  a second device (GitHub #222).
- The database's write-ahead log is cut back after a guide refresh, as intended since discussion #50 (the request was
  made but never run).

### New
- **Problem reports go by themselves**: when a picture jerks or freezes, a decoder gets stuck or the app closes, the log
  goes to the developer (logins taken out, at most one problem report a day). A notice says so once at the first start,
  and nothing is sent before it. Settings → About → "Send crash and problem reports automatically" turns it off.
- Reports name the screen's mode and the refresh rates it offers.
- The log notes what a watched channel was given and showed ("Watched 84 s: pictures 2100 in, 2096 shown, 2 late…;
  25.00 fps, screen 60.00 Hz"), so a report of a jerking picture shows where the pictures went.

## 1.6.0 — 2026-12-29

### Changed
- **Tiviate is now TVphile**: the GitHub build takes the Google Play build's name, icon and version numbers (both are
  1.6.0 from here). Same app, same features; the package (`app.tiviate`) stays, so it updates in place and keeps
  everything. The old icon is in Settings → Appearance → App icon ("Tiviate"). Website: https://amitcoder.com/tvphile

### New
- **Move to TVphile on Google Play** (at the top of Settings, on devices with Google Play): install it from Play, then
  "Move my data to TVphile" hands it the playlists, favourites, channel changes, guide links, film progress and settings;
  TVphile asks before it replaces what it has. Then "Uninstall this copy" opens this copy's app page. Recordings stay on
  the device. Fire TV and other boxes without Google Play keep the GitHub build, which goes on updating.
- About links the website (and, in the Google Play build, the privacy policy there).

## 0.9.31 — 2026-12-29

### Fixed
- **Second player (mpv)**: leaving the app while mpv played froze Tiviate (mpv's decoder stalled when the picture's
  surface went, and the screen waited for mpv). mpv's video track now rests while the surface is away or moves (the
  sound goes on with "Keep playing in the background"), its decoder copies pictures out, and every mpv call runs on its
  own thread with a short wait (a stuck mpv hands the channel to the usual player). A channel given to mpv comes back on
  it with the app and follows the picture into the guide (report 480). Android 7 boxes, where mpv can't run, no longer
  show the Player card (report 478).
- **Search** finds "Sport Klub" for "Sportklub" and the other way round, from the start of a word (report 480).
- **Guides** linked relative to the playlist (`url-tvg="epg.php?…"`) or without `http://` load (report 448), and guide
  times written with a colon (`+01:00`) are read instead of dropping every programme.
- **Phones** (#210): the Search tab no longer covers the top of the video with a black strip; the Playlists and Subtitle
  sync sheets dim the screen right up to the video.
- **Typed channel numbers**: one row is read instead of the whole group (report 445: a big playlist froze the box), and
  the place counts the list as shown when repeats or quality copies play as one channel.
- Media3's own timeouts restart the channel at once instead of reading as "no connection" (reports 279, 438); a channel
  where "Every sound track on HLS channels" failed is remembered for a week (reports 427, 479); a reminder due in
  picture-in-picture plays its programme there (report 455).
- **Start with the TV** reads its setting off the screen's thread (Android could report Tiviate as not responding while
  the device booted).
- **Updates**: a failed download says so (it said "Couldn't check for updates") and the log shows how far an update got
  (report 477).

## 0.9.30 — 2026-12-29

### New
- **Classic cable box guide style** (pull request #219, mfyameen): Settings → Appearance → Guide style on TVs. A flat
  blue grid with the programme's picture, details and a large clock above it, logos, numbers and a heart on favorites in
  the channel column, and a matching groups column. Off by default; phones keep their guide. Info opens the highlighted
  programme's description in either style.

### Fixed
- **One bar on channels that can be rewound** (#150): the info bar and the options showed the programme's progress line
  and the seek bar; the seek bar is now the one bar, with the time left next to the programme's title.
- **Recordings on channels whose server sends each viewer to a session address** (report 435): the recorder looked for
  the stream's pieces at the first address and stopped within seconds; it now follows the server, as the player does.
  The log also says how a recording ended.
- **A Stalker portal channel's whole archive** (#142): the portal's guide holds about a day of the past; the channel's
  earlier days now come from the portal when its programme list opens.
- **Sports** finds "Deportes" channels and ACB and EuroCup games when the guide gives no sports category (#205,
  Romerski).

## 0.9.29 — 2026-12-29

### New
- **A second player** (mpv): when the usual player can't play a live channel because of its picture or format, Tiviate
  plays the same link with mpv, once per tune, before trying the provider's other servers and the channel's copies. On by
  default; Settings → Playback → Second player when a channel won't play turns it off. **Options → Player** switches a
  channel by hand and remembers it. Not for films, archives, rewind, multi-view or protected channels; not on Android 7 or
  in the GitHub APK on x86 boxes. mpv shows HDR channels as SDR, so HDR and Dolby Vision stay with the usual player.
- **Stats** show the player, the decoder in use (a silent switch to a software decoder now shows) and the HDR kind the
  stream states.
- **Sports → Only games my channels show** (discussion #184): leaves out games none of your channels shows; results stay.
- **A remote button for a Favorites channel works on every screen** (discussion #184), not only fullscreen.
- **`tiviate://live`** brings back the live TV screen from anywhere (for button apps such as TV Quick Actions; #184).
- **Remote buttons → Hide channel** (Reddit, Tokyotree): the channel playing leaves the list and the next one plays.

### Fixed
- **Crashes**: the channel list on a box that reloaded it while wrapping (report 452); out of memory on big playlists when
  the guide opened (reports 463, 471, 472); a guide read cut by a guide update (report 442).
- **Deleted playlists came back** after a restart, and adding a playlist waited, with very big playlists (#217): the
  playlist goes at once, its channels in small writes, and what a closed app cut off is cleared at the next start.
- **"This device can't play this channel" mid-stream** on channels that were playing (#217, reports 447, 449, 456): they
  reconnect now.
- **HLS channels that never showed a picture** (sound only, #221): streams without IDR frames retry with their I-frames
  as keyframes, and no longer switch to the software decoder for nothing.
- **Sync**: a fresh install asked for the sync code twice and listed the TV twice (#222).
- **Quality copies** named "HD 1080 (B)", "HD 1080" and so on now join their channel, ranked by their height (#202); the
  stored ones are worked out again at the first start.
- **Sources** missed the channel's copies in other playlists of the same login, and the switch on a failure had nowhere
  to go (email); time-shifted "+1" channels are never offered as copies.
- **Hiding a channel** sent Up/Down back to the top of the list (Reddit, Tokyotree).
- **Search**: "Sport Klub" now finds "SportKlub" (report 441); a search that found nothing could hold the database on big
  lists (report 440).
- **Ask Tiviate**: "No model chosen" hid a refused key or an unreachable Ollama (reports 461, 468-470); Groq refused the
  guide question (reports 464, 475); Gemini's "high demand" and OpenRouter's "Provider returned error" try another model.
- **Record** was missing from the guide's menu on live-event channels without a guide (#95, report 434).
- **Phones**: sheets in their own window hid the status bar (#210); the playlist picker covered the video (#210); the
  programme details popup came out squeezed, and the programme on now is centred and followed (#213).
- **Sports on TVs** without internet scores no longer gives a third of the screen to one switch (#216).
- **"No programme information"** is left out for channels with no guide linked at all (discussion #212).
- **Dropbox** share links (`?dl=0`) load as playlists (#220).

## 0.9.28 — 2026-12-26

### New
- **Let an AI app on your Wi-Fi set up Tiviate** (PR #204 by rodvieirasilva, #140): Settings → AI assistant → Local AI
  server has two switches, both off: **MCP server** and **Skill server (REST API)**. An AI app on a computer or phone on
  the same Wi-Fi (Claude, Cursor and others) can then add playlists, organise groups, link missing guides and control the
  player, with your fixed code (6 digits or more). It runs only while Tiviate is open on screen and only on Wi-Fi or
  Ethernet. It never gives out playlist logins, keys or the PIN, and a backup or setup it sends asks on the TV first.
  Merged with fixes: a backup sent back keeps this device's logins, keys and PIN, and a right code no longer resets the
  count of wrong ones.
- **Link a device with a one-time code**: Settings → Sync → Link a device with a one-time code shows a short code (10
  letters and numbers). Type it on the new device (Settings → Sync → Sync code, or Restore with a sync code on its first
  screen) and your setup comes over. It works once, within 10 minutes, and your sync code isn't shown.
- **Search in Settings**: a search box at the top of Settings finds a setting by its name or its help line, in your
  language or in English. Choosing one opens its section on that row. Ask Tiviate's Open button now lands on the setting
  too.
- **What's new after an update**: a short window lists what the new version brings, once. Turn it off with "Don't show
  this after updates" or Settings → About → Show what's new after an update.
- **Try free demo channels** on the first screen: a Demo playlist of the Blender Foundation's open films (Big Buck Bunny,
  Elephants Dream, Sintel, Tears of Steel, Cosmos Laundromat; CC BY), to see Tiviate play before adding your own. It has
  no TV guide. Delete it like any playlist.
- **Your own groups across playlists** (a viewer's email): a group you make can hold channels from any of your playlists,
  and each plays from its own playlist, as Global favorites do. A playlist shows the groups made in it, those holding its
  channels and the mixed ones. Backups and sync keep them. Update every device that syncs: an older Tiviate doesn't know
  which playlist a group's channel is from, and a mixed group can lose the other playlists' channels when it syncs.
- **Lock a playlist with the PIN** (report 432): Settings → Playlists → a playlist → More choices → Lock with the PIN.
  Switching to it, playing its channels and films, and changing it in Settings then ask for the PIN, with the same "Stay
  unlocked" rules. Without a PIN yet, you choose one first.
- **Skip intro times from IntroDB** (Settings → Playback, off by default; needs your TMDB key): episodes offer Skip intro,
  Skip recap and, at the credits, Next episode, from times viewers share on introdb.app. Your own "Intro ends here" comes
  first.
- **Notify me on a series**: a button on the series' page. Once a day Tiviate asks your provider for the episodes of the
  series you follow; when one is added you get a notification ("New episode of …") and a New episodes tag on its poster
  and Continue watching card. Not while a kids profile watches.
- **Save recordings to a network folder** (Settings → Recording): a shared folder on your network (SMB: a NAS, a router's
  drive or a computer). Recordings are still made on the device; when one ends it is copied over Wi-Fi or Ethernet, and
  the device's copy is deleted only once the copy is checked. It then plays from the folder. Test checks that Tiviate can
  write there. The password stays on the device. Downloads stay on the device.
- **Sports: standings** from ESPN for each league (by conference or division where ESPN splits them): played, wins,
  draws, losses, difference, points, and on wide screens streak and last 10, with a coloured edge for qualifying places.
  OK or hold OK on a team follows or unfollows it.
- **Sports: My teams page**: each team you follow with its record, its place, the table around it and its games in the
  next two weeks; OK shows the whole season. Open Standings and My teams page from the TV's Sports column or the buttons
  above the scores on a phone. **Team logos** show on game cards, standings and My teams.
- **Sports remembers your channel**: Choose a channel keeps your pick for that game, or, with "Always use it for …", for
  the team. Your pick comes first and plays on OK.
- **Sports says why**: each channel suggested for a game says why (in your TV guide at that time, named after the game,
  the team's own channel, or a broadcaster ESPN lists), and a game with no channel says why not (no guide programme for it,
  only on a channel you hid, no channel for its broadcasters). Broadcasters cover US national and regional networks and
  Canadian, British and other European channels; a network matches only channels of its own country. Quality copies of
  one channel count once among the top suggestions.
- **Channels for games** (Settings → Sports): **Countries first** puts the channels of the countries you choose first;
  **Look for games in** finds the channels in another playlist.
- **This game** in the player's options: when the channel shows a game that is on or about to start, it lists the other
  channels showing it, and why.
- **Live now in multi-view**: choosing a tile's channel offers the games on now, with their channels.
- **Game reminders say Watch game** and play the best channel found for the game at that moment (your pick first).
- **Record games**: hold OK on a game → Record this game records it on its best channel, from kick-off to the sport's
  usual end. Settings → Sports → Record my teams' games (off by default) does it for every team you follow.
- **WNBA, CFL and PWHL** scores from ESPN, off until you pick them in Settings → Sports.
- **Live stats in Game details**: score by period, scoring plays (US sports), team stats side by side and injuries,
  refreshed every minute while the game is on. Hide scores leaves out what would tell the score.
- **EuroLeague, EuroCup and Liga ACB** (GitHub #205, Romerski): their games in your TV guide count as basketball, and
  channels named or grouped "Deportes" count as sports channels. There are no score cards for them: ESPN has no
  scoreboard for these leagues.
- **Sports Mode**: Settings → Sports → Open Tiviate in Sports Mode (off until you turn it on), or from Sports itself: your
  leagues and teams on the left, the day's games beside them and the chosen game playing in a big player, with Live TV
  inside it. Back leaves it.
- **Sports alerts when Tiviate is closed** (Settings → Sports, off until you turn it on): your teams' kick-offs, goals and
  final scores as notifications. Android lets an app check only every 15 minutes, so an alert can come up to 15 minutes
  late. With Hide scores on, they say no score.
- **Quality copies as one channel** (GitHub #202, Romerski): Settings → Playback → Show a channel's quality copies as one
  (off until you turn it on). "DAZN F1 4K / FHD / HD / SD" become one row; the quality you pick in Quality to play first
  plays, and the other copies are its sources and back-ups. Favorites and your own groups keep every copy.
- **Trakt and Simkl**: Settings → API keys → Trakt and Simkl. Connect with a code shown on the TV; the films and episodes
  you play are marked watched there, your watchlist shows in Movies & Series, and what you watched elsewhere is marked
  here. Nothing is sent until you connect. Tiviate uses Trakt but is not endorsed or certified by Trakt.
- **Fullscreen stays upright** (Reddit): Settings → Playback → Fullscreen stays upright makes the fullscreen button on a
  phone fill the upright screen instead of turning it sideways. Back returns to the list.
- **Look for more sound tracks** (reports 421, 422): when an HLS channel shows only one sound track, Audio offers Look for
  more sound tracks. It turns on Settings → Playback → Every sound track on HLS channels.
- **A single stream's link as a playlist** (a viewer's email): a channel's own HLS link added as an M3U link becomes that
  one channel, named after the playlist, instead of a list of stream pieces.
- **Tidier playlist settings** (Reddit): Settings → Playlists shows Use this playlist and Update now; the rest (Edit,
  Names editor, What to load, Choose countries, Lock with the PIN, Turn off, Move, Delete) is under More choices.

### Fixed
- **Ask Tiviate stopped working when the AI service retired its model** (reports 417, 423-428): with Gemini 2.5 and other
  retired models, Tiviate now moves to the model the service names, or else to the newest one of the same kind. If none
  works, Choose another model opens the list. A credit problem now says whether the account has no credit left or too
  many questions came at once.
- **Tiviate ran out of memory on small boxes** (report 433): devices that give apps little memory keep fewer pictures,
  pictures are let go once memory passes 80 %, a plain message says so if it stays nearly full, and the window after a
  crash says when Tiviate ran out of memory.
- **Phones: "Always open channels in another player"** (report 429) now also works when you pick a channel from the list
  or the TV guide.
- **Phones: the option sheets covered and dimmed the video** (GitHub #210, trmdi): they open below the video and leave it
  bright.
- **Option cards were cut off on narrow screens** (GitHub #211, crak3rjack): fewer, wider cards, and labels shrink to fit.
- **Search was slow with many guide sources** (reports 419, 431): it reads only the programmes of your playlists'
  channels, not the whole guide.

## 0.9.27 — 2026-12-25

### New
- **Subtitle sync** (GitHub #207, by rodvieirasilva): when subtitles come too early or too late, Options → Subtitle
  sync moves them later or earlier in 100 ms steps, up to a minute either way. It's kept for that channel, film or
  series, or for everything with "Apply to all". Also in Settings → Playback and through Ask Tiviate.
  After a seek with a delay set, a line from just before the new spot can be missed.

## 0.9.26 — 2026-12-24

### New
- **Sync with a code** (asked for by many): Settings → Sync → Sync code (encrypted) keeps one setup on all your TVs,
  phones and tablets across the internet, without an account, the way Brave's sync chain works. Your setup is locked
  on the device (AES-256-GCM, with a key made from the code) before it leaves; the server keeps only the locked bytes
  and can't read them. See the devices that use the code and remove one, change the code if it got out (the old one
  stops working at once), or delete it from the server. Playlist logins stay on each device unless you turn on
  "Sync playlist logins". The server's code is in `sync-relay/`; what it keeps is in PRIVACY.md.
- **Restore with a sync code** on the first screen: a new device gets the playlists, favourites, channel names and
  numbers and settings of your others. On a TV, the code can be sent from your phone.
- **Changes sync soon after you make them** (GitHub #203, Romerski): with "Sync by itself" on, a favourite, a group, a
  channel choice or a setting changed on one device goes to the others about half a minute later, not only when the
  app is opened or left.
- **Show Ask Tiviate** (GitHub #200, trmdi): Settings → AI assistant → Show Ask Tiviate off hides its buttons in the side
  menu, the options, Search and the phone's bar. Your key stays.
- **The Sources card can be hidden and moved** (GitHub #206, zlxyc): Settings → Remote control → Option cards now lists
  it like the other cards.

### Fixed
- **Tvheadend links with a login** (discussion #208, SileC): a link like `http://user:pass@host:9981/playlist/auth/channels`
  now also logs in where the server asks for a Digest login (Tvheadend's default), not only Basic.
- **Sync could undo another device's channel choices**: a device whose playlist hadn't loaded (its login wasn't entered
  yet) sent its empty channel list with any other change, and the other devices' hidden, renamed and renumbered
  channels went back. Each device now sends only what it changed; the choices it couldn't apply arrive once its
  channels have loaded. Also for Google Drive, WebDAV and folder sync.
- **The channel list opened a few rows above the playing channel** in a long group: it opens on the playing channel
  again, also before the list has finished loading.
- **Save to Downloads copied only a tiny list file** for a recording kept as HLS parts (0.9.25): those aren't offered
  until they can be saved whole.

## 0.9.25 — 2026-12-24

### New
- **Save a recording to Downloads** (GitHub #105, Denio-7): Recordings → Save to Downloads copies a finished recording to the Download/Tiviate folder, where a file manager can move it to a USB drive or share it. (Recordings kept as a folder on a FAT32 stick aren't offered yet.)
- **Order of the leagues** (discussion #184, drnks1-rgb): Settings → Sports → Order of the leagues puts the leagues in your order in Sports; those with a game on now still come first.

### Fixed
- **"Live events only" showed replays** (discussion #184): it now also leaves out replays, delayed showings and highlights on now, in the guide's own language (Repetição, Diferido, Wiederholung, Rediffusion, Highlights…).

## 0.9.24 — 2026-12-24

### New
- **A remote button for a channel** (GitHub #172): Settings → Remote control → Remote buttons → a button can play "Favorites: channel 1" to "channel 9", the channel in that place of your Favorites. Handy on boxes without number keys.
- **The Google Drive key from your phone** (GitHub #197): on a TV, Settings → Sync → Google Drive has "Easier with your phone": paste the client ID and secret on the phone instead of typing them with the remote.
- **Movies & Series: switch playlists on phones and tablets** (GitHub #201, found by djjuniord-boop): with two playlists or more that have films or series, the playlist chip sits next to Manage groups.

### Fixed
- **Subtitles picked on a live channel went back to CC seconds later** (report 410): some live streams list their tracks anew now and then; the subtitles and sound picked are put back on the new list.
- **Some channels took 5 seconds to switch with "Every sound track" on** (report 409): a channel whose stream can't be read that way plays the usual way until Tiviate restarts, also when its link changes each time.
- **Manage groups' Hide all and Show all were out of reach on a phone held upright** (GitHub #201): the buttons wrap onto a second line.

## 0.9.23 — 2026-12-24

### New
- **Each channel's sound and subtitles are remembered after Tiviate closes** (GitHub #172): the sound track and subtitles picked on a channel (subtitles off too) come back the next time it plays, also after a restart. They stay on the device they were picked on.

### Fixed
- **Phoenix TV and other FLV channels from ".php" links didn't play** (GitHub #174, found by zzq12345): their server sends a page asking for its own app when the player's name ("ExoPlayerLib") is in the request. When a link reads neither as a stream nor as an HLS list, Tiviate asks once more without that word.
- **A live FLV stream stamped hours in never showed a picture** (GitHub #174): when the first frame comes far past zero and the stream can't seek, it now starts at zero.
- **Ask Tiviate answered a channel's name with something else** (reports 405, 406): a message that is only a name, like "vtv", is looked up as a channel or programme.
- **Out of memory on Fire TV** (reports 403, 404): the cause isn't known yet; once Tiviate's memory passes 80 %, the log now says how much is in use and what was playing, so the next report shows it.

## 0.9.22 — 2026-12-24

### New
- **The TV side menu your way** (GitHub #198): Settings → Remote control → Side menu (show, hide, order) hides entries such as Ask Tiviate or Recordings and puts the rest in your order. TV always stays.
- **Left reaches the side menu from the video** (GitHub #198): in fullscreen, Left opens the channel list, then the groups (then your other playlists), and one more Left opens the side menu for Movies & Series, Sports, Recordings and the rest.
- **Back opens the menus** (Settings → General → Back, off by default; GitHub #198): in the TV guide, Back opens the groups, then the side menu, then leaves Tiviate.
- **Pick a sport** (discussion #199): Sports has a chip per sport (Football, Basketball, Ice hockey, American football…) above the games from your TV guide; a chip shows only that sport's games.
- **Sources from your other playlists** (Reddit): the player's Sources also lists the same channel in your other playlists, one per provider, to pick a link yourself instead of waiting for one to fail. It shows with two playlists or more.
- **The phone link's API is documented** (PR #196, #140): `docs/openapi.yaml`, kept true by a test.

## 0.9.21 — 2026-12-24

### Fixed
- **The time and battery sometimes stayed over a film or series held sideways on a phone**: the bars were hidden once, as the player opened, and nothing hid them again when something brought them back (turning the screen, the notification shade, Home and back, a call or an app on top). They are hidden again after each of those.

## 0.9.20 — 2026-12-24

### New
- **From the start** (discussion #184, #105): the programme on air plays from its beginning through the channel's archive, from the player's options or the TV guide's long-OK menu. The bar can't jump past now; at the live edge or the programme's end it goes on live.
- **Every sound track on HLS channels** (Settings → Playback, off by default; reports 278, 279, 330): channels that show one sound track where other players show two read the stream's own tracks. Any trouble falls back to the usual player.
- **Guide time per channel in minutes** (Reddit, ex58): the channel menu's Guide time now has ±5, 10, 15 and 45 minute steps and shows its value; the guide updates at once.
- **Phones** (#190, discussion #189): Audio, Subtitles, Quality and the Sleep timer open as a sheet over the upright screen; Picture-in-picture and Other player are in the row; Ask Tiviate is in the bottom bar.
- **Manage groups for Movies & Series on phones and tablets** (Reddit): a button on the page; it was only in a menu the remote's Left opens.
- **Filter for long AI model lists** (#192): a word like "free" or "deepseek" narrows OpenRouter's list.

### Fixed
- **Sync carried one box's playback settings to the others** (Reddit, n8th8n): tunnelling, decoders, refresh rate, buffer, passthrough, audio offset and sound options now stay on each device; a backup still keeps them.
- **Deleting a recording froze Tiviate, and keys pressed meanwhile closed it** (#191): the files are deleted in the background, and the row says "Deleting…".
- **Google Drive sync refused with "invalid_scope"** (#197): Google's TV sign-in doesn't allow the hidden app folder, so the setup now goes to a "Tiviate" folder the app made (it still sees only its own files), and Google's own error is shown. Sign in again once.
- **Playlist links with the login in them** (`http://user:pass@server/…`) answered 401 (#193): the login is sent.
- **Ask Tiviate**: "No model chosen" when the key was missing (report 397); a computer-use preview model picked automatically, which free accounts can't use (reports 388-393).
- **One stalled channel made every channel use the software video decoder** until Tiviate restarted: slow, with greyish colours on some TVs (#172). It now applies to that channel only.
- **The info bar over bright pictures when OK opens the options** (discussion #183): it gets the info bar's dark backing there too.
- **The phone's channel search** looks in every playlist, as Search does (report 402).
- **A USB drive plugged in while Tiviate runs** shows up in the recording folders (discussion #194).
- **Home screen cards** on a half-clear grey: dark logos were lost on the dark background (discussion #195).
- **Last channel and the Recent cards** have icons of their own (report 394).

## 0.9.19 — 2026-12-23

### Fixed
- **The TV guide closed Tiviate** on a box whose guide had an entry lasting weeks (reports 385, 386): its tile was laid out millions of pixels wide, more than the screen system can measure. A tile now reaches at most two screens past the guide's view.

## 0.9.18 — 2026-12-23

### New
- **Volume boost and Night mode** (Settings → Playback; Reddit, iAm_Dhillon), off by default: louder than the TV's maximum, or loud parts quieter and quiet speech louder. Decoded sound only (passthrough skips it).
- **Wide cards in the TV home-screen rows** (discussion #133): the channel's logo fitted inside a 16:9 card instead of cut off by a square one.
- **Record from the archive** (#105, Denio-7): while an archived programme plays, Record saves that programme (with a time limit, as some archive links never end).
- **Age ratings** (discussion #177): a film's or series' rating on its page (TMDB key), and Parental control → "Ask for the PIN for titles rated" (12+, 16+, 18+).
- **Search by actor or director** (discussion #176): with "Also search descriptions, cast and directors" on and a TMDB key, their films and series in your library.
- **Multi-view**: one big picture and two small, a small picture over a big one, and Sound off (discussion #122).
- **Info bar transparency** (Settings → Appearance; discussion #183): the info bar's own setting, dark by default. "Panel transparency" made for the guide no longer thins it over bright pictures.
- **Translation colour** for AI subtitles (discussion #175), and the TV's caption colour used when the subtitle look is "TV setting". With the original shown too, each line stays on one line, a little smaller when long, instead of four lines over the picture.
- **Picture subtitles position** (Settings → Playback; #172): DVB subtitles sent as pictures moved down or up from where the channel puts them.
- **Phones**: the row below the video holds This channel and the playing channel's Audio, Subtitles and Quality, and Ask Tiviate (#190, discussion #189); Channels and TV guide were the bottom bar's buttons again.
- **"Sync from another device"** on the first screen (Reddit): set up one box, then sync the others before adding any playlist.
- **Sports** as an action for a remote button (discussion #184).
- **Recording**: a recording started now begins at the live edge, not hours back in the channel's rewind window; a late booking takes the programme from its start (#185, PR #187 by rburns51).
- **Match TV refresh rate**: the frame rate is measured right for streams with timestamps in whole milliseconds (PR #188 by rburns51).
- **Phone link**: the fixed code opens on phones, sits last in Remote control and is edited in a dialog (PR #182 by rodvieirasilva).

### Fixed
- **Full HD channels that never started on Samsung phones** (reports 327, 336): their MP2 sound went to Samsung's own decoder, which held them. Tiviate's FFmpeg decoder takes MP2 there now, as VLC and Kodi do. A channel left loading now notes which decoder held it.
- **Speed in the archive did nothing** on some boxes (discussion #184): passthrough sound and tunnelling play only at 1×, so another speed decodes the sound until the next channel.
- **A crash opening "Channels without a guide"** while a playlist updated (report 332).
- **The resolution tag** said 576p for 1216×684 (#186): it now names the nearest usual size.
- **The channel list's details** show the playing channel's quality, sound and its audio and subtitle languages (discussion #173; they were only in the info bar).
- **Names editor**: the remote couldn't reach Apply (Reddit); the editor is its own window now.
- **Ask Tiviate**: with no model chosen it takes one from the service's list (reports 333–335); a busy service is asked once more (326) and a retired model swapped for another (331).
- **FLV channels**: the log names a picture format the player can't read in FLV, and why a stream wasn't read before it was tried as HLS (#174).
- **Multi-view**: an empty picture's list opens on its first channel, not on a layout (OK there changed the layout), and OK right after opening Multi-view works without an arrow first.
- **The first screen's buttons** wrap on the TV instead of cutting the last one's words.

## 0.9.17 — 2026-12-22

### Fixed
- **Recordings on FAT32 drives stopped at 4 GB** (discussion #180), the most a file can hold on most USB sticks: long Full HD recordings and matches were cut. On a FAT32 drive a recording is now kept as a folder: HLS channels segment by segment, other channels in parts of 256 MB, each with a list that plays it as one recording. On other drives recordings stay one file.

## 0.9.16 — 2026-12-22

### Fixed
- **Archive that got stuck after a jump** (report 325, #105): some providers answer the archive link (`?utc=`) with a short list that holds only what has played so far of a timeshift from the programme, so a jump further waited for data that never came. Tiviate now opens the archive again from the new place, and the bar keeps the right time while such a list moves on.
- **Clearer reports**: a live list that stops updating is named in words instead of a code name that pointed elsewhere (report 324).

## 0.9.15 — 2026-12-22

### New
- **Stalker portals' own TV guide** (#142, report 322): a portal playlist without a guide link now fills the TV guide from the portal itself, as a MAG box does.
- **Settings → Parental control → "Hide adult films and series"** (discussion #177), off by default: films and series the provider marks for adults, and the ones whose name or group says XXX, 18+ or Adult, leave every list, also inside ordinary groups. Providers send no age ratings, so this goes by those marks.
- **Settings → Appearance → "Also search descriptions, cast and directors"** (discussion #176), off by default: search also finds programmes by words in their description, and series by their cast, director and story.
- **Settings → Remote control → "Fixed code"** (PR #181 by rodvieirasilva, #140), off by default: "Easier with your phone" and Wi-Fi sync can keep a code you choose (6 digits or more) instead of a new one each time. Wrong codes still lock for a while; the code stays on this device (not in backups or sync).
- **Recordings keep the stream's subtitles** (PR #178 by dav-hofmann): they show when the recording plays. A subtitle list that doesn't load is left out; picture and sound record as before.

### Fixed
- **A film or recording went black after the home screen** (#179): back in Tiviate, it goes on from where it was.
- **Ask Tiviate on Groq's free plan** ("Request too large", report 321): asked again with a shorter list of settings, which fits the plan's limit.
- **OpenRouter models that need credits** now say so, and that models ending in ":free" work without them (report 320).
- **Panel transparency** now reaches the TV guide shown over the video (report 248).

## 0.9.14 — 2026-12-22

### Fixed
- **Archive (catch-up) going back to the start after a jump or a reconnect** (#105): an Xtream or Flussonic archive that arrives as one .ts stream can't seek, and the player sent every jump in it, and every reconnect, back to the programme's start. Tiviate now reopens the archive from the new place, the way other IPTV players do. The bar shows the place, and the report names it ("Archive reopened …").
- **More archive links to try** when the first doesn't play: Xtream's archive as HLS (`.m3u8`) and its older `timeshift.php` form, and on Huawei/ZTE servers the `/TVOD/` form of a `/PLTV/` channel.
- **Record while watching the archive recorded the live channel** (#105): Record isn't offered while an archive plays.
- **AI subtitles: the original line disappeared** with "Show the original above the translation" on, and a repeated line stopped the translation of the next one (discussion #175).
- **Pluto TV channels stalling** after a few minutes (reports 300, 301, 319): each channel now starts a Pluto session of its own instead of reusing the one written in the playlist.

## 0.9.13 — 2026-12-22

### Fixed
- **Stalker portals where channels didn't play** ("some portals work, some don't"): Tiviate asked the portal for a new link (create_link) for every channel, and some portals hand out links their stream server refuses (HTTP 404). Now each channel plays the way a MAG box plays it: its own link, unless the portal says that channel needs a new one. If the first choice fails, the other is tried, and the portal is remembered for the rest of its channels (report 305, Reddit). A portal's answer given as plain text is read too.
- **Stalker streams stopping after a few minutes** on some portals: while a portal channel plays, Tiviate tells the portal every 2 minutes that the box is still there, as a MAG box does.
- **A channel whose sound no decoder can play** (report 293: AAC sound with no channels) failed completely; it now plays without the sound and says so.
- **Rewind live TV ran a Fire TV out of memory** (report 297): each part of the rewind buffer is written straight to storage instead of being copied in memory first.
- **The names editor didn't remove prefixes or suffixes** (report 314): it now finds them whatever the spaces around their signs ("UK:" also removes "UK :"), and also with "Tidier channel names" on.
- **Gemini's error messages showed as code** ("[{"): their text is shown now, such as "This model is currently experiencing high demand" (reports 309, 311).

### New
- **M3U links with the provider's login in them** (get.php?username=…): the account's expiry date shows in Settings → Playlists, and when the playlist names no guide, the provider's own guide is added (report 292).

## 0.9.12 — 2026-12-22

### Fixed
- **Archive (catch-up) that never played** on providers whose archive link answers like live TV but starts at the programme (`?utc=`, `?offset=…&utcstart=`): Tiviate took it for live TV and gave up. It now checks where the list starts, or compares it with the channel's live list, and plays the archive (#105, discussion #99, reports 299, 315, 244).
- **"Another player" (VLC, MX Player) did nothing on Stalker portal channels**: the portal's real link is now asked for first and handed over (report 318).
- **FHD channels "stuck loading" with the stream already downloaded**: when a decoder takes data but gives nothing back, Tiviate now moves to the software one by itself (report 318).
- **Numbers after the programme times in the TV guide** ("· 567390586"): those were the provider's own programme ids, now left out; real episode numbers still show (discussion #171).

### New
- **The programme's description** in the TV guide's header also beside the smaller video preview (discussion #171).
- **Sound tracks and subtitles in the channel details**: "Audio: DE · EN" and "Subtitles: DE · EN" when a channel has them (discussion #173).
- **Settings → AI assistant → "Show the original above the translation"** for AI subtitles, off by default (discussion #175).
- **Subtitle position "Just above the bottom"**, between "At the bottom" and "A little higher" (#169).
- **Clearer logs** for the developer: why an archive link was taken for live TV, which decoder a stall is in, the player a channel was handed to. Problems Tiviate handles itself (a playlist link that falls back to the panel) are no longer sent as automatic reports.

## 0.9.11 — 2026-12-22

### Fixed
- **Continue watching kept only some series**: when the provider was slow to say which episode comes next, the card was dropped. Each series watched keeps its card now (one that opens the series when the provider doesn't answer), and the next episode is remembered over a restart. Going back to Movies & Series is quicker: series on My list and films looked at keep their details on the device (TychoKamphuis, PR #166).
- **The subtitle list could show the tracks of the channel before**: it now follows the tracks as they change (rodvieirasilva, PR #136).

### New
- **My list tab** in Movies & Series on TV, before Movies and Series: Continue watching and the titles on My list, without asking the provider (PR #166).
- **Settings → Playback → "Sync DVB subtitles to the picture (beta)"**, off by default: for providers whose DVB subtitles run on another clock than the picture (PR #136).
- Search shows a spinner while it is still looking (PR #166).

## 0.9.10 — 2026-12-22

### Fixed
- **Settings → AI assistant closed Tiviate** when the service address didn't start with `http://` or `https://`, or was left blank, and "Save and check" was pressed (reports 307, 308, 313). It now says to check the address. A key pasted with a character a key can't have, or a service answering in an unexpected way, now shows an error too, never a crash.
- **DVB subtitles showed nothing**: channels that send subtitles as pictures (DVB, in MPEG-TS) now show them (#172; found by rodvieirasilva in PR #136).
- **FLV channels played without sound** when the stream's header said it had none but sent AAC sound anyway (#174).
- **A channel stuttered when the device's video decoder gave its pictures out of order** (#170, a 1080i channel on a Lenovo tablet): Tiviate now notices and moves to the device's next decoder.
- **Left in Settings → TV guide** went to the top of that list instead of back to the sections (#105).

## 0.9.9 — 2026-12-21

### New
- **Ask Tiviate, an AI assistant with your own key** (Settings → AI assistant): Claude, ChatGPT, Gemini, Grok, DeepSeek,
  Qwen, Kimi, GLM, MiniMax, Mistral, Groq, OpenRouter, Ollama on your computer, or any OpenAI-compatible service. Ask in
  your own words, typed or spoken:
  - live TV: play a channel by name or number, the previous channel, a group's channels, favourites, what's on now and
    later, Radar, a programme from the archive or from its start;
  - the player: pause, skip forward and back, speed, reload, picture-in-picture, another link, another player (VLC),
    sound and subtitle tracks, the sleep timer;
  - Movies & Series: find titles and play them (a film from where you stopped, a series' next episode), Continue
    watching, My list, recently added, categories; play a recording;
  - multi-view with the channels you name; hide, show and rename channels and groups (with Undo); find the channels
    without a guide and link the right one (with Undo);
  - Sports: today's, yesterday's and tomorrow's games with scores and the channels showing them, following teams;
  - reminders and recordings (also every episode of a show), and cancelling the ones still to come;
  - playlists: switch, update, when an Xtream account expires; Tiviate's version and updates;
  - settings: changes 110+ of them (each with Undo) and says where the others are, with a button that opens them;
  - "how do I…" questions about the whole app, and "why isn't this channel playing?" from Tiviate's own log, with a
    button that sends the developer a report.
  In the side menu, in Search (the sparkle next to the microphone, or "Ask Tiviate about…" when nothing is found), as a
  player option card (so a remote button can open it), on phones, and from a phone on the same Wi-Fi ("Type on your
  phone": type or speak there, for Fire TV whose microphone is Alexa's). It remembers the conversation after a restart.
  Off until you choose a service; your logins and links never go to the AI, and the key stays on the device (see
  PRIVACY.md).
- **AI subtitles** (Settings → AI assistant, each off until you turn it on): **translate subtitles** into your language
  as they appear, and, as a test, **live subtitles from the sound** with a service that offers speech-to-text (OpenAI,
  Groq).
- **Sports and Radar open at once**: they load in the background from the TV guide on the device (Reddit).
- **Subtitle size, position and background** (Settings → Playback), over the TV's caption style (#165).
- **"All channels in all playlists"** in the groups (Settings → Appearance → Groups list) (#139).
- **The channel list alone**: Settings → Appearance → Screens → "The channel's details beside the list" (discussion #131).
- **The Sources tile names each link** with its playlist and, once played, its resolution (discussion #167).
- **"Catch-up" in the corner while the archive plays** can be turned off (Settings → Playback) (#105).

### Fixed
- **Car screens (Android Automotive)**: a shaky tap on the channel tile scrolled the row instead of opening the list, and
  Back did nothing; Back now opens the TV guide on screens that never turn upright (#155).
- **An archive link that loads its list and then never plays** gives way to the next kind of link by itself (iLook, #105).
- **The Archive tile** shows in fullscreen on phones too, and opens the channel's programmes (#105).
- **Reports now say which video and sound decoders a channel used** and how much was loaded when it stopped, to find why
  some Full HD channels stop after a second (Reddit).

## 0.9.8 — 2026-12-21

### Fixed
- **Out of memory on Fire TV sticks**: the player's buffer now stays within a quarter of the app's memory (a film could fill
  it), and a playlist whose server is gone or a guide link that always fails no longer makes every start, and every return
  from the home screen, download all the guides again (reports 280–295).
- **Live TV rewind ran out of memory** on channels that stop marking keyframes (report #289), and lets go of the channel's
  connection when it's left or gives up (#159).
- **Pressing "Up one folder" quickly in the file browser closed Tiviate** (report #261).
- **On TVs, "Restore a backup" works with the remote**: Tiviate's own folder list opens in the folder backups are saved to,
  where Fire TV's picker showed the file but couldn't select it (Reddit).
- **Updates opened a file manager on Haier TVs**: Tiviate now asks Android's installer by name (discussion #148).
- **"Match TV refresh rate" picked 25 or 30 Hz** on TVs that offer them: 25 fps now gets 50 Hz and 30 fps 60 Hz
  (discussion #121).
- **Search found Chinese, Japanese and Korean words only at the start of a name**: now anywhere in it (discussion #141).
- **A new group added by an Xtream provider didn't appear**: a channel now shows in every group the provider lists it in
  (Reddit, #161).
- **The channel list described the live programme while an archived one played** (#153).
- **Guide downloads stalled at about 76 % over HTTP/2** (#163).
- **Big M3U panels**: a `get.php` link that times out or answers HTTP 884 loads through the panel's API; Choose countries
  works on phones and keeps Norway; a deleted playlist leaves the list at once (#164).
- **A recording cut short by Android stayed "Recording"** for ever: it goes on in the same file or ends with what it saved
  (#157, #162); every recording gets a file of its own (#158); series recordings are booked by the background update too (#144).
- **Back from another player** (VLC, MX) with "Always open channels in another player", Tiviate's own player no longer starts
  the channel again (Reddit).
- **"Show the status bar when the phone is upright" off** now stays off after fullscreen video, and the video reaches the top
  (#73, email).
- **Phones held sideways at small sizes**: the info bar stays at the bottom and the option tiles keep their labels (#150).
- **A provider's 407** now says the account is in use elsewhere, instead of "Can't reach the stream".

### New
- **Recording channels whose sound comes separately** (a folder with the picture and every sound track). Contributed by
  @dav-hofmann (#154).
- **Full stereo upmix** with an adjustable rear speaker level. Contributed by @TychoKamphuis (#147).
- **Settings → Playback → "Restart a channel stuck loading after"**, 5 to 30 seconds (Reddit).
- **Settings → TV guide → "Show Radar"** to take Radar out of the side menus (Reddit).
- **Phones: the channel list** has a tinted row for the playing channel, a › that opens a channel's programmes and grey
  progress bars on the others (#145).
- **Phones: programme descriptions** under what's on and under each programme in This channel, with "Programme descriptions"
  on; before, only a programme's details showed them (#146).

### Security
- **Wrong phone-link codes lock it for a while**, twice as long each time. Contributed by @rburns51 (#160).

Thanks to @rburns51 for #144, #158, #159, #160, #161 and #162, and to @djjuniord-boop for the patches in #164.

## 0.9.7 — 2026-12-17

### Fixed
- **Tiviate could close while streams loaded** when two connections stored a server's cookies at the same moment (report #249).
- **A series' season closed Tiviate** when the provider listed an episode twice; it is shown once now, and "next episode" no
  longer plays it again (report #251).
- **Picking subtitles reset the sound track to the first one** with subtitles on "for all channels" (GitHub #137).
- **"Match TV refresh rate" never switched with tunneling on** for streams that don't state their frame rate (most MPEG-TS
  channels): Tiviate now counts the frames shown to find it (discussion #121).
- **The "New" mark broke into one letter per line** in a tight row (GitHub #97).

### Improved
- **Easier to read**: times, descriptions and past programmes in a brighter colour, past programmes no longer faded, and the info
  banner dark behind all its text instead of fading out under the channel name (Reddit).
- **Programmes booked to record have a red dot in the TV guide**, so they aren't booked twice (Reddit).
- **Recordings in the player's options** (once there are any), next to Movies & Series, which now has its own icon (Reddit).
- **Record after the end: 45 and 90 minutes** too, for sports that run long (Reddit).
- **Search**: the channel playing has the green bars, and what's on now has its progress bar (GitHub #124).
- **Home screen rows on Fire TV** with launchers that show them, such as Projectivy (discussion #133).
- **Audio, subtitle and quality picks find their track by what it is**, not its place in a list that may have changed while the
  picker was open. Contributed by @rodvieirasilva (#135).

## 0.9.6 — 2026-12-16

### Fixed
- **Live TV froze while the sound played on** with some boxes' own video decoder (Reddit and report #240, Google TV
  Streamer): when no new picture comes for six seconds while the sound plays, Tiviate switches to the software video
  decoder by itself and carries on (the same as "Prefer software video decoder"), and the report says so.
- **The sound track picked on a channel is remembered for it** too, like the subtitles in 0.9.5 (GitHub #134, zlxyc).
- **The archive of "append" playlists asked a wrong address** when the channel's link had no query: `manifest.mpd&offset=…`
  instead of `manifest.mpd?offset=…`, which servers refused (report #232).
- **Playback stopped with "Detaching surface timed out"** on slower boxes as the picture moved between the guide's preview and
  fullscreen, in the archive and live (report #237, Vontar X3): the player now waits for the box.
- **The phone guide could close Tiviate** when the channel list emptied (a playlist update) while it was finding the channel
  playing (report #231).

### Improved
- **Movies & Series in the player's options** (after Exit), so it is one press away also with the TV guide turned off
  (discussion #15).
- **Settings → Appearance → "Solid black info bar"**: the info bar on solid black instead of a fade over the picture
  (Reddit).
- **Phones, Back at the first screen while the sound plays on in the background** leaves Tiviate as Home does, instead of
  closing it: coming back no longer starts the stream again (GitHub #115).
- **Match TV refresh rate**: the setting's text says what it does, 50 Hz for 25 or 50 fps and 60 Hz for 30 or 60 fps
  (discussion #121).

## 0.9.5 — 2026-12-16

### Fixed
- **Channels that said "Your provider denied access" or "This channel's protection couldn't be unlocked" while other
  players showed them.** Tiviate now reads playlists the way those players do:
  - request headers from `#EXTHTTP:{"cookie":…}` lines, from Kodi's `link|Cookie=…&User-Agent=…`, and from Kodi's
    `stream_headers` / `manifest_headers`, sent with every request for the channel (stream, pieces, licence, multi-view,
    recording);
  - cookies a server sets are sent back to it while Tiviate is open;
  - a DASH manifest reached with a token in its address passes the token on to its pieces (`manifest.mpd?token=…`
    links that stayed black, GitHub #127);
  - ClearKey licence servers that answer with plain `kid:key`, `{"kid":"key"}` or base64 keys, or take only a GET.
- **The remote froze while a very big guide updated** on slower TVs (GitHub #130, TCL Android 9): the guide is now read
  at background priority with short pauses, so the screen keeps answering; the update takes a few seconds longer.
- **Subtitles picked on a channel are remembered for it** (a language, or Off) and come back when you return, whatever
  "Enable subtitles on all channels" says (GitHub #126, zlxyc).

### Improved
- **Channel list with the small video window**: the columns are shares of the screen, so on every TV the third column
  holds the whole video window with the full description under it (discussion #121's sketch; GitHub #127).
- **Right on a programme beside the channel list** opens its whole description, picture and times (GitHub #127).
- **TV guide**: the description at the top uses all the room there is instead of four lines (discussion #132).
- **Search**: each channel found shows what's on now (GitHub #124, trmdi).
- **Match TV refresh rate**: the report now says the channel's frame rate, the screen's mode, the modes on offer and the
  one picked (discussion #121).

## 0.9.4 — 2026-12-16

### Fixed
- **Full HD channels looping**: a channel started for a moment, then loaded again every 20 to 40 seconds, with no
  error, while other players showed it fine (report #234, gilvicentefc). Its server gives the live stream a made-up
  length, and the player went to that "end" to measure the stream, on a second connection that never brought the
  picture. Live channels are now read as they come, as other players do; films, recordings and the archive keep
  their length for seeking. A stream stuck loading is now written in the report too.

## 0.9.3 — 2026-12-16

### New
- **Stalker portals: Movies & Series.** A portal's films and series now load into Movies & Series, in the portal's
  groups, as for an Xtream login; series open on their seasons and episodes, and everything plays through a fresh link
  from the portal (GitHub #108, kidkanjas). Series that older portals list among their films show as series too.
- **Stalker portals: the archive.** Channels with an archive on the portal (tv_archive) can play aired programmes, from
  the TV guide or with Left, through the portal's own guide (GitHub #111).

### Fixed
- **Phone guide: a sideways drag turned into scrolling** when the finger drifted up or down. Which way a drag goes is
  now decided at its start, and a sideways one stays sideways (GitHub #123, trmdi).

### Improved
- **The player's channel list with the preview window**: the programme's description goes under the video, whole,
  instead of four lines at the foot of the programmes (discussion #121, puxxi2003).
- **Multi-view, one big and three small**: hold OK on a small picture (double tap or long press on a touch screen) to
  make it the big one (discussion #122, AlexYangYH).

## 0.9.2 — 2026-12-15

### A new look on TV
- **TV guide**: each show says how long is left (or "Starts in 7 min") and when it ends, with the episode and a "New"
  mark; the time now in a bubble over its line; moving bars on the channel playing; a channel without a guide is one
  quiet row ("No guide · OK plays the channel"). Shows can be coloured by genre (Settings → Appearance, off by default).
  Shows too short for a name are joined into one tile ("+3"), and a time label is shown whole or not at all.
- **OK on a show still to come** offers Remind me, Record and Watch now. The long-press options are grouped in panels.
- **Search**, **Sports** (the day, "Live events only" and the leagues on the left, the big game beside the preview on
  top, the games by state below, placeholders while loading) and **Radar** (the kinds with how many shows each has, a
  timeline with a Now line that opens on what just started, the show's details on the right).
- **Movies & Series**: film and series pages with the poster, the facts, the story and the credits; Play goes on where
  you stopped ("Resume from 12:40 · S1 E3"); seasons as tabs and episodes as cards; "More like this" from the same group.
- **The player's channel list**: the groups with icons and counts as in the guide, on solid panels; the programme on
  now marked in a channel's list.
- **Add playlist**, **Settings** and the **welcome screen** redesigned.

### Phones
- **Live**: the playlist first in the row under the video, and a channel search right there (the video keeps playing).
- **TV guide**: one straight line for the time now; short shows joined; one short line under each title; an hour on
  screen by default (Settings → TV guide changes it); the Now button only once now is out of view.
- **Movies & Series**: a carousel that no longer shakes the page and shows the whole poster; "Show all ›" beside each
  row; new film and series pages with Play across the width.
- **The tabs stay on Search and Settings.** Settings pages scroll under a small title bar, and a long value no longer
  squeezes the setting's name.
- **Add playlist**: the button stays at the bottom within reach; rarely used fields fold under "Advanced".

### Fixed
- **The phone guide's first tiles shook while dragging** (GitHub #89).
- **The guide's top area**: a programme's picture ran over its title and description on some screens; the picture now only
  shows where the text keeps its room (GitHub #113).
- **On phones, Back, Save or Cancel on a playlist's edit page went to the top of Settings**; it now returns to Playlists (GitHub #116).
- **Channels from iptv-org playlists found no guide**: their ids carry the feed ("arte.de@SD") and guides write "ARTE.de"; they now match (GitHub #114).
- **Catch-up showed the programme on air now** in the info bar and under the phone's video; it shows the one being watched (reports #229).
- **Device sync emptied the guide** on the other TV when the playlists differed: it now loads the guide again after the
  channels, and a TV waking from sleep checks for an old guide as Tiviate does at start (Reddit, n8th8n).
- **Films could play stretched** with no way to fix it: the film player has a Display button (Fit, Stretch, Fill screen…),
  kept apart from live TV's (Reddit, n8th8n).
- **Back from a search result** puts the focus on that result again, not in the search box (Reddit, n8th8n).
- **"Two-line channel names"** now also works in the TV guide (Reddit, Habsforthewin).
- **Reorder on phones**: a picked group or channel goes to the top or the bottom in one tap (Reddit, opolanin26).
- **Radar**: after choosing a kind, Right goes to its newest show that started.
- **A car screen's system bar covered the video and the menu** (a bar that can't be hidden, at the top): Tiviate now
  keeps clear of it on such screens (GitHub #120).
- **New setting**: Settings → Appearance → "Show video and sound details" hides the resolution and sound badges in the
  info bar (Reddit, Fickle_Orange_1787).
- **After switching playlists** the guide's top showed the last playlist's programme.
- **Left onto the show on air** now brings the guide back to now.
- **Back** with "Download season" or a text box open left the page; Back now also closes "Who's watching?".
- **Focus rings cut off** at the edges of lists and dialogs.
- **Search or Sports → full screen → Back** opens the guide on the playing channel's group.
- **"The episodes couldn't be loaded"** after a series page loaded twice.
- **A playlist named "… guide"** no longer gets "guide" twice in its guide's name.
- **Another player** (Settings → Playback): the one you pick is remembered.

## 0.9.1 — 2026-12-14

### Fixed
- **Blank space in the TV guide** (GitHub #98, and the owner's TV): a programme longer than the time on screen (a film
  that began earlier) was cut short, leaving the rest of its row empty. It now runs to its real end, on TVs and phones.
- **Same-Wi-Fi sync always failed** (GitHub #104; Reddit): "NetworkOnMainThreadException". Sync now talks to the other
  device in the background.
- **A crash on some ".m3u8" links** (report #178): a link that streams video instead of a list filled the memory; it is
  now played as a stream, and a list is never read past 2 MB.
- **The archive of channels whose link carries a token** (GitHub #103): with `catchup="append"` the archive's part was
  added with a second "?", which the server refused; it now goes on with "&".
- **Down on the "Unavailable" card** (GitHub #100) no longer slips to the options behind it.
- **An extra guide link typed and then "Update guide now"** (GitHub #106) is now added instead of lost.
- **The programmes beside the channel list** (GitHub #84) now show on boxes that call themselves tablets.
- **Back from a film or series opened from Search** (Reddit) comes back to the results, not an empty search.
- **Back in Movies & Series** (Reddit, dberthia) keeps the grid's sort and place.
- **Hidden groups no longer show in Reorder** (Reddit), for TV groups and for Movies & Series.
- **Programme pictures** (GitHub #97) show whole instead of cropped, and are never bigger than the video beside them
  (GitHub #102, with the smaller preview).
- **Radar's focused button** is no longer cut off at the top.

### Added
- **Smooth scrolling in the phone's TV guide** (GitHub #89): it follows the finger instead of jumping 2 minutes at a
  time, with the times on the half hours. **Time shown in the guide** (Settings → TV guide, phones and tablets): less
  time on screen makes each programme wider.
- **A Live button on the progress bar** (Sofiane): after rewinding live TV or from the archive, on phones and tablets;
  on a TV, Options → Back to live now also shows after rewinding.
- **Reminders that switch channel** (GitHub #94): Settings → TV guide → "Switch to the channel when it starts". The
  reminder counts down and, if nobody answers, plays the channel when the programme starts.
- **Global favorites in your own order** (email, Juan Carlos): long press → Reorder channels arranges favourites of
  several playlists in one list.
- **A filter in Manage groups** (Reddit, dberthia): type part of a name; Hide all, Show all and Invert then act on the
  groups it shows (for example every group of one language).
- **TV guide font size** (Reddit, dberthia): the guide's text apart from the rest of the app (Settings → Appearance).
- **Multi-view: two pictures side by side** (Reddit, dberthia), besides four equal and one big with three small.
- **Stalker portals with a username and password** (GitHub #109): two optional fields in the portal form.
- **The picture quality on the guide's preview** (discussion #107): 720p, 1080p, 4K.
- **Reload in Option cards** (GitHub #84), so it can be ordered and hidden like the others.
- **"Last channel"**: the option that goes back to the channel watched before is no longer called "Previous channel"
  (Reddit, dberthia).
- **No frame behind channel logos** once a logo has loaded (Sofiane).

## 0.9.0 — 2026-12-11

### Fixed
- **A playlist stuck on "Connecting to your provider", and playlists that couldn't be deleted** (GitHub #90): a big TV
  guide still downloading held up loading and deleting every playlist; guides, playlists and films now load side by
  side, and Delete no longer waits for a load that hangs.
- **HD channels that never opened** (TOX3, report #166): their HLS playlist describes other tracks than the stream has;
  Tiviate now reads the stream itself instead of trying a link form the provider refuses.
- **Channels with MPEG Layer 2 sound** (GitHub #88, Fire TV Stick 4K Max): when the box's own sound decoder fails,
  Tiviate plays the channel again with its software decoder.
- **Leaving the app while a channel loads** (GitHub #86): back in Tiviate, the channel plays again instead of "Tap a
  channel".
- **Same-Wi-Fi sync** (GitHub #92): it says why it failed (wrong code, or the other device didn't answer), and works
  when the network gives the other device an IPv6 address.
- **Backups on TVs without a Download folder** (GitHub #92, Dune): saved in Documents/Tiviate, which a file manager opens,
  instead of Tiviate's own hidden folder.
- **A playlist file on a USB drive** (report #162, Android 9): the drives are listed in the file browser once storage
  access is allowed.
- **The TV guide while scrolling** (GitHub #89): titles no longer re-wrap on every frame, and slivers too narrow for a
  title show no lone "…".

### Added
- **Reload** (GitHub #87): in the player's options, over the video on phones, and for a remote button: a frozen stream
  starts again without zapping away.
- **Largest text** (discussion #20): Settings → Appearance → Font size → Largest, with taller TV guide rows.
- **Start times in the phone's TV guide** (GitHub #89), under each title.
- **Manage Favorites from Global favorites**: moves the favourites of the channel's playlist.
- **Car steering-wheel Next/Previous through Android Auto** (GitHub #76, PR #91 by slzn): the media buttons session now
  has a title, which Android Auto needs.

## 0.8.9 — 2026-12-11

### Added
- **Playlists as sections in the groups** (Reddit, LAUNCHdano): with several playlists, the groups start with **All
  playlists** (Global favorites and **Recent from all playlists**), then each playlist as a section: the one in use open
  with its groups, the others closed (OK switches to one). OK on the open one closes it, and opens it again. In the TV
  guide, the player's channel list and the phone's Groups sheet; Settings → Appearance can turn it off.
- **The channel's programmes beside the channel list** (GitHub #83, #84; TV): Right goes to them, with what the channel
  aired (when its archive has it) above what's on now and later. OK plays an aired one from the archive, the one on now,
  or sets a reminder for a later one; Left or Back returns to the channel. Settings → Appearance can turn it off.
- **Search looks in every playlist** (Reddit, n8th8n): channels, programmes, films and series of the other enabled
  playlists come after the one in use, with the playlist's name.
- **Movies & Series from the playlist that has them** (n8th8n): live TV from an M3U link and films from an Xtream
  account beside it now work together.
- **Series in the phone's bottom bar** (report #159), next to Movies.
- **Lock groups in Movies & Series** (Reddit, WillingObscurity): Manage groups → Lock groups; their films and series
  ask for the PIN.
- **The TV guide stays in the player's options with the guide turned off** (Reddit, Vincenz-G), when the playlist has
  one; Right and Back keep their guide-less ways.
- **Films and series point to TMDB**: without a key, the details say what a free TMDB key adds (descriptions, pictures,
  cast) and open Settings → API keys.

- **Phones: Manage groups from the Groups list** (Reddit, opolanin26), to put them in order quickly.
- **Backup server addresses** for Xtream accounts (Add/Edit playlist): when the server doesn't answer, Tiviate tries the
  provider's other addresses, for the playlist's update and for a channel that can't connect; the one that answers
  becomes the server.
- **Record series**: hold OK on a programme (Menu in the guide) → Record series, every airing or skipping repeats; the
  show's coming airings on that channel are booked as the guide lists them.
- **Download a whole season**, now or tonight at 2:00, one episode after another (Settings → Recording → downloads on).
- **Mark season watched**, and **Episodes** in the film/episode player to jump to any episode.
- **Goal alerts for my teams** (Settings → Sports, with scores on): while Tiviate is open, a goal of a team you follow
  (football, hockey) shows for a few seconds.
- **A PIN on a grown-up profile** (Settings → Profiles → a profile → Ask for the PIN).
- **"New" on first showings** in the guide, when the guide marks them (XMLTV `<new/>`).
- **Test builds** (Settings → About): early versions with the newest fixes, before the release.
- **Multi-view**: the layout (one big and three small, or four equal) from a tile's OK menu.
- **Tidier Settings** (discussion #83): Playback's options under Picture and sound, Live TV and the archive, Films and
  series and More; the rarely needed ones folded under Advanced. In Appearance, App icon and Clock fold away.

### Fixed
- **The picture stretched for a moment when changing channels** on phones wider than 16:9 (Reddit, alex-young5808).
- **The update prompt's Install sat under the phone's Android buttons** (Reddit, gilvicentefc), and so could the PIN pad
  and other popups drawn over every screen.

## 0.8.8 — 2026-12-11

### Fixed
- **Crashes in 0.8.7** (reports): restoring a backup from a file on a Fire TV (it has no file picker; Tiviate now says
  so), the volume swipe on an Android 17 Samsung, and a list scrolling to the open group on a Huawei phone.
- **"Back to live" left the remote doing nothing** (#82): the focus now goes to Play/Pause.
- **HD channels without sound** (TOX3 box): when an HLS playlist names only its video, Tiviate reads the stream itself
  once and finds the sound.
- **A playlist file on a USB drive** (report #154): Add playlist → Local file has **Browse folders (USB drives)**, and
  the folder browser reaches the drives.
- **The device's storage after a TV guide update** (discussion #50): the database's log is cut back after each update.

### Added
- **Left on a channel with an archive opens what it aired** (reports #154 #155, as in TiviMate): with Settings → Remote
  control → "Left goes back to aired programmes" on, also in the channel list; hold Left for the groups.
- **Holding Left/Right in an archive goes faster** (#81): the set skip, then a minute, then five minutes at a time.
- **Brightness and volume swipes in films and episodes** (phones), as on live TV.
- **Phones: Groups** (report #151): a button before Favorites opens every group as a list, one under the other, with a
  search at the top, for playlists with hundreds of groups; the row of chips stays.

## 0.8.7 — 2026-12-10

### Added
- **Sync between devices** (Settings → Sync; Reddit): your playlists, favorites, groups, watch progress and settings
  stay the same on your devices, without an account with us. Four ways: **the same Wi-Fi** (no server: pick the other
  device and type the code it shows), **your own Google Drive** (a hidden folder only Tiviate sees; it needs your own
  free key, see docs/API_KEYS.md), **WebDAV** (Nextcloud, ownCloud, a NAS) or **a folder** another app keeps the same
  (Syncthing, Dropbox, a USB drive). It syncs by itself when the app opens and when you leave it, or with Sync now.
  What changed on one device goes to the other; a change on each device to different things (a favorite here, a
  setting there) keeps both; two set-up devices syncing for the first time ask which setup to keep. Where each device
  is (its last channel and group, its profile, its folders) stays its own.
- **A clock after a channel's name** in the channel list and the TV guide when it has an archive (report #149).
- **Channel counts beside the groups can be turned off** (Settings → Appearance; Reddit).

### Fixed
- **Car screens and other touch screens in the TV layout** (#79): tapping the group's name above the channel list (now
  with a back arrow) opens the groups, as Left does on a remote.
- **Phones: Record in a programme's details** recorded nothing when the sheet closed straight away; it now records, and
  the button then offers Cancel recording.
- **Stalker portals**: the logs show the shape of the stream link a portal gives (its server and form, nothing
  personal), to find out why some portals' streams don't start (report #150).

## 0.8.6 — 2026-12-10

### Added
- **Switch playlists from the home screen** (#70): with two or more playlists, the TV's side menu (Left, Left in the TV
  guide) starts with the playlist's name, and OK lists them to pick another; on phones the row of groups starts with it.
- **Radar** (#77): what started in the last half hour and what starts in the next two hours, across your channels, from
  your TV guide; pick a kind (Sports, Movies, Series, News, Kids, Documentaries) or see all. OK plays what's on, or sets a
  reminder for what's coming. In the side menu (TV) and on the Search page (phones), when the playlist has a guide.
- **Movies & Series groups in your own order** (Reddit): Manage groups → Reorder groups (Reset order puts the provider's
  back); backups keep it.
- **Sports: your provider's event channels** (Reddit): channels of "LIVE EVENTS" or "PPV" groups named after their game
  show under **Events** (idle ones such as "PPV 07" or "NO EVENT" are left out), and **Live events only** leaves out the
  games that start later.

## 0.8.5 — 2026-12-10

### Fixed
- **Picture froze while the sound went on** on Android 14 TVs that switch their refresh rate by themselves (QMS, e.g.
  Google TV Streamer; Reddit): Tiviate asks the TV for the video's frame rate only with Settings → Playback → Match
  refresh rate on.
- **An empty group trapped the remote** (Reddit): in an empty group (Catch-up without archives, Favorites before the
  first one), Left and OK lead back to the groups. Catch-up only shows when a channel has an archive, and a saved empty
  Catch-up group opens on All channels.
- **Phones, "This channel"**: tapping the programme on now of the channel playing shows its details (#72).
- **Phones held upright**: the status bar (clock, battery) stays visible; fullscreen video still hides it (#73; Settings
  → Playback to turn it off).
- **Phones: brightness and volume swipes** follow the finger smoothly, show their own level and are on by default (in
  Settings → Playback; reports #137 #139 #143).
- **TV guide**: rows are sized so the last one isn't cut in half (discussion #78).
- **"Show playlist and group name"** also shows on phones: in the options and above the channels.
- **Stalker portals whose stream server cut every connection** (reports #135 #136; they played in TiviMate): a portal's
  stream now goes out with the MAG box's details (its model, the MAC and the portal), as a MAG box sends them.
- **Sports**: the empty space beside the preview shows the highlighted game: channel, time and description (Reddit).

### Added
- **Loop lists** (Settings → Remote control, on): Down on the last channel or TV guide row goes back to the first, and
  the channel list and the option cards also go round the other way (Reddit, a viewer's email).
- **OK shows the info bar** (Settings → Remote control): OK shows what's on and the bar hides by itself (a viewer's email).
- **Media buttons change channel** (Settings → Remote control, off by default): Next and Previous on headphones, Bluetooth
  remotes and car steering wheels switch channels (#76).
- **Screen off** option card: the picture goes black and the sound goes on, for music channels; any button brings it back
  (Reddit).
- **Stalker portals: serial number and device ID** for portals that check them (Reddit).
- **The channel list shows what's on later** on the highlighted channel, under now and next (a viewer's email).
- **Delete a backup** from Settings → Other (Reddit), and **Clear history** in the Recent group's menu.
- **American English**: "program", "favorite" and "color" on devices set to English (US) (Reddit).

## 0.8.4 — 2026-12-08

### Fixed
- **A channel with an rtsp:// link closed Tiviate** (crash report): such channels now play. A link of a kind Tiviate
  can't play shows "This device can't play this channel" instead of closing the app.
- **Search**: Down goes through every channel found, moving on to the next column by itself (Right still jumps a column;
  #52).
- **"Play the last channel when Tiviate opens"** played the playlist's first channel when the last one was a favourite
  from another playlist; it plays that channel again (#70).
- **Multi-view**: Back in a tile's channel list goes up to the playlist's groups (with their channel counts), then to your
  playlists, so a channel from another playlist is quick to find (Reddit).

### Added
- **Speed for archive programmes**: a Speed card in the options while watching from the archive, and 1.1×, 1.15× and
  1.2× steps for films, episodes and the archive (a viewer's email).
- **Backups carry more**: where you stopped in films and episodes, watched marks, and each title's sound and subtitle
  choice, as well as everything they had before.
- Reports say more when a channel won't start (the server it tried to reach), to fix Stalker portals that don't play.

## 0.8.3 — 2026-12-07

### Added
- **Turn with the device, even with auto-rotate off** (phones, Settings → Playback, off by default; discussion #69):
  sideways goes fullscreen and upright brings back the list and the TV guide, whatever the rotation lock says.
- **Show Sports** (Settings → Sports, on by default): off takes Sports out of the menus and the games out of an empty
  Search, for viewers who don't watch any (Reddit).
- **Send a report to the developer** has an optional "How can I reach you?" box, so the developer can answer.

### Fixed
- **Stalker portals: channels loaded but wouldn't play** on portals whose stream servers only serve MAG boxes:
  a portal channel's stream now goes out as the MAG box the portal knows, unless the playlist sets its own User-Agent
  (Reddit).
- **Phones: turning the phone in Settings** jumped back to General; the open section stays open.
- **TV dialogs**: an empty text box is visible before you type in it.

## 0.8.2 — 2026-12-07

### Fixed
- **Search showed "Nothing found" for up to 15 seconds** on TVs with big TV guides (#52): channels now show at once,
  the guide's programmes follow, it says "Searching…" meanwhile, and the guide is read once instead of three times.
  The archive part of the results now lists a programme's latest airings first.
- **Back up now failed on some TVs** with "Unknown URL content://media/external/downloads": those TVs don't let apps
  save in Download, so the backup goes to Tiviate's own folder, says so, and is offered for Restore (Reddit).
- **Settings**: Left from a section's settings returns to that section, not the one beside it (Reddit).
- **Organise from your phone on TVs**: the panel opened below the screen and Down couldn't reach its code; it now
  scrolls into view (Reddit).
- **Settings with the channel playing** opens in one go: the switches no longer flip as it opens and the picture no
  longer shows through for a moment (Reddit).
- **An archive the server ignores** (Markíza, #31): when a channel's server answers an archive request with live TV,
  Tiviate tries the programme's next link, then plays the channel live and says there's no archive for it.
- **Phones: Send a report to the developer** opened a see-through sliver of a sheet; it opens the whole sheet.
- **Rewind live TV made some channels silent**: a channel that sends its sound as separate audio lists (HD sports
  channels with several languages) was kept without them, so it had no sound and no language to pick. Such a channel
  now plays as usual, with its sound and languages (TOX3 reports). A recording of one is refused with the reason
  instead of being saved without sound.
- **A channel that stopped for a moment**: when a channel that was playing answers "not found" for a few seconds,
  Tiviate keeps reconnecting for about 30 seconds instead of 4 before it shows the error (TOX3 report).
- **Send logs**: the share screen can show the log's preview again.

### Added
- **Back in the TV guide returns to the channel** (Settings → General, off by default; #63): Back then goes between
  the channel and the TV guide, and Exit Tiviate in the options leaves the app.
- **Air mouse and other pointers on TV boxes** (TOX3 report): in the TV guide a click picks a programme and a second
  click plays it, dragging moves through time, and the TV guide / This channel tabs and that list take clicks; a click
  on a text field (playlist address, login, Search) starts typing.
- **Reports say what played**: the tracks of each channel (codec, channels, language, which one plays, which the
  device can't play), the audio picked, and the settings that change the sound, so one report shows why a channel is
  silent.

## 0.8.1 — 2026-12-07

Fixes from the first crash reports sent by Tiviate itself (113 reports in two days).

### Fixed
- **Holding Up or Down in the TV guide closed Tiviate** when the group had no channels (an empty Favorites, the
  Catch-up group with no archive channels) or was still loading. This one crash was 95 of the 106 crash reports.
- **Rewind live TV closed Tiviate** on channels that send stream tables longer than their packet (Xiaomi MiTV, AZW
  GTKing and others); such a table is now skipped.
- A very long channel list (9,000+ channels) could close Tiviate while the guide updated; the list is now read in one go.
- A full device no longer closes Tiviate when a setting can't be saved.
- An empty crash record no longer sends a crash report with nothing in it.
- **Tunneled playback**: changing the audio or video track no longer breaks playback; the stream restarts where it
  was with the new track (Reddit).
- **Back up now** said "Couldn't read this backup" when saving failed; it now says it couldn't save, and why (Reddit).
- **Search on TVs**: the field filled the whole screen in 0.8.0 and hid the results; it's one line again (#52).
- **The question after a crash** (and other choice dialogs) keeps the remote on slow TVs, where the guide behind it
  could take the focus and leave nothing highlighted (#67).
- **Exit Tiviate** is in the options on every screen size: a car box with a small screen counted as a phone and only
  had Exit fullscreen (discussion #43).
- Phones: opening on the playing channel scrolls on the screen's own thread (#68, thanks @yuxi1989).

### Added
- **Recent channels in the options**: after **Previous channel**, up to three cards for the channels you watched before
  it. They show, hide and move with Previous channel in **Settings → Remote control → Option cards** (Reddit).

## 0.8.0 — 2026-12-05

### Added
- **Send a report to the developer** (Settings → About): what happened, in your words, goes to the developer with
  Tiviate's own recent events, so problems can be fixed without attaching logs. After a crash, the same choice is
  offered. **Send crash and problem reports automatically** (off until you turn it on) sends crashes, and problems
  Tiviate notices itself (a stream it can't decode, a broken search index; at most one a day), without asking. What a
  report holds and where it goes: [PRIVACY.md](PRIVACY.md). The relay that files reports is in `report-relay/`.
- **Closed captions (CC)** on live channels: captions carried inside the video are offered in **Subtitles** even when
  the stream doesn't announce them. They stay off until chosen (**Turn on for all channels** keeps them on) (Reddit).
- **Smaller video preview in the TV guide** (Settings → Appearance): more channels and programmes in view (Reddit).
- **Turn off a TV guide source** (Settings → TV guide): a playlist's own guide can be turned off, so the guide you
  added is used for its channels instead (#54).
- **Number every group 1, 2, 3…** (Settings → Playlists): each group counts its channels from 1 in the list, the TV
  guide and the channel banner, and the number keys pick from the group you are in (discussion #56).
- From @yuxi1989's pull requests:
  - **Catch-up badge**: watching from the archive, a small "Catch-up" in the corner says it isn't live (#59).
  - **Brightness and volume gestures** for phones and tablets (Settings → Playback, off until turned on): swipe up
    or down at the left edge for brightness, at the right edge for volume (#60).
  - **Phone**: the TV guide and the channel list open on the playing channel (#61, #62).
  - **Search**: on phones the field is visible again (it sat under the keyboard), with a clear button and a Search
    key (#64); a channel's repeats fold into one result when they play as its sources (#65); a note says when the
    matches stop at 50 (#66).

### Fixed
- **Back in the TV guide opened while watching** (Right, the Guide key or the Archive card) returns to the video
  instead of asking to exit; backing out of the video into the guide still leaves with two Backs (#63).
- **Subtitles** on a channel without any say so, instead of showing a lone "Off" (Reddit).
- **Archive**: when the first link for a programme is refused (HTTP 403, a server that can't be reached), Tiviate tries
  the programme's other links before giving up; before, a refusal stopped there (#31).
- **Catch-up**: the "on now" progress line no longer shows next to the archive's seek bar (#57), and an archive link
  with `playseek=` is no longer swapped to `.ts`, which some servers refuse (#58).

## 0.7.9 — 2026-12-05

### Fixed
- **Archive closed Tiviate on Android 7 boxes** (Amlogic TX9S, Formuler Z8 Pro): the archive links and the seek bar
  used `java.time`, which Android only has from version 8. They use Android 7's own time classes now. The same went
  for **ClearKey** channels (`java.util.Base64`). A test now fails if app code uses either again (#55).

## 0.7.8 — 2026-12-05

### Added
- **Organise from your phone** takes a **Stalker portal** too (portal address and MAC address): before, the phone page had
  only Xtream Codes and M3U, so a portal never reached the TV (Reddit).

### Fixed
- **Remote buttons**: Back in a button's press list went to Settings instead of one step back; Left took the focus out
  of the list (in every list dialog on a TV, now kept in the list); and the channel stopped there although **Keep the
  channel playing in Settings** was on (it now covers Remote buttons, Option cards and the group managers too) (Reddit).
- **Multi-view**: a tile the device can't decode (a TV box often plays one or two pictures at once) says so instead of
  "connection limit?", and the event log names the reason (Reddit).

## 0.7.7 — 2026-12-04

### Added
- **Left/Right skip in the archive**: watching a programme from the archive, Left and Right jump back and ahead (the
  channel list and TV guide are in the options). How far: **Settings → Playback → Skip with Left/Right in the archive**,
  5 s to 5 min; the remote's rewind and fast-forward keys use it too (#53).
- **Movies & Series**: Left (also on the Movies tab) opens the menu (Search, TV, Sports, Movies & Series, Recordings,
  Settings) beside the groups, as in the TV guide; Back from Movies & Series returns to that menu, and a remote button
  can open Movies & Series (Settings → Remote buttons). From a viewer's email.
- **Tiviate keeps its own event log** for bug reports: what played, the archive links it tried and the servers'
  answers, playlist and guide updates, errors (logins and links taken out). **Send logs** includes it: a phone's system
  log kept only minutes of other apps' noise (#31).
- **Send a report to the developer** (Settings → About) and a question after a crash, with an opt-in **Send crash
  reports automatically**; reports go through a small open relay (`report-relay/`) to the developer's private reports.
  Shown once the relay is running. What a report holds: [PRIVACY.md](PRIVACY.md).

### Changed
- **On by default** (most viewers never open Settings): favourite channels first in search, the Catch-up group, tidier
  channel names, matching guides more loosely, the best quality first in Sports, Continue watching on the Android TV
  home screen, the Speed and Download buttons for films and episodes. Earlier installs get them once; turn any off in
  Settings.

### Fixed
- **Search** found nothing for a channel that was there (a TV searching "ТНТ"): when the search index misses channels
  whose names match, it is built again and the search runs once more (#52).
- **TV guide**: a guide that spells a channel's id with other capitals in its programmes than in its channel list
  (common in guides merged from several files) showed no programmes for that channel, although it was linked
  (discussion #19).

## 0.7.6 — 2026-12-04

### Changed
- **Search** shows the channels found in columns of three instead of one long row, so a TV screen shows many more at
  once (#46).

### Fixed
- **Archive on EDEM links** (`/iptv/<token>/<id>/index.m3u8` with `tvg-rec`) played live TV: the server answers other
  archive file names with the live stream, so its own `?utc=` form is now tried first (#47).
- **A device whose clock isn't set** (one TV said March 2007) no longer empties the TV guide with an update: the guide
  stays as it is, and Settings → TV guide says the date is wrong (#51).
- **Send logs** now names each archive link tried and what the server answered, by file name and times only (no server
  address or login), to find why an archive doesn't play (#31).

## 0.7.5 — 2026-12-04

### Added
- **Sort favorites** (Settings → Playlists): My order, Name or Number (r/Tiviate).
- **Number favorites 1, 2, 3…** (Settings → Playlists, off by default): in Favorites the list counts from 1 and the
  remote's number keys pick from it (r/Tiviate).

### Changed
- **Moving through the groups** (channel list and TV guide) is smooth: a group's channels load once you stop on it for a
  moment, not for every group on the way; Right or OK loads it at once.
- **Sports**: the preview names its channel, and OK on it, or a second OK on the game playing, goes fullscreen; from
  Sports opened in the guide it went back to the guide.
- Phones: **one tap on the video opens the full menu** with the programme on now, Channels, TV guide and a new
  **Exit fullscreen** card, instead of a small row of buttons first (#48).
- TVs: the options open with **Channels, TV guide and a new Exit Tiviate card** in view (the row no longer starts
  scrolled past them); Exit also gives touch screens in the TV layout a way out (#48, discussion #43).
- **Update guide now** shows how far it is (a percentage, or the programmes read so far) and keeps showing it when you
  leave Settings and come back, instead of offering to start another update (#44).

### Fixed
- Turning on **Match guides more loosely** or **Match guides by channel id only** no longer closes Tiviate (#50).
- **Restoring a backup** no longer waits for every guide to download: the channels come back, the screens restart, and
  the guides and Movies & Series load in the background. Back closes the restore question on a TV, a restore cut short
  loads the playlists at the next start, and reopening Tiviate from Recents no longer asks again (#45).
- **Movies & Series**: a focused poster no longer pushes its row's name under the featured title (#49).
- Rows of cards (Movies & Series, Sports, Search, film and person pages) no longer cut off the edge of the focused card.
- Android 9 TVs (Fire TV, Mi Box): a series with very many episodes no longer fails to show where you stopped in them
  (found on a TV emulator: that Android's database takes at most 999 values in one query).

## 0.7.4 — 2026-12-03

Everything new is **off until you turn it on** in Settings (or is a new choice in a menu), so nothing changes by itself.

### Added
- **Profiles** (Settings → Profiles): each person's own favourites, recent channels, Continue watching, My list and
  followed teams; *Who's watching?* when Tiviate starts and from the side menu. A **kids profile** shows only the
  groups you choose, everywhere, and needs the PIN to leave it or to open anything but live TV, the guide, Search
  and Sports.
- **Rewind live TV** on any channel (Settings → Playback; keep 15, 30, 60 or 120 minutes): Tiviate keeps the stream
  on the device while you watch, so you can pause and go back even where the provider has no archive.
- **Organise from your phone** (Settings → Playlists): hide, rename and move groups and channels, favourite channels
  and add a guide link from a phone on the same Wi-Fi with the TV's code; **copy the setup to another TV** (backup
  to the phone, restore there).
- **Downloads** (Settings → Recording): films and episodes, kept and played with the recordings; a stopped download
  goes on where it stopped.
- **Sports**: **best quality first** (4K, FHD, HD, SD by the names), **spoiler-free scores** (all games or the teams
  you follow), **Game details** (hold OK: goals and cards, line-ups, form, the league table), a **preview** of a live
  game while you choose, **Watch in multi-view**; **rugby**, **golf**, **NASCAR**, football's **lower divisions,
  cups and international tournaments** (pick them in Settings → Sports).
- **Multi-view: one big and three small**, with *Make main picture*.
- **Speed button** for films and episodes (0.5× to 2×).
- **Recording padding**: start early and end late by the minutes you choose (1 and 2 by default, as before).
- **Your own channel numbers** (hold OK → Change number): a taken number swaps, the number keys use them, and they
  stay through playlist updates and in backups.
- **Catch-up group** with every channel that has an archive; **Continue watching** in the Android TV home screen's
  Watch Next row.
- **Tidier channel names** (styled letters made plain, separator rows hidden), **match guides more loosely**, **guide
  time per channel**, *No guide* and what's on now in *Assign guide*, **Choose countries**, **What to load** per
  account (Live TV, Movies, Series).
- A **recovery word** for a forgotten parental PIN; a **crash report** kept for the next start (logins taken out, sent
  only if you choose).
- **Held Up/Down** scrolls the channel list and the guide smoothly, faster the longer it is held, and stops when you let
  go (yuxi1989, #35).
- Long programme titles wrap onto up to three lines in the guide's *This channel* list (#33).
- **Match guides by channel id only** (Settings → Playlists, off): for a guide made for your list, a channel gets a guide
  only by its `tvg-id`, never by its name (#19).
- **Try catch-up even when the playlist says nothing about it** (Settings → Playback, off): many servers keep an archive
  anyway; the guide's ↺, *This channel* and *Archive* follow it (yuxi1989, #39).
- Phones: **Play the last channel when Tiviate opens** (Settings → General, off) resumes it upright, below the list
  (#42).

### Changed
- *Favorites from all playlists* is now called **Global favorites**, as short as the other groups (kilbonitz, Reddit).

### Fixed
- **Match refresh rate** now works on live MPEG-TS channels, which don't state their frame rate (Mi Box S, Reddit):
  Tiviate measures it from the frames, also on boxes that drop frames.
- Going back in a short live rewind window jumped to live instead.
- CH± and the number keys no longer change the channel behind the channel menu (yuxi1989, #34).
- **The options menu and the channel list hide after 10 s** without a key by default (Settings → Appearance can keep them
  open); a phone's tap controls hide after 5 s unless paused (#42).
- **Multi-view's channel list** has a channel selected again on long playlists, so the remote can pick one (#38).
- Phones: turning off **Show the TV guide** also removes the TV guide tab and chip (#42).
- The **seek bar** of a channel you can rewind sits right above the channel info, not across the middle of the picture
  (phones held sideways).
- Catch-up on Huawei/ZTE links (most China IPTV lists) without a catch-up type: their `playseek` form is tried first
  (yuxi1989, #36).

## 0.7.3 — 2026-12-03

### Added
- **Fully customisable remote** (Settings → Remote buttons): every button can have its own action for a **press**, a
  **double press** and a **hold**. **Advanced mode** adds OK, the arrows and CH±, behind a clear warning. Holding
  **Back for 5 seconds** on any screen always brings the normal keys back, so nobody can lock themselves out. New
  actions: next / previous channel in the list, and **next / previous playlist**.
- **Favorites from all playlists**: one list with the favourites of every enabled playlist, next to Favorites (shown
  when you have more than one playlist). Each channel plays with its own playlist's settings.
- In fullscreen, **Left keeps going**: the channel list, the groups, then the other playlists. In the TV guide's
  groups, a **long Left** jumps straight to the other playlists at the end of the list.
- **Repeats as sources** (Settings → Playback, off by default): a channel listed several times (multi-source lists)
  shows once and plays its other links as sources; a **Sources** card picks a link, and a link that fails moves to
  the next one. **One number for repeats** (Settings → Playlists, off by default) (thanks to PR #26, #27).
- The **Archive** card has the guide's ↺ icon (GitHub #16).

### Fixed
- **Catch-up that played live** (EDEM and other providers whose archive arrives as a live-style list): it now starts
  at the programme's start (GitHub #16).
- `catchup="shift"` with a **`catchup-source` link of its own** (often on another server) uses that link, then the
  live link's form (GitHub #31).
- **Channel search** finds Cyrillic, Greek and accented names whatever the case typed (GitHub #32).
- **TV guide**: a programme the guide lists twice, a few seconds apart and once with a "." added, shows once (GitHub
  #29). Run Settings → TV guide → Update guide now to clean an existing guide.

## 0.7.2 — 2026-12-02

### Added
- **Archive** in the player options (channels with catch-up): opens this channel's programmes in the TV guide on the
  one that aired last, ready to play from the archive (GitHub #16).
- **Use TextureView for the video** (Settings → Playback, off by default): keeps the last picture on screen while
  switching, for TVs that flash green; tunnelling stays off while it is on (thanks to PR #28).

### Changed
- **Catch-up** plays a past programme as the finished recording it is, with its full length to seek in, when the
  server sends it as a live playlist (thanks to PR #23).
- The catch-up seek bar spans the programme the guide announced, with the time of day at both ends (thanks to PR #24).
- Holding Left or Right on the seek bar sweeps faster the longer it is held, instead of inching (thanks to PR #25).

## 0.7.1 — 2026-12-02

### Fixed
- **TV guide**: a channel named with a space before its number ("HBO 2", "Sport 1") now finds the guide's channel
  written without one ("HBO2", "Sport1"), and the other way round (GitHub #9, #19).
- **Catch-up links with TiviMate's `${(b)yyyyMMddHHmmss}` / `${(e)…}` templates** are filled in, in the device's own
  time, as those archives expect; `{local:…}`, `{localend:…}` and `{localnow:…}` do the same. The UTC forms are
  unchanged (GitHub #21).
- On slow TV boxes a menu that slides in (the channel menu) takes the focus reliably (thanks to PR #22).

### Added
- **Remote buttons**: Rewind and Fast forward can get their own action, and any button can **Exit Tiviate**.
- **Restore a backup** on the first screen, after a reinstall or on a new TV (GitHub discussion #15).
- **Extra large** text and **Bigger channel logos** (Settings → Appearance), for reading from the sofa (discussion #20).
- Sports: Eredivisie, Belgian Pro League, Süper Lig and Saudi Pro League.
- Settings reopen on the section you used last (thanks to PR #22).
- **Close the PIN screen after** 30 s, 1 or 2 min without a key (Parental control): it goes back where it came from.

## 0.7.0 — 2026-11-30

### Added
- **Keep playing in the background** (phones and tablets; Settings → Playback, off by default): leaving Tiviate or
  turning the screen off keeps the sound playing, with play/pause and stop in a media notification. Opening
  Tiviate brings the picture back. Not on TVs.
- **Remote buttons** (Settings → Remote buttons): give the remote's extra keys (colour keys, Menu, Info, Guide, Record,
  Bookmark, Subtitles, Audio and more) your own action in fullscreen; Restore defaults puts them back.
- **Loading spinner on/off** and **Allow recording on/off** (removes Record from the player options and the guide).
- **Reminders**: choose how early they come (1–15 min), a countdown in the reminder, and Settings lists your reminders
  (OK cancels one).
- **Search**: recent searches under the empty field, Favorites first (setting), Movies & Series results, programmes
  you watched lately (OK replays one from catch-up when the channel has it), and a voice-search button where the device
  has a speech recognizer.
- **Channels and groups**: Remove from Recent, watch time in the channel menu, Reset order (channels and groups),
  Invert in the visibility and group managers, remove several favourites one after another, Show Favorites only.
- **Playlists**: turn a playlist off (kept, but not updated, switched to or used as a backup), move playlists up and
  down, and update a playlist when switching to it (setting).
- **TV guide**: order of added guide links (the higher one wins), Clear guide data, Channels without a guide (OK picks
  one by hand), and Programme descriptions off to save space on big guides.
- **Logos**: prefer the guide's channel logos (setting), and a logos folder whose pictures, named like a channel,
  replace its logo.
- **Parental control**: Stay unlocked for 10–120 minutes or ask for the PIN every time, and a one-minute pause after
  5 wrong PINs. Settings → General and Parental control now say that the PIN can lock Settings too.
- **Keep the channel playing in Settings** (Settings → General, off by default): a small picture beside the sections.
- **Playback**: prefer the software audio decoder, an audio passthrough switch (on as before; turn it off if a soundbar
  gives no sound), and a UDP proxy (udpxy) for udp:// and rtp:// channels.
- **Send logs** (Settings → About) for bug reports: links are cut down to their server name and logins are taken out.
- Opening a Tiviate backup from a file manager offers to restore it (the PIN first when Settings are locked).
- Clear picture cache (Settings → Appearance).

### Changed
- The loading screen's channel count is translated.

## 0.6.3 — 2026-11-30

### Fixed
- **Screens looked too dark** with Animations turned off (Settings → Appearance): the guide, Movies & Series,
  Settings and other screens could stay at about 60 % brightness, because a screen's fade-in was cut short and
  never finished.
- **Phones: "Open last channel fullscreen on start"** now really opens it fullscreen (landscape); Back goes to the
  Live screen with the channel still playing. With "Show the TV guide" off, the Live screen starts on the channels
  instead of the guide it showed last time.
- **Phones and tablets: Manage Favorites, Reorder channels, group and option-card order** couldn't be changed
  without a remote. Tap an item to pick it, then ▲ / ▼ move it; tap it again to put it down.

### Changed
- Ready for F-Droid: F-Droid builds leave out the in-app updater (F-Droid installs the updates), and the APK no
  longer carries Google's encrypted list of dependencies.

## 0.6.2 — 2026-11-29

### Fixed
- **Series stayed empty** with some providers (XUI.one panels, for example), with the message "Expected a name but
  was STRING at path $[0].release_date". They send a series' year under two names, and Tiviate stopped reading the
  list at the second one.
- **Films showed no description, cast or year** with the same providers, which send the plot and the cast under two
  names each. Series pages and episodes had the same problem.
- With a TMDB key, films got no details from TMDB either: TMDB sends a film's IMDb id twice.
- Subtitle search failed when one of the results came in two files (CD1 and CD2).

## 0.6.1 — 2026-11-29

### Added
- **Stalker portals**: add a portal with its address and the MAC address your provider registered (Welcome, or
  Settings → Playlists). Channels load in the portal's groups, and each channel asks the portal for a fresh link
  when it plays. For the TV guide, add your provider's XMLTV link in Settings → TV guide.

### Fixed
- Posters and backdrops loaded slowly with providers whose pictures are only on http: each one waited for a
  secure (https) attempt first. Tiviate now learns which servers answer over http.

## 0.6.0 — 2026-11-29

### Added
- **Sports** in the side menu (and in Search on phones): the games on now and later today, found in your own TV
  guide. OK plays a game (with a choice when several channels show it); OK on a later game sets a reminder.
  - **Scores and fixtures, if you turn them on** (Settings → Sports, off by default): live scores, kick-off times and
    results for yesterday, today and tomorrow in the leagues you pick, with the channels that show each game
    (*SHOWING IT* when your guide names both teams, *MAYBE* otherwise). Hold OK on a game to follow a team: its games
    come first, under **My teams**.
- **Play from another playlist**: when a channel can't play, Tiviate plays the same channel from one of your other
  playlists and says so ("Playing from …"). The channel list stays where it was. Settings → Playback can turn it off.
- **Multi-view counts your connections**: a tile no longer opens a stream that your provider account has no room
  for. It plays the channel from another playlist, or says the account is full.
- **Movies & Series for M3U links** from Xtream panels (…/get.php?username=…&password=…). The playlist stays M3U,
  with its channels and favorites as they were.
- **Continue watching keeps your series**: after the last episode you watched, the card offers the next one.
  **Hold OK** on a card to remove it (watching it again brings it back).
- **Still watching?** after three episodes in a row with no key pressed, before playing on all night.
- **Hide Movies & Series groups**: *Manage groups* is first in the groups (Left on the TV), with Hide all and Show
  all. Hidden groups leave the rows, the lists and search; your lists keep their titles.
- **App icon**: Settings → Appearance → App icon, eight to choose from (Classic, TV, Retro TV, Play, Satellite,
  Mono, Blue, Dark). The new icon shows once you leave Tiviate.
- **Movies & Series on the TV: Left opens the groups**, as in Live TV; OK opens one.
- **Hold OK on a group** (the guide's groups, or the categories in the player) for its menu: rename, hide, lock,
  sort, Manage groups (#14).
- **Support Tiviate**: Settings → About shows PayPal and UPI QR codes on the TV (buttons on phones).

### Fixed
- **Holding OK** on a channel opened its menu, and letting go picked the menu's first item (Add to favorites), so
  the menu closed at once (#14). The menu now stays open, and when it closes the channel you held is highlighted
  again. Holding OK on a film no longer pauses it as the controls appear.
- **Player options**: after you used a card (Audio, Subtitles, Sleep timer…), the row of cards jumped when you came
  back. It now stays where it was, on the same card.
- **Switching playlists**: Settings → Playlists has **Use this playlist** on the other playlists. Before, tapping a
  playlist did nothing and the only way was a chip at the very end of the groups.
- **Movies & Series**:
  - Series (and film descriptions) stayed empty with some providers: older panels send a notice before the data,
    or the list as an object instead of an array. Both now load. Films and series also load separately (one failing
    no longer stops the other), big lists get more time, and an empty tab says why, with **Try again**.
  - **Up** on the home went to *Watch now* instead of the row above.
- Settings → Option cards showed the **Record** and **Multi-view** cards as "option_record" and "option_multiview",
  in every language.
- Continue watching: leaving a film before it had started forgot where you had stopped; the row now shows what it
  knows at once, stays in view when new rows arrive above, and keeps the focus when you remove a card.
- A guide link that failed to update emptied its channels' programmes; they now stay until it loads again.
- Search showed channels (and their programmes) from groups you had hidden; it no longer does. The categories'
  *Search* and *Settings* are translated.

### Changed
- European Portuguese translation revised (thanks, Ricardo Simões, #13). New text is translated into all 40
  languages.

## 0.5.10 — 2026-11-27

### Changed
- **Left while watching opens the channel list**; Left again opens the categories (with Search and Settings), as in
  TiviMate. Before, one Left opened both, on the categories.
- The channel list is slimmer, and the categories column follows **Panel transparency** too (before, only the
  channel list did, so the setting seemed to do nothing).

### Fixed
- After a film or an episode played to its end, the next one opened closed straight away.
- **Sound behind Settings, Movies & Series**: live TV went on playing behind screens without the video. It now
  stops there and the same channel plays again, live, when you come back.

### Added
- **A new Movies & Series**:
  - **Home**: a large picture of the highlighted title at the top (until you move, recent titles take turns), with
    *Watch now* and *More info*; rows for Continue watching, Recently added, My list, Favorites and each group, with
    *Show all*. Search by name for films and series.
  - **Pages**: the provider's backdrop behind the details, **Trailer**, **My list** and **Favorite**; series show
    their seasons in a column and each episode with its picture, air date and description; **Go to episode** in long
    seasons.
  - **Show all**: sort by newest, A–Z or rating; series by genre. On the TV, the highlighted title's description
    shows beside the posters.
  - **Watching**: the next episode plays by itself (Settings → Player can turn it off); **Skip intro** once you mark
    where a series' intro ends; the sound and subtitles you pick are kept per film or series; **New episodes** on a
    series you watch.
- **Optional extras with your own free keys** (Settings → API keys, with a step-by-step guide; [docs/API_KEYS.md](docs/API_KEYS.md)):
  IMDb and Rotten Tomatoes ratings, the cast and their pages, **Top 10 today**, **Because you watched…** (TMDB and
  OMDb), and **subtitles from the internet** in the film player (OpenSubtitles). Nothing is sent without a key.
- **Easier with your phone**: on Add playlist and Settings → API keys, the TV shows a QR code, its address and a code.
  Scan it with the phone (same Wi-Fi) and send the login, a link, an M3U file or your keys; the playlist then loads.
- **Manage groups → Hide all / Show all**: for playlists with many groups.
- **Settings → Playlists → Don't load hidden groups**: channels in groups you hide (Manage groups, or hold OK →
  Hide group) are left out when a playlist loads, guide included. Much faster with very big playlists (tens of
  thousands of channels). Hidden groups stay in Manage groups; showing one again reloads the playlist. Off by
  default.

## 0.5.9 — 2026-11-26

### Added
- **Settings → Remote control → OK opens the channel list** (GitHub issue #10): OK while watching opens the channel
  list on the playing channel, as in TiviMate; hold OK or press Menu for the player options. Off by default.
- **European Portuguese** (Português, Portugal): thanks to Ricardo Simões (pull request #11). Choose it in Settings →
  General → Language; phones and TVs set to Portuguese outside Brazil use it by themselves (before, they showed
  English).

## 0.5.8 — 2026-11-25

### Fixed: This channel in the TV guide (GitHub issue #7)
- **This channel** listed the top row's channel, because the tabs sit above the top row. It now lists the channel
  playing in the preview.
- **Any channel's programmes:** hold OK on a channel in the guide and pick **Programmes**.

### Added
- **Settings → Remote control → Swap channel up and down**: Up and CH+ go to the previous channel, Down and CH− to
  the next. Off by default.
- **Settings → Appearance → Groups list → Manage groups**: show, hide and reorder groups (also in a channel's menu,
  hold OK).

## 0.5.7 — 2026-11-24

### Fixed
- **Settings on TV**: the last section, **About**, showed as a blank row. On a TV screen the list of sections didn't
  fit, and the last one got no room for its name. The list now scrolls to whichever section is selected.

### Also
- A 60-second video shows Tiviate: on the [website](https://amitk2108.github.io/tiviate/#video) and at the top of the
  README.

## 0.5.6 — 2026-11-24

### Fixed: guide gone after an update (GitHub issue #9)
- When several guides know a channel, the one with programmes for it now wins over one that only names it. Since
  0.5.2 Tiviate reads every guide link a playlist lists; a playlist's own guides come first, so one that named the
  channel but had no programmes could take it from the guide you added ("No EPG", channel logos gone).

### Fixed: archives and doubled programmes (GitHub issue #7)
- Archives a playlist states **for all its channels** on its first line (`#EXTM3U catchup="…" catchup-days="…"
  catchup-source="…"`) and archive **days without a type** (`tvg-rec="3"`, `timeshift="3"`) now count. With days
  only, the link decides: Xtream links use Xtream's archive, Flussonic-style links Flussonic's, others the common
  `?utc=` form (tried in turn). `tvg-rec="0"` keeps a channel out of the playlist's archive.
- Guides that list every programme twice (once with a "." added) show it once.

### Fixed: phones held upright (GitHub issue #8)
- **Open last channel fullscreen on start** (Settings → General) plays the last channel on the Live screen too, in
  the video on top.
- **Picture-in-picture when Home is pressed** (Settings → Playback) works from the Live screen too.

## 0.5.5 — 2026-11-23

### Added: any channel's programmes as a list on phones (GitHub issue #6)
- **Tap a channel's logo** in the channel list to see that channel's programmes below the video, while the channel
  you watch keeps playing. A tap on the rest of the row still plays the channel, as before.
- The **long-press menu** has **Programmes** too.
- In the list, a tap on what's **on now** plays it (or **Watch** at the top); the other programmes open their card:
  watch what aired from the archive (↺), or set a reminder or record what's coming.

## 0.5.4 — 2026-11-23

### Fixed (GitHub issue #4)
- **Screen saver while watching**: the screen now stays on whenever something plays, on every screen (full screen,
  the TV guide, search, multi-view, films, the phone's Live screen). Before, only the full-screen player and the guide
  kept it on, so the screen saver could start on other screens while a channel played. While paused it may start, as
  Android TV asks of apps.
- **TV guide**: after moving back (or ahead) in time, **Back** returns to the programme on air instead of offering to
  exit.

## 0.5.3 — 2026-11-23

### Added: watching while browsing and searching (GitHub issue #5)
- **Phones**: below the video, switch between **Channels**, **This channel** (its programmes: what aired, with ↺ to
  watch again from the archive, what's on and what's next) and the **TV guide**. The video keeps playing; the
  bottom bar's TV guide opens the guide right there, and a channel's logo in it plays that channel above.
- **TV**: in the guide, Up on the top row reaches **TV guide · This channel**; This channel lists the channel's
  programmes (OK plays, what aired from the archive; long OK: remind, record). The remote's Guide key switches to
  it too, where the TV passes that key on. Back returns to the timetable.
- **Search** keeps the playing channel in view (on top on phones, beside the title on TV). A result plays there
  and the search stays open; the channel already playing takes you back to watching.

## 0.5.2 — 2026-11-23

### Fixed: programme archives, part 2 (GitHub issue #4)
- Channel names in **Cyrillic, Greek and other alphabets** find their programmes in the guide when the playlist has
  no `tvg-id`. Before, Tiviate only compared Latin letters, so every "… HD" name looked the same ("НТВ HD" showed
  another channel's programmes, or none).
- New setting, off by default: **Settings → Remote control → Left goes back to aired programmes**. In the TV guide,
  on channels with an archive, Left then moves to programmes you can watch again (↺); hold Left for the groups.
  Without it, hold Left or press Rewind to go back in time, as before.

### Fixed: playlists with several guide links
- When a playlist's header lists several guide links (`x-tvg-url="a, b, c"`), Tiviate now reads all of them, each
  channel's programmes once. Before, only the first link was read: the Free-TV playlist, for example, got
  programmes for its Albanian channels only. A link that fails no longer stops the others.

## 0.5.1 — 2026-11-22

### Fixed: programme archives (GitHub issue #4)
- **Flussonic** archives (`catchup="flussonic"` or `"fs"`) play whatever the channel's link looks like. Servers name
  their archive links differently, so when one is refused Tiviate tries the next.
- The guide goes back **as far as the archive does** (`catchup-days`, up to 14 days) instead of one day.
- Programmes that aired **stay in the guide** after a refresh, also when the provider's guide no longer lists them.
- **Past half hours without programme information** can be played from the archive too.
- Playlists reload **once after an app update**, so what a new version reads from them works right away.

## 0.5.0 — 2026-11-21

### Added: DRM-protected channels (GitHub issue #3)
- Channels protected with **Widevine**, **ClearKey** or **PlayReady** now play when your playlist describes them
  with Kodi-style `#KODIPROP` lines (before or after `#EXTINF`):
  - `inputstream.adaptive.license_type` = `com.widevine.alpha`, `clearkey` / `org.w3.clearkey` or `com.microsoft.playready`
  - `inputstream.adaptive.license_key` = a licence server (`https://…|Header=value&…`), or ClearKey keys
    (`kid:key`, several separated by commas, or JSON)
  - `inputstream.adaptive.manifest_type=mpd` for DASH links without ".mpd"; `inputstream.adaptive.drm_legacy` works too
- **DASH (.mpd)** streams play, with or without DRM.
- When a channel's licence or keys are refused, Tiviate says so clearly instead of "Playback stopped".
- Tiviate unlocks channels only the way the playlist says (the provider's licence server or its keys), through
  Android's own DRM; nothing is bypassed.

### Good to know
- Protected and DASH channels can't be recorded.

## 0.4.1 — 2026-11-20

### Phones and tablets
- Menus and choices now open as **bottom sheets**: the long-press menu on a channel, the player's choices (audio,
  subtitles, display, sleep timer…), rename and group dialogs, the PIN pad, reminders and the update offer.
  Drag the handle down, tap above the sheet or press Back to close it.
- **Fixed**: Back on the long-press menu closed Tiviate instead of the menu.
- The phone's long-press menu starts with the channel (Search and Settings are in the bottom bar).

TVs are unchanged.

## 0.4.0 — 2026-11-20

### Added
- **Catch-up**: on channels whose provider keeps an archive (Xtream accounts, or M3U playlists with `catchup`),
  programmes that already aired show ↺ in the TV guide; OK plays them. Options → *Back to live* returns to the channel.
- **Movies & Series** (Xtream accounts): posters by group, Continue watching, details, seasons and episodes. Films and
  episodes carry on where you stopped. TV: guide → side menu → *Movies & Series*; phones: the *Movies* tab.
- **Recording**: record the channel you are watching (Options → *Record*) or a programme from the TV guide
  (long-press OK → *Record*), to the device or a USB drive. *Recordings* (guide side menu, or Settings → Recording)
  to watch or delete them; a REC badge shows while the channel on screen records.
- **Multi-view**: up to four channels at once (Options → *Multi-view*). The selected one has the sound; Back shows it
  fullscreen.
- **Parental control**: a PIN locks the channels and groups you choose (long-press → *Lock*), and Settings if you
  want. Settings → Parental control.
- **Reminders**: *Remind me* on programmes still to come (guide menu, a phone's programme card, Search); when it
  starts, Tiviate offers to switch to it.
- **Search** now also finds programmes later this week and ones you can still watch from the archive.
- **TV guide time offset** for guides in the wrong time zone: Settings → TV guide → a source → −1 h / +1 h.

### Good to know
- Recording and multi-view each use one of your provider's connections while they run.

## 0.3.3 — 2026-11-20

### Added: channels on the Android TV home screen (GitHub issue #2)
- Your Favorites and Recent channels now appear as rows on the Android TV home screen (Android 8.0 and newer).
  Pick a channel there and Tiviate opens fullscreen on it.
- The Favorites row is added by itself. Android TV lets an app add only one row automatically, so turn on the
  Recent row once: home screen → Customize channels → Tiviate → Recent.
- The rows follow the active playlist and update as you add favourites and watch channels.
- Fire TV and phones have no such rows, so nothing changes there.

## 0.3.2 — 2026-11-19

### Added: seek bar
- Films and series in your playlist, and live channels whose provider keeps a rewind window, now show a seek
  bar with the time played and the total length (live: how far behind live, and a tap on "Live" goes back).
- Phones and tablets: tap the video for the controls, then drag the dot, tap anywhere on the line, or use the
  10-second back and forward buttons.
- TV: in the options (Down), press Up to reach the seek bar, then Left/Right to move 10 seconds. The remote's
  rewind and fast-forward keys also move 10 seconds.
- Ordinary live channels can't be moved through, so they show no bar.

### Fixed
- A film paused for a while carries on from where it was (it used to start again from the beginning), and a
  film that reconnects after a network hiccup keeps its place.

## 0.3.1 — 2026-11-19

### Fixed on phones and tablets
- Tapping a text box now opens the keyboard everywhere (adding a playlist, Search, Settings). Before, taps on
  text boxes did nothing.
- The M3U link, Xtream Codes and Local file screens fit a phone: the explanation on top, full-width boxes below.
- The screen moves up above the keyboard, so the box you type in stays visible.

### Added
- A Paste button at the end of every text box on phones and tablets: copy a playlist link or login, tap Paste.

## 0.3.0 — 2026-11-19

### Added: phones and tablets (GitHub issue #1)
- Tiviate now works with touch. Taps, long-presses and scrolling work on every screen, with haptic feedback.
- The right layout is picked automatically: TV, phone or tablet, and again whenever the device is turned.
- Phones held upright: the video on top, what's on now, the groups as chips, the channel list, and a bottom
  bar with Live, TV guide, Search and Settings. Turn the phone (or tap Fullscreen) for fullscreen video.
- A touch TV guide: drag sideways through time, scroll through channels, tap a programme for its details and Watch.
- Every player option (audio, subtitles, display, zoom, quality, sleep timer…) is one tap away with Options.
- Tablets: upright they use the phone layout with what's on next beside each channel; sideways they use the
  TV layout, with touch.
- Settings on phones: a list of sections, each opening full width.
- Gesture navigation and three-button navigation both work: the app draws edge to edge and keeps clear of the
  system bars and camera cut-outs; fullscreen video hides the bars.

### Unchanged
- The TV app: same screens and remote keys. The TV test suite still passes.

## 0.2.5 — 2026-11-19

### Added (requested by viewers)
- Settings → Remote control → Left / Right change channel: Left and Right switch to the previous and next
  channel while watching. The channel list and groups are then on OK → Channels. Off by default.
- Settings → General → Show the TV guide: turn it off and Tiviate opens fullscreen, Right and the Guide key
  open the channel list, the TV guide card is hidden and Back leaves the app. On by default.

### Changed
- The "Always highest quality" setting is now translated into all 40 languages.

## 0.2.4 — 2026-10-29

### Fixed — your data
- An empty answer or an error page from the provider no longer wipes the playlist: channels, hidden/renamed
  channels and favourites are kept and the error is shown. Xtream without its group list keeps the groups.
- "Change details" after a failed edit no longer deletes the playlist.
- A failed restore changes nothing (it used to leave the app empty); backups from newer versions restore.
- Editing a playlist while it updates is no longer undone. Deleting a playlist always finishes.
- Channels assigned to a guide by hand now get their programmes, also after a restore.

### Fixed — playback
- A stream the provider closes is reconnected (it used to freeze on the last picture).
- A short error no longer locks a channel onto a link that doesn't work; "Try again" starts fresh.
- A playlist update no longer undoes a working .ts/.m3u8 choice.
- Pressing Home during a channel change no longer starts sound behind the home screen.
- The sleep timer no longer closes the app the next time it opens.
- Fast CH+/CH- presses land on the right channel; CH+/CH- follow the group picked in the guide.
- Pause during "Reconnecting…" stays paused. A failed save (storage full) no longer crashes the app.

### Fixed — remote and focus
- The channel list keeps the focus after choosing a group without the playing channel.
- The guide has focus on an empty group (no favourites yet, Recent cleared).
- Right or Back straight after moving to a group shows that group; switching playlist starts on All channels.
- A renamed custom group keeps its place; a deleted one falls back to All channels.
- The focus comes back after closing the update dialog.

## 0.2.3 — 2026-10-29

### Changed
- The channel selected with Up/Down in the guide has a big yellow frame around its name and programmes,
  and its name turns yellow, so it is noticed at once. The playing channel's outline is a lighter green.

### Fixed
- Pressing Back from the side menu no longer switches the guide to Favorites; it returns to the group you were on.

## 0.2.2 — 2026-10-24

### Added
- Settings → Playback → Always highest quality (on by default): the best stream quality the TV supports.
  Turn it off for automatic quality that follows your connection.

### Faster
- Moving through the guide on a Fire TV: about 46 ms → 14 ms per frame (libraries compiled ahead of time).
- Logos already saved on the TV are not loaded again at start; missing ones load later, a few at a time.
- No more stutter 5 s after each channel change (watch history no longer reloads the channel lists).
- Zapping and browsing groups no longer redraw every screen; the start-up guide refresh waits 45 s.

## 0.2.1 — 2026-10-24

### Changed
- The groups column (Left in the guide) sits beside the guide and pushes it right, instead of covering
  the channels.
- Moving through the groups shows each group's channels right away, in the guide and in the player's
  channel list; no OK needed.

### Fixed
- Xtream groups now show in the provider's category order (as the provider lists them), not in the order
  their first channel appears. Update the playlist once to apply it.

## 0.2.0 — 2026-10-24

### Added
- Updates inside the app from GitHub Releases: daily check (can be turned off), "Check for updates" in About,
  download with progress, install; "Later" skips that version. Fire TV gets a hint for allowing installs.
- Backup and restore (Settings → Other): playlists with logins, favorites, recent, own groups, channel choices,
  guide links and settings, saved to `Download/Tiviate`; restore from the list or any file.
- Automatic TS ↔ HLS fallback when a channel fails, remembered per channel for the session.
- Baseline profile: cold start on a Fire TV went from about 0.69 s to about 0.49 s.

### Fixed
- Pressing Install in the update dialog no longer changes the channel behind it.

## 0.1.0 — 2026-10-24

First public release, by Amit Kumar.

### Playback
- Media3 engine with hardware decoding, software fallback, auto-reconnect and clear error messages.
- FFmpeg audio decoder for AC3 / E-AC3 / DTS.
- One shared video surface: no black flash between fullscreen and the guide; the picture glides between them.
- Player options on OK: Channels, TV guide, Pause / Back to live, Audio, Subtitles, Display, Zoom, Quality,
  Audio sync, Stats, Sleep timer, Favorite, PiP, Other player, Channel options, Search, Settings.
- Subtitles on by default for English channels, off for Hindi and other channels (switchable).

### Guide and browsing
- TV guide with live preview, minutes left, empty slots shown as "No information", the playing channel marked
  in green, a clock-following focus, and an automatic refresh when the provider's guide runs out.
- Groups column with icons and counts, side menu, channel list, favorites, recent, own groups, search.
- Opens on the last group used; nothing plays until you press OK.

### Organising, playlists, look
- Long-press menus, hide/rename/reorder, names editor, sort modes, manual guide links.
- M3U, Xtream Codes and local files; playlist updates on start / daily / weekly / monthly.
- Modern TV design, 12 accent colours, font sizes, clock options, 40 languages.
- About screen with the author and a legal notice.
