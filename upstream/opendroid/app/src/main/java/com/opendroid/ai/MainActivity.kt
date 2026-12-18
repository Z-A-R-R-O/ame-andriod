package com.opendroid.ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.aora.AoraEdgeOverlayService
import com.opendroid.ai.core.aora.AoraExperienceController
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit
import com.opendroid.ai.core.service.OpenDroidService
import com.opendroid.ai.data.repository.SettingsRepository
import com.opendroid.ai.ui.OpenDroidNavigation
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.theme.OpenDroidTheme
import com.opendroid.ai.ui.theme.enableOpenDroidEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var aoraExperienceController: AoraExperienceController

    override fun onCreate(savedInstanceState: Bundle?) {
        enableOpenDroidEdgeToEdge(isDarkTheme = true)
        super.onCreate(savedInstanceState)
        handleEdgeDestinationIntent(intent)

        // Start foreground assistant service only if RECORD_AUDIO permission is granted
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            OpenDroidService.start(this)
        }

        setContent {
            val config by settingsRepository.llmConfig.collectAsState(
                initial = com.opendroid.ai.data.models.LLMConfig()
            )
            val experience by aoraExperienceController.experience.collectAsState()

            LaunchedEffect(experience.overlayPermitted, config.aoraEdgeConfig.enabled) {
                syncEdgeOverlayService(enabled = config.aoraEdgeConfig.enabled)
            }

            OpenDroidTheme(isDarkTheme = config.isDarkMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = AppTheme.colors.background
                ) {
                    OpenDroidNavigation()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEdgeDestinationIntent(intent)
    }

    private fun handleEdgeDestinationIntent(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_EDGE_DESTINATION) == "settings") {
            val cat = intent.getStringExtra(EXTRA_EDGE_CATEGORY)
            com.opendroid.ai.core.aora.AoraOverlayNavigationBridge.requestSettings(categoryName = cat)
        }
    }

    override fun onResume() {
        super.onResume()
        aoraExperienceController.refreshOverlayPermission()
        val exp = aoraExperienceController.experience.value
        syncEdgeOverlayService(enabled = exp.edgeConfig.enabled)
    }

    private fun syncEdgeOverlayService(enabled: Boolean) {
        val allowed = enabled && AoraHardwareCapabilityAudit.canDrawOverlays(this)
        val intent = Intent(this, AoraEdgeOverlayService::class.java)
        if (allowed) {
            runCatching { startService(intent) }
        } else {
            runCatching { stopService(intent) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // We want the foreground service to continue running even if UI is destroyed
        // to maintain wake word tracking, but we can stop it if the user wants full quit.
        // For production autonomous helper, we keep the service running in background.
    }

    companion object {
        const val EXTRA_EDGE_DESTINATION = "ame_edge_destination"
        const val EXTRA_EDGE_CATEGORY = "ame_edge_category"
    }
}

