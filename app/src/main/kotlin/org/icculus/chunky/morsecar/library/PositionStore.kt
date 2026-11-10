package org.icculus.chunky.morsecar.library

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException

/**
 * Where you are in a book, as an offset into its raw text (so it survives speed
 * changes).
 *
 * [textHash] identifies the text the offset was taken in. A file can be edited
 * or replaced behind a URI, and length alone doesn't catch that, so an offset
 * from different text has to be discarded rather than resumed at. Positions
 * saved before this existed have [UNKNOWN_HASH] and are trusted.
 */
data class SavedPosition(val rawOffset: Int, val rawLength: Int, val textHash: Int = UNKNOWN_HASH) {
    val fraction: Float get() = if (rawLength <= 0) 0f else (rawOffset.toFloat() / rawLength).coerceIn(0f, 1f)

    /** Whether this position was taken in [raw], so resuming there is meaningful. */
    fun matches(raw: String): Boolean =
        textHash == UNKNOWN_HASH || textHash == hashOf(raw)

    companion object {
        /** Saved before text was fingerprinted; no reason to distrust it. */
        const val UNKNOWN_HASH = 0

        /**
         * `String.hashCode` is specified exactly, so this is stable across runs
         * and devices, and cached after the first call.
         */
        fun hashOf(raw: String): Int = raw.hashCode().let { if (it == UNKNOWN_HASH) 1 else it }
    }
}

data class RecentBook(val uri: String, val title: String, val position: SavedPosition, val lastPlayedMs: Long)

/** Per-book positions, keyed by document URI, plus which book was playing last. */
class PositionStore(private val store: DataStore<Preferences>) {
    /** A read-only view, for looking up many books at once. */
    class Snapshot internal constructor(private val prefs: Preferences) {
        fun position(uri: String): SavedPosition? {
            val offset = prefs[offsetKey(uri)] ?: return null
            return SavedPosition(
                offset,
                prefs[lengthKey(uri)] ?: 0,
                prefs[hashKey(uri)] ?: SavedPosition.UNKNOWN_HASH,
            )
        }

        fun title(uri: String): String? = prefs[titleKey(uri)]

        val currentBook: String? get() = prefs[CURRENT_BOOK]

        fun recent(limit: Int): List<RecentBook> = prefs.asMap().keys
            .map { it.name }
            .filter { it.startsWith(PLAYED_PREFIX) }
            .map { it.removePrefix(PLAYED_PREFIX) }
            .mapNotNull { uri ->
                val position = position(uri) ?: return@mapNotNull null
                RecentBook(uri, title(uri) ?: "Unknown book", position, prefs[playedKey(uri)] ?: 0)
            }
            .sortedByDescending { it.lastPlayedMs }
            .take(limit)
    }

    suspend fun snapshot(): Snapshot = Snapshot(
        store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first(),
    )

    suspend fun save(uri: String, title: String, position: SavedPosition) {
        store.edit {
            it[offsetKey(uri)] = position.rawOffset
            it[lengthKey(uri)] = position.rawLength
            it[hashKey(uri)] = position.textHash
            it[titleKey(uri)] = title
            it[playedKey(uri)] = System.currentTimeMillis()
            it[CURRENT_BOOK] = uri
            it.evictBeyond(MAX_BOOKS, keep = uri)
        }
    }

    /**
     * Drops the least recently played books once more than [limit] are stored.
     *
     * Preferences DataStore rewrites the whole file on every edit, and the player
     * saves every few seconds, so without this the file only ever grows.
     */
    private fun MutablePreferences.evictBeyond(limit: Int, keep: String) {
        val played = asMap().keys
            .map { it.name }
            .filter { it.startsWith(PLAYED_PREFIX) }
            .map { it.removePrefix(PLAYED_PREFIX) }
        if (played.size <= limit) return
        played.filter { it != keep }
            .sortedBy { this[playedKey(it)] ?: 0 }
            .take(played.size - limit)
            .forEach { uri ->
                remove(offsetKey(uri))
                remove(lengthKey(uri))
                remove(hashKey(uri))
                remove(titleKey(uri))
                remove(playedKey(uri))
            }
    }

    private companion object {
        const val PLAYED_PREFIX = "played|"
        /** Far more books than anyone has on the go, but bounded. */
        const val MAX_BOOKS = 200
        val CURRENT_BOOK = stringPreferencesKey("current_book")

        fun offsetKey(uri: String) = intPreferencesKey("offset|$uri")
        fun hashKey(uri: String) = intPreferencesKey("hash|$uri")
        fun lengthKey(uri: String) = intPreferencesKey("length|$uri")
        fun titleKey(uri: String) = stringPreferencesKey("title|$uri")
        fun playedKey(uri: String) = longPreferencesKey("$PLAYED_PREFIX$uri")
    }
}
