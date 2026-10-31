package com.veyminore.ame.core

import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAssistantEngineTest {
    @Test
    fun offlineReplyIsTransparentAboutMissingZetroConnection() {
        val response = OfflineAssistantEngine().respond("Hello AME")

        assertTrue(response.isLocalFallback)
        assertTrue(response.text.contains("ZETRO is not connected yet"))
    }
}
