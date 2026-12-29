package com.example.android_image_caption.caption.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineDeviceParityTest {
    @Test fun installedModelMatchesReference() = runBlocking {
        val engine = OfflineCaptionEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue("Install the external V6.3 bundle first", engine.installed)
        assertFalse(engine.available)
        val report = engine.verifyOnDevice()
        assertTrue(report.images > 0)
        assertTrue(engine.available)
        println("Real device fixture verification: $report")
    }
}
