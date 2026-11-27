package org.imdtv.iptvtv.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RemoteMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun v27To28PreservesExistingRowsAndAddsNullableUniqueBinding() {
        val name = "remote-migration"
        helper.createDatabase(name, 27).use { db ->
            db.execSQL("""INSERT INTO provider (id,name,type,url,username,password,userAgent,streamFormat,epgOverrideUrls,lastSync)
                VALUES (1,'Existing','XTREAM','enc1:server','enc1:user','enc1:password',NULL,'TS','',123)""")
        }
        helper.runMigrationsAndValidate(name, 28, true).use { db ->
            db.query("SELECT name,url,password,lastSync FROM provider WHERE id=1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Existing", cursor.getString(0))
                assertEquals("enc1:server", cursor.getString(1))
                assertEquals("enc1:password", cursor.getString(2))
                assertEquals(123L, cursor.getLong(3))
            }
            db.execSQL("INSERT INTO remote_playlist_binding VALUES ('remote',1,3,'2026-11-27T12:00:00Z')")
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("DELETE FROM provider WHERE id=1")
            db.query("SELECT providerId,appliedRevision FROM remote_playlist_binding").use { cursor ->
                assertTrue(cursor.moveToFirst()); assertTrue(cursor.isNull(0)); assertEquals(3L, cursor.getLong(1))
            }
        }
    }
}
