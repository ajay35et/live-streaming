package com.example

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.zerolag.livestudio.util.CrashReportManager
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Minimal accessibility tool service used only so Android allows concurrent microphone sharing. Reads or controls nothing on screen.
class DualMicAccessibilityService : AccessibilityService() {

    companion object {
        private val _isServiceConnected = MutableStateFlow(false)
        val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

        internal fun setServiceConnectedForTest(connected: Boolean) {
            _isServiceConnected.value = connected
        }

        fun getServiceComponentName(context: Context): ComponentName {
            return ComponentName(context.packageName, DualMicAccessibilityService::class.java.name)
        }

        fun isAccessibilityEnabledInSystem(context: Context): Boolean {
            return try {
                val resolver = context.contentResolver
                val masterEnabled = Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                if (masterEnabled == 0 && !_isServiceConnected.value) {
                    return false
                }
                val enabledServices = Settings.Secure.getString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return _isServiceConnected.value

                val target = getServiceComponentName(context)
                val targetFull = target.flattenToString()
                val targetShort = target.flattenToShortString()
                enabledServices.split(':').any { entry ->
                    val trimmed = entry.trim()
                    if (trimmed.isEmpty()) return@any false
                    val parsed = ComponentName.unflattenFromString(trimmed)
                    parsed == target ||
                        trimmed.equals(targetFull, ignoreCase = true) ||
                        trimmed.equals(targetShort, ignoreCase = true)
                }
            } catch (_: Exception) {
                _isServiceConnected.value
            }
        }

        fun openAccessibilitySettings(context: Context): Boolean {
            return try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    if (context !is android.app.Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isServiceConnected.value = true
        CrashReportManager.recordBreadcrumb("DualMic", "Accessibility service connected")
        StreamDiagnosticLogger.logEvent("DUAL_MIC_SERVICE_CONNECTED", "Dual Mic service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _isServiceConnected.value = false
        val enabledInSystem = runCatching {
            applicationContext?.let { isAccessibilityEnabledInSystem(it) } ?: false
        }.getOrDefault(false)
        CrashReportManager.recordBreadcrumb(
            "DualMic",
            "Accessibility service disconnected (enabledInSystem=$enabledInSystem)"
        )
        StreamDiagnosticLogger.logEvent(
            "DUAL_MIC_SERVICE_DISCONNECTED",
            "Dual Mic service disconnected (enabledInSystem=$enabledInSystem)"
        )
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        val wasConnected = _isServiceConnected.value
        _isServiceConnected.value = false
        CrashReportManager.recordBreadcrumb("DualMic", "Accessibility service destroyed")
        if (wasConnected) {
            val enabledInSystem = runCatching {
                applicationContext?.let { isAccessibilityEnabledInSystem(it) } ?: false
            }.getOrDefault(false)
            StreamDiagnosticLogger.logEvent(
                "DUAL_MIC_SERVICE_DISCONNECTED",
                "Dual Mic service disconnected (enabledInSystem=$enabledInSystem)"
            )
        }
        super.onDestroy()
    }
}
