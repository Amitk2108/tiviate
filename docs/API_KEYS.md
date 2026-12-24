# API keys for Movies & Series (optional)

Movies & Series work without any keys: Tiviate shows what your provider sends (posters, descriptions,
backdrops, trailers, episodes). With your own **free** keys, it adds more:

| Service | What it adds | Free limit |
|---|---|---|
| **TMDB** (themoviedb.org) | Descriptions and pictures when the provider has none, the cast with photos and their pages, **Top 10 today**, **Because you watched…** | Generous for personal use |
| **OMDb** (omdbapi.com) | **IMDb** ratings and **Rotten Tomatoes** scores on a title's page (needs TMDB too) | 1,000 lookups a day |
| **OpenSubtitles** (opensubtitles.com) | **Subtitles → Search online…** in the film player | A few downloads a day |

Tiviate ships no keys: each person uses their own, so nobody runs into someone else's limits.

## Where to enter them

*Settings → API keys*. Type each key once, or use **Easier with your phone** on the same page: scan the QR code
with your phone, paste the keys there and send them. Then press **Save and check**: each key shows
*Key works*, *Key not accepted* or *No key*.

## Getting the keys

Use a phone or a computer for the websites.

### TMDB
1. Create a free account on [themoviedb.org](https://www.themoviedb.org/signup).
2. In your account settings, open **API** and ask for an API key (personal use). Any short description is fine.
3. Copy the **API Key** (the short one, *not* the long "Read Access Token") into *TMDB*.

### OMDb
1. Open [omdbapi.com/apikey.aspx](https://www.omdbapi.com/apikey.aspx), choose **FREE** (1,000 lookups a day)
   and enter your email.
2. Open the link in the email to turn the key on, then copy the key into *OMDb*.

### OpenSubtitles
1. Create a free account on [opensubtitles.com](https://www.opensubtitles.com/).
2. Open [opensubtitles.com/consumers](https://www.opensubtitles.com/consumers), add a consumer (any name) and copy
   its **API key** into *OpenSubtitles*.
3. A free key allows a few subtitle downloads a day; the player says when today's are used up.

## Privacy

To look titles up, Tiviate sends their names (and the IMDb id of the title you open) to these services, with your
key. Your playlist, provider logins and viewing history stay on the TV. Without a key, Tiviate sends nothing to
that service. Answers are kept on the TV for a while, so the same title isn't looked up again and again.

This product uses the TMDB API but is not endorsed or certified by TMDB.

## Sync with Google Drive (optional)

**Settings → Sync → Way to sync: Your Google Drive** keeps your setup (playlists, favourites, groups, watch progress,
settings) in a **"Tiviate" folder in your own Google Drive**: the app can see only the files it made there, not your
other files, and nothing goes to a server of ours. Like the keys above, it needs a free key from your own Google account, made once:

1. Open [console.cloud.google.com](https://console.cloud.google.com/) and create a project (any name, e.g. "My TV").
2. **APIs & Services → Library**: find **Google Drive API** and press **Enable**.
3. **APIs & Services → OAuth consent screen** (Google Auth Platform): app name of your choice, your email, audience
   **External**. Under **Data access** add the scope `.../auth/drive.file` ("See, edit, create and delete only the
   specific Google Drive files you use with this app"). Google's TV sign-in refuses `drive.appdata` (versions before
   0.9.20 asked for it). Then **Publish app** ("In production"): this scope needs no review by Google; if Google asks
   for **Branding** first, fill in the app name and your email there (a home page and privacy policy link are only
   needed for apps others use). Left in "Testing", add your Google account as a test user; Google then signs you out
   every 7 days.
4. **APIs & Services → Credentials → Create credentials → OAuth client ID**, type **TVs and Limited Input devices**.
   Copy the **Client ID** and the **Client secret**.
5. In the app: **Settings → Sync → Your Google Drive**, enter both, press **Sign in with Google**. On your phone or
   computer open the address shown (google.com/device) and type the code from the TV. Do the same on each device
   (the same key works on all of them).

Other ways that need no key: **Same Wi-Fi** (open Settings → Sync on both devices and enter the code the other one
shows), **WebDAV** (Nextcloud, a NAS) and **a folder** that Syncthing, Dropbox or OneDrive keeps the same.
