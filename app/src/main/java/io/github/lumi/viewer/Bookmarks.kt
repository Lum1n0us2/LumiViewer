package io.github.lumi.viewer

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// The stored source is independent of the viewer's sort order. For text,
// leaf and percent describe the original layout, while the anchor follows
// the actual content across font, column and reading-mode changes.
internal data class Bookmark(
    val source: Int,
    val zipId: String? = null,
    val image: Uri? = null,
    val anchor: TextAnchor? = null,
    val leaf: Int = 0,
    val percent: Int? = null
) {
    fun samePosition(other: Bookmark): Boolean = when {
        image != null || other.image != null -> image == other.image
        zipId != null || other.zipId != null -> zipId == other.zipId
        else -> source == other.source && anchor == other.anchor
    }

    fun target(document: Document): Int? = if (document.reading != null)
        source.takeIf { anchor != null && it in 0 until document.count }
    else document.bookmarkIndex(source, zipId, image)
}

// One key per book, independent of the bounded recent-files list. A group
// of sibling images belongs to the folder regardless of which image opened it.
internal class Bookmarks(context: Context, uri: Uri, folder: Boolean = false) {
    private val prefs = context.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)
    private val key = if (folder) "folder/$uri" else "file/$uri"

    fun list(): List<Bookmark> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        val items = try { JSONArray(raw) } catch (_: JSONException) { return emptyList() }
        return buildList {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val source = item.optInt("source", -1)
                if (source < 0) continue
                val anchor = item.optInt("offset", -1).takeIf { it >= 0 }?.let {
                    TextAnchor(it, item.optInt("inset", 0))
                }
                add(Bookmark(source,
                    item.optString("zipId").takeIf { it.isNotEmpty() },
                    item.optString("image").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    anchor, item.optInt("leaf", 0),
                    item.optInt("percent", -1).takeIf { it in 0..100 }))
            }
        }
    }

    fun add(mark: Bookmark) = synchronized(prefs) {
        val items = list()
        if (items.none(mark::samePosition)) save(items + mark)
    }

    fun remove(mark: Bookmark) = synchronized(prefs) {
        save(list().filterNot(mark::samePosition))
    }

    private fun save(items: List<Bookmark>) {
        if (items.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val data = JSONArray()
        for (mark in items) {
            data.put(JSONObject().put("source", mark.source).put("zipId", mark.zipId)
                .put("image", mark.image?.toString()).put("offset", mark.anchor?.offset)
                .put("inset", mark.anchor?.inset).put("leaf", mark.leaf).put("percent", mark.percent))
        }
        prefs.edit().putString(key, data.toString()).apply()
    }
}
