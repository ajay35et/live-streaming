package com.zerolag.livestudio.data.repository

import android.content.Context
import android.net.Uri
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.PngTuberProfile
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.util.MediaStorageUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

class PngTuberRepository private constructor(private val appContext: Context) {

    private val studioPrefs = StudioPreferences(appContext)
    private val lock = Any()

    private val _profiles = MutableStateFlow(loadOrSeedProfilesLocked())
    val profiles: StateFlow<List<PngTuberProfile>> = _profiles.asStateFlow()

    fun getProfilesSync(): List<PngTuberProfile> {
        synchronized(lock) {
            val loaded = loadOrSeedProfilesLocked()
            if (_profiles.value != loaded) {
                _profiles.value = loaded
            }
            return loaded
        }
    }

    fun refreshFromPreferences(): List<PngTuberProfile> = getProfilesSync()

    fun getProfileById(profileId: String): PngTuberProfile {
        val current = getProfilesSync()
        return current.firstOrNull { it.id == profileId }
            ?: current.firstOrNull { it.isBuiltInDefault }
            ?: PngTuberProfile.createBuiltInDefault(appContext.packageName)
    }

    fun getProfileByIdFast(profileId: String): PngTuberProfile {
        val current = _profiles.value
        return current.firstOrNull { it.id == profileId }
            ?: current.firstOrNull { it.isBuiltInDefault }
            ?: PngTuberProfile.createBuiltInDefault(appContext.packageName)
    }

    suspend fun createCustomProfile(
        name: String,
        eyesOpenMouthClosedUri: String,
        eyesOpenMouthOpenUri: String = "",
        eyesClosedMouthClosedUri: String = "",
        eyesClosedMouthOpenUri: String = ""
    ): PngTuberProfile {
        val trimmedName = name.trim().ifEmpty { "Custom PNGTuber" }
        val profile = PngTuberProfile(
            id = "pngtuber_${UUID.randomUUID()}",
            name = trimmedName,
            isBuiltInDefault = false,
            eyesOpenMouthClosedUri = eyesOpenMouthClosedUri.trim(),
            eyesOpenMouthOpenUri = eyesOpenMouthOpenUri.trim(),
            eyesClosedMouthClosedUri = eyesClosedMouthClosedUri.trim(),
            eyesClosedMouthOpenUri = eyesClosedMouthOpenUri.trim()
        ).normalizedWithFallbacks()

        val updated = synchronized(lock) {
            val base = ensureBuiltInDefault(loadOrSeedProfilesLocked())
            base + profile
        }
        persistProfiles(updated)
        return profile
    }

    suspend fun updateProfile(
        profileId: String,
        newName: String,
        eyesOpenMouthClosedUri: String? = null,
        eyesOpenMouthOpenUri: String? = null,
        eyesClosedMouthClosedUri: String? = null,
        eyesClosedMouthOpenUri: String? = null
    ): PngTuberProfile? {
        var oldProfile: PngTuberProfile? = null
        var updatedProfile: PngTuberProfile? = null
        val updatedList = synchronized(lock) {
            val current = ensureBuiltInDefault(loadOrSeedProfilesLocked())
            val index = current.indexOfFirst { it.id == profileId }
            if (index == -1) return@synchronized current
            val existing = current[index]
            oldProfile = existing
            val trimmedName = newName.trim().ifEmpty { existing.name }
            val next = if (existing.isBuiltInDefault) {
                existing.copy(name = trimmedName)
            } else {
                existing.copy(
                    name = trimmedName,
                    eyesOpenMouthClosedUri = eyesOpenMouthClosedUri?.trim() ?: existing.eyesOpenMouthClosedUri,
                    eyesOpenMouthOpenUri = eyesOpenMouthOpenUri?.trim() ?: existing.eyesOpenMouthOpenUri,
                    eyesClosedMouthClosedUri = eyesClosedMouthClosedUri?.trim() ?: existing.eyesClosedMouthClosedUri,
                    eyesClosedMouthOpenUri = eyesClosedMouthOpenUri?.trim() ?: existing.eyesClosedMouthOpenUri
                ).normalizedWithFallbacks()
            }
            updatedProfile = next
            current.toMutableList().apply { set(index, next) }
        }
        val result = updatedProfile ?: return null
        persistProfiles(updatedList)

        // Delete any replaced internal media files that are no longer referenced anywhere
        val prev = oldProfile
        if (prev != null && !prev.isBuiltInDefault) {
            val remainingUris = updatedList.flatMap { it.allNonBlankUris() }.toSet()
            val candidateUnused = prev.allNonBlankUris().filter { it !in remainingUris }
            deleteUnusedInternalFiles(candidateUnused)
        }
        return result
    }

    suspend fun deleteProfile(profileId: String): Boolean {
        var removed: PngTuberProfile? = null
        val updatedList = synchronized(lock) {
            val current = ensureBuiltInDefault(loadOrSeedProfilesLocked())
            val target = current.firstOrNull { it.id == profileId }
            if (target == null || target.isBuiltInDefault) {
                return@synchronized current
            }
            removed = target
            current.filterNot { it.id == profileId }
        }
        val deletedProfile = removed ?: return false
        persistProfiles(updatedList)
        val stillReferencedInProfiles = updatedList.flatMap { it.allNonBlankUris() }.toSet()
        val candidateFiles = deletedProfile.allNonBlankUris().filter { it !in stillReferencedInProfiles }
        deleteUnusedInternalFiles(candidateFiles)
        return true
    }

    suspend fun resetDefaultProfile(): PngTuberProfile {
        val defaultProfile = PngTuberProfile.createBuiltInDefault(appContext.packageName)
        val updatedList = synchronized(lock) {
            val current = loadOrSeedProfilesLocked().filterNot {
                it.isBuiltInDefault || it.id == PngTuberProfile.DEFAULT_PROFILE_ID
            }
            listOf(defaultProfile) + current
        }
        persistProfiles(updatedList)
        return defaultProfile
    }

    suspend fun replaceProfilesFromBackup(imported: List<PngTuberProfile>) {
        if (imported.isEmpty()) return
        val normalized = ensureBuiltInDefault(imported)
        persistProfiles(normalized)
    }

    private suspend fun persistProfiles(profiles: List<PngTuberProfile>) {
        val normalized = ensureBuiltInDefault(profiles)
        val encoded = PngTuberProfile.encodeListToJson(normalized)
        synchronized(lock) {
            studioPrefs.savePngTuberProfilesJsonSync(encoded)
            _profiles.value = normalized
        }
        studioPrefs.setPngTuberProfilesJson(encoded)
    }

    private fun loadOrSeedProfilesLocked(): List<PngTuberProfile> {
        val raw = studioPrefs.getPngTuberProfilesJsonSync()
        val decoded = PngTuberProfile.decodeListFromJson(raw)
        val normalized = ensureBuiltInDefault(decoded)
        if (raw.isNullOrBlank() || decoded.isEmpty()) {
            studioPrefs.savePngTuberProfilesJsonSync(PngTuberProfile.encodeListToJson(normalized))
        }
        return normalized
    }

    private fun ensureBuiltInDefault(input: List<PngTuberProfile>): List<PngTuberProfile> {
        val existingDefault = input.firstOrNull {
            it.isBuiltInDefault || it.id == PngTuberProfile.DEFAULT_PROFILE_ID
        }
        val builtIn = PngTuberProfile.createBuiltInDefault(
            packageName = appContext.packageName,
            customName = existingDefault?.name ?: PngTuberProfile.DEFAULT_PROFILE_NAME
        )
        val customs = input.filterNot {
            it.isBuiltInDefault || it.id == PngTuberProfile.DEFAULT_PROFILE_ID
        }.distinctBy { it.id }.map { it.normalizedWithFallbacks() }
        return listOf(builtIn) + customs
    }

    private suspend fun deleteUnusedInternalFiles(candidatePaths: List<String>) {
        if (candidatePaths.isEmpty()) return
        val referencedBySources = runCatching {
            AppDatabase.getInstance(appContext).sourceDao().getAllSourcesSync()
                .map { it.configJson }
        }.getOrDefault(emptyList())

        candidatePaths.forEach { rawUri ->
            val path = extractLocalFilePath(rawUri) ?: return@forEach
            val stillInSources = referencedBySources.any { it.contains(path) }
            if (!stillInSources) {
                MediaStorageUtil.deleteMediaFile(appContext, path)
            }
        }
    }

    private fun extractLocalFilePath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("android.resource://") || trimmed.startsWith("http")) return null
        return try {
            val parsed = Uri.parse(trimmed)
            val scheme = parsed.scheme
            if (scheme.isNullOrEmpty() || scheme == "file") {
                parsed.path ?: trimmed
            } else {
                null
            }
        } catch (_: Exception) {
            if (File(trimmed).exists()) trimmed else null
        }
    }

    companion object {
        @Volatile
        private var instance: PngTuberRepository? = null

        fun getInstance(context: Context): PngTuberRepository {
            val appCtx = context.applicationContext ?: context
            val existing = instance
            if (existing != null && existing.appContext === appCtx) {
                return existing
            }
            return synchronized(this) {
                val again = instance
                if (again != null && again.appContext === appCtx) {
                    again
                } else {
                    PngTuberRepository(appCtx).also { instance = it }
                }
            }
        }
    }
}
