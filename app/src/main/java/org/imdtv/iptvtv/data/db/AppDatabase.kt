package org.imdtv.iptvtv.data.db

import org.imdtv.iptvtv.data.settings.SettingsRepository
import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    version = 33,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11), AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13), AutoMigration(from = 13, to = 14), AutoMigration(from = 14, to = 15), AutoMigration(from = 15, to = 16), AutoMigration(from = 16, to = 17), AutoMigration(from = 17, to = 18), AutoMigration(from = 18, to = 19), AutoMigration(from = 19, to = 20, spec = AppDatabase.MergeSettingsGlobal::class), AutoMigration(from = 20, to = 21), AutoMigration(from = 21, to = 22), AutoMigration(from = 22, to = 23), AutoMigration(from = 23, to = 24, spec = AppDatabase.SortByColumn::class), AutoMigration(from = 24, to = 25), AutoMigration(from = 25, to = 26), AutoMigration(from = 26, to = 27), AutoMigration(from = 27, to = 28)] /* 13 (a programme index) was never released: 11 -> 14 skips it, see MIGRATION_11_14 */, // 4: (providerId, categoryId) on movie/series for fast category counts
    entities = [
        RemotePlaylistBinding::class, ProviderEntity::class, CategoryEntity::class, ChannelEntity::class, MovieEntity::class,
        SeriesEntity::class, EpisodeEntity::class, EpgSourceEntity::class, EpgChannelEntity::class,
        SeriesRuleEntity::class, SeriesEpisodeHistoryEntity::class,
        ProgrammeEntity::class, EpgLinkEntity::class, NameRuleEntity::class, HideRuleEntity::class,
        VodWatchlistEntity::class, FavouriteEntity::class, ProgressEntity::class, RecentChannelEntity::class, ReminderEntity::class,
        CustomGroupEntity::class, CustomGroupChannelEntity::class, org.imdtv.iptvtv.recording.RecordingEntity::class,
        org.imdtv.iptvtv.recording.DeletedRecordingEntity::class,
    ],
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    private val compaction = kotlinx.coroutines.sync.Mutex()

    /** Best-effort maintenance outside transactions and off the UI thread. Busy readers can defer it. */
    suspend fun compactDatabase(settings: SettingsRepository): Unit = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (!compaction.tryLock()) return@withContext
        try {
            runCatching {
                val now = System.currentTimeMillis()
                if (now - settings.lastCompactionOrInitialize(now) < 7L * 24 * 60 * 60 * 1000) return@runCatching
                val db = openHelper.writableDatabase
                if (db.inTransaction()) return@runCatching
                val busy = db.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                    !it.moveToFirst() || it.getInt(0) != 0
                }
                if (busy) return@runCatching
                db.execSQL("VACUUM")
                settings.recordCompaction(System.currentTimeMillis())
                // VACUUM itself writes to the WAL; return those pages to the database file too.
                db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w("AppDatabase", "Database compaction deferred")
            }
        } finally {
            compaction.unlock()
        }
        Unit
    }

    /** 18–19 (never released) kept merge settings per playlist; they moved to the app settings, leaving one switch per playlist. */
    @androidx.room.DeleteColumn.Entries(
        androidx.room.DeleteColumn(tableName = "provider", columnName = "mergeDuplicates"),
        androidx.room.DeleteColumn(tableName = "provider", columnName = "mergeBy"),
        androidx.room.DeleteColumn(tableName = "provider", columnName = "mergeAcross"),
    )
    class MergeSettingsGlobal : androidx.room.migration.AutoMigrationSpec
    /** 22–23 (never released) had A–Z / Playlist switches; one sortBy replaces them. A category whose channels were moved,
     *  and every one of your categories (always listed in their own order before), start as MANUAL. */
    @androidx.room.DeleteColumn.Entries(
        androidx.room.DeleteColumn(tableName = "category", columnName = "sortAZ"),
        androidx.room.DeleteColumn(tableName = "category", columnName = "sortPlaylist"),
        androidx.room.DeleteColumn(tableName = "custom_group", columnName = "sortAZ"),
        androidx.room.DeleteColumn(tableName = "custom_group", columnName = "sortPlaylist"),
    )
    class SortByColumn : androidx.room.migration.AutoMigrationSpec {
        override fun onPostMigrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("UPDATE category SET sortBy = 'MANUAL' WHERE id IN (SELECT categoryId FROM channel WHERE sortOrder IS NOT NULL)")
            db.execSQL("UPDATE custom_group SET sortBy = 'MANUAL'")
        }
    }
    abstract fun remotePlaylistBindingDao(): RemotePlaylistBindingDao
    abstract fun providerDao(): ProviderDao
    abstract fun categoryDao(): CategoryDao
    abstract fun channelDao(): ChannelDao
    abstract fun movieDao(): MovieDao
    abstract fun seriesDao(): SeriesDao
    abstract fun programmeDao(): ProgrammeDao
    abstract fun epgDao(): EpgDao
    abstract fun ruleDao(): RuleDao
    abstract fun vodWatchlistDao(): VodWatchlistDao
    abstract fun favouriteDao(): FavouriteDao
    abstract fun progressDao(): ProgressDao
    abstract fun customGroupDao(): CustomGroupDao
    abstract fun recentDao(): RecentDao
    abstract fun reminderDao(): ReminderDao
    abstract fun seriesRuleDao(): SeriesRuleDao
    abstract fun recordingDao(): org.imdtv.iptvtv.recording.RecordingDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "iptv.db")
                .addMigrations(MIGRATION_11_14, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33).build()

        /** 0.5.0 -> 0.5.1: only the playlist's contentOff. Room takes this longest step, so released installs never
         *  build v13's programme index (a minute and a half of black screen on a big guide). */
        val MIGRATION_11_14 = object : androidx.room.migration.Migration(11, 14) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) =
                db.execSQL("ALTER TABLE `provider` ADD COLUMN `contentOff` TEXT NOT NULL DEFAULT ''")
        }
        val MIGRATION_28_29 = object : androidx.room.migration.Migration(28, 29) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) =
                db.execSQL("ALTER TABLE `recording` ADD COLUMN `watched` INTEGER NOT NULL DEFAULT 0")
        }
        val MIGRATION_32_33 = object : androidx.room.migration.Migration(32, 33) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `provider` ADD COLUMN `catchUpOffsetMinutes` INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_31_32 = object : androidx.room.migration.Migration(31, 32) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE programme ADD COLUMN subTitle TEXT")
                db.execSQL("ALTER TABLE programme ADD COLUMN episodeSystem TEXT")
                db.execSQL("""CREATE TABLE series_rule (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    providerId INTEGER NOT NULL REFERENCES provider(id) ON DELETE CASCADE, scope TEXT NOT NULL,
                    channelId INTEGER, scopeKey TEXT NOT NULL, title TEXT NOT NULL, normalizedTitle TEXT NOT NULL,
                    enabled INTEGER NOT NULL, createdAt INTEGER NOT NULL)""")
                db.execSQL("CREATE UNIQUE INDEX index_series_rule_providerId_normalizedTitle_scopeKey ON series_rule(providerId, normalizedTitle, scopeKey)")
                db.execSQL("""CREATE TABLE series_episode_history (providerId INTEGER NOT NULL REFERENCES provider(id) ON DELETE CASCADE,
                    normalizedTitle TEXT NOT NULL, episodeKey TEXT NOT NULL, status TEXT NOT NULL, updatedAt INTEGER NOT NULL,
                    recordingId INTEGER, PRIMARY KEY(providerId, normalizedTitle, episodeKey))""")
                db.execSQL("CREATE INDEX index_series_episode_history_recordingId ON series_episode_history(recordingId)")
                db.execSQL("ALTER TABLE recording ADD COLUMN seriesRuleId INTEGER REFERENCES series_rule(id) ON DELETE SET NULL")
                db.execSQL("CREATE INDEX index_recording_seriesRuleId ON recording(seriesRuleId)")
            }
        }
        val MIGRATION_30_31 = object : androidx.room.migration.Migration(30, 31) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `vod_watchlist` (`providerId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `remoteId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`providerId`, `kind`, `remoteId`), FOREIGN KEY(`providerId`) REFERENCES `provider`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_vod_watchlist_kind_addedAt` ON `vod_watchlist` (`kind`, `addedAt`)")
            }
        }
        val MIGRATION_29_30 = object : androidx.room.migration.Migration(29, 30) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) =
                db.execSQL("CREATE TABLE IF NOT EXISTS `deleted_recording` (`location` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL, `cleaned` INTEGER NOT NULL, PRIMARY KEY(`location`))")
        }
    }
}
