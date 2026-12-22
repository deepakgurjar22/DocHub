package com.deepak.dochub

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.deepak.dochub.data.DocItem
import com.deepak.dochub.data.DocumentStore
import com.deepak.dochub.office.DocxEngine
import com.deepak.dochub.office.PptxEngine
import com.deepak.dochub.office.XlsxEngine
import com.deepak.dochub.ui.DocColors
import com.deepak.dochub.ui.DocHubTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val docs = mutableStateListOf<DocItem>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshDocs()
        if (savedInstanceState == null) handleIncomingIntent(intent)

        setContent {
            DocHubTheme {
                DocHubHomeScreen(
                    docs = docs,
                    onImportUris = ::importUris,
                    onOpen = ::openInViewer,
                    onEdit = ::openInBuiltInEditor,
                    onCreateNew = ::createNewDocument,
                    onRemove = { item ->
                        docs.clear()
                        docs.addAll(DocumentStore.removeDoc(this, item.uriString))
                    },
                    onShare = { item ->
                        lifecycleScope.launch {
                            try {
                                val bytes = withContext(Dispatchers.IO) {
                                    DocumentStore.readBytes(this@MainActivity, item.uri)
                                }
                                DocumentStore.shareBytes(this@MainActivity, item.name, item.ext, bytes)
                            } catch (_: Exception) {
                                Toast.makeText(this@MainActivity, "Could not share file.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onOpenExternal = { item ->
                        DocumentStore.openExternal(this, item.uri, item.ext)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshDocs()
    }

    private fun refreshDocs() {
        docs.clear()
        docs.addAll(DocumentStore.loadDocs(this))
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val action = intent?.action
        val data = intent?.data ?: return
        if (action == Intent.ACTION_VIEW || action == Intent.ACTION_EDIT) {
            val name = DocumentStore.queryDisplayName(this, data)
            val ext = name.substringAfterLast('.', "").lowercase().ifEmpty {
                when (intent.type) {
                    "application/pdf" -> "pdf"
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
                    "application/msword" -> "doc"
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
                    "application/vnd.ms-excel" -> "xls"
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
                    "application/vnd.ms-powerpoint" -> "ppt"
                    "text/csv" -> "csv"
                    "text/plain" -> "txt"
                    else -> ""
                }
            }
            if (ext.isNotEmpty()) {
                try {
                    val item = keepAccess(data, name, ext)
                    refreshDocs()
                    openInViewer(item)
                } catch (_: Exception) {
                    Toast.makeText(this, "Could not open this file.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun keepAccess(uri: Uri, name: String, ext: String): DocItem {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Temporary permission only: copy into DocHub so it still opens later.
            val fileName = if (name.endsWith(".$ext", ignoreCase = true)) name else "$name.$ext"
            return DocumentStore.createLocalFile(this, fileName, DocumentStore.readBytes(this, uri))
        }
        val item = DocItem(uri.toString(), name, ext)
        DocumentStore.upsertDoc(this, item)
        return item
    }

    private fun importUris(uris: List<Uri>) {
        val supported = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "pdf", "csv", "txt")
        var added = 0
        uris.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
            }
            val name = DocumentStore.queryDisplayName(this, uri)
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext in supported) {
                DocumentStore.upsertDoc(this, DocItem(uri.toString(), name, ext))
                added++
            }
        }
        refreshDocs()
        if (added > 0) {
            Toast.makeText(this, "Added $added document(s)", Toast.LENGTH_SHORT).show()
        } else if (uris.isNotEmpty()) {
            Toast.makeText(this, "Unsupported file format selected", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createNewDocument(ext: String, title: String) {
        val cleanTitle = title.trim().ifEmpty {
            when (ext) {
                "docx" -> "Untitled Document"
                "xlsx" -> "Untitled Spreadsheet"
                else -> "Untitled Presentation"
            }
        }
        lifecycleScope.launch {
            val item = withContext(Dispatchers.IO) {
                val bytes = when (ext) {
                    "docx" -> DocxEngine.write(DocxEngine.createBlank(cleanTitle))
                    "xlsx" -> XlsxEngine.write(XlsxEngine.createBlank())
                    else -> PptxEngine.write(PptxEngine.createBlank(cleanTitle))
                }
                DocumentStore.createLocalFile(this@MainActivity, "$cleanTitle.$ext", bytes)
            }
            refreshDocs()
            openInBuiltInEditor(item)
        }
    }

    private fun openInViewer(doc: DocItem) = launchDocument(doc, ViewerActivity::class.java)

    private fun openInBuiltInEditor(doc: DocItem) {
        val targetClass = when (doc.ext.lowercase()) {
            "pdf" -> PdfViewerActivity::class.java
            "docx", "doc", "txt" -> WordEditorActivity::class.java
            "xlsx", "xls", "csv" -> ExcelEditorActivity::class.java
            "pptx", "ppt" -> PowerPointEditorActivity::class.java
            else -> null
        }
        if (targetClass == null) {
            DocumentStore.openExternal(this, doc.uri, doc.ext)
            return
        }
        launchDocument(doc, targetClass)
    }

    private fun launchDocument(doc: DocItem, target: Class<*>) {
        // Only pass on permissions we really hold. Asking for more crashes the app.
        var flags = 0
        for (flag in listOf(Intent.FLAG_GRANT_READ_URI_PERMISSION, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) {
            if (checkUriPermission(doc.uri, Process.myPid(), Process.myUid(), flag) == PackageManager.PERMISSION_GRANTED) {
                flags = flags or flag
            }
        }
        val intent = Intent(this, target).apply {
            data = doc.uri
            putExtra(DocumentStore.EXTRA_DOC_NAME, doc.name)
            putExtra(DocumentStore.EXTRA_DOC_EXT, doc.ext)
            addFlags(flags)
        }
        try {
            startActivity(intent)
        } catch (_: SecurityException) {
            Toast.makeText(this, "Access to this file was lost. Import it again.", Toast.LENGTH_LONG).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocHubHomeScreen(
    docs: List<DocItem>,
    onImportUris: (List<Uri>) -> Unit,
    onOpen: (DocItem) -> Unit,
    onEdit: (DocItem) -> Unit,
    onCreateNew: (String, String) -> Unit,
    onRemove: (DocItem) -> Unit,
    onShare: (DocItem) -> Unit,
    onOpenExternal: (DocItem) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var createDialogExt by remember { mutableStateOf<String?>(null) }
    var newDocTitle by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        onImportUris(uris)
    }

    val filtered = docs.filter {
        (selectedCategory == "All" || DocumentStore.categoryOf(it.ext) == selectedCategory) &&
            it.name.contains(query, ignoreCase = true)
    }

    Scaffold(
        containerColor = DocColors.Background,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(arrayOf("application/*", "text/*")) },
                containerColor = DocColors.Primary,
                contentColor = Color.White,
                icon = { Icon(Icons.Default.FolderOpen, null) },
                text = { Text("Import files") }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 18.dp)
        ) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DocColors.Primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Description, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("DocHub", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = DocColors.Ink)
                    Text("Built-in Word · Excel · PowerPoint · PDF", fontSize = 12.sp, color = DocColors.Muted)
                }
                if (docs.isNotEmpty()) {
                    Surface(
                        color = DocColors.PrimarySoft,
                        shape = RoundedCornerShape(99.dp)
                    ) {
                        Text(
                            "${docs.size} files",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DocColors.Primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Quick Create Studio cards
            Text("Create new", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = DocColors.Muted)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickCreateCard("Word", ".docx", Icons.Default.Article, DocColors.Word, Modifier.weight(1f)) {
                    newDocTitle = ""
                    createDialogExt = "docx"
                }
                QuickCreateCard("Excel", ".xlsx", Icons.Default.TableChart, DocColors.Excel, Modifier.weight(1f)) {
                    newDocTitle = ""
                    createDialogExt = "xlsx"
                }
                QuickCreateCard("PPT", ".pptx", Icons.Default.Slideshow, DocColors.PowerPoint, Modifier.weight(1f)) {
                    newDocTitle = ""
                    createDialogExt = "pptx"
                }
            }

            Spacer(Modifier.height(16.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search documents") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear") }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color.White,
                    unfocusedBorderColor = DocColors.Border
                )
            )

            Spacer(Modifier.height(12.dp))

            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("All", "Word", "Excel", "PowerPoint", "PDF").forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) }
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("Your documents", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = DocColors.Ink)
            Spacer(Modifier.height(8.dp))

            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderOpen, null, tint = Color(0xFF94A3B8), modifier = Modifier.size(54.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (docs.isEmpty()) "No documents yet" else "No matching documents",
                            fontWeight = FontWeight.SemiBold,
                            color = DocColors.Ink
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Create a new Word/Excel/PPT file above or import files from your phone.",
                            color = DocColors.Muted,
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filtered, key = { it.uriString }) { doc ->
                        DocumentCard(
                            doc = doc,
                            onOpen = { onOpen(doc) },
                            onEdit = { onEdit(doc) },
                            onShare = { onShare(doc) },
                            onOpenExternal = { onOpenExternal(doc) },
                            onRemove = { onRemove(doc) }
                        )
                    }
                }
            }
        }
    }

    createDialogExt?.let { ext ->
        val label = when (ext) {
            "docx" -> "Word Document (.docx)"
            "xlsx" -> "Excel Spreadsheet (.xlsx)"
            else -> "PowerPoint Deck (.pptx)"
        }
        AlertDialog(
            onDismissRequest = { createDialogExt = null },
            title = { Text("New $label") },
            text = {
                OutlinedTextField(
                    value = newDocTitle,
                    onValueChange = { newDocTitle = it },
                    label = { Text("File name") },
                    placeholder = { Text("e.g. Project Report") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    createDialogExt = null
                    onCreateNew(ext, newDocTitle)
                }) { Text("Create & Edit") }
            },
            dismissButton = { TextButton(onClick = { createDialogExt = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun QuickCreateCard(
    title: String,
    extLabel: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(1.dp),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.Start) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = DocColors.Ink)
            Text(extLabel, fontSize = 11.sp, color = DocColors.Muted)
        }
    }
}

@Composable
private fun DocumentCard(
    doc: DocItem,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
    onRemove: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val cat = DocumentStore.categoryOf(doc.ext)
    val tint = when (cat) {
        "Word" -> DocColors.Word
        "Excel" -> DocColors.Excel
        "PowerPoint" -> DocColors.PowerPoint
        else -> DocColors.Pdf
    }
    val actionLabel = if (doc.ext == "pdf") "Annotate" else "Edit"

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(1.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tint.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Text(doc.ext.uppercase().take(4), color = tint, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(doc.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = DocColors.Ink)
                Text("$cat · Tap to view", color = DocColors.Muted, fontSize = 12.sp)
            }
            FilledTonalButton(
                onClick = onEdit,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = tint.copy(alpha = 0.12f),
                    contentColor = tint
                )
            ) {
                Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, "Options", tint = DocColors.Muted)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("View") },
                        leadingIcon = { Icon(Icons.Default.Visibility, null) },
                        onClick = { menuExpanded = false; onOpen() }
                    )
                    DropdownMenuItem(
                        text = { Text("Share") },
                        leadingIcon = { Icon(Icons.Default.Share, null) },
                        onClick = { menuExpanded = false; onShare() }
                    )
                    DropdownMenuItem(
                        text = { Text("Open with external app") },
                        leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                        onClick = { menuExpanded = false; onOpenExternal() }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove from list", color = DocColors.Pdf) },
                        leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = DocColors.Pdf) },
                        onClick = { menuExpanded = false; onRemove() }
                    )
                }
            }
        }
    }
}
