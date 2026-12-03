package dev.siga.lisukit

import java.io.ByteArrayOutputStream

// ByT5 tokenizer, ported from ios/LisuKit/Sources/LisuKit/ByT5Tokenizer.swift.
//
// ByT5 has no vocabulary file -- that is why checkpoints_gold_r5b/best contains
// tokenizer_config.json and no tokenizer.json or spiece.model. The whole
// tokenizer is an algorithm, taken from transformers/models/byt5/tokenization_byt5.py:
//
//   _tokenize:               [chr(i) for i in text.encode("utf-8")]
//   _convert_token_to_id:    ord(token) + offset          (offset = 3)
//   _convert_id_to_token:    chr(index - offset)
//   convert_tokens_to_string: bytes([ord(token)]) joined, then .decode("utf-8", errors="ignore")
//
// Net effect: an input character becomes its UTF-8 bytes at ids 3...258, and a
// byte token decodes back to the byte id - 3. Nothing else in the vocabulary is
// reachable from ordinary text:
//
//   0 <pad>   1 </s>   2 <unk>      the three forced special tokens
//   3...258   the 256 UTF-8 bytes
//   259...383 <extra_id_0..124>, special, never produced by this model
//
// Two behaviours that were checked against transformers 4.57.6 and 5.24.0
// rather than assumed, because both are easy to get wrong:
//
//   * no normalization. "café" as U+00E9 and "café" as e + U+0301 tokenize
//     differently, so the Kotlin side must not normalize either. Kotlin's String
//     is UTF-16 units and `String.normalizeNFC` exists on the JVM; neither is
//     called here, because the model was trained on raw UTF-8 bytes.
//   * decoding drops, not replaces. ids [226, 156] are bytes 0xDF 0x99, which is
//     a legal two-byte sequence (U+07D9); ids [226, 157] are 0xE1 0x9C, an
//     incomplete one, and Python drops both bytes. Kotlin's String(bytes, UTF_8)
//     would insert U+FFFD instead, so the byte scanner below is written out.
//
// Tests/LisuKitTests reads the text cases and id cases produced by the Python tokenizer, including
// every single byte id on its own. The Kotlin tests read the same files from
// ios/LisuKit/Tests/LisuKitTests/Fixtures, so a change in the Python pipeline fails on both sides.

/**
 * The ByT5 byte tokenizer: no vocabulary, just UTF-8 with an id offset.
 *
 * Nothing here counts characters, so the grapheme rules in [Graphemes] do not apply: this tokenizer
 * works on bytes, which is exactly what the model was trained on.
 */
class ByT5Tokenizer {

    companion object {
        /** Special tokens, fixed by the checkpoint (tokenizer_config.json). */
        const val PAD_ID: Int = 0
        const val EOS_ID: Int = 1
        const val UNK_ID: Int = 2

        /** Byte tokens live at 3...258. */
        const val BYTE_OFFSET: Int = 3

        /** 256 bytes + 3 specials + 125 extra ids = the model's vocab_size. */
        const val VOCAB_SIZE: Int = 384

        /** Byte tokens only; everything else in the vocabulary is special. */
        fun byteOf(id: Int): Int? {
            if (id < BYTE_OFFSET || id >= BYTE_OFFSET + 256) return null
            return id - BYTE_OFFSET
        }

        fun nameOf(id: Int): String? = when (id) {
            PAD_ID -> "<pad>"
            EOS_ID -> "</s>"
            UNK_ID -> "<unk>"
            else ->
                // 259...383 are the extra ids, special and never produced by this model, but
                // `skip_special_tokens == false` prints them verbatim like Python does.
                if (id >= 259 && id < 259 + 125) "<extra_id_${id - 259}>" else null
        }

        /**
         * UTF-8 decoding with Python's `errors="ignore"`: an invalid or truncated sequence is
         * dropped and scanning resumes at the byte that broke it.
         */
        fun decodeUtf8IgnoringInvalid(bytes: ByteArray): String {
            val scalars = ArrayList<Int>(bytes.size)
            var i = 0
            while (i < bytes.size) {
                val lead = bytes[i].toInt() and 0xFF
                if (lead and 0x80 == 0) {
                    scalars.add(lead)
                    i += 1
                    continue
                }
                // (continuations, first continuation range, mask of value bits in the lead byte).
                // Ranges are what make overlong forms (C0, C1), surrogate halves (ED A0..BF) and
                // past-U+10FFFF (F0 80..8F, F5..FF) invalid, which is what Python's decoder does
                // and what "ignore" then drops.
                val conts: Int
                val low: Int
                val high: Int
                val mask: Int
                when (lead) {
                    in 0xC2..0xDF -> { conts = 1; low = 0x80; high = 0xBF; mask = 0x1F }
                    0xE0 -> { conts = 2; low = 0xA0; high = 0xBF; mask = 0x0F }
                    in 0xE1..0xEC -> { conts = 2; low = 0x80; high = 0xBF; mask = 0x0F }
                    0xED -> { conts = 2; low = 0x80; high = 0x9F; mask = 0x0F }
                    in 0xEE..0xEF -> { conts = 2; low = 0x80; high = 0xBF; mask = 0x0F }
                    0xF0 -> { conts = 3; low = 0x90; high = 0xBF; mask = 0x07 }
                    in 0xF1..0xF3 -> { conts = 3; low = 0x80; high = 0xBF; mask = 0x07 }
                    0xF4 -> { conts = 3; low = 0x80; high = 0x8F; mask = 0x07 }
                    // 0x80...0xBF, 0xC0, 0xC1, 0xF5...0xFF: a lead byte that cannot start anything.
                    else -> { i += 1; continue }
                }
                var value = lead and mask
                var j = i + 1
                var ok = true
                for (step in 0 until conts) {
                    val lo = if (step == 0) low else 0x80
                    val hi = if (step == 0) high else 0xBF
                    if (j >= bytes.size) { ok = false; break }
                    val byte = bytes[j].toInt() and 0xFF
                    if (byte < lo || byte > hi) { ok = false; break }
                    value = (value shl 6) or (byte and 0x3F)
                    j += 1
                }
                // a rejected sequence is dropped up to the byte that broke it
                if (!ok || value > 0x10FFFF) { i = j; continue }
                scalars.add(value)
                i = j
            }
            return buildString(scalars.size) {
                for (value in scalars) appendCodePoint(value)
            }
        }
    }

    /** Text -> ids, with the trailing `</s>` that `add_special_tokens=True` adds. */
    fun encode(text: String): IntArray {
        val utf8 = text.toByteArray(Charsets.UTF_8)
        val ids = IntArray(utf8.size + 1)
        for (i in utf8.indices) ids[i] = (utf8[i].toInt() and 0xFF) + BYTE_OFFSET
        ids[utf8.size] = EOS_ID
        return ids
    }

    fun decode(ids: IntArray, skipSpecialTokens: Boolean = true): String {
        // A growing buffer, not ids.size slots: with skipSpecialTokens == false a special name such
        // as "<extra_id_124>" is 15 bytes for one id, and truncating it would not be Python's answer.
        val bytes = ByteArrayOutputStream(ids.size)
        for (id in ids) {
            val byte = byteOf(id)
            if (byte != null) {
                bytes.write(byte)
            } else if (!skipSpecialTokens) {
                val special = nameOf(id)
                if (special != null) bytes.write(special.toByteArray(Charsets.UTF_8))
            }
        }
        return decodeUtf8IgnoringInvalid(bytes.toByteArray())
    }
}
