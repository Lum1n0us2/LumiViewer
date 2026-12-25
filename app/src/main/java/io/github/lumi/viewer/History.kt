package io.github.lumi.viewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

internal data class Recent(
    val uri: Uri,
    val name: String,
    val format: String,
    val index: Int,
    val count: Int,
    val scroll: Float,
    val folder: Uri? = null,
    val zipId: String? = null
)

internal class History(private val context: Context) {
    fun list(): List<Recent> {
        val array = JSONArray(context.settings.getString("history", "[]"))
        return List(array.length()) { i ->
            val item = array.getJSONObject(i)
            Recent(Uri.parse(item.getString("uri")), item.getString("name"), item.getString("format"),
                item.getInt("index"), item.getInt("count"), item.getDouble("scroll").toFloat(),
                item.optString("folder").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                item.optString("zipId").takeIf { it.isNotEmpty() })
        }
    }

    fun remember(item: Recent) = synchronized(context.settings) {
        val others = list().filterNot { it.uri == item.uri }
        save(listOf(item) + others.take(19))
        others.drop(19).forEach { release(it.uri) }
    }

    fun remove(uri: Uri) = synchronized(context.settings) {
        save(list().filterNot { it.uri == uri })
        release(uri)
    }

    private fun release(uri: Uri) {
        if (uri.scheme != "content" || android.provider.DocumentsContract.isTreeUri(uri)) return
        try {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // An external file manager may have granted temporary access only.
        }
    }

    private fun save(items: List<Recent>) {
        val array = JSONArray()
        for (item in items) {
            array.put(JSONObject().put("uri", item.uri).put("name", item.name)
                .put("format", item.format).put("index", item.index).put("count", item.count)
                .put("folder", item.folder?.toString())
                .put("zipId", item.zipId)
                .put("scroll", item.scroll.toDouble()))
        }
        context.settings.edit().putString("history", array.toString()).apply()
    }
}
