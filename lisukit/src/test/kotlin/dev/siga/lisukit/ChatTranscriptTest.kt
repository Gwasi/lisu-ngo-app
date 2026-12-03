package dev.siga.lisukit

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Sessions and their persistence, tested rather than assumed.
//
// The behaviours that only show up in use: a new chat appearing where you expect it,
// the title coming from the first question, several chats deleted at once, the
// sidebar order following last activity, an old chat not growing without bound, and a
// thinking bubble that must never come back.

class ChatTranscriptTest {
    private fun temporaryFile(): Path =
        Files.createTempDirectory("LisuChatTests-${UUID.randomUUID()}").resolve("sessions.json")

    @Test
    fun aQuestionAndItsAnswerRoundTripThroughTheFile() {
        val file = temporaryFile()
        val lisu = "ꓲꓲ ꓶꓽ ꓡꓳ꓿ ꓝꓲꓸ"
        val store = ChatStore(file = file)
        val session = store.createSession()

        val question = ChatMessage(role = ChatRole.YOU, text = "Altogether, Lamech lived 777 years.")
        val thinking = ChatMessage(role = ChatRole.LISU, text = "", pending = true)
        store.append(question, to = session.id)
        store.append(thinking, to = session.id)
        assertEquals(2, store.session(session.id)!!.messages.size)
        assertTrue(store.session(session.id)!!.messages[1].pending)

        store.replace(
            ChatMessage(
                id = thinking.id,
                role = ChatRole.LISU,
                text = lisu,
                stats = ChatStats(beam = 4, inputTokens = 41, outputTokens = 24, seconds = 0.843),
            ),
            id = session.id,
        )

        val reopened = ChatStore(file = file)
        assertEquals(1, reopened.sessions.size)
        assertEquals(2, reopened.sessions[0].messages.size)
        assertEquals(question, reopened.sessions[0].messages[0])
        assertEquals(thinking.id, reopened.sessions[0].messages[1].id,
            "the answer keeps the id it was appended with")
        assertEquals(lisu, reopened.sessions[0].messages[1].text)
        assertEquals("843 ms · beam 4 · 28 tok/s", reopened.sessions[0].messages[1].stats?.label)
        assertFalse(reopened.sessions[0].messages[1].pending, "a thinking bubble is never restored")
    }

    @Test
    fun theTitleComesFromTheFirstQuestionAndBreaksAtAWord() {
        assertEquals("Altogether, Lamech lived 777 years.",
            ChatSession.title("Altogether, Lamech lived 777 years."))
        assertEquals(ChatSession.defaultTitle, ChatSession.title("   "))

        val long = "Then God said, \"Let us make mankind in our image, in our likeness, so that they may rule\""
        val titled = ChatSession.title(long)
        assertEquals("Then God said, \"Let us make mankind in our…", titled)

        // The kept text is the question itself up to a space: nothing invented, and
        // no word cut in half -- the fragment that gets dropped is the one after the
        // last space inside the 44-character window.
        val kept = Graphemes.dropLast(titled)
        assertTrue(long.startsWith(kept))
        assertEquals(" ", Graphemes.clusters(long)[Graphemes.count(kept)],
            "the cut lands on a space, not inside a word")
    }

    @Test
    fun aNewChatGoesToTheFrontOfTheSidebar() {
        val store = ChatStore(file = temporaryFile())
        val first = store.createSession()
        val second = store.createSession()
        assertEquals(listOf(second.id, first.id), store.sessions.map { it.id })
    }

    @Test
    fun writingIntoAnOldChatMovesItUp() {
        val store = ChatStore(file = temporaryFile())
        val older = store.createSession()
        val newer = store.createSession()
        assertEquals(newer.id, store.sessions.first().id)

        store.append(ChatMessage(role = ChatRole.YOU, text = "back again"), to = older.id)
        assertEquals(older.id, store.sessions.first().id, "last activity decides the order")
    }

    @Test
    fun manyChatsCanBeDeletedInOneGoAndTheRestSurvive() {
        val file = temporaryFile()
        val store = ChatStore(file = file)
        val made = mutableListOf<ChatSession>()
        for (index in 0..<5) {
            val session = store.createSession()
            store.append(ChatMessage(role = ChatRole.YOU, text = "chat $index"), to = session.id)
            made.add(session)
        }
        val doomed = listOf(made[1].id, made[3].id)
        store.delete(doomed)

        assertEquals(3, store.sessions.size)
        assertFalse(store.sessions.any { doomed.contains(it.id) })
        assertTrue(store.historyLine.contains("2 chats deleted"), store.historyLine)

        // Select all is the store's own list handed back to delete().
        store.delete(store.sessions.map { it.id })
        assertEquals(0, store.sessions.size)
        assertEquals(0, ChatStore(file = file).sessions.size, "the file agrees with the screen")
    }

    @Test
    fun deletingNothingSaysNothingAndChangesNothing() {
        val store = ChatStore(file = temporaryFile())
        store.createSession()
        val line = store.historyLine
        store.delete(emptyList())
        assertEquals(1, store.sessions.size)
        assertEquals(line, store.historyLine)
    }

    @Test
    fun anOldChatStopsGrowingAtTheLimit() {
        val store = ChatStore(file = temporaryFile())
        val session = store.createSession()
        for (index in 0..<ChatStore.maxMessagesPerSession + 7) {
            store.append(ChatMessage(role = ChatRole.YOU, text = "line $index"), to = session.id)
        }
        val kept = store.session(session.id)!!.messages
        assertEquals(ChatStore.maxMessagesPerSession, kept.size)
        assertEquals("line 7", kept.first().text, "the seven oldest lines were dropped")
        assertEquals("line ${ChatStore.maxMessagesPerSession + 6}", kept.last().text)
    }

    @Test
    fun deletingEveryChatClearsTheFileToo() {
        val file = temporaryFile()
        val store = ChatStore(file = file)
        val session = store.createSession()
        store.append(ChatMessage(role = ChatRole.LISU, text = "ꓲꓲ"), to = session.id)
        store.deleteAll()
        assertEquals(0, ChatStore(file = file).sessions.size)
        assertTrue(store.historyLine.contains("all 1 chats deleted"), store.historyLine)
    }

    @Test
    fun aFirstLaunchIsToldApartFromADeleteEverythingLaunch() {
        val file = temporaryFile()
        val fresh = ChatStore(file = file)
        assertTrue(fresh.firstRun, "no file at all means this app has never run here")

        fresh.createSession()
        val second = ChatStore(file = file)
        assertFalse(second.firstRun, "the file exists now")
        second.deleteAll()
        assertFalse(ChatStore(file = file).firstRun,
            "deleting every chat is not the same as never having run")
    }

    @Test
    fun aGarbledHistoryFileIsReportedRatherThanFatal() {
        val file = temporaryFile()
        Files.createDirectories(file.parent)
        Files.writeString(file, "not json at all")
        val store = ChatStore(file = file)
        assertEquals(0, store.sessions.size)
        assertTrue(store.historyLine.contains("could not be read"), store.historyLine)
    }

    /**
     * The file is the one the phone writes too, so the field names are checked rather than
     * inferred: a rename on either platform silently makes the other platform's history
     * unreadable, and `pending` must not appear at all.
     */
    @Test
    fun theFileUsesTheSameFieldNamesAsThePhone() {
        val file = temporaryFile()
        val store = ChatStore(file = file)
        val session = store.createSession()
        store.append(
            ChatMessage(
                role = ChatRole.LISU,
                text = "ꓲꓲ",
                stats = ChatStats(beam = 4, inputTokens = 60, outputTokens = 126, seconds = 1.234),
            ),
            to = session.id,
        )
        val written = Files.readString(file)
        for (name in listOf("createdAt", "updatedAt", "messages", "title", "id", "role", "text", "stats",
                            "beam", "inputTokens", "outputTokens", "seconds")) {
            assertTrue(written.contains("\"$name\""), "the file has no '$name': $written")
        }
        assertFalse(written.contains("pending"), "a live-generation flag does not belong on disk")
        assertFalse(written.contains("\"warning\""), "a warning is absent rather than null")
        assertTrue(Regex("\"\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z\"").containsMatchIn(written),
            "dates go out as ISO-8601 text, the way the phone writes them: $written")
    }

    /** A file written by the phone reads here: `Z`, an offset, and fractional seconds all parse. */
    @Test
    fun aDateFromThePhoneReadsBack() {
        val file = temporaryFile()
        Files.createDirectories(file.parent)
        val id = UUID.randomUUID()
        Files.writeString(
            file,
            """
            [
              {
                "createdAt" : "2024-01-01T00:04:05Z",
                "id" : "$id",
                "messages" : [],
                "title" : "From the phone",
                "updatedAt" : "2024-01-02T03:04:05.123Z"
              }
            ]
            """.trimIndent(),
        )
        val store = ChatStore(file = file)
        assertEquals(1, store.sessions.size)
        assertEquals("From the phone", store.sessions[0].title)
        assertEquals("2024-01-01T00:04:05Z", store.sessions[0].createdAt.toString())
        assertEquals("2024-01-02T03:04:05.123Z", store.sessions[0].updatedAt.toString())
    }
}
