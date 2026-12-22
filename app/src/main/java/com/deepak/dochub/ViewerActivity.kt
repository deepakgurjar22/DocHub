package com.deepak.dochub

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.deepak.dochub.data.DocumentStore
import com.deepak.dochub.office.CellPos
import com.deepak.dochub.office.XlsxEngine
import com.deepak.dochub.ui.DocHubTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

/** Read-only viewer: never writes to the opened file. */
class ViewerActivity : ComponentActivity() {
    private val pdfLock = Any()
    private var pdf: PdfRenderer? = null
    private var pdfFile: File? = null

    private sealed interface Content {
        object Loading : Content
        data class Pdf(val pages: Int) : Content
        data class Web(val type: String, val bytes: ByteArray) : Content
        data class Html(val html: String) : Content
        data class Failed(val reason: String) : Content
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        val name = intent.getStringExtra(DocumentStore.EXTRA_DOC_NAME)
            ?: DocumentStore.queryDisplayName(this, uri)
        val ext = (intent.getStringExtra(DocumentStore.EXTRA_DOC_EXT)
            ?: name.substringAfterLast('.', "")).lowercase()

        setContent {
            DocHubTheme {
                var content by remember { mutableStateOf<Content>(Content.Loading) }
                var zoom by remember { mutableFloatStateOf(1f) }
                LaunchedEffect(uri) {
                    content = withContext(Dispatchers.IO) { load(uri, ext) }
                }
                Scaffold(
                    containerColor = Color(0xFFE2E8F0),
                    topBar = {
                        TopAppBar(
                            title = { Text(name, maxLines = 1, fontSize = 15.sp) },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                                }
                            },
                            actions = {
                                if (content is Content.Pdf) {
                                    IconButton(onClick = { zoom = (zoom - 0.5f).coerceAtLeast(1f) }) {
                                        Icon(Icons.Default.ZoomOut, "Zoom out")
                                    }
                                    IconButton(onClick = { zoom = (zoom + 0.5f).coerceAtMost(3f) }) {
                                        Icon(Icons.Default.ZoomIn, "Zoom in")
                                    }
                                }
                                IconButton(onClick = { DocumentStore.openExternal(this@ViewerActivity, uri, ext) }) {
                                    Icon(Icons.Default.OpenInNew, "Open with another app")
                                }
                            }
                        )
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                        when (val c = content) {
                            Content.Loading -> CircularProgressIndicator()
                            is Content.Failed -> Text(c.reason, Modifier.padding(32.dp))
                            is Content.Pdf -> PdfPages(c.pages, zoom)
                            is Content.Web -> WebPage { showDocument(it, c.type, c.bytes) }
                            is Content.Html -> WebPage {
                                it.settings.javaScriptEnabled = false
                                it.loadDataWithBaseURL(null, c.html, "text/html", "utf-8", null)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun load(uri: Uri, ext: String): Content = try {
        when (ext) {
            "pdf" -> {
                val tmp = File.createTempFile("view_", ".pdf", cacheDir)
                pdfFile = tmp
                tmp.writeBytes(DocumentStore.readBytes(this, uri))
                val renderer = PdfRenderer(ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY))
                synchronized(pdfLock) { pdf = renderer }
                Content.Pdf(renderer.pageCount)
            }
            "docx", "pptx", "txt" -> Content.Web(ext, DocumentStore.readBytes(this, uri))
            "xlsx" -> Content.Html(sheetsHtml(XlsxEngine.read(DocumentStore.readBytes(this, uri))))
            "csv" -> Content.Html(sheetsHtml(XlsxEngine.readCsv(DocumentStore.readBytes(this, uri))))
            else -> Content.Failed("Old .$ext files can't be shown here. Use the button at the top right to open it in another app.")
        }
    } catch (e: SecurityException) {
        Content.Failed("DocHub no longer has permission for this file. Remove it from the list and import it again.")
    } catch (e: OutOfMemoryError) {
        Content.Failed("This file is too large for this phone.")
    } catch (e: Exception) {
        Content.Failed("Could not open this file: ${e.message}")
    }

    private fun sheetsHtml(wb: com.deepak.dochub.office.SpreadsheetWorkbook): String = buildString {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        append("<html><head><meta name='viewport' content='width=device-width, initial-scale=1'><style>")
        append("body{font-family:sans-serif;margin:8px}table{border-collapse:collapse;background:#fff;margin-bottom:20px}")
        append("td,th{border:1px solid #cbd5e1;padding:4px 8px;font-size:13px;white-space:nowrap}th{background:#f1f5f9}")
        append("</style></head><body>")
        for (sheet in wb.sheets) {
            val lastRow = sheet.cells.keys.maxOfOrNull { it.row } ?: -1
            val lastCol = sheet.cells.keys.maxOfOrNull { it.col } ?: -1
            val rows = minOf(lastRow, 1999)
            val cols = minOf(lastCol, 99)
            append("<h3>").append(esc(sheet.name)).append("</h3><table><tr><th></th>")
            for (c in 0..cols) append("<th>").append(XlsxEngine.colIndexToLetters(c)).append("</th>")
            append("</tr>")
            for (r in 0..rows) {
                append("<tr><th>").append(r + 1).append("</th>")
                for (c in 0..cols) append("<td>").append(esc(sheet.displayValue(CellPos(r, c)))).append("</td>")
                append("</tr>")
            }
            append("</table>")
            if (lastRow > rows || lastCol > cols) append("<p>Large sheet: only the first 2000 rows and 100 columns are shown.</p>")
        }
        append("</body></html>")
    }

    @Composable
    private fun WebPage(setup: (WebView) -> Unit) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.useWideViewPort = true
                    setup(this)
                }
            },
            onRelease = { it.destroy() }
        )
    }

    /** Serves the bundled viewer and the document from memory. Nothing goes to the internet. */
    private fun showDocument(web: WebView, type: String, bytes: ByteArray) {
        web.settings.javaScriptEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val path = request.url.path.orEmpty().removePrefix("/")
                if (request.url.host == HOST) {
                    if (path == "doc") {
                        return WebResourceResponse("application/octet-stream", null, ByteArrayInputStream(bytes))
                    }
                    if (path in ASSETS) {
                        val mime = if (path.endsWith(".html")) "text/html" else "application/javascript"
                        return WebResourceResponse(mime, "utf-8", assets.open("viewer/$path"))
                    }
                }
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
        }
        web.loadUrl("https://$HOST/viewer.html?type=$type")
    }

    @Composable
    private fun PdfPages(count: Int, zoom: Float) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth * zoom
            val px = with(LocalDensity.current) { width.roundToPx() }.coerceIn(1, 2200)
            Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                LazyColumn(Modifier.width(width).fillMaxHeight()) {
                    // Only the pages on screen are rendered, so long PDFs don't run out of memory.
                    items(count) { index ->
                        val bitmap by produceState<Bitmap?>(null, index, px) {
                            value = withContext(Dispatchers.IO) { renderPage(index, px) }
                        }
                        val bmp = bitmap
                        if (bmp == null) {
                            Box(Modifier.fillMaxWidth().aspectRatio(0.707f).padding(4.dp).background(Color.White))
                        } else {
                            Image(
                                bmp.asImageBitmap(),
                                contentDescription = "Page ${index + 1}",
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth().padding(4.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun renderPage(index: Int, width: Int): Bitmap? = synchronized(pdfLock) {
        val renderer = pdf
        if (renderer == null) null else try {
            renderer.openPage(index).use { page ->
                val height = (width.toLong() * page.height / page.width).toInt().coerceIn(1, 6000)
                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun onDestroy() {
        synchronized(pdfLock) {
            try { pdf?.close() } catch (_: Exception) {}
            pdf = null
        }
        pdfFile?.delete()
        super.onDestroy()
    }

    private companion object {
        const val HOST = "viewer.dochub.invalid"
        val ASSETS = setOf("viewer.html", "jszip.min.js", "docx-preview.min.js", "pptx-preview.umd.js")
    }
}
