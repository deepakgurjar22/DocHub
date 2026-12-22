# DocHub — Android Document Suite (v2.0)

DocHub is a self-contained Android Office & PDF app built with Kotlin, Jetpack Compose, Material 3, pure-Kotlin OOXML engines, and PDFBox Android.

## What's Included
- **Built-in Word Editor (`.docx`, `.txt`, plus best-effort `.doc` text extraction)**
  - Create new `.docx` documents directly in the app.
  - Edit paragraphs and tables with Title / Heading 1–3 / Quote / Normal styles, Bold, Italic, Underline, Bullets, Alignment, Text Color, Undo, Save, Save As, and Share.
  - Real OOXML `.docx` read/write round-tripping that preserves existing package parts (`styles.xml`, `media/`, `sectPr`, etc.).
- **Built-in Excel Spreadsheet Editor (`.xlsx`, `.csv`)**
  - Create new `.xlsx` workbooks directly in the app.
  - Interactive 2D spreadsheet grid with frozen column/row headers, formula bar, quick formula chips, multi-sheet tabs (add/rename/delete), Add Rows/Cols, CSV export, and Share.
  - Built-in formula evaluator supporting cell references (`A1`, `$A$1`), ranges (`A1:B10`), arithmetic/comparisons, `SUM`, `AVERAGE`/`AVG`, `MIN`, `MAX`, `COUNT`, `COUNTA`, `IF`, `ROUND`, `ABS`, `SQRT`, `LEN`, `UPPER`, `LOWER`, and `CONCAT`, with cycle detection.
- **Built-in PowerPoint Editor (`.pptx`)**
  - Create new `.pptx` decks directly in the app.
  - Live 16:9 slide preview, thumbnail strip, Add/Duplicate/Delete/Reorder slides, Background & text theme presets, font sizes, bullets, bold title, speaker notes, and full-screen slideshow Present mode.
- **PDF Highlighting, Signatures & Annotations**
  - Crisp page rendering via Android `PdfRenderer` with pinch-to-zoom.
  - Translucent **Highlighter** (5 colors), freehand **Draw/Pen** (5 colors, 3 stroke widths), **Text Notes**, and **Signature Pad** (draw with finger, save & reuse signature, drag to reposition, resize, remove).
  - Exports annotated PDFs directly via `pdfbox-android` (preserving original vector PDF content and crisp selectable text), with automatic Android `PdfDocument` raster fallback.
- **Proper Installable APK**
  - Adaptive launcher icon, persistent recent document library, `FileProvider` sharing, and system-wide `VIEW`/`EDIT` intent filters for Office & PDF files.
  - Built and signed release APK included (`DocHub-v2.0.0.apk`).

## Limitations / Notes
- Legacy binary Office formats (`.xls`, `.ppt`) are not natively editable; convert them to `.xlsx`/`.pptx` or use the built-in **Open with external app** action. Legacy `.doc` supports best-effort text extraction and re-saving as `.docx`.
- Text annotations exported to PDF use standard Helvetica font (ASCII/Latin characters).

## Build from Source
Requires JDK 17+, Android SDK 35, and Gradle 8.8+:
```bash
gradle testDebugUnitTest assembleRelease
```
Package name: `com.deepak.dochub` — Version `2.0.0` (versionCode `2`).
