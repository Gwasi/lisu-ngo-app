package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The stored contributor name.
 *
 * iOS had this as a one-key `UserDefaults` read, so the tests here are the ones that keep the
 * storage contract honest on Android: trimming on read as well as on write, and an empty name
 * removing the key rather than leaving a blank behind, which is what lets Settings say
 * "no name saved" truthfully.
 */
class ContributorNameTest {
    /** Stands in for the app's SharedPreferences: a map, and nothing else. */
    private class FakeStorage : KeyValueStorage {
        val values = mutableMapOf<String, String>()
        var removes = 0

        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            removes += 1
            values.remove(key)
        }
    }

    @Test
    fun nothingStoredReadsAsEmpty() {
        assertEquals("", ContributorName.stored(FakeStorage()))
    }

    @Test
    fun aStoredNameIsReadBackTrimmed() {
        val storage = FakeStorage()
        ContributorName.store("  Gwa Si  ", storage)
        assertEquals("Gwa Si", storage.values[ContributorName.storageKey])
        assertEquals("Gwa Si", ContributorName.stored(storage))
    }

    /**
     * The trim is the Unicode one, so a name typed out of a chat transcript with a no-break
     * space in front of it still reads back as the name, the way iOS trimmed it.
     */
    @Test
    fun whitespaceTheJvmWouldKeepIsTrimmed() {
        val storage = FakeStorage()
        ContributorName.store(" Gwa Si ", storage)
        assertEquals("Gwa Si", ContributorName.stored(storage))
    }

    /** An empty name removes the key, so Settings' "no name saved" stays true. */
    @Test
    fun anEmptyNameRemovesTheKeyRatherThanStoringABlank() {
        val storage = FakeStorage()
        ContributorName.store("Gwa Si", storage)
        ContributorName.store("   ", storage)
        assertEquals(null, storage.values[ContributorName.storageKey])
        assertEquals(1, storage.removes)
        assertEquals("", ContributorName.stored(storage))
    }

    @Test
    fun theKeyIsTheOneIOSUsed() {
        // Both platforms write the same key, so a name set on one phone is readable by the
        // other when its data moves. Changing it silently orphans what is already stored.
        assertEquals("contributorName", ContributorName.storageKey)
    }
}
