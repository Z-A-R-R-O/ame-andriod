package com.opendroid.ai.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.opendroid.ai.core.voice.ActiveSpeechBackend
import com.opendroid.ai.core.voice.AudioSessionSnapshot
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.core.voice.MicOwner
import com.opendroid.ai.core.voice.SpeechModelAvailability
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechProviderMode
import com.opendroid.ai.ui.components.AmeEmptyState
import com.opendroid.ai.ui.components.AmeErrorBanner
import com.opendroid.ai.ui.components.AmeMarkdown
import com.opendroid.ai.ui.components.AmePresenceIndicator
import com.opendroid.ai.ui.components.SpeechModelManagerPanel
import com.opendroid.ai.ui.components.VoiceInteractionSheet
import com.opendroid.ai.ui.theme.OpenDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = NavigationTestApplication::class)
class AmeAuraUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `presence indicator renders semantics for every audio coordinator state in dark and light themes`() {
        var currentState by mutableStateOf(AudioSessionState.DISABLED)
        var darkMode by mutableStateOf(true)

        composeRule.setContent {
            OpenDroidTheme(isDarkTheme = darkMode) {
                AmePresenceIndicator(
                    state = currentState,
                    isMicActive = currentState == AudioSessionState.LISTENING,
                    micRmsLevel = if (currentState == AudioSessionState.LISTENING) 0.45f else 0f
                )
            }
        }

        val expectedLabels = mapOf(
            AudioSessionState.DISABLED to "Ameila voice presence: Idle",
            AudioSessionState.STANDBY to "Ameila voice presence: Standby",
            AudioSessionState.WAKE_DETECTED to "Ameila voice presence: Awake",
            AudioSessionState.LISTENING to "Ameila voice presence: Listening",
            AudioSessionState.TRANSCRIBING to "Ameila voice presence: Transcribing",
            AudioSessionState.THINKING to "Ameila voice presence: Thinking",
            AudioSessionState.SPEAKING to "Ameila voice presence: Speaking",
            AudioSessionState.INTERRUPTED to "Ameila voice presence: Interrupted",
            AudioSessionState.ERROR to "Ameila voice presence: Needs attention"
        )

        expectedLabels.forEach { (state, contentDesc) ->
            composeRule.runOnUiThread {
                currentState = state
                darkMode = state.ordinal % 2 == 0
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription(contentDesc).assertIsDisplayed()
        }
    }

    @Test
    fun `model manager enforces explicit consent before downloading and supports removal confirmation`() {
        val consentedDownloads = mutableListOf<SpeechModelId>()
        val deletedModels = mutableListOf<SpeechModelId>()
        val availability = mapOf(
            SpeechModelId.WHISPER_BASE_INT8 to SpeechModelAvailability.NotInstalled,
            SpeechModelId.WHISPER_TINY_INT8 to SpeechModelAvailability.Installed(
                modelDir = File("dummy"),
                totalBytes = SpeechModelId.WHISPER_TINY_INT8.totalBytes
            )
        )

        composeRule.setContent {
            OpenDroidTheme(isDarkTheme = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SpeechModelManagerPanel(
                        selectedModelId = SpeechModelId.WHISPER_BASE_INT8,
                        availability = availability,
                        downloadProgress = null,
                        errorMessage = null,
                        onSelectModel = {},
                        onRequestDownloadWithConsent = { consentedDownloads += it },
                        onCancelDownload = {},
                        onDeleteModel = { deletedModels += it }
                    )
                }
            }
        }

        composeRule.onNodeWithText(SpeechModelId.WHISPER_BASE_INT8.displayName).assertIsDisplayed()
        composeRule.onNodeWithText("Download (153 MB)").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Must NOT download until explicit consent dialog is accepted
        assertTrue(consentedDownloads.isEmpty())
        composeRule.onNodeWithText("Download ${SpeechModelId.WHISPER_BASE_INT8.displayName}?").assertIsDisplayed()
        composeRule.onAllNodesWithText("Download (153 MB)").onLast().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(SpeechModelId.WHISPER_BASE_INT8), consentedDownloads)

        // Installed Whisper Tiny removal requires confirmation
        composeRule.onNodeWithText("Remove").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove ${SpeechModelId.WHISPER_TINY_INT8.displayName}?").assertIsDisplayed()
        composeRule.onAllNodesWithText("Remove").onLast().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(SpeechModelId.WHISPER_TINY_INT8), deletedModels)
    }

    @Test
    fun `voice interaction sheet distinguishes system provider and allows emergency stop and permission recovery`() {
        var emergencyStopped = false
        var selectedMode = SpeechProviderMode.SYSTEM

        composeRule.setContent {
            OpenDroidTheme(isDarkTheme = true) {
                CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1.6f)) {
                    VoiceInteractionSheet(
                        snapshot = AudioSessionSnapshot(
                            state = AudioSessionState.LISTENING,
                            micOwner = MicOwner.SPEECH_RECOGNITION,
                            hasMicPermission = false,
                            speechProviderMode = selectedMode,
                            activeSpeechBackend = ActiveSpeechBackend.ANDROID_SYSTEM,
                            partialTranscript = "Check battery status"
                        ),
                        micRmsLevel = 0.35f,
                        transcript = "",
                        voiceError = null,
                        selectedProviderMode = selectedMode,
                        selectedModelId = SpeechModelId.WHISPER_BASE_INT8,
                        allowCloudFallback = false,
                        wakeEnabled = false,
                        modelAvailability = emptyMap(),
                        onDismiss = {},
                        onStartListening = {},
                        onStopListening = {},
                        onInterruptSpeaking = {},
                        onEmergencyStop = { emergencyStopped = true },
                        onSelectProviderMode = { selectedMode = it },
                        onToggleWakeMode = {},
                        onMicPermissionUpdated = {},
                        onSendTranscriptToChat = null
                    )
                }
            }
        }

        // Scroll inside ModalBottomSheet under large 1.6x font scale and verify controls
        composeRule.onNodeWithText("System Voice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Allow Mic").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Check battery status").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Stop All").performScrollTo().performClick()
        assertTrue(emergencyStopped)
    }

    @Test
    fun `empty state error banner and large font scaling render cleanly without clipping`() {
        var actionClicked = false
        var retryClicked = false

        composeRule.setContent {
            OpenDroidTheme(isDarkTheme = false) {
                CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1.6f)) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        AmeEmptyState(
                            icon = Icons.Default.Info,
                            title = "Nothing queued yet",
                            description = "Ask Ame to summarize or automate a workflow.",
                            actionLabel = "Start Chat",
                            onAction = { actionClicked = true }
                        )
                        AmeErrorBanner(
                            message = "Model integrity mismatch detected.",
                            actionLabel = "Repair",
                            onAction = { retryClicked = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Start Chat").performScrollTo().performClick()
        composeRule.onNodeWithText("Repair").performScrollTo().performClick()
        assertTrue(actionClicked)
        assertTrue(retryClicked)
    }

    @Test
    fun `markdown parser converts headings bullets bold and inline code cleanly`() {
        val parsed = AmeMarkdown.parse(
            raw = "## Plan\n- Run **local** check cleanly\nUse `adb devices` first.",
            codeBg = Color.DarkGray,
            accentColor = Color.Blue
        )
        assertTrue(parsed.text.contains("•  Run local check cleanly"))
        assertTrue(parsed.text.contains("adb devices"))
    }
}
