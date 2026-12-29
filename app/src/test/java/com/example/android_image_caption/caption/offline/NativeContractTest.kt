package com.example.android_image_caption.caption.offline

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class NativeContractTest {
    @Test fun fixtureTokenizerAndRaster() {
        val path = System.getenv("BICAP_TEST_BUNDLE")
        assumeTrue("Set BICAP_TEST_BUNDLE for the real model smoke fixture", !path.isNullOrBlank())
        val bundle = OfflineBundle.load(File(path!!))
        for (fixture in bundle.fixtures) {
            // Android's compile bootclasspath omits java.desktop, but JVM tests run on JDK 17.
            val imageIo = Class.forName("javax.imageio.ImageIO")
            val img = imageIo.getMethod("read", File::class.java).invoke(null, bundle.file(fixture.image))
            val type = Class.forName("java.awt.image.BufferedImage")
            val width = type.getMethod("getWidth").invoke(img) as Int
            val height = type.getMethod("getHeight").invoke(img) as Int
            val integer = Int::class.javaPrimitiveType!!
            val rgb = type.getMethod("getRGB", integer, integer, integer, integer,
                IntArray::class.java, integer, integer).invoke(img, 0, 0, width, height, null, 0, width) as IntArray
            val input = BicubicRgb.normalize(BicubicRgb.resize(rgb, width, height, Profile.IMAGE))
            val expected = bundle.floats(fixture.input, Profile.INPUT_SIZE)
            var maximum = 0f
            for (i in input.indices) {
                val diff = abs(input[i] - expected[i])
                maximum = maxOf(maximum, diff)
                assertTrue("pixel tensor mismatch at $i: $diff", diff <= 1e-6f + 1e-6f * abs(expected[i]))
            }
            println("Real raster max absolute error: $maximum; verified tokenizer and SHA-256 manifest")
        }
    }

    @Test fun cacheReordersBeamAxis() {
        val stride = Profile.HEADS * Profile.LENGTH * Profile.HEAD_DIM
        val cache = FloatArray(Profile.SELF_SIZE) { (it / stride).toFloat() }
        val parents = intArrayOf(2, 0, 2)
        val next = BeamDecoder.reorder(cache, parents)
        for (layer in 0 until Profile.LAYERS) for (beam in parents.indices) {
            assertEquals((layer * Profile.BEAM + parents[beam]).toFloat(),
                next[(layer * Profile.BEAM + beam) * stride], 0f)
        }
    }

    @Test fun beamHonorsLanguageAndEos() = runBlocking {
        val allowed = BooleanArray(Profile.VOCAB) { it in listOf(3, 7, 8, 9) }
        val seq = BeamDecoder.decode("vi", allowed) { tokens, pos, k, v ->
            if (pos == 0) assertArrayEquals(intArrayOf(2, 2, 2), tokens)
            if (pos == 1) assertArrayEquals(intArrayOf(5, 5, 5), tokens)
            val logits = FloatArray(Profile.BEAM * Profile.VOCAB) { -20f }
            for (beam in 0 until Profile.BEAM) {
                logits[beam * Profile.VOCAB + (if (pos <= 1) 7 else 3)] = 12f
                logits[beam * Profile.VOCAB + 8] = 1f
                logits[beam * Profile.VOCAB + 9] = 0f
                logits[beam * Profile.VOCAB + 4] = 90f
            }
            DecoderStep(logits, k, v)
        }
        // A completed beam retains EOS while the other beams finish, as in PyTorch.
        assertArrayEquals(intArrayOf(2, 5, 7, 3, 3), seq)
    }

    @Test fun nativeGraphsOnDesktopJvm() = runBlocking {
        assumeTrue("Enable BICAP_TEST_NATIVE_HOST=1 for desktop ORT graph execution",
            System.getenv("BICAP_TEST_NATIVE_HOST") == "1")
        val root = requireNotNull(System.getenv("BICAP_TEST_BUNDLE"))
        val bundle = OfflineBundle.load(File(root))
        val runner = NativeOnnx(bundle)
        for (fixture in bundle.fixtures) {
            val start = System.nanoTime()
            val memory = runner.vision(bundle.floats(fixture.input, Profile.INPUT_SIZE))
            val expected = bundle.floats(fixture.memory, Profile.MEMORY_SIZE)
            var maximum = 0f
            for (i in memory.indices) {
                val diff = abs(memory[i] - expected[i])
                maximum = maxOf(maximum, diff)
                assertTrue("vision mismatch at $i: $diff", diff.isFinite() && diff <= 0.002f + 0.002f * abs(expected[i]))
            }
            for (language in listOf("en", "vi")) {
                val actual = runner.caption(memory, language)
                println("$language: $actual")
                assertEquals(fixture.captions.getValue(language), actual)
            }
            println("Desktop ORT native vision max absolute error $maximum; bilingual elapsed ${(System.nanoTime()-start)/1e9}s")
        }
    }
}
