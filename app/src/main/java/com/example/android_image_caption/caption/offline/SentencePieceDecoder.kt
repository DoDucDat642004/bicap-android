package com.example.android_image_caption.caption.offline

import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Decode-only adapter for the verified SentencePiece profile, not a generic tokenizer. */
internal class SentencePieceDecoder private constructor(
    private val pieces: List<String>,
    private val types: IntArray,
    private val unknownSurface: String
) {
    fun decodeCaption(tokens: IntArray): String {
        require(tokens.size >= 2 && tokens[0] == 2 && tokens[1] in 4..5)
        return decode(tokens.drop(2).takeWhile { it != 3 }.toIntArray())
    }

    fun decode(ids: IntArray): String {
        val output = StringBuilder()
        val bytes = ByteArrayOutputStream()
        fun flushBytes() {
            if (bytes.size() == 0) return
            appendUtf8(output, bytes.toByteArray())
            bytes.reset()
        }
        for (id in ids) {
            require(id in pieces.indices)
            if (types[id] == 6) {
                bytes.write(pieces[id].substring(3, 5).toInt(16))
                continue
            }
            flushBytes()
            when (types[id]) {
                1, 4 -> output.append(pieces[id].replace('▁', ' '))
                2 -> output.append(unknownSurface)
                3 -> Unit
                else -> error("Unsupported SentencePiece type")
            }
        }
        flushBytes()
        return output.toString().trim()
    }

    companion object {
        fun fromJson(data: JSONObject): SentencePieceDecoder {
            require(data.getInt("version") == 1)
            val special = data.getJSONArray("special_ids")
            require(special.length() == 6 && (0..5).all { special.getInt(it) == it })
            val vocab = data.getJSONArray("pieces")
            require(vocab.length() == Profile.VOCAB)
            val pieces = (0 until vocab.length()).map { vocab.getJSONObject(it).getString("piece") }
            val types = IntArray(vocab.length()) { vocab.getJSONObject(it).getInt("type") }
            require(types.all { it in setOf(1, 2, 3, 4, 6) })
            require(pieces.take(6) == listOf("<pad>", "<unk>", "<bos>", "<eos>", "<en>", "<vi>"))
            require(types.take(6) == listOf(3, 2, 3, 3, 4, 4))
            val bytePieces = pieces.indices.filter { types[it] == 6 }.map { pieces[it] }.toSet()
            require(bytePieces == (0..255).map { "<0x%02X>".format(it) }.toSet())
            val decoder = SentencePieceDecoder(pieces, types, data.getString("unk_surface"))
            val tests = data.getJSONArray("decode_cases")
            require(tests.length() >= 10)
            for (index in 0 until tests.length()) {
                val row = tests.getJSONObject(index)
                val ids = row.getJSONArray("ids")
                val input = IntArray(ids.length()) { ids.getInt(it) }
                require(decoder.decode(input) == row.getString("text")) {
                    "SentencePiece decode fixture mismatch at case $index"
                }
            }
            return decoder
        }

        /** Invalid fallback bytes are replaced individually, matching SentencePiece. */
        internal fun appendUtf8(out: StringBuilder, bytes: ByteArray) {
            var i = 0
            while (i < bytes.size) {
                val b = bytes[i].toInt() and 255
                val length = when (b) {
                    in 0..127 -> 1
                    in 194..223 -> 2
                    in 224..239 -> 3
                    in 240..244 -> 4
                    else -> 0
                }
                if (length == 0 || i + length > bytes.size) {
                    out.append('\uFFFD')
                    i++
                    continue
                }
                var cp = if (length == 1) b else b and (0x7F shr length)
                var valid = true
                for (j in 1 until length) {
                    val next = bytes[i + j].toInt() and 255
                    if (next !in 128..191) {
                        valid = false
                        break
                    }
                    cp = (cp shl 6) or (next and 63)
                }
                val minimum = when (length) {
                    2 -> 128
                    3 -> 2048
                    4 -> 65536
                    else -> 0
                }
                if (!valid || cp < minimum || cp in 0xD800..0xDFFF || cp > 0x10FFFF) {
                    out.append('\uFFFD')
                    i++
                    continue
                }
                out.appendCodePoint(cp)
                i += length
            }
        }
    }
}
