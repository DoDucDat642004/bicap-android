package com.example.android_image_caption.caption.offline

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import com.example.android_image_caption.caption.CaptionEngine
import com.example.android_image_caption.caption.CaptionError
import com.example.android_image_caption.caption.CaptionException
import com.example.android_image_caption.caption.CaptionLanguage
import com.example.android_image_caption.caption.CaptionResult
import com.example.android_image_caption.caption.CaptionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.abs

/** Offline inference is enabled in this process only after actual device fixture parity. */
class OfflineCaptionEngine(private val context: Context) : CaptionEngine, Closeable {
    private val mutex = Mutex()
    @Volatile private var verified: Pair<OfflineBundle, NativeOnnx>? = null
    val directory: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "bicap-v63")
    val installed: Boolean get() = File(directory, "sha256.json").isFile
    override val available: Boolean get() = verified != null

    /** Checks available memory and returns true when ample headroom exists to keep ORT sessions cached. */
    private fun checkMemoryAndSessionCachePolicy(): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val required = maxOf(
            3L * 1024 * 1024 * 1024,
            File(directory, "vision.onnx").length() * 3 + 256L * 1024 * 1024
        )
        if (manager.isLowRamDevice || info.lowMemory || info.availMem < required) {
            throw CaptionException(CaptionError.OFFLINE_RESOURCE_LIMIT)
        }
        return info.availMem >= required * 2
    }

    private fun releaseVerified() {
        val previous = verified
        verified = null
        previous?.second?.close()
    }

    override fun close() {
        releaseVerified()
    }

    /** Runs actual image tensor, vision, EN/VI text fixtures and resource measurements. */
    suspend fun verifyOnDevice(): OfflineVerification = mutex.withLock {
        withContext(Dispatchers.IO) {
            releaseVerified()
            if (!installed) throw CaptionException(CaptionError.OFFLINE_UNAVAILABLE)
            val canCacheSessions = checkMemoryAndSessionCachePolicy()
            val start = System.nanoTime()
            val bundle = OfflineBundle.load(directory)
            val runner = NativeOnnx(bundle, cacheSessions = canCacheSessions)
            try {
                var maxError = 0f
                var maxPss = Debug.getPss()
                val timings = ArrayList<Double>()
                for (fixture in bundle.fixtures) {
                    currentCoroutineContext().ensureActive()
                    checkMemoryAndSessionCachePolicy()
                    val began = System.nanoTime()
                    val input = AndroidImagePreprocessor.input(bundle.file(fixture.image).readBytes())
                    compare(input, bundle.floats(fixture.input, Profile.INPUT_SIZE), 1e-6f, 1e-6f)
                    val memory = runner.vision(input)
                    maxError = maxOf(
                        maxError,
                        compare(memory, bundle.floats(fixture.memory, Profile.MEMORY_SIZE), 0.002f, 0.002f)
                    )
                    maxPss = maxOf(maxPss, Debug.getPss())
                    for (language in listOf("en", "vi")) {
                        val caption = runner.caption(memory, language)
                        require(caption == fixture.captions.getValue(language)) { "Caption parity failed: $language" }
                        maxPss = maxOf(maxPss, Debug.getPss())
                    }
                    timings.add((System.nanoTime() - began) / 1e9)
                }
                currentCoroutineContext().ensureActive()
                verified = Pair(bundle, runner)
                OfflineVerification(
                    bundle.fixtures.size,
                    maxError,
                    maxPss,
                    timings.average(),
                    (System.nanoTime() - start) / 1e9,
                    bundle.fingerprint
                )
            } catch (t: Throwable) {
                runner.close()
                throw t
            }
        }
    }

    override suspend fun caption(image: ByteArray, language: CaptionLanguage): CaptionResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val (_, runner) = verified ?: throw CaptionException(CaptionError.OFFLINE_UNAVAILABLE)
            try {
                checkMemoryAndSessionCachePolicy()
                currentCoroutineContext().ensureActive()
                val start = System.nanoTime()
                val memory = runner.vision(AndroidImagePreprocessor.input(image))
                val text = runner.caption(memory, language.code)
                CaptionResult(text, CaptionSource.OFFLINE, (System.nanoTime() - start) / 1e9)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CaptionException) {
                throw e
            } catch (e: Exception) {
                releaseVerified()
                throw CaptionException(CaptionError.OFFLINE_FAILED, e)
            }
        }
    }

    private fun compare(actual: FloatArray, expected: FloatArray, absTol: Float, relTol: Float): Float {
        require(actual.size == expected.size)
        var maximum = 0f
        for (i in actual.indices) {
            val diff = abs(actual[i] - expected[i])
            require(diff.isFinite() && diff <= absTol + relTol * abs(expected[i])) {
                "Tensor parity failed at $i (absolute error $diff)"
            }
            maximum = maxOf(maximum, diff)
        }
        return maximum
    }
}

data class OfflineVerification(
    val images: Int,
    val maxVisionAbsoluteError: Float,
    val maxSampledPssKiB: Long,
    val meanBilingualSeconds: Double,
    val totalSeconds: Double,
    val bundleFingerprint: String
)
