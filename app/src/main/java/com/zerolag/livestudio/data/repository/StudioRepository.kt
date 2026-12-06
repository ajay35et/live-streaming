package com.zerolag.livestudio.data.repository

import android.content.Context
import android.util.Log
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class StudioRepository(context: Context) {
    private val db = AppDatabase.getInstance(context)
    private val sceneDao = db.sceneDao()
    private val sourceDao = db.sourceDao()
    private val profileDao = db.streamProfileDao()
    private val introDao = db.introSettingsDao()
    private val historyDao = db.streamHistoryDao()

    val allScenes: Flow<List<SceneEntity>> = sceneDao.getAllScenes()

    suspend fun getAllScenesSync(): List<SceneEntity> {
        return sceneDao.getAllScenesSync()
    }

    fun getScenesByMode(mode: CanvasMode): Flow<List<SceneEntity>> {
        return sceneDao.getScenesByMode(mode.id)
    }

    suspend fun getScenesByModeSync(mode: CanvasMode): List<SceneEntity> {
        return sceneDao.getScenesByModeSync(mode.id)
    }

    suspend fun getAllSourcesSync(): List<SourceEntity> {
        return sourceDao.getAllSourcesSync()
    }

    val allProfiles: Flow<List<StreamProfileEntity>> = profileDao.getAllProfiles()
        .map { list -> list.map { it.withNormalizedOrientation() } }
    val selectedProfile: Flow<StreamProfileEntity?> = profileDao.getSelectedProfile()
        .map { it?.withNormalizedOrientation() }
    val introSettings: Flow<IntroSettingsEntity?> = introDao.getIntroSettings()
    val streamHistory: Flow<List<StreamHistoryEntity>> = historyDao.getAllHistory()

    fun getSourcesForScene(sceneId: Long): Flow<List<SourceEntity>> {
        return sourceDao.getSourcesForScene(sceneId)
    }

    suspend fun getSourcesForSceneList(sceneId: Long): List<SourceEntity> {
        return sourceDao.getSourcesForSceneList(sceneId)
    }

    suspend fun saveScene(scene: SceneEntity): Long {
        return if (scene.id == 0L) {
            sceneDao.insertScene(scene)
        } else {
            sceneDao.updateScene(scene)
            scene.id
        }
    }

    suspend fun saveScenes(scenes: List<SceneEntity>) {
        if (scenes.isNotEmpty()) {
            sceneDao.updateScenes(scenes)
        }
    }

    suspend fun duplicateScene(scene: SceneEntity, newName: String, displayOrder: Int): Long {
        val clonedSceneId = sceneDao.insertScene(
            SceneEntity(
                id = 0L,
                name = newName,
                displayOrder = displayOrder,
                isDefault = false,
                canvasMode = CanvasMode.fromString(scene.canvasMode).id
            )
        )
        val existingSources = sourceDao.getSourcesForSceneList(scene.id)
        if (existingSources.isNotEmpty()) {
            sourceDao.insertSources(
                existingSources.map { src ->
                    src.copy(id = 0L, sceneId = clonedSceneId)
                }
            )
        }
        return clonedSceneId
    }

    suspend fun deleteScene(scene: SceneEntity) {
        sourceDao.deleteSourcesForScene(scene.id)
        sceneDao.deleteScene(scene)
    }

    suspend fun deleteSourcesForScene(sceneId: Long) {
        sourceDao.deleteSourcesForScene(sceneId)
    }

    suspend fun saveSource(source: SourceEntity): Long {
        return if (source.id == 0L) {
            sourceDao.insertSource(source)
        } else {
            sourceDao.updateSource(source)
            source.id
        }
    }

    suspend fun saveSources(sources: List<SourceEntity>) {
        if (sources.isNotEmpty()) {
            sourceDao.updateSources(sources)
        }
    }

    suspend fun deleteSource(source: SourceEntity) {
        sourceDao.deleteSource(source)
    }

    suspend fun saveStreamProfile(profile: StreamProfileEntity): Long {
        val encryptedKey = SecurityKeyStoreRepository.encrypt(profile.streamKey)
        val encryptedProfile = profile.withNormalizedOrientation().copy(streamKey = encryptedKey)
        return if (profile.id == 0L) {
            profileDao.insertProfile(encryptedProfile)
        } else {
            profileDao.updateProfile(encryptedProfile)
            profile.id
        }
    }

    suspend fun setSelectedProfile(profileId: Long) {
        profileDao.setSelectedProfile(profileId)
    }

    suspend fun deleteProfile(profile: StreamProfileEntity) {
        profileDao.deleteProfile(profile)
    }

    suspend fun getSelectedProfileDecrypted(): StreamProfileEntity? {
        val profile = profileDao.getSelectedProfileSync()?.withNormalizedOrientation() ?: return null
        return try {
            val decryptedKey = SecurityKeyStoreRepository.decrypt(profile.streamKey)
            profile.copy(streamKey = decryptedKey)
        } catch (e: Exception) {
            Log.w("StudioRepository", "Failed to decrypt profile stream key: ${e.message}")
            try {
                profileDao.updateProfile(profile.copy(streamKey = ""))
            } catch (_: Exception) {}
            profile.copy(streamKey = "")
        }
    }

    suspend fun saveIntroSettings(settings: IntroSettingsEntity) {
        introDao.saveIntroSettings(settings)
    }

    suspend fun addStreamHistory(history: StreamHistoryEntity) {
        historyDao.insertHistory(history)
    }

    suspend fun clearHistory() {
        historyDao.clearHistory()
    }
}
