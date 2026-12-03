package dev.siga.lisukit

import java.util.Locale

/**
 * An English/Lisu pair the reviewer typed: the English side is what the app asks with, the code
 * points are what the reviewer wrote as the answer.
 *
 * The answer is kept as code points rather than as a string on purpose. A lookalike letter from a
 * neighbouring Unicode block (Vai, Yi, Javanese) renders as a plausible Lisu character, so a string
 * copied by eye could carry a character nobody typed and nobody would see it. Counted and printed as
 * numbers, the check is on the characters themselves.
 */
data class NewWordsPair(
    val id: String,
    val category: String,
    val english: String,
    val expectedCodePoints: List<Int>,
) {
    /** The reviewer's own characters, built from the code points rather than retyped. */
    val expected: String get() = NewWords.stringFrom(expectedCodePoints)
}

/**
 * The English/Lisu pairs the reviewer typed, kept in the module so the phone, this Mac and the tests
 * ask the same question about the same strings: 20 on 25 Nov, 11 more on 26 Nov, 27 more on 27 Nov.
 *
 * Generated, not typed. `mlx/new_words_source.py` read `grammar/new_words_r15.jsonl` (sha256
 * `79f780e512ddad6aa808d0075e47cfde39553353b7906fb4987260faadd892fd`), `grammar/new_words_r21.jsonl`
 * (sha256 `3606c633b7c467a03c30a512a1fa53adaa3e14efc82ac8e5fe3b0db9fe2f308d`) and
 * `grammar/new_words_r22.jsonl` (sha256 `c6dade471048cde70f19e6f04b0b13859ac278be8f1cf9c2167ba3f5666d1240`)
 * and wrote every expected answer as its code points, so a lookalike letter from a neighbouring block
 * cannot have entered this file by eye. `--check` re-reads every side and fails if this table and the
 * jsonl files disagree by one code point.
 *
 * The reviewer's rule for these rows is that the model must remember them and must not modify them,
 * which is why the answers are here in full and not only checked for one marker as `QuotativeCheck`
 * does. The reviewer's own characters are used unchanged, including U+2010 HYPHEN in the `Design`
 * gloss and the U+2019 apostrophe inside one of the sentences.
 */
object NewWords {
    val pairs: List<NewWordsPair> = listOf(
        NewWordsPair(
            id = "nw-01",
            category = "word.gloss",
            english = "Medicine",
            expectedCodePoints = listOf(0xA4E0, 0xA4EF, 0xA4FC, 0x0020, 0xA4DE, 0xA4F2),
        ),
        NewWordsPair(
            id = "nw-02",
            category = "word.gloss",
            english = "Anyone",
            expectedCodePoints = listOf(0xA4EE, 0x0020, 0xA4E1, 0xA4F0, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E3, 0xA4F3),
        ),
        NewWordsPair(
            id = "nw-03",
            category = "sentence.want",
            english = "I don\u2019t want to help anyone.",
            expectedCodePoints = listOf(0xA4E5, 0xA4EA, 0x0020, 0xA4E0, 0xA4EC, 0x0020, 0xA4EE, 0x0020, 0xA4E1, 0xA4F0, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E3, 0xA4F3, 0x0020, 0xA4D4, 0xA4EF, 0x0020, 0xA4DF, 0xA4F2, 0x0020, 0xA4EC, 0xA4F0, 0x0020, 0xA4D9, 0x0020, 0xA4E0, 0xA4F2, 0xA4F9, 0x0020, 0xA4DF, 0xA4FD, 0x0020, 0xA4EB, 0xA4F5, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw-04",
            category = "sentence.can",
            english = "Anyone can do that.",
            expectedCodePoints = listOf(0xA4EE, 0x0020, 0xA4E1, 0xA4F0, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E3, 0xA4F3, 0x0020, 0xA4E5, 0x02CD, 0x0020, 0xA4DF, 0xA4F2, 0x0020, 0xA4D6, 0xA4F3, 0x0020, 0xA4DF, 0x0020, 0xA4EC, 0xA4F0, 0x0020, 0xA4D0, 0x0020, 0xA4E1, 0x0020, 0xA4E1, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw-05",
            category = "sentence.question",
            english = "Anyone?",
            expectedCodePoints = listOf(0xA4EE, 0x0020, 0xA4E1, 0xA4F0, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E3, 0xA4F3, 0x0020, 0xA4D9, 0xA4F3, 0x02CD, 0x0020, 0xA4E2, 0xA4F0, 0x0020, 0xA4E1, 0x003F),
        ),
        NewWordsPair(
            id = "nw-06",
            category = "sentence.question",
            english = "Any questions?",
            expectedCodePoints = listOf(0xA4E0, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4D8, 0xA4F6, 0x0020, 0xA4D9, 0xA4F3, 0x0020, 0xA4E2, 0xA4F0, 0x0020, 0xA4E1, 0x003F),
        ),
        NewWordsPair(
            id = "nw-07",
            category = "sentence.question",
            english = "Questions?",
            expectedCodePoints = listOf(0xA4E0, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4D8, 0xA4F6, 0x0020, 0xA4D9, 0xA4F3, 0x0020, 0xA4E2, 0xA4F0, 0x0020, 0xA4E1, 0x003F),
        ),
        NewWordsPair(
            id = "nw-08",
            category = "phrase.next",
            english = "The next thing.",
            expectedCodePoints = listOf(0xA4D7, 0x0020, 0xA4E0, 0xA4EF, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4DF, 0xA4FE),
        ),
        NewWordsPair(
            id = "nw-09",
            category = "phrase.next",
            english = "the next day",
            expectedCodePoints = listOf(0xA4D7, 0x0020, 0xA4E0, 0xA4EF, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2),
        ),
        NewWordsPair(
            id = "nw-10",
            category = "phrase.next",
            english = "The next person",
            expectedCodePoints = listOf(0xA4D7, 0x0020, 0xA4E0, 0xA4EF, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E3, 0xA4F3),
        ),
        NewWordsPair(
            id = "nw-11",
            category = "phrase.next",
            english = "the next morning",
            expectedCodePoints = listOf(0xA4D7, 0x0020, 0xA4E0, 0xA4EF, 0x0020, 0xA4D5, 0xA4F2, 0xA4FD, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4DF, 0xA4F2, 0xA4FD, 0x0020, 0xA4D5, 0xA4EF, 0x0020, 0xA4D9, 0xA4F2, 0x0020, 0xA4E1, 0x0020, 0xA4D5, 0xA4EF),
        ),
        NewWordsPair(
            id = "nw-12",
            category = "word.gloss.hyphen-U+2010",
            english = "Design",
            expectedCodePoints = listOf(0xA4D3, 0xA4F0, 0x2010, 0xA4DD),
        ),
        NewWordsPair(
            id = "nw-13",
            category = "word.derived",
            english = "Redesign",
            expectedCodePoints = listOf(0xA4D3, 0xA4F0, 0x2010, 0xA4DD, 0x0020, 0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw-14",
            category = "word.gloss",
            english = "New",
            expectedCodePoints = listOf(0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw-15",
            category = "phrase.new",
            english = "New Design",
            expectedCodePoints = listOf(0xA4D3, 0xA4F0, 0x2010, 0xA4DD, 0x0020, 0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw-16",
            category = "phrase.new",
            english = "New day",
            expectedCodePoints = listOf(0xA4E6, 0xA4EC, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw-17",
            category = "phrase.new",
            english = "New clothe",
            expectedCodePoints = listOf(0xA4D0, 0xA4F5, 0x0020, 0xA4DE, 0xA4F6, 0x0020, 0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw-18",
            category = "word.gloss",
            english = "Book",
            expectedCodePoints = listOf(0xA4D5, 0xA4F3, 0x003A, 0x0020, 0xA4F6, 0x003A, 0x0020, 0xA4D1, 0xA4F7, 0xA4E0, 0x003A),
        ),
        NewWordsPair(
            id = "nw-19",
            category = "phrase.new",
            english = "new book",
            expectedCodePoints = listOf(0xA4D5, 0xA4F3, 0x003A, 0x0020, 0xA4F6, 0x003A, 0x0020, 0xA4D1, 0xA4F7, 0xA4E0, 0x003A, 0x0020, 0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw-20",
            category = "phrase.new",
            english = "New Year",
            expectedCodePoints = listOf(0xA4D8, 0xA4F3, 0xA4FC, 0x0020, 0xA4EB, 0xA4F5),
        ),
        NewWordsPair(
            id = "nw2-01",
            category = "sentence.number",
            english = "10 people living in the room.",
            expectedCodePoints = listOf(0xA4E6, 0xA4F2, 0x0020, 0xA4D7, 0xA4F3, 0xA4F9, 0x0020, 0xA4D7, 0xA4EA, 0x0020, 0xA4E1, 0x0020, 0xA4DE, 0xA4F3, 0x0020, 0x0031, 0x0030, 0x0020, 0xA4EA, 0x0020, 0xA4D4, 0xA4EC, 0x0020, 0xA4E1, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw2-02",
            category = "sentence.progressive",
            english = "New Year is coming.",
            expectedCodePoints = listOf(0xA4D8, 0xA4F3, 0xA4FC, 0x0020, 0xA4EB, 0xA4F5, 0x0020, 0xA4EB, 0xA4F5, 0xA4FC, 0x0020, 0xA4DB, 0xA4F2, 0x0020, 0xA4E1, 0x02CD, 0x0020, 0xA4E1, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw2-03",
            category = "word.gloss",
            english = "Happy",
            expectedCodePoints = listOf(0xA4D7, 0x0020, 0xA4DB, 0xA4F2, 0x02CD),
        ),
        NewWordsPair(
            id = "nw2-04",
            category = "phrase.greeting",
            english = "Happy New Year",
            expectedCodePoints = listOf(0xA4D7, 0x0020, 0xA4DB, 0xA4F2, 0x02CD, 0x0020, 0xA4DF, 0x0020, 0xA4D8, 0xA4F3, 0xA4FC, 0x0020, 0xA4EB, 0xA4F5, 0x0020, 0xA4E5, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw2-05",
            category = "word.gloss",
            english = "Summarize",
            expectedCodePoints = listOf(0xA4D4, 0xA4F5, 0xA4F9, 0x0020, 0xA4D4, 0xA4F5, 0xA4F9, 0x0020, 0xA4E4, 0x0020, 0xA4D0, 0xA4EF, 0x0020, 0xA4DF, 0xA4F8, 0x0020, 0xA4D8, 0xA4F6),
        ),
        NewWordsPair(
            id = "nw2-06",
            category = "sentence.imperative",
            english = "Summarize this letter",
            expectedCodePoints = listOf(0xA4D5, 0xA4F3, 0xA4FD, 0x0020, 0xA4F6, 0x0020, 0xA4E1, 0xA4EF, 0x0020, 0xA4EB, 0xA4F4, 0x0020, 0xA4D5, 0xA4F1, 0x0020, 0xA4DF, 0x0020, 0xA4D4, 0xA4EF, 0x0020, 0xA4D4, 0xA4F5, 0xA4F9, 0x0020, 0xA4D4, 0xA4F5, 0xA4F9, 0x0020, 0xA4E4, 0x0020, 0xA4D0, 0xA4EF, 0x0020, 0xA4DF, 0xA4F8, 0x0020, 0xA4D8, 0xA4F6),
        ),
        NewWordsPair(
            id = "nw2-07",
            category = "sentence.past",
            english = "I was talking to him this morning.",
            expectedCodePoints = listOf(0xA4E0, 0xA4EC, 0xA4F2, 0xA4F8, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4DF, 0xA4F2, 0xA4FD, 0x0020, 0xA4D5, 0xA4EF, 0x0020, 0xA4D9, 0xA4F2, 0x0020, 0xA4E1, 0x0020, 0xA4D5, 0xA4EF, 0xA4FE, 0x0020, 0xA4E5, 0xA4EA, 0x0020, 0xA4EC, 0xA4F2, 0x0020, 0xA4D4, 0xA4EF, 0x0020, 0xA4EB, 0x0020, 0xA4D5, 0xA4F1, 0x0020, 0xA4D7, 0xA4F7, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw2-08",
            category = "word.gloss",
            english = "Yesterday",
            expectedCodePoints = listOf(0xA4EE, 0xA4FD, 0x0020, 0xA4DF, 0xA4F2),
        ),
        NewWordsPair(
            id = "nw2-09",
            category = "word.gloss",
            english = "Tomorrow",
            expectedCodePoints = listOf(0xA4E2, 0x0020, 0xA4D6, 0xA4F6),
        ),
        NewWordsPair(
            id = "nw2-10",
            category = "sentence.past",
            english = "The police came to my house yesterday",
            expectedCodePoints = listOf(0xA4EE, 0xA4FD, 0x0020, 0xA4DF, 0xA4F2, 0x0020, 0xA4D5, 0xA4EF, 0x0020, 0xA4DF, 0xA4EF, 0xA4FC, 0x0020, 0xA4DC, 0xA4F4, 0x0020, 0xA4E0, 0xA4EC, 0x0020, 0xA4E5, 0xA4EA, 0x0020, 0xA4E6, 0xA4F2, 0x0020, 0xA4D7, 0xA4EA, 0x0020, 0xA4DB, 0xA4F2, 0x0020, 0xA4E1, 0x0020, 0xA4D7, 0xA4F7, 0xA4F3),
        ),
        NewWordsPair(
            id = "nw2-11",
            category = "sentence.past",
            english = "They asked me if i saw him.",
            expectedCodePoints = listOf(0xA4EC, 0xA4F2, 0x0020, 0xA4EA, 0x0020, 0xA4E1, 0xA4F0, 0xA4FE, 0x0020, 0xA4E5, 0xA4EA, 0x0020, 0xA4EC, 0xA4F2, 0x0020, 0xA4D4, 0xA4EF, 0x0020, 0xA4DF, 0xA4F3, 0x0020, 0xA4D7, 0xA4F7, 0x0020, 0xA4D0, 0xA4ED, 0x0020, 0xA4E0, 0xA4EC, 0x0020, 0xA4D0, 0xA4F0, 0x0020, 0xA4E0, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4E1, 0x0020, 0xA4E1, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw3-01",
            category = "phrase",
            english = "a roaring lion",
            expectedCodePoints = listOf(0xA4DF, 0xA4F6, 0xA4FB, 0x0020, 0xA4D4, 0xA4EC, 0x02CD, 0x0020, 0xA4DF, 0x0020, 0xA4E1, 0xA4FD, 0x0020, 0xA4E2, 0xA4EF, 0xA4F9),
        ),
        NewWordsPair(
            id = "nw3-02",
            category = "word",
            english = "lion",
            expectedCodePoints = listOf(0xA4E1, 0xA4FD, 0x0020, 0xA4E2, 0xA4EF, 0xA4F9),
        ),
        NewWordsPair(
            id = "nw3-03",
            category = "word",
            english = "treasures",
            expectedCodePoints = listOf(0xA4D0, 0xA4F3, 0x0020, 0xA4F6),
        ),
        NewWordsPair(
            id = "nw3-04",
            category = "phrase",
            english = "widow",
            expectedCodePoints = listOf(0xA4DF, 0xA4F6, 0x0020, 0xA4DB, 0xA4F5, 0xA4FD, 0x0020, 0xA4DF),
        ),
        NewWordsPair(
            id = "nw3-05",
            category = "phrase",
            english = "flocks",
            expectedCodePoints = listOf(0xA4EE, 0x0020, 0xA4E3, 0xA4F3, 0x0020, 0xA4E4),
        ),
        NewWordsPair(
            id = "nw3-06",
            category = "phrase",
            english = "herds",
            expectedCodePoints = listOf(0xA4EE, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4E4),
        ),
        NewWordsPair(
            id = "nw3-07",
            category = "word",
            english = "garden",
            expectedCodePoints = listOf(0xA4D0, 0xA4F1, 0xA4FA),
        ),
        NewWordsPair(
            id = "nw3-08",
            category = "phrase",
            english = "well-watered",
            expectedCodePoints = listOf(0xA4EC, 0xA4F2, 0x0020, 0xA4D9, 0xA4EC, 0x0020, 0xA4E7, 0xA4F3, 0xA4FD, 0x0020, 0xA4D4, 0x02CD, 0x0020, 0xA4DF),
        ),
        NewWordsPair(
            id = "nw3-09",
            category = "phrase",
            english = "sorrow",
            expectedCodePoints = listOf(0xA4E0, 0xA4F2, 0xA4F9, 0x0020, 0xA4EB, 0xA4F8, 0x0020, 0xA4DF, 0xA4EC, 0x0020, 0xA4EB),
        ),
        NewWordsPair(
            id = "nw3-10",
            category = "phrase",
            english = "conspiracy",
            expectedCodePoints = listOf(0xA4D6, 0xA4EA, 0x0020, 0xA4D9, 0xA4F1, 0x0020, 0xA4E1, 0xA4EF, 0x0020, 0xA4D8, 0xA4F3),
        ),
        NewWordsPair(
            id = "nw3-11",
            category = "word",
            english = "Laodicea",
            expectedCodePoints = listOf(0xA4E1, 0x002D, 0xA4EA, 0xA4F3, 0x002D, 0xA4D3, 0xA4F2, 0x002D, 0xA4EB, 0xA4F2, 0x002D, 0xA4EC),
        ),
        NewWordsPair(
            id = "nw3-12",
            category = "word",
            english = "refused to",
            expectedCodePoints = listOf(0xA4DF, 0xA4FD),
        ),
        NewWordsPair(
            id = "nw3-13",
            category = "phrase",
            english = "refused to listen",
            expectedCodePoints = listOf(0xA4DF, 0xA4FD, 0x0020, 0xA4E0, 0x0020, 0xA4E1, 0xA4F3),
        ),
        NewWordsPair(
            id = "nw3-14",
            category = "word",
            english = "Listen",
            expectedCodePoints = listOf(0xA4E0, 0x0020, 0xA4E1, 0xA4F3),
        ),
        NewWordsPair(
            id = "nw3-15",
            category = "word",
            english = "Listen",
            expectedCodePoints = listOf(0xA4E0, 0x0020, 0xA4E0, 0xA4F9),
        ),
        NewWordsPair(
            id = "nw3-16",
            category = "word",
            english = "answer",
            expectedCodePoints = listOf(0xA4D2, 0xA4F3, 0xA4F9, 0x0020, 0xA4D6, 0xA4F6),
        ),
        NewWordsPair(
            id = "nw3-17",
            category = "phrase",
            english = "mirror",
            expectedCodePoints = listOf(0xA4D2, 0xA4EC, 0xA4F1, 0xA4FD, 0x0020, 0xA4E0, 0xA4EC, 0xA4F2, 0x0020, 0xA4D3, 0xA4F4),
        ),
        NewWordsPair(
            id = "nw3-18",
            category = "word",
            english = "overheard",
            expectedCodePoints = listOf(0xA4D1, 0x0020, 0xA4D9),
        ),
        NewWordsPair(
            id = "nw3-19",
            category = "word",
            english = "to hear",
            expectedCodePoints = listOf(0xA4E0, 0x0020, 0xA4E0, 0xA4F9),
        ),
        NewWordsPair(
            id = "nw3-20",
            category = "word",
            english = "mourn",
            expectedCodePoints = listOf(0xA4E5, 0xA4F4, 0x02CD),
        ),
        NewWordsPair(
            id = "nw3-21",
            category = "word",
            english = "the mute",
            expectedCodePoints = listOf(0xA4DE, 0xA4F3, 0x0020, 0xA4DF, 0xA4F6),
        ),
        NewWordsPair(
            id = "nw3-22",
            category = "phrase",
            english = "who cannot hear",
            expectedCodePoints = listOf(0xA4DF, 0xA4FD, 0x0020, 0xA4D1, 0x0020, 0xA4D9, 0x0020, 0xA4E2, 0xA4F4),
        ),
        NewWordsPair(
            id = "nw3-23",
            category = "word",
            english = "riding",
            expectedCodePoints = listOf(0xA4DC, 0xA4F6, 0xA4FD),
        ),
        NewWordsPair(
            id = "nw3-24",
            category = "word",
            english = "ride",
            expectedCodePoints = listOf(0xA4DC, 0xA4F6, 0xA4FD),
        ),
        NewWordsPair(
            id = "nw3-25",
            category = "word",
            english = "gentle",
            expectedCodePoints = listOf(0xA4E0, 0xA4F4, 0xA4FD, 0x0020, 0xA4E0, 0xA4F2, 0xA4F9),
        ),
        NewWordsPair(
            id = "nw3-26",
            category = "sentence",
            english = "he touched me gently",
            expectedCodePoints = listOf(0xA4EC, 0xA4F2, 0x0020, 0xA4E1, 0xA4F0, 0x0020, 0xA4E5, 0xA4EA, 0x0020, 0xA4D4, 0xA4EF, 0x0020, 0xA4E0, 0xA4F4, 0xA4FD, 0x0020, 0xA4E0, 0xA4F2, 0xA4F9, 0x0020, 0xA4E1, 0xA4F0, 0x0020, 0xA4EB, 0xA4F1, 0xA4F9, 0x0020, 0xA4D7, 0xA4F7, 0xA4F3, 0xA4FF),
        ),
        NewWordsPair(
            id = "nw3-27",
            category = "word",
            english = "touch",
            expectedCodePoints = listOf(0xA4EB, 0xA4F1, 0xA4F9),
        ),
    )

    /**
     * The glosses the reviewer has asked for word for word, answered before the model is asked.
     *
     * The instruction, 26 Nov: *"'New year' must translate to 'ꓘꓳꓼ ꓫꓵ' no matter what it cost."*
     * A beam search cannot promise that sentence -- asked `New Year.` on 26 Nov, round 18 returned
     * the six pinned code points and then U+A4EC U+A4F2 U+A4F8 U+A4F5 U+A4EB U+A4F5, the `New`
     * gloss repeated as a pair, and round 20 is training on that form right now -- so the string is
     * guaranteed at the door while the training keeps working on it underneath.
     *
     * Two things keep this honest:
     *
     *   * the answer is one of [pairs] above, which was generated from
     *     `grammar/new_words_r15.jsonl` as code points and is re-checked against it, so a pin can
     *     never carry a character the reviewer did not write;
     *   * the phone's self-test and the Mac's measurement scripts ask with pins off
     *     (`generateParagraph(..., pins: false)`, `grammar/web_words_check.py`), so a pin never
     *     raises the number that says how much the *model* knows. On 26 Nov that number was
     *     16/20 with nw-20 still wrong on the model and nw-20 pinned in the app.
     *
     * The Mac keeps its copy in `grammar/pinned_glossary.jsonl`, read by `pinned.py`; that script's
     * `--check` verifies the answers against the gold file *and* the two id lists against each
     * other, so a pin added on one engine and forgotten on the other fails a check rather than
     * surprising the reviewer. The list above is generated from that table, not typed here.
     *
     * `nw-10  The next person` was pinned on 28 Nov for the same reason as `New Year`. After round
     * 33's weights went onto the phone that sentence lost its U+A4FD mark, having been exact on the
     * build before it, and the reviewer chose to hold their wording at the door instead of rolling
     * the weights back.
     */
    val pinnedIds: Set<String> = setOf("nw-10", "nw-20")

    /**
     * The key a pin is matched on: case, quotes and punctuation dropped, letters and Lisu kept.
     * This is `memory.normalize` in `pinned.py`, kept character for character, so `New Year`,
     * `new year`, `New year.` and `NEW YEAR!` are one entry on both engines and
     * `New Year is coming.` is a sentence the model has to translate.
     */
    internal fun pinKey(text: String): String {
        val out = StringBuilder()
        // Swift's `lowercased()` is Unicode default lowercasing, independent of the user's locale.
        // A locale-sensitive lowercase here would break the key in a Turkish locale, where a dotted
        // capital I folds to a dotless i and `New Year` stops matching the reviewer's row.
        val lowered = text.lowercase(Locale.ROOT)
        var index = 0
        while (index < lowered.length) {
            val scalar = lowered.codePointAt(index)
            index += Character.charCount(scalar)
            when (scalar) {
                0x2019, 0x2018 -> out.append('\'')
                0x201C, 0x201D -> out.append('"')
                0x0027 -> out.append('\'')
                else -> {
                    val isLetterOrNumber = Character.isLetter(scalar) || Character.isDigit(scalar)
                    if (isLetterOrNumber || (scalar >= 0xA4D0 && scalar <= 0xA4FF)) {
                        out.appendCodePoint(scalar)
                    } else {
                        out.append(' ')
                    }
                }
            }
        }
        // Swift's `split(separator: " ")` drops the empty runs, so any run of dropped characters
        // becomes exactly one space and nothing pads the key.
        return out.toString().split(" ").filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** The reviewer's own characters for this piece of text, or null to let the model answer. */
    fun pin(text: String): String? {
        val key = pinKey(text)
        if (key.isEmpty()) return null
        for (pair in pairs) {
            if (!pinnedIds.contains(pair.id)) continue
            if (pinKey(pair.english) == key) return pair.expected
        }
        return null
    }

    /**
     * Builds a string from code points, so an answer is never retyped by hand.
     *
     * Built one code point at a time on a `StringBuilder` rather than from an `IntArray`: Kotlin's
     * `String` is UTF-16, and this is the same construction Swift does with `UnicodeScalar`.
     */
    internal fun stringFrom(codePoints: List<Int>): String {
        val builder = StringBuilder()
        for (codePoint in codePoints) builder.appendCodePoint(codePoint)
        return builder.toString()
    }

    /** The code points of a string, in order. Swift iterates `unicodeScalars`; Kotlin's `String` is UTF-16. */
    internal fun codePoints(text: String): List<Int> {
        val out = ArrayList<Int>()
        var index = 0
        while (index < text.length) {
            val scalar = text.codePointAt(index)
            index += Character.charCount(scalar)
            out.add(scalar)
        }
        return out
    }

    /** Spell the text out as code points, which is how a lookalike letter gets noticed. */
    internal fun codePointString(text: String): String =
        codePoints(text).joinToString(" ") { hex(it) }

    /**
     * What the phone produced against what the reviewer wrote, as exact code points rather than as a
     * judgement about the language. Counts, not first differences: a missing sentence-final stop and
     * an added clause are different mistakes and the report should say which one happened.
     */
    fun differences(pair: NewWordsPair, answer: String): String {
        fun counts(text: String): Map<Int, Int> {
            val table = LinkedHashMap<Int, Int>()
            for (value in codePoints(text)) table[value] = (table[value] ?: 0) + 1
            return table
        }
        val wanted = counts(pair.expected)
        val produced = counts(answer)
        val missing = ArrayList<Int>()
        val extra = ArrayList<Int>()
        for (value in wanted.keys.union(produced.keys).sorted()) {
            val want = wanted[value] ?: 0
            val have = produced[value] ?: 0
            repeat(maxOf(0, want - have)) { missing.add(value) }
            repeat(maxOf(0, have - want)) { extra.add(value) }
        }
        fun spelled(values: List<Int>): String = values.joinToString(" ") { hex(it) }
        if (missing.isEmpty() && extra.isEmpty()) {
            // Grapheme clusters, as Swift's `String.count` reports them: a tone mark is not a
            // character of its own in this report.
            return "same characters in a different order, or the same length: " +
                "${Graphemes.count(answer)} vs ${Graphemes.count(pair.expected)}"
        }
        return "missing [${spelled(missing)}] extra [${spelled(extra)}]"
    }

    /**
     * Exact against the reviewer's own characters. Surrounding whitespace from a chat bubble is not
     * part of a sentence, so it is trimmed before the comparison; nothing else is forgiven.
     */
    fun matches(pair: NewWordsPair, answer: String): Boolean =
        trimWhitespacesAndNewlines(answer) == pair.expected

    fun summary(pairs: List<NewWordsPair>, answers: List<String>): String {
        val exact = pairs.zip(answers).count { (pair, answer) -> matches(pair, answer) }
        return "new words $exact/${pairs.size} exact on the phone, against the reviewer's own characters"
    }

    /** `String(format: "U+%04X", ...)` from the Swift side; ROOT so the digits stay ASCII. */
    private fun hex(value: Int): String = String.format(Locale.ROOT, "U+%04X", value)

    /**
     * Swift's `trimmingCharacters(in: .whitespacesAndNewlines)`.
     *
     * Kotlin's `trim()` is not the same set: it does not strip U+00A0, U+0085 or U+202F, and it does
     * strip U+001C-U+001F. A bubble padded with a non-breaking space would compare unequal here and
     * equal on the phone, so the set is spelled out the way Foundation defines it.
     */
    private fun trimWhitespacesAndNewlines(text: String): String {
        val end = text.length
        var start = 0
        while (start < end) {
            val scalar = text.codePointAt(start)
            if (!isWhitespaceScalar(scalar)) break
            start += Character.charCount(scalar)
        }
        // Walk the remaining code points forward and remember where the last one that is not
        // whitespace ends. Trimming from the back would need the length of a code point that has
        // already been passed, and cutting a surrogate pair in half here would change the answer.
        var kept = start
        var index = start
        while (index < end) {
            val scalar = text.codePointAt(index)
            val next = index + Character.charCount(scalar)
            if (!isWhitespaceScalar(scalar)) kept = next
            index = next
        }
        return text.substring(start, kept)
    }

    /** Foundation's whitespace set, which is Unicode's `White_Space` property. */
    private fun isWhitespaceScalar(scalar: Int): Boolean = when (scalar) {
        in 0x0009..0x000D, 0x0020, 0x0085, 0x00A0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029,
        0x202F, 0x205F, 0x3000 -> true
        else -> false
    }
}
