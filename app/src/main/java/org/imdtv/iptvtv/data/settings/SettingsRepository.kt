package org.imdtv.iptvtv.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map

data class DriveStoredTokens(val refreshToken: String, val accessToken: String, val expiresAtMs: Long)

/** AppSettings in the app's DataStore, alongside ProviderRepository's "active_provider_id". */
class SettingsRepository(private val prefs: DataStore<Preferences>) {
    private val whatsNewVersion = stringPreferencesKey("whats_new_version")
    val lastWhatsNewVersion: Flow<String?> = prefs.data.map { it[whatsNewVersion] }
    suspend fun markWhatsNewShown(version: String) { editPreferences { it[whatsNewVersion] = version } }
    private val homeResumePosterSize = stringPreferencesKey("home_resume_poster_size")
    private val showHomePlatforms = booleanPreferencesKey("show_home_platforms")
    private val homeHeaderSize = stringPreferencesKey("home_header_size")
    private val homeContentType = stringPreferencesKey("home_content_type")
    private val excludedHomeLiveChannels = stringSetPreferencesKey("excluded_home_live_channels")
    private val homeGenres = stringSetPreferencesKey("home_genres")
    private val homeSports = stringSetPreferencesKey("home_sports")
    private val theme = stringPreferencesKey("theme")
    private val pinnedAppPackages = stringPreferencesKey("pinned_app_packages")
    private val favoriteWebRadios = stringPreferencesKey("favorite_web_radios")
    private val hiddenWebRadioCountriesKey = stringSetPreferencesKey("hidden_web_radio_countries")
    private val themeColour = stringPreferencesKey("theme_colour")
    private val autoplay = booleanPreferencesKey("autoplay_on_scroll")
    private val decoder = stringPreferencesKey("audio_decoder")
    private val audioDelay = intPreferencesKey("audio_delay_ms")
    private val channelAudioDelays = stringPreferencesKey("channel_audio_delays")
    private val bufferSeconds = intPreferencesKey("buffer_seconds")
    private val lastChannelOnStart = booleanPreferencesKey("last_channel_on_start")
    private val confirmExit = booleanPreferencesKey("confirm_exit")
    private val zapLeftRight = booleanPreferencesKey("zap_left_right")
    private val dpadKeys = stringPreferencesKey("dpad_keys")
    private val remoteButtons = stringPreferencesKey("remote_buttons")
    private val numberButtons = booleanPreferencesKey("number_buttons_for_channels")
    private val multiPip = booleanPreferencesKey("multi_pip")
    private val backToFullScreen = booleanPreferencesKey("back_to_full_screen")
    private val backToCategories = booleanPreferencesKey("back_to_categories")
    private val showChannelNumbers = booleanPreferencesKey("show_channel_numbers")
    private val themeDark = booleanPreferencesKey("theme_dark")
    private val clock24h = booleanPreferencesKey("clock_24h")
    private val oldPlayerClock = booleanPreferencesKey("player_clock") // before Live TV only / Universal: true = Universal
    private val playerClock = stringPreferencesKey("player_clock_mode")
    private val showDate = booleanPreferencesKey("show_date")
    private val themeLooks = stringPreferencesKey("theme_looks")
    private val guidesOff = androidx.datastore.preferences.core.stringSetPreferencesKey("guides_off")
    private val spoilerFree = booleanPreferencesKey("spoiler_free")
    private val sportsEventChannelsJson = stringPreferencesKey("sports_event_channels_json")
    private val sportsReminders = booleanPreferencesKey("sports_reminders")
    private val sportsTab = booleanPreferencesKey("sports_tab")
    private val sports = androidx.datastore.preferences.core.stringSetPreferencesKey("sports")
    /** The sports that existed when [sports] was saved: one added since starts switched on. */
    private val sportsKnown = androidx.datastore.preferences.core.stringSetPreferencesKey("sports_known")
    private val sportsSport = stringPreferencesKey("sports_sport")
    private val sportsLeagues = androidx.datastore.preferences.core.stringSetPreferencesKey("sports_leagues")
    private val sportsTeams = androidx.datastore.preferences.core.stringSetPreferencesKey("sports_teams")
    private val sportsRowOrder = stringPreferencesKey("sports_row_order")
    private val sportsPreviewFade = booleanPreferencesKey("sports_preview_fade")
    private val sportsTeamResults = booleanPreferencesKey("sports_team_results")
    private val sportsFocusPreview = booleanPreferencesKey("sports_focus_preview")
    private val liveSubtitlesOn = booleanPreferencesKey("live_subtitles_on")
    private val videoAspect = stringPreferencesKey("video_aspect")
    private val mergeChannels = booleanPreferencesKey("merge_channels")
    private val mergeAcross = booleanPreferencesKey("merge_across")
    private val mergeBy = stringPreferencesKey("merge_by")
    private val vodTwoRows = booleanPreferencesKey("vod_two_rows")
    private val autoFrameRateMode = stringPreferencesKey("auto_frame_rate_mode")
    private val vodPreviewMode = stringPreferencesKey("vod_preview_mode")
    private val seriesAutoNextMode = stringPreferencesKey("series_auto_next_mode")
    private val seriesIntroSkipButton = booleanPreferencesKey("series_intro_skip_button")
    private val autoTranslateDescriptions = booleanPreferencesKey("auto_translate_descriptions")
    private val cacheMetadataLocally = booleanPreferencesKey("cache_metadata_locally")
    private val tmdbEnabled = booleanPreferencesKey("tmdb_enabled")
    private val tmdbCredential = stringPreferencesKey("tmdb_credential")
    private val metadataLanguage = stringPreferencesKey("metadata_language")
    private val metadataCroatian = booleanPreferencesKey("metadata_croatian")
    private val tvmazeImages = booleanPreferencesKey("tvmaze_images")
    private val marqueeEnabled = booleanPreferencesKey("marquee_enabled")
    private val titleSize = stringPreferencesKey("title_size")
    private val vodTitleSize = stringPreferencesKey("vod_title_size")
    private val epgTextSize = stringPreferencesKey("epg_text_size")
    private val guideLogos = booleanPreferencesKey("guide_logos") // read-only: the pre-"Channel display" switch
    private val guideDisplay = stringPreferencesKey("guide_display")
    private val vodSort = stringPreferencesKey("vod_sort")
    private val favoriteVodCategoriesJson = stringPreferencesKey("favorite_vod_categories_json")
    private val parentalOn = booleanPreferencesKey("parental_on")
    private val parentalPin = stringPreferencesKey("parental_pin")
    private val parentalWord = stringPreferencesKey("parental_word")
    private val ageLimit = stringPreferencesKey("age_limit")
    private val unlockFor = stringPreferencesKey("unlock_for")
    private val catchUpOn = booleanPreferencesKey("catch_up_on")
    private val holdBackOther = booleanPreferencesKey("hold_back_other")
    private val guideTimeoutMin = intPreferencesKey("guide_timeout_min")
    private val favouritesSortBy = stringPreferencesKey("favourites_sort_by")
    private val headerSize = stringPreferencesKey("header_size")
    private val previewFade = booleanPreferencesKey("preview_fade")
    private val startOnBoot = booleanPreferencesKey("start_on_boot")
    private val interval = intPreferencesKey("epg_update_interval_hours")
    private val playlistHours = intPreferencesKey("playlist_update_hours")
    private val epgOnStart = booleanPreferencesKey("epg_update_on_start")
    private val epgOnPlaylist = booleanPreferencesKey("epg_update_on_playlist_change")
    private val daysToKeep = intPreferencesKey("epg_days_to_keep")
    private val pastDays = intPreferencesKey("epg_past_days")
    private val epgTimeOffset = intPreferencesKey("epg_time_offset_minutes")
    private val epgTimeOffsetSeconds = intPreferencesKey("epg_time_offset_seconds")
    private val reminderLead = intPreferencesKey("reminder_lead_minutes")
    private val lastCompaction = longPreferencesKey("last_database_compaction_ms")
    private val lastChannel = longPreferencesKey("last_live_channel_id")
    private val lastEntry = stringPreferencesKey("last_live_entry_key")
    private val matchLanguage = booleanPreferencesKey("match_tv_language")
    private val logoOrder = stringPreferencesKey("logo_order")
    private val guideOrder = stringPreferencesKey("guide_order")
    /** Since "Your EPG sources" became a kind: an order here may leave it out on purpose; one under [guideOrder] predates it. */
    private val guideKinds = stringPreferencesKey("guide_kinds")
    // Single-choice settings before 2026-11-12, read once to seed the orders.
    private val oldLogoSource = stringPreferencesKey("logo_source")
    private val oldGuideSource = stringPreferencesKey("guide_source")
    private val borrowSibling = booleanPreferencesKey("borrow_sibling_guide")
    private val hideHeaders = booleanPreferencesKey("hide_header_channels")
    private val nameSymbols = booleanPreferencesKey("remove_name_symbols")
    private val showDateTime = booleanPreferencesKey("show_date_time")
    private val showPing = booleanPreferencesKey("show_ping")
    private val showRecent = booleanPreferencesKey("show_recent")
    private val railHoldJump = booleanPreferencesKey("rail_hold_jump")
    private val wideGuideNames = booleanPreferencesKey("wide_guide_names")
    private val externalPlayer = booleanPreferencesKey("external_player")
    private val guideRows = intPreferencesKey("guide_rows")
    private val multiLineGuide = booleanPreferencesKey("multi_line_guide")
    private val openSubtitlesApiKey = stringPreferencesKey("opensubtitles_api_key")
    private val onlineSubtitleLanguage = stringPreferencesKey("online_subtitle_language")
    private val subtitlesOn = booleanPreferencesKey("subtitles_on")
    private val subtitleLanguage = stringPreferencesKey("subtitle_language")
    private val smbBackupFolder = stringPreferencesKey("smb_backup_folder")
    private val driveRefreshToken = stringPreferencesKey("drive_refresh_token")
    private val driveAccessToken = stringPreferencesKey("drive_access_token")
    private val driveExpiresAt = stringPreferencesKey("drive_expires_at_ms")
    private val backupDestination = stringPreferencesKey("backup_destination")
    private val backupLocalStorage = stringPreferencesKey("backup_local_storage")
    private val backupUsbPath = stringPreferencesKey("backup_usb_path")
    private val backupFolder = stringPreferencesKey("backup_folder")
    private val backupMediaServers = booleanPreferencesKey("backup_media_servers")
    private val recordingOn = booleanPreferencesKey("recording_on")
    private val recordTo = stringPreferencesKey("record_to")
    private val recordUsbPath = stringPreferencesKey("record_usb_path")
    private val startEarly = intPreferencesKey("start_early_min")
    private val endLate = intPreferencesKey("end_late_min")
    private val keepAwake = booleanPreferencesKey("keep_awake")
    private val smbServer = stringPreferencesKey("smb_server")
    private val smbShare = stringPreferencesKey("smb_share")
    private val smbFolder = stringPreferencesKey("smb_folder")
    private val smbUser = stringPreferencesKey("smb_user")
    private val smbPassword = stringPreferencesKey("smb_password")

    private val timeshiftPreset = stringPreferencesKey("timeshift_preset")
    private val timeshiftConnectionMode = stringPreferencesKey("timeshift_connection_mode")
    private val timeshiftTarget = stringPreferencesKey("timeshift_target")

    val settings: Flow<AppSettings> = prefs.data.onStart { editPreferences {} }.map { it.toSettings() }.distinctUntilChanged()
    val driveConnected: Flow<Boolean> = prefs.data.map {
        !org.imdtv.iptvtv.data.security.Secrets.decrypt(it[driveRefreshToken]).isNullOrEmpty()
    }.distinctUntilChanged()

    suspend fun driveTokens(): DriveStoredTokens? {
        val values = prefs.data.first()
        val refresh = org.imdtv.iptvtv.data.security.Secrets.decrypt(values[driveRefreshToken])
        val access = org.imdtv.iptvtv.data.security.Secrets.decrypt(values[driveAccessToken])
        val expires = org.imdtv.iptvtv.data.security.Secrets.decrypt(values[driveExpiresAt])?.toLongOrNull()
        if (refresh.isNullOrEmpty() || access == null || expires == null) return null
        return DriveStoredTokens(refresh, access, expires)
    }

    suspend fun saveDriveTokens(refreshToken: String, accessToken: String, expiresAtMs: Long) {
        require(refreshToken.isNotBlank() && accessToken.isNotBlank())
        editPreferences {
            listOf(driveRefreshToken, driveAccessToken, driveExpiresAt).forEach { key -> org.imdtv.iptvtv.data.security.Secrets.forgetCached(it[key]) }
            it[driveRefreshToken] = org.imdtv.iptvtv.data.security.Secrets.encryptRequired(refreshToken)
            it[driveAccessToken] = org.imdtv.iptvtv.data.security.Secrets.encryptRequired(accessToken)
            it[driveExpiresAt] = org.imdtv.iptvtv.data.security.Secrets.encryptRequired(expiresAtMs.toString())
        }
    }

    suspend fun disconnectDrive() {
        editPreferences {
            listOf(driveRefreshToken, driveAccessToken, driveExpiresAt).forEach { key -> org.imdtv.iptvtv.data.security.Secrets.forgetCached(it[key]) }
            it.remove(driveRefreshToken)
            it.remove(driveAccessToken)
            it.remove(driveExpiresAt)
        }
    }

    suspend fun lastCompactionOrInitialize(now: Long): Long =
        editPreferences { if (it[lastCompaction] == null) it[lastCompaction] = now }[lastCompaction]!!

    suspend fun recordCompaction(now: Long) {
        editPreferences { it[lastCompaction] = now }
    }

    suspend fun update(change: (AppSettings) -> AppSettings) {
        editPreferences { p -> p.write(change(p.toSettings()).clamped()) }
    }

    // Initialize before any preference write: empty stores are new installations.
    private suspend fun editPreferences(block: suspend (MutablePreferences) -> Unit): Preferences = prefs.edit { p ->
        if (p[homeHeaderSize] == null) {
            p[homeHeaderSize] = (if (p.asMap().isEmpty()) HomeHeaderSize.STANDARD else HomeHeaderSize.LARGE).name
        }
        block(p)
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            backupDestination = BackupDestination.entries.find { it.name == this[backupDestination] } ?: BackupDestination.LOCAL,
            backupLocalStorage = this[backupLocalStorage]?.takeIf { it in listOf("internal", "usb", "smb") } ?: "internal",
            backupUsbPath = this[backupUsbPath],
            homeResumePosterSize = HomeResumePosterSize.entries.find { it.name == this[homeResumePosterSize] } ?: HomeResumePosterSize.STANDARD,
            showHomePlatforms = this[showHomePlatforms] ?: true,
            homeHeaderSize = HomeHeaderSize.entries.find { it.name == this[homeHeaderSize] } ?: HomeHeaderSize.LARGE,
            homeContentType = HomeContentType.entries.find { it.name == this[homeContentType] } ?: HomeContentType.BOTH,
            excludedHomeLiveChannels = this[excludedHomeLiveChannels].orEmpty(),
            homeGenres = this[homeGenres].orEmpty().intersect(org.imdtv.iptvtv.ui.home.HomeGenre.entries.map { it.name }.toSet()),
            homeSports = this[homeSports].orEmpty().intersect(org.imdtv.iptvtv.data.sports.Sport.entries.map { it.key }.toSet()),
            favoriteWebRadiosJson = this[favoriteWebRadios].orEmpty(),
            hiddenWebRadioCountries = this[hiddenWebRadioCountriesKey]?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet(),
            pinnedAppPackages = this[pinnedAppPackages]?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            theme = this[theme]?.let { themeIdOf(it) } ?: d.theme,
            themeColour = ThemeColour.entries.find { it.name == this[themeColour] } ?: d.themeColour,
            autoplayOnScroll = this[autoplay] ?: d.autoplayOnScroll,
            autoFrameRateMode = AutoFrameRateMode.entries.find { it.name == this[autoFrameRateMode] } ?: AutoFrameRateMode.OFF,
            audioDecoder = this[decoder]?.let { n -> AudioDecoder.entries.find { it.name == n } } ?: d.audioDecoder,
            audioDelayMs = this[audioDelay] ?: d.audioDelayMs,
            channelAudioDelays = this[channelAudioDelays] ?: d.channelAudioDelays,
            bufferSeconds = this[bufferSeconds] ?: d.bufferSeconds,
            timeshiftPreset = TimeshiftPreset.entries.find { it.name == this[timeshiftPreset] } ?: TimeshiftPreset.OFF,
            timeshiftConnectionMode = TimeshiftConnectionMode.entries.find { it.name == this[timeshiftConnectionMode] } ?: TimeshiftConnectionMode.AUTO,
            timeshiftTarget = TimeshiftTarget.entries.find { it.name == this[timeshiftTarget] } ?: TimeshiftTarget.DEVICE,
            lastChannelOnStart = this[lastChannelOnStart] ?: d.lastChannelOnStart,
            confirmExit = this[confirmExit] ?: d.confirmExit,
            zapLeftRight = this[zapLeftRight] ?: d.zapLeftRight,
            dpadKeys = this[dpadKeys] ?: d.dpadKeys,
            remoteButtons = this[remoteButtons] ?: d.remoteButtons,
            numberButtonsForChannels = this[numberButtons] ?: d.numberButtonsForChannels,
            multiPip = this[multiPip] ?: d.multiPip,
            backToFullScreen = this[backToFullScreen] ?: d.backToFullScreen,
            backToCategories = this[backToCategories] ?: d.backToCategories,
            showChannelNumbers = this[showChannelNumbers] ?: d.showChannelNumbers,
            themeDark = this[themeDark] ?: d.themeDark,
            clock24h = this[clock24h] ?: d.clock24h,
            playerClock = PlayerClock.entries.find { it.name == this[playerClock] }
                ?: this[oldPlayerClock]?.let { if (it) PlayerClock.ALL else PlayerClock.OFF } ?: d.playerClock,
            showDate = this[showDate] ?: d.showDate,
            guidesOff = this[guidesOff].orEmpty(),
            sportsEventChannelsJson = this[sportsEventChannelsJson].orEmpty(),
            sportsTab = this[sportsTab] ?: d.sportsTab, spoilerFree = this[spoilerFree] ?: d.spoilerFree, sportsReminders = this[sportsReminders] ?: d.sportsReminders, sports = migrateSportsSelection(this[sports], this[sportsKnown], d.sports), sportsSport = this[sportsSport] ?: d.sportsSport,
            sportsLeagues = this[sportsLeagues] ?: d.sportsLeagues, sportsTeams = this[sportsTeams] ?: d.sportsTeams,
            sportsRowOrder = runCatching {
                val rows = org.json.JSONArray(this[sportsRowOrder] ?: "[]")
                (0 until rows.length()).map { rows.getString(it) }.distinct()
            }.getOrDefault(emptyList()),
            sportsPreviewFade = this[sportsPreviewFade] ?: d.sportsPreviewFade, sportsTeamResults = this[sportsTeamResults] ?: d.sportsTeamResults,
            sportsFocusPreview = this[sportsFocusPreview] ?: d.sportsFocusPreview,
            themeLooks = this[themeLooks]?.split('|')?.mapNotNull { e -> e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap().orEmpty(),
            liveSubtitlesOn = this[liveSubtitlesOn] ?: d.liveSubtitlesOn,
            videoAspect = VideoAspect.entries.find { it.name == this[videoAspect] } ?: d.videoAspect,
            mergeChannels = this[mergeChannels] ?: d.mergeChannels,
            mergeAcross = this[mergeAcross] ?: d.mergeAcross,
            mergeBy = MergeBy.entries.find { it.name == this[mergeBy] } ?: d.mergeBy,
            vodTwoRows = this[vodTwoRows] ?: d.vodTwoRows,
            vodPreviewMode = VodPreviewMode.entries.find { it.name == this[vodPreviewMode] } ?: VodPreviewMode.OFF,
            seriesAutoNextMode = SeriesAutoNextMode.entries.find { it.name == this[seriesAutoNextMode] } ?: d.seriesAutoNextMode,
            seriesIntroSkipButton = this[seriesIntroSkipButton] ?: d.seriesIntroSkipButton,
            tvmazeImages = this[tvmazeImages] ?: d.tvmazeImages,
            autoTranslateDescriptions = this[autoTranslateDescriptions] ?: true,
            cacheMetadataLocally = this[cacheMetadataLocally] ?: true,
            tmdbEnabled = this[tmdbEnabled] ?: true,
            tmdbCredential = org.imdtv.iptvtv.data.security.Secrets.decrypt(this[tmdbCredential]).orEmpty(),
            metadataLanguage = this[metadataLanguage] ?: "auto",
            metadataCroatian = this[metadataCroatian] ?: true,
            marqueeEnabled = this[marqueeEnabled] ?: d.marqueeEnabled,
            titleSize = TitleSize.entries.find { it.name == this[titleSize] } ?: d.titleSize,
            vodTitleSize = TitleSize.entries.find { it.name == this[vodTitleSize] } ?: d.vodTitleSize,
            epgTextSize = EpgTextSize.entries.find { it.name == this[epgTextSize] } ?: d.epgTextSize,
            guideDisplay = GuideChannelDisplay.entries.find { it.name == this[guideDisplay] } ?: if (this[guideLogos] == true) GuideChannelDisplay.LOGO else d.guideDisplay,
            vodSort = VodSort.entries.find { it.name == this[vodSort] } ?: d.vodSort,
            favoriteVodCategoriesJson = this[favoriteVodCategoriesJson].orEmpty(),
            parentalOn = this[parentalOn] ?: d.parentalOn,
            parentalPin = this[parentalPin], parentalWord = this[parentalWord],
            ageLimit = org.imdtv.iptvtv.data.parental.AgeLimit.entries.find { it.name == this[ageLimit] } ?: d.ageLimit,
            unlockFor = org.imdtv.iptvtv.data.parental.UnlockFor.entries.find { it.name == this[unlockFor] } ?: d.unlockFor,
            catchUpOn = this[catchUpOn] ?: d.catchUpOn,
            holdBackOther = this[holdBackOther] ?: d.holdBackOther,
            guideTimeoutMin = this[guideTimeoutMin] ?: d.guideTimeoutMin,
            favouritesSortBy = this[favouritesSortBy]?.let { n -> org.imdtv.iptvtv.data.db.SortBy.entries.find { it.name == n } },
            headerSize = HeaderSize.entries.find { it.name == this[headerSize] } ?: d.headerSize,
            previewFade = this[previewFade] ?: d.previewFade,
            startOnBoot = this[startOnBoot] ?: d.startOnBoot,
            epgUpdateIntervalHours = this[interval] ?: d.epgUpdateIntervalHours,
            playlistUpdateHours = this[playlistHours] ?: d.playlistUpdateHours,
            epgUpdateOnStart = this[epgOnStart] ?: d.epgUpdateOnStart,
            epgUpdateOnPlaylistChange = this[epgOnPlaylist] ?: d.epgUpdateOnPlaylistChange,
            epgDaysToKeep = this[daysToKeep] ?: d.epgDaysToKeep,
            epgPastDays = this[pastDays] ?: d.epgPastDays,
            epgTimeOffsetMinutes = this[epgTimeOffset] ?: d.epgTimeOffsetMinutes,
            epgTimeOffsetSeconds = this[epgTimeOffsetSeconds] ?: 0,
            reminderLeadMinutes = this[reminderLead] ?: d.reminderLeadMinutes,
            lastLiveChannelId = this[lastChannel],
            lastLiveEntryKey = this[lastEntry],
            matchTvLanguage = this[matchLanguage] ?: d.matchTvLanguage,
            logoOrder = order(this[logoOrder] ?: this[oldLogoSource]?.let(OLD_LOGO::get), LogoKind.entries) ?: d.logoOrder,
            guideOrder = order(this[guideKinds], GuideKind.entries)
                ?: order(this[guideOrder] ?: this[oldGuideSource]?.let(OLD_GUIDE::get), GuideKind.entries)?.let(::withUserGuides)
                ?: d.guideOrder,
            borrowSiblingGuide = this[borrowSibling] ?: d.borrowSiblingGuide,
            hideHeaderChannels = this[hideHeaders] ?: d.hideHeaderChannels,
            removeNameSymbols = this[nameSymbols] ?: d.removeNameSymbols,
            showDateTime = this[showDateTime] ?: d.showDateTime,
            showPing = this[showPing] ?: d.showPing,
            showRecent = this[showRecent] ?: d.showRecent,
            railHoldJump = this[railHoldJump] ?: d.railHoldJump,
            wideGuideNames = this[wideGuideNames] ?: d.wideGuideNames,
            externalPlayer = this[externalPlayer] ?: d.externalPlayer,
            guideRows = this[guideRows] ?: d.guideRows,
            multiLineGuide = this[multiLineGuide] ?: d.multiLineGuide,
            openSubtitlesApiKey = org.imdtv.iptvtv.data.security.Secrets.decrypt(this[openSubtitlesApiKey]).orEmpty(),
            onlineSubtitleLanguage = this[onlineSubtitleLanguage],
            subtitlesOn = this[subtitlesOn] ?: d.subtitlesOn,
            subtitleLanguage = this[subtitleLanguage],
            backupFolder = this[backupFolder],
            backupMediaServers = this[backupMediaServers] ?: d.backupMediaServers,
            smbBackupFolder = this[smbBackupFolder] ?: "",
            recordingOn = this[recordingOn] ?: d.recordingOn,
            recordTo = org.imdtv.iptvtv.recording.RecStorage.entries.find { it.name == this[recordTo] } ?: d.recordTo,
            recordUsbPath = this[recordUsbPath],
            startEarlyMin = this[startEarly] ?: d.startEarlyMin,
            endLateMin = this[endLate] ?: d.endLateMin,
            keepAwake = this[keepAwake] ?: d.keepAwake,
            smbServer = this[smbServer] ?: "",
            smbShare = this[smbShare] ?: "",
            smbFolder = this[smbFolder] ?: "",
            smbUser = this[smbUser] ?: "",
            smbPassword = org.imdtv.iptvtv.data.security.Secrets.decrypt(this[smbPassword]) ?: "",
        ).let { if (it.theme in APPEARANCE_THEMES) it else it.withTheme(ThemeId.CELESTIAL_GLASS) }.clamped()
    }

    private fun MutablePreferences.write(s: AppSettings) {
        this[backupDestination] = s.backupDestination.name
        this[backupLocalStorage] = s.backupLocalStorage
        s.backupUsbPath?.let { this[backupUsbPath] = it } ?: remove(backupUsbPath)
        this[homeResumePosterSize] = s.homeResumePosterSize.name
        this[showHomePlatforms] = s.showHomePlatforms
        this[homeHeaderSize] = s.homeHeaderSize.name
        this[homeContentType] = s.homeContentType.name
        this[homeGenres] = s.homeGenres
        this[excludedHomeLiveChannels] = s.excludedHomeLiveChannels
        this[homeSports] = s.homeSports
        this[pinnedAppPackages] = s.pinnedAppPackages.joinToString("\n")
        this[favoriteWebRadios] = s.favoriteWebRadiosJson
        this[hiddenWebRadioCountriesKey] = s.hiddenWebRadioCountries
        this[theme] = s.theme.name
        this[themeColour] = s.themeColour.name
        this[autoplay] = s.autoplayOnScroll
        this[autoFrameRateMode] = s.autoFrameRateMode.name
        this[decoder] = s.audioDecoder.name
        this[audioDelay] = s.audioDelayMs
        this[channelAudioDelays] = s.channelAudioDelays
        this[bufferSeconds] = s.bufferSeconds
        this[timeshiftPreset] = s.timeshiftPreset.name
        this[timeshiftTarget] = s.timeshiftTarget.name
        this[timeshiftConnectionMode] = s.timeshiftConnectionMode.name
        this[lastChannelOnStart] = s.lastChannelOnStart
        this[confirmExit] = s.confirmExit
        this[zapLeftRight] = s.zapLeftRight
        this[dpadKeys] = s.dpadKeys
        this[remoteButtons] = s.remoteButtons
        this[numberButtons] = s.numberButtonsForChannels
        this[multiPip] = s.multiPip
        this[backToFullScreen] = s.backToFullScreen
        this[backToCategories] = s.backToCategories
        this[showChannelNumbers] = s.showChannelNumbers
        this[themeDark] = s.themeDark
        this[clock24h] = s.clock24h
        this[playerClock] = s.playerClock.name
        this[showDate] = s.showDate
        this[guidesOff] = s.guidesOff
        this[sportsEventChannelsJson] = s.sportsEventChannelsJson
        this[spoilerFree] = s.spoilerFree; this[sportsReminders] = s.sportsReminders; this[sportsTab] = s.sportsTab; this[sports] = s.sports; this[sportsKnown] = AppSettings().sports; this[sportsSport] = s.sportsSport
        this[sportsLeagues] = s.sportsLeagues; this[sportsTeams] = s.sportsTeams; this[sportsPreviewFade] = s.sportsPreviewFade; this[sportsTeamResults] = s.sportsTeamResults; this[sportsFocusPreview] = s.sportsFocusPreview
        this[sportsRowOrder] = org.json.JSONArray(s.sportsRowOrder.distinct()).toString()
        this[themeLooks] = s.themeLooks.entries.joinToString("|") { "${it.key}=${it.value}" }
        this[liveSubtitlesOn] = s.liveSubtitlesOn
        this[videoAspect] = s.videoAspect.name
        this[mergeChannels] = s.mergeChannels
        this[mergeAcross] = s.mergeAcross
        this[mergeBy] = s.mergeBy.name
        this[vodTwoRows] = s.vodTwoRows
        this[vodPreviewMode] = s.vodPreviewMode.name
        this[seriesAutoNextMode] = s.seriesAutoNextMode.name
        this[seriesIntroSkipButton] = s.seriesIntroSkipButton
        this[tvmazeImages] = s.tvmazeImages
        this[autoTranslateDescriptions] = s.autoTranslateDescriptions
        this[cacheMetadataLocally] = s.cacheMetadataLocally
        this[tmdbEnabled] = s.tmdbEnabled
        this[metadataLanguage] = s.metadataLanguage
        this[metadataCroatian] = s.metadataCroatian
        if (org.imdtv.iptvtv.data.security.Secrets.decrypt(this[tmdbCredential]).orEmpty() != s.tmdbCredential)
            this[tmdbCredential] = org.imdtv.iptvtv.data.security.Secrets.encrypt(s.tmdbCredential).orEmpty()
        this[marqueeEnabled] = s.marqueeEnabled
        this[titleSize] = s.titleSize.name
        this[vodTitleSize] = s.vodTitleSize.name
        this[epgTextSize] = s.epgTextSize.name
        this[guideDisplay] = s.guideDisplay.name
        this[vodSort] = s.vodSort.name
        this[favoriteVodCategoriesJson] = s.favoriteVodCategoriesJson
        this[parentalOn] = s.parentalOn
        if (s.parentalPin != null) this[parentalPin] = s.parentalPin else remove(parentalPin)
        if (s.parentalWord != null) this[parentalWord] = s.parentalWord else remove(parentalWord)
        this[ageLimit] = s.ageLimit.name
        this[unlockFor] = s.unlockFor.name
        this[catchUpOn] = s.catchUpOn
        this[holdBackOther] = s.holdBackOther
        this[guideTimeoutMin] = s.guideTimeoutMin
        s.favouritesSortBy?.let { this[favouritesSortBy] = it.name } ?: remove(favouritesSortBy)
        this[headerSize] = s.headerSize.name
        this[previewFade] = s.previewFade
        this[startOnBoot] = s.startOnBoot
        this[interval] = s.epgUpdateIntervalHours
        this[playlistHours] = s.playlistUpdateHours
        this[epgOnStart] = s.epgUpdateOnStart
        this[epgOnPlaylist] = s.epgUpdateOnPlaylistChange
        this[daysToKeep] = s.epgDaysToKeep
        this[pastDays] = s.epgPastDays
        this[epgTimeOffset] = s.epgTimeOffsetMinutes
        this[epgTimeOffsetSeconds] = s.epgTimeOffsetSeconds
        this[reminderLead] = s.reminderLeadMinutes
        this[matchLanguage] = s.matchTvLanguage
        this[logoOrder] = s.logoOrder.joinToString(",") { it.name }
        this[guideKinds] = s.guideOrder.joinToString(",") { it.name }
        this[borrowSibling] = s.borrowSiblingGuide
        this[hideHeaders] = s.hideHeaderChannels
        this[nameSymbols] = s.removeNameSymbols
        this[showDateTime] = s.showDateTime
        this[showPing] = s.showPing
        this[showRecent] = s.showRecent
        this[railHoldJump] = s.railHoldJump
        this[wideGuideNames] = s.wideGuideNames
        this[externalPlayer] = s.externalPlayer
        val cleanSubtitleKey = org.imdtv.iptvtv.data.subtitles.OnlineSubtitleRepository.cleanApiKey(s.openSubtitlesApiKey)
        if (cleanSubtitleKey.isEmpty()) remove(openSubtitlesApiKey)
        else if (org.imdtv.iptvtv.data.security.Secrets.decrypt(this[openSubtitlesApiKey]).orEmpty() != cleanSubtitleKey)
            this[openSubtitlesApiKey] = org.imdtv.iptvtv.data.security.Secrets.encryptRequired(cleanSubtitleKey)
        s.onlineSubtitleLanguage?.let { this[onlineSubtitleLanguage] = it } ?: remove(onlineSubtitleLanguage)
        this[subtitlesOn] = s.subtitlesOn
        this[guideRows] = s.guideRows
        this[multiLineGuide] = s.multiLineGuide
        s.subtitleLanguage?.let { this[subtitleLanguage] = it } ?: remove(subtitleLanguage)
        s.backupFolder?.let { this[backupFolder] = it } ?: remove(backupFolder)
        this[backupMediaServers] = s.backupMediaServers
        s.lastLiveChannelId?.let { this[lastChannel] = it } ?: remove(lastChannel)
        s.lastLiveEntryKey?.let { this[lastEntry] = it } ?: remove(lastEntry)
        this[recordingOn] = s.recordingOn
        this[recordTo] = s.recordTo.name
        s.recordUsbPath?.let { this[recordUsbPath] = it } ?: remove(recordUsbPath)
        this[startEarly] = s.startEarlyMin
        this[endLate] = s.endLateMin
        this[keepAwake] = s.keepAwake
        this[smbServer] = s.smbServer
        this[smbShare] = s.smbShare
        this[smbFolder] = s.smbFolder
        this[smbBackupFolder] = s.smbBackupFolder
        this[smbUser] = s.smbUser
        // Re-encrypt only when changed: Secrets.encrypt of the same text gives a new ciphertext each time.
        if (org.imdtv.iptvtv.data.security.Secrets.decrypt(this[smbPassword]).orEmpty() != s.smbPassword) {
            this[smbPassword] = org.imdtv.iptvtv.data.security.Secrets.encrypt(s.smbPassword).orEmpty()
        }
    }

    private companion object {
        val OLD_LOGO = mapOf("PLAYLIST" to "PLAYLIST", "PLAYLIST_FILLED" to "PLAYLIST,OPEN_SOURCE", "TV_LOGOS" to "OPEN_SOURCE",
            "MY_PACK" to "PACK,PLAYLIST", "MY_PACK_FILLED" to "PACK,OPEN_SOURCE,PLAYLIST")
        val OLD_GUIDE = mapOf("PLAYLIST" to "PLAYLIST", "PLAYLIST_FILLED" to "PLAYLIST,OPEN_SOURCE", "EPGSHARE" to "OPEN_SOURCE")

        /** Known names in order, no repeats; null when nothing usable is left (the first priority can't be empty). */
        fun <T : Enum<T>> order(s: String?, all: List<T>): List<T>? =
            s?.split(',')?.mapNotNull { n -> all.find { it.name == n.trim() } }?.distinct()?.takeIf { it.isNotEmpty() }
    }
}

/** Preserve choices for known sports; enable newly introduced default keys once, including calendars.
 * Legacy installations have no sportsKnown: retain the existing 0.7 migration baseline.
 * Encoding settings stores the complete current default key set in sportsKnown.
 */
internal fun migrateSportsSelection(selected: Set<String>?, known: Set<String>?, defaults: Set<String>): Set<String> =
    selected?.let { it + (defaults - (known ?: SPORTS_0_7)) } ?: defaults

/** The sports before "sports_known" was saved (0.7.x). */
private val SPORTS_0_7 = setOf("soccer", "football", "basketball", "hockey", "rugby", "cricket")
