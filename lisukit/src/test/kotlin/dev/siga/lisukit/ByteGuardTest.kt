package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The rule that stops the model building a character that is not Lisu: ByT5's vocabulary is the
 * 256 bytes at token ids 3...258, a Fraser Lisu letter is 0xEA then 0x93 or 0x94 then one completion
 * byte, and the invented Korean syllables of 24 November were 0xEA followed by 0xB2 or 0xB9.
 */
class ByteGuardTest {

    private companion object {
        const val ea = 0xEA + 3 // 237
        const val lisuSecond = 0x93 + 3
        const val hangulSecond = 0xB2 + 3
    }

    @Test
    fun afterTheLisuLeadByteOnlyLisuContinuationsAreAllowed() {
        val banned = TextRules.bannedBytes(listOf(0, ea))
        assertTrue(banned.contains(hangulSecond), "0xB2 after 0xEA is what built 겲")
        assertFalse(banned.contains(lisuSecond), "0x93 after 0xEA is a real Lisu letter")
    }

    @Test
    fun aCompleteLisuLetterLeavesNothingPending() {
        val history = listOf(ea, lisuSecond, 0xB2 + 3) // ê 0x93 0xB2 = ꓲ
        assertEquals(emptyList<Int>(), TextRules.pendingBytes(history))
        assertTrue(TextRules.pendingBytes(listOf(ea)) == listOf(0xEA))
    }

    @Test
    fun latinLettersAreNeverAllowedInAnAnswer() {
        val banned = TextRules.bannedBytes(emptyList())
        for (code in listOf(0x42, 0x53, 0x47, 0x61, 0x7A)) { // B S G a z
            assertTrue(banned.contains(code + 3), "U+00${code.toString(16)} must be banned")
        }
        assertFalse(banned.contains(0x3F + 3), "the question mark stays allowed")
        assertFalse(banned.contains(0xEA + 3), "the Lisu lead byte stays allowed")
        assertFalse(banned.contains(0x20 + 3), "the space stays allowed")
    }

    @Test
    fun theModifierMarkHasItsTwoContinuationsOnly() {
        val banned = TextRules.bannedBytes(listOf(0xCB + 3))
        assertFalse(banned.contains(0x8D + 3), "ˍ is 0xCB 0x8D")
        assertTrue(banned.contains(0x80 + 3), "0xCB 0x80 is not Lisu")
    }
}
