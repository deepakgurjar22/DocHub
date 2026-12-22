package com.deepak.dochub.office

data class CellPos(val row: Int, val col: Int)

data class CellData(val raw: String, val cachedValue: String? = null)

class SpreadsheetSheet(
    var name: String,
    val cells: MutableMap<CellPos, CellData> = mutableMapOf(),
    var rowCount: Int = 25,
    var colCount: Int = 10
) {
    fun displayValue(pos: CellPos): String {
        val data = cells[pos] ?: return ""
        return if (data.raw.startsWith("=")) FormulaEvaluator.evaluate(data.raw, this) else data.raw
    }

    fun setCell(row: Int, col: Int, raw: String) {
        if (raw.isEmpty()) cells.remove(CellPos(row, col))
        else cells[CellPos(row, col)] = CellData(raw)
        if (row + 1 > rowCount) rowCount = row + 1
        if (col + 1 > colCount) colCount = col + 1
    }

    fun copySheet(): SpreadsheetSheet = SpreadsheetSheet(
        name = name,
        cells = cells.toMutableMap(),
        rowCount = rowCount,
        colCount = colCount
    )
}

data class SpreadsheetWorkbook(
    val sheets: MutableList<SpreadsheetSheet>,
    val originalBytes: ByteArray? = null,
    val isCsv: Boolean = false
)

object XlsxEngine {

    private val CELL_ADDR_REGEX = Regex("^([A-Za-z]+)(\\d+)$")

    fun colIndexToLetters(colIndex: Int): String {
        var n = colIndex
        val sb = StringBuilder()
        while (n >= 0) {
            sb.append(('A' + (n % 26)))
            n = n / 26 - 1
        }
        return sb.reverse().toString()
    }

    fun colLettersToIndex(letters: String): Int {
        var result = 0
        for (ch in letters.uppercase()) {
            if (ch in 'A'..'Z') result = result * 26 + (ch - 'A' + 1)
        }
        return result - 1
    }

    fun cellAddress(pos: CellPos): String = "${colIndexToLetters(pos.col)}${pos.row + 1}"

    fun parseAddress(addr: String): CellPos? {
        val m = CELL_ADDR_REGEX.matchEntire(addr.trim()) ?: return null
        val col = colLettersToIndex(m.groupValues[1])
        val row = m.groupValues[2].toInt() - 1
        return if (row >= 0 && col >= 0) CellPos(row, col) else null
    }

    fun createBlank(sheetName: String = "Sheet1"): SpreadsheetWorkbook {
        val sheet = SpreadsheetSheet(name = sheetName, rowCount = 25, colCount = 10)
        sheet.setCell(0, 0, "Item")
        sheet.setCell(0, 1, "Quantity")
        sheet.setCell(0, 2, "Price")
        sheet.setCell(0, 3, "Total")
        sheet.setCell(1, 0, "Example")
        sheet.setCell(1, 1, "2")
        sheet.setCell(1, 2, "100")
        sheet.setCell(1, 3, "=B2*C2")
        return SpreadsheetWorkbook(sheets = mutableListOf(sheet))
    }

    fun readCsv(bytes: ByteArray, sheetName: String = "Sheet1"): SpreadsheetWorkbook {
        val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val rows = parseCsvRows(text)
        val maxCol = rows.maxOfOrNull { it.size } ?: 0
        val sheet = SpreadsheetSheet(
            name = sheetName,
            rowCount = maxOf(rows.size + 5, 25),
            colCount = maxOf(maxCol + 2, 10)
        )
        rows.forEachIndexed { r, row ->
            row.forEachIndexed { c, value ->
                if (value.isNotEmpty()) sheet.cells[CellPos(r, c)] = CellData(value)
            }
        }
        return SpreadsheetWorkbook(sheets = mutableListOf(sheet), isCsv = true)
    }

    fun writeCsv(sheet: SpreadsheetSheet): ByteArray {
        val maxRow = (sheet.cells.keys.maxOfOrNull { it.row } ?: -1)
        val maxCol = (sheet.cells.keys.maxOfOrNull { it.col } ?: -1)
        val sb = StringBuilder()
        for (r in 0..maxRow) {
            if (r > 0) sb.append('\n')
            for (c in 0..maxCol) {
                if (c > 0) sb.append(',')
                val value = sheet.displayValue(CellPos(r, c))
                if (value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')) {
                    sb.append('"').append(value.replace("\"", "\"\"")).append('"')
                } else {
                    sb.append(value)
                }
            }
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun parseCsvRows(input: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < input.length && input[i + 1] == '"') {
                        field.append('"'); i++
                    } else inQuotes = false
                } else field.append(ch)
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> { row.add(field.toString()); field.setLength(0) }
                    '\r' -> {
                        if (i + 1 < input.length && input[i + 1] == '\n') i++
                        row.add(field.toString()); field.setLength(0)
                        rows.add(row); row = mutableListOf()
                    }
                    '\n' -> {
                        row.add(field.toString()); field.setLength(0)
                        rows.add(row); row = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows
    }

    fun read(bytes: ByteArray): SpreadsheetWorkbook {
        val entries = XmlUtil.readZipEntries(bytes)
        val wbBytes = entries["xl/workbook.xml"]
            ?: throw IllegalArgumentException("Invalid .xlsx file: missing xl/workbook.xml")

        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()

        val relMap = mutableMapOf<String, String>()
        entries["xl/_rels/workbook.xml.rels"]?.let { relBytes ->
            val relDoc = XmlUtil.parseXml(relBytes)
            for (rel in XmlUtil.descendants(relDoc.documentElement, "Relationship")) {
                val id = XmlUtil.attr(rel, "Id") ?: continue
                val target = XmlUtil.attr(rel, "Target") ?: continue
                val normalized = if (target.startsWith("/")) target.trimStart('/') else XmlUtil.normalizeZipPath("xl/$target")
                relMap[id] = normalized
            }
        }

        val wbDoc = XmlUtil.parseXml(wbBytes)
        val sheetEls = XmlUtil.descendants(wbDoc.documentElement, "sheet")
        val sheets = mutableListOf<SpreadsheetSheet>()

        sheetEls.forEachIndexed { idx, sEl ->
            val name = XmlUtil.attr(sEl, "name") ?: "Sheet${idx + 1}"
            val rId = XmlUtil.attr(sEl, "id")
            val targetPath = rId?.let { relMap[it] } ?: "xl/worksheets/sheet${idx + 1}.xml"
            val sheetBytes = entries[targetPath]
            val sheet = SpreadsheetSheet(name = name)
            if (sheetBytes != null) {
                parseWorksheet(sheetBytes, sharedStrings, sheet)
            }
            sheets.add(sheet)
        }

        if (sheets.isEmpty()) sheets.add(SpreadsheetSheet("Sheet1"))
        return SpreadsheetWorkbook(sheets = sheets, originalBytes = bytes)
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val doc = XmlUtil.parseXml(bytes)
        return XmlUtil.childElements(doc.documentElement, "si").map { si ->
            val directT = XmlUtil.firstChild(si, "t")
            if (directT != null) directT.textContent ?: ""
            else XmlUtil.descendants(si, "t").joinToString("") { it.textContent ?: "" }
        }
    }

    private fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>, sheet: SpreadsheetSheet) {
        val doc = XmlUtil.parseXml(bytes)
        var maxR = 0
        var maxC = 0
        for (cEl in XmlUtil.descendants(doc.documentElement, "c")) {
            val addr = XmlUtil.attr(cEl, "r") ?: continue
            val pos = parseAddress(addr) ?: continue
            val type = XmlUtil.attr(cEl, "t")
            val fEl = XmlUtil.firstChild(cEl, "f")
            val vEl = XmlUtil.firstChild(cEl, "v")
            val isEl = XmlUtil.firstChild(cEl, "is")

            val cached = when (type) {
                "s" -> vEl?.textContent?.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: ""
                "inlineStr" -> isEl?.let { XmlUtil.descendants(it, "t").joinToString("") { t -> t.textContent ?: "" } } ?: ""
                "b" -> if (vEl?.textContent == "1") "TRUE" else "FALSE"
                else -> vEl?.textContent ?: ""
            }
            val raw = if (fEl != null && !fEl.textContent.isNullOrBlank()) "=${fEl.textContent}" else cached
            if (raw.isNotEmpty()) {
                sheet.cells[pos] = CellData(raw = raw, cachedValue = cached)
                if (pos.row > maxR) maxR = pos.row
                if (pos.col > maxC) maxC = pos.col
            }
        }
        sheet.rowCount = maxOf(maxR + 8, 25)
        sheet.colCount = maxOf(maxC + 4, 10)
    }

    fun write(workbook: SpreadsheetWorkbook): ByteArray {
        val sheets = if (workbook.sheets.isEmpty()) listOf(SpreadsheetSheet("Sheet1")) else workbook.sheets
        val sharedStrings = LinkedHashMap<String, Int>()
        fun intern(s: String): Int = sharedStrings.getOrPut(s) { sharedStrings.size }

        val entries = LinkedHashMap<String, ByteArray>()
        entries["[Content_Types].xml"] = buildContentTypesXml(sheets.size).toByteArray(Charsets.UTF_8)
        entries["_rels/.rels"] = ROOT_RELS_XML.toByteArray(Charsets.UTF_8)
        entries["xl/workbook.xml"] = buildWorkbookXml(sheets).toByteArray(Charsets.UTF_8)
        entries["xl/_rels/workbook.xml.rels"] = buildWorkbookRelsXml(sheets.size).toByteArray(Charsets.UTF_8)
        entries["xl/styles.xml"] = STYLES_XML.toByteArray(Charsets.UTF_8)

        sheets.forEachIndexed { idx, sheet ->
            entries["xl/worksheets/sheet${idx + 1}.xml"] =
                buildWorksheetXml(sheet, ::intern).toByteArray(Charsets.UTF_8)
        }
        entries["xl/sharedStrings.xml"] = buildSharedStringsXml(sharedStrings.keys.toList()).toByteArray(Charsets.UTF_8)
        return XmlUtil.writeZipEntries(entries)
    }

    private fun buildWorksheetXml(sheet: SpreadsheetSheet, intern: (String) -> Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
        val byRow = sheet.cells.entries.groupBy { it.key.row }.toSortedMap()
        for ((rowIdx, rowEntries) in byRow) {
            append("""<row r="${rowIdx + 1}">""")
            rowEntries.sortedBy { it.key.col }.forEach { (pos, cell) ->
                val ref = cellAddress(pos)
                val raw = cell.raw
                when {
                    raw.startsWith("=") -> {
                        val computed = FormulaEvaluator.evaluate(raw, sheet)
                        val isNum = computed.toDoubleOrNull() != null
                        val tAttr = if (isNum) "" else """ t="str""""
                        append("""<c r="$ref"$tAttr><f>${XmlUtil.escapeXml(raw.substring(1))}</f><v>${XmlUtil.escapeXml(computed)}</v></c>""")
                    }
                    raw.equals("TRUE", true) || raw.equals("FALSE", true) -> {
                        val v = if (raw.equals("TRUE", true)) "1" else "0"
                        append("""<c r="$ref" t="b"><v>$v</v></c>""")
                    }
                    raw.toDoubleOrNull() != null && !raw.startsWith("00") -> {
                        append("""<c r="$ref"><v>${XmlUtil.escapeXml(raw)}</v></c>""")
                    }
                    else -> {
                        val sIdx = intern(raw)
                        append("""<c r="$ref" t="s"><v>$sIdx</v></c>""")
                    }
                }
            }
            append("</row>")
        }
        append("</sheetData></worksheet>")
    }

    private fun buildSharedStringsXml(strings: List<String>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${strings.size}" uniqueCount="${strings.size}">""")
        for (s in strings) {
            append("""<si><t xml:space="preserve">${XmlUtil.escapeXml(s)}</t></si>""")
        }
        append("</sst>")
    }

    private fun buildWorkbookXml(sheets: List<SpreadsheetSheet>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""")
        sheets.forEachIndexed { idx, sheet ->
            append("""<sheet name="${XmlUtil.escapeXml(sheet.name.take(31))}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>""")
        }
        append("</sheets></workbook>")
    }

    private fun buildWorkbookRelsXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in 1..sheetCount) {
            append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
        }
        append("""<Relationship Id="rId${sheetCount + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        append("""<Relationship Id="rId${sheetCount + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>""")
        append("</Relationships>")
    }

    private fun buildContentTypesXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        for (i in 1..sheetCount) {
            append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        append("""<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>""")
        append("</Types>")
    }

    private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>
  <fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>
  <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>
</styleSheet>"""
}
