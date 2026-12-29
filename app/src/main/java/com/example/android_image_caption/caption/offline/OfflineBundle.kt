package com.example.android_image_caption.caption.offline

import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal object Profile {
    const val IMAGE = 384
    const val MEMORY = 344
    const val WIDTH = 512
    const val LAYERS = 4
    const val HEADS = 8
    const val HEAD_DIM = 64
    const val BEAM = 3
    const val LENGTH = 48
    const val VOCAB = 8000
    const val ALPHA = 0.7f
    const val ORT = "1.32.0"
    const val INPUT_SIZE = 3 * IMAGE * IMAGE
    const val MEMORY_SIZE = MEMORY * WIDTH
    const val SELF_SIZE = LAYERS * BEAM * HEADS * LENGTH * HEAD_DIM
    val imageShape = longArrayOf(1, 3, IMAGE.toLong(), IMAGE.toLong())
    val memoryShape = longArrayOf(1, MEMORY.toLong(), WIDTH.toLong())
    val crossShape = longArrayOf(LAYERS.toLong(), 1, HEADS.toLong(), MEMORY.toLong(), HEAD_DIM.toLong())
    val selfShape = longArrayOf(LAYERS.toLong(), BEAM.toLong(), HEADS.toLong(), LENGTH.toLong(), HEAD_DIM.toLong())
}

internal fun checksum(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

internal data class Fixture(val image: String, val input: String, val memory: String, val captions: Map<String, String>)

internal class OfflineBundle private constructor(
    val root: File,
    val fingerprint: String,
    val allowed: Map<String, BooleanArray>,
    val tokenizer: SentencePieceDecoder,
    val fixtures: List<Fixture>,
    private val fileStats: Map<String, Pair<Long, Long>>
) {
    fun file(name: String): File = safeFile(root, name).also { f ->
        require(fileStats[name] == Pair(f.length(), f.lastModified())) { "Bundle changed; verify again" }
    }

    fun floats(name: String, count: Int): FloatArray {
        val f = file(name)
        require(f.length() == count.toLong() * 4) { "Invalid fixture tensor size" }
        return FloatArray(count).also {
            ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it)
        }
    }

    companion object {
        private fun safeFile(root: File, name: String): File {
            require(name.isNotBlank() && !File(name).isAbsolute && !name.contains('\\'))
            val resolved = File(root, name).canonicalFile
            require(resolved.path.startsWith(root.canonicalPath + File.separator) && resolved.isFile) {
                "Missing or invalid bundle path: $name"
            }
            return resolved
        }

        fun load(directory: File): OfflineBundle {
            val root = directory.canonicalFile
            require(root.isDirectory) { "Offline package not installed" }
            val manifest = safeFile(root, "sha256.json")
            require(manifest.length() < 1024 * 1024)
            val hashes = JSONObject(manifest.readText())
            val names = hashes.keys().asSequence().toSet()
            val required = setOf("graph_config.json", "tokenizer.model", "tokenizer.vocab",
                "tokenizer_contract.json", "android_contract.json", "vision.onnx",
                "en_prefill.onnx", "en_step.onnx", "vi_prefill.onnx", "vi_step.onnx")
            require(names.containsAll(required)) { "Incomplete offline bundle" }
            for (name in names) {
                val expected = hashes.getString(name)
                require(expected.matches(Regex("[0-9a-f]{64}")) && checksum(safeFile(root, name)) == expected) {
                    "Bundle integrity failure: $name"
                }
            }

            val graph = JSONObject(safeFile(root, "graph_config.json").readText())
            val contract = JSONObject(safeFile(root, "android_contract.json").readText())
            require(graph.getString("backend") == "onnx" && graph.getString("precision") == "fp32")
            require(graph.getString("ort_graph_optimization") == "extended")
            require(contract.getInt("version") == 1 && contract.getString("ort_version") == Profile.ORT)
            require(contract.getString("optimization") == "extended")
            require(contract.getString("raster_profile") == "pillow_rgb_bicubic_antialias")
            require(contract.getString("source_sha256") == graph.getString("source_sha256"))
            require(graph.getString("cache_layout") == "layers,beam,heads,time,head_dim")
            require(graph.getInt("cross_cache_batch") == 1)
            val c = graph.getJSONObject("config")
            val dimensions = mapOf("image_size" to Profile.IMAGE, "d_model" to Profile.WIDTH,
                "layers" to Profile.LAYERS, "heads" to Profile.HEADS,
                "beam" to Profile.BEAM, "max_len" to Profile.LENGTH, "vocab_size" to Profile.VOCAB)
            dimensions.forEach { (name, size) -> require(c.getInt(name) == size) { "Unsupported $name" } }
            require(c.getDouble("length_penalty") == 0.7)
            val graphs = graph.getJSONObject("graphs")
            require(graphs.keys().asSequence().toSet() == setOf("vision","en_prefill","en_step","vi_prefill","vi_step"))
            val tokenizerJson = JSONObject(safeFile(root, "tokenizer_contract.json").readText())
            require(tokenizerJson.getString("tokenizer_sha256") == hashes.getString("tokenizer.model"))
            require(graph.getString("tokenizer_hash") == hashes.getString("tokenizer.model"))
            val tokenizer = SentencePieceDecoder.fromJson(tokenizerJson)
            val mask = graph.getJSONObject("allowed")
            val allowed = listOf("en", "vi").associateWith { language ->
                val a = mask.getJSONArray(language)
                require(a.length() == Profile.VOCAB)
                BooleanArray(a.length()) { a.getBoolean(it) }.also { require(it[3] && it.count { v -> v } > 6) }
            }
            val rows = contract.getJSONArray("fixtures")
            require(rows.length() in 1..8)
            val fixtures = (0 until rows.length()).map { index ->
                val item = rows.getJSONObject(index)
                val image = item.getString("image")
                val input = item.getString("input")
                val memory = item.getString("memory")
                require(setOf(image, input, memory).all { it in names })
                val captions = item.getJSONObject("captions")
                Fixture(image, input, memory, listOf("en", "vi").associateWith {
                    captions.getString(it).also { text -> require(text.isNotBlank()) }
                })
            }
            root.walkTopDown().forEach { entry ->
                if (entry.isFile) {
                    val rel = entry.canonicalFile.relativeTo(root).invariantSeparatorsPath
                    require(rel == "sha256.json" || rel in names) { "Unlisted file in offline bundle: $rel" }
                }
            }
            val stats = names.associateWith { name -> safeFile(root, name).let { Pair(it.length(), it.lastModified()) } }
            return OfflineBundle(root, checksum(manifest), allowed, tokenizer, fixtures, stats)
        }
    }
}
