package com.sweak.qralarm.eink.codesheet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream

/** Renders [CodeSheetLayout] ops with Android's Canvas into a PDF page or a PNG bitmap. */
object CodeSheetRenderer {

    private const val LETTER_WIDTH = 612
    private const val LETTER_HEIGHT = 792
    const val PNG_SIZE_PX = 1200 // 4 in at 300 dpi

    /** US Letter page with the 4 x 4 in sheet centred near the top, plus crop marks. */
    fun writePdf(sheet: CodeSheet, dateText: String, out: OutputStream) {
        val document = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(LETTER_WIDTH, LETTER_HEIGHT, 1).create()
            val page = document.startPage(pageInfo)
            val canvas = page.canvas

            val squareLeft = (LETTER_WIDTH - CodeSheetLayout.SHEET_SIZE_POINTS) / 2
            val squareTop = 72f

            draw(canvas, CodeSheetLayout.buildPageExtras(squareLeft, squareTop))

            canvas.save()
            canvas.translate(squareLeft, squareTop)
            draw(canvas, CodeSheetLayout.build(sheet, dateText))
            // Thin outline that is cut away, so the edge is visible on white paper:
            draw(
                canvas,
                listOf(
                    DrawOp.Line(0f, 0f, CodeSheetLayout.SHEET_SIZE_POINTS, 0f, 0.25f, 0.6f),
                    DrawOp.Line(0f, CodeSheetLayout.SHEET_SIZE_POINTS, CodeSheetLayout.SHEET_SIZE_POINTS, CodeSheetLayout.SHEET_SIZE_POINTS, 0.25f, 0.6f),
                    DrawOp.Line(0f, 0f, 0f, CodeSheetLayout.SHEET_SIZE_POINTS, 0.25f, 0.6f),
                    DrawOp.Line(CodeSheetLayout.SHEET_SIZE_POINTS, 0f, CodeSheetLayout.SHEET_SIZE_POINTS, CodeSheetLayout.SHEET_SIZE_POINTS, 0.25f, 0.6f)
                )
            )
            canvas.restore()

            document.finishPage(page)
            document.writeTo(out)
        } finally {
            document.close()
        }
    }

    /** 1200 x 1200 px PNG (300 dpi when printed at 4 x 4 in). */
    fun writePng(sheet: CodeSheet, dateText: String, out: OutputStream) {
        val bitmap = Bitmap.createBitmap(PNG_SIZE_PX, PNG_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val scale = PNG_SIZE_PX / CodeSheetLayout.SHEET_SIZE_POINTS
            canvas.scale(scale, scale)
            draw(canvas, CodeSheetLayout.build(sheet, dateText))
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        } finally {
            bitmap.recycle()
        }
    }

    private fun draw(canvas: Canvas, ops: List<DrawOp>) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            isSubpixelText = true
        }

        for (op in ops) {
            when (op) {
                is DrawOp.Rect -> {
                    fill.color = grayToColor(op.gray)
                    canvas.drawRect(op.left, op.top, op.right, op.bottom, fill)
                }

                is DrawOp.Line -> {
                    stroke.color = grayToColor(op.gray)
                    stroke.strokeWidth = op.width
                    canvas.drawLine(op.x1, op.y1, op.x2, op.y2, stroke)
                }

                is DrawOp.Text -> {
                    val family = if (op.monospace) Typeface.MONOSPACE else Typeface.SANS_SERIF
                    text.typeface =
                        Typeface.create(family, if (op.bold) Typeface.BOLD else Typeface.NORMAL)
                    text.textSize = op.size
                    text.textAlign = when (op.align) {
                        DrawOp.Align.LEFT -> Paint.Align.LEFT
                        DrawOp.Align.CENTER -> Paint.Align.CENTER
                        DrawOp.Align.RIGHT -> Paint.Align.RIGHT
                    }
                    canvas.drawText(op.text, op.x, op.y, text)
                }
            }
        }
    }

    private fun grayToColor(gray: Float): Int {
        val v = (gray.coerceIn(0f, 1f) * 255).toInt()
        return Color.rgb(v, v, v)
    }
}
