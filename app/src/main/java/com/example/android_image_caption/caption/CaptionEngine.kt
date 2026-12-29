package com.example.android_image_caption.caption

enum class CaptionLanguage(val code: String) {
    ENGLISH("en"), VIETNAMESE("vi")
}

enum class CaptionSource { REMOTE, OFFLINE }

data class CaptionResult(val text: String, val source: CaptionSource, val seconds: Double)

enum class CaptionError { NOT_CONFIGURED, OFFLINE_UNAVAILABLE, OFFLINE_RESOURCE_LIMIT, OFFLINE_FAILED, NETWORK, SERVER, INVALID_RESPONSE, INVALID_IMAGE }

class CaptionException(val error: CaptionError, cause: Throwable? = null) : Exception(error.name, cause)

interface CaptionEngine {
    val available: Boolean
    suspend fun caption(image: ByteArray, language: CaptionLanguage): CaptionResult
}

/** Route online by default; never upload when offline-only is explicitly selected. */
class CaptionRepository(
    private val remote: CaptionEngine,
    private val offline: CaptionEngine? = null
) {
    val remoteAvailable: Boolean get() = remote.available
    val offlineAvailable: Boolean get() = offline?.available == true

    suspend fun caption(
        image: ByteArray,
        language: CaptionLanguage,
        connected: Boolean,
        preferOffline: Boolean = false
    ): CaptionResult {
        if (image.isEmpty() || image.size > 10 * 1024 * 1024) {
            throw CaptionException(CaptionError.INVALID_IMAGE)
        }
        if (preferOffline) {
            if (offline?.available == true) return offline.caption(image, language)
            throw CaptionException(CaptionError.OFFLINE_UNAVAILABLE)
        }
        if (connected && remote.available) return remote.caption(image, language)
        if (offline?.available == true) return offline.caption(image, language)
        throw CaptionException(
            if (connected) CaptionError.NOT_CONFIGURED else CaptionError.OFFLINE_UNAVAILABLE
        )
    }
}
