package dev.siga.lisuapp

import android.content.Context
import android.content.SharedPreferences
import dev.siga.lisukit.AppTheme
import dev.siga.lisukit.ChatStore
import dev.siga.lisukit.ContributorName
import dev.siga.lisukit.KeyValueStorage
import dev.siga.lisukit.SuggestionTextTransport
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The app's own key-value store: `SharedPreferences` behind LisuKit's [KeyValueStorage].
 *
 * iOS kept the two settings this app has (`contributorName`, `lisu.theme`) in `UserDefaults`, and
 * [ContributorName] in LisuKit was ported against an interface precisely so the app could decide.
 * Keeping the keys rather than inventing new ones is the point: the same two names, read the same
 * way, are what makes one copy of a value rather than two that can disagree.
 */
class PreferencesStorage(context: Context) : KeyValueStorage {

    private val preferences: SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putString(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        preferences.edit().remove(key).apply()
    }

    companion object {
        /**
         * One file for the app's settings, which is what iOS's `UserDefaults.standard` was.
         *
         * `CorrectionSheet.kt` opens the same file under the same name, so the contributor name
         * Settings edits and the name a correction is sent with are one value -- two files with the
         * same key would be two settings that can disagree, which is the failure the iOS
         * `@AppStorage` binding avoids.
         */
        const val FILE = "lisu.settings"
    }
}

/**
 * Where the app keeps things, in one place.
 *
 * Three answers: the settings keys, the sessions file, and the transport a correction travels on.
 * The sessions file is `context.filesDir/sessions.json` because LisuKit's default points at
 * `~/Library/Application Support`, which is a Mac path and nothing on this platform.
 */
object AppStorage {

    fun keyValue(context: Context): KeyValueStorage = PreferencesStorage(context)

    /** The transcripts file. Same name and format as the phone's, so a file is a file. */
    fun sessionsFile(context: Context): Path = Paths.get(context.filesDir.absolutePath, "sessions.json")

    fun chatStore(context: Context): ChatStore = ChatStore(sessionsFile(context))

    /** The suggestion queue's HTTP client, as [dev.siga.lisukit.SuggestionService] expects it. */
    fun suggestionTransport(): SuggestionTextTransport = OkHttpSuggestionTransport()

    /** The name a correction is signed with. Empty when nobody has sent one on this phone. */
    fun contributorName(storage: KeyValueStorage): String = ContributorName.stored(storage)

    /**
     * The saved theme. iOS read this with `@AppStorage(AppTheme.storageKey)` and a default of
     * `classic`; an absent key reads back as Classic through [AppTheme.named] the same way.
     */
    fun savedTheme(storage: KeyValueStorage): AppTheme = AppTheme.named(storage.getString(AppTheme.storageKey))

    /** What Settings writes. The raw values are the storage's spelling, kept as LisuKit declares them. */
    fun saveTheme(storage: KeyValueStorage, theme: AppTheme) {
        storage.putString(AppTheme.storageKey, theme.rawValue)
    }

    /**
     * The shipped graphs' precision, read straight out of `model-manifest.json`.
     *
     * [ModelManifest] does not carry the key -- its own class lists the fields the loader needs --
     * and Settings and the self-test both have to say what precision the phone is running, so it is
     * read here rather than by widening a class in another agent's file.
     */
    fun quantization(context: Context): String? =
        runCatching {
            val text = context.assets.open(ModelAssets.MANIFEST).bufferedReader().use { it.readText() }
            Json.parseToJsonElement(text).jsonObject["quantization"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
}
