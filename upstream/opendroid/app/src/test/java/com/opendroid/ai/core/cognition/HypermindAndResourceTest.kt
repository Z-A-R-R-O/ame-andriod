package com.opendroid.ai.core.cognition

import android.os.PowerManager
import com.opendroid.ai.core.voice.AudioSessionState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HypermindAndResourceTest {

    @Test
    fun `resource orchestrator pauses background training during voice sessions and severe thermals`() {
        val bus = ReflexEventBus()
        val orch = ResourceOrchestrator(bus)

        assertTrue(orch.canRunBackgroundTraining(AudioSessionState.STANDBY, PowerManager.THERMAL_STATUS_NONE).trainingAllowed)
        assertFalse(orch.canRunBackgroundTraining(AudioSessionState.SPEAKING, PowerManager.THERMAL_STATUS_NONE).trainingAllowed)
        assertFalse(orch.canRunBackgroundTraining(AudioSessionState.LISTENING, PowerManager.THERMAL_STATUS_NONE).trainingAllowed)
        assertFalse(orch.canRunBackgroundTraining(AudioSessionState.DISABLED, PowerManager.THERMAL_STATUS_SEVERE).trainingAllowed)

        orch.markTrainingStarted()
        orch.onVoiceOrThermalStateChanged(AudioSessionState.SPEAKING, PowerManager.THERMAL_STATUS_NONE)
        assertFalse(orch.isTrainingActive.value)
    }

    @Test
    fun `reflect builds dataset suggestions without admitting blanks`() {
        val reflect = ReflectEngine()
        assertTrue(reflect.buildLearningSuggestion("Morning Zarro", "Heeyyy Zarro!", OriginTrainingClass.WARM_AFFECTIONATE) != null)
        assertTrue(reflect.buildLearningSuggestion("", "ignored", OriginTrainingClass.GENERAL_CHAT) == null)
    }
}
