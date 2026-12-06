package com.zerolag.livestudio.data.database

import android.content.Context
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.zerolag.livestudio.data.models.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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

@Database(
    entities = [
        SceneEntity::class,
        SourceEntity::class,
        StreamProfileEntity::class,
        IntroSettingsEntity::class,
        StreamHistoryEntity::class
    ],
    version = 5,
    exportSchema = false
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

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "zerolag_live_studio.db"
                )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .addCallback(DatabaseCallback(context.applicationContext))
                .fallbackToDestructiveMigration()
                .build()
                INSTANCE = instance
                instance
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
