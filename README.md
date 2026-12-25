<p align="center">
<a href="https://astraflow.stream"><img src="site/img/logo.png" width="132" alt="AstraFlow logo"></a>
</p>

<h1 align="center">AstraFlow v1.2.2</h1>

[![Buy me a beer via Ko-fi](https://shields.io)](https://ko-fi.com)


**Live TV, films, series and sports on Android TV. Free and open source, with no ads or analytics.**

[Website](https://astraflow.stream) · [Downloads](#get-astraflow) · [New in v1.2.2](#new-in-v122-since-v121) → [New in v1.2.1](#new-in-v121-since-v120) · [New in v1.2.0](#new-in-v120-since-v110) · [New in v1.1.0](#new-in-v110-since-v102) · [Full feature set](#full-feature-set) · [New in v1.0.2](#new-in-v102-since-v101) · [New in v1.0.1](#new-in-v101-since-v0910) · [GPL-3.0](LICENSE)

AstraFlow (formerly AstraGlass2) plays your own Xtream, M3U or Stalker playlists alongside Plex, Jellyfin, Emby, Stremio and SMB/NAS libraries. The interface is designed for a TV remote.

Requires **Android 7.1 (API 25 / minSdk 25)** or newer, including Fire OS 6. Compile and target SDK 35 do not change this minimum.

> AstraFlow is a media player. It does not provide or sell channels or subscriptions. Bring your own authorised playlists, media libraries and content sources.

## New in v1.2.2 (since v1.2.1)

Current release: **v1.2.2**, Android **versionCode 33**, release asset **`app-release.apk`**.

- **Star-logo opening and Home warm-up:** A skippable animation runs on process-cold startup while Home data and selected images are prepared within a deadline. Direct player startup can bypass it; Home previews remain inactive during the opening.
- **Persistent Home header:** `HomeHeaderStore` retains one local header image and description independently of the evictable image cache. A valid saved header can appear early on the next cold start, after checks for language, filters, provider availability and parental restrictions. Image preparation is sequential and size-bounded.
- **Persistent platform preparation:** Preparation continues after leaving a hub. Completed movie and series catalogs are saved under the local metadata cache policy, restored and refreshed after restart. At most two preparations run together; the selected platform has priority in the queue.
- **Multilingual identities and editions:** Original, translated and alternative titles plus TMDB/IMDb identities improve matching for movies and series. Matching editions from general categories can be included; language alone never establishes platform membership, and conflicting identities are guarded against.
- **App-language ordering and descriptions:** Platform lists prioritize the app language, then multilingual editions and other languages. The app language determines the requested description language. Automatic translation also covers provider and episode descriptions, with loading and unavailable states instead of foreign-language interim text. Availability depends on settings, source data and translation services.
- **EPG crash protection:** Automatic links are written only for channels still present inside the transaction, preventing foreign-key failures when playlist synchronization removes channels during matching. Manual links retain priority.
- **First-picture decoder fallback:** Normal direct Live TV can temporarily exclude a decoder receiving input without producing its first picture after at least 12 seconds and try another decoder for that session.
- **Assignable remote buttons:** Map eligible keys to Last channel, Live TV, Home, Movies, Series, Search, Recordings, Record or Settings. Turn channel-number entry off for saved digit shortcuts, or on for numeric tuning. Navigation, system and playback controls remain reserved. Mappings and the switch are included in Backup & Restore; controls are localized in all 14 app languages.
- **Live TV and autoplay:** Immediate guide-start requests are consumed individually and renewed on foreground return; normal scroll autoplay keeps its delay. Hold Right in the guide to focus the first channel row. Dialog, text-input and PIN guards protect shortcuts and numeric input; remote recording checks the playing channel and parental restrictions.

## New in v1.2.1 (since v1.2.0)

Release v1.2.1 used Android **versionCode 32**, release asset **`app-release.apk`**. The application ID remains `com.astraglass2.iptv`, the namespace remains `org.imdtv.iptvtv`, and the SDK requirements remain **minSdk 25 / targetSdk 35**.

The following improvements were added since v1.2.0; the v1.2.0 release history is preserved below.

- **Home Screen Customization:** Adjustable **Home Header Size** and **Continue Watching Poster Size**, each with **Small / Standard / Large** options under **Settings → Home Page**. Both preferences persist and are included in Backup & Restore across all 14 app languages.
- **Streaming Platform Hub on Home:** A toggleable Home row, enabled by default, with crisp local vector logos and hubs for **Netflix, HBO/Max, Paramount+, Disney+, Prime Video, Apple TV+, Sky/Peacock, and Hulu**. Content is prioritized by the active App Language across all 14 languages.
- **TMDB, TVmaze & IMDb Platform Index:** Provider category names are combined with a local series network index (`TMDB networks`, `TVmaze network/webChannel`, `IMDb IDs`), with throttled background enrichment, smart deduplication and fast LRU caching without reloading while browsing.
- **"Show more ›" Fullscreen Grid:** Compact **Show more ›** pill buttons at the end of platform Movie and Series rows open a full multi-column vertical grid with smooth lazy loading and focus/scroll restoration.
- **Home Live Sports & Live TV Zapping:** League-wise merging keeps the Home Live Sports row stable without shrinking on partial updates. Manual channel assignments apply immediately, focus the assigned channel, and stop audio cleanly on return to Home. Starting a channel from the Home Live TV row limits **Up / Down** zapping exclusively to that row.
- **Direct Webradio Startup:** Webradio bypasses the TV Timeshift buffer/ingest path for instant playback startup.
- **Expanded Theme Colours:** Ten new coordinated colour variants bring the total to **16 colour options including Standard** across all five themes: **Astra Cinema, Celestial Glass, Astra Autumn, Astra Sage and Astra Obsidian**. Choose **Standard, Violet, Turquoise, Green, Red, Graphite, Ice Blue, Petrol, Gold, Rosé, Lavender, Cobalt Blue, Copper, Burgundy, Olive or Sand** under **Settings → Appearance → App → Theme colour**, with localized labels in all **14 UI languages**. Colours are tailored to each theme, and Astra Obsidian retains its OLED-black surfaces.

## New in v1.2.0 (since v1.1.0)

- **Home screen:** Independent Continue Watching; a separate Home sports selection included in backup and restore; compact, consistent Live TV and Live Sports tiles. Hold OK on Home Live TV cards to manage favourites or permanently remove a channel from the row. Sports channels are excluded from the general Home Live TV row. Fixed a focus crash.
- **Navigation, Apps & settings:** Collapsible top navigation (TopNav) across all tabs, with content automatically moving into the freed space; a dedicated, full Apps tab and screen with pinned apps and web radio. Settings categories and sections are reorganized with a consistent TV typography hierarchy.
- **SportsHub & live player:** Assign channels directly by holding OK on match cards; a shared sports channel picker with current EPG and spoiler protection; consistent app-language prioritization across all 14 languages, with stale language-search results rejected. Manual assignments remain shared across languages. In fullscreen, zap through matches in the same SportsHub row with Up/Down. Streams transfer seamlessly from the SportsHub miniplayer to fullscreen. A compact match information panel and Live games now switcher use the SportsHub design; improved multilingual Darts/Pikado detection.
- **PVR, SMB/NAS & timeshift:** Resume SMB recordings in the same `.ts` file using byte-offset verification and a resumable spool buffer; recover from HTTP 403 with a freshly resolved stream URL. A rotating, externally readable PVR diagnostic log (`pvr_diagnostics.log`) and tolerant HLS/TS timeshift reconnect provide automatic recovery.
- **Performance & memory:** Progressive loading on Home and On TV Now; immediate first Live TV channel playback without a scrolling delay; a device-dependent Coil RAM budget; Liquid Glass bitmap memory usage halved; SportsHub previews shut down cleanly when the app enters the background.

## New in v1.1.0 (since v1.0.2)

- **New Home screen:** Up to 16 curated movie and series hero recommendations, Live TV, Live Sports and Continue Watching rows, restored focus and scroll position, and a 35-second VOD preview.
- **Home Page Settings:** Filter only the hero recommendations by content type (**Both**, **Movies only**, **Series only**) and nine genres: Action, Comedy, Thriller, Sci-Fi & Fantasy, Drama, Horror, Documentary, Animation & Family, and Crime. Continue Watching is independent. Choose the sports shown in the Home Live Sports row separately; all sports are shown by default.
- **Smart language and playlist prefix recognition:** Recognizes all 14 app languages and prefixes such as `DE |`, `GE |`, `BIH |` and `EXYU |`, with instant language switching for the Home hero and SportsHub **On TV Now**.
- **Redesigned SportsHub:** Streamlined **My Sports**, **All Games** and **On TV Now** navigation with language/country prioritization; favourite teams and competitions with custom ordering and backup support; synchronized match preview, consistent team colours and league standings with the match teams highlighted. Expanded coverage includes Golf, Rugby Union and Rugby League, Cycling, Snooker, MotoGP, additional second divisions, women's competitions, Eredivisie, Primeira Liga, Süper Lig, MLS, Saudi Pro League, WNBA and NBL.
- **Movies, collections & playback:** Cross-category and Stremio collection matching by title, year, IMDb and TMDB identifiers; availability re-checks, resilient poster/backdrop fallbacks and automatic playback retry for mislabeled AVI-in-MP4 streams.
- **Design & navigation:** New OLED-black **Astra Obsidian** theme, borderless compact top navigation pills (`34dp`) and updated localization and feature help in all 14 languages.

## New in v1.0.2 (since v1.0.1)

- **Stremio source selection:** Choose a playback source for series and switch sources directly in the player.
- **Automatic Stremio language sorting:** Sources matching the app language appear first, followed by English and then other languages.
- **Catch-up return to live:** A dedicated **Back to Live** button in the catch-up player returns directly to live TV.
- **Optional scrolling text:** Enable or disable long-title scrolling under **Settings → Appearance → Scrolling text**.
- **Live TV transitions:** Seamless switching between fullscreen playback and the Live TV guide.
- **Recording & playback stability:** Improved series recording and decoder stability.
- **Feature guide:** Matching instructions for the new controls in all 14 UI languages.

## New in v1.0.1 (since v0.9.10)

- **Web radio browser & player:** Browse stations with country priority based on the device language and region. The player adds Ambient Glow, an **ON AIR** indicator, a 16-bar visualizer and station metadata, with direct station zapping and quick selection from **Favorites** or the **Current list**. Under **Settings → Categories → Radio**, show or hide all countries together or choose them individually. Xtream and M3U radio detection and Xtream response handling have also been improved.
- **TV app launcher:** Open installed TV apps directly, pin favorites and launch the app browser through a freely assignable D-pad action.
- **New Live TV channel list:** A fullscreen, two-column channel-list overlay automatically adapts to the active theme.
- **Player & VOD polish:** Redesigned OSD buttons, series HUD and VOD settings menu, cleaner display titles and smooth marquee scrolling for long titles.
- **SportsHub expansion:** Additional Balkan and FIBA basketball competitions, FibaLiveStats enrichment and a new basketball data feed; see the basketball row below for the full competition list.
- **Localization (14 languages):** The app launcher, web radio and VOD settings are fully translated into all 14 UI languages, including Bosnian.
- **SMB/NAS & PVR:** SMB2/3 connections to private home-network addresses, such as a FRITZ!Box or NAS, are now explicitly bound to the local LAN/Wi-Fi network. Live TV, timeshift and PVR use the shared stream connection described in the full feature set below.

## Full feature set

The following sections cover the feature set through v1.2.2, including features introduced in earlier releases.

### Home and navigation

- Skippable star-logo opening on process-cold startup with bounded Home warm-up. A valid persistent local header can appear before fresh recommendations, subject to language, filter, provider and parental checks.

- **Home Screen Customization:** Adjustable **Home Header Size** and **Continue Watching Poster Size**, each with **Small / Standard / Large** options under **Settings → Home Page**. Both preferences persist and are included in Backup & Restore across all 14 app languages.
- **Streaming Platform Hub on Home:** A toggleable Home row, enabled by default, with crisp local vector logos and hubs for **Netflix, HBO/Max, Paramount+, Disney+, Prime Video, Apple TV+, Sky/Peacock, and Hulu**. Content is prioritized by the active App Language across all 14 languages.
- **Home Live Sports & Live TV Zapping:** League-wise merging keeps the Home Live Sports row stable without shrinking on partial updates. Manual channel assignments apply immediately, focus the assigned channel, and stop audio cleanly on return to Home. Starting a channel from the Home Live TV row limits **Up / Down** zapping exclusively to that row.
- Up to 16 curated movie and series hero recommendations, with a 35-second VOD preview, plus Live TV, Live Sports and Continue Watching rows.
- Focus and scroll restoration when returning to Home; compact, borderless top navigation pills (`34dp`).
- **Settings → Home page** filters only the hero recommendations by **Both**, **Movies only** or **Series only**, and nine genres: Action, Comedy, Thriller, Sci-Fi & Fantasy, Drama, Horror, Documentary, Animation & Family, and Crime. Continue Watching is unaffected. A separate Live Sports selection filters Home events and their matched channels, independently of SportsHub; all switches off means all sports. Additional competitions still require following them in SportsHub.
- Recognition of 14 languages and playlist prefixes such as `DE |`, `GE |`, `BIH |` and `EXYU |`; Home hero and SportsHub **On TV Now** respond immediately to language changes.

### Web radio and TV app launcher

**Direct Webradio Startup:** Webradio bypasses the TV Timeshift buffer/ingest path for instant playback startup.

| Feature | Capabilities |
|---|---|
| Web radio browser | Xtream and M3U radio support; country priority based on device language and region |
| Web radio player | Ambient Glow, **ON AIR** indicator, 16-bar visualizer and station metadata |
| Station switching | Direct station zapping and quick selection with **Favorites** and **Current list** tabs |
| Radio country management | **Settings → Categories → Radio**: **Show all**, **Hide all** or individual country selection; country filters are included in backup and restore |
| TV app launcher | Open installed TV apps, pin favorites and open the launcher through a freely assignable D-pad action |
| Localization | App launcher, web radio and VOD settings translated into all 14 UI languages, including Bosnian |

### Live TV and EPG

- Hold Right in the guide to focus the first channel row. Immediate autoplay requests are consumed once; normal scrolling retains its delay.
- Automatic EPG matching filters out removed channels before writing links. Direct Live TV can try another decoder when input arrives but no first picture is rendered after at least 12 seconds.
- Under Settings → Playback → Remote control, add an eligible key and choose its action. Turn channel-number entry off for saved digit shortcuts, or on for numeric tuning. Navigation, system and playback controls remain reserved. Dialogs, text input and parental prompts block shortcuts. Mappings and the number-key preference are included in Backup & Restore.

- Multiple playlists: Xtream logins, M3U links and Stalker portals (beta), with separate Live TV, Movies and Series switches.
- Live preview while browsing the guide, seamless transition to fullscreen playback, last-channel startup, recently watched channels and remote channel switching.
- Fullscreen, two-column channel-list overlay that automatically adapts to the active theme.
- Redesigned OSD action buttons, theme-adapted programme information, a recent-channel quick switcher and an assignable full-description EPG reading mode; persistent manual EPG selection with search results while typing.
- Multi-Watch: up to four live channels in a grid or Picture-in-Picture layout, with audio from the active tile and main-stream switching without restarting playback.
- Live TV timeshift: pause, seek and return to live, using device storage, USB or SMB; dedicated controls and default focus on **Back to Live**.
- Shared stream connection for Live TV, timeshift and PVR, including simultaneous timeshift and recording on single-connection playlists; disk spooling and backpressure handling for SMB/NAS destinations.
- Reconnect overlap deduplication, isolated timeshift write backpressure, redirect handling and automatic User-Agent fallback, including HTTP 401 responses.
- Provider EPG, optional built-in open-source EPG and your own XMLTV sources, with configurable source priority and guide borrowing between similar channels.
- Configurable guide retention, multi-playlist programme search, on-screen reminders with adjustable lead time, a global EPG time offset and EPG recording actions.
- Favourites, custom categories, hidden channels/categories, custom channel numbers and ordering; global favourites, recents and custom groups above individually collapsible A–Z playlists.
- Merge duplicate HD, 4K and RAW channels; choose logo sources and guide text sizing.
- Provider-dependent catch-up and restart for supported Xtream/M3U channels, with an **All / Catch-up (N)** quick filter, highlighted catch-up/replay badges and a **Start from beginning** action in the Live TV OSD.
- Live-sport badges on channels and matching EPG programmes, plus a Live TV OSD switcher for current matches.
- Precise D-pad navigation between the channel column and EPG timeline, and chronological catch-up listings in the channel context menu.
- HLS, DASH and MPEG-TS playback; supported M3U DRM configuration with ClearKey or Widevine.
- Audio/subtitle selection where available, aspect-ratio controls and an optional player clock.
- Optional automatic frame rate matching for VOD/recordings or all playback, external-player support and a Live TV/VOD sleep timer that survives channel switches without interrupting background recordings.
- Xtream account status, subscription expiration and active/maximum connection information in playlist settings.

### Movies and series

- Platform preparation continues after leaving a hub. Completed film and series lists survive restart under the metadata cache policy and refresh against current data; concurrency and cache size are bounded.
- Multilingual identities match movie and series editions, including matches from general categories, with conflict checks. Lists prioritize app-language editions, then multilingual and other editions.

- **TMDB, TVmaze & IMDb Platform Index:** Provider category names are combined with a local series network index (`TMDB networks`, `TVmaze network/webChannel`, `IMDb IDs`), with throttled background enrichment, smart deduplication and fast LRU caching without reloading while browsing.
- **"Show more ›" Fullscreen Grid:** Compact **Show more ›** pill buttons at the end of platform Movie and Series rows open a full multi-column vertical grid with smooth lazy loading and focus/scroll restoration.
- Posters, film details, seasons, episodes, resume playback, Continue watching and a separate **My List** watchlist.
- Redesigned series HUD and VOD settings menu, cleaned display titles and smooth marquee scrolling for long titles.
- TMDB movie collections with cross-category and Stremio matching by title, year, IMDb and TMDB identifiers, availability re-checks and local recommendations.
- Resilient poster/backdrop fallbacks and automatic playback retry for mislabeled AVI-in-MP4 streams.
- Long-press **OK** to reorder movie and series categories across all themes.
- Home-screen and episode auto-previews, plus online subtitle search with optional OpenSubtitles API key, frame-rate conversion and subtitle delay/cue synchronization.
- Asynchronous TMDB/TVmaze fallbacks for missing or invalid series posters and episode stills, with series poster persistence.
- Improved title normalization for artwork matching, including common abbreviations, prefixes and special characters.
- VOD next-episode overlay with immediate focus and one-click start (`OK` / D-pad Right) or close (D-pad Down / Back).
- Category preview rails with **Show all ›** to browse the full category.
- Sorting by playlist order, alphabetical order or recently added, plus search across playlists and media servers.
- TMDB metadata lookup with language-aware fallbacks, including the streamlined Bosnian cascade.
- The active app language determines the requested description language. Under Settings → Movies & series, enable automatic description translation, including provider and episode text with source-language detection when needed. Loading and unavailable states avoid foreign-language interim descriptions. Availability depends on settings, source data and the translation service.
- Settings to enable local metadata/translation storage, view cache usage and clear the cache.

### SportsHub

Follow competitions and favourite teams, browse fixtures and results, and open available match details, standings and form. SportsHub matches live fixtures to channels using EPG data across your playlists. When a provider carries the broadcast, you can switch to a matching channel from the Live TV OSD.

Use **My Sports** for favourite teams and competitions, **All Games** for the full schedule and **On TV Now** for broadcasts prioritized by language and country. Favourites support custom ordering and backup. Match previews stay synchronized, teams use consistent colours, and league standings highlight the teams in the selected match.

Sports and configured competitions include:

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
| Football — expanded coverage | Additional second divisions and women's competitions; Eredivisie, Primeira Liga, Süper Lig, MLS and Saudi Pro League |
| Football — International | World Cup, World Cup Qualifying (Europe), European Championship, Euro Qualifying, Nations League, International Friendlies, Gold Cup, CONCACAF Nations League, Copa América, AFC Asian Cup, Africa Cup of Nations |
| American football | NFL |
| Basketball | NBA, WNBA, NBL, EuroLeague, EuroCup; ABA Liga, ABA League 2, Prvenstvo BiH, Croatian Premijer liga, Serbian KLS; Basketball Champions League, FIBA EuroBasket & Qualifiers, FIBA World Cup & Qualifiers. Balkan/FIBA coverage uses the new basketball data feed with FibaLiveStats enrichment where available. |
| Ice hockey | NHL |
| Tennis | Selected major ATP/WTA tournaments: main-draw singles, with set scores and tie-break details |
| Motorsport | Formula 1 sessions and race results; MotoGP |
| Golf | Golf tournaments |
| Rugby | Rugby Union and Rugby League |
| Cycling | Cycling events |
| Snooker | Snooker tournaments |
| Boxing | Boxing |
| Darts | PDC Darts |
| Handball | Handball-Bundesliga, French LNH Division 1, EHF Champions League, EHF European League |

Data comes from ESPN, OpenLigaDB (3. Liga), GOAL API (HNL/BiH), EuroLeague services, the new basketball data feed for Balkan/FIBA competitions, FibaLiveStats for available basketball live-score and period details, and Jolpica for F1 driver/team information. Some competitions are fetched only when followed. Availability of tables, lineups and details varies by source; tennis coverage excludes qualifying and tournaments outside the configured selection. HNL/BiH requests require a configured GOAL API key.

### Recording / PVR

- Record immediately or schedule from the EPG; recording playback shows duration and supports seeking.
- Save to internal storage, USB storage or an SMB2/3 network share; connections to private home-network addresses (for example FRITZ!Box / NAS) are explicitly bound to the local LAN/Wi-Fi network.
- Live TV, timeshift and PVR share one stream connection; local disk spooling handles slower SMB/NAS writes.
- Automatic `.json` sidecar metadata for local, USB and SMB/NAS recordings, matched against the catalog.
- Sort recordings with the D-pad by newest first, alphabetically or channel; open details with the EPG description, resume automatically and track watched status.
- Browse SMB folders, including compatible FRITZ!NAS shares, from recording settings.
- Configure early starts, late finishes and keeping the box awake.
- Recording runs in an Android foreground service while the app UI is in the background, with recovery of unfinished recordings when the service resumes.

Live TV, timeshift and PVR of the same shared stream use one provider connection. Independent streams require enough simultaneous connections from the provider. Deep standby or Android service restrictions can prevent a start or interrupt recording; recovery does not restore missing footage. DASH and encrypted streams cannot be recorded. Captures are saved as received as .ts files. Live TV timeshift and automatic recurring series recordings are available. Schedule series recordings from the TV Guide or Search with episode deduplication, and manage them under Recordings > Series Timers.

Local and USB recordings use the app's storage and are removed on uninstall; recordings saved on an SMB share remain there.

### Media servers

- **Plex, Jellyfin, Emby, Stremio and SMB/NAS** libraries alongside your IPTV VOD.
- Select libraries/catalogs and browse their films and series; add Stremio add-ons directly by manifest URL without an account.
- Continue watching sync with supported Plex, Jellyfin and Stremio integrations.
- Background playlist/library refresh and incremental updates where the source supports them.

**Historical v1.0.1 behaviour:** Stremio plays direct HTTP/HTTPS streams only; there is no torrent engine or stream picker. The first direct link in add-on order is used. Each catalog is capped at 500 titles, and Continue watching covers titles in the selected catalogs.

**v1.0.2 update:** Stremio still supports direct HTTP/HTTPS streams only, with no torrent engine. Series now offer source selection, and sources can be switched directly in the player. Sources are automatically prioritized by app language, then English, then other languages. The catalog and Continue watching limits above still apply.

Media-server configurations can optionally be included in backups; credentials and tokens are never included. Initial imports of large libraries can take time.

### Setup, protection and sync

- Add or edit a playlist from a phone using the TV's QR form.
- Import M3U files through the TV file picker or upload them from a phone using the TV's QR code.
- Enter TMDB API keys or bearer tokens through a smartphone QR form.
- Immediate playlist deletion with associated-data cleanup, bounded artwork caching and periodic database compaction.
- Remote playlist setup through **[astraflow.stream/upload](https://astraflow.stream/upload)** using the device ID and device key shown on the TV.
- PIN parental controls with a backup word, rating/category/channel locks and configurable unlock duration.
- Backup and restore using device storage, USB drives, SMB/NAS shares or Google Drive. Google Drive uses an OAuth 2.0 Device Flow with QR-code login and only the `drive.file` scope. Playlist login credentials are never exported.
- Optionally include Plex, Jellyfin, Emby, Stremio and SMB media-server configurations in backups, strictly without credentials or tokens.
- Master-/follower-sync between boxes on your home network, including playlists, credentials and settings after pairing.
- Optional startup when the TV box starts.
- Ko-fi support through a QR-code popup in About.
- Built-in GitHub in-app updater: check for releases and install APK updates from within the app.

### Themes

The five offered themes are **Astra Cinema**, **Celestial Glass**, **Astra Autumn**, **Astra Sage** (pastel green) and **Astra Obsidian** (OLED black). Choose a theme under **Settings → Appearance → App**. Astra Sage is the default for new settings.

All five themes offer **16 coordinated colour options including Standard**, with localized labels in all **14 UI languages**: **Standard, Violet, Turquoise, Green, Red, Graphite, Ice Blue, Petrol, Gold, Rosé, Lavender, Cobalt Blue, Copper, Burgundy, Olive and Sand**. The ten new variants in v1.2.1 run from Ice Blue through Sand. Each theme adapts the colours to its own palette; Astra Obsidian keeps its OLED-black surfaces and changes accents and focus colours. Colour choices are remembered separately for each theme. Light/dark mode is available for the other four themes.

Popups, menus, dialogs and input fields follow the active theme; QR codes keep a white background. Adaptive and legacy launcher icons use an AstraFlow night-blue background.

### Languages

All **14 UI languages**, plus the system default:

**Bosanski**, English, French, Spanish, Polish, Dutch, German, Italian, Portuguese, Turkish, Romanian, Greek, Swedish and Albanian.

The app launcher, web radio, VOD settings and feature guide include updated localization in all 14 UI languages, including Bosnian.

UI language selection does not guarantee translated provider content or metadata; those depend on source availability and translation settings.

## See it

Existing screenshots illustrate the guide, library browsing and recording. Individual controls may differ in v1.1.0.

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

The application ID is com.astraglass2.iptv; the Kotlin namespace org.imdtv.iptvtv is retained. Version v1.2.2 uses versionCode 33.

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
