package io.github.novakr12.diascope

import android.content.Context
import androidx.core.content.edit

private const val FAVORITES = "favorites"
private const val STARRED = "starred"

class FavoritesStore(context: Context) {
    private val preferences = context.getSharedPreferences(FAVORITES, Context.MODE_PRIVATE)

    fun isStarred(id: String): Boolean = id in read()

    fun toggle(id: String): Boolean {
        val ids = read().toMutableSet()
        val starred = if (ids.remove(id)) false else ids.add(id)
        preferences.edit { putStringSet(STARRED, ids) }
        return starred
    }

    fun all(): Set<String> = read()

    private fun read(): Set<String> = preferences.getStringSet(STARRED, emptySet()).orEmpty().toSet()
}
