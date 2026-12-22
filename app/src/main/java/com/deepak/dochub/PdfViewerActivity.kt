package com.deepak.dochub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.lifecycleScope
import com.deepak.dochub.data.DocItem
import com.deepak.dochub.data.DocumentStore
import com.deepak.dochub.pdf.*
import com.deepak.dochub.ui.DocColors
import com.deepak.dochub.ui.DocHubTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

private enum class PdfTool(val label: String) {
    VIEW("View"),
    HIGHLIGHT("Highlight"),
    DRAW("Draw"),
    TEXT("Text"),
    SIGN("Sign")
}

class PdfViewerActivity : ComponentActivity() {
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var tempFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = intent.data
        val docName = intent.getStringExtra(DocumentStore.EXTRA_DOC_NAME)
            ?: uri?.let { DocumentStore.queryDisplayName(this, it) }
            ?: "Document.pdf"

        if (uri == null) {
            setContent {
                DocHubTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No PDF selected.")
                    }
                }
            }
            return
        }

        setContent {
            DocHubTheme {
                PdfStudioScreen(
                    uri = uri,
                    docName = docName,
                    onClose = { finish() },
                    loadPdf = {
                        withContext(Dispatchers.IO) {
                            val rawBytes = DocumentStore.readBytes(this@PdfViewerActivity, uri)
                            val tmp = File.createTempFile("dochub_pdf_", ".pdf", cacheDir)
                            tmp.writeBytes(rawBytes)
                            tempFile = tmp
                            val fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                            val r = PdfRenderer(fd)
                            descriptor = fd
                            renderer = r
                            val bitmaps = mutableListOf<Bitmap>()
                            // Share a memory budget between all pages so long PDFs don't crash.
                            val budget = Runtime.getRuntime().maxMemory() / 3 / 4 / r.pageCount.coerceAtLeast(1)
                            val pageWidth = kotlin.math.sqrt(budget / 1.42).toInt().coerceIn(500, 1200)
                            for (i in 0 until r.pageCount) {
                                val page = r.openPage(i)
                                val w = pageWidth
                                val h = (w.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmaps.add(bmp)
                                page.close()
                            }
                            rawBytes to bitmaps
                        }
                    },
                    onSaveInPlace = { dest, bytes ->
                        withContext(Dispatchers.IO) {
                            DocumentStore.writeBytes(this@PdfViewerActivity, dest, bytes)
                        }
                    },
                    onShare = { name, bytes ->
                        DocumentStore.shareBytes(this@PdfViewerActivity, name, "pdf", bytes)
                    },
                    launchIo = { block -> lifecycleScope.launch { block() } }
                )
            }
        }
    }

    override fun onDestroy() {
        try { renderer?.close() } catch (_: Exception) {}
        try { descriptor?.close() } catch (_: Exception) {}
        try { tempFile?.delete() } catch (_: Exception) {}
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PdfStudioScreen(
    uri: Uri,
    docName: String,
    onClose: () -> Unit,
    loadPdf: suspend () -> Pair<ByteArray, List<Bitmap>>,
    onSaveInPlace: suspend (Uri, ByteArray) -> Boolean,
    onShare: (String, ByteArray) -> Unit,
    launchIo: (suspend () -> Unit) -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var sourceBytes by remember { mutableStateOf<ByteArray?>(null) }
    val pages = remember { mutableStateListOf<Bitmap>() }

    var activeTool by remember { mutableStateOf(PdfTool.VIEW) }
    var highlightColorArgb by remember { mutableIntStateOf(0x70FFE600) }
    var inkColorArgb by remember { mutableIntStateOf(0xFF1E3A8A.toInt()) }
    var inkWidthFraction by remember { mutableFloatStateOf(0.0048f) }

    val annotations = remember { mutableStateListOf<PdfAnnotation>() }
    var showSignDialog by remember { mutableStateOf(false) }
    var pendingTextPos by remember { mutableStateOf<Pair<Int, Pair<Float, Float>>?>(null) }
    var textNoteInput by remember { mutableStateOf("") }
    var showMoreMenu by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    val listState = rememberLazyListState()

    val currentPageIndex by remember {
        derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0)) }
    }

    val saveAsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destUri ->
        val raw = sourceBytes ?: return@rememberLauncherForActivityResult
        if (destUri != null) {
            saving = true
            launchIo {
                val exported = withContext(Dispatchers.IO) {
                    PdfAnnotator.exportAnnotatedPdf(context, raw, annotations.toList())
                }
                val ok = onSaveInPlace(destUri, exported)
                withContext(Dispatchers.Main) {
                    saving = false
                    if (ok) {
                        val savedName = DocumentStore.queryDisplayName(context, destUri)
                        DocumentStore.upsertDoc(context, DocItem(destUri.toString(), savedName, "pdf"))
                        Toast.makeText(context, "Annotated PDF saved as $savedName", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Failed to save PDF.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(uri) {
        try {
            val (bytes, bmps) = loadPdf()
            sourceBytes = bytes
            pages.clear()
            pages.addAll(bmps)
        } catch (e: Exception) {
            errorMsg = e.message ?: "Unable to display this PDF."
        } catch (_: OutOfMemoryError) {
            pages.clear()
            errorMsg = "This PDF is too large to annotate. Use View instead."
        } finally {
            loading = false
        }
    }

    fun triggerSave() {
        val raw = sourceBytes ?: return
        saving = true
        launchIo {
            val exported = withContext(Dispatchers.IO) {
                PdfAnnotator.exportAnnotatedPdf(context, raw, annotations.toList())
            }
            val ok = onSaveInPlace(uri, exported)
            withContext(Dispatchers.Main) {
                saving = false
                if (ok) {
                    sourceBytes = exported
                    Toast.makeText(context, "Saved PDF with ${annotations.size} annotation(s)", Toast.LENGTH_SHORT).show()
                } else {
                    saveAsLauncher.launch(docName.substringBeforeLast('.') + "-annotated.pdf")
                }
            }
        }
    }

    Scaffold(
        containerColor = Color(0xFFE2E8F0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = {
                    Column {
                        Text(docName, maxLines = 1, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (pages.isEmpty()) "PDF Studio"
                            else "Page ${currentPageIndex + 1}/${pages.size} · ${annotations.size} mark(s)",
                            fontSize = 11.sp,
                            color = DocColors.Muted
                        )
                    }
                },
                actions = {
                    IconButton(
                        enabled = annotations.isNotEmpty(),
                        onClick = { annotations.removeAt(annotations.lastIndex) }
                    ) { Icon(Icons.Default.Undo, "Undo") }

                    Button(
                        enabled = !saving && !loading && errorMsg == null,
                        onClick = ::triggerSave,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DocColors.Pdf),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        if (saving) CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                        else Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save", fontSize = 13.sp)
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Save As Copy…") },
                                leadingIcon = { Icon(Icons.Default.SaveAs, null) },
                                onClick = {
                                    showMoreMenu = false
                                    saveAsLauncher.launch(docName.substringBeforeLast('.') + "-annotated.pdf")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Share Annotated PDF") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    showMoreMenu = false
                                    val raw = sourceBytes ?: return@DropdownMenuItem
                                    saving = true
                                    launchIo {
                                        val exported = withContext(Dispatchers.IO) {
                                            PdfAnnotator.exportAnnotatedPdf(context, raw, annotations.toList())
                                        }
                                        withContext(Dispatchers.Main) {
                                            saving = false
                                            onShare(docName.substringBeforeLast('.') + "-annotated.pdf", exported)
                                        }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Clear current page marks") },
                                leadingIcon = { Icon(Icons.Default.CleaningServices, null) },
                                onClick = {
                                    showMoreMenu = false
                                    annotations.removeAll { it.pageIndex == currentPageIndex }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Reset zoom") },
                                leadingIcon = { Icon(Icons.Default.ZoomOutMap, null) },
                                onClick = { showMoreMenu = false; scale = 1f }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (!loading && errorMsg == null) {
                Surface(color = Color.White, shadowElevation = 10.dp) {
                    Column(Modifier.navigationBarsPadding()) {
                        // Contextual color/thickness bar
                        if (activeTool == PdfTool.HIGHLIGHT) {
                            val hlColors = listOf(0x70FFE600, 0x704ADE80, 0x70F472B6, 0x7038BDF8, 0x70FB923C)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("Highlighter", fontSize = 11.sp, color = DocColors.Muted)
                                hlColors.forEach { argb ->
                                    Box(
                                        Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(Color(argb or (0xFF shl 24)))
                                            .border(
                                                if (highlightColorArgb == argb) 2.5.dp else 1.dp,
                                                if (highlightColorArgb == argb) Color.Black else Color.Transparent,
                                                CircleShape
                                            )
                                            .clickable { highlightColorArgb = argb }
                                    )
                                }
                            }
                            HorizontalDivider(color = DocColors.Border)
                        } else if (activeTool == PdfTool.DRAW) {
                            val drawColors = listOf(
                                0xFF1E3A8A.toInt(),
                                0xFFDC2626.toInt(),
                                0xFF16A34A.toInt(),
                                0xFF111827.toInt(),
                                0xFFEA580C.toInt()
                            )
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("Ink", fontSize = 11.sp, color = DocColors.Muted)
                                drawColors.forEach { argb ->
                                    Box(
                                        Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(Color(argb))
                                            .border(
                                                if (inkColorArgb == argb) 2.5.dp else 1.dp,
                                                if (inkColorArgb == argb) Color.White else Color.Transparent,
                                                CircleShape
                                            )
                                            .clickable { inkColorArgb = argb }
                                    )
                                }
                                VerticalDivider(Modifier.height(20.dp))
                                listOf("Fine" to 0.003f, "Med" to 0.005f, "Thick" to 0.009f).forEach { (label, w) ->
                                    FilterChip(
                                        selected = inkWidthFraction == w,
                                        onClick = { inkWidthFraction = w },
                                        label = { Text(label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            HorizontalDivider(color = DocColors.Border)
                        }

                        // Primary Tools Bar
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            PdfToolButton(Icons.Default.PanTool, "View", activeTool == PdfTool.VIEW) {
                                activeTool = PdfTool.VIEW
                            }
                            PdfToolButton(Icons.Default.BorderColor, "Highlight", activeTool == PdfTool.HIGHLIGHT) {
                                activeTool = PdfTool.HIGHLIGHT
                            }
                            PdfToolButton(Icons.Default.Draw, "Draw", activeTool == PdfTool.DRAW) {
                                activeTool = PdfTool.DRAW
                            }
                            PdfToolButton(Icons.Default.TextFields, "Text", activeTool == PdfTool.TEXT) {
                                activeTool = PdfTool.TEXT
                            }
                            PdfToolButton(Icons.Default.Gesture, "Sign", activeTool == PdfTool.SIGN) {
                                activeTool = PdfTool.SIGN
                                showSignDialog = true
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        when {
            loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = DocColors.Pdf)
                    Spacer(Modifier.height(12.dp))
                    Text("Rendering PDF pages…", color = DocColors.Muted)
                }
            }
            errorMsg != null -> Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(errorMsg!!, color = DocColors.Ink)
            }
            else -> {
                val transformState = rememberTransformableState { zoomChange, _, _ ->
                    if (activeTool == PdfTool.VIEW) {
                        scale = (scale * zoomChange).coerceIn(1f, 3.5f)
                    }
                }
                LazyColumn(
                    state = listState,
                    userScrollEnabled = activeTool == PdfTool.VIEW || activeTool == PdfTool.TEXT || activeTool == PdfTool.SIGN,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .then(if (activeTool == PdfTool.VIEW) Modifier.transformable(transformState) else Modifier)
                        .graphicsLayer { scaleX = scale; scaleY = scale },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(10.dp)
                ) {
                    itemsIndexed(pages) { pageIdx, bitmap ->
                        PdfAnnotatablePage(
                            bitmap = bitmap,
                            pageIndex = pageIdx,
                            tool = activeTool,
                            highlightColorArgb = highlightColorArgb,
                            inkColorArgb = inkColorArgb,
                            inkWidthFraction = inkWidthFraction,
                            annotations = annotations.filter { it.pageIndex == pageIdx },
                            onAddAnnotation = { ann -> annotations.add(ann) },
                            onRequestTextAt = { nx, ny ->
                                textNoteInput = ""
                                pendingTextPos = pageIdx to (nx to ny)
                            },
                            onMoveSignature = { id, dxNorm, dyNorm ->
                                val idx = annotations.indexOfFirst { it.id == id }
                                val existing = annotations.getOrNull(idx) as? SignatureAnnotation ?: return@PdfAnnotatablePage
                                val w = existing.right - existing.left
                                val h = existing.bottom - existing.top
                                val newLeft = (existing.left + dxNorm).coerceIn(0f, 1f - w)
                                val newTop = (existing.top + dyNorm).coerceIn(0f, 1f - h)
                                annotations[idx] = existing.copy(
                                    left = newLeft,
                                    top = newTop,
                                    right = newLeft + w,
                                    bottom = newTop + h
                                )
                            },
                            onResizeSignature = { id, factor ->
                                val idx = annotations.indexOfFirst { it.id == id }
                                val existing = annotations.getOrNull(idx) as? SignatureAnnotation ?: return@PdfAnnotatablePage
                                val w = (existing.right - existing.left) * factor
                                val h = (existing.bottom - existing.top) * factor
                                val clampedW = w.coerceIn(0.10f, 0.70f)
                                val ratio = clampedW / (existing.right - existing.left)
                                val newH = (existing.bottom - existing.top) * ratio
                                annotations[idx] = existing.copy(
                                    right = (existing.left + clampedW).coerceAtMost(1f),
                                    bottom = (existing.top + newH).coerceAtMost(1f)
                                )
                            },
                            onDeleteAnnotation = { id -> annotations.removeAll { it.id == id } }
                        )
                    }
                }
            }
        }
    }

    // Text Note Dialog
    pendingTextPos?.let { (pageIdx, coords) ->
        AlertDialog(
            onDismissRequest = { pendingTextPos = null },
            title = { Text("Add Text Annotation") },
            text = {
                OutlinedTextField(
                    value = textNoteInput,
                    onValueChange = { textNoteInput = it },
                    label = { Text("Note text") },
                    placeholder = { Text("e.g. Approved, Please review…") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val t = textNoteInput.trim()
                    if (t.isNotEmpty()) {
                        annotations.add(
                            TextNoteAnnotation(
                                pageIndex = pageIdx,
                                x = coords.first.coerceIn(0.02f, 0.85f),
                                y = coords.second.coerceIn(0.04f, 0.96f),
                                text = t
                            )
                        )
                    }
                    pendingTextPos = null
                }) { Text("Place") }
            },
            dismissButton = { TextButton(onClick = { pendingTextPos = null }) { Text("Cancel") } }
        )
    }

    // Signature Pad Dialog
    if (showSignDialog) {
        val savedSig = remember { DocumentStore.loadSignaturePng(context) }
        SignaturePadDialog(
            savedSignaturePng = savedSig,
            onDismiss = {
                showSignDialog = false
                activeTool = PdfTool.VIEW
            },
            onConfirm = { pngBytes ->
                DocumentStore.saveSignaturePng(context, pngBytes)
                annotations.add(
                    SignatureAnnotation(
                        pageIndex = currentPageIndex,
                        left = 0.50f,
                        top = 0.72f,
                        right = 0.88f,
                        bottom = 0.84f,
                        pngBytes = pngBytes
                    )
                )
                showSignDialog = false
                Toast.makeText(context, "Signature placed — drag it to reposition", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun PdfToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFFFEE2E2) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = if (selected) DocColors.Pdf else DocColors.Muted, modifier = Modifier.size(21.dp))
        Text(
            label,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) DocColors.Pdf else DocColors.Muted
        )
    }
}

@Composable
private fun PdfAnnotatablePage(
    bitmap: Bitmap,
    pageIndex: Int,
    tool: PdfTool,
    highlightColorArgb: Int,
    inkColorArgb: Int,
    inkWidthFraction: Float,
    annotations: List<PdfAnnotation>,
    onAddAnnotation: (PdfAnnotation) -> Unit,
    onRequestTextAt: (Float, Float) -> Unit,
    onMoveSignature: (String, Float, Float) -> Unit,
    onResizeSignature: (String, Float) -> Unit,
    onDeleteAnnotation: (String) -> Unit
) {
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
    var draftHighlight by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val draftInk = remember { mutableStateListOf<Pair<Float, Float>>() }
    val aspect = bitmap.width.toFloat() / bitmap.height.toFloat()

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White)
            .onSizeChanged { boxSize = it }
            .pointerInput(tool, highlightColorArgb, inkColorArgb, inkWidthFraction) {
                when (tool) {
                    PdfTool.HIGHLIGHT -> {
                        detectDragGestures(
                            onDragStart = { start -> draftHighlight = start to start },
                            onDrag = { change, _ ->
                                change.consume()
                                draftHighlight?.let { (s, _) -> draftHighlight = s to change.position }
                            },
                            onDragEnd = {
                                draftHighlight?.let { (s, e) ->
                                    val w = boxSize.width.coerceAtLeast(1).toFloat()
                                    val h = boxSize.height.coerceAtLeast(1).toFloat()
                                    val dx = kotlin.math.abs(e.x - s.x) / w
                                    val dy = kotlin.math.abs(e.y - s.y) / h
                                    if (dx > 0.01f && dy > 0.008f) {
                                        onAddAnnotation(
                                            HighlightAnnotation(
                                                pageIndex = pageIndex,
                                                left = (minOf(s.x, e.x) / w).coerceIn(0f, 1f),
                                                top = (minOf(s.y, e.y) / h).coerceIn(0f, 1f),
                                                right = (maxOf(s.x, e.x) / w).coerceIn(0f, 1f),
                                                bottom = (maxOf(s.y, e.y) / h).coerceIn(0f, 1f),
                                                colorArgb = highlightColorArgb
                                            )
                                        )
                                    }
                                }
                                draftHighlight = null
                            },
                            onDragCancel = { draftHighlight = null }
                        )
                    }
                    PdfTool.DRAW -> {
                        detectDragGestures(
                            onDragStart = { start ->
                                val w = boxSize.width.coerceAtLeast(1).toFloat()
                                val h = boxSize.height.coerceAtLeast(1).toFloat()
                                draftInk.clear()
                                draftInk.add((start.x / w).coerceIn(0f, 1f) to (start.y / h).coerceIn(0f, 1f))
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val w = boxSize.width.coerceAtLeast(1).toFloat()
                                val h = boxSize.height.coerceAtLeast(1).toFloat()
                                draftInk.add((change.position.x / w).coerceIn(0f, 1f) to (change.position.y / h).coerceIn(0f, 1f))
                            },
                            onDragEnd = {
                                if (draftInk.size >= 2) {
                                    onAddAnnotation(
                                        InkAnnotation(
                                            pageIndex = pageIndex,
                                            points = draftInk.toList(),
                                            colorArgb = inkColorArgb,
                                            widthFraction = inkWidthFraction
                                        )
                                    )
                                }
                                draftInk.clear()
                            },
                            onDragCancel = { draftInk.clear() }
                        )
                    }
                    PdfTool.TEXT -> {
                        detectTapGestures { offset ->
                            val w = boxSize.width.coerceAtLeast(1).toFloat()
                            val h = boxSize.height.coerceAtLeast(1).toFloat()
                            onRequestTextAt(offset.x / w, offset.y / h)
                        }
                    }
                    else -> Unit
                }
            }
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "PDF page ${pageIndex + 1}",
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )

        // Vector highlights and ink strokes overlay
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            annotations.forEach { ann ->
                when (ann) {
                    is HighlightAnnotation -> {
                        drawRect(
                            color = Color(ann.colorArgb),
                            topLeft = Offset(ann.left * w, ann.top * h),
                            size = Size((ann.right - ann.left) * w, (ann.bottom - ann.top) * h)
                        )
                    }
                    is InkAnnotation -> {
                        if (ann.points.size >= 2) {
                            val path = Path()
                            path.moveTo(ann.points.first().first * w, ann.points.first().second * h)
                            for (i in 1 until ann.points.size) {
                                path.lineTo(ann.points[i].first * w, ann.points[i].second * h)
                            }
                            drawPath(
                                path = path,
                                color = Color(ann.colorArgb),
                                style = Stroke(width = (ann.widthFraction * w).coerceAtLeast(2f), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    }
                    else -> Unit
                }
            }

            // Live draft highlight
            draftHighlight?.let { (s, e) ->
                drawRect(
                    color = Color(highlightColorArgb),
                    topLeft = Offset(minOf(s.x, e.x), minOf(s.y, e.y)),
                    size = Size(kotlin.math.abs(e.x - s.x), kotlin.math.abs(e.y - s.y))
                )
            }

            // Live draft ink
            if (draftInk.size >= 2) {
                val path = Path()
                path.moveTo(draftInk.first().first * w, draftInk.first().second * h)
                for (i in 1 until draftInk.size) {
                    path.lineTo(draftInk[i].first * w, draftInk[i].second * h)
                }
                drawPath(
                    path = path,
                    color = Color(inkColorArgb),
                    style = Stroke(width = (inkWidthFraction * w).coerceAtLeast(2f), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }

        // Text note overlays (tap X to delete)
        annotations.filterIsInstance<TextNoteAnnotation>().forEach { note ->
            val xPx = (note.x * boxSize.width).roundToInt()
            val yPx = (note.y * boxSize.height).roundToInt()
            Row(
                Modifier
                    .offset { IntOffset(xPx, (yPx - 14).coerceAtLeast(0)) }
                    .background(Color(0xF0FFFBEB), RoundedCornerShape(6.dp))
                    .border(1.dp, Color(0xFFF59E0B), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(note.text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(note.colorArgb))
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Default.Close,
                    "Remove note",
                    tint = Color(0xFF92400E),
                    modifier = Modifier.size(13.dp).clickable { onDeleteAnnotation(note.id) }
                )
            }
        }

        // Draggable / resizable signature overlays
        annotations.filterIsInstance<SignatureAnnotation>().forEach { sig ->
            val sigBmp = remember(sig.id) { BitmapFactory.decodeByteArray(sig.pngBytes, 0, sig.pngBytes.size) }
            if (sigBmp != null) {
                val xPx = (sig.left * boxSize.width).roundToInt()
                val yPx = (sig.top * boxSize.height).roundToInt()
                val wDp = ((sig.right - sig.left) * boxSize.width / contextDensity()).dp
                val hDp = ((sig.bottom - sig.top) * boxSize.height / contextDensity()).dp
                Box(
                    Modifier
                        .offset { IntOffset(xPx, yPx) }
                        .size(width = wDp.coerceAtLeast(48.dp), height = hDp.coerceAtLeast(24.dp))
                        .border(1.dp, DocColors.Primary.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                        .pointerInput(sig.id, boxSize) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val bw = boxSize.width.coerceAtLeast(1).toFloat()
                                val bh = boxSize.height.coerceAtLeast(1).toFloat()
                                onMoveSignature(sig.id, drag.x / bw, drag.y / bh)
                            }
                        }
                ) {
                    Image(
                        bitmap = sigBmp.asImageBitmap(),
                        contentDescription = "Signature",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(2.dp)
                    )
                    // Corner controls: resize & delete
                    Icon(
                        Icons.Default.Close,
                        "Delete signature",
                        tint = DocColors.Pdf,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(18.dp)
                            .background(Color.White.copy(0.9f), CircleShape)
                            .clickable { onDeleteAnnotation(sig.id) }
                            .padding(2.dp)
                    )
                    Row(
                        Modifier.align(Alignment.BottomEnd).background(Color.White.copy(0.85f), RoundedCornerShape(4.dp))
                    ) {
                        Text(
                            "−",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { onResizeSignature(sig.id, 0.85f) }.padding(horizontal = 5.dp)
                        )
                        Text(
                            "+",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { onResizeSignature(sig.id, 1.15f) }.padding(horizontal = 5.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun contextDensity(): Float = androidx.compose.ui.platform.LocalDensity.current.density

@Composable
private fun SignaturePadDialog(
    savedSignaturePng: ByteArray?,
    onDismiss: () -> Unit,
    onConfirm: (ByteArray) -> Unit
) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    val activeStroke = remember { mutableStateListOf<Offset>() }
    var penColor by remember { mutableIntStateOf(0xFF0F172A.toInt()) }
    var padSize by remember { mutableStateOf(IntSize(600, 260)) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Draw Your Signature", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = DocColors.Ink)

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Ink:", fontSize = 12.sp, color = DocColors.Muted)
                    listOf(0xFF0F172A.toInt(), 0xFF1E3A8A.toInt(), 0xFF2563EB.toInt()).forEach { argb ->
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(2.dp, if (penColor == argb) DocColors.Pdf else Color.Transparent, CircleShape)
                                .clickable { penColor = argb }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { strokes.clear(); activeStroke.clear() }) { Text("Clear") }
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(1.5.dp, DocColors.Border, RoundedCornerShape(12.dp))
                        .onSizeChanged { padSize = it }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { start -> activeStroke.clear(); activeStroke.add(start) },
                                onDrag = { change, _ -> change.consume(); activeStroke.add(change.position) },
                                onDragEnd = {
                                    if (activeStroke.size >= 2) strokes.add(activeStroke.toList())
                                    activeStroke.clear()
                                },
                                onDragCancel = { activeStroke.clear() }
                            )
                        }
                ) {
                    if (strokes.isEmpty() && activeStroke.isEmpty()) {
                        Text(
                            "Sign here with your finger",
                            color = Color(0xFF94A3B8),
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                    Canvas(Modifier.fillMaxSize()) {
                        (strokes + listOf(activeStroke.toList())).forEach { pts ->
                            if (pts.size >= 2) {
                                val p = Path()
                                p.moveTo(pts.first().x, pts.first().y)
                                for (i in 1 until pts.size) p.lineTo(pts[i].x, pts[i].y)
                                drawPath(p, Color(penColor), style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            }
                        }
                        // Signature guide line
                        val lineY = size.height * 0.78f
                        drawLine(Color(0xFFCBD5E1), Offset(24f, lineY), Offset(size.width - 24f, lineY), strokeWidth = 2f)
                    }
                }

                if (savedSignaturePng != null) {
                    OutlinedButton(
                        onClick = { onConfirm(savedSignaturePng) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.History, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Use last saved signature")
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = strokes.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = DocColors.Pdf),
                        onClick = {
                            val bmp = Bitmap.createBitmap(padSize.width.coerceAtLeast(300), padSize.height.coerceAtLeast(150), Bitmap.Config.ARGB_8888)
                            val canvas = android.graphics.Canvas(bmp)
                            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                color = penColor
                                style = android.graphics.Paint.Style.STROKE
                                strokeWidth = 8f
                                strokeCap = android.graphics.Paint.Cap.ROUND
                                strokeJoin = android.graphics.Paint.Join.ROUND
                            }
                            strokes.forEach { pts ->
                                val p = android.graphics.Path()
                                p.moveTo(pts.first().x, pts.first().y)
                                for (i in 1 until pts.size) p.lineTo(pts[i].x, pts[i].y)
                                canvas.drawPath(p, paint)
                            }
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                            bmp.recycle()
                            onConfirm(baos.toByteArray())
                        }
                    ) { Text("Place Signature") }
                }
            }
        }
    }
}
