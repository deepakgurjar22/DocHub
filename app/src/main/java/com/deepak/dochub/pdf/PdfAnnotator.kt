package com.deepak.dochub.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

sealed interface PdfAnnotation {
    val id: String
    val pageIndex: Int
}

data class HighlightAnnotation(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val colorArgb: Int = 0x70FFE600
) : PdfAnnotation

data class InkAnnotation(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val points: List<Pair<Float, Float>>,
    val colorArgb: Int = 0xFF1E3A8A.toInt(),
    val widthFraction: Float = 0.0045f
) : PdfAnnotation

data class TextNoteAnnotation(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val x: Float,
    val y: Float,
    val text: String,
    val colorArgb: Int = 0xFF18213A.toInt(),
    val fontSizePt: Float = 13f
) : PdfAnnotation

data class SignatureAnnotation(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val pngBytes: ByteArray
) : PdfAnnotation {
    override fun equals(other: Any?): Boolean =
        other is SignatureAnnotation && id == other.id && left == other.left && top == other.top && right == other.right && bottom == other.bottom
    override fun hashCode(): Int = id.hashCode()
}

object PdfAnnotator {

    @Volatile
    private var pdfBoxReady = false

    fun ensureInit(context: Context) {
        if (!pdfBoxReady) {
            synchronized(this) {
                if (!pdfBoxReady) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    pdfBoxReady = true
                }
            }
        }
    }

    /**
     * Exports a PDF with all highlights, ink strokes, text notes, and transparent signature
     * images embedded directly as vector/overlay content on top of the original pages.
     * Falls back to Android PdfDocument rasterization if PDFBox cannot parse the source.
     */
    fun exportAnnotatedPdf(
        context: Context,
        originalBytes: ByteArray,
        annotations: List<PdfAnnotation>
    ): ByteArray {
        if (annotations.isEmpty()) return originalBytes
        return try {
            exportWithPdfBox(context, originalBytes, annotations)
        } catch (_: Exception) {
            exportWithRasterFallback(context, originalBytes, annotations)
        }
    }

    private fun exportWithPdfBox(
        context: Context,
        originalBytes: ByteArray,
        annotations: List<PdfAnnotation>
    ): ByteArray {
        ensureInit(context)
        val byPage = annotations.groupBy { it.pageIndex }
        return PDDocument.load(ByteArrayInputStream(originalBytes)).use { doc ->
            doc.pages.forEachIndexed { pageIndex, page ->
                val pageAnnots = byPage[pageIndex] ?: return@forEachIndexed
                val box = page.cropBox ?: page.mediaBox
                val pw = box.width
                val ph = box.height
                val ox = box.lowerLeftX
                val oy = box.lowerLeftY

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    for (ann in pageAnnots) {
                        when (ann) {
                            is HighlightAnnotation -> {
                                val r = android.graphics.Color.red(ann.colorArgb) / 255f
                                val g = android.graphics.Color.green(ann.colorArgb) / 255f
                                val b = android.graphics.Color.blue(ann.colorArgb) / 255f
                                val alpha = (android.graphics.Color.alpha(ann.colorArgb) / 255f).coerceIn(0.18f, 0.7f)
                                val x = ox + minOf(ann.left, ann.right) * pw
                                val yTop = oy + (1f - minOf(ann.top, ann.bottom)) * ph
                                val yBottom = oy + (1f - maxOf(ann.top, ann.bottom)) * ph
                                val w = kotlin.math.abs(ann.right - ann.left) * pw
                                val h = kotlin.math.abs(yTop - yBottom)
                                val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = alpha }
                                cs.saveGraphicsState()
                                cs.setGraphicsStateParameters(gs)
                                cs.setNonStrokingColor(r, g, b)
                                cs.addRect(x, yBottom, w, h)
                                cs.fill()
                                cs.restoreGraphicsState()
                            }
                            is InkAnnotation -> {
                                if (ann.points.size < 2) continue
                                val r = android.graphics.Color.red(ann.colorArgb) / 255f
                                val g = android.graphics.Color.green(ann.colorArgb) / 255f
                                val b = android.graphics.Color.blue(ann.colorArgb) / 255f
                                cs.saveGraphicsState()
                                cs.setStrokingColor(r, g, b)
                                cs.setLineWidth((ann.widthFraction * pw).coerceAtLeast(1f))
                                cs.setLineCapStyle(1)
                                cs.setLineJoinStyle(1)
                                val first = ann.points.first()
                                cs.moveTo(ox + first.first * pw, oy + (1f - first.second) * ph)
                                for (i in 1 until ann.points.size) {
                                    val pt = ann.points[i]
                                    cs.lineTo(ox + pt.first * pw, oy + (1f - pt.second) * ph)
                                }
                                cs.stroke()
                                cs.restoreGraphicsState()
                            }
                            is TextNoteAnnotation -> {
                                val r = android.graphics.Color.red(ann.colorArgb) / 255f
                                val g = android.graphics.Color.green(ann.colorArgb) / 255f
                                val b = android.graphics.Color.blue(ann.colorArgb) / 255f
                                val x = ox + ann.x * pw
                                val y = oy + (1f - ann.y) * ph
                                val safeText = ann.text.replace(Regex("[^\\x20-\\x7E\\n]"), "?")
                                val lines = safeText.split('\n')

                                // Light sticky-note pill backing for readability
                                val boxW = (lines.maxOfOrNull { it.length } ?: 6) * ann.fontSizePt * 0.56f + 12f
                                val boxH = lines.size * (ann.fontSizePt * 1.25f) + 8f
                                val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.9f }
                                cs.saveGraphicsState()
                                cs.setGraphicsStateParameters(gs)
                                cs.setNonStrokingColor(1f, 0.98f, 0.85f)
                                cs.addRect(x - 4f, y - boxH + ann.fontSizePt, boxW, boxH)
                                cs.fill()
                                cs.restoreGraphicsState()

                                cs.saveGraphicsState()
                                cs.beginText()
                                cs.setFont(PDType1Font.HELVETICA_BOLD, ann.fontSizePt)
                                cs.setNonStrokingColor(r, g, b)
                                cs.newLineAtOffset(x + 2f, y)
                                lines.forEachIndexed { idx, line ->
                                    if (idx > 0) cs.newLineAtOffset(0f, -ann.fontSizePt * 1.25f)
                                    cs.showText(line)
                                }
                                cs.endText()
                                cs.restoreGraphicsState()
                            }
                            is SignatureAnnotation -> {
                                val bmp = BitmapFactory.decodeByteArray(ann.pngBytes, 0, ann.pngBytes.size) ?: continue
                                val pdImg = LosslessFactory.createFromImage(doc, bmp)
                                val x = ox + minOf(ann.left, ann.right) * pw
                                val w = kotlin.math.abs(ann.right - ann.left) * pw
                                val yBottom = oy + (1f - maxOf(ann.top, ann.bottom)) * ph
                                val h = kotlin.math.abs(ann.bottom - ann.top) * ph
                                cs.drawImage(pdImg, x, yBottom, w, h)
                                bmp.recycle()
                            }
                        }
                    }
                }
            }
            val out = ByteArrayOutputStream()
            doc.save(out)
            out.toByteArray()
        }
    }

    private fun exportWithRasterFallback(
        context: Context,
        originalBytes: ByteArray,
        annotations: List<PdfAnnotation>
    ): ByteArray {
        val tempFile = File.createTempFile("dochub_src_", ".pdf", context.cacheDir)
        try {
            tempFile.writeBytes(originalBytes)
            val pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            val pdfDoc = PdfDocument()
            val byPage = annotations.groupBy { it.pageIndex }

            for (i in 0 until renderer.pageCount) {
                val page = renderer.openPage(i)
                val w = (page.width * 2).coerceAtLeast(1)
                val h = (page.height * 2).coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                page.close()

                val canvas = Canvas(bmp)
                byPage[i]?.let { drawAnnotationsOnCanvas(canvas, w.toFloat(), h.toFloat(), it) }

                val pageInfo = PdfDocument.PageInfo.Builder(w, h, i + 1).create()
                val outPage = pdfDoc.startPage(pageInfo)
                outPage.canvas.drawBitmap(bmp, 0f, 0f, null)
                pdfDoc.finishPage(outPage)
                bmp.recycle()
            }

            renderer.close()
            pfd.close()

            val baos = ByteArrayOutputStream()
            pdfDoc.writeTo(baos)
            pdfDoc.close()
            return baos.toByteArray()
        } finally {
            tempFile.delete()
        }
    }

    private fun drawAnnotationsOnCanvas(canvas: Canvas, w: Float, h: Float, annots: List<PdfAnnotation>) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (ann in annots) {
            when (ann) {
                is HighlightAnnotation -> {
                    paint.style = Paint.Style.FILL
                    paint.color = ann.colorArgb
                    canvas.drawRect(
                        minOf(ann.left, ann.right) * w,
                        minOf(ann.top, ann.bottom) * h,
                        maxOf(ann.left, ann.right) * w,
                        maxOf(ann.top, ann.bottom) * h,
                        paint
                    )
                }
                is InkAnnotation -> {
                    if (ann.points.size < 2) continue
                    paint.style = Paint.Style.STROKE
                    paint.color = ann.colorArgb
                    paint.strokeWidth = (ann.widthFraction * w).coerceAtLeast(2f)
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.strokeJoin = Paint.Join.ROUND
                    val path = Path()
                    path.moveTo(ann.points.first().first * w, ann.points.first().second * h)
                    for (i in 1 until ann.points.size) {
                        path.lineTo(ann.points[i].first * w, ann.points[i].second * h)
                    }
                    canvas.drawPath(path, paint)
                }
                is TextNoteAnnotation -> {
                    val x = ann.x * w
                    val y = ann.y * h
                    val pxSize = (ann.fontSizePt / 612f) * w * 1.15f
                    paint.style = Paint.Style.FILL
                    paint.textSize = pxSize.coerceAtLeast(16f)
                    val lines = ann.text.split('\n')
                    val maxLineW = lines.maxOfOrNull { paint.measureText(it) } ?: 60f
                    val boxH = lines.size * pxSize * 1.25f + 16f
                    paint.color = 0xE8FFFBEB.toInt()
                    canvas.drawRoundRect(RectF(x - 8f, y - pxSize, x + maxLineW + 16f, y - pxSize + boxH), 8f, 8f, paint)
                    paint.color = ann.colorArgb
                    paint.isFakeBoldText = true
                    lines.forEachIndexed { idx, line ->
                        canvas.drawText(line, x + 2f, y + idx * pxSize * 1.25f, paint)
                    }
                    paint.isFakeBoldText = false
                }
                is SignatureAnnotation -> {
                    val bmp = BitmapFactory.decodeByteArray(ann.pngBytes, 0, ann.pngBytes.size) ?: continue
                    val dst = RectF(
                        minOf(ann.left, ann.right) * w,
                        minOf(ann.top, ann.bottom) * h,
                        maxOf(ann.left, ann.right) * w,
                        maxOf(ann.top, ann.bottom) * h
                    )
                    canvas.drawBitmap(bmp, null, dst, null)
                    bmp.recycle()
                }
            }
        }
    }
}
