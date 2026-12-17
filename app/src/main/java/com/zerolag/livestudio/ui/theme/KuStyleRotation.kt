package com.zerolag.livestudio.ui.theme

import android.content.Context
import com.example.ui.theme.KuStyle
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

data class RotationDecision(
    val newStyle: KuStyle,
    val newLastPeriod: String,
    val styleChanged: Boolean,
    val periodUpdated: Boolean
)

object KuStyleRotation {

    fun periodKey(year: Int, month1Based: Int, dayOfMonth: Int): String {
        val half = if (dayOfMonth <= 15) "H1" else "H2"
        return String.format(Locale.US, "%04d-%02d-%s", year, month1Based, half)
    }

    fun periodKey(
        millis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        return periodKey(
            year = cal.get(Calendar.YEAR),
            month1Based = cal.get(Calendar.MONTH) + 1,
            dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun nextPeriodDateLabel(
        millis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        val day = cal.get(Calendar.DAY_OF_MONTH)
        if (day <= 15) {
            cal.set(Calendar.DAY_OF_MONTH, 16)
        } else {
            cal.set(Calendar.DAY_OF_MONTH, 1)
            cal.add(Calendar.MONTH, 1)
        }
        val formatter = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        return formatter.format(cal.time)
    }

    fun nextStyle(
        current: KuStyle,
        random: Random = Random.Default
    ): KuStyle {
        val candidates = KuStyle.entries.filter { it != current }
        if (candidates.isEmpty()) return current
        return candidates[random.nextInt(candidates.size)]
    }

    fun decide(
        enabled: Boolean,
        currentStyle: KuStyle,
        lastPeriod: String,
        todayPeriod: String,
        isStreamLive: Boolean,
        random: Random = Random.Default
    ): RotationDecision {
        if (!enabled) {
            return RotationDecision(
                newStyle = currentStyle,
                newLastPeriod = lastPeriod,
                styleChanged = false,
                periodUpdated = false
            )
        }
        if (isStreamLive) {
            return RotationDecision(
                newStyle = currentStyle,
                newLastPeriod = lastPeriod,
                styleChanged = false,
                periodUpdated = false
            )
        }
        if (lastPeriod.isBlank()) {
            return RotationDecision(
                newStyle = currentStyle,
                newLastPeriod = todayPeriod,
                styleChanged = false,
                periodUpdated = lastPeriod != todayPeriod
            )
        }
        if (lastPeriod == todayPeriod) {
            return RotationDecision(
                newStyle = currentStyle,
                newLastPeriod = lastPeriod,
                styleChanged = false,
                periodUpdated = false
            )
        }
        val picked = nextStyle(currentStyle, random)
        return RotationDecision(
            newStyle = picked,
            newLastPeriod = todayPeriod,
            styleChanged = picked != currentStyle,
            periodUpdated = true
        )
    }

    fun isStreamCurrentlyLive(): Boolean {
        return try {
            RtmpStreamEngine.getExistingInstanceOrNull()?.isSessionLive() == true
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun maybeRotate(
        context: Context,
        isStreamLive: Boolean = isStreamCurrentlyLive(),
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        random: Random = Random.Default
    ): Boolean {
        val prefs = StudioPreferences(context.applicationContext)
        val decision = decide(
            enabled = prefs.isStyleAutoSwitchEnabledSync(),
            currentStyle = prefs.getUiStyleSync(),
            lastPeriod = prefs.getStyleLastRotationPeriodSync(),
            todayPeriod = periodKey(nowMillis, timeZone),
            isStreamLive = isStreamLive,
            random = random
        )
        if (decision.styleChanged) {
            prefs.setUiStyle(decision.newStyle)
        }
        if (decision.periodUpdated) {
            prefs.setStyleLastRotationPeriod(decision.newLastPeriod)
        }
        return decision.styleChanged
    }
}
