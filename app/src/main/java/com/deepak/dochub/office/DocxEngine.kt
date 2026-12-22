package com.deepak.dochub.office

import java.util.UUID

enum class ParagraphStyle(val label: String, val xmlVal: String?) {
    NORMAL("Normal", null),
    TITLE("Title", "Title"),
    HEADING_1("Heading 1", "Heading1"),
    HEADING_2("Heading 2", "Heading2"),
    HEADING_3("Heading 3", "Heading3"),
    QUOTE("Quote", "Quote");

    companion object {
        fun fromXml(value: String?): ParagraphStyle {
            val v = value?.lowercase().orEmpty()
            return when {
                v == "title" -> TITLE
                v.startsWith("heading1") || v == "heading 1" || v == "h1" -> HEADING_1
                v.startsWith("heading2") || v == "heading 2" || v == "h2" -> HEADING_2
                v.startsWith("heading3") || v == "heading 3" || v == "h3" -> HEADING_3
                v.contains("quote") -> QUOTE
                else -> NORMAL
            }
        }
    }
}

enum class TextAlignMode(val label: String, val xmlVal: String) {
    LEFT("Left", "left"),
    CENTER("Center", "center"),
    RIGHT("Right", "right");

    companion object {
        fun fromXml(value: String?): TextAlignMode = when (value?.lowercase()) {
            "center" -> CENTER
            "right", "end" -> RIGHT
            else -> LEFT
        }
    }
}

sealed interface WordBlock {
    val id: String
}

data class WordParagraph(
    override val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val style: ParagraphStyle = ParagraphStyle.NORMAL,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val colorHex: String = "1F2937",
    val fontSizePt: Float? = null,
    val alignment: TextAlignMode = TextAlignMode.LEFT,
    val isBullet: Boolean = false
) : WordBlock

data class WordTable(
    override val id: String = UUID.randomUUID().toString(),
    val rows: List<List<String>>
) : WordBlock

data class WordDocument(
    val blocks: List<WordBlock>,
    val originalBytes: ByteArray? = null,
    val sectPrXml: String? = null,
    val isPlainText: Boolean = false
)

object DocxEngine {

    fun createBlank(title: String = "Untitled Document"): WordDocument = WordDocument(
        blocks = listOf(
            WordParagraph(text = title, style = ParagraphStyle.TITLE, bold = true, colorHex = "18213A"),
            WordParagraph(text = "Start writing your document here…", style = ParagraphStyle.NORMAL)
        )
    )

    fun readPlainText(bytes: ByteArray): WordDocument {
        val text = bytes.toString(Charsets.UTF_8)
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val blocks = if (lines.isEmpty()) listOf(WordParagraph()) else lines.map { WordParagraph(text = it) }
        return WordDocument(blocks = blocks, isPlainText = true)
    }

    fun writePlainText(doc: WordDocument): ByteArray {
        val sb = StringBuilder()
        doc.blocks.forEachIndexed { idx, block ->
            if (idx > 0) sb.append('\n')
            when (block) {
                is WordParagraph -> {
                    if (block.isBullet) sb.append("• ")
                    sb.append(block.text)
                }
                is WordTable -> {
                    block.rows.forEachIndexed { rIdx, row ->
                        if (rIdx > 0) sb.append('\n')
                        sb.append(row.joinToString("\t"))
                    }
                }
            }
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Best-effort readable text extractor for legacy binary .doc files so users
     * can inspect and convert them into an editable .docx inside DocHub.
     */
    fun readLegacyDocBestEffort(bytes: ByteArray): WordDocument {
        val ascii = StringBuilder()
        val paragraphs = mutableListOf<String>()
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b in 32..126 || b == 9) {
                ascii.append(b.toChar())
            } else if ((b == 13 || b == 10) && ascii.length >= 4) {
                val candidate = ascii.toString().trim()
                if (candidate.length >= 4 && candidate.any { it.isLetterOrDigit() }) {
                    paragraphs.add(candidate)
                }
                ascii.setLength(0)
            } else {
                if (ascii.length >= 20) {
                    val candidate = ascii.toString().trim()
                    if (candidate.any { it.isLetter() } && !candidate.startsWith("Root Entry")) {
                        paragraphs.add(candidate)
                    }
                }
                ascii.setLength(0)
            }
            i++
        }
        if (ascii.length >= 12) paragraphs.add(ascii.toString().trim())

        val cleaned = paragraphs
            .filterNot { it.contains("Microsoft Word") && it.length < 40 }
            .filterNot { it.all { ch -> ch == '_' || ch == '-' || ch == '=' || ch == '.' } }
            .distinct()
            .take(300)

        val blocks = if (cleaned.isEmpty()) {
            listOf(WordParagraph(text = "Could not extract text from legacy .doc file. Try opening in an external editor or saving as .docx."))
        } else {
            cleaned.map { WordParagraph(text = it) }
        }
        return WordDocument(blocks = blocks)
    }

    fun read(bytes: ByteArray): WordDocument {
        val entries = XmlUtil.readZipEntries(bytes)
        val docXmlBytes = entries["word/document.xml"]
            ?: throw IllegalArgumentException("Invalid .docx file: missing word/document.xml")

        val xmlDoc = XmlUtil.parseXml(docXmlBytes)
        val body = XmlUtil.firstChild(xmlDoc.documentElement, "body")
            ?: return WordDocument(listOf(WordParagraph()), originalBytes = bytes)

        val blocks = mutableListOf<WordBlock>()
        for (child in XmlUtil.childElements(body)) {
            when (XmlUtil.localName(child)) {
                "p" -> blocks.add(parseParagraph(child))
                "tbl" -> {
                    val rows = XmlUtil.childElements(child, "tr").map { tr ->
                        XmlUtil.childElements(tr, "tc").map { tc ->
                            XmlUtil.childElements(tc, "p").joinToString("\n") { p ->
                                extractParagraphText(p)
                            }
                        }
                    }.filter { it.isNotEmpty() }
                    if (rows.isNotEmpty()) blocks.add(WordTable(rows = rows))
                }
            }
        }

        val sectPrRaw = extractSectPr(docXmlBytes.toString(Charsets.UTF_8))
        if (blocks.isEmpty()) blocks.add(WordParagraph())
        return WordDocument(blocks = blocks, originalBytes = bytes, sectPrXml = sectPrRaw)
    }

    private fun extractParagraphText(pEl: org.w3c.dom.Element): String {
        val sb = StringBuilder()
        for (child in XmlUtil.childElements(pEl)) {
            when (XmlUtil.localName(child)) {
                "r" -> {
                    val rNodes = child.childNodes
                    for (j in 0 until rNodes.length) {
                        val rn = rNodes.item(j)
                        if (rn is org.w3c.dom.Element) {
                            when (XmlUtil.localName(rn)) {
                                "t" -> sb.append(rn.textContent ?: "")
                                "tab" -> sb.append("\t")
                                "br", "cr" -> sb.append("\n")
                            }
                        }
                    }
                }
                "hyperlink", "ins" -> {
                    for (inner in XmlUtil.descendants(child, "t")) {
                        sb.append(inner.textContent ?: "")
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun parseParagraph(pEl: org.w3c.dom.Element): WordParagraph {
        val pPr = XmlUtil.firstChild(pEl, "pPr")
        val styleVal = pPr?.let { XmlUtil.firstChild(it, "pStyle") }?.let { XmlUtil.attr(it, "val") }
        val style = ParagraphStyle.fromXml(styleVal)
        val jcVal = pPr?.let { XmlUtil.firstChild(it, "jc") }?.let { XmlUtil.attr(it, "val") }
        val alignment = TextAlignMode.fromXml(jcVal)
        val isBullet = pPr?.let { XmlUtil.firstChild(it, "numPr") } != null

        val runs = XmlUtil.descendants(pEl, "r")
        val totalRuns = runs.size
        var boldCount = 0
        var italicCount = 0
        var underlineCount = 0
        var firstColor: String? = null
        var firstSizePt: Float? = null

        for (r in runs) {
            val rPr = XmlUtil.firstChild(r, "rPr") ?: continue
            val bEl = XmlUtil.firstChild(rPr, "b")
            if (bEl != null && XmlUtil.attr(bEl, "val") != "0" && XmlUtil.attr(bEl, "val") != "false") boldCount++
            val iEl = XmlUtil.firstChild(rPr, "i")
            if (iEl != null && XmlUtil.attr(iEl, "val") != "0" && XmlUtil.attr(iEl, "val") != "false") italicCount++
            val uEl = XmlUtil.firstChild(rPr, "u")
            if (uEl != null && XmlUtil.attr(uEl, "val") != "none") underlineCount++
            if (firstColor == null) {
                val c = XmlUtil.firstChild(rPr, "color")?.let { XmlUtil.attr(it, "val") }
                if (!c.isNullOrBlank() && c != "auto") firstColor = XmlUtil.cleanHexColor(c)
            }
            if (firstSizePt == null) {
                val sz = XmlUtil.firstChild(rPr, "sz")?.let { XmlUtil.attr(it, "val") }?.toFloatOrNull()
                if (sz != null && sz > 0f) firstSizePt = sz / 2f
            }
        }

        val text = extractParagraphText(pEl)
        return WordParagraph(
            text = text,
            style = style,
            bold = totalRuns > 0 && boldCount > totalRuns / 2,
            italic = totalRuns > 0 && italicCount > totalRuns / 2,
            underline = totalRuns > 0 && underlineCount > totalRuns / 2,
            colorHex = firstColor ?: "1F2937",
            fontSizePt = firstSizePt,
            alignment = alignment,
            isBullet = isBullet
        )
    }

    private fun extractSectPr(rawXml: String): String? {
        val regex = Regex("<w:sectPr[\\s\\S]*?</w:sectPr>")
        return regex.findAll(rawXml).lastOrNull()?.value
    }

    fun write(doc: WordDocument): ByteArray {
        val sectPr = doc.sectPrXml ?: DEFAULT_SECT_PR
        val documentXml = buildDocumentXml(doc.blocks, sectPr)

        val entries = if (doc.originalBytes != null) {
            XmlUtil.readZipEntries(doc.originalBytes)
        } else {
            defaultPackageEntries()
        }
        entries["word/document.xml"] = documentXml.toByteArray(Charsets.UTF_8)
        entries.putIfAbsent("[Content_Types].xml", CONTENT_TYPES_XML.toByteArray(Charsets.UTF_8))
        entries.putIfAbsent("_rels/.rels", ROOT_RELS_XML.toByteArray(Charsets.UTF_8))
        entries.putIfAbsent("word/_rels/document.xml.rels", DOC_RELS_XML.toByteArray(Charsets.UTF_8))
        entries.putIfAbsent("word/styles.xml", STYLES_XML.toByteArray(Charsets.UTF_8))
        return XmlUtil.writeZipEntries(entries)
    }

    private fun buildDocumentXml(blocks: List<WordBlock>, sectPr: String): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
        append("<w:body>")
        for (block in blocks) {
            when (block) {
                is WordParagraph -> appendParagraphXml(this, block)
                is WordTable -> appendTableXml(this, block)
            }
        }
        if (blocks.isEmpty()) append("<w:p/>")
        append(sectPr)
        append("</w:body></w:document>")
    }

    private fun appendParagraphXml(sb: StringBuilder, p: WordParagraph) {
        sb.append("<w:p>")
        sb.append("<w:pPr>")
        p.style.xmlVal?.let { sb.append("""<w:pStyle w:val="$it"/>""") }
        if (p.isBullet) {
            sb.append("""<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>""")
        }
        if (p.alignment != TextAlignMode.LEFT) {
            sb.append("""<w:jc w:val="${p.alignment.xmlVal}"/>""")
        }
        if (p.style == ParagraphStyle.QUOTE) {
            sb.append("""<w:ind w:left="480"/>""")
            sb.append("""<w:pBdr><w:left w:val="single" w:sz="18" w:space="12" w:color="3B5BDB"/></w:pBdr>""")
        }
        sb.append("</w:pPr>")

        val lines = p.text.split('\n')
        sb.append("<w:r><w:rPr>")
        if (p.bold || p.style == ParagraphStyle.TITLE) sb.append("<w:b/>")
        if (p.italic || p.style == ParagraphStyle.QUOTE) sb.append("<w:i/>")
        if (p.underline) sb.append("""<w:u w:val="single"/>""")
        val hex = XmlUtil.cleanHexColor(p.colorHex)
        if (hex != "1F2937" && hex != "000000") sb.append("""<w:color w:val="$hex"/>""")
        val sizePt = p.fontSizePt ?: when (p.style) {
            ParagraphStyle.TITLE -> 24f
            ParagraphStyle.HEADING_1 -> 18f
            ParagraphStyle.HEADING_2 -> 15f
            ParagraphStyle.HEADING_3 -> 13f
            ParagraphStyle.QUOTE -> 11f
            ParagraphStyle.NORMAL -> 11f
        }
        sb.append("""<w:sz w:val="${(sizePt * 2).toInt()}"/><w:szCs w:val="${(sizePt * 2).toInt()}"/>""")
        sb.append("</w:rPr>")
        lines.forEachIndexed { idx, line ->
            if (idx > 0) sb.append("<w:br/>")
            sb.append("""<w:t xml:space="preserve">""").append(XmlUtil.escapeXml(line)).append("</w:t>")
        }
        sb.append("</w:r></w:p>")
    }

    private fun appendTableXml(sb: StringBuilder, table: WordTable) {
        val cols = table.rows.maxOfOrNull { it.size } ?: 1
        val colWidth = (9360 / cols.coerceAtLeast(1)).coerceAtLeast(800)
        sb.append("<w:tbl><w:tblPr>")
        sb.append("""<w:tblW w:w="9360" w:type="dxa"/>""")
        sb.append("""<w:tblBorders>""")
        listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach { side ->
            sb.append("""<w:$side w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""")
        }
        sb.append("</w:tblBorders></w:tblPr>")
        sb.append("<w:tblGrid>")
        repeat(cols) { sb.append("""<w:gridCol w:w="$colWidth"/>""") }
        sb.append("</w:tblGrid>")

        table.rows.forEachIndexed { rIdx, row ->
            sb.append("<w:tr>")
            for (cIdx in 0 until cols) {
                val cellText = row.getOrElse(cIdx) { "" }
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"$colWidth\" w:type=\"dxa\"/>")
                if (rIdx == 0) sb.append("""<w:shd w:val="clear" w:color="auto" w:fill="EEF2FF"/>""")
                sb.append("</w:tcPr><w:p><w:r>")
                if (rIdx == 0) sb.append("<w:rPr><w:b/></w:rPr>")
                sb.append("""<w:t xml:space="preserve">""").append(XmlUtil.escapeXml(cellText)).append("</w:t>")
                sb.append("</w:r></w:p></w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
    }

    private fun defaultPackageEntries(): LinkedHashMap<String, ByteArray> = linkedMapOf(
        "[Content_Types].xml" to CONTENT_TYPES_XML.toByteArray(Charsets.UTF_8),
        "_rels/.rels" to ROOT_RELS_XML.toByteArray(Charsets.UTF_8),
        "word/_rels/document.xml.rels" to DOC_RELS_XML.toByteArray(Charsets.UTF_8),
        "word/styles.xml" to STYLES_XML.toByteArray(Charsets.UTF_8),
        "word/numbering.xml" to NUMBERING_XML.toByteArray(Charsets.UTF_8)
    )

    private const val DEFAULT_SECT_PR =
        """<w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>"""

    private const val CONTENT_TYPES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
  <Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>
</Types>"""

    private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

    private const val DOC_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>
</Relationships>"""

    private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:sz w:val="22"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="160"/></w:pPr><w:rPr><w:b/><w:sz w:val="48"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="240" w:after="100"/></w:pPr><w:rPr><w:b/><w:sz w:val="36"/><w:color w:val="1E293B"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="200" w:after="80"/></w:pPr><w:rPr><w:b/><w:sz w:val="30"/><w:color w:val="334155"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="160" w:after="60"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/><w:color w:val="475569"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Quote"><w:name w:val="Quote"/><w:basedOn w:val="Normal"/><w:rPr><w:i/><w:color w:val="475569"/></w:rPr></w:style>
</w:styles>"""

    private const val NUMBERING_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:abstractNum w:abstractNumId="0">
    <w:lvl w:ilvl="0">
      <w:start w:val="1"/>
      <w:numFmt w:val="bullet"/>
      <w:lvlText w:val="•"/>
      <w:lvlJc w:val="left"/>
      <w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
    </w:lvl>
  </w:abstractNum>
  <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>
</w:numbering>"""
}
