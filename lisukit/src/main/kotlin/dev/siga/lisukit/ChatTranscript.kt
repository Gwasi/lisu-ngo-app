package dev.siga.lisukit

import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Whitespace trimming that means the same thing as Swift's
 * `trimmingCharacters(in: .whitespacesAndNewlines)`.
 *
 * Kotlin's `String.trim()` uses `Character.isWhitespace`, which deliberately excludes the
 * non-breaking space and the thin and ideographic spaces -- so a Lisu correction wrapped in
 * U+00A0 would keep that space and go out with it. Swift's character set is the Unicode
 * `White_Space` set, and the phone agrees: trimming `ꓯ‐ꓑꓳ` wrapped in U+00A0 and U+2009 leaves
 * the Lisu alone, which is what `SuggestionTests` asserts. Every trim in this module goes
 * through here so the two platforms cut text at the same places.
 */
internal object Whitespace {
    private val spaces: Set<Int> = setOf(
        0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x0020, 0x0085, 0x00A0, 0x1680,
        0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008,
        0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000,
    )

    fun trim(text: String): String {
        if (text.isEmpty()) return text
        var start = 0
        var end = text.length
        while (start < end && spaces.contains(text.codePointAt(start))) {
            start += Character.charCount(text.codePointAt(start))
        }
        while (end > start && spaces.contains(text.codePointBefore(end))) {
            end -= Character.charCount(text.codePointBefore(end))
        }
        return text.substring(start, end)
    }
}

/**
 * Sessions, messages, and the file they live in.
 *
 * This lives in LisuKit rather than in the app so that persistence can be tested:
 * the app has no test target, the package does, and persistence is the part of a chat
 * app people only notice when it is wrong.
 *
 * Two deliberate choices. `pending` is never written to disk, so a generation
 * interrupted by a crash does not come back as a bubble that never finishes. And the
 * session list is kept sorted by last activity inside the store, so the sidebar order
 * is a fact of the store rather than something each view has to remember to do.
 *
 * Swift published `sessions` and `historyLine` through `ObservableObject`; there is no
 * counterpart on the JVM, so both are read-only here and the app keeps its own observable
 * state around the store instead of the store notifying anyone.
 */
enum class ChatRole(val wire: String) {
    YOU("you"),
    LISU("lisu"),
}

/**
 * One bubble. `pending` is a flag about the running app, not about the transcript, so it is
 * deliberately not one of the file's keys and the decoder always reads it as false -- which is
 * what keeps a crashed generation from coming back as a bubble that never finishes.
 */
data class ChatMessage(
    val id: UUID = UUID.randomUUID(),
    val role: ChatRole,
    var text: String,
    var stats: ChatStats? = null,
    var pending: Boolean = false,
    /**
     * The badge this answer earned -- the model's own uncertainty read against the validated
     * threshold -- decided once, when the generation finished. Like `pending` this is a flag
     * about the running app rather than about the transcript, so it is deliberately not one of
     * the file's keys: a badge is a claim that ties this answer to the threshold validated for
     * the model now serving, and a transcript reloaded after a new model ships must not wear
     * the old model's badge.
     */
    var confidence: ConfidenceVerdict.Verdict? = null,
)

/** One chat in the sidebar. */
data class ChatSession(
    val id: UUID = UUID.randomUUID(),
    var title: String = defaultTitle,
    var createdAt: Instant = Instant.now(),
    var updatedAt: Instant = Instant.now(),
    var messages: MutableList<ChatMessage> = mutableListOf(),
) {
    companion object {
        const val defaultTitle = "New chat"
        const val titleLength = 44

        /**
         * The title is the first question. Cut at a word end where one exists, because
         * a sidebar full of words chopped in half looks like a database dump.
         */
        fun title(text: String): String {
            val trimmed = Whitespace.trim(text)
            if (Graphemes.count(trimmed) <= titleLength) {
                return if (trimmed.isEmpty()) defaultTitle else trimmed
            }
            val window = Graphemes.take(trimmed, titleLength)
            val clusters = Graphemes.clusters(window)
            val lastSpace = clusters.indexOfLast { it == " " }
            if (lastSpace > 0) {
                return clusters.subList(0, lastSpace).joinToString("") + "…"
            }
            return window + "…"
        }
    }
}

/** The sessions file could not be read as transcripts. Reported, never fatal. */
internal class ChatFileFormatException(message: String) : Exception(message)

/**
 * The store owns the file, the sidebar order, and the message cap. Everything that can go wrong
 * with persistence -- no file, a garbled file, more chats than the screen can show -- ends up in
 * [historyLine] rather than throwing, because the chat screen has to open either way.
 */
class ChatStore(private val file: Path = defaultSessionsFile()) {
    companion object {
        /**
         * Per session: long enough for a long conversation, short enough that the file
         * and the scroll view never get out of hand on a phone.
         */
        const val maxMessagesPerSession = 200

        /**
         * Swift's default was Application Support inside the app's sandbox. Android has no such
         * place, so the app passes its own files directory (`context.filesDir`); this default
         * only exists so the host-JVM tests and a desktop run have somewhere sane.
         */
        fun defaultSessionsFile(): Path {
            val home = System.getProperty("user.home") ?: "."
            val os = (System.getProperty("os.name") ?: "").lowercase()
            val support = when {
                os.contains("mac") -> Paths.get(home, "Library", "Application Support")
                os.contains("win") ->
                    System.getenv("APPDATA")?.let { Paths.get(it) } ?: Paths.get(home, "AppData", "Roaming")
                else ->
                    System.getenv("XDG_DATA_HOME")?.let { Paths.get(it) } ?: Paths.get(home, ".local", "share")
            }
            return support.resolve("LisuAi").resolve("sessions.json")
        }
    }

    private val sessionList: MutableList<ChatSession> = mutableListOf()

    /** Read-only view of the sidebar, kept sorted by last activity. */
    val sessions: List<ChatSession> get() = sessionList

    var historyLine: String = "history: no chats yet"
        private set

    /**
     * True when there was no sessions file at all, which is how the app tells a first launch
     * apart from a launch after somebody deleted everything.
     */
    var firstRun: Boolean = false
        private set

    init {
        load()
    }

    val totalMessages: Int get() = sessionList.sumOf { it.messages.size }

    fun session(id: UUID?): ChatSession? {
        if (id == null) return null
        return sessionList.firstOrNull { it.id == id }
    }

    fun createSession(): ChatSession {
        val fresh = ChatSession()
        sessionList.add(0, fresh)
        save()
        historyLine = "history: new chat, ${sessionList.size} in the sidebar"
        return fresh
    }

    /** The first question names the chat; the ones after it do not overwrite that name. */
    fun append(message: ChatMessage, to: UUID) {
        mutate(to) { session ->
            session.messages.add(message)
            if (message.role == ChatRole.YOU && session.messages.count { it.role == ChatRole.YOU } == 1) {
                session.title = ChatSession.title(message.text)
            }
        }
    }

    /** Replace by id -- this is how a thinking bubble becomes an answer. */
    fun replace(message: ChatMessage, id: UUID) {
        mutate(id) { session ->
            val index = session.messages.indexOfFirst { it.id == message.id }
            if (index >= 0) {
                session.messages[index] = message
            } else {
                session.messages.add(message)
            }
        }
    }

    /** One id or many: the sidebar swipes one, the select-all bar passes every id. */
    fun delete(ids: List<UUID>) {
        if (ids.isEmpty()) return
        val before = sessionList.size
        sessionList.removeAll { ids.contains(it.id) }
        save()
        val removed = before - sessionList.size
        historyLine =
            "history: $removed chat${if (removed == 1) "" else "s"} deleted, ${sessionList.size} left"
    }

    fun deleteAll() {
        val removed = sessionList.size
        sessionList.clear()
        save()
        historyLine = "history: all $removed chats deleted"
    }

    // ---- the parts that keep the invariants ----

    private fun mutate(id: UUID, change: (ChatSession) -> Unit) {
        val index = sessionList.indexOfFirst { it.id == id }
        if (index >= 0) {
            val session = sessionList[index]
            change(session)
            session.updatedAt = Instant.now()
        } else {
            // A message arriving for a chat that is not on disk is a bug somewhere
            // above this file. Creating the chat keeps the transcript rather than
            // silently throwing the generation away.
            val fresh = ChatSession()
            change(fresh)
            fresh.updatedAt = Instant.now()
            sessionList.add(0, fresh)
        }
        trimMessages()
        sort()
        save()
    }

    private fun trimMessages() {
        for (session in sessionList) {
            val kept = session.messages.size - maxMessagesPerSession
            if (kept > 0) {
                repeat(kept) { session.messages.removeAt(0) }
            }
        }
    }

    /**
     * Stable sort, on purpose. Two chats written in the same second are equal on the key, and
     * the sidebar should keep the order they were already in rather than shuffle them. In memory
     * the timestamps still carry sub-second precision, so this only bites after a reload -- where
     * a shuffle is just as wrong.
     */
    private fun sort() {
        sessionList.sortWith(compareByDescending { it.updatedAt })
    }

    private fun load() {
        if (!file.toFile().isFile) {
            firstRun = true
            return
        }
        try {
            val stored = decodeSessions(readTranscriptFile(file))
            sessionList.clear()
            sessionList.addAll(stored.sortedWith(compareByDescending { it.updatedAt }))
            historyLine = "history: ${sessionList.size} chats, $totalMessages messages read back"
        } catch (error: Exception) {
            historyLine = "history: could not be read (${error.message ?: error.javaClass.simpleName})"
        }
    }

    private fun save() {
        try {
            file.parent?.let { it.toFile().mkdirs() }
            writeAtomically(file, encodeSessions(sessionList))
            historyLine = "history: ${sessionList.size} chats, $totalMessages messages saved on this phone"
        } catch (error: Exception) {
            historyLine = "history: could not be saved (${error.message ?: error.javaClass.simpleName})"
        }
    }
}

// ---- the file format ----
//
// Same field names and same shapes as the Swift `Codable` types, so a file written on one
// platform reads on the other. The data classes below declare their fields in alphabetical order
// because Swift writes with `.sortedKeys`; JSON does not care about key order, but keeping it
// means the file does not churn in a diff when a phone and a laptop take turns writing it. Swift
// also puts a space before every colon and indents with two spaces -- the indent is matched, the
// space before the colon is not, and no reader cares.

private val chatJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    explicitNulls = false
    // Swift's decoder ignores keys it does not know about, so a file written by a newer build
    // still opens.
    ignoreUnknownKeys = true
}

/** Swift's `.iso8601` date strategy: UTC, whole seconds, trailing `Z`, no fractional part. */
private val iso8601Formatter = DateTimeFormatter
    .ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
    .withZone(ZoneOffset.UTC)

@Serializable
private data class SessionDto(
    val createdAt: String,
    val id: String,
    val messages: List<MessageDto>,
    val title: String,
    val updatedAt: String,
)

@Serializable
private data class MessageDto(
    val id: String,
    val role: String,
    val stats: StatsDto? = null,
    val text: String,
    // `pending` is a live-generation flag, not a transcript field: nothing writes it and
    // nothing reads it, so a bubble that was still thinking when the app died is gone, not stuck.
)

@Serializable
private data class StatsDto(
    val beam: Int,
    val inputTokens: Int,
    val outputTokens: Int,
    val seconds: Double,
    val warning: String? = null,
)

private val sessionsSerializer = ListSerializer(SessionDto.serializer())

private fun encodeSessions(sessions: List<ChatSession>): String =
    chatJson.encodeToString(sessionsSerializer, sessions.map { it.toDto() })

private fun decodeSessions(text: String): List<ChatSession> =
    chatJson.decodeFromString(sessionsSerializer, text).map { it.toSession() }

private fun ChatSession.toDto(): SessionDto = SessionDto(
    createdAt = iso8601Formatter.format(createdAt),
    id = id.toString(),
    messages = messages.map { it.toDto() },
    title = title,
    updatedAt = iso8601Formatter.format(updatedAt),
)

private fun ChatMessage.toDto(): MessageDto = MessageDto(
    id = id.toString(),
    role = role.wire,
    stats = stats?.let { StatsDto(it.beam, it.inputTokens, it.outputTokens, it.seconds, it.warning) },
    text = text,
)

private fun SessionDto.toSession(): ChatSession = ChatSession(
    id = uuidOf(id),
    title = title,
    createdAt = instantOf(createdAt),
    updatedAt = instantOf(updatedAt),
    messages = messages.map { it.toMessage() }.toMutableList(),
)

private fun MessageDto.toMessage(): ChatMessage = ChatMessage(
    id = uuidOf(id),
    role = ChatRole.values().firstOrNull { it.wire == role }
        ?: throw ChatFileFormatException("'$role' is not a chat role"),
    text = text,
    stats = stats?.let { ChatStats(it.beam, it.inputTokens, it.outputTokens, it.seconds, it.warning) },
    pending = false,
)

private fun uuidOf(text: String): UUID =
    try {
        UUID.fromString(text)
    } catch (_: IllegalArgumentException) {
        throw ChatFileFormatException("'$text' is not an id")
    }

/**
 * Swift's ISO-8601 strategy reads `Z`, an offset, and fractional seconds, so all three read here
 * too and a file written by the phone stays readable on Android. A bare date-time with no zone is
 * not something Swift writes; it is treated as UTC rather than rejected.
 */
private fun instantOf(text: String): Instant {
    val trimmed = text.trim()
    try {
        return Instant.parse(trimmed)
    } catch (_: Exception) {
    }
    try {
        return OffsetDateTime.parse(trimmed).toInstant()
    } catch (_: Exception) {
    }
    try {
        return LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC)
    } catch (_: Exception) {
        throw ChatFileFormatException("'$text' is not an ISO-8601 date")
    }
}

/**
 * Swift wrote with `.atomic`; a half-written file would look like a garbled history.
 *
 * This goes through `java.io.File` rather than `java.nio.file.Files` on purpose: Android's
 * runtime is not the desktop JDK, and `Files.writeString`/`Files.readString` -- Java 11 methods
 * -- simply do not exist there, so a desktop-only call crashes the moment the app saves its
 * first chat on a phone.
 */
private fun writeAtomically(file: Path, text: String) {
    val target = file.toFile()
    val directory = target.parentFile ?: File(".")
    if (!directory.isDirectory && !directory.mkdirs()) {
        throw java.io.IOException("cannot create ${directory.absolutePath}")
    }
    val prefix = target.name.ifEmpty { "lisu" }.padEnd(3, '_')
    val temporary = File.createTempFile(prefix, ".tmp", directory)
    try {
        temporary.writeBytes(text.toByteArray(Charsets.UTF_8))
        // Renaming inside one directory is the atomic step; it fails only when the two paths
        // are on different filesystems, which is what a private temp directory never is.
        if (!temporary.renameTo(target)) {
            temporary.copyTo(target, overwrite = true)
        }
    } finally {
        if (temporary.exists() && !temporary.delete()) {
            temporary.deleteOnExit()
        }
    }
}

/** Read the whole transcript file as UTF-8, for the same reason `writeAtomically` avoids `Files`. */
private fun readTranscriptFile(file: Path): String = file.toFile().readBytes().toString(Charsets.UTF_8)
