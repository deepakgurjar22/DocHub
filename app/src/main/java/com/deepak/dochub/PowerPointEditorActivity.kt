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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import com.deepak.dochub.data.DocItem
import com.deepak.dochub.data.DocumentStore
import com.deepak.dochub.office.PptxEngine
import com.deepak.dochub.office.PresentationDeck
import com.deepak.dochub.office.SlideData
import com.deepak.dochub.ui.DocColors
import com.deepak.dochub.ui.DocHubTheme
import com.deepak.dochub.ui.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PowerPointEditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialUri: Uri? = intent.data
        val docName = intent.getStringExtra(DocumentStore.EXTRA_DOC_NAME)
            ?: initialUri?.let { DocumentStore.queryDisplayName(this, it) }
            ?: "Presentation.pptx"
        val docExt = (intent.getStringExtra(DocumentStore.EXTRA_DOC_EXT)
            ?: docName.substringAfterLast('.', "pptx")).lowercase()

        setContent {
            DocHubTheme {
                PowerPointEditorScreen(
                    uri = initialUri,
                    initialName = docName,
                    ext = docExt,
                    onClose = { finish() },
                    onLoad = {
                        withContext(Dispatchers.IO) {
                            if (initialUri == null) return@withContext PptxEngine.createBlank(docName.substringBeforeLast('.'))
                            if (docExt == "ppt") throw IllegalArgumentException("Legacy binary .ppt isn't supported natively yet. Convert to .pptx or open externally.")
                            val bytes = DocumentStore.readBytes(this@PowerPointEditorActivity, initialUri)
                            PptxEngine.read(bytes)
                        }
                    },
                    onSaveBytes = { targetUri, bytes ->
                        withContext(Dispatchers.IO) {
                            DocumentStore.writeBytes(this@PowerPointEditorActivity, targetUri, bytes)
                        }
                    },
                    onShare = { name, bytes ->
                        DocumentStore.shareBytes(this@PowerPointEditorActivity, name, "pptx", bytes)
                    },
                    onOpenExternal = {
                        if (initialUri != null) DocumentStore.openExternal(this@PowerPointEditorActivity, initialUri, docExt)
                    },
                    launchIo = { block -> lifecycleScope.launch { block() } }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PowerPointEditorScreen(
    uri: Uri?,
    initialName: String,
    ext: String,
    onClose: () -> Unit,
    onLoad: suspend () -> PresentationDeck,
    onSaveBytes: suspend (Uri, ByteArray) -> Boolean,
    onShare: (String, ByteArray) -> Unit,
    onOpenExternal: () -> Unit,
    launchIo: (suspend () -> Unit) -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var deck by remember { mutableStateOf<PresentationDeck?>(null) }
    val slides = remember { mutableStateListOf<SlideData>() }
    var activeIdx by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var presenting by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showStyleSheet by remember { mutableStateOf(false) }

    val saveAsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(DocumentStore.mimeFor("pptx"))
    ) { destUri ->
        val d = deck ?: return@rememberLauncherForActivityResult
        if (destUri != null) {
            launchIo {
                val outBytes = withContext(Dispatchers.IO) {
                    PptxEngine.write(d.copy(slides = slides.toMutableList()))
                }
                val ok = onSaveBytes(destUri, outBytes)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        val savedName = DocumentStore.queryDisplayName(context, destUri)
                        DocumentStore.upsertDoc(context, DocItem(destUri.toString(), savedName, "pptx"))
                        dirty = false
                        Toast.makeText(context, "Saved as $savedName", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(uri) {
        try {
            val loaded = onLoad()
            deck = loaded
            slides.clear()
            slides.addAll(loaded.slides)
            if (slides.isEmpty()) slides.add(SlideData(title = "Slide 1"))
        } catch (e: Exception) {
            errorMsg = e.message ?: "Unable to open presentation."
        } finally {
            loading = false
        }
    }

    val currentSlide = slides.getOrNull(activeIdx)
    fun updateSlide(transform: (SlideData) -> SlideData) {
        if (activeIdx in slides.indices) {
            slides[activeIdx] = transform(slides[activeIdx])
            dirty = true
        }
    }

    fun triggerSave() {
        val d = deck ?: return
        if (uri == null) {
            saveAsLauncher.launch(initialName)
            return
        }
        launchIo {
            val bytes = withContext(Dispatchers.IO) {
                PptxEngine.write(d.copy(slides = slides.toMutableList()))
            }
            val ok = onSaveBytes(uri, bytes)
            withContext(Dispatchers.Main) {
                if (ok) {
                    dirty = false
                    Toast.makeText(context, "Presentation saved", Toast.LENGTH_SHORT).show()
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
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = {
                    Column {
                        Text(initialName, maxLines = 1, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (dirty) "PowerPoint · Slide ${activeIdx + 1}/${slides.size} · Unsaved"
                            else "PowerPoint · Slide ${activeIdx + 1}/${slides.size}",
                            fontSize = 11.sp,
                            color = if (dirty) DocColors.PowerPoint else DocColors.Muted
                        )
                    }
                },
                actions = {
                    if (!loading && errorMsg == null && slides.isNotEmpty()) {
                        IconButton(onClick = { presenting = true }) {
                            Icon(Icons.Default.PlayArrow, "Present", tint = DocColors.PowerPoint)
                        }
                    }
                    Button(
                        onClick = ::triggerSave,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DocColors.PowerPoint),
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
                                text = { Text("Duplicate slide") },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                                onClick = {
                                    showMoreMenu = false
                                    val copy = slides[activeIdx].copy(id = java.util.UUID.randomUUID().toString())
                                    slides.add(activeIdx + 1, copy)
                                    activeIdx++
                                    dirty = true
                                }
                            )
                            if (slides.size > 1) {
                                DropdownMenuItem(
                                    text = { Text("Delete slide") },
                                    leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = DocColors.Pdf) },
                                    onClick = {
                                        showMoreMenu = false
                                        slides.removeAt(activeIdx)
                                        activeIdx = activeIdx.coerceAtMost(slides.lastIndex)
                                        dirty = true
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    showMoreMenu = false
                                    val d = deck ?: return@DropdownMenuItem
                                    launchIo {
                                        val bytes = withContext(Dispatchers.IO) {
                                            PptxEngine.write(d.copy(slides = slides.toMutableList()))
                                        }
                                        withContext(Dispatchers.Main) { onShare(initialName, bytes) }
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
                    LazyRow(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        itemsIndexed(slides, key = { _, s -> s.id }) { idx, s ->
                            val isSelected = idx == activeIdx
                            Box(
                                Modifier
                                    .width(104.dp)
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(parseHexColor(s.backgroundHex, Color.White))
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) DocColors.PowerPoint else DocColors.Border,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { activeIdx = idx }
                                    .padding(6.dp)
                            ) {
                                Column {
                                    Text(
                                        s.title.ifBlank { "Slide ${idx + 1}" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = parseHexColor(s.titleColorHex)
                                    )
                                    Text(
                                        s.body,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 7.sp,
                                        color = parseHexColor(s.bodyColorHex)
                                    )
                                }
                                Text(
                                    "${idx + 1}",
                                    fontSize = 8.sp,
                                    color = if (PptxEngine.isDarkHex(s.backgroundHex)) Color.White.copy(0.7f) else DocColors.Muted,
                                    modifier = Modifier.align(Alignment.BottomEnd)
                                )
                            }
                        }
                        item {
                            Box(
                                Modifier
                                    .width(64.dp)
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFFFF7ED))
                                    .border(1.dp, DocColors.PowerPoint.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                    .clickable {
                                        slides.add(
                                            SlideData(
                                                title = "Slide ${slides.size + 1}",
                                                body = "Point 1\nPoint 2",
                                                backgroundHex = "FFFFFF"
                                            )
                                        )
                                        activeIdx = slides.lastIndex
                                        dirty = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Add, null, tint = DocColors.PowerPoint, modifier = Modifier.size(20.dp))
                                    Text("New", fontSize = 10.sp, color = DocColors.PowerPoint, fontWeight = FontWeight.SemiBold)
                                }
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
                    CircularProgressIndicator(color = DocColors.PowerPoint)
                    Spacer(Modifier.height(12.dp))
                    Text("Opening presentation…", color = DocColors.Muted)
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
            currentSlide != null -> {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Live 16:9 Slide Preview Card
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        elevation = CardDefaults.cardElevation(4.dp),
                        colors = CardDefaults.cardColors(containerColor = parseHexColor(currentSlide.backgroundHex, Color.White)),
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(20.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                currentSlide.title.ifBlank { "Slide Title" },
                                fontSize = (currentSlide.titleSizePt * 0.62f).coerceIn(14f, 26f).sp,
                                fontWeight = if (currentSlide.titleBold) FontWeight.Bold else FontWeight.Normal,
                                color = parseHexColor(currentSlide.titleColorHex),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(10.dp))
                            val lines = currentSlide.body.split('\n')
                            lines.take(6).forEach { line ->
                                if (line.isNotBlank()) {
                                    Text(
                                        if (currentSlide.isBullets) "• $line" else line,
                                        fontSize = (currentSlide.bodySizePt * 0.62f).coerceIn(10f, 16f).sp,
                                        color = parseHexColor(currentSlide.bodyColorHex),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // Slide Controls Bar
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AssistChip(
                            onClick = { showStyleSheet = true },
                            label = { Text("Theme & Colors") },
                            leadingIcon = { Icon(Icons.Default.Palette, null, modifier = Modifier.size(16.dp)) }
                        )
                        FilterChip(
                            selected = currentSlide.isBullets,
                            onClick = { updateSlide { it.copy(isBullets = !it.isBullets) } },
                            label = { Text("Bullets") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, null, modifier = Modifier.size(16.dp)) }
                        )
                        FilterChip(
                            selected = currentSlide.titleBold,
                            onClick = { updateSlide { it.copy(titleBold = !it.titleBold) } },
                            label = { Text("Bold Title") }
                        )
                        if (activeIdx > 0) {
                            AssistChip(
                                onClick = {
                                    val moved = slides.removeAt(activeIdx)
                                    activeIdx--
                                    slides.add(activeIdx, moved)
                                    dirty = true
                                },
                                label = { Text("Move Left") }
                            )
                        }
                        if (activeIdx < slides.lastIndex) {
                            AssistChip(
                                onClick = {
                                    val moved = slides.removeAt(activeIdx)
                                    activeIdx++
                                    slides.add(activeIdx, moved)
                                    dirty = true
                                },
                                label = { Text("Move Right") }
                            )
                        }
                    }

                    // Editable Fields
                    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                value = currentSlide.title,
                                onValueChange = { v -> updateSlide { it.copy(title = v) } },
                                label = { Text("Slide Title") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp)
                            )
                            OutlinedTextField(
                                value = currentSlide.body,
                                onValueChange = { v -> updateSlide { it.copy(body = v) } },
                                label = { Text("Body Content (one bullet per line)") },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                                shape = RoundedCornerShape(10.dp)
                            )
                            OutlinedTextField(
                                value = currentSlide.notes,
                                onValueChange = { v -> updateSlide { it.copy(notes = v) } },
                                label = { Text("Speaker Notes") },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp),
                                shape = RoundedCornerShape(10.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showStyleSheet && currentSlide != null) {
        val bgPresets = listOf("FFFFFF", "F8FAFC", "EEF2FF", "FEF3C7", "1E293B", "0F172A", "1E3A8A", "14532D", "7C2D12")
        val textPresets = listOf("18213A", "334155", "FFFFFF", "E2E8F0", "2563EB", "EA580C", "16A34A", "FDE68A")
        AlertDialog(
            onDismissRequest = { showStyleSheet = false },
            title = { Text("Slide Style") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Background", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        bgPresets.forEach { hex ->
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(parseHexColor(hex))
                                    .border(
                                        if (currentSlide.backgroundHex == hex) 2.5.dp else 1.dp,
                                        if (currentSlide.backgroundHex == hex) DocColors.PowerPoint else DocColors.Border,
                                        CircleShape
                                    )
                                    .clickable {
                                        val isDark = PptxEngine.isDarkHex(hex)
                                        updateSlide {
                                            it.copy(
                                                backgroundHex = hex,
                                                titleColorHex = if (isDark) "FFFFFF" else "18213A",
                                                bodyColorHex = if (isDark) "CBD5E1" else "334155"
                                            )
                                        }
                                    }
                            )
                        }
                    }
                    Text("Title Color", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        textPresets.forEach { hex ->
                            Box(
                                Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(parseHexColor(hex))
                                    .border(1.dp, DocColors.Border, CircleShape)
                                    .clickable { updateSlide { it.copy(titleColorHex = hex) } }
                            )
                        }
                    }
                    Text("Title Size: ${currentSlide.titleSizePt.toInt()} pt", fontSize = 13.sp)
                    Slider(
                        value = currentSlide.titleSizePt,
                        onValueChange = { v -> updateSlide { it.copy(titleSizePt = v) } },
                        valueRange = 18f..54f
                    )
                    Text("Body Size: ${currentSlide.bodySizePt.toInt()} pt", fontSize = 13.sp)
                    Slider(
                        value = currentSlide.bodySizePt,
                        onValueChange = { v -> updateSlide { it.copy(bodySizePt = v) } },
                        valueRange = 11f..32f
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showStyleSheet = false }) { Text("Done") } }
        )
    }

    if (presenting && slides.isNotEmpty()) {
        val pagerState = rememberPagerState(initialPage = activeIdx, pageCount = { slides.size })
        Dialog(
            onDismissRequest = { presenting = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                    val s = slides[page]
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        Card(
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(containerColor = parseHexColor(s.backgroundHex, Color.White)),
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        ) {
                            Column(
                                Modifier.fillMaxSize().padding(28.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    s.title,
                                    fontSize = (s.titleSizePt * 0.72f).coerceIn(16f, 32f).sp,
                                    fontWeight = if (s.titleBold) FontWeight.Bold else FontWeight.Normal,
                                    color = parseHexColor(s.titleColorHex)
                                )
                                Spacer(Modifier.height(12.dp))
                                s.body.split('\n').filter { it.isNotBlank() }.forEach { line ->
                                    Text(
                                        if (s.isBullets) "• $line" else line,
                                        fontSize = (s.bodySizePt * 0.72f).coerceIn(12f, 20f).sp,
                                        color = parseHexColor(s.bodyColorHex),
                                        modifier = Modifier.padding(vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                IconButton(
                    onClick = { presenting = false },
                    modifier = Modifier.align(Alignment.TopEnd).padding(20.dp).background(Color.Black.copy(0.5f), CircleShape)
                ) { Icon(Icons.Default.Close, "Exit slideshow", tint = Color.White) }
                Text(
                    "${pagerState.currentPage + 1} / ${slides.size}",
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(20.dp)
                )
            }
        }
    }
}
