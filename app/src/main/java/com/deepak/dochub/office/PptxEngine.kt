package com.deepak.dochub.office

import java.util.UUID

data class SlideData(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val body: String = "",
    val notes: String = "",
    val backgroundHex: String = "FFFFFF",
    val titleColorHex: String = "18213A",
    val bodyColorHex: String = "334155",
    val titleSizePt: Float = 30f,
    val bodySizePt: Float = 18f,
    val titleBold: Boolean = true,
    val isBullets: Boolean = true
)

data class PresentationDeck(
    val slides: MutableList<SlideData>,
    val widthEmu: Long = 12192000L,   // Standard 16:9 widescreen (13.333 in)
    val heightEmu: Long = 6858000L,   // Standard 16:9 widescreen (7.5 in)
    val originalBytes: ByteArray? = null
)

object PptxEngine {

    fun createBlank(title: String = "New Presentation"): PresentationDeck = PresentationDeck(
        slides = mutableListOf(
            SlideData(
                title = title,
                body = "Tap here to add your subtitle or talking points",
                notes = "Opening slide notes",
                backgroundHex = "1E293B",
                titleColorHex = "FFFFFF",
                bodyColorHex = "CBD5E1",
                titleSizePt = 36f,
                bodySizePt = 18f,
                isBullets = false
            ),
            SlideData(
                title = "Key Points",
                body = "First important point\nSecond important point\nThird important point",
                notes = "",
                backgroundHex = "FFFFFF",
                titleColorHex = "18213A",
                bodyColorHex = "334155",
                titleSizePt = 28f,
                bodySizePt = 18f,
                isBullets = true
            )
        )
    )

    fun read(bytes: ByteArray): PresentationDeck {
        val entries = XmlUtil.readZipEntries(bytes)
        val presBytes = entries["ppt/presentation.xml"]
            ?: throw IllegalArgumentException("Invalid .pptx file: missing ppt/presentation.xml")

        val presDoc = XmlUtil.parseXml(presBytes)
        val sldSz = XmlUtil.firstChild(presDoc.documentElement, "sldSz")
        val widthEmu = sldSz?.let { XmlUtil.attr(it, "cx")?.toLongOrNull() } ?: 12192000L
        val heightEmu = sldSz?.let { XmlUtil.attr(it, "cy")?.toLongOrNull() } ?: 6858000L

        val relMap = mutableMapOf<String, String>()
        entries["ppt/_rels/presentation.xml.rels"]?.let { relBytes ->
            val relDoc = XmlUtil.parseXml(relBytes)
            for (rel in XmlUtil.descendants(relDoc.documentElement, "Relationship")) {
                val id = XmlUtil.attr(rel, "Id") ?: continue
                val target = XmlUtil.attr(rel, "Target") ?: continue
                relMap[id] = if (target.startsWith("/")) target.trimStart('/') else XmlUtil.normalizeZipPath("ppt/$target")
            }
        }

        val slidePaths = mutableListOf<String>()
        val sldIdLst = XmlUtil.firstChild(presDoc.documentElement, "sldIdLst")
        if (sldIdLst != null) {
            for (sldId in XmlUtil.childElements(sldIdLst, "sldId")) {
                val rId = XmlUtil.attr(sldId, "id")
                val target = rId?.let { relMap[it] }
                if (target != null && entries.containsKey(target)) slidePaths.add(target)
            }
        }
        if (slidePaths.isEmpty()) {
            slidePaths.addAll(
                entries.keys
                    .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
                    .sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
            )
        }

        val slides = slidePaths.mapIndexed { idx, path ->
            val slideBytes = entries[path]!!
            val notesText = readSlideNotes(entries, path)
            parseSlide(slideBytes, idx, notesText)
        }.toMutableList()

        if (slides.isEmpty()) slides.add(SlideData(title = "Slide 1"))
        return PresentationDeck(slides = slides, widthEmu = widthEmu, heightEmu = heightEmu, originalBytes = bytes)
    }

    private fun readSlideNotes(entries: Map<String, ByteArray>, slidePath: String): String {
        val fileName = slidePath.substringAfterLast('/')
        val relPath = "ppt/slides/_rels/$fileName.rels"
        val relBytes = entries[relPath] ?: return ""
        val relDoc = XmlUtil.parseXml(relBytes)
        val notesTarget = XmlUtil.descendants(relDoc.documentElement, "Relationship")
            .firstOrNull { (XmlUtil.attr(it, "Type") ?: "").contains("notesSlide") }
            ?.let { XmlUtil.attr(it, "Target") } ?: return ""
        val resolved = XmlUtil.normalizeZipPath("ppt/slides/$notesTarget")
        val notesBytes = entries[resolved] ?: return ""
        val notesDoc = XmlUtil.parseXml(notesBytes)
        val texts = mutableListOf<String>()
        for (sp in XmlUtil.descendants(notesDoc.documentElement, "sp")) {
            val phType = XmlUtil.descendants(sp, "ph").firstOrNull()?.let { XmlUtil.attr(it, "type") }
            if (phType == "sldNum" || phType == "sldImg") continue
            val t = XmlUtil.descendants(sp, "p").joinToString("\n") { p ->
                XmlUtil.descendants(p, "t").joinToString("") { it.textContent ?: "" }
            }.trim()
            if (t.isNotEmpty()) texts.add(t)
        }
        return texts.joinToString("\n")
    }

    private fun parseSlide(bytes: ByteArray, index: Int, notes: String): SlideData {
        val doc = XmlUtil.parseXml(bytes)
        var bgHex = "FFFFFF"
        val bg = XmlUtil.descendants(doc.documentElement, "bg").firstOrNull()
        bg?.let {
            val srgb = XmlUtil.descendants(it, "srgbClr").firstOrNull()?.let { c -> XmlUtil.attr(c, "val") }
            if (!srgb.isNullOrBlank()) bgHex = XmlUtil.cleanHexColor(srgb, "FFFFFF")
        }

        val shapes = XmlUtil.descendants(doc.documentElement, "sp")
        var title = ""
        var titleColor = if (isDarkHex(bgHex)) "FFFFFF" else "18213A"
        var titleSize = 30f
        var titleBold = true
        val bodyParts = mutableListOf<String>()
        var bodyColor = if (isDarkHex(bgHex)) "E2E8F0" else "334155"
        var bodySize = 18f

        shapes.forEachIndexed { sIdx, sp ->
            val phType = XmlUtil.descendants(sp, "ph").firstOrNull()?.let { XmlUtil.attr(it, "type") }
            val paragraphs = XmlUtil.descendants(sp, "p").map { p ->
                XmlUtil.descendants(p, "t").joinToString("") { it.textContent ?: "" }
            }.filter { it.isNotBlank() }
            if (paragraphs.isEmpty()) return@forEachIndexed
            val text = paragraphs.joinToString("\n")

            val firstRPr = XmlUtil.descendants(sp, "rPr").firstOrNull()
            val sz = firstRPr?.let { XmlUtil.attr(it, "sz")?.toFloatOrNull()?.div(100f) }
            val clr = firstRPr?.let { XmlUtil.descendants(it, "srgbClr").firstOrNull()?.let { c -> XmlUtil.attr(c, "val") } }
            val bld = firstRPr?.let { XmlUtil.attr(it, "b") == "1" || XmlUtil.attr(it, "b") == "true" }

            val isTitleShape = phType == "title" || phType == "ctrTitle" || (title.isEmpty() && sIdx == 0 && phType != "body" && phType != "subTitle")
            if (isTitleShape && title.isEmpty()) {
                title = text
                if (sz != null && sz in 8f..96f) titleSize = sz
                if (!clr.isNullOrBlank()) titleColor = XmlUtil.cleanHexColor(clr, titleColor)
                if (bld != null) titleBold = bld
            } else {
                bodyParts.add(text)
                if (sz != null && sz in 8f..72f) bodySize = sz
                if (!clr.isNullOrBlank()) bodyColor = XmlUtil.cleanHexColor(clr, bodyColor)
            }
        }

        return SlideData(
            title = title.ifEmpty { if (bodyParts.isEmpty()) "Slide ${index + 1}" else "" },
            body = bodyParts.joinToString("\n"),
            notes = notes,
            backgroundHex = bgHex,
            titleColorHex = titleColor,
            bodyColorHex = bodyColor,
            titleSizePt = titleSize,
            bodySizePt = bodySize,
            titleBold = titleBold,
            isBullets = bodyParts.joinToString("\n").contains('\n')
        )
    }

    fun isDarkHex(hex: String): Boolean {
        val c = XmlUtil.cleanHexColor(hex, "FFFFFF")
        val r = c.substring(0, 2).toInt(16)
        val g = c.substring(2, 4).toInt(16)
        val b = c.substring(4, 6).toInt(16)
        return (0.299 * r + 0.587 * g + 0.114 * b) < 130
    }

    fun write(deck: PresentationDeck): ByteArray {
        val slides = if (deck.slides.isEmpty()) listOf(SlideData(title = "Slide 1")) else deck.slides
        val entries = LinkedHashMap<String, ByteArray>()
        entries["[Content_Types].xml"] = buildContentTypesXml(slides).toByteArray(Charsets.UTF_8)
        entries["_rels/.rels"] = ROOT_RELS_XML.toByteArray(Charsets.UTF_8)
        entries["ppt/presentation.xml"] = buildPresentationXml(slides, deck.widthEmu, deck.heightEmu).toByteArray(Charsets.UTF_8)
        entries["ppt/_rels/presentation.xml.rels"] = buildPresentationRelsXml(slides.size).toByteArray(Charsets.UTF_8)
        entries["ppt/slideMasters/slideMaster1.xml"] = SLIDE_MASTER_XML.toByteArray(Charsets.UTF_8)
        entries["ppt/slideMasters/_rels/slideMaster1.xml.rels"] = SLIDE_MASTER_RELS_XML.toByteArray(Charsets.UTF_8)
        entries["ppt/slideLayouts/slideLayout1.xml"] = SLIDE_LAYOUT_XML.toByteArray(Charsets.UTF_8)
        entries["ppt/slideLayouts/_rels/slideLayout1.xml.rels"] = SLIDE_LAYOUT_RELS_XML.toByteArray(Charsets.UTF_8)
        entries["ppt/theme/theme1.xml"] = THEME_XML.toByteArray(Charsets.UTF_8)

        slides.forEachIndexed { idx, slide ->
            val n = idx + 1
            entries["ppt/slides/slide$n.xml"] = buildSlideXml(slide, deck.widthEmu, deck.heightEmu).toByteArray(Charsets.UTF_8)
            val hasNotes = slide.notes.isNotBlank()
            entries["ppt/slides/_rels/slide$n.xml.rels"] = buildSlideRelsXml(n, hasNotes).toByteArray(Charsets.UTF_8)
            if (hasNotes) {
                entries["ppt/notesSlides/notesSlide$n.xml"] = buildNotesSlideXml(slide.notes).toByteArray(Charsets.UTF_8)
                entries["ppt/notesSlides/_rels/notesSlide$n.xml.rels"] = buildNotesRelsXml(n).toByteArray(Charsets.UTF_8)
            }
        }
        return XmlUtil.writeZipEntries(entries)
    }

    private fun buildSlideXml(slide: SlideData, w: Long, h: Long): String {
        val marginX = (w * 0.075).toLong()
        val contentW = w - marginX * 2
        val titleY = (h * 0.10).toLong()
        val titleH = (h * 0.22).toLong()
        val bodyY = (h * 0.34).toLong()
        val bodyH = (h * 0.54).toLong()

        val bgHex = XmlUtil.cleanHexColor(slide.backgroundHex, "FFFFFF")
        val titleHex = XmlUtil.cleanHexColor(slide.titleColorHex, "18213A")
        val bodyHex = XmlUtil.cleanHexColor(slide.bodyColorHex, "334155")
        val titleSz = (slide.titleSizePt * 100).toInt().coerceIn(1000, 9600)
        val bodySz = (slide.bodySizePt * 100).toInt().coerceIn(800, 7200)
        val boldAttr = if (slide.titleBold) "1" else "0"

        return buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
            append("<p:cSld>")
            append("""<p:bg><p:bgPr><a:solidFill><a:srgbClr val="$bgHex"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>""")
            append("<p:spTree>")
            append("""<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>""")
            append("""<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>""")

            // Title shape
            append("""<p:sp><p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>""")
            append("""<p:spPr><a:xfrm><a:off x="$marginX" y="$titleY"/><a:ext cx="$contentW" cy="$titleH"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>""")
            append("<p:txBody><a:bodyPr anchor=\"b\"/><a:lstStyle/>")
            val titleLines = slide.title.split('\n').ifEmpty { listOf("") }
            for (line in titleLines) {
                append("""<a:p><a:r><a:rPr lang="en-US" sz="$titleSz" b="$boldAttr"><a:solidFill><a:srgbClr val="$titleHex"/></a:solidFill></a:rPr><a:t>${XmlUtil.escapeXml(line)}</a:t></a:r></a:p>""")
            }
            append("</p:txBody></p:sp>")

            // Body shape
            append("""<p:sp><p:nvSpPr><p:cNvPr id="3" name="Content"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr>""")
            append("""<p:spPr><a:xfrm><a:off x="$marginX" y="$bodyY"/><a:ext cx="$contentW" cy="$bodyH"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>""")
            append("<p:txBody><a:bodyPr wrap=\"square\"/><a:lstStyle/>")
            val bodyLines = slide.body.split('\n')
            for (line in bodyLines) {
                val bullet = if (slide.isBullets && line.isNotBlank()) """<a:buChar char="•"/>""" else """<a:buNone/>"""
                append("""<a:p><a:pPr>$bullet</a:pPr><a:r><a:rPr lang="en-US" sz="$bodySz"><a:solidFill><a:srgbClr val="$bodyHex"/></a:solidFill></a:rPr><a:t>${XmlUtil.escapeXml(line)}</a:t></a:r></a:p>""")
            }
            append("</p:txBody></p:sp>")
            append("</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>")
        }
    }

    private fun buildNotesSlideXml(notes: String): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<p:notes xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
        append("""<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>""")
        append("""<p:sp><p:nvSpPr><p:cNvPr id="2" name="Notes"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/>""")
        for (line in notes.split('\n')) {
            append("""<a:p><a:r><a:rPr lang="en-US" sz="1200"/><a:t>${XmlUtil.escapeXml(line)}</a:t></a:r></a:p>""")
        }
        append("</p:txBody></p:sp></p:spTree></p:cSld></p:notes>")
    }

    private fun buildPresentationXml(slides: List<SlideData>, w: Long, h: Long): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
        append("""<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>""")
        append("<p:sldIdLst>")
        slides.forEachIndexed { idx, _ ->
            append("""<p:sldId id="${256 + idx}" r:id="rId${idx + 2}"/>""")
        }
        append("</p:sldIdLst>")
        append("""<p:sldSz cx="$w" cy="$h" type="screen16x9"/>""")
        append("""<p:notesSz cx="6858000" cy="9144000"/>""")
        append("</p:presentation>")
    }

    private fun buildPresentationRelsXml(slideCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
        for (i in 1..slideCount) {
            append("""<Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$i.xml"/>""")
        }
        append("""<Relationship Id="rId${slideCount + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""")
        append("</Relationships>")
    }

    private fun buildSlideRelsXml(slideNum: Int, hasNotes: Boolean): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>""")
        if (hasNotes) {
            append("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="../notesSlides/notesSlide$slideNum.xml"/>""")
        }
        append("</Relationships>")
    }

    private fun buildNotesRelsXml(slideNum: Int): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="../slides/slide$slideNum.xml"/>
</Relationships>"""

    private fun buildContentTypesXml(slides: List<SlideData>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
        append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
        append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
        append("""<Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
        slides.forEachIndexed { idx, s ->
            val n = idx + 1
            append("""<Override PartName="/ppt/slides/slide$n.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
            if (s.notes.isNotBlank()) {
                append("""<Override PartName="/ppt/notesSlides/notesSlide$n.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.notesSlide+xml"/>""")
            }
        }
        append("</Types>")
    }

    private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""

    private const val SLIDE_MASTER_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
  <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
  <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
</p:sldMaster>"""

    private const val SLIDE_MASTER_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
</Relationships>"""

    private const val SLIDE_LAYOUT_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank">
  <p:cSld name="Blank"><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
  <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
</p:sldLayout>"""

    private const val SLIDE_LAYOUT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
</Relationships>"""

    private const val THEME_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="DocHub Theme">
  <a:themeElements>
    <a:clrScheme name="DocHub">
      <a:dk1><a:srgbClr val="18213A"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
      <a:dk2><a:srgbClr val="334155"/></a:dk2><a:lt2><a:srgbClr val="F1F5F9"/></a:lt2>
      <a:accent1><a:srgbClr val="3B5BDB"/></a:accent1><a:accent2><a:srgbClr val="EA580C"/></a:accent2>
      <a:accent3><a:srgbClr val="16A34A"/></a:accent3><a:accent4><a:srgbClr val="DC2626"/></a:accent4>
      <a:accent5><a:srgbClr val="7C3AED"/></a:accent5><a:accent6><a:srgbClr val="0891B2"/></a:accent6>
      <a:hlink><a:srgbClr val="2563EB"/></a:hlink><a:folHlink><a:srgbClr val="7C3AED"/></a:folHlink>
    </a:clrScheme>
    <a:fontScheme name="DocHub">
      <a:majorFont><a:latin typeface="Calibri"/></a:majorFont>
      <a:minorFont><a:latin typeface="Calibri"/></a:minorFont>
    </a:fontScheme>
    <a:fmtScheme name="DocHub">
      <a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
      <a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="25400"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="38100"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
      <a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
      <a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>
    </a:fmtScheme>
  </a:themeElements>
</a:theme>"""
}
