package com.example.android_image_caption.caption.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * Executes ONNX graphs with configurable session caching:
 * - On constrained devices (`cacheSessions = false`), opens one graph at a time to bound peak PSS.
 * - On ample-RAM devices (`cacheSessions = true`), caches compiled sessions across captures to avoid 928 MB reloads.
 */
internal class NativeOnnx(
    private val bundle: OfflineBundle,
    private val threads: Int = 2,
    private val cacheSessions: Boolean = false
) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val cachedSessions = HashMap<String, OrtSession>()

    private fun createSession(name: String): OrtSession =
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
            env.createSession(bundle.file("$name.onnx").absolutePath, options)
        }

    private inline fun <T> withSession(name: String, action: (OrtSession) -> T): T {
        if (cacheSessions) {
            // Validate file integrity metadata before reusing cached session.
            bundle.file("$name.onnx")
            val session = cachedSessions.getOrPut(name) { createSession(name) }
            return action(session)
        }
        return createSession(name).use(action)
    }

    override fun close() {
        val sessions = cachedSessions.values.toList()
        cachedSessions.clear()
        sessions.forEach { runCatching { it.close() } }
    }

    private fun floats(values: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)

    private fun ints(values: IntArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, IntBuffer.wrap(values), shape)

    private fun extractOutput(result: OrtSession.Result, name: String, count: Int): FloatArray {
        val tensor = result.get(name).orElseThrow { IllegalStateException("Missing output: $name") } as OnnxTensor
        val buffer = tensor.floatBuffer
        require(buffer.remaining() == count) { "Unexpected tensor size: $name" }
        return FloatArray(count).also { buffer.get(it) }
    }

    private fun runDecoderStep(
        model: OrtSession,
        crossK: OnnxTensor,
        crossV: OnnxTensor,
        tokens: IntArray,
        position: Int,
        selfK: FloatArray,
        selfV: FloatArray
    ): DecoderStep {
        val tokenTensor = ints(tokens, longArrayOf(Profile.BEAM.toLong()))
        val posTensor = ints(intArrayOf(position), longArrayOf(1))
        val selfKTensor = floats(selfK, Profile.selfShape)
        val selfVTensor = floats(selfV, Profile.selfShape)
        try {
            val inputs = mapOf(
                "token" to tokenTensor,
                "position" to posTensor,
                "self_k" to selfKTensor,
                "self_v" to selfVTensor,
                "cross_k" to crossK,
                "cross_v" to crossV
            )
            model.run(inputs).use { out ->
                return DecoderStep(
                    extractOutput(out, "logits", Profile.BEAM * Profile.VOCAB),
                    extractOutput(out, "next_k", Profile.SELF_SIZE),
                    extractOutput(out, "next_v", Profile.SELF_SIZE)
                )
            }
        } finally {
            selfVTensor.close()
            selfKTensor.close()
            posTensor.close()
            tokenTensor.close()
        }
    }

    fun vision(input: FloatArray): FloatArray {
        require(input.size == Profile.INPUT_SIZE)
        return withSession("vision") { model ->
            floats(input, Profile.imageShape).use { image ->
                model.run(mapOf("images" to image)).use { out ->
                    extractOutput(out, "memory", Profile.MEMORY_SIZE)
                }
            }
        }
    }

    suspend fun caption(memory: FloatArray, language: String): String {
        require(memory.size == Profile.MEMORY_SIZE && language in setOf("en", "vi"))
        val crossSize = Profile.LAYERS * Profile.HEADS * Profile.MEMORY * Profile.HEAD_DIM
        val (crossK, crossV) = withSession("${language}_prefill") { model ->
            floats(memory, Profile.memoryShape).use { tensor ->
                model.run(mapOf("memory" to tensor)).use { out ->
                    Pair(
                        extractOutput(out, "cross_k", crossSize),
                        extractOutput(out, "cross_v", crossSize)
                    )
                }
            }
        }
        currentCoroutineContext().ensureActive()

        val seq = withSession("${language}_step") { model ->
            val ckTensor = floats(crossK, Profile.crossShape)
            val cvTensor = floats(crossV, Profile.crossShape)
            try {
                BeamDecoder.decode(language, bundle.allowed.getValue(language)) { tokens, position, k, v ->
                    currentCoroutineContext().ensureActive()
                    runDecoderStep(model, ckTensor, cvTensor, tokens, position, k, v)
                }
            } finally {
                cvTensor.close()
                ckTensor.close()
            }
        }
        return bundle.tokenizer.decodeCaption(seq).also {
            require(it.isNotBlank()) { "Empty caption" }
        }
    }
}
