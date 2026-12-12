package com.volna.music.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** История поисковых запросов (только локально). */
interface SearchHistoryStore {
    val queries: Flow<List<String>>
    suspend fun add(query: String)
    suspend fun remove(query: String)
    suspend fun clear()
}

class SearchHistoryStoreImpl(private val store: DataStore<Preferences>) : SearchHistoryStore {
    private val key = stringPreferencesKey("search_history")

    override val queries: Flow<List<String>> = store.data.catch { emit(emptyPreferences()) }.map { decode(it[key]) }

    override suspend fun add(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        store.edit { p -> p[key] = encode(listOf(q) + decode(p[key]).filterNot { it.equals(q, true) }) }
    }

    override suspend fun remove(query: String) {
        store.edit { p -> p[key] = encode(decode(p[key]).filterNot { it == query }) }
    }

    override suspend fun clear() {
        store.edit { it.remove(key) }
    }

    private fun decode(raw: String?): List<String> =
        raw?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    private fun encode(list: List<String>): String = list.take(MAX).joinToString("\n")

    private companion object { const val MAX = 15 }
}
