package com.zerolag.livestudio.data.database

import androidx.room.*
import com.zerolag.livestudio.data.models.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SceneDao {
    @Query("SELECT * FROM scenes ORDER BY displayOrder ASC, id ASC")
    fun getAllScenes(): Flow<List<SceneEntity>>

    @Query("SELECT * FROM scenes ORDER BY displayOrder ASC, id ASC")
    suspend fun getAllScenesSync(): List<SceneEntity>

    @Query("SELECT * FROM scenes WHERE canvasMode = :canvasMode ORDER BY displayOrder ASC, id ASC")
    fun getScenesByMode(canvasMode: String): Flow<List<SceneEntity>>

    @Query("SELECT * FROM scenes WHERE canvasMode = :canvasMode ORDER BY displayOrder ASC, id ASC")
    suspend fun getScenesByModeSync(canvasMode: String): List<SceneEntity>

    @Query("SELECT * FROM scenes WHERE id = :sceneId LIMIT 1")
    suspend fun getSceneById(sceneId: Long): SceneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScene(scene: SceneEntity): Long

    @Update
    suspend fun updateScene(scene: SceneEntity)

    @Update
    suspend fun updateScenes(scenes: List<SceneEntity>)

    @Delete
    suspend fun deleteScene(scene: SceneEntity)

    @Query("DELETE FROM scenes WHERE id = :sceneId")
    suspend fun deleteSceneById(sceneId: Long)

    @Query("DELETE FROM scenes WHERE canvasMode = :canvasMode")
    suspend fun deleteScenesByMode(canvasMode: String)

    @Query("DELETE FROM scenes")
    suspend fun deleteAllScenes()
}

@Dao
interface SourceDao {
    @Query("SELECT * FROM sources WHERE sceneId = :sceneId ORDER BY zIndex ASC")
    fun getSourcesForScene(sceneId: Long): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources WHERE sceneId = :sceneId ORDER BY zIndex ASC")
    suspend fun getSourcesForSceneList(sceneId: Long): List<SourceEntity>

    @Query("SELECT * FROM sources ORDER BY sceneId ASC, zIndex ASC")
    suspend fun getAllSourcesSync(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE id = :sourceId LIMIT 1")
    suspend fun getSourceById(sourceId: Long): SourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSource(source: SourceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSources(sources: List<SourceEntity>): List<Long>

    @Update
    suspend fun updateSource(source: SourceEntity)

    @Update
    suspend fun updateSources(sources: List<SourceEntity>)

    @Delete
    suspend fun deleteSource(source: SourceEntity)

    @Query("DELETE FROM sources WHERE sceneId = :sceneId")
    suspend fun deleteSourcesForScene(sceneId: Long)

    @Query("DELETE FROM sources")
    suspend fun deleteAllSources()
}

@Dao
interface StreamProfileDao {
    @Query("SELECT * FROM stream_profiles ORDER BY isSelected DESC, id DESC")
    fun getAllProfiles(): Flow<List<StreamProfileEntity>>

    @Query("SELECT * FROM stream_profiles WHERE isSelected = 1 LIMIT 1")
    fun getSelectedProfile(): Flow<StreamProfileEntity?>

    @Query("SELECT * FROM stream_profiles WHERE isSelected = 1 LIMIT 1")
    suspend fun getSelectedProfileSync(): StreamProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProfile(profile: StreamProfileEntity): Long

    @Update
    suspend fun updateProfile(profile: StreamProfileEntity)

    @Query("UPDATE stream_profiles SET isSelected = 0")
    suspend fun clearSelectedProfiles()

    @Transaction
    suspend fun setSelectedProfile(profileId: Long) {
        clearSelectedProfiles()
        setSelectedProfileById(profileId)
    }

    @Query("UPDATE stream_profiles SET isSelected = 1 WHERE id = :profileId")
    suspend fun setSelectedProfileById(profileId: Long)

    @Delete
    suspend fun deleteProfile(profile: StreamProfileEntity)
}

@Dao
interface IntroSettingsDao {
    @Query("SELECT * FROM intro_settings WHERE id = 1 LIMIT 1")
    fun getIntroSettings(): Flow<IntroSettingsEntity?>

    @Query("SELECT * FROM intro_settings WHERE id = 1 LIMIT 1")
    suspend fun getIntroSettingsSync(): IntroSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveIntroSettings(settings: IntroSettingsEntity)
}

@Dao
interface StreamHistoryDao {
    @Query("SELECT * FROM stream_history ORDER BY timestamp DESC")
    fun getAllHistory(): Flow<List<StreamHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(history: StreamHistoryEntity)

    @Query("DELETE FROM stream_history")
    suspend fun clearHistory()
}
