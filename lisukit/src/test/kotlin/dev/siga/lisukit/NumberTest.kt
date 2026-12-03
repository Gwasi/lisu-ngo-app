package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

// The number rule, tested on the words rather than trusted to a model.
class NumberTest {

    @Test
    fun aNumberWrittenInWordsBecomesDigits() {
        val outcome = Numbers.inWords("one hundred thirty")
        assertEquals("130", outcome.text)
        assertEquals(listOf("one hundred thirty → 130"), outcome.converted)
    }

    @Test
    fun numberWordsInASentenceBecomeDigitsAndTheSentenceSurvives() {
        val outcome = Numbers.inWords("He lived one hundred and thirty years.")
        assertEquals("He lived 130 years.", outcome.text)
        val paid = Numbers.inWords("She paid five hundred for the rice.")
        assertEquals("She paid 500 for the rice.", paid.text)
        val many = Numbers.inWords("two thousand three hundred people came")
        assertEquals("2300 people came", many.text)
        val hyphen = Numbers.inWords("The twenty-one men left early.")
        assertEquals("The 21 men left early.", hyphen.text)
    }

    /**
     * "one" on its own is usually not a number: "the one who told you". Changing it would change
     * the sentence, so it stays a word.
     */
    @Test
    fun aWordThatIsUsuallyNotANumberIsLeftAlone() {
        assertEquals(
            "the one who told you came later",
            Numbers.inWords("the one who told you came later").text,
        )
        assertEquals("one of them stayed", Numbers.inWords("one of them stayed").text)
        assertEquals("a hundred of them came", Numbers.inWords("a hundred of them came").text)
    }

    /** Digits that are already digits are left exactly as they are, including a chapter and verse. */
    @Test
    fun digitsAreUntouched() {
        assertEquals(
            "John 3:16 says that God loved the world.",
            Numbers.inWords("John 3:16 says that God loved the world.").text,
        )
        assertEquals(
            "Genesis 1:1 is the first verse.",
            Numbers.inWords("Genesis 1:1 is the first verse.").text,
        )
    }

    @Test
    fun aCardinalNumberOnItsOwnIsStillANumber() {
        assertEquals(
            "There were 30 in the room.",
            Numbers.inWords("There were thirty in the room.").text,
        )
        assertEquals("3 came back.", Numbers.inWords("Three came back.").text)
    }

    @Test
    fun theWordsThatAreConvertedAreReported() {
        val outcome = Numbers.inWords("one hundred thirty tools and seven boats")
        assertEquals(listOf("one hundred thirty → 130", "seven → 7"), outcome.converted)
    }

    @Test
    fun nothingButNumberWordsStillSumsCorrectly() {
        assertEquals(130, Numbers.sum(listOf("one", "hundred", "thirty")))
        assertEquals(2300, Numbers.sum(listOf("two", "thousand", "three", "hundred")))
        assertEquals(21, Numbers.sum(listOf("twenty", "one")))
        assertEquals(1_000_000, Numbers.sum(listOf("one", "million")))
        assertEquals(3_400_000, Numbers.sum(listOf("three", "million", "four", "hundred", "thousand")))
    }

    /**
     * Every number is copied, not translated: 1 = 1 and 9999 = 9999. Splitting into pieces
     * leaves no digit inside any piece handed to the model, and joins the numbers back in order.
     */
    @Test
    fun numbersAreCopiedNotTranslatedAcrossTheirWholeRange() {
        for (n in listOf(1, 2, 9, 10, 99, 100, 999, 1000, 9999)) {
            val text = "$n people came."
            val pieces = Numbers.fragments(text)
            assertEquals(listOf("$n", "people came."), pieces, "number $n was not copied whole")
            // Carried over from the Swift test as written: this one can never be true.
            assertFalse(pieces.any { Numbers.isNumber(it) && false })
            assertFalse(
                pieces.filter { !Numbers.isNumber(it) }.joinToString("")
                    .any { it.isDigit() },
                "a digit was left in the text the model would translate: $text",
            )
        }
    }

    /**
     * A number in the middle of a sentence stays in the middle of the translated sentence,
     * between the two translated pieces, with its punctuation and any reference shape intact.
     */
    @Test
    fun aNumberInTheMiddleStaysBetweenTheTwoPieces() {
        assertEquals(listOf("He lived", "130", "years."), Numbers.fragments("He lived 130 years."))
        assertEquals(
            listOf("John", "3:16", "says that God loved the world."),
            Numbers.fragments("John 3:16 says that God loved the world."),
        )
        assertEquals(
            listOf("In", "23-24", "days", "40,500", "came, and", "2.5", "remained."),
            Numbers.fragments("In 23-24 days 40,500 came, and 2.5 remained."),
        )
        assertEquals(
            listOf("He lived", "130", "years."),
            Numbers.fragments("He lived one hundred thirty years."),
        )
        assertEquals(
            listOf("The", "1", "thing and the", "9999", "thing."),
            Numbers.fragments("The 1 thing and the 9999 thing."),
        )
    }
}
