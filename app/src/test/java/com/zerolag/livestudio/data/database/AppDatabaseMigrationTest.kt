package com.zerolag.livestudio.data.database

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppDatabaseMigrationTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppDatabase.resetInstanceForTest()
        AppDatabase.clearRecoveryNotice(context)
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        context.deleteDatabase("migration_4_5_test.db")
        val dbDir = context.getDatabasePath(AppDatabase.DATABASE_NAME).parentFile
        dbDir?.listFiles { file -> file.name.startsWith("backup_before_reset_") }?.forEach { it.delete() }
    }

    @After
    fun tearDown() {
        AppDatabase.timestampProvider = { System.currentTimeMillis() }
        AppDatabase.resetInstanceForTest()
        AppDatabase.clearRecoveryNotice(context)
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
        context.deleteDatabase("migration_4_5_test.db")
        val dbDir = context.getDatabasePath(AppDatabase.DATABASE_NAME).parentFile
        dbDir?.listFiles { file -> file.name.startsWith("backup_before_reset_") }?.forEach { it.delete() }
    }

    @Test
    fun migration4To5_preservesExistingScenesAndLayers() = runBlocking {
        val dbName = "migration_4_5_test.db"

        // Create a real v4 database with existing scenes and overlay/screen layers
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `scenes` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `name` TEXT NOT NULL,
                                `displayOrder` INTEGER NOT NULL,
                                `isDefault` INTEGER NOT NULL,
                                `canvasMode` TEXT NOT NULL,
                                `createdAt` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `sources` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `sceneId` INTEGER NOT NULL,
                                `sourceType` TEXT NOT NULL,
                                `sourceName` TEXT NOT NULL,
                                `posX` REAL NOT NULL,
                                `posY` REAL NOT NULL,
                                `width` REAL NOT NULL,
                                `height` REAL NOT NULL,
                                `rotation` REAL NOT NULL,
                                `opacity` REAL NOT NULL,
                                `isVisible` INTEGER NOT NULL,
                                `isLocked` INTEGER NOT NULL,
                                `zIndex` INTEGER NOT NULL,
                                `configJson` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `stream_profiles` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `profileName` TEXT NOT NULL,
                                `destination` TEXT NOT NULL,
                                `rtmpUrl` TEXT NOT NULL,
                                `streamKey` TEXT NOT NULL,
                                `resolution` TEXT NOT NULL,
                                `streamOrientation` TEXT NOT NULL,
                                `fps` INTEGER NOT NULL,
                                `videoBitrateKbps` INTEGER NOT NULL,
                                `audioBitrateKbps` INTEGER NOT NULL,
                                `audioSampleRateHz` INTEGER NOT NULL,
                                `isSelected` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `intro_settings` (
                                `id` INTEGER NOT NULL,
                                `introEnabled` INTEGER NOT NULL,
                                `introMediaUri` TEXT NOT NULL,
                                `pauseEnabled` INTEGER NOT NULL,
                                `pauseMediaUri` TEXT NOT NULL,
                                `outroEnabled` INTEGER NOT NULL,
                                `outroMediaUri` TEXT NOT NULL,
                                `autoPlayIntro` INTEGER NOT NULL,
                                `introDurationSec` INTEGER NOT NULL,
                                `loopPauseVideo` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `stream_history` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `title` TEXT NOT NULL,
                                `destination` TEXT NOT NULL,
                                `rtmpUrl` TEXT NOT NULL,
                                `durationSeconds` INTEGER NOT NULL,
                                `bytesSent` INTEGER NOT NULL,
                                `avgBitrateKbps` INTEGER NOT NULL,
                                `avgFps` INTEGER NOT NULL,
                                `timestamp` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )

                        db.execSQL(
                            "INSERT INTO `scenes` (`id`, `name`, `displayOrder`, `isDefault`, `canvasMode`, `createdAt`) VALUES " +
                                "(10, 'Gameplay Main', 0, 1, 'LANDSCAPE', 1700000000000)," +
                                "(20, 'Short Vertical', 1, 0, 'VERTICAL', 1700000001000)"
                        )
                        db.execSQL(
                            "INSERT INTO `sources` (`id`, `sceneId`, `sourceType`, `sourceName`, `posX`, `posY`, `width`, `height`, `rotation`, `opacity`, `isVisible`, `isLocked`, `zIndex`, `configJson`) VALUES " +
                                "(101, 10, 'SCREEN', 'Game Capture', 0.0, 0.0, 1.0, 1.0, 90.0, 1.0, 1, 0, 0, '{\"scaleMode\":\"FIT\"}')," +
                                "(102, 10, 'TEXT', 'Stream Banner', 0.15, 0.8, 0.5, 0.12, 0.0, 0.85, 1, 1, 2, '{\"text\":\"LIVE\"}')," +
                                "(201, 20, 'CAMERA', 'Facecam', 0.2, 0.1, 0.6, 0.35, 0.0, 1.0, 1, 0, 1, '{\"shape\":\"RECTANGULAR\"}')"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        helper.writableDatabase.use { v4Db ->
            assertEquals(4, v4Db.version)
        }
        helper.close()

        // Open through Room at v5 with MIGRATION_4_5 (validates Room schema + runs migration)
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val scenes = migratedDb.sceneDao().getAllScenesSync()
            assertEquals(2, scenes.size)

            val landscapeScene = scenes.first { it.id == 10L }
            assertEquals("Gameplay Main", landscapeScene.name)
            assertEquals("LANDSCAPE", landscapeScene.canvasMode)
            assertTrue(landscapeScene.isDefault)

            val verticalScene = scenes.first { it.id == 20L }
            assertEquals("Short Vertical", verticalScene.name)
            assertEquals("VERTICAL", verticalScene.canvasMode)

            val landscapeLayers = migratedDb.sourceDao().getSourcesForSceneList(10L)
            assertEquals(2, landscapeLayers.size)
            val screenLayer = landscapeLayers[0]
            assertEquals(101L, screenLayer.id)
            assertEquals(SourceType.SCREEN, screenLayer.sourceType)
            assertEquals("Game Capture", screenLayer.sourceName)
            assertEquals(90f, screenLayer.rotation, 0.001f)
            assertEquals(100, screenLayer.sizePercent)

            val textLayer = landscapeLayers[1]
            assertEquals(102L, textLayer.id)
            assertEquals(SourceType.TEXT, textLayer.sourceType)
            assertEquals("Stream Banner", textLayer.sourceName)
            assertEquals(0.85f, textLayer.opacity, 0.001f)
            assertTrue(textLayer.isLocked)
            assertEquals(100, textLayer.sizePercent)

            val verticalLayers = migratedDb.sourceDao().getSourcesForSceneList(20L)
            assertEquals(1, verticalLayers.size)
            assertEquals(201L, verticalLayers[0].id)
            assertEquals(SourceType.CAMERA, verticalLayers[0].sourceType)
            assertEquals(100, verticalLayers[0].sizePercent)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun brokenMigration_backsUpDatabaseAndPostsEnglishNoticeWithoutCrashing() = runBlocking(Dispatchers.IO) {
        val dbFile = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        dbFile.parentFile?.mkdirs()

        // Seed an incompatible v99 database with user marker data (no migration 99->5 exists)
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { legacyDb ->
            legacyDb.execSQL("CREATE TABLE preserved_marker (id INTEGER PRIMARY KEY, label TEXT NOT NULL)")
            legacyDb.execSQL("INSERT INTO preserved_marker (id, label) VALUES (1, 'important_user_data')")
            legacyDb.version = 99
        }
        assertTrue(dbFile.exists())

        val fixedTimestamp = 1700000000123L
        AppDatabase.timestampProvider = { fixedTimestamp }

        // Opening and querying AppDatabase must NOT crash; it should back up old DB, notify user, and reset cleanly
        val db = AppDatabase.getInstance(context)
        val scenes = db.sceneDao().getAllScenesSync()
        assertNotNull(scenes)

        val backupFile = File(dbFile.parentFile, "backup_before_reset_${fixedTimestamp}.db")
        assertTrue("Expected backup copy at ${backupFile.absolutePath}", backupFile.exists())
        assertTrue(backupFile.length() > 0L)

        // Confirm the backup copy still contains the old database contents intact
        SQLiteDatabase.openDatabase(backupFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { backedUp ->
            backedUp.rawQuery("SELECT label FROM preserved_marker WHERE id = 1", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("important_user_data", cursor.getString(0))
            }
        }

        // Confirm user-facing recovery message is set in English
        assertEquals(AppDatabase.RECOVERY_USER_MESSAGE, AppDatabase.recoveryNoticeMessage.value)

        // Simulate app restart before user dismisses notice -> notice reloads from SharedPreferences
        AppDatabase.resetInstanceForTest()
        assertNull(AppDatabase.recoveryNoticeMessage.value)
        AppDatabase.loadPendingRecoveryNoticeIfAny(context)
        assertEquals(AppDatabase.RECOVERY_USER_MESSAGE, AppDatabase.recoveryNoticeMessage.value)

        AppDatabase.clearRecoveryNotice(context)
        assertNull(AppDatabase.recoveryNoticeMessage.value)
    }
}
