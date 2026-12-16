package com.tuananh.quickpdf.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject

data class DocEntry(
    val uriString: String,
    val name: String,
    val ext: String,
    val sizeBytes: Long,
    val lastOpenedMs: Long
) {
    val uri: Uri get() = Uri.parse(uriString)

    val category: String
        get() = when (ext.lowercase()) {
            "pdf" -> "PDF"
            "doc", "docx" -> "Word"
            "xls", "xlsx", "csv", "tsv" -> "Excel"
            "ppt", "pptx" -> "PPT"
            else -> "Text"
        }

    fun readableSize(): String = when {
        sizeBytes <= 0L -> ""
        sizeBytes < 1024L -> "$sizeBytes B"
        sizeBytes < 1024L * 1024L -> "${sizeBytes / 1024L} KB"
        else -> String.format("%.1f MB", sizeBytes / (1024f * 1024f))
    }
}

/**
 * Persistent Recent & Opened Documents library backed by SharedPreferences + SAF persistable URIs.
 */
object DocumentRepository {

    private const val PREFS = "quickpdf_doc_library"
    private const val KEY_DOCS = "recent_docs_v3"

    fun list(context: Context): MutableList<DocEntry> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_DOCS, "[]") ?: "[]"
        val out = mutableListOf<DocEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    DocEntry(
                        uriString = o.getString("uri"),
                        name = o.getString("name"),
                        ext = o.optString("ext", ""),
                        sizeBytes = o.optLong("size", 0L),
                        lastOpenedMs = o.optLong("time", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out.sortedByDescending { it.lastOpenedMs }.toMutableList()
    }

    fun recordOpened(context: Context, uri: Uri): DocEntry {
        var name = "TaiLieu"
        var size = 0L
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) name = c.getString(nIdx) ?: name
                    if (sIdx >= 0) size = c.getLong(sIdx)
                }
            }
        } catch (_: Exception) {
            name = uri.lastPathSegment?.substringAfterLast('/') ?: name
        }

        val ext = name.substringAfterLast('.', "").lowercase()
        val entry = DocEntry(
            uriString = uri.toString(),
            name = name,
            ext = ext,
            sizeBytes = size,
            lastOpenedMs = System.currentTimeMillis()
        )

        val current = list(context).filter { it.uriString != entry.uriString }.toMutableList()
        current.add(0, entry)
        save(context, current.take(40))
        return entry
    }

    fun remove(context: Context, uriString: String) {
        val updated = list(context).filter { it.uriString != uriString }
        save(context, updated)
    }

    private fun save(context: Context, items: List<DocEntry>) {
        val arr = JSONArray()
        items.forEach { e ->
            arr.put(JSONObject().apply {
                put("uri", e.uriString)
                put("name", e.name)
                put("ext", e.ext)
                put("size", e.sizeBytes)
                put("time", e.lastOpenedMs)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DOCS, arr.toString())
            .apply()
    }
}
