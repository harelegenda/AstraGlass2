<p align="center">
<a href="https://astraflow.stream"><img src="site/img/logo.png" width="132" alt="AstraFlow logo"></a>
</p>

<h1 align="center">AstraFlow v0.9.10</h1>

[![Buy me a beer via Ko-fi](https://shields.io)](https://ko-fi.com)


**Live TV, films, series and sports on Android TV. Free and open source, with no ads or analytics.**

[Website](https://astraflow.stream) · [Downloads](#get-astraflow) · [Features](#everything-inside) · [New in 0.9.10](#new-in-0910-stability--qol-hotfix) · [New in 0.9.9](#new-in-099-hotfix--performance-update) · [New in 0.9.7](#new-in-097) · [New in 0.9.6](#new-in-096) · [New in 0.9.5](#new-in-095) · [New in 0.9.4](#new-in-094) · [New in 0.9.3](#new-in-093) · [New in 0.9.2](#new-in-092) · [GPL-3.0](LICENSE)

AstraFlow (formerly AstraGlass2) plays your own Xtream, M3U or Stalker playlists alongside Plex, Jellyfin, Emby, Stremio and SMB/NAS libraries. The interface is designed for a TV remote.

Requires **Android 7.1 (API 25 / minSdk 25)** or newer, including Fire OS 6. Compile and target SDK 35 do not change this minimum.

> AstraFlow is a media player. It does not provide or sell channels or subscriptions. Bring your own authorised playlists, media libraries and content sources.

## New in 0.9.10 (Stability & QoL Hotfix)

- **Smoother Live-TV Playback & Reconnect Recovery:** Added TS overlap deduplication on stream reconnects to prevent brief backward jumps, isolated timeshift write backpressure from live playback, and increased the live startup buffer reserve.
- **Improved HTTP 401 & User-Agent Fallback:** Extended automatic player user-agent rotation (including `Lavf` and `ExoPlayer` profiles) to `SharedTsIngest` and `HTTP 401` responses.
- **Faster Timeshift D-Pad Control:** Focused "Back to Live" by default when opening the timeshift overlay with full circular D-Pad navigation.
- **QR-Code Smartphone Entry for TMDB API Key:** Enter your TMDB API key or bearer token quickly via smartphone QR scan in Settings → Movies & Series.
- **Polished Launcher Icons:** Added a deep AstraFlow night-blue background across adaptive and legacy launcher icons so Fire TV tiles look crisp without gray framing.

## New in 0.9.9 (Hotfix & Performance Update)

- **Instant TMDB Movie Collections & Smarter Recommendations:** Movie collections now load in parallel with provider details and appear within seconds using progressive local playlist matching, paired with language-prioritized matching and flicker-free local similarity scoring.
- **Smooth Live-TV Guide D-Pad Navigation:** Fixed D-Pad left navigation from the filter bar (`All / Catch up / Search`) back through the channel list and category rail (including Favorites).
- **Built-in Sleep Timer (Live TV & VOD):** In-memory sleep timer (`15 / 30 / 45 / 60 / 90 min` or *End of current program* in Live TV) that stays active across channel switches, returns TV devices cleanly to the home screen upon expiration for automatic system standby, and never interrupts background PVR recordings.
- **Direct On-Screen TV EPG Reminders & Lead Time:** Non-blocking TV reminder banner at program start with instant multi-playlist channel switching and configurable lead time (`0 / 2 / 5 / 10 min`) under Settings → EPG.
- **Multi-Playlist EPG Search in Guide:** Search currently airing and upcoming programs across all enabled live playlists directly from the guide action row.

## New in 0.9.7

- **Auto Frame Rate Matching (AFR):** Optional automatic display refresh-rate matching in Playback settings (*Off*, *Movies, Series & Recordings*, *All*) with 2-second stability delay during fast zapping.
- **Live OSD Recent Channels Strip & VOD My List:** Dedicated *Recent* quick-switcher pill in the Live TV OSD (up to 8 recent channels) and a separate *My List* watchlist row for movies and series.
- **EPG Series Recording (Auto-Timers):** Schedule automatic recurring recordings directly from the TV Guide or Search with episode deduplication and a *Series Timers* manager under Recordings.
- **Long-Press OK VOD Category Reordering:** Reorder Movies and Series categories directly via long-press `OK` across all UI themes without opening Settings.

## New in 0.9.6

- **SportsHub** finds channels carrying a match across multiple playlists.
- **M3U file import** lets you pick a file in the TV file browser or scan the TV’s QR code and upload a playlist from your phone.
- **Live TV guide** pins global favourites, recently watched channels and custom categories above the playlists. Playlists appear in A–Z order and can be expanded or collapsed individually.
- **Stream playback** resolves `.php` redirects before opening the stream and uses a four-stage User-Agent fallback for provider compatibility.
- **Playlist storage** supports immediate playlist deletion. AstraFlow cleans up associated data and periodically compacts the database to reclaim space.
- **Recording playback** shows the duration and lets you seek to a point in the recording.

## New in 0.9.5

- **Faster channel zapping & refined OSD/VOD overlays:** reduced live start buffer (750 ms) with native frame hold and 7.5s delayed timeshift attach across both full-screen and TV Guide mini-preview, compact uniform 96×32 dp OSD action pills, end-of-episode VOD next-episode countdown, and persistent manual EPG picker.
- **External player & Stremio add-on URLs:** launch movies, series, or live channels in an external video app (returning cleanly to live playback if canceled), add Stremio add-ons directly via manifest URL without an account, and improved SportsHub ESPN VPN compatibility.

- **Multi-Watch (Grid & Picture-in-Picture):** watch up to 4 live channels simultaneously in a 2×2 grid or Picture-in-Picture layout, swap the main stream without restarting playback, keep audio focused exclusively on the active tile, and launch directly from the Live TV OSD **Multiview** pill, channel menu, or D-pad key mapping.
- **Xtream account status & global EPG time offset:** view subscription status, expiration date, and active/max connections directly in Xtream playlist settings, plus configure a single global EPG time offset (-12h to +12h) across all guides at once.

- **SportsHub live match switching:** live-sport badges appear on channels and matching TV Guide programme cells. The Live TV OSD's **Live matches now** switcher shows the score and match minute/status and switches to the selected channel in one click.
- **Improved Live TV OSD and EPG reading:** a compact, two-row glass-pill action bar focuses directly on **Start from beginning** for catch-up channels. The channel/programme info card has a high-contrast, theme-adapted background. The 15-second `INFO_READ_OSD` mode shows the full, scrollable EPG description and can be assigned to D-pad Right or another D-pad button.
- **Clearer Guide navigation and catch-up listings:** Left in the channel column always opens the category rail, separately from navigation along the EPG timeline. The channel context menu lists catch-up programmes chronologically with date, 24-hour time and title.
- **Series artwork fallbacks:** asynchronous TMDB/TVmaze lookups fill missing or invalid series posters and episode stills, with poster results persisted in Room. Title normalization handles common abbreviations, prefixes and special characters more reliably.

## New in 0.9.4

- **Catch-up & restart controls:** filter channels by category or **All / Catch-up (N)**, spot highlighted catch-up and replay badges on channels and past EPG programmes, and use **Start from beginning** in the Live TV OSD.
- **PVR comfort manager:** automatic `.json` sidecar metadata for local, USB and SMB/NAS recordings, matched against the catalog; D-pad sorting by newest, alphabetically or channel; recording details with EPG descriptions; and automatic resume with watched status.
- **Expanded backup & restore:** Google Drive is a fourth backup destination, using a privacy-friendly OAuth 2.0 Device Flow with phone QR-code login and only the `drive.file` scope. Optionally back up Plex, Jellyfin, Emby, Stremio and SMB configurations—never credentials or tokens.
- **VOD next-episode overlay:** focus moves to the overlay as soon as it appears, with one-click controls: `OK` or D-pad Right to start, D-pad Down or Back to close.

## New in 0.9.3

- **Single-connection Live TV, Timeshift & PVR:** live playback, timeshift and recording share a single stream connection, enabling simultaneous timeshift and recording on single-connection playlists.
- **Disk-spooled PVR & Timeshift:** local disk spools with backpressure prevent buffer overflows on SMB/NAS shares, complemented by MPEG-TS stream re-syncing, detailed recording diagnostics and a 5-minute (256 MiB) timeshift preset.
- **Cleaner Live TV OSD:** `OK` opens a streamlined channel overlay with EPG details on top and a dedicated **Timeshift** button below; selecting it or using media rewind/fast-forward opens the standalone timeshift controls.
- **New Astra Sage theme & Astra Autumn refinements:** added the pastel-green **Astra Sage** theme (with light/dark modes and custom accent colours) and unified **Astra Autumn** with full accent-colour focus support, a balanced light palette and clearer video previews.
- **Consistent theme styling:** popups, context menus, dialogs and input fields follow the active theme's colours, while QR codes retain a white background.
- **VOD auto-preview & episode thumbnails:** 35-second auto-previews on the home screen and series episodes, plus improved TMDB and Xtream episode artwork fallback.
- **Ko-fi support in About:** open a QR-code popup to support AstraFlow development.
- **Improved GuidePicker EPG search:** matching results appear directly while typing, including for queries such as "ARENA SPORT 5 HD SR".
- **Smoother TV Guide scrolling** and a **fullscreen video surface fix**.
- **More reliable EPG refresh after standby.**
- **Corrected country detection:** BIH and EPG source tokens such as `bihepgiptv` are recognised as Bosnia and Herzegovina (BA), not Bahrain (BH).
- **Expanded SportsHub:** added boxing, darts and handball.

## New in 0.9.2

- **Online subtitle search:** keyless lookup via TMDB → IMDb, with an optional OpenSubtitles API key entered via QR code; 23.976 ↔ 25 fps conversion, ±0.5s / ±5.0s delay adjustments and cue sync.
- **Live TV timeshift:** pause, seek by ±10s or through the timeline, and return to live. A sliding-window buffer uses device storage, USB or SMB, with immediate cleanup on channel changes and dual-stream instant startup.
- **Seamless EPG preview transition:** continue from the guide's live preview into full-screen playback without interruption.

## New in 0.9.1

- **Backup destinations:** back up and restore using device storage, USB drives or SMB/NAS shares, without exporting playlist login credentials.
- **Built-in GitHub in-app updater:** check for releases and install APK updates from within the app. This replaces the manual-update-only limitation described below.

## New in 0.9.0

- **Bosanski localization:** Bosnian joins the UI language selection, bringing the total to 14 languages.
- **Themes:** the new Astra Autumn joins Astra Cinema and Celestial Glass. Astra Cinema now supports design colour and light/dark mode controls; Astra Autumn also offers colour and mode settings.
- **Expanded SportsHub:** 3. Liga, Croatian HNL, WWin liga BiH, Austrian Bundesliga, EuroLeague and EuroCup, plus selected major ATP/WTA tennis tournaments, alongside football, NFL, NBA, NHL and Formula 1 coverage.
- **VOD category browsing:** a **Show all ›** button (**Alle anzeigen ›** in German) opens the full category from its preview rail.
- **Faster Bosnian TMDB lookup:** streamlined language fallbacks, on-demand description translation for films, series and episodes, and controls to store or clear metadata and translation caches.
- **PVR improvements:** an SMB folder browser for FRITZ!NAS and other compatible shares, background recording and recovery of unfinished recordings when the service resumes. Android background restrictions and deep standby still apply.

## Everything inside

### Live TV and EPG

- Multiple playlists: Xtream logins, M3U links and Stalker portals (beta), with separate Live TV, Movies and Series switches.
- Live preview while browsing the guide, last-channel startup, recently watched channels and remote channel switching.
- Provider EPG, optional built-in open-source EPG and your own XMLTV sources, with configurable source priority and guide borrowing between similar channels.
- Configurable guide retention, programme search, reminders and EPG recording actions.
- Favourites, custom categories, hidden channels/categories, custom channel numbers and ordering.
- Merge duplicate HD, 4K and RAW channels; choose logo sources and guide text sizing.
- Provider-dependent catch-up and restart for supported Xtream/M3U channels, with an **All / Catch-up (N)** quick filter, highlighted catch-up/replay badges and a **Start from beginning** action in the Live TV OSD.
- Live-sport badges on channels and matching EPG programmes, plus a Live TV OSD switcher for current matches.
- Precise D-pad navigation between the channel column and EPG timeline, and chronological catch-up listings in the channel context menu.
- HLS, DASH and MPEG-TS playback; supported M3U DRM configuration with ClearKey or Widevine.
- Audio/subtitle selection where available, aspect-ratio controls and an optional player clock.

### Movies and series

- Posters, film details, seasons, episodes, resume playback and Continue watching.
- Asynchronous TMDB/TVmaze fallbacks for missing or invalid series posters and episode stills, with series poster persistence.
- Improved title normalization for artwork matching, including common abbreviations, prefixes and special characters.
- VOD next-episode overlay with immediate focus and one-click start (`OK` / D-pad Right) or close (D-pad Down / Back).
- Category preview rails with **Show all › / Alle anzeigen ›** to browse the full category.
- Sorting by playlist order, alphabetical order or recently added, plus search across playlists and media servers.
- TMDB metadata lookup with language-aware fallbacks, including the streamlined Bosnian cascade.
- On-demand translation of eligible English TMDB descriptions into the selected language, including episode descriptions. Translation depends on the external service and available source text.
- Settings to enable local metadata/translation storage, view cache usage and clear the cache.

### SportsHub

Follow competitions and favourite teams, browse fixtures and results, and open available match details, standings and form. SportsHub matches live fixtures to channels using EPG data across your playlists. When a provider carries the broadcast, you can switch to a matching channel from the Live TV OSD.

All **nine sports** and their configured competitions:

| Sport | Competitions |
|---|---|
| Football — England | Premier League, Championship, FA Cup, League Cup, EFL Trophy, Community Shield |
| Football — Austria | Austrian Bundesliga |
| Football — Spain | LaLiga, Copa del Rey, Supercopa |
| Football — Germany | Bundesliga, 2. Bundesliga, 3. Liga, DFB-Pokal, Supercup |
| Football — Italy | Serie A, Coppa Italia, Supercoppa |
| Football — France | Ligue 1, Coupe de France, Trophée des Champions |
| Football — Croatia / Bosnia and Herzegovina | Croatian HNL; WWin liga BiH (listed in code as Premier League of Bosnia and Herzegovina) |
| Football — European clubs | Champions League, Europa League, Conference League |
| Football — International | World Cup, World Cup Qualifying (Europe), European Championship, Euro Qualifying, Nations League, International Friendlies, Gold Cup, CONCACAF Nations League, Copa América, AFC Asian Cup, Africa Cup of Nations |
| American football | NFL |
| Basketball | NBA, EuroLeague, EuroCup |
| Ice hockey | NHL |
| Tennis | Selected major ATP/WTA tournaments: main-draw singles, with set scores and tie-break details |
| Motorsport | Formula 1 sessions and race results |
| Boxing | Boxing |
| Darts | PDC Darts |
| Handball | Handball-Bundesliga, French LNH Division 1, EHF Champions League, EHF European League |

Data comes from ESPN, OpenLigaDB (3. Liga), GOAL API (HNL/BiH), EuroLeague services and Jolpica for F1 driver/team information. Some competitions are fetched only when followed. Availability of tables, lineups and details varies by source; tennis coverage excludes qualifying and tournaments outside the configured selection. HNL/BiH requests require a configured GOAL API key.

### Recording / PVR

- Record immediately or schedule from the EPG.
- Save to internal storage, USB storage or an SMB network share.
- Automatic `.json` sidecar metadata for local, USB and SMB/NAS recordings, matched against the catalog.
- Sort recordings with the D-pad by newest first, alphabetically or channel; open details with the EPG description, resume automatically and track watched status.
- Browse SMB folders, including compatible FRITZ!NAS shares, from recording settings.
- Configure early starts, late finishes and keeping the box awake.
- Recording runs in an Android foreground service while the app UI is in the background, with recovery of unfinished recordings when the service resumes.

A provider must allow enough simultaneous connections for playback and recording. Deep standby or Android service restrictions can prevent a start or interrupt recording; recovery does not restore missing footage. DASH and encrypted streams cannot be recorded. Captures are saved as received as .ts files. Live TV timeshift and automatic recurring series recordings are available. Schedule series recordings from the TV Guide or Search with episode deduplication, and manage them under Recordings > Series Timers.

Local and USB recordings use the app's storage and are removed on uninstall; recordings saved on an SMB share remain there.

### Media servers

- **Plex, Jellyfin, Emby, Stremio and SMB/NAS** libraries alongside your IPTV VOD.
- Select libraries/catalogs and browse their films and series.
- Continue watching sync with supported Plex, Jellyfin and Stremio integrations.
- Background playlist/library refresh and incremental updates where the source supports them.

Stremio plays direct HTTP/HTTPS streams only; there is no torrent engine or stream picker. The first direct link in add-on order is used. Each catalog is capped at 500 titles, and Continue watching covers titles in the selected catalogs.

Media-server configurations can optionally be included in backups; credentials and tokens are never included. Initial imports of large libraries can take time.

### Setup, protection and sync

- Add or edit a playlist from a phone using the TV's QR form.
- Remote playlist setup through **[astraflow.stream/upload](https://astraflow.stream/upload)** using the device ID and device key shown on the TV.
- PIN parental controls with a backup word, rating/category/channel locks and configurable unlock duration.
- Backup and restore using device storage, USB drives, SMB/NAS shares or Google Drive. Google Drive uses an OAuth 2.0 Device Flow with QR-code login and only the `drive.file` scope. Playlist login credentials are never exported.
- Optionally include Plex, Jellyfin, Emby, Stremio and SMB media-server configurations in backups, strictly without credentials or tokens.
- Master-/follower-sync between boxes on your home network, including playlists, credentials and settings after pairing.
- Optional startup when the TV box starts.
- Built-in GitHub in-app updater: check for releases and install APK updates from within the app.

### Themes

The four offered themes are **Astra Cinema**, **Celestial Glass**, **Astra Autumn** and **Astra Sage** (pastel green). Astra Cinema is the default for new settings. Colour and light/dark mode options let you adjust the appearance.

### Languages

All **14 UI languages**, plus the system default:

**Bosanski**, English, French, Spanish, Polish, Dutch, German, Italian, Portuguese, Turkish, Romanian, Greek, Swedish and Albanian.

UI language selection does not guarantee translated provider content or metadata; those depend on source availability and translation settings.

## See it

Existing screenshots illustrate the guide, library browsing and recording. Individual controls may differ in v0.9.10.

| Live TV guide | Movies / VOD |
|---|---|
| ![Live TV guide](site/img/screen_live.png) | ![Movies and VOD](site/img/screen_movies.png) |
| SportsHub | Settings / Themes |
| ![SportsHub](site/img/screen_sportshub.png) | ![Settings and themes](site/img/screen_settings.png) |

## Get AstraFlow

| Source | Link | Notes |
|---|---|---|
| Downloader code | 3235741 | Enter this code in the Downloader app on your TV. |
| Official website | [astraflow.stream](https://astraflow.stream) | Installation information and project downloads. |
| GitHub releases | [All releases and release notes](https://github.com/harelegenda/AstraGlass2/releases) | Select a published release and its APK asset. |
| Latest published APK | [app-release.apk](https://github.com/harelegenda/AstraGlass2/releases/latest/download/app-release.apk) | Direct download via permanent redirect. Requires a published release containing an asset with this name. |

Requires Android TV / Google TV **7.1 or newer (API 25)**, or Fire OS 6 or newer.

1. Download the APK through [AstraFlow](https://astraflow.stream) or [GitHub Releases](https://github.com/harelegenda/AstraGlass2/releases).
2. Allow installation from the app used to open the APK, then install it. Alternatively, copy it to a USB drive or use ADB:

   ~~~sh
   adb connect <TV-IP>
   adb install -r app-release.apk
   ~~~

3. Open AstraFlow and add your playlist or media server. You can also use the remote upload page linked above.

## Privacy and external services

AstraFlow has no ads or analytics. Stored credentials are encrypted on the device. No separate AstraFlow account is required for local playlist playback; your provider and connected media services may require their own accounts.

Network use depends on the features you use:

- Playlist providers, EPG/logo sources, media servers and sports services receive the requests needed to load and play their content.
- Supported media-server integrations exchange playback progress for Continue watching.
- TMDB lookups send title or content identifiers and language parameters. On-demand translation sends eligible description text and the target language to Google's translation service. Metadata and translation storage can be controlled in settings.
- Remote upload sends the playlist configuration through the AstraFlow/Supabase service so the TV can retrieve it. Treat the device key as a secret.
- Paired master/follower boxes exchange playlist credentials and settings over the home network.

These features communicate with external services or paired devices; playback-related information does not always stay solely on the TV.

Official website: **[astraflow.stream](https://astraflow.stream)**. Questions or problems: **[support@astraflow.stream](mailto:support@astraflow.stream)**.

## For developers

Use JDK 17 and Android SDK platform 35, or Android Studio. The project minimum remains **minSdk = 25**.

~~~sh
git clone https://github.com/harelegenda/AstraGlass2.git
cd AstraGlass2
./gradlew assembleRelease
~~~

On Windows, use gradlew.bat. The release APK is written to app/build/outputs/apk/release/app-release.apk.

The application ID is com.astraglass2.iptv; the Kotlin namespace org.imdtv.iptvtv is retained. Version 0.9.10 uses versionCode 26.

Release signing reads ~/.config/iptv-tv/keystore.properties, or the file named by the IPTV_KEYSTORE_PROPERTIES environment variable. Without this configuration, release builds fall back to the debug key and cannot update an installation signed with the release key.

Example properties (replace the path and placeholders for your environment):

~~~properties
storeFile=/absolute/path/to/astraglass2-release.jks
storePassword=YOUR_KEYSTORE_PASSWORD
keyAlias=astraglass2
keyPassword=YOUR_KEY_PASSWORD
~~~

Keep the keystore and signing properties outside the repository. In Java Properties files, use forward slashes or escaped backslashes for Windows paths.

Optional Gradle properties include TMDB_API_TOKEN for metadata and GOAL_API_KEY for HNL/BiH sports data. Remote setup uses SUPABASE_BASE_URL, with the project's configured default when no override is supplied.

## Licence & Credits

- **AstraFlow** — Copyright © 2026 Astraflow / harelegenda (modifications, themes, SportsHub extensions, VOD translation, PVR improvements, and localization).
- Based on **[IMD TV](https://github.com/majorleeevil/imd-tv)**, licensed under the GNU General Public License v3.0.
- Licensed under **[GPL-3.0](LICENSE)**. You may use, study, change and share this software under the terms of that licence.
