package com.deepak.dochub.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DocItem(
    val uriString: String,
    val name: String,
    val ext: String,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val uri: Uri get() = Uri.parse(uriString)
}

object DocumentStore {
    private const val PREFS = "dochub_prefs"
    private const val KEY_DOCS = "recent_docs_v2"
    const val EXTRA_DOC_NAME = "extra_doc_name"
    const val EXTRA_DOC_EXT = "extra_doc_ext"

    fun documentsDir(context: Context): File =
        File(context.filesDir, "documents").apply { if (!exists()) mkdirs() }

    fun shareCacheDir(context: Context): File =
        File(context.cacheDir, "shared").apply { if (!exists()) mkdirs() }

    fun loadDocs(context: Context): List<DocItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DOCS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        DocItem(
                            uriString = o.getString("uri"),
                            name = o.getString("name"),
                            ext = o.getString("ext"),
                            updatedAt = o.optLong("updatedAt", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.updatedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveDocs(context: Context, docs: List<DocItem>) {
        val arr = JSONArray()
        docs.forEach { d ->
            arr.put(
                JSONObject()
                    .put("uri", d.uriString)
                    .put("name", d.name)
                    .put("ext", d.ext)
                    .put("updatedAt", d.updatedAt)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DOCS, arr.toString())
            .apply()
    }

    fun upsertDoc(context: Context, item: DocItem): List<DocItem> {
        val current = loadDocs(context).toMutableList()
        current.removeAll { it.uriString == item.uriString }
        current.add(0, item.copy(updatedAt = System.currentTimeMillis()))
        saveDocs(context, current)
        return current
    }

    fun removeDoc(context: Context, uriString: String): List<DocItem> {
        val current = loadDocs(context).filterNot { it.uriString == uriString }
        saveDocs(context, current)
        return current
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = c.getString(idx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Document"
    }

    fun mimeFor(ext: String): String = when (ext.lowercase()) {
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "csv" -> "text/csv"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        else -> "*/*"
    }

    fun categoryOf(ext: String): String = when (ext.lowercase()) {
        "doc", "docx", "txt" -> "Word"
        "xls", "xlsx", "csv" -> "Excel"
        "ppt", "pptx" -> "PowerPoint"
        "pdf" -> "PDF"
        else -> "Other"
    }

    fun readBytes(context: Context, uri: Uri): ByteArray {
        if (uri.scheme == "file") {
            return File(requireNotNull(uri.path)).readBytes()
        }
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot open document stream.")
    }

    fun writeBytes(context: Context, uri: Uri, bytes: ByteArray): Boolean {
        return try {
            if (uri.scheme == "file") {
                val file = File(requireNotNull(uri.path))
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
                true
            } else {
                context.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(bytes)
                    it.flush()
                } ?: context.contentResolver.openOutputStream(uri)?.use {
                    it.write(bytes)
                    it.flush()
                } ?: return false
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun createLocalFile(context: Context, fileName: String, bytes: ByteArray): DocItem {
        val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "document" }
        val file = uniqueFile(documentsDir(context), safeName)
        file.writeBytes(bytes)
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val item = DocItem(uriString = uri.toString(), name = file.name, ext = ext)
        upsertDoc(context, item)
        return item
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.')
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    fun shareBytes(context: Context, fileName: String, ext: String, bytes: ByteArray) {
        val safe = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "document.$ext" }
        val file = File(shareCacheDir(context), safe)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeFor(ext)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share $safe"))
    }

    fun openExternal(context: Context, uri: Uri, ext: String) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeFor(ext))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Exception) {}
    }

    fun saveSignaturePng(context: Context, pngBytes: ByteArray) {
        File(context.filesDir, "saved_signature.png").writeBytes(pngBytes)
    }

    fun loadSignaturePng(context: Context): ByteArray? {
        val f = File(context.filesDir, "saved_signature.png")
        return if (f.exists()) f.readBytes() else null
    }
}
