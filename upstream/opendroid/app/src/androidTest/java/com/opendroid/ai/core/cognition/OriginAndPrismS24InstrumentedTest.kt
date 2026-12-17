package com.opendroid.ai.core.cognition

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.di.ResonanceSingletonEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Physical Galaxy S24 verification for:
 * - PHASE D: ORIGIN Local Intelligence (LiteRT-LM Qwen 2.5 0.5B genuine offline token streaming)
 * - PHASE F: ORIGIN LEARN (ARM64 C++ native JNI LoRA gradient backpropagation + AdamW checkpoint)
 */
@RunWith(AndroidJUnit4::class)
class OriginAndPrismS24InstrumentedTest {

    companion object {
        private const val TAG = "ORIGIN_S24"
    }

    @Test
    fun originQwen05BRunsGenuineOfflineGenerationWithRealTelemetryOnS24(): Unit = runBlocking {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            targetContext.applicationContext,
            ResonanceSingletonEntryPoint::class.java
        )
        val originEngine = entry.originLocalEngine()
        val installed = originEngine.resolveInstalledModels()
        assertTrue(
            "Expected qwen-2.5-0.5b-it-litert verified on S24 external files dir",
            installed.any { it.id == "qwen-2.5-0.5b-it-litert" }
        )

        val systemPrompt = AmeIdentityCore.buildFastConversationPrompt(
            autoModeLabel = "MANUAL",
            relevantContext = "Owner is Zarro. Running fully offline on Galaxy S24.",
            userName = "Zarro",
            activeProvider = "LiteRT-LM (On-device)",
            activeModel = "qwen-2.5-0.5b-it-litert"
        )
        val userMessages = listOf(
            ChatMessage(id = "origin-q1", text = "Say a warm one-sentence hello to Zarro.", sender = ChatMessage.Sender.USER)
        )

        val tColdStart = SystemClock.elapsedRealtime()
        val (coldEnv, coldReport) = originEngine.streamAndMeasure(
            promptText = "Say a warm one-sentence hello to Zarro.",
            systemPrompt = systemPrompt,
            messages = userMessages,
            modelId = "qwen-2.5-0.5b-it-litert"
        )
        val wallColdMs = SystemClock.elapsedRealtime() - tColdStart
        assertTrue("Expected non-empty cold local reply", coldEnv.displayText.isNotBlank())
        assertTrue("Expected SHA-256 verification flag true", coldReport.checksumVerified)

        val warmMessages = listOf(
            ChatMessage(id = "origin-q2", text = "What is two plus two? Answer briefly.", sender = ChatMessage.Sender.USER)
        )
        val (warmEnv, warmReport) = originEngine.streamAndMeasure(
            promptText = "What is two plus two? Answer briefly.",
            systemPrompt = systemPrompt,
            messages = warmMessages,
            modelId = "qwen-2.5-0.5b-it-litert"
        )
        assertTrue("Expected non-empty warm local reply", warmEnv.displayText.isNotBlank())
        assertEquals("qwen-2.5-0.5b-it-litert", warmReport.modelId)

        Log.i(
            TAG,
            "COLD wallMs=$wallColdMs ttftMs=${coldReport.coldTtftMs} totalMs=${coldReport.totalMs} " +
                "toks=${coldReport.approxTokensGenerated} tokPerSec=${"%.1f".format(coldReport.decodeTokensPerSec)} " +
                "pssMb=${"%.1f".format(coldReport.peakPssMb)} thermal=${coldReport.thermalStatus} " +
                "reply='${coldEnv.displayText.take(120)}'"
        )
        Log.i(
            TAG,
            "WARM ttftMs=${warmReport.coldTtftMs} totalMs=${warmReport.totalMs} " +
                "toks=${warmReport.approxTokensGenerated} tokPerSec=${"%.1f".format(warmReport.decodeTokensPerSec)} " +
                "pssMb=${"%.1f".format(warmReport.peakPssMb)} thermal=${warmReport.thermalStatus} " +
                "reply='${warmEnv.displayText.take(120)}'"
        )
        Unit
    }

    @Test
    fun originLearnRunsNativeArm64LoRaTrainingAndRollbackOnPhysicalS24() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Expected libame_origin_train_jni.so loaded on ARM64 S24", OriginNativeTrainer.isNativeLoaded)

        val testDir = File(targetContext.cacheDir, "origin_learn_s24_qual")
        testDir.deleteRecursively()
        try {
            val mgr = OriginLearnManager(testDir)
            val samples = listOf(
                OriginDatasetItem(inputText = "good morning Zarrooo sweetie", preferredResponseHint = "Heeyyy Zarrooo!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, createdAtMs = 10),
                OriginDatasetItem(inputText = "hey Zarro miss you today", preferredResponseHint = "Hiiii Zarrooo!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, createdAtMs = 20),
                OriginDatasetItem(inputText = "debug kotlin gradle stacktrace crash", preferredResponseHint = "Check exact line.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, createdAtMs = 30),
                OriginDatasetItem(inputText = "measure vulkan pss latency on s24", preferredResponseHint = "Verify hardware metrics.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, createdAtMs = 40),
                OriginDatasetItem(inputText = "good morning Zarrooo warmth", preferredResponseHint = "Hiiii!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, isHeldOutValidation = true, createdAtMs = 50),
                OriginDatasetItem(inputText = "vulkan stacktrace debug check", preferredResponseHint = "Precision mode.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, isHeldOutValidation = true, createdAtMs = 60)
            )
            samples.forEach { mgr.datasetStore.addOrUpdate(it) }

            val v1 = mgr.trainFromDataset(
                baseModelId = "qwen-2.5-0.5b-it-litert",
                baseModelSha256 = "e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2",
                epochs = 35
            ).getOrThrow()
            assertTrue("Expected native C++ JNI execution", v1.usedNativeJni)
            assertTrue("Expected real training loss drop: ${v1.initialLoss} -> ${v1.finalLoss}", v1.finalLoss < v1.initialLoss)
            assertEquals(OriginTrainingClass.WARM_AFFECTIONATE, mgr.inferStyleClass("good morning Zarrooo"))
            assertEquals(OriginTrainingClass.TECHNICAL_PRECISE, mgr.inferStyleClass("debug gradle stacktrace"))

            val v2 = mgr.trainFromDataset(
                baseModelId = "qwen-2.5-0.5b-it-litert",
                baseModelSha256 = "e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2",
                epochs = 50,
                learningRate = 0.14f
            ).getOrThrow()
            assertNotEquals(v1.adapterSha256, v2.adapterSha256)

            val rolledBack = mgr.adapterRegistry.rollbackToPrevious()
            assertEquals(v1.adapterId, rolledBack?.adapterId)

            Log.i(
                TAG,
                "ORIGIN_LEARN nativeJni=${v1.usedNativeJni} params=${v1.trainableParams} " +
                    "loss=${"%.4f".format(v1.initialLoss)}->${"%.4f".format(v1.finalLoss)} " +
                    "valAcc=${"%.2f".format(v1.initialValAcc)}->${"%.2f".format(v1.finalValAcc)} " +
                    "elapsedMs=${v1.elapsedMs} v1Sha=${v1.adapterSha256.take(16)} v2Sha=${v2.adapterSha256.take(16)}"
            )
        } finally {
            testDir.deleteRecursively()
        }
    }
}
