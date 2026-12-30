package org.imdtv.iptvtv.data.settings

import androidx.annotation.StringRes
import org.imdtv.iptvtv.R

/** Ignore malformed data and individual invalid keys without losing the other kind's order. */
fun favoriteVodCategoryKeys(json: String, kind: org.imdtv.iptvtv.data.model.Kind): List<String> {
    if (kind == org.imdtv.iptvtv.data.model.Kind.LIVE) return emptyList()
    val array = runCatching { org.json.JSONObject(json).optJSONArray(kind.name) }.getOrNull() ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        (array.opt(index) as? String)?.takeIf { key ->
            val parts = key.split('|', limit = 3)
            parts.size == 3 && parts[0].toLongOrNull() != null && parts[1] == kind.name
        }
    }.distinct()
}

fun withFavoriteVodCategoryKeys(json: String, kind: org.imdtv.iptvtv.data.model.Kind, keys: List<String>): String =
    org.json.JSONObject().apply {
        listOf(org.imdtv.iptvtv.data.model.Kind.MOVIE, org.imdtv.iptvtv.data.model.Kind.SERIES).forEach { k ->
            put(k.name, org.json.JSONArray(if (k == kind) keys.distinct() else favoriteVodCategoryKeys(json, k)))
        }
    }.toString()

/** Layout themes (spec §6A); each sub-stage appends its entry, so the drop-down lists only built themes. */
enum class ThemeId(val label: String, @StringRes val labelRes: Int) {
    ASTRA_CINEMA("Astra Cinema", R.string.set_a_theme_astra_cinema),
    CELESTIAL_GLASS("Celestial Glass", R.string.set_a_theme_celestial_glass), CELESTIAL_PLUS("Celestial +", R.string.set_a_theme_celestial_plus),
    CELESTIAL_RETRO("Celestial Retro", R.string.set_a_theme_celestial_retro), LIQUID_GLASS("Liquid Glass", R.string.set_a_theme_liquid_glass),
    XCUBE_180("Xcube 360", R.string.set_a_theme_xcube), GAMESTATION("Gamestation", R.string.set_a_theme_gamestation),
    ASTRA_AUTUMN("Astra Autumn", R.string.set_a_theme_astra_autumn),
    ASTRA_SAGE("Astra Sage", R.string.set_a_theme_astra_sage),
    ASTRA_OBSIDIAN("Astra Obsidian", R.string.set_a_theme_astra_obsidian)
}

/** A stored theme name this build doesn't know (old SKY_GLASS/MIDNIGHT…, or a newer build's theme) reads as the default. */
val APPEARANCE_THEMES = listOf(ThemeId.ASTRA_SAGE, ThemeId.ASTRA_OBSIDIAN, ThemeId.CELESTIAL_GLASS, ThemeId.ASTRA_CINEMA, ThemeId.ASTRA_AUTUMN)

fun themeIdOf(stored: String?): ThemeId =
    if (stored == null) ThemeId.ASTRA_SAGE else ThemeId.entries.find { it.name == stored } ?: ThemeId.CELESTIAL_GLASS

/**
 * User-selectable design colours. ARGB stops: [glass] is Celestial Glass's dark→light gradient, [liquid] Liquid Glass's
 * backdrop gradient; Autumn and Sage map these choices to their own accents. DEFAULT keeps each theme's own colours.
 */
enum class ThemeColour(val label: String, @StringRes val labelRes: Int, val glass: List<Long>, val liquid: List<Long>) {
    DEFAULT("Default", R.string.set_a_colour_default, listOf(0xFF0A1753, 0xFF1A39A6, 0xFF3459CA), listOf(0xFF0FB5BA, 0xFF7A3CF0)),
    PURPLE("Purple", R.string.set_a_colour_purple, listOf(0xFF22104F, 0xFF4B21A0, 0xFF6E45C8), listOf(0xFF9B3CF0, 0xFFF03C9B)),
    TEAL("Teal", R.string.set_a_colour_teal, listOf(0xFF06323A, 0xFF0D6F7A, 0xFF1C9AA0), listOf(0xFF0FB5BA, 0xFF0F5FBA)),
    GREEN("Green", R.string.set_a_colour_green, listOf(0xFF0A3318, 0xFF1A6E35, 0xFF2F9752), listOf(0xFF2FBF71, 0xFF0F9AB5)),
    RED("Red", R.string.set_a_colour_red, listOf(0xFF420A12, 0xFF8C1A2A, 0xFFB43544), listOf(0xFFF0563C, 0xFFB03CF0)),
    GRAPHITE("Graphite", R.string.set_a_colour_graphite, listOf(0xFF12151C, 0xFF29303B, 0xFF444E5E), listOf(0xFF5A6478, 0xFF262B38)),
    ICE_BLUE("Ice blue", R.string.set_a_colour_ice_blue, listOf(0xFF0B2038, 0xFF204D78, 0xFF397CAB), listOf(0xFF204D78, 0xFF397CAB)),
    PETROL("Petrol", R.string.set_a_colour_petrol, listOf(0xFF09292D, 0xFF164C51, 0xFF28686B), listOf(0xFF164C51, 0xFF28686B)),
    GOLD("Gold", R.string.set_a_colour_gold, listOf(0xFF30230A, 0xFF62491A, 0xFF896A2B), listOf(0xFF62491A, 0xFF896A2B)),
    ROSE("Rose", R.string.set_a_colour_rose, listOf(0xFF321524, 0xFF653348, 0xFF8D5068), listOf(0xFF653348, 0xFF8D5068)),
    LAVENDER("Lavender", R.string.set_a_colour_lavender, listOf(0xFF221D36, 0xFF494064, 0xFF6D608C), listOf(0xFF494064, 0xFF6D608C)),
    COBALT("Cobalt blue", R.string.set_a_colour_cobalt, listOf(0xFF101C42, 0xFF243D80, 0xFF3B5DB0), listOf(0xFF243D80, 0xFF3B5DB0)),
    COPPER("Copper", R.string.set_a_colour_copper, listOf(0xFF301C13, 0xFF623B27, 0xFF88573B), listOf(0xFF623B27, 0xFF88573B)),
    BURGUNDY("Burgundy", R.string.set_a_colour_burgundy, listOf(0xFF300F1C, 0xFF601E37, 0xFF86354F), listOf(0xFF601E37, 0xFF86354F)),
    OLIVE("Olive", R.string.set_a_colour_olive, listOf(0xFF232714, 0xFF4A5129, 0xFF69713D), listOf(0xFF4A5129, 0xFF69713D)),
    SAND("Sand", R.string.set_a_colour_sand, listOf(0xFF2B261E, 0xFF585040, 0xFF7D725D), listOf(0xFF585040, 0xFF7D725D)),
}

enum class TimeshiftPreset(val durationMs: Long, val maxBytes: Long, val labelRes: Int) {
    OFF(0, 0, R.string.ts_off), FIVE_MINUTES(300_000, 256L shl 20, R.string.ts_five_minutes),
    SMALL(600_000, 512L shl 20, R.string.ts_small),
    MEDIUM(1_200_000, 1024L shl 20, R.string.ts_medium), LARGE(1_800_000, 1536L shl 20, R.string.ts_large)
}
enum class TimeshiftConnectionMode(val labelRes: Int) {
    AUTO(R.string.ts_connection_auto), DUAL(R.string.ts_connection_dual), SINGLE(R.string.ts_connection_single)
}
enum class TimeshiftTarget(val labelRes: Int) {
    DEVICE(R.string.ts_device), USB(R.string.ts_usb), SMB(R.string.ts_smb)
}
enum class AutoFrameRateMode { OFF, VOD_ONLY, ALL }

enum class AudioDecoder { HARDWARE, SOFTWARE }

/** Where a channel logo can come from; the setting is an order of these (first available wins). */
enum class LogoKind(val label: String, @StringRes val labelRes: Int) {
    PLAYLIST("Playlist", R.string.set_a_logo_playlist), OPEN_SOURCE("Open-source logos", R.string.set_a_logo_open_source), PACK("My logo pack", R.string.set_a_logo_pack),
    /** The icon in the channel's guide (XMLTV), e.g. from Your EPG sources (issue #4). */
    EPG("EPG logos", R.string.set_a_logo_epg)
}

/** Where the guide can come from; the setting is an order of these (spec §5.1, reversible since 2026-11-12). */
enum class GuideKind(val label: String, @StringRes val labelRes: Int) {
    PLAYLIST("Playlist", R.string.set_a_guide_playlist), USER("Your EPG sources", R.string.set_a_guide_user), OPEN_SOURCE("Open-source guide", R.string.set_a_guide_open_source)
}

val DEFAULT_LOGO_ORDER = listOf(LogoKind.PLAYLIST, LogoKind.OPEN_SOURCE)
val DEFAULT_GUIDE_ORDER = listOf(GuideKind.PLAYLIST, GuideKind.USER, GuideKind.OPEN_SOURCE)

/**
 * An order saved before "Your EPG sources" was its own kind (2026-11-17): those sources ranked with the playlist's,
 * so the new kind goes right after Playlist (nothing changes), or last when Playlist wasn't in the order.
 */
fun withUserGuides(old: List<GuideKind>): List<GuideKind> = when {
    GuideKind.USER in old -> old
    GuideKind.PLAYLIST in old -> old.toMutableList().apply { add(indexOf(GuideKind.PLAYLIST) + 1, GuideKind.USER) }
    else -> old + GuideKind.USER
}

val EPG_INTERVALS = listOf(6, 12, 24, 48)
val START_EARLY = listOf(0, 1, 2, 5, 10)
val END_LATE = listOf(0, 2, 5, 10, 15, 30)

/** App-wide settings (spec §2.1). Per-playlist data lives in Room. */
/** Guide header size: a smaller header leaves the guide taller. */
/** Clock in the full-screen player. */
enum class PlayerClock(val label: String, @StringRes val labelRes: Int) {
    OFF("Off", R.string.set_a_clock_off), LIVE("On (Live TV only)", R.string.set_a_clock_live), ALL("On (Universal)", R.string.set_a_clock_all)
}

/** Full-screen picture shape: the stream's own, forced 16:9 or 4:3, or zoomed to fill the screen. */
enum class VideoAspect(val label: String, @StringRes val labelRes: Int) {
    AUTO("Auto", R.string.set_a_aspect_auto), WIDE("16:9", R.string.set_a_aspect_wide), STANDARD("4:3", R.string.set_a_aspect_standard), FILL("Fill", R.string.set_a_aspect_fill)
}

/** How a merged channel picks which of its sources to play. */
enum class MergeBy(@StringRes val labelRes: Int) { RESOLUTION(R.string.set_a_merge_by_resolution), LATENCY(R.string.set_a_merge_by_latency) }

enum class HeaderSize(val label: String, @StringRes val labelRes: Int) {
    LARGE("Large", R.string.set_a_size_large), MEDIUM("Medium", R.string.set_a_size_medium), SMALL("Small", R.string.set_a_size_small)
}

/** Scales programme, channel and movie/series titles (Appearance › Title size). */
enum class TitleSize(val label: String, @StringRes val labelRes: Int, val scale: Float) {
    LARGE("Large", R.string.set_a_size_large, 1f), MEDIUM("Medium", R.string.set_a_size_medium, .85f), SMALL("Small", R.string.set_a_size_small, .72f)
}

/** Scales all TV guide text, on top of Title size (Appearance › Live TV › Text size); short rows still cap it to fit. */
enum class EpgTextSize(@StringRes val labelRes: Int, val scale: Float) {
    XLARGE(R.string.set_a_size_xlarge, 1.2f), LARGE(R.string.set_a_size_large, 1.1f), MEDIUM(R.string.set_a_size_medium, 1f), SMALL(R.string.set_a_size_small, .88f)
}

/** Settings › Channels › Channel display: what the TV guide's channel column shows. */
enum class GuideChannelDisplay(@StringRes val labelRes: Int) { NAME(R.string.set_a_guide_display_name), LOGO(R.string.set_a_guide_display_logo), BOTH(R.string.set_a_guide_display_both) }

/** An arrow key while live TV plays full screen (#21). */
enum class Dpad { UP, DOWN, LEFT, RIGHT }

/** What an arrow does full screen; DEFAULT = what Change channel with / View Previous Channel With set. */
enum class DpadAction(@StringRes val labelRes: Int) {
    DEFAULT(R.string.set_b_dpad_default),
    /** Saved before 26 Nov: direction from the arrow; [dpadAction] turns them into the named ones below. Not offered. */
    CHANNEL(R.string.set_b_dpad_channel), PREVIOUS(R.string.set_b_dpad_previous),
    CHANNEL_PREV(R.string.set_b_dpad_channel_prev), CHANNEL_NEXT(R.string.set_b_dpad_channel_next),
    WATCHED_BACK(R.string.set_b_dpad_watched_back), WATCHED_FORWARD(R.string.set_b_dpad_watched_forward),
    GUIDE(R.string.live_tv_guide), CATEGORIES(R.string.set_a_page_categories), INFO(R.string.set_b_dpad_info),
    INFO_READ_OSD(R.string.set_b_dpad_info_read),
    CHANNEL_LIST(R.string.live_channel_list),
    APPS(R.string.dpad_apps_webradio),
    SETTINGS(R.string.set_b_settings), MULTI_WATCH(R.string.multi_add), NOTHING(R.string.set_b_dpad_nothing),
}

/** "LEFT=GUIDE,UP=INFO" → the arrows set; unknown names are skipped, so an old or hand-edited value can't break the keys. */
fun parseDpadKeys(s: String): Map<Dpad, DpadAction> = s.split(',').mapNotNull { kv ->
    val k = Dpad.entries.find { it.name == kv.substringBefore('=') } ?: return@mapNotNull null
    val a = DpadAction.entries.find { it.name == kv.substringAfter('=', "") } ?: return@mapNotNull null
    k to a
}.toMap()

fun Map<Dpad, DpadAction>.encodeDpadKeys() = filterValues { it != DpadAction.DEFAULT }.entries.joinToString(",") { "${it.key.name}=${it.value.name}" }

/** [key]'s action; DEFAULT becomes CHANNEL on the change-channel pair and PREVIOUS on the other, as before #21. */
fun dpadAction(key: Dpad, zapLeftRight: Boolean, custom: Map<Dpad, DpadAction>): DpadAction {
    val configured = custom[key]
    if (key == Dpad.RIGHT && !zapLeftRight && (configured == null || configured == DpadAction.DEFAULT)) {
        return DpadAction.INFO_READ_OSD
    }
    return when (val a = configured?.takeIf { it != DpadAction.DEFAULT }
        ?: if ((key == Dpad.LEFT || key == Dpad.RIGHT) == zapLeftRight) DpadAction.CHANNEL else DpadAction.PREVIOUS) {
        // Up/Left went down the list (and forward through watched channels); Down/Right up it (and back).
        DpadAction.CHANNEL -> if (key.delta < 0) DpadAction.CHANNEL_PREV else DpadAction.CHANNEL_NEXT
        DpadAction.PREVIOUS -> if (key.delta < 0) DpadAction.WATCHED_FORWARD else DpadAction.WATCHED_BACK
        else -> a
    }
}

/** The choices offered for an arrow (the old direction-less ones are left out). */
val DPAD_CHOICES = DpadAction.entries - DpadAction.DEFAULT - DpadAction.CHANNEL - DpadAction.PREVIOUS

/** -1 for Up and Left, 1 for Down and Right (the zap and previous-channel step). */
val Dpad.delta get() = if (this == Dpad.UP || this == Dpad.LEFT) -1 else 1

/** A channel's key for [AppSettings.channelAudioDelays]: its playlist and its id there (kept across playlist updates). */
fun channelDelayKey(providerId: Long, remoteId: String) = "$providerId:$remoteId"
/** "key=ms" lines (M3U ids are links, which may hold "=" or ";" but never a line break). */
fun parseChannelDelays(s: String): Map<String, Int> = s.lines().mapNotNull { l ->
    l.substringBeforeLast('=', "").takeIf { it.isNotEmpty() }?.let { k -> l.substringAfterLast('=').toIntOrNull()?.let { k to it } }
}.toMap()
fun Map<String, Int>.encodeChannelDelays() = entries.joinToString("\n") { "${it.key}=${it.value}" }

/** Settings › Movies & Series › Sort by: one order for every movie and series list (issue #11). */
enum class VodSort(@StringRes val labelRes: Int) { PLAYLIST(R.string.set_b_vod_sort_playlist), AZ(R.string.set_b_vod_sort_az), ADDED(R.string.set_b_vod_sort_added) }

enum class VodPreviewMode { OFF, MUTED, SOUND }

enum class SeriesAutoNextMode { OFF, COUNTDOWN, AT_END }

enum class HomeResumePosterSize(val labelRes: Int) {
    SMALL(R.string.set_home_resume_small), STANDARD(R.string.set_home_resume_standard), LARGE(R.string.set_home_resume_large)
}

enum class HomeHeaderSize(val labelRes: Int) {
    SMALL(R.string.set_home_header_small), STANDARD(R.string.set_home_header_standard), LARGE(R.string.set_home_header_large)
}

enum class HomeContentType { BOTH, MOVIES_ONLY, SERIES_ONLY }

enum class BackupDestination { LOCAL, DRIVE, BOTH }

data class AppSettings(
    val backupDestination: BackupDestination = BackupDestination.LOCAL,
    val backupLocalStorage: String = "internal",
    val backupUsbPath: String? = null,
    val homeResumePosterSize: HomeResumePosterSize = HomeResumePosterSize.STANDARD,
    val showHomePlatforms: Boolean = true,
    val homeHeaderSize: HomeHeaderSize = HomeHeaderSize.STANDARD,
    val homeContentType: HomeContentType = HomeContentType.BOTH,
    val excludedHomeLiveChannels: Set<String> = emptySet(),
    val homeGenres: Set<String> = emptySet(),
    /** Empty means every sport, independently of the SportsHub selection. */
    val homeSports: Set<String> = emptySet(),
    val pinnedAppPackages: List<String> = emptyList(),
    val favoriteWebRadiosJson: String = "",
    val hiddenWebRadioCountries: Set<String> = emptySet(),
    val theme: ThemeId = ThemeId.ASTRA_SAGE,
    val autoplayOnScroll: Boolean = false,
    val audioDecoder: AudioDecoder = AudioDecoder.SOFTWARE,
    val lastChannelOnStart: Boolean = false,
    val confirmExit: Boolean = true,
    val startOnBoot: Boolean = false,
    val epgUpdateIntervalHours: Int = 12,
    val epgUpdateOnStart: Boolean = false,
    val epgUpdateOnPlaylistChange: Boolean = true,
    val epgDaysToKeep: Int = 7,
    val epgPastDays: Int = 1,
    val epgTimeOffsetMinutes: Int = 0,
    val epgTimeOffsetSeconds: Int = 0,
    val reminderLeadMinutes: Int = 0,
    val lastLiveChannelId: Long? = null,
    val matchTvLanguage: Boolean = false,
    val logoOrder: List<LogoKind> = DEFAULT_LOGO_ORDER,
    val guideOrder: List<GuideKind> = DEFAULT_GUIDE_ORDER,
    val borrowSiblingGuide: Boolean = true,
    val hideHeaderChannels: Boolean = false,
    /** Channel names lose superscript / circled letters and symbols (ᴿᴬᵂ, ⓋⒾⓅ, ◉). */
    val removeNameSymbols: Boolean = false,
    val themeColour: ThemeColour = ThemeColour.DEFAULT,
    /** Selects each theme's Light or Dark palette. */
    val themeDark: Boolean = false,
    /** The clock at the top of the screen. */
    val showDateTime: Boolean = true,
    /** The date beside that clock. */
    val showDate: Boolean = true,
    val showPing: Boolean = false,
    /** The "Recently watched" category in the TV guide. */
    val showRecent: Boolean = true,
    /** Holding Up/Down in a category rail jumps to the top/bottom or the next playlist (#35); off = it scrolls row by row. */
    val railHoldJump: Boolean = true,
    /** Channel rows the Celestial/Liquid Glass guide shows: one of [guideRowChoices] for the header size. */
    val guideRows: Int = 5,
    /** Channel names and programme titles may wrap onto 2 lines in the guide grid. */
    val multiLineGuide: Boolean = false,
    /** Twice the guide's channel column, and the channel name beside the header logo (#20). */
    val wideGuideNames: Boolean = false,
    /** Open detail-page movies and episodes in another video player app. */
    val externalPlayer: Boolean = false,
    /** Device-local credential; deliberately excluded from backup DTOs. */
    /** Empty restores keyless mode after removing the personal key. */
    val openSubtitlesApiKey: String = "",
    val onlineSubtitleLanguage: String? = null,
    /** Movies and series start with subtitles in [subtitleLanguage] when available. */
    val subtitlesOn: Boolean = false,
    /** ISO 639-1 code; null = the TV's language. */
    val subtitleLanguage: String? = null,
    /** Folder backups are saved to (absolute path; needs all files access). Null = Downloads. Not backed up: per box. */
    val backupFolder: String? = null,
    /** Include media-server endpoints and library choices in file backups, never credentials. */
    val backupMediaServers: Boolean = true,
    val smbBackupFolder: String = "",
    val recordingOn: Boolean = false,
    val recordTo: org.imdtv.iptvtv.recording.RecStorage = org.imdtv.iptvtv.recording.RecStorage.INTERNAL,
    /** The chosen USB drive's recordings folder; null = the first drive found. Not backed up: per box. */
    val recordUsbPath: String? = null,
    val startEarlyMin: Int = 2,
    val endLateMin: Int = 5,
    val keepAwake: Boolean = true,
    val smbServer: String = "",
    val smbShare: String = "",
    val smbFolder: String = "",
    val smbUser: String = "",
    /** Stored encrypted (Secrets); never backed up. */
    val smbPassword: String = "",
    /** Live full screen: Left/Right zaps (Left = previous) instead of Up/Down. */
    val zapLeftRight: Boolean = false,
    /** Arrow actions full screen (#21), as [encodeDpadKeys] writes them; "" = every arrow DEFAULT. */
    val dpadKeys: String = "",
    val remoteButtons: String = "",
    val numberButtonsForChannels: Boolean = true,
    /** Multi-Watch uses picture-in-picture instead of the tile grid. */
    val multiPip: Boolean = false,
    /** Back in the live TV guide opens the playing channel full screen instead of going to the menu. */
    val backToFullScreen: Boolean = false,
    /** Back in a guide with a category rail opens the rail; Back there goes on to the menu (#31). Only while [backToFullScreen] is off. */
    val backToCategories: Boolean = false,
    /** Holding Back in the live TV guide does what a tap doesn't (full screen or the menu). */
    val holdBackOther: Boolean = true,
    /** Minutes without a key press in the live TV guide before the playing channel goes full screen; 0 = never. */
    val guideTimeoutMin: Int = 0,
    /** Sort by for Favourites (categories keep theirs in the database); null = not picked yet (see ChannelSort). */
    val favouritesSortBy: org.imdtv.iptvtv.data.db.SortBy? = null,
    val showChannelNumbers: Boolean = true,
    /** 13:05 instead of 1.05pm. */
    val clock24h: Boolean = true,
    val playerClock: PlayerClock = PlayerClock.OFF,
    val liveSubtitlesOn: Boolean = false,
    val videoAspect: VideoAspect = VideoAspect.AUTO,
    /** Settings › Channels › Merge channels, and its Merge options (each playlist also has its own switch). */
    val mergeChannels: Boolean = false,
    val mergeAcross: Boolean = false,
    val mergeBy: MergeBy = MergeBy.RESOLUTION,
    val vodTwoRows: Boolean = false,
    val vodPreviewMode: VodPreviewMode = VodPreviewMode.OFF,
    val seriesAutoNextMode: SeriesAutoNextMode = SeriesAutoNextMode.COUNTDOWN,
    val seriesIntroSkipButton: Boolean = true,
    val tvmazeImages: Boolean = true,
    val autoTranslateDescriptions: Boolean = true,
    val cacheMetadataLocally: Boolean = true,
    val tmdbEnabled: Boolean = true,
    val tmdbCredential: String = "",
    /** Legacy persisted fields retained for backup compatibility; prefixes/category/app now determine language. */
    val metadataLanguage: String = "auto",
    val metadataCroatian: Boolean = true,
    val marqueeEnabled: Boolean = true,
    val titleSize: TitleSize = TitleSize.LARGE,
    val vodTitleSize: TitleSize = TitleSize.LARGE,
    val epgTextSize: EpgTextSize = EpgTextSize.MEDIUM,
    val guideDisplay: GuideChannelDisplay = GuideChannelDisplay.NAME,
    val vodSort: VodSort = VodSort.PLAYLIST,
    val favoriteVodCategoriesJson: String = "",
    /** Parental controls (App behaviour); [parentalPin] and [parentalWord] are hashes (Pin.hash), never the PIN itself. */
    val parentalOn: Boolean = false,
    val parentalPin: String? = null,
    val parentalWord: String? = null,
    val ageLimit: org.imdtv.iptvtv.data.parental.AgeLimit = org.imdtv.iptvtv.data.parental.AgeLimit.A12,
    val unlockFor: org.imdtv.iptvtv.data.parental.UnlockFor = org.imdtv.iptvtv.data.parental.UnlockFor.APP,
    /** Playback › Catch-up: off hides every catch-up control, even on channels that have it. */
    val catchUpOn: Boolean = true,
    val headerSize: HeaderSize = HeaderSize.LARGE,
    val previewFade: Boolean = true,
    /** Other themes' [look]s by theme name, so a glass theme's colour/header/rows don't carry to another theme. */
    val themeLooks: Map<String, String> = emptyMap(),
    /** Open-source guide files (URLs) turned off in EPG sources: kept in the list, never imported or matched. */
    val guidesOff: Set<String> = emptySet(),
    /** Settings › Playlists › Update playlists every: each playlist (media servers too) is synced again once this old. */
    val playlistUpdateHours: Int = 24,
    /** SportsHub (#26): its tab after Recordings; nothing is fetched until the screen opens. */
    val sportsEventChannelsJson: String = "",
    val sportsTab: Boolean = true,
    val spoilerFree: Boolean = false,
    val sportsReminders: Boolean = false,
    /** Sport keys, including calendar sports, that Change sport cycles through. */
    val sports: Set<String> = org.imdtv.iptvtv.data.sports.Sport.entries.map { it.key }.toSet(),
    /** The sport SportsHub shows. */
    val sportsSport: String = "soccer",
    /** Followed leagues ("soccer/eng.1") and favourite teams ("soccer:362:Aston Villa"). */
    val sportsLeagues: Set<String> = emptySet(),
    val sportsTeams: Set<String> = emptySet(),
    /** Ordered stable "team:sport:id" / "league:sport/slug" row keys; favorites stay independent. */
    val sportsRowOrder: List<String> = emptyList(),
    val sportsPreviewFade: Boolean = false,
    /** A favourite team's finished game stays in the favourites box (off: it moves to the league list). */
    val sportsTeamResults: Boolean = false,
    /** A SportsHub card in focus for a moment switches the preview to its game; off: only the card menu's Preview does. */
    val sportsFocusPreview: Boolean = true,
    /** #52 Audio sync, -1000..1000 ms in 50 ms steps; + = sound later. */
    val audioDelayMs: Int = 0,
    /** Audio sync per live channel, overriding [audioDelayMs]: see [parseChannelDelays]. */
    val channelAudioDelays: String = "",
    /** #53 Buffer before playing, seconds; 0 = default. */
    val bufferSeconds: Int = 0,
    val timeshiftPreset: TimeshiftPreset = TimeshiftPreset.OFF,
    val timeshiftTarget: TimeshiftTarget = TimeshiftTarget.DEVICE,
    val timeshiftConnectionMode: TimeshiftConnectionMode = TimeshiftConnectionMode.AUTO,
    /** The custom category or Favourites [lastLiveChannelId] was played from (#63); null = its own category. */
    val lastLiveEntryKey: String? = null,
    val autoFrameRateMode: AutoFrameRateMode = AutoFrameRateMode.OFF,
) {
    /** The per-theme appearance: colour, mode, guide rows, header size, preview fade. */
    fun look() = listOf(themeColour.name, themeDark, guideRows, headerSize.name, previewFade).joinToString(";")

    /** Switch theme: stash this theme's look, bring back [t]'s (defaults the first time). */
    fun withTheme(t: ThemeId): AppSettings {
        if (t == theme) return this
        val looks = themeLooks + (theme.name to look())
        val v = looks[t.name]?.split(';').orEmpty()
        val d = AppSettings()
        return copy(theme = t, themeLooks = looks - t.name,
            themeColour = ThemeColour.entries.find { it.name == v.getOrNull(0) } ?: d.themeColour,
            themeDark = v.getOrNull(1)?.toBooleanStrictOrNull() ?: (t == ThemeId.ASTRA_OBSIDIAN || d.themeDark),
            guideRows = v.getOrNull(2)?.toIntOrNull() ?: d.guideRows,
            headerSize = HeaderSize.entries.find { it.name == v.getOrNull(3) } ?: d.headerSize,
            previewFade = v.getOrNull(4)?.toBooleanStrictOrNull() ?: d.previewFade,
        ).clamped()
    }

    /** Header size change: Channels in guide follows, so the guide keeps about the same row height. */
    fun withHeader(h: HeaderSize): AppSettings {
        val liquid = theme == ThemeId.LIQUID_GLASS
        val n = Math.round(guideRows / headerRowFactor(headerSize, liquid) * headerRowFactor(h, liquid))
        val choices = guideRowChoices(h, liquid)
        return copy(headerSize = h, guideRows = n.coerceIn(choices.first(), choices.last()))
    }

    /** Appearance › Reset: every Appearance setting (all themes' looks too) back to its default. */
    fun resetAppearance() = AppSettings().let { d ->
        copy(marqueeEnabled = d.marqueeEnabled, theme = d.theme, themeColour = d.themeColour, themeDark = d.themeDark, guideRows = d.guideRows, headerSize = d.headerSize,
            previewFade = d.previewFade, themeLooks = emptyMap(), multiLineGuide = d.multiLineGuide, wideGuideNames = d.wideGuideNames, showDateTime = d.showDateTime,
            showDate = d.showDate, clock24h = d.clock24h, playerClock = d.playerClock, epgTextSize = d.epgTextSize)
    }

    fun clamped() = copy(
        epgUpdateIntervalHours = epgUpdateIntervalHours.takeIf { it in EPG_INTERVALS } ?: 12,
        playlistUpdateHours = playlistUpdateHours.takeIf { it in EPG_INTERVALS } ?: 24,
        epgDaysToKeep = epgDaysToKeep.coerceIn(1, 14),
        epgPastDays = epgPastDays.coerceIn(0, 7),
        epgTimeOffsetMinutes = epgTimeOffsetMinutes.coerceIn(-720, 720),
        epgTimeOffsetSeconds = epgTimeOffsetSeconds.coerceIn(-120, 120),
        reminderLeadMinutes = reminderLeadMinutes.takeIf { it in setOf(0, 2, 5, 10) } ?: 0,
        startEarlyMin = startEarlyMin.takeIf { it in START_EARLY } ?: 2,
        endLateMin = endLateMin.takeIf { it in END_LATE } ?: 5,
        guideRows = guideRows.coerceIn(GUIDE_ROWS.first(), 15),
    )
}

/** Channels in guide choices with the Large header. */
val GUIDE_ROWS = listOf(5, 6, 7, 8, 9)

/**
 * How many more rows a header size fits than Large, on a 540dp-tall TV (1080p): the grid starts [shift] higher
 * (LiveGuideScreen: grid top 306dp Glass / 334dp Liquid, 12dp foot).
 */
fun headerRowFactor(h: HeaderSize, liquid: Boolean): Float {
    val area = 540f - (if (liquid) 334f else 306f) - 12f
    return (area + headerShiftDp(h)) / area
}

fun headerShiftDp(h: HeaderSize) = when (h) { HeaderSize.LARGE -> 0f; HeaderSize.MEDIUM -> 70f; HeaderSize.SMALL -> 130f }

/** Large's 5–9 rows, scaled to the header size (e.g. Small in Celestial Glass: 8–14). */
fun guideRowChoices(h: HeaderSize, liquid: Boolean): List<Int> =
    headerRowFactor(h, liquid).let { f -> (Math.round(GUIDE_ROWS.first() * f)..Math.round(GUIDE_ROWS.last() * f)).toList() }

/** The Subtitle language choices besides "TV language" (ISO 639-1); shown sorted by display name. */
val SUBTITLE_LANGUAGES = listOf("ar", "bg", "bs", "cs", "da", "de", "el", "en", "es", "et", "fa", "fi", "fr", "he", "hi", "hr",
    "hu", "id", "it", "ja", "ko", "nl", "no", "pl", "pt", "ro", "ru", "sr", "sk", "sv", "th", "tr")
