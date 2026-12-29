package com.example.android_image_caption.caption.offline

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

internal data class DecoderStep(val logits: FloatArray, val k: FloatArray, val v: FloatArray)

/** Mirrors the fixed-cache PyTorch host beam search, including mask and EOS ordering. */
internal object BeamDecoder {
    private const val NEG = Float.NEGATIVE_INFINITY

    private data class Candidate(
        val parent: Int,
        val token: Int,
        val score: Float,
        val rank: Float
    )

    suspend fun decode(
        language: String,
        allowed: BooleanArray,
        step: suspend (IntArray, Int, FloatArray, FloatArray) -> DecoderStep
    ): IntArray {
        val beam = Profile.BEAM
        val vocab = Profile.VOCAB
        require(allowed.size == vocab && allowed[3] && language in setOf("en", "vi"))

        var seq = Array(beam) { intArrayOf(2, if (language == "en") 4 else 5) }
        var scores = FloatArray(beam) { if (it == 0) 0f else NEG }
        var lengths = IntArray(beam)
        var done = BooleanArray(beam)
        var cache = step(
            IntArray(beam) { 2 },
            0,
            FloatArray(Profile.SELF_SIZE),
            FloatArray(Profile.SELF_SIZE)
        )

        for (t in 0 until Profile.LENGTH - 2) {
            cache = step(IntArray(beam) { seq[it].last() }, t + 1, cache.k, cache.v)
            require(cache.logits.size == beam * vocab)
            val newLengths = IntArray(beam) { lengths[it] + if (done[it]) 0 else 1 }
            val winners = ArrayList<Candidate>(beam)

            for (parent in 0 until beam) {
                val logProbs = if (done[parent]) FloatArray(0) else logSoftmax(cache.logits, parent, allowed)
                val lengthPenalty = penalty(newLengths[parent])
                for (token in 0 until vocab) {
                    val lp = when {
                        done[parent] -> if (token == 3) 0f else NEG
                        !allowed[token] || (token < 6 && token != 3) -> NEG
                        t == Profile.LENGTH - 3 && token != 3 -> NEG
                        else -> logProbs[token]
                    }
                    val score = scores[parent] + lp
                    if (!score.isFinite()) continue
                    val rank = score / lengthPenalty
                    val candidate = Candidate(parent, token, score, rank)
                    val position = winners.indexOfFirst {
                        rank > it.rank || (rank == it.rank && parent * vocab + token < it.parent * vocab + it.token)
                    }.let { if (it < 0) winners.size else it }
                    if (position < beam) {
                        winners.add(position, candidate)
                        if (winners.size > beam) {
                            winners.removeAt(beam)
                        }
                    }
                }
            }
            require(winners.size == beam) { "Insufficient valid beam candidates" }
            val parents = IntArray(beam) { winners[it].parent }
            val next = IntArray(beam) { winners[it].token }
            seq = Array(beam) { seq[parents[it]] + next[it] }
            scores = FloatArray(beam) { winners[it].score }
            lengths = IntArray(beam) { newLengths[parents[it]] }
            done = BooleanArray(beam) { done[parents[it]] || next[it] == 3 }
            if (done.all { it }) break
            cache = DecoderStep(FloatArray(0), reorder(cache.k, parents), reorder(cache.v, parents))
        }
        val best = scores.indices.maxByOrNull { scores[it] / penalty(lengths[it]) } ?: error("No beam")
        return seq[best]
    }

    internal fun logSoftmax(logits: FloatArray, parent: Int, allowed: BooleanArray): FloatArray {
        val offset = parent * Profile.VOCAB
        var maximum = NEG
        for (i in allowed.indices) {
            if (allowed[i]) {
                val value = logits[offset + i]
                require(!value.isNaN() && value != Float.POSITIVE_INFINITY)
                if (value > maximum) maximum = value
            }
        }
        require(maximum.isFinite())

        var sum = 0.0
        for (i in allowed.indices) {
            if (allowed[i]) {
                sum += exp((logits[offset + i] - maximum).toDouble())
            }
        }
        val normalizer = ln(sum).toFloat()
        return FloatArray(allowed.size) { idx ->
            if (allowed[idx]) logits[offset + idx] - maximum - normalizer else NEG
        }
    }

    private fun penalty(length: Int): Float =
        ((5f + length.coerceAtLeast(1)) / 6f).pow(Profile.ALPHA)

    internal fun reorder(cache: FloatArray, parents: IntArray): FloatArray {
        require(cache.size == Profile.SELF_SIZE && parents.size == Profile.BEAM)
        val stride = Profile.HEADS * Profile.LENGTH * Profile.HEAD_DIM
        val output = FloatArray(cache.size)
        for (layer in 0 until Profile.LAYERS) {
            for (beam in parents.indices) {
                require(parents[beam] in 0 until Profile.BEAM)
                val source = (layer * Profile.BEAM + parents[beam]) * stride
                val target = (layer * Profile.BEAM + beam) * stride
                cache.copyInto(output, target, source, source + stride)
            }
        }
        return output
    }
}
