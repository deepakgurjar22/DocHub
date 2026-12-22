package com.deepak.dochub.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficeEnginesTest {

    @Test
    fun docxRoundTripPreservesStylesAndTables() {
        val original = WordDocument(
            blocks = listOf(
                WordParagraph(text = "Quarterly Report & Summary", style = ParagraphStyle.TITLE, bold = true, colorHex = "2563EB"),
                WordParagraph(text = "Overview", style = ParagraphStyle.HEADING_1, alignment = TextAlignMode.CENTER),
                WordParagraph(text = "Point <one> with \"quotes\"", italic = true, underline = true, isBullet = true),
                WordTable(rows = listOf(listOf("Item", "Amount"), listOf("Hosting", "1200"), listOf("Domain", "15")))
            )
        )
        val bytes = DocxEngine.write(original)
        val zipEntries = XmlUtil.readZipEntries(bytes)
        assertTrue(zipEntries.containsKey("[Content_Types].xml"))
        assertTrue(zipEntries.containsKey("word/document.xml"))
        assertTrue(zipEntries.containsKey("word/styles.xml"))

        val parsed = DocxEngine.read(bytes)
        assertEquals(4, parsed.blocks.size)

        val p0 = parsed.blocks[0] as WordParagraph
        assertEquals("Quarterly Report & Summary", p0.text)
        assertEquals(ParagraphStyle.TITLE, p0.style)
        assertTrue(p0.bold)
        assertEquals("2563EB", p0.colorHex)

        val p1 = parsed.blocks[1] as WordParagraph
        assertEquals(ParagraphStyle.HEADING_1, p1.style)
        assertEquals(TextAlignMode.CENTER, p1.alignment)

        val p2 = parsed.blocks[2] as WordParagraph
        assertEquals("Point <one> with \"quotes\"", p2.text)
        assertTrue(p2.italic)
        assertTrue(p2.underline)
        assertTrue(p2.isBullet)

        val table = parsed.blocks[3] as WordTable
        assertEquals(3, table.rows.size)
        assertEquals("Hosting", table.rows[1][0])
        assertEquals("1200", table.rows[1][1])
    }

    @Test
    fun plainTextRoundTrip() {
        val input = "Line 1\nLine 2\nLine 3".toByteArray(Charsets.UTF_8)
        val doc = DocxEngine.readPlainText(input)
        assertEquals(3, doc.blocks.size)
        val out = DocxEngine.writePlainText(doc).toString(Charsets.UTF_8)
        assertEquals("Line 1\nLine 2\nLine 3", out)
    }

    @Test
    fun xlsxMultiSheetAndFormulasRoundTrip() {
        val s1 = SpreadsheetSheet("Sales")
        s1.setCell(0, 0, "Item")
        s1.setCell(0, 1, "Qty")
        s1.setCell(0, 2, "Price")
        s1.setCell(0, 3, "Total")
        s1.setCell(1, 0, "Apples")
        s1.setCell(1, 1, "4")
        s1.setCell(1, 2, "25")
        s1.setCell(1, 3, "=B2*C2")
        s1.setCell(2, 0, "Oranges")
        s1.setCell(2, 1, "6")
        s1.setCell(2, 2, "10")
        s1.setCell(2, 3, "=B3*C3")
        s1.setCell(3, 3, "=SUM(D2:D3)")

        val s2 = SpreadsheetSheet("Summary")
        s2.setCell(0, 0, "Status")
        s2.setCell(0, 1, "TRUE")

        val bytes = XlsxEngine.write(SpreadsheetWorkbook(mutableListOf(s1, s2)))
        val parsed = XlsxEngine.read(bytes)
        assertEquals(2, parsed.sheets.size)
        assertEquals("Sales", parsed.sheets[0].name)
        assertEquals("Summary", parsed.sheets[1].name)
        assertEquals("=B2*C2", parsed.sheets[0].cells[CellPos(1, 3)]?.raw)
        assertEquals("100", parsed.sheets[0].displayValue(CellPos(1, 3)))
        assertEquals("160", parsed.sheets[0].displayValue(CellPos(3, 3)))
        assertEquals("TRUE", parsed.sheets[1].displayValue(CellPos(0, 1)))
    }

    @Test
    fun columnIndexAndAddressConversion() {
        assertEquals("A", XlsxEngine.colIndexToLetters(0))
        assertEquals("Z", XlsxEngine.colIndexToLetters(25))
        assertEquals("AA", XlsxEngine.colIndexToLetters(26))
        assertEquals(27, XlsxEngine.colLettersToIndex("AB"))
        assertEquals(CellPos(11, 26), XlsxEngine.parseAddress("AA12"))
    }

    @Test
    fun formulaEvaluatorCoversFunctionsAndErrors() {
        val sheet = SpreadsheetSheet("Calc")
        sheet.setCell(0, 0, "10")
        sheet.setCell(1, 0, "20")
        sheet.setCell(2, 0, "30")
        sheet.setCell(3, 0, "0")

        assertEquals("60", FormulaEvaluator.evaluate("=SUM(A1:A3)", sheet))
        assertEquals("20", FormulaEvaluator.evaluate("=AVERAGE(A1:A3)", sheet))
        assertEquals("10", FormulaEvaluator.evaluate("=MIN(A1:A3)", sheet))
        assertEquals("30", FormulaEvaluator.evaluate("=MAX(A1:A3)", sheet))
        assertEquals("4", FormulaEvaluator.evaluate("=COUNT(A1:A4)", sheet))
        assertEquals("High", FormulaEvaluator.evaluate("=IF(A3>25,\"High\",\"Low\")", sheet))
        assertEquals("5", FormulaEvaluator.evaluate("=SQRT(25)", sheet))
        assertEquals("3.14", FormulaEvaluator.evaluate("=ROUND(3.14159,2)", sheet))
        assertEquals("7", FormulaEvaluator.evaluate("=1+2*3", sheet))
        assertEquals("9", FormulaEvaluator.evaluate("=(1+2)*3", sheet))
        assertEquals("10", FormulaEvaluator.evaluate("=\$A\$1", sheet))
        assertEquals("HELLO", FormulaEvaluator.evaluate("=UPPER(\"hello\")", sheet))
        assertEquals("#DIV/0!", FormulaEvaluator.evaluate("=A1/A4", sheet))

        sheet.setCell(0, 1, "=C1")
        sheet.setCell(0, 2, "=B1")
        assertEquals("#CYCLE!", FormulaEvaluator.evaluate("=B1", sheet))
    }

    @Test
    fun csvRoundTripHandlesCommasAndQuotes() {
        val csv = "Name,Note\n\"Doe, John\",\"He said \"\"Hi\"\"\"\nAlice,Plain"
        val wb = XlsxEngine.readCsv(csv.toByteArray(Charsets.UTF_8))
        val sheet = wb.sheets.first()
        assertEquals("Doe, John", sheet.displayValue(CellPos(1, 0)))
        assertEquals("He said \"Hi\"", sheet.displayValue(CellPos(1, 1)))

        val exported = XlsxEngine.writeCsv(sheet).toString(Charsets.UTF_8)
        assertTrue(exported.contains("\"Doe, John\""))
        assertTrue(exported.contains("\"He said \"\"Hi\"\"\""))
    }

    @Test
    fun pptxRoundTripPreservesSlidesNotesAndTheme() {
        val deck = PresentationDeck(
            slides = mutableListOf(
                SlideData(
                    title = "Launch Plan",
                    body = "Phase 1\nPhase 2",
                    notes = "Mention timeline",
                    backgroundHex = "1E293B",
                    titleColorHex = "FFFFFF",
                    bodyColorHex = "CBD5E1"
                ),
                SlideData(
                    title = "Budget",
                    body = "Q1 & Q2 allocation",
                    backgroundHex = "FFFFFF",
                    titleColorHex = "18213A",
                    bodyColorHex = "334155"
                )
            )
        )
        val bytes = PptxEngine.write(deck)
        val zipEntries = XmlUtil.readZipEntries(bytes)
        assertTrue(zipEntries.containsKey("ppt/presentation.xml"))
        assertTrue(zipEntries.containsKey("ppt/slides/slide1.xml"))
        assertTrue(zipEntries.containsKey("ppt/slides/slide2.xml"))
        assertTrue(zipEntries.containsKey("ppt/notesSlides/notesSlide1.xml"))

        val parsed = PptxEngine.read(bytes)
        assertEquals(2, parsed.slides.size)
        assertEquals("Launch Plan", parsed.slides[0].title)
        assertTrue(parsed.slides[0].body.contains("Phase 1"))
        assertEquals("Mention timeline", parsed.slides[0].notes)
        assertEquals("1E293B", parsed.slides[0].backgroundHex)
        assertTrue(PptxEngine.isDarkHex(parsed.slides[0].backgroundHex))
        assertFalse(PptxEngine.isDarkHex(parsed.slides[1].backgroundHex))
        assertEquals("Q1 & Q2 allocation", parsed.slides[1].body)
    }
}
