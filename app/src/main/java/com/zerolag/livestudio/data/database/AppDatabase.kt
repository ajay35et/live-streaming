package com.zerolag.livestudio.data.database

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.zerolag.livestudio.data.models.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class SourceTypeConverters {
    @TypeConverter
    fun fromSourceType(type: SourceType): String = type.name

    @TypeConverter
    fun toSourceType(value: String): SourceType {
        return try {
            SourceType.valueOf(value)
        } catch (_: Exception) {
            SourceType.IMAGE
        }
    }
}

// If the schema changes, bump the version and write a Migration. Never use fallbackToDestructiveMigration.
@Database(
    entities = [
        SceneEntity::class,
        SourceEntity::class,
        StreamProfileEntity::class,
        IntroSettingsEntity::class,
        StreamHistoryEntity::class
    ],
    version = 5,
    exportSchema = true
)
@TypeConverters(SourceTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun sceneDao(): SceneDao
    abstract fun sourceDao(): SourceDao
    abstract fun streamProfileDao(): StreamProfileDao
    abstract fun introSettingsDao(): IntroSettingsDao
    abstract fun streamHistoryDao(): StreamHistoryDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Enum column is stored as TEXT; schema remains compatible
            }
        }

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stream_profiles ADD COLUMN streamOrientation TEXT NOT NULL DEFAULT 'AUTO'")
            }
        }

        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scenes ADD COLUMN canvasMode TEXT NOT NULL DEFAULT 'LANDSCAPE'")
            }
        }

        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sources ADD COLUMN sizePercent INTEGER NOT NULL DEFAULT 100")
            }
        }

        private const val TAG = "AppDatabase"
        const val DATABASE_NAME = "zerolag_live_studio.db"
        private const val RECOVERY_PREFS = "app_database_recovery"
        private const val KEY_PENDING_RECOVERY_NOTICE = "pending_recovery_notice"
        const val RECOVERY_USER_MESSAGE =
            "Could not load your data. A backup copy was saved. Please restore from Settings > Backup if needed."

        private val _recoveryNoticeMessage = MutableStateFlow<String?>(null)
        val recoveryNoticeMessage: StateFlow<String?> = _recoveryNoticeMessage.asStateFlow()

        internal var timestampProvider: () -> Long = { System.currentTimeMillis() }

        fun loadPendingRecoveryNoticeIfAny(context: Context) {
            val prefs = context.applicationContext.getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_PENDING_RECOVERY_NOTICE, false) && _recoveryNoticeMessage.value == null) {
                _recoveryNoticeMessage.value = RECOVERY_USER_MESSAGE
            }
        }

        fun clearRecoveryNotice(context: Context) {
            context.applicationContext
                .getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PENDING_RECOVERY_NOTICE)
                .apply()
            _recoveryNoticeMessage.value = null
        }

        internal fun postRecoveryNotice(context: Context) {
            context.applicationContext
                .getSharedPreferences(RECOVERY_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PENDING_RECOVERY_NOTICE, true)
                .commit()
            _recoveryNoticeMessage.value = RECOVERY_USER_MESSAGE
        }

        internal fun resetInstanceForTest() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
                _recoveryNoticeMessage.value = null
            }
        }

        fun getInstance(context: Context): AppDatabase {
            val appCtx = context.applicationContext
            loadPendingRecoveryNoticeIfAny(appCtx)
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val instance = Room.databaseBuilder(
                        appCtx,
                        AppDatabase::class.java,
                        DATABASE_NAME
                    )
                        .openHelperFactory(SafeDatabaseOpenHelperFactory(appCtx))
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                        .addCallback(DatabaseCallback(appCtx))
                        .build()
                    INSTANCE = instance
                    instance
                }
            }
        }

        private class SafeDatabaseOpenHelperFactory(
            private val appContext: Context,
            private val delegateFactory: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory()
        ) : SupportSQLiteOpenHelper.Factory {
            override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
                val delegate = delegateFactory.create(configuration)
                return SafeDatabaseOpenHelper(appContext, delegate)
            }
        }

        private class SafeDatabaseOpenHelper(
            private val appContext: Context,
            private val delegate: SupportSQLiteOpenHelper
        ) : SupportSQLiteOpenHelper by delegate {

            private val openLock = Any()

            override val writableDatabase: SupportSQLiteDatabase
                get() = openSafely { delegate.writableDatabase }

            override val readableDatabase: SupportSQLiteDatabase
                get() = openSafely { delegate.readableDatabase }

            private inline fun openSafely(block: () -> SupportSQLiteDatabase): SupportSQLiteDatabase {
                return try {
                    block()
                } catch (e: RuntimeException) {
                    if (!isMigrationOrOpenFailure(e)) {
                        throw e
                    }
                    synchronized(openLock) {
                        Log.e(TAG, "Database open/migration failed; backing up database before reset", e)
                        runCatching { delegate.close() }
                        backupAndDeleteDatabaseFiles()
                        postRecoveryNotice(appContext)
                        block()
                    }
                }
            }

            private fun isMigrationOrOpenFailure(t: Throwable): Boolean {
                var cur: Throwable? = t
                while (cur != null) {
                    if (cur is SQLiteException || cur is SQLException || cur is IllegalStateException) {
                        val msg = cur.message.orEmpty()
                        // Do not intercept Room main-thread access check
                        if (msg.contains("Cannot access database on the main thread", ignoreCase = true)) {
                            return false
                        }
                        return true
                    }
                    cur = cur.cause
                }
                return false
            }

            private fun backupAndDeleteDatabaseFiles() {
                val dbName = delegate.databaseName ?: DATABASE_NAME
                val dbFile = appContext.getDatabasePath(dbName)
                val ts = timestampProvider()
                val backupDir = dbFile.parentFile ?: File(appContext.applicationInfo.dataDir, "databases")
                if (!backupDir.exists()) {
                    backupDir.mkdirs()
                }
                val backupBaseName = "backup_before_reset_${ts}.db"
                if (dbFile.exists() && dbFile.length() > 0L) {
                    copyFileQuietly(dbFile, File(backupDir, backupBaseName))
                    copyFileQuietly(File("${dbFile.path}-wal"), File(backupDir, "${backupBaseName}-wal"))
                    copyFileQuietly(File("${dbFile.path}-shm"), File(backupDir, "${backupBaseName}-shm"))
                    copyFileQuietly(File("${dbFile.path}-journal"), File(backupDir, "${backupBaseName}-journal"))
                }
                val deleted = runCatching { appContext.deleteDatabase(dbName) }.getOrDefault(false)
                if (!deleted) {
                    runCatching { dbFile.delete() }
                    runCatching { File("${dbFile.path}-wal").delete() }
                    runCatching { File("${dbFile.path}-shm").delete() }
                    runCatching { File("${dbFile.path}-journal").delete() }
                }
            }

            private fun copyFileQuietly(src: File, dst: File) {
                if (!src.exists() || !src.isFile || src.length() == 0L) return
                try {
                    src.inputStream().use { input ->
                        dst.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed copying ${src.name} to ${dst.name}: ${e.message}")
                }
            }
        }

        private class DatabaseCallback(private val context: Context) : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                CoroutineScope(Dispatchers.IO).launch {
                    val database = getInstance(context)
                    populateInitialData(database)
                }
            }

            private suspend fun populateInitialData(db: AppDatabase) {
                val sceneDao = db.sceneDao()
                val sourceDao = db.sourceDao()
                val profileDao = db.streamProfileDao()
                val introDao = db.introSettingsDao()

                // Default Scenes (Landscape profile)
                val startingSoonId = sceneDao.insertScene(
                    SceneEntity(name = "Starting Soon", displayOrder = 0, isDefault = false, canvasMode = CanvasMode.LANDSCAPE.id)
                )
                val mainLiveId = sceneDao.insertScene(
                    SceneEntity(name = "Main Live", displayOrder = 1, isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
                )
                val brbId = sceneDao.insertScene(
                    SceneEntity(name = "BRB / Pause", displayOrder = 2, isDefault = false, canvasMode = CanvasMode.LANDSCAPE.id)
                )
                val endingId = sceneDao.insertScene(
                    SceneEntity(name = "Ending", displayOrder = 3, isDefault = false, canvasMode = CanvasMode.LANDSCAPE.id)
                )

                // Default Main Live scene has NO seeded sources (clean canvas default)
                // Sources for Starting Soon
                sourceDao.insertSource(
                    SourceEntity(
                        sceneId = startingSoonId,
                        sourceType = SourceType.INTRO,
                        sourceName = "Starting Soon Card",
                        posX = 0f,
                        posY = 0f,
                        width = 1f,
                        height = 1f,
                        zIndex = 0,
                        configJson = "{\"title\":\"STREAM STARTING SOON\",\"subtitle\":\"Get Ready! We'll be live in a moment.\"}"
                    )
                )

                // Sources for BRB
                sourceDao.insertSource(
                    SourceEntity(
                        sceneId = brbId,
                        sourceType = SourceType.BACKGROUND,
                        sourceName = "Be Right Back Standby",
                        posX = 0f,
                        posY = 0f,
                        width = 1f,
                        height = 1f,
                        zIndex = 0,
                        configJson = "{\"title\":\"BE RIGHT BACK\",\"subtitle\":\"Taking a brief pause. Don't go anywhere!\"}"
                    )
                )

                // Sources for Ending
                sourceDao.insertSource(
                    SourceEntity(
                        sceneId = endingId,
                        sourceType = SourceType.OUTRO,
                        sourceName = "Stream Ending Outro",
                        posX = 0f,
                        posY = 0f,
                        width = 1f,
                        height = 1f,
                        zIndex = 0,
                        configJson = "{\"title\":\"THANKS FOR WATCHING!\",\"subtitle\":\"Subscribe & Follow for the next broadcast.\"}"
                    )
                )

                // Default Stream Profile
                profileDao.insertProfile(
                    StreamProfileEntity(
                        profileName = "YouTube Live (Primary)",
                        destination = StreamDestination.YOUTUBE,
                        rtmpUrl = StreamDestination.YOUTUBE.defaultRtmpServer,
                        streamKey = "",
                        resolution = "1080p",
                        streamOrientation = "LANDSCAPE",
                        fps = 30,
                        videoBitrateKbps = 4500,
                        isSelected = true
                    )
                )

                // Default Intro Settings
                introDao.saveIntroSettings(
                    IntroSettingsEntity(
                        id = 1,
                        introEnabled = true,
                        pauseEnabled = true,
                        outroEnabled = true,
                        autoPlayIntro = true,
                        introDurationSec = 5,
                        loopPauseVideo = true
                    )
                )
            }
        }
    }
}
