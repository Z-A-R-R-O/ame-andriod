package com.opendroid.ai

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.service.OpenDroidService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AmeIdentityTest {

    @Test
    fun `application id and version match Ame 0_1_0 identity`() {
        assertEquals("com.zarro.ame", BuildConfig.APPLICATION_ID)
        assertNotEquals("com.opendroid.aiagent", BuildConfig.APPLICATION_ID)
        assertEquals("0.1.0", BuildConfig.VERSION_NAME)
        assertEquals(1, BuildConfig.VERSION_CODE)
    }

    @Test
    fun `app resources and provider authorities reflect Ame identity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.zarro.ame", context.packageName)
        assertEquals("AME", context.getString(R.string.app_name))
        assertTrue(context.getString(R.string.accessibility_service_desc).contains("Ameila inside AME"))

        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PROVIDERS
        )
        val authorities = packageInfo.providers.orEmpty().mapNotNull { it.authority }
        assertTrue(
            "Expected ShizukuProvider authority com.zarro.ame.shizuku, got $authorities",
            authorities.contains("com.zarro.ame.shizuku")
        )
        assertTrue(
            "No com.opendroid.aiagent authority may remain, got $authorities",
            authorities.none { it.startsWith("com.opendroid.aiagent") }
        )
    }

    @Test
    fun `service trigger action uses Ame namespace`() {
        assertEquals("com.zarro.ame.action.TRIGGER_RECORD", OpenDroidService.ACTION_TRIGGER_RECORD)
    }
}
