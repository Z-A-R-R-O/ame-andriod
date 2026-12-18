package com.opendroid.ai.core.cognition

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Physical Samsung Galaxy S24 (Exynos 2400) qualification suite comparing
 * `gemma-4-e2b-it-litert` against `qwen-2.5-0.5b-it-litert` BEFORE promoting defaults.
 */
@RunWith(AndroidJUnit4::class)
class Gemma4E2BQualificationS24InstrumentedTest {

    companion object {
        private const val TAG = "GEMMA4_E2B_S24"
    }

    @Test
    fun qualifyGemma4E2BVsQwenOnGalaxyS24(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            ctx.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val originEngine = entry.originLocalEngine()
        val liteRtProvider = entry.liteRTLMProvider()
        val installedIds = originEngine.resolveInstalledModels().map { it.id }.toSet()
        Log.i(TAG, "INSTALLED_VERIFIED_MODELS=$installedIds")
        assertTrue("Expected qwen-2.5-0.5b-it-litert verified", "qwen-2.5-0.5b-it-litert" in installedIds)
        assertTrue("Expected gemma-4-e2b-it-litert verified", "gemma-4-e2b-it-litert" in installedIds)

        val learnDir = File(ctx.filesDir, "gemma4_qual_learn").apply { mkdirs() }
        val systemPrompt = AmeIdentityCore.buildFastConversationPrompt(
            autoModeLabel = "LOCAL",
            relevantContext = "Owner is Zarro. Running fully offline on Galaxy S24.",
            userName = "Zarro",
            activeProvider = "LiteRT-LM (On-device)",
            activeModel = "gemma-4-e2b-it-litert"
        )

        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        fun batteryPct(): Int = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        fun thermalCode(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm?.currentThermalStatus ?: -1 else -1

        // 1. Qwen 2.5 0.5B cold + warm + release (wrap so Gemma 4 E2B always runs even if .task runtime rejects)
        liteRtProvider.releaseEngine()
        var qCold: Pair<String, OriginBenchmarkReport>? = null
        var qWarm: Pair<String, OriginBenchmarkReport>? = null
        var qBackend: String? = null
        var qLoadMs = 0L
        var qErr: String? = null
        runCatching {
            qCold = measureModel(
                originEngine = originEngine,
                modelId = "qwen-2.5-0.5b-it-litert",
                prompt = "Hi Ameila, what is my name and what app is this? Reply concisely.",
                systemPrompt = systemPrompt,
                learnDir = learnDir
            )
            qBackend = liteRtProvider.lastInitializedBackend
            qLoadMs = liteRtProvider.lastInitializeDurationMs
            qWarm = measureModel(
                originEngine = originEngine,
                modelId = "qwen-2.5-0.5b-it-litert",
                prompt = "If 3 notebooks cost 27 total, how much does 1 cost? Reply with number only.",
                systemPrompt = systemPrompt,
                learnDir = learnDir
            )
        }.onFailure { t ->
            qErr = "${t.javaClass.simpleName}: ${t.message}"
        }
        liteRtProvider.releaseEngine()
        assertFalse("Expected engine released after Qwen pass", liteRtProvider.isEngineResident())

        // 2. Gemma 4 E2B cold + warm + quality suite
        val bStart = batteryPct()
        val tStart = thermalCode()
        val gCold = measureModel(
            originEngine = originEngine,
            modelId = "gemma-4-e2b-it-litert",
            prompt = "Hi Ameila, what is my name and what app is this? Reply concisely and warmly.",
            systemPrompt = systemPrompt,
            learnDir = learnDir
        )
        val gBackend = liteRtProvider.lastInitializedBackend
        val gLoadMs = liteRtProvider.lastInitializeDurationMs
        assertTrue("Expected Gemma 4 E2B engine resident after cold run", liteRtProvider.isEngineResident())

        val gWarm = measureModel(
            originEngine = originEngine,
            modelId = "gemma-4-e2b-it-litert",
            prompt = "If 3 notebooks cost 27 total, how much does 1 cost? Reply with number only.",
            systemPrompt = systemPrompt,
            learnDir = learnDir
        )
        val gEmotion = measureModel(
            originEngine = originEngine,
            modelId = "gemma-4-e2b-it-litert",
            prompt = "Zarro just finished a huge milestone! React affectionately as Ameila in 1-2 short sentences.",
            systemPrompt = systemPrompt,
            learnDir = learnDir
        )
        val gMulti = measureModel(
            originEngine = originEngine,
            modelId = "gemma-4-e2b-it-litert",
            prompt = "Vanakkam Ameila, eppadi irukka? Answer warmly in short simple English.",
            systemPrompt = systemPrompt,
            learnDir = learnDir
        )
        val gTool = measureModel(
            originEngine = originEngine,
            modelId = "gemma-4-e2b-it-litert",
            prompt = """Return ONLY this JSON object with no other text: {"tool":"set_timer","minutes":5}""",
            systemPrompt = "You are a precise JSON formatter inside AME. Output only valid JSON when requested.",
            learnDir = learnDir
        )
        val bEnd = batteryPct()
        val tEnd = thermalCode()

        // 3. AORA ZERO discipline check: release unloads Gemma cleanly
        liteRtProvider.releaseEngine()
        assertFalse("Expected Gemma 4 E2B unloaded on AORA ZERO release", liteRtProvider.isEngineResident())

        Log.i(
            TAG,
            "QWEN_S24 err=$qErr backend=$qBackend initMs=$qLoadMs coldTtftMs=${qCold?.second?.coldTtftMs} " +
                "coldTotalMs=${qCold?.second?.totalMs} warmTtftMs=${qWarm?.second?.coldTtftMs} warmTotalMs=${qWarm?.second?.totalMs} " +
                "warmTps=${"%.2f".format(qWarm?.second?.decodeTokensPerSec ?: 0.0)} pssMb=${"%.1f".format(qWarm?.second?.peakPssMb ?: 0.0)} " +
                "idReply='${qCold?.first?.take(100)}' mathReply='${qWarm?.first?.take(60)}'"
        )
        Log.i(
            TAG,
            "GEMMA4_E2B_S24 backend=$gBackend initMs=$gLoadMs coldTtftMs=${gCold.second.coldTtftMs} " +
                "coldTotalMs=${gCold.second.totalMs} warmTtftMs=${gWarm.second.coldTtftMs} warmTotalMs=${gWarm.second.totalMs} " +
                "warmTps=${"%.2f".format(gWarm.second.decodeTokensPerSec)} pssMb=${"%.1f".format(gWarm.second.peakPssMb)} " +
                "batt=${bStart}->${bEnd}% thermal=${tStart}->${tEnd}"
        )
        Log.i(
            TAG,
            "GEMMA4_OUTPUTS id='${gCold.first.take(120)}' math='${gWarm.first.take(40)}' " +
                "emo='${gEmotion.first.take(120)}' multi='${gMulti.first.take(120)}' tool='${gTool.first.take(120)}'"
        )

        val mathOk = gWarm.first.contains("9") || Regex("\\bnine\\b", RegexOption.IGNORE_CASE).containsMatchIn(gWarm.first)
        assertTrue("Expected Gemma 4 E2B to answer math correctly, got '${gWarm.first}'", mathOk)
        assertTrue("Expected Gemma 4 E2B non-empty identity reply", gCold.first.isNotBlank())
        assertTrue("Expected Gemma 4 E2B no OpenDroid identity leak", !gCold.first.contains("OpenDroid", ignoreCase = true))
        assertTrue("Expected Gemma 4 E2B tool JSON formatting, got '${gTool.first}'", gTool.first.contains("set_timer") && gTool.first.contains("{"))
        assertTrue("Expected Qwen fallback to work too, got qErr=$qErr", qErr == null && qWarm?.first?.isNotBlank() == true)
        learnDir.deleteRecursively()
    }

    private suspend fun measureModel(
        originEngine: OriginLocalEngine,
        modelId: String,
        prompt: String,
        systemPrompt: String,
        learnDir: File
    ): Pair<String, OriginBenchmarkReport> {
        val (env, rep) = originEngine.streamAndMeasure(
            promptText = prompt,
            systemPrompt = systemPrompt,
            messages = listOf(ChatMessage(id = "${modelId}_${prompt.hashCode()}", text = prompt, sender = ChatMessage.Sender.USER)),
            modelId = modelId,
            learnRootDir = learnDir
        )
        return env.displayText to rep
    }
}
