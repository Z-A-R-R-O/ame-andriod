package com.opendroid.ai.core.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceModelRegistryCustomTest {

    @Test
    fun `custom ids are recognized`() {
        assertTrue(OnDeviceModelRegistry.isCustomId("custom-my-model-abc12345"))
        assertFalse(OnDeviceModelRegistry.isCustomId("qwen-2.5-0.5b-it-litert"))
        assertFalse(OnDeviceModelRegistry.isCustomId("custom"))
    }

    @Test
    fun `customSpec is local import only never gated or managed`() {
        val spec = OnDeviceModelRegistry.customSpec(
            id = "custom-phi-deadbeef",
            displayName = "phi.litertlm",
            modelFilename = "phi.litertlm",
            expectedSize = 500_000_000L
        )
        assertEquals(OnDeviceBackend.LITERT_LM, spec.backend)
        assertEquals("Custom", spec.family)
        assertFalse(spec.authRequired)
        assertFalse(spec.isManagedDownloadAvailable)
        assertEquals(OnDeviceModelRegistry.CUSTOM_DEFAULT_CONTEXT_WINDOW, spec.contextWindow)
    }

    @Test
    fun `Gemma 4 E2B is recommended default litert entry and Qwen remains ungated fallback`() {
        val gemma = requireNotNull(OnDeviceModelRegistry.findById("gemma-4-e2b-it-litert"))
        assertTrue(gemma.isRecommended)
        assertFalse(gemma.authRequired)
        assertTrue(gemma.isManagedDownloadAvailable)

        val qwen = requireNotNull(OnDeviceModelRegistry.findById("qwen-2.5-0.5b-it-litert"))
        assertFalse(qwen.isRecommended)
        assertFalse(qwen.authRequired)
        assertTrue(qwen.isManagedDownloadAvailable)

        val recommended = requireNotNull(OnDeviceModelRegistry.recommendedFor(OnDeviceBackend.LITERT_LM))
        assertEquals("gemma-4-e2b-it-litert", recommended.id)
    }
}
