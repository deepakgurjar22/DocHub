package com.deepak.dochub

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.deepak.dochub.data.DocumentStore
import com.deepak.dochub.office.*
import com.deepak.dochub.ui.DocColors
import com.deepak.dochub.ui.DocHubTheme
import com.deepak.dochub.ui.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WordEditorActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialUri: Uri? = intent.data
        val docName = intent.getStringExtra(DocumentStore.EXTRA_DOC_NAME)
            ?: initialUri?.let { DocumentStore.queryDisplayName(this, it) }
            ?: "Document.docx"
        val docExt = (intent.getStringExtra(DocumentStore.EXTRA_DOC_EXT)
            ?: docName.substringAfterLast('.', "docx")).lowercase()

        setContent {
            DocHubTheme {
                WordEditorScreen(
                    uri = initialUri,
                    initialName = docName,
                    ext = docExt,
                    onClose = { finish() },
                    onLoad = {
                        withContext(Dispatchers.IO) {
                            if (initialUri == null) return@withContext DocxEngine.createBlank(docName.substringBeforeLast('.'))
                            val bytes = DocumentStore.readBytes(this@WordEditorActivity, initialUri)
                            when (docExt) {
                                "txt" -> DocxEngine.readPlainText(bytes)
                                "doc" -> DocxEngine.readLegacyDocBestEffort(bytes)
                                else -> DocxEngine.read(bytes)
                            }
                        }
                    },
                    onSerialize = { doc, forceDocx ->
                        if (doc.isPlainText && !forceDocx) DocxEngine.writePlainText(doc)
                        else DocxEngine.write(doc)
                    },
                    onSaveInPlace = { targetUri, bytes ->
                        withContext(Dispatchers.IO) {
                            DocumentStore.writeBytes(this@WordEditorActivity, targetUri, bytes)
                        }
                    },
                    onShare = { name, targetExt, bytes ->
                        DocumentStore.shareBytes(this@WordEditorActivity, name, targetExt, bytes)
                    },
                    onOpenExternal = {
                        if (initialUri != null) DocumentStore.openExternal(this@WordEditorActivity, initialUri, docExt)
                    },
                    launchIo = { block -> lifecycleScope.launch { block() } }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WordEditorScreen(
    uri: Uri?,
    initialName: String,
    ext: String,
    onClose: () -> Unit,
    onLoad: suspend () -> WordDocument,
    onSerialize: (WordDocument, Boolean) -> ByteArray,
    onSaveInPlace: suspend (Uri, ByteArray) -> Boolean,
    onShare: (String, String, ByteArray) -> Unit,
    onOpenExternal: () -> Unit,
    launchIo: (suspend () -> Unit) -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var baseDoc by remember { mutableStateOf<WordDocument?>(null) }
    val blocks = remember { mutableStateListOf<WordBlock>() }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var showStyleMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showColorDialog by remember { mutableStateOf(false) }
    val undoStack = remember { mutableStateListOf<List<WordBlock>>() }

    fun pushUndo() {
        if (undoStack.size >= 25) undoStack.removeAt(0)
        undoStack.add(blocks.toList())
    }

    val isLegacyDoc = ext == "doc"
    val saveAsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            if (ext == "txt") "text/plain" else DocumentStore.mimeFor("docx")
        )
    ) { destUri ->
        val d = baseDoc ?: return@rememberLauncherForActivityResult
        if (destUri != null) {
            launchIo {
                val forceDocx = ext != "txt"
                val outBytes = withContext(Dispatchers.IO) {
                    onSerialize(d.copy(blocks = blocks.toList()), forceDocx)
                }
                val ok = onSaveInPlace(destUri, outBytes)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        val savedName = DocumentStore.queryDisplayName(context, destUri)
                        DocumentStore.upsertDoc(context, com.deepak.dochub.data.DocItem(destUri.toString(), savedName, if (ext == "txt") "txt" else "docx"))
                        dirty = false
                        Toast.makeText(context, "Saved as $savedName", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Could not save file.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(uri) {
        try {
            val loaded = onLoad()
            baseDoc = loaded
            blocks.clear()
            blocks.addAll(loaded.blocks)
            if (blocks.isEmpty()) blocks.add(WordParagraph())
        } catch (e: Exception) {
            errorMsg = e.message ?: "Unable to open this Word document."
        } finally {
            loading = false
        }
    }

    val selectedPara = blocks.getOrNull(selectedIdx) as? WordParagraph

    fun updateSelectedParagraph(transform: (WordParagraph) -> WordParagraph) {
        val current = blocks.getOrNull(selectedIdx) as? WordParagraph ?: return
        pushUndo()
        blocks[selectedIdx] = transform(current)
        dirty = true
    }

    fun triggerSave() {
        val d = baseDoc ?: return
        if (isLegacyDoc) {
            Toast.makeText(context, "Saving legacy .doc as modern .docx…", Toast.LENGTH_SHORT).show()
            saveAsLauncher.launch(initialName.substringBeforeLast('.') + ".docx")
            return
        }
        if (uri == null) {
            saveAsLauncher.launch(initialName)
            return
        }
        launchIo {
            val bytes = withContext(Dispatchers.IO) {
                onSerialize(d.copy(blocks = blocks.toList()), false)
            }
            val ok = onSaveInPlace(uri, bytes)
            withContext(Dispatchers.Main) {
                if (ok) {
                    dirty = false
                    Toast.makeText(context, "Document saved", Toast.LENGTH_SHORT).show()
                } else {
                    saveAsLauncher.launch(initialName)
                }
            }
        }
    }

    Scaffold(
        containerColor = Color(0xFFECEFF5),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(initialName, maxLines = 1, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                isLegacyDoc -> "Legacy .doc · Export as .docx to save"
                                dirty -> "Word Editor · Unsaved changes"
                                else -> "Word Editor · Ready"
                            },
                            fontSize = 11.sp,
                            color = if (dirty) DocColors.PowerPoint else DocColors.Muted
                        )
                    }
                },
                actions = {
                    IconButton(
                        enabled = undoStack.isNotEmpty(),
                        onClick = {
                            val prev = undoStack.removeAt(undoStack.lastIndex)
                            blocks.clear()
                            blocks.addAll(prev)
                            dirty = true
                        }
                    ) { Icon(Icons.Default.Undo, contentDescription = "Undo") }

                    Button(
                        onClick = ::triggerSave,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DocColors.Word),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save", fontSize = 13.sp)
                    }

                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Save As…") },
                                leadingIcon = { Icon(Icons.Default.SaveAs, null) },
                                onClick = {
                                    showMoreMenu = false
                                    val targetName = if (isLegacyDoc) initialName.substringBeforeLast('.') + ".docx" else initialName
                                    saveAsLauncher.launch(targetName)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    showMoreMenu = false
                                    val d = baseDoc ?: return@DropdownMenuItem
                                    launchIo {
                                        val shareExt = if (ext == "txt") "txt" else "docx"
                                        val bytes = withContext(Dispatchers.IO) {
                                            onSerialize(d.copy(blocks = blocks.toList()), shareExt == "docx")
                                        }
                                        withContext(Dispatchers.Main) {
                                            val shareName = initialName.substringBeforeLast('.') + ".$shareExt"
                                            onShare(shareName, shareExt, bytes)
                                        }
                                    }
                                }
                            )
                            if (uri != null) {
                                DropdownMenuItem(
                                    text = { Text("Open in external app") },
                                    leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                                    onClick = { showMoreMenu = false; onOpenExternal() }
                                )
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (!loading && errorMsg == null) {
                Surface(color = Color.White, shadowElevation = 8.dp) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Box {
                            AssistChip(
                                onClick = { showStyleMenu = true },
                                label = { Text(selectedPara?.style?.label ?: "Style", fontSize = 12.sp) },
                                leadingIcon = { Icon(Icons.Default.Title, null, modifier = Modifier.size(16.dp)) }
                            )
                            DropdownMenu(expanded = showStyleMenu, onDismissRequest = { showStyleMenu = false }) {
                                ParagraphStyle.entries.forEach { st ->
                                    DropdownMenuItem(
                                        text = { Text(st.label) },
                                        onClick = {
                                            showStyleMenu = false
                                            updateSelectedParagraph { it.copy(style = st) }
                                        }
                                    )
                                }
                            }
                        }

                        ToolbarToggle(selectedPara?.bold == true, { updateSelectedParagraph { it.copy(bold = !it.bold) } }) {
                            Icon(Icons.Default.FormatBold, "Bold")
                        }
                        ToolbarToggle(selectedPara?.italic == true, { updateSelectedParagraph { it.copy(italic = !it.italic) } }) {
                            Icon(Icons.Default.FormatItalic, "Italic")
                        }
                        ToolbarToggle(selectedPara?.underline == true, { updateSelectedParagraph { it.copy(underline = !it.underline) } }) {
                            Icon(Icons.Default.FormatUnderlined, "Underline")
                        }
                        ToolbarToggle(selectedPara?.isBullet == true, { updateSelectedParagraph { it.copy(isBullet = !it.isBullet) } }) {
                            Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Bullet")
                        }

                        IconButton(onClick = { showColorDialog = true }) {
                            Icon(
                                Icons.Default.FormatColorText,
                                "Text Color",
                                tint = parseHexColor(selectedPara?.colorHex, DocColors.Ink)
                            )
                        }

                        ToolbarToggle(selectedPara?.alignment == TextAlignMode.LEFT, { updateSelectedParagraph { it.copy(alignment = TextAlignMode.LEFT) } }) {
                            Icon(Icons.AutoMirrored.Filled.FormatAlignLeft, "Align Left")
                        }
                        ToolbarToggle(selectedPara?.alignment == TextAlignMode.CENTER, { updateSelectedParagraph { it.copy(alignment = TextAlignMode.CENTER) } }) {
                            Icon(Icons.Default.FormatAlignCenter, "Align Center")
                        }
                        ToolbarToggle(selectedPara?.alignment == TextAlignMode.RIGHT, { updateSelectedParagraph { it.copy(alignment = TextAlignMode.RIGHT) } }) {
                            Icon(Icons.AutoMirrored.Filled.FormatAlignRight, "Align Right")
                        }

                        VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 4.dp))

                        AssistChip(
                            onClick = {
                                pushUndo()
                                val insertAt = (selectedIdx + 1).coerceIn(0, blocks.size)
                                blocks.add(insertAt, WordParagraph())
                                selectedIdx = insertAt
                                dirty = true
                            },
                            label = { Text("+ Para", fontSize = 12.sp) }
                        )
                        Spacer(Modifier.width(4.dp))
                        AssistChip(
                            onClick = {
                                pushUndo()
                                val insertAt = (selectedIdx + 1).coerceIn(0, blocks.size)
                                blocks.add(
                                    insertAt,
                                    WordTable(
                                        rows = listOf(
                                            listOf("Column 1", "Column 2", "Column 3"),
                                            listOf("Value 1", "Value 2", "Value 3")
                                        )
                                    )
                                )
                                selectedIdx = insertAt
                                dirty = true
                            },
                            label = { Text("+ Table", fontSize = 12.sp) }
                        )
                        Spacer(Modifier.width(4.dp))
                        if (blocks.size > 1) {
                            IconButton(
                                onClick = {
                                    pushUndo()
                                    blocks.removeAt(selectedIdx.coerceIn(0, blocks.lastIndex))
                                    selectedIdx = (selectedIdx - 1).coerceAtLeast(0)
                                    dirty = true
                                }
                            ) {
                                Icon(Icons.Default.DeleteOutline, "Delete block", tint = DocColors.Pdf)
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
                    CircularProgressIndicator(color = DocColors.Word)
                    Spacer(Modifier.height(12.dp))
                    Text("Opening Word document…", color = DocColors.Muted)
                }
            }
            errorMsg != null -> Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.ErrorOutline, null, tint = DocColors.Pdf, modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(errorMsg!!, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    if (uri != null) Button(onClick = onOpenExternal) { Text("Open externally") }
                }
            }
            else -> {
                val wordCount = remember(blocks.toList()) {
                    blocks.sumOf { b ->
                        when (b) {
                            is WordParagraph -> b.text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                            is WordTable -> b.rows.flatten().sumOf { it.trim().split(Regex("\\s+")).count { w -> w.isNotEmpty() } }
                        }
                    }
                }
                LazyColumn(
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    item {
                        Card(
                            shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(1.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Page view", fontSize = 11.sp, color = DocColors.Muted)
                                Text("$wordCount words · ${blocks.size} blocks", fontSize = 11.sp, color = DocColors.Muted)
                            }
                            HorizontalDivider(color = DocColors.Border)
                        }
                    }
                    itemsIndexed(blocks, key = { _, b -> b.id }) { idx, block ->
                        val isSelected = idx == selectedIdx
                        Surface(
                            color = Color.White,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedIdx = idx }
                        ) {
                            when (block) {
                                is WordParagraph -> {
                                    val baseFontSize = when (block.style) {
                                        ParagraphStyle.TITLE -> 25.sp
                                        ParagraphStyle.HEADING_1 -> 20.sp
                                        ParagraphStyle.HEADING_2 -> 17.sp
                                        ParagraphStyle.HEADING_3 -> 15.sp
                                        ParagraphStyle.QUOTE -> 14.sp
                                        ParagraphStyle.NORMAL -> (block.fontSizePt ?: 14.5f).coerceIn(11f, 30f).sp
                                    }
                                    val textAlign = when (block.alignment) {
                                        TextAlignMode.CENTER -> TextAlign.Center
                                        TextAlignMode.RIGHT -> TextAlign.End
                                        TextAlignMode.LEFT -> TextAlign.Start
                                    }
                                    val color = parseHexColor(block.colorHex, DocColors.Ink)
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(if (isSelected) Color(0xFFF5F7FF) else Color.White)
                                            .padding(horizontal = 18.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        if (block.style == ParagraphStyle.QUOTE) {
                                            Box(
                                                Modifier
                                                    .width(3.dp)
                                                    .height(26.dp)
                                                    .background(DocColors.Primary, RoundedCornerShape(2.dp))
                                            )
                                            Spacer(Modifier.width(10.dp))
                                        }
                                        if (block.isBullet) {
                                            Text("•", fontSize = baseFontSize, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.padding(end = 8.dp))
                                        }
                                        BasicTextField(
                                            value = block.text,
                                            onValueChange = { updated ->
                                                blocks[idx] = block.copy(text = updated)
                                                dirty = true
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .onFocusChanged { if (it.isFocused) selectedIdx = idx },
                                            textStyle = TextStyle(
                                                fontSize = baseFontSize,
                                                fontWeight = if (block.bold || block.style == ParagraphStyle.TITLE || block.style == ParagraphStyle.HEADING_1 || block.style == ParagraphStyle.HEADING_2) FontWeight.Bold else FontWeight.Normal,
                                                fontStyle = if (block.italic || block.style == ParagraphStyle.QUOTE) FontStyle.Italic else FontStyle.Normal,
                                                textDecoration = if (block.underline) TextDecoration.Underline else TextDecoration.None,
                                                color = color,
                                                textAlign = textAlign,
                                                lineHeight = (baseFontSize.value * 1.4f).sp
                                            ),
                                            cursorBrush = SolidColor(DocColors.Word),
                                            decorationBox = { inner ->
                                                Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = 22.dp)) {
                                                    if (block.text.isEmpty() && isSelected) {
                                                        Text("Type text…", color = Color(0xFFB0B8C9), fontSize = baseFontSize)
                                                    }
                                                    inner()
                                                }
                                            }
                                        )
                                    }
                                }
                                is WordTable -> {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(if (isSelected) Color(0xFFF5F7FF) else Color.White)
                                            .padding(horizontal = 16.dp, vertical = 10.dp)
                                    ) {
                                        val colCount = block.rows.maxOfOrNull { it.size } ?: 1
                                        Column(Modifier.border(1.dp, DocColors.Border, RoundedCornerShape(6.dp)).clip(RoundedCornerShape(6.dp))) {
                                            block.rows.forEachIndexed { rIdx, row ->
                                                Row(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .background(if (rIdx == 0) Color(0xFFEEF2FF) else Color.White)
                                                ) {
                                                    for (cIdx in 0 until colCount) {
                                                        val cellValue = row.getOrElse(cIdx) { "" }
                                                        BasicTextField(
                                                            value = cellValue,
                                                            onValueChange = { updated ->
                                                                val newRows = block.rows.mapIndexed { ri, r ->
                                                                    if (ri != rIdx) r
                                                                    else MutableList(colCount) { ci -> if (ci == cIdx) updated else r.getOrElse(ci) { "" } }
                                                                }
                                                                blocks[idx] = block.copy(rows = newRows)
                                                                dirty = true
                                                            },
                                                            textStyle = TextStyle(
                                                                fontSize = 13.sp,
                                                                fontWeight = if (rIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                                                color = DocColors.Ink
                                                            ),
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .border(0.5.dp, DocColors.Border)
                                                                .padding(8.dp)
                                                                .onFocusChanged { if (it.isFocused) selectedIdx = idx }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (isSelected) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                                                TextButton(onClick = {
                                                    val newRow = List(colCount) { "" }
                                                    blocks[idx] = block.copy(rows = block.rows + listOf(newRow))
                                                    dirty = true
                                                }) { Text("+ Row", fontSize = 11.sp) }
                                                TextButton(onClick = {
                                                    val newRows = block.rows.map { it + "" }
                                                    blocks[idx] = block.copy(rows = newRows)
                                                    dirty = true
                                                }) { Text("+ Col", fontSize = 11.sp) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp),
                            modifier = Modifier.fillMaxWidth().height(32.dp)
                        ) {}
                    }
                }
            }
        }
    }

    if (showColorDialog) {
        val swatches = listOf("1F2937", "2563EB", "DC2626", "16A34A", "EA580C", "7C3AED", "0891B2", "64748B")
        AlertDialog(
            onDismissRequest = { showColorDialog = false },
            title = { Text("Text Color") },
            text = {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    swatches.forEach { hex ->
                        Box(
                            Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(hex))
                                .border(2.dp, if (selectedPara?.colorHex == hex) Color.Black else Color.Transparent, CircleShape)
                                .clickable {
                                    updateSelectedParagraph { it.copy(colorHex = hex) }
                                    showColorDialog = false
                                }
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showColorDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun ToolbarToggle(active: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) DocColors.PrimarySoft else Color.Transparent)
    ) {
        CompositionLocalProvider(LocalContentColor provides if (active) DocColors.Word else DocColors.Ink) {
            icon()
        }
    }
}
