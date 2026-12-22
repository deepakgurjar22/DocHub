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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.deepak.dochub.data.DocItem
import com.deepak.dochub.data.DocumentStore
import com.deepak.dochub.office.*
import com.deepak.dochub.ui.DocColors
import com.deepak.dochub.ui.DocHubTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExcelEditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialUri: Uri? = intent.data
        val docName = intent.getStringExtra(DocumentStore.EXTRA_DOC_NAME)
            ?: initialUri?.let { DocumentStore.queryDisplayName(this, it) }
            ?: "Spreadsheet.xlsx"
        val docExt = (intent.getStringExtra(DocumentStore.EXTRA_DOC_EXT)
            ?: docName.substringAfterLast('.', "xlsx")).lowercase()

        setContent {
            DocHubTheme {
                ExcelEditorScreen(
                    uri = initialUri,
                    initialName = docName,
                    ext = docExt,
                    onClose = { finish() },
                    onLoad = {
                        withContext(Dispatchers.IO) {
                            if (initialUri == null) return@withContext XlsxEngine.createBlank()
                            val bytes = DocumentStore.readBytes(this@ExcelEditorActivity, initialUri)
                            when (docExt) {
                                "csv" -> XlsxEngine.readCsv(bytes, docName.substringBeforeLast('.'))
                                "xls" -> throw IllegalArgumentException("Legacy binary .xls isn't supported natively yet. Convert to .xlsx or open in an external spreadsheet app.")
                                else -> XlsxEngine.read(bytes)
                            }
                        }
                    },
                    onSaveBytes = { targetUri, bytes ->
                        withContext(Dispatchers.IO) {
                            DocumentStore.writeBytes(this@ExcelEditorActivity, targetUri, bytes)
                        }
                    },
                    onShare = { name, targetExt, bytes ->
                        DocumentStore.shareBytes(this@ExcelEditorActivity, name, targetExt, bytes)
                    },
                    onOpenExternal = {
                        if (initialUri != null) DocumentStore.openExternal(this@ExcelEditorActivity, initialUri, docExt)
                    },
                    launchIo = { block -> lifecycleScope.launch { block() } }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExcelEditorScreen(
    uri: Uri?,
    initialName: String,
    ext: String,
    onClose: () -> Unit,
    onLoad: suspend () -> SpreadsheetWorkbook,
    onSaveBytes: suspend (Uri, ByteArray) -> Boolean,
    onShare: (String, String, ByteArray) -> Unit,
    onOpenExternal: () -> Unit,
    launchIo: (suspend () -> Unit) -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var workbook by remember { mutableStateOf<SpreadsheetWorkbook?>(null) }
    var activeSheetIdx by remember { mutableIntStateOf(0) }
    var selectedPos by remember { mutableStateOf(CellPos(0, 0)) }
    var formulaText by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showRenameSheetDialog by remember { mutableStateOf(false) }
    var renameInput by remember { mutableStateOf("") }
    val hScroll = rememberScrollState()

    val saveAsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(if (ext == "csv") "text/csv" else DocumentStore.mimeFor("xlsx"))
    ) { destUri ->
        val wb = workbook ?: return@rememberLauncherForActivityResult
        if (destUri != null) {
            launchIo {
                val outBytes = withContext(Dispatchers.IO) {
                    if (wb.isCsv) XlsxEngine.writeCsv(wb.sheets[activeSheetIdx]) else XlsxEngine.write(wb)
                }
                val ok = onSaveBytes(destUri, outBytes)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        val savedName = DocumentStore.queryDisplayName(context, destUri)
                        DocumentStore.upsertDoc(context, DocItem(destUri.toString(), savedName, if (wb.isCsv) "csv" else "xlsx"))
                        dirty = false
                        Toast.makeText(context, "Saved as $savedName", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { destUri ->
        val wb = workbook ?: return@rememberLauncherForActivityResult
        if (destUri != null) {
            launchIo {
                val outBytes = withContext(Dispatchers.IO) { XlsxEngine.writeCsv(wb.sheets[activeSheetIdx]) }
                val ok = onSaveBytes(destUri, outBytes)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, if (ok) "CSV exported" else "Export failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(uri) {
        try {
            val loaded = onLoad()
            workbook = loaded
            activeSheetIdx = 0
            selectedPos = CellPos(0, 0)
            formulaText = loaded.sheets.firstOrNull()?.cells?.get(CellPos(0, 0))?.raw.orEmpty()
        } catch (e: Exception) {
            errorMsg = e.message ?: "Unable to open this spreadsheet."
        } finally {
            loading = false
        }
    }

    val activeSheet = workbook?.sheets?.getOrNull(activeSheetIdx)

    fun selectCell(pos: CellPos) {
        val sheet = activeSheet ?: return
        selectedPos = pos
        formulaText = sheet.cells[pos]?.raw.orEmpty()
    }

    fun applyFormulaText(value: String) {
        val sheet = activeSheet ?: return
        formulaText = value
        sheet.setCell(selectedPos.row, selectedPos.col, value)
        revision++
        dirty = true
    }

    fun triggerSave() {
        val wb = workbook ?: return
        if (uri == null) {
            saveAsLauncher.launch(initialName)
            return
        }
        launchIo {
            val outBytes = withContext(Dispatchers.IO) {
                if (wb.isCsv) XlsxEngine.writeCsv(wb.sheets[activeSheetIdx]) else XlsxEngine.write(wb)
            }
            val ok = onSaveBytes(uri, outBytes)
            withContext(Dispatchers.Main) {
                if (ok) {
                    dirty = false
                    Toast.makeText(context, "Spreadsheet saved", Toast.LENGTH_SHORT).show()
                } else {
                    saveAsLauncher.launch(initialName)
                }
            }
        }
    }

    Scaffold(
        containerColor = Color.White,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = {
                    Column {
                        Text(initialName, maxLines = 1, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (dirty) "Excel Editor · Unsaved changes" else "Excel Editor · Formulas active",
                            fontSize = 11.sp,
                            color = if (dirty) DocColors.PowerPoint else DocColors.Muted
                        )
                    }
                },
                actions = {
                    Button(
                        onClick = ::triggerSave,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DocColors.Excel),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save", fontSize = 13.sp)
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Save As…") },
                                leadingIcon = { Icon(Icons.Default.SaveAs, null) },
                                onClick = { showMoreMenu = false; saveAsLauncher.launch(initialName) }
                            )
                            DropdownMenuItem(
                                text = { Text("Export active sheet as CSV") },
                                leadingIcon = { Icon(Icons.Default.FileDownload, null) },
                                onClick = { showMoreMenu = false; exportCsvLauncher.launch(initialName.substringBeforeLast('.') + ".csv") }
                            )
                            DropdownMenuItem(
                                text = { Text("+ Add 5 rows") },
                                leadingIcon = { Icon(Icons.Default.TableRows, null) },
                                onClick = {
                                    showMoreMenu = false
                                    activeSheet?.let { it.rowCount += 5; revision++ }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("+ Add 2 columns") },
                                leadingIcon = { Icon(Icons.Default.ViewColumn, null) },
                                onClick = {
                                    showMoreMenu = false
                                    activeSheet?.let { it.colCount += 2; revision++ }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    showMoreMenu = false
                                    val wb = workbook ?: return@DropdownMenuItem
                                    launchIo {
                                        val bytes = withContext(Dispatchers.IO) {
                                            if (wb.isCsv) XlsxEngine.writeCsv(wb.sheets[activeSheetIdx]) else XlsxEngine.write(wb)
                                        }
                                        withContext(Dispatchers.Main) {
                                            onShare(initialName, if (wb.isCsv) "csv" else "xlsx", bytes)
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
            if (!loading && errorMsg == null && workbook != null) {
                val wb = workbook!!
                Surface(color = Color(0xFFF8FAFC), shadowElevation = 6.dp) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        wb.sheets.forEachIndexed { idx, sheet ->
                            val selected = idx == activeSheetIdx
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    activeSheetIdx = idx
                                    selectCell(CellPos(0, 0))
                                    revision++
                                },
                                label = { Text(sheet.name, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFFDCFCE7),
                                    selectedLabelColor = Color(0xFF14532D)
                                )
                            )
                        }
                        if (!wb.isCsv) {
                            IconButton(
                                onClick = {
                                    val newName = "Sheet${wb.sheets.size + 1}"
                                    wb.sheets.add(SpreadsheetSheet(newName))
                                    activeSheetIdx = wb.sheets.lastIndex
                                    selectCell(CellPos(0, 0))
                                    dirty = true
                                    revision++
                                }
                            ) { Icon(Icons.Default.AddCircleOutline, "Add sheet", tint = DocColors.Excel) }
                            IconButton(
                                onClick = {
                                    renameInput = activeSheet?.name.orEmpty()
                                    showRenameSheetDialog = true
                                }
                            ) { Icon(Icons.Default.Edit, "Rename sheet", modifier = Modifier.size(18.dp)) }
                            if (wb.sheets.size > 1) {
                                IconButton(
                                    onClick = {
                                        wb.sheets.removeAt(activeSheetIdx)
                                        activeSheetIdx = (activeSheetIdx - 1).coerceAtLeast(0)
                                        selectCell(CellPos(0, 0))
                                        dirty = true
                                        revision++
                                    }
                                ) { Icon(Icons.Default.DeleteOutline, "Delete sheet", tint = DocColors.Pdf, modifier = Modifier.size(18.dp)) }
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
                    CircularProgressIndicator(color = DocColors.Excel)
                    Spacer(Modifier.height(12.dp))
                    Text("Loading spreadsheet…", color = DocColors.Muted)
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
            activeSheet != null -> {
                @Suppress("UNUSED_EXPRESSION") revision
                Column(Modifier.fillMaxSize().padding(padding)) {
                    // Formula bar
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFF8FAFC))
                            .border(0.5.dp, DocColors.Border)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .width(52.dp)
                                .background(Color(0xFFDCFCE7), RoundedCornerShape(6.dp))
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                XlsxEngine.cellAddress(selectedPos),
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF166534),
                                fontSize = 13.sp
                            )
                        }
                        Text("  fx  ", fontWeight = FontWeight.Bold, color = DocColors.Muted, fontSize = 13.sp)
                        BasicTextField(
                            value = formulaText,
                            onValueChange = ::applyFormulaText,
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 14.sp, color = DocColors.Ink),
                            cursorBrush = SolidColor(DocColors.Excel),
                            modifier = Modifier
                                .weight(1f)
                                .background(Color.White, RoundedCornerShape(8.dp))
                                .border(1.dp, DocColors.Border, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (formulaText.isEmpty()) Text("Value or =SUM(A1:A5)", color = Color(0xFF94A3B8), fontSize = 13.sp)
                                    inner()
                                }
                            }
                        )
                    }

                    // Quick formula helper chips
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color.White)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("=SUM(", "=AVG(", "=MIN(", "=MAX(", "=COUNT(", "=IF(", "=ROUND(").forEach { fn ->
                            SuggestionChip(
                                onClick = { applyFormulaText(if (formulaText.startsWith("=")) formulaText + fn.removePrefix("=") else fn) },
                                label = { Text(fn, fontSize = 11.sp) }
                            )
                        }
                    }
                    HorizontalDivider(color = DocColors.Border)

                    // Spreadsheet Grid
                    val rowNumWidth = 44.dp
                    val colWidth = 104.dp
                    val cellHeight = 36.dp

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFF1F5F9))
                    ) {
                        Box(
                            Modifier
                                .width(rowNumWidth)
                                .height(30.dp)
                                .border(0.5.dp, Color(0xFFCBD5E1)),
                            contentAlignment = Alignment.Center
                        ) {}
                        Row(Modifier.horizontalScroll(hScroll)) {
                            for (c in 0 until activeSheet.colCount) {
                                val isSelCol = c == selectedPos.col
                                Box(
                                    Modifier
                                        .width(colWidth)
                                        .height(30.dp)
                                        .background(if (isSelCol) Color(0xFFDCFCE7) else Color(0xFFF1F5F9))
                                        .border(0.5.dp, Color(0xFFCBD5E1)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        XlsxEngine.colIndexToLetters(c),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        color = if (isSelCol) Color(0xFF166534) else Color(0xFF475569)
                                    )
                                }
                            }
                        }
                    }

                    LazyColumn(Modifier.fillMaxSize()) {
                        items(activeSheet.rowCount) { r ->
                            val isSelRow = r == selectedPos.row
                            Row(Modifier.fillMaxWidth()) {
                                Box(
                                    Modifier
                                        .width(rowNumWidth)
                                        .height(cellHeight)
                                        .background(if (isSelRow) Color(0xFFDCFCE7) else Color(0xFFF1F5F9))
                                        .border(0.5.dp, Color(0xFFCBD5E1)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${r + 1}",
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelRow) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelRow) Color(0xFF166534) else Color(0xFF475569)
                                    )
                                }
                                Row(Modifier.horizontalScroll(hScroll)) {
                                    for (c in 0 until activeSheet.colCount) {
                                        val pos = CellPos(r, c)
                                        val isSelected = pos == selectedPos
                                        val displayed = activeSheet.displayValue(pos)
                                        val isFormula = activeSheet.cells[pos]?.raw?.startsWith("=") == true
                                        val isNumeric = displayed.toDoubleOrNull() != null
                                        Box(
                                            Modifier
                                                .width(colWidth)
                                                .height(cellHeight)
                                                .background(if (isSelected) Color(0xFFF0FDF4) else Color.White)
                                                .border(
                                                    width = if (isSelected) 2.dp else 0.5.dp,
                                                    color = if (isSelected) DocColors.Excel else Color(0xFFE2E8F0)
                                                )
                                                .clickable { selectCell(pos) }
                                                .padding(horizontal = 6.dp),
                                            contentAlignment = if (isNumeric) Alignment.CenterEnd else Alignment.CenterStart
                                        ) {
                                            Text(
                                                displayed,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                fontSize = 13.sp,
                                                color = if (displayed.startsWith("#")) DocColors.Pdf else if (isFormula) Color(0xFF166534) else DocColors.Ink,
                                                fontWeight = if (r == 0 && activeSheet.cells[pos] != null) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRenameSheetDialog && activeSheet != null) {
        AlertDialog(
            onDismissRequest = { showRenameSheetDialog = false },
            title = { Text("Rename Sheet") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("Sheet name") }
                )
            },
            confirmButton = {
                Button(onClick = {
                    val trimmed = renameInput.trim().take(31)
                    if (trimmed.isNotEmpty()) {
                        activeSheet.name = trimmed
                        dirty = true
                        revision++
                    }
                    showRenameSheetDialog = false
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { showRenameSheetDialog = false }) { Text("Cancel") } }
        )
    }
}
