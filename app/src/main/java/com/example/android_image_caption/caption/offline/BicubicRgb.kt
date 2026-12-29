package com.example.android_image_caption.caption.offline

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/** Separable antialiased bicubic resampling with integer RGB rounding. */
internal object BicubicRgb {
    private const val SHIFT = 22
    private const val ONE = 1 shl SHIFT

    private data class Kernel(val first: Int, val weights: IntArray)

    private fun cubic(x: Double): Double {
        val t = abs(x)
        return when {
            t < 1.0 -> ((1.5 * t - 2.5) * t) * t + 1.0
            t < 2.0 -> (((-0.5 * t + 2.5) * t - 4.0) * t + 2.0)
            else -> 0.0
        }
    }

    private fun kernels(src: Int, dest: Int): List<Kernel> {
        val scale = src.toDouble() / dest
        val filterScale = max(1.0, scale)
        val support = 2.0 * filterScale
        return (0 until dest).map { index ->
            val center = (index + 0.5) * scale
            val first = floor(center - support + 0.5).toInt().coerceIn(0, src)
            val limit = floor(center + support + 0.5).toInt().coerceIn(first, src)
            val weights = DoubleArray(limit - first) { j ->
                cubic((first + j + 0.5 - center) / filterScale)
            }
            val total = weights.sum()
            val quantized = IntArray(weights.size) { idx ->
                val w = weights[idx] / total * ONE
                (w + if (w < 0) -0.5 else 0.5).toInt()
            }
            Kernel(first, quantized)
        }
    }

    private fun channel(pixel: Int, shift: Int): Int = (pixel ushr shift) and 255

    fun resize(argb: IntArray, width: Int, height: Int, size: Int): IntArray {
        require(width > 0 && height > 0 && size > 0 && width.toLong() * height == argb.size.toLong())
        if (width == size && height == size) return argb.copyOf()

        val xKernels = kernels(width, size)
        val yKernels = kernels(height, size)
        val horizontal = IntArray(size * height)

        for (y in 0 until height) {
            for (x in 0 until size) {
                val kernel = xKernels[x]
                var r = ONE / 2
                var g = ONE / 2
                var b = ONE / 2
                for (j in kernel.weights.indices) {
                    val pixel = argb[y * width + kernel.first + j]
                    val weight = kernel.weights[j]
                    r += channel(pixel, 16) * weight
                    g += channel(pixel, 8) * weight
                    b += channel(pixel, 0) * weight
                }
                horizontal[y * size + x] = pack(r, g, b)
            }
        }

        return IntArray(size * size) { index ->
            val y = index / size
            val x = index % size
            val kernel = yKernels[y]
            var r = ONE / 2
            var g = ONE / 2
            var b = ONE / 2
            for (j in kernel.weights.indices) {
                val pixel = horizontal[(kernel.first + j) * size + x]
                val weight = kernel.weights[j]
                r += channel(pixel, 16) * weight
                g += channel(pixel, 8) * weight
                b += channel(pixel, 0) * weight
            }
            pack(r, g, b)
        }
    }

    private fun pack(r: Int, g: Int, b: Int): Int =
        (255 shl 24) or
            ((r shr SHIFT).coerceIn(0, 255) shl 16) or
            ((g shr SHIFT).coerceIn(0, 255) shl 8) or
            (b shr SHIFT).coerceIn(0, 255)

    fun normalize(pixels: IntArray): FloatArray {
        val n = pixels.size
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        return FloatArray(3 * n) { i ->
            val channelIdx = i / n
            val value = (pixels[i % n] ushr (16 - channelIdx * 8)) and 255
            (value / 255f - mean[channelIdx]) / std[channelIdx]
        }
    }
}
