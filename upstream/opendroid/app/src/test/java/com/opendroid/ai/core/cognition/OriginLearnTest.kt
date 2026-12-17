package com.opendroid.ai.core.cognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class OriginLearnTest {

    @Test
    fun `dataset store enforces secret exclusion and contradiction resolution`() {
        val dir = Files.createTempDirectory("origin-ds-test").toFile()
        try {
            val store = OriginDatasetStore(dir)
            assertNull(
                store.addOrUpdate(
                    OriginDatasetItem(
                        inputText = "my api key is sk-test1234567890abcdef",
                        preferredResponseHint = "stored"
                    )
                )
            )
            store.addOrUpdate(
                OriginDatasetItem(
                    inputText = "How should you greet Zarro?",
                    preferredResponseHint = "Old formal greeting",
                    targetClass = OriginTrainingClass.CONCISE_DIRECT,
                    contradictionGroup = "greeting_style",
                    createdAtMs = 1000L
                )
            )
            store.addOrUpdate(
                OriginDatasetItem(
                    inputText = "How should you greet Zarro?",
                    preferredResponseHint = "Heeyyy Zarrooo!",
                    targetClass = OriginTrainingClass.WARM_AFFECTIONATE,
                    contradictionGroup = "greeting_style",
                    createdAtMs = 2000L
                )
            )
            val items = store.listItems()
            assertEquals(1, items.size)
            assertEquals(OriginTrainingClass.WARM_AFFECTIONATE, items.first().targetClass)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `origin learn performs real gradient updates reduces loss changes checksum and supports rollback`() {
        val dir = Files.createTempDirectory("origin-train-test").toFile()
        try {
            val mgr = OriginLearnManager(dir)
            val samples = listOf(
                OriginDatasetItem(inputText = "good morning Zarrooo sweetie", preferredResponseHint = "Heeyyy Zarrooo!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, createdAtMs = 10),
                OriginDatasetItem(inputText = "hey Zarro miss you today", preferredResponseHint = "Hiiii Zarrooo!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, createdAtMs = 20),
                OriginDatasetItem(inputText = "debug kotlin gradle stacktrace crash", preferredResponseHint = "Check exact line.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, createdAtMs = 30),
                OriginDatasetItem(inputText = "measure vulkan pss latency on s24", preferredResponseHint = "Verify hardware metrics.", targetClass = OriginTrainingClass.TECHNICAL_PRECISE, createdAtMs = 40),
                OriginDatasetItem(inputText = "yesss we finished it woohoo", preferredResponseHint = "Yesssss!!", targetClass = OriginTrainingClass.CELEBRATION_HYPE, isHeldOutValidation = true, createdAtMs = 50),
                OriginDatasetItem(inputText = "good morning Zarrooo warmth", preferredResponseHint = "Hiiii Zarro!", targetClass = OriginTrainingClass.WARM_AFFECTIONATE, isHeldOutValidation = true, createdAtMs = 60)
            )
            samples.forEach { mgr.datasetStore.addOrUpdate(it) }

            val r1 = mgr.trainFromDataset(
                baseModelId = "qwen-2.5-0.5b-it-litert",
                baseModelSha256 = "e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2",
                epochs = 30
            ).getOrThrow()

            assertTrue("Expected real training loss reduction: ${r1.initialLoss} -> ${r1.finalLoss}", r1.finalLoss < r1.initialLoss)
            assertTrue(r1.active)
            assertEquals(OriginTrainingClass.WARM_AFFECTIONATE, mgr.inferStyleClass("good morning Zarrooo"))
            assertEquals(OriginTrainingClass.TECHNICAL_PRECISE, mgr.inferStyleClass("debug gradle stacktrace"))

            // Train v2 with stronger LR and confirm different checksum + rollback back to v1
            val r2 = mgr.trainFromDataset(
                baseModelId = "qwen-2.5-0.5b-it-litert",
                baseModelSha256 = "e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2",
                epochs = 45,
                learningRate = 0.14f
            ).getOrThrow()

            assertNotEquals(r1.adapterSha256, r2.adapterSha256)
            assertEquals(r2.adapterId, mgr.adapterRegistry.getActiveAdapter()?.adapterId)

            val rolledBack = mgr.adapterRegistry.rollbackToPrevious()
            assertEquals(r1.adapterId, rolledBack?.adapterId)
            assertEquals(r1.adapterSha256, mgr.adapterRegistry.getActiveAdapter()?.adapterSha256)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `training respects voice session and thermal exclusion gates`() {
        val dir = Files.createTempDirectory("origin-gate-test").toFile()
        try {
            val mgr = OriginLearnManager(dir)
            mgr.datasetStore.addOrUpdate(OriginDatasetItem(inputText = "a", preferredResponseHint = "b", createdAtMs = 1))
            mgr.datasetStore.addOrUpdate(OriginDatasetItem(inputText = "c", preferredResponseHint = "d", createdAtMs = 2))

            assertTrue(mgr.trainFromDataset("m", "sha", thermalSafe = false).isFailure)
            assertTrue(mgr.trainFromDataset("m", "sha", voiceSessionActive = true).isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }
}
