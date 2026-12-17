package com.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.ui.theme.KuLiveTheme
import com.example.ui.theme.KuThemeMode
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.ui.navigation.AppNavigation
import com.zerolag.livestudio.ui.theme.KuStyleRotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_REACQUIRE_SCREEN_CAPTURE = "EXTRA_REACQUIRE_SCREEN_CAPTURE"
        const val EXTRA_RESUME_CRASHED_STREAM = "EXTRA_RESUME_CRASHED_STREAM"
        const val EXTRA_OPEN_HOME_FOR_UPDATE = "EXTRA_OPEN_HOME_FOR_UPDATE"
    }

    private var onConsentGrantedCallback: (() -> Unit)? = null
    private var onConsentDeniedCallback: (() -> Unit)? = null
    private var reacquireScreenCaptureTrigger by mutableIntStateOf(0)
    private var resumeCrashedStreamTrigger by mutableIntStateOf(0)
    private var openHomeForUpdateTrigger by mutableIntStateOf(0)

    private fun handleIntentExtras(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_REACQUIRE_SCREEN_CAPTURE, false)) {
            intent.removeExtra(EXTRA_REACQUIRE_SCREEN_CAPTURE)
            reacquireScreenCaptureTrigger++
        }
        if (intent.getBooleanExtra(EXTRA_RESUME_CRASHED_STREAM, false)) {
            intent.removeExtra(EXTRA_RESUME_CRASHED_STREAM)
            resumeCrashedStreamTrigger++
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_HOME_FOR_UPDATE, false)) {
            intent.removeExtra(EXTRA_OPEN_HOME_FOR_UPDATE)
            openHomeForUpdateTrigger++
        }
    }

    override fun onStart() {
        super.onStart()
        RtmpStreamEngine.getInstance(this).onAppForegroundChanged(true)
        com.zerolag.livestudio.streaming.service.RemoteControlServer.ensureNetworkCallbackRegistered(this)
        com.zerolag.livestudio.streaming.service.RemoteControlServer.onAppStarted(this)
        com.zerolag.livestudio.streaming.service.RemoteControlServer.onAppForegroundChanged(this, true)
        lifecycleScope.launch(Dispatchers.IO) {
            KuStyleRotation.maybeRotate(this@MainActivity)
        }
    }

    override fun onResume() {
        super.onResume()
        val updateManager = com.zerolag.livestudio.update.AppUpdateManager.getInstance(this)
        updateManager.continuePendingInstall(this)
        updateManager.checkNow()
    }

    override fun onStop() {
        super.onStop()
        RtmpStreamEngine.getInstance(this).onAppForegroundChanged(false)
        com.zerolag.livestudio.streaming.service.RemoteControlServer.onAppForegroundChanged(this, false)
    }

    override fun onDestroy() {
        if (isFinishing) {
            com.zerolag.livestudio.streaming.service.RemoteControlServer.onAppDestroyed(this, isFinishing = true)
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntentExtras(intent)
        com.zerolag.livestudio.streaming.service.RemoteControlServer.ensureNetworkCallbackRegistered(this)
        com.zerolag.livestudio.streaming.service.RemoteControlServer.onAppStarted(this)
        setContent {
            val studioPrefs = remember(this) { StudioPreferences(applicationContext) }
            val engine = remember(this) { RtmpStreamEngine.getInstance(applicationContext) }
            val rawThemeMode by studioPrefs.themeMode.collectAsStateWithLifecycle(
                initialValue = studioPrefs.getThemeModeSync()
            )
            val amoledBlack by studioPrefs.amoledBlackEnabled.collectAsStateWithLifecycle(
                initialValue = studioPrefs.isAmoledBlackEnabledSync()
            )
            val uiStyle by studioPrefs.uiStyle.collectAsStateWithLifecycle(
                initialValue = studioPrefs.getUiStyleSync()
            )
            val streamState by engine.rtmpClient.streamState.collectAsStateWithLifecycle()
            val isStreamLive = streamState == StreamState.LIVE ||
                streamState == StreamState.STALLED ||
                streamState == StreamState.PAUSED ||
                streamState == StreamState.CONNECTING ||
                streamState == StreamState.RECONNECTING

            KuLiveTheme(
                themeMode = KuThemeMode.fromString(rawThemeMode),
                amoledBlack = amoledBlack,
                style = uiStyle,
                isStreamLive = isStreamLive
            ) {
                val mediaProjectionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                        Log.i("MainActivity", "MediaProjection consent granted by user!")
                        LiveStreamService.startScreenCaptureService(
                            this,
                            result.resultCode,
                            result.data!!
                        )
                        val grantedCb = onConsentGrantedCallback
                        onConsentGrantedCallback = null
                        onConsentDeniedCallback = null
                        grantedCb?.invoke()
                    } else {
                        Log.w("MainActivity", "MediaProjection consent denied by user.")
                        RtmpStreamEngine.getInstance(applicationContext).setGoLiveRequested(false)
                        val deniedCb = onConsentDeniedCallback
                        onConsentGrantedCallback = null
                        onConsentDeniedCallback = null
                        if (deniedCb != null) {
                            deniedCb.invoke()
                        } else {
                            Toast.makeText(
                                this,
                                "Screen capture permission is needed to go live.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }

                AppNavigation(
                    reacquireScreenCaptureTrigger = reacquireScreenCaptureTrigger,
                    resumeCrashedStreamTrigger = resumeCrashedStreamTrigger,
                    openHomeForUpdateTrigger = openHomeForUpdateTrigger,
                    onRequestScreenCapture = { onConsentGranted, onConsentDenied ->
                        onConsentGrantedCallback = onConsentGranted
                        onConsentDeniedCallback = onConsentDenied
                        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        mediaProjectionLauncher.launch(mpManager.createScreenCaptureIntent())
                    }
                )
            }
        }
    }
}
