package com.example.android_image_caption.caption

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class CaptionRepositoryTest {
    private val remote = object : CaptionEngine {
        override val available = true
        override suspend fun caption(image: ByteArray, language: CaptionLanguage) =
            CaptionResult(language.code, CaptionSource.REMOTE, 0.01)
    }

    @Test fun onlineUsesRemote() = runBlocking {
        val result = CaptionRepository(remote).caption(byteArrayOf(1), CaptionLanguage.VIETNAMESE, true)
        assertEquals("vi", result.text)
        assertEquals(CaptionSource.REMOTE, result.source)
    }

    @Test fun offlineWithoutEngineFailsClosed() = runBlocking {
        val repository = CaptionRepository(remote)
        assertFalse(repository.offlineAvailable)
        try {
            repository.caption(byteArrayOf(1), CaptionLanguage.ENGLISH, false)
            fail("Offline must not use the legacy model or send a request")
        } catch (e: CaptionException) {
            assertEquals(CaptionError.OFFLINE_UNAVAILABLE, e.error)
        }
    }

    @Test fun verifiedOfflineEngineCanBeInjected() = runBlocking {
        val offline = object : CaptionEngine {
            override val available = true
            override suspend fun caption(image: ByteArray, language: CaptionLanguage) =
                CaptionResult("offline fixture", CaptionSource.OFFLINE, 0.01)
        }
        val result = CaptionRepository(remote, offline).caption(byteArrayOf(1), CaptionLanguage.ENGLISH, false)
        assertEquals(CaptionSource.OFFLINE, result.source)
    }

    @Test fun offlineOnlyNeverUploadsWhenOnline() = runBlocking {
        val repository = CaptionRepository(remote)
        try {
            repository.caption(byteArrayOf(1), CaptionLanguage.ENGLISH, true, preferOffline = true)
            fail("Offline-only mode must not use the remote engine")
        } catch (e: CaptionException) {
            assertEquals(CaptionError.OFFLINE_UNAVAILABLE, e.error)
        }
        val offline = object : CaptionEngine {
            override val available = true
            override suspend fun caption(image: ByteArray, language: CaptionLanguage) =
                CaptionResult("local", CaptionSource.OFFLINE, 0.01)
        }
        val result = CaptionRepository(remote, offline).caption(byteArrayOf(1), CaptionLanguage.ENGLISH, true, true)
        assertEquals(CaptionSource.OFFLINE, result.source)
    }
}
