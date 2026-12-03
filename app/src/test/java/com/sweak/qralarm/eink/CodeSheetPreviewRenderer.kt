package com.sweak.qralarm.eink

import com.sweak.qralarm.eink.codesheet.CodeSheetGenerator
import com.sweak.qralarm.eink.codesheet.CodeSheetLayout
import com.sweak.qralarm.eink.codesheet.DrawOp
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Line2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Renders the sheet layout with java.awt so it can be checked for legibility without a device.
 * Only runs when the `codesheet.preview.out` system property names an output PNG path.
 */
class CodeSheetPreviewRenderer {

    @Test
    fun renderPreview() {
        val outPath = System.getProperty("codesheet.preview.out") ?: return
        val sheet = CodeSheetGenerator().generate(createdAtMillis = System.currentTimeMillis())
        val size = 1200
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        val scale = size / CodeSheetLayout.SHEET_SIZE_POINTS
        g.scale(scale.toDouble(), scale.toDouble())

        for (op in CodeSheetLayout.build(sheet, "2026-12-03")) {
            when (op) {
                is DrawOp.Rect -> {
                    g.color = gray(op.gray)
                    g.fill(Rectangle2D.Float(op.left, op.top, op.right - op.left, op.bottom - op.top))
                }

                is DrawOp.Line -> {
                    g.color = gray(op.gray)
                    g.stroke = BasicStroke(op.width)
                    g.draw(Line2D.Float(op.x1, op.y1, op.x2, op.y2))
                }

                is DrawOp.Text -> {
                    g.color = Color.BLACK
                    g.font = Font(
                        if (op.monospace) Font.MONOSPACED else Font.SANS_SERIF,
                        if (op.bold) Font.BOLD else Font.PLAIN,
                        1
                    ).deriveFont(op.size)
                    val width = g.fontMetrics.stringWidth(op.text).toFloat()
                    val x = when (op.align) {
                        DrawOp.Align.LEFT -> op.x
                        DrawOp.Align.CENTER -> op.x - width / 2
                        DrawOp.Align.RIGHT -> op.x - width
                    }
                    g.drawString(op.text, x, op.y)
                }
            }
        }
        g.dispose()
        ImageIO.write(image, "png", File(outPath))
    }

    private fun gray(value: Float): Color {
        val v = (value.coerceIn(0f, 1f) * 255).toInt()
        return Color(v, v, v)
    }
}
