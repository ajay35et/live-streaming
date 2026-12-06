package com.zerolag.livestudio.util

import android.content.Context

data class LiveSessionSnapshot(
    val isLive: Boolean,
    val profileId: Long,
    val activeSceneId: Long,
    val rtmpUrl: String,
    val startedAt: Long,
    val lastHeartbeat: Long
)

/**
 * Tracks active live broadcast session metadata in SharedPreferences("live_session")
 * for crash/process-kill detection and user-confirmed stream recovery.
 * Never persists decrypted stream keys.
 */
object LiveSessionTracker {
    const val PREFS_NAME = "live_session"
    const val KEY_IS_LIVE = "isLive"
    const val KEY_PROFILE_ID = "profileId"
    const val KEY_ACTIVE_SCENE_ID = "activeSceneId"
    const val KEY_RTMP_URL = "rtmpUrl"
    const val KEY_STARTED_AT = "startedAt"
    const val KEY_LAST_HEARTBEAT = "lastHeartbeat"

    const val HEARTBEAT_INTERVAL_MS = 5_000L
    const val MAX_RECOVERY_AGE_MS = 10L * 60L * 1000L

    fun markLive(
        context: Context,
        profileId: Long,
        activeSceneId: Long,
        rtmpUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_IS_LIVE, true)
            .putLong(KEY_PROFILE_ID, profileId)
            .putLong(KEY_ACTIVE_SCENE_ID, activeSceneId)
            .putString(KEY_RTMP_URL, sanitizeRtmpUrl(rtmpUrl))
            .putLong(KEY_STARTED_AT, nowMs)
            .putLong(KEY_LAST_HEARTBEAT, nowMs)
            .commit()
    }

    fun updateHeartbeat(
        context: Context,
        activeSceneId: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_IS_LIVE, false)) return
        val editor = prefs.edit().putLong(KEY_LAST_HEARTBEAT, nowMs)
        if (activeSceneId != null && activeSceneId > 0L) {
            editor.putLong(KEY_ACTIVE_SCENE_ID, activeSceneId)
        }
        editor.apply()
    }

    fun updateActiveScene(context: Context, activeSceneId: Long) {
        if (activeSceneId <= 0L) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_IS_LIVE, false)) return
        prefs.edit().putLong(KEY_ACTIVE_SCENE_ID, activeSceneId).apply()
    }

    fun clear(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_IS_LIVE, false)
            .remove(KEY_PROFILE_ID)
            .remove(KEY_ACTIVE_SCENE_ID)
            .remove(KEY_RTMP_URL)
            .remove(KEY_STARTED_AT)
            .remove(KEY_LAST_HEARTBEAT)
            .commit()
    }

    fun getSession(context: Context): LiveSessionSnapshot? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isLive = prefs.getBoolean(KEY_IS_LIVE, false)
        if (!isLive) return null
        return LiveSessionSnapshot(
            isLive = true,
            profileId = prefs.getLong(KEY_PROFILE_ID, -1L),
            activeSceneId = prefs.getLong(KEY_ACTIVE_SCENE_ID, -1L),
            rtmpUrl = prefs.getString(KEY_RTMP_URL, "") ?: "",
            startedAt = prefs.getLong(KEY_STARTED_AT, 0L),
            lastHeartbeat = prefs.getLong(KEY_LAST_HEARTBEAT, 0L)
        )
    }

    fun getRecoverableSession(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = MAX_RECOVERY_AGE_MS
    ): LiveSessionSnapshot? {
        val session = getSession(context) ?: return null
        if (session.lastHeartbeat <= 0L) return null
        val ageMs = nowMs - session.lastHeartbeat
        return if (ageMs in 0L..maxAgeMs) session else null
    }

    fun hasRecoverableSession(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = MAX_RECOVERY_AGE_MS
    ): Boolean {
        return getRecoverableSession(context, nowMs, maxAgeMs) != null
    }

    private fun sanitizeRtmpUrl(rtmpUrl: String): String {
        val trimmed = rtmpUrl.trim()
        val queryIdx = trimmed.indexOf('?')
        return if (queryIdx > 0) trimmed.substring(0, queryIdx) else trimmed
    }
}
