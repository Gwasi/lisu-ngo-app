package dev.siga.lisukit

/**
 * The reviewer's name, kept on this phone so it is typed once.
 *
 * The suggestion API takes a `contributor` and does not require one; the app had never sent
 * it, so a reviewer who wanted credit for a correction typed their name into every sheet.
 * One key holds it, read by the correction sheet and by Settings, so there is no second copy
 * that could disagree with the first. It is written when a correction is submitted, not on
 * every keystroke, which is what "once it's submitted" asks for.
 *
 * The API caps a contributor at 100 characters ([SuggestionService.contributorLimit]); that
 * is checked in the sheet before Send, and again in LisuKit before the request leaves.
 *
 * iOS kept this in `UserDefaults`, which has no JVM counterpart, so the store is an interface:
 * the Android app backs it with `SharedPreferences` (`context.getSharedPreferences(...)` or
 * DataStore) and nothing here knows about either.
 */
interface KeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

object ContributorName {
    const val storageKey = "contributorName"

    /** The name as stored, trimmed. Empty when nobody has submitted one on this phone yet. */
    fun stored(storage: KeyValueStorage): String =
        Whitespace.trim(storage.getString(storageKey) ?: "")

    /**
     * Remembers `name` for the next correction. An empty name removes it rather than storing
     * a blank, so Settings can say "no name saved" truthfully.
     */
    fun store(name: String, storage: KeyValueStorage) {
        val trimmed = Whitespace.trim(name)
        if (trimmed.isEmpty()) {
            storage.remove(storageKey)
        } else {
            storage.putString(storageKey, trimmed)
        }
    }
}
