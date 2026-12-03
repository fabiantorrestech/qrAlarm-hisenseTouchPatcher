package com.sweak.qralarm.eink.codesheet

/**
 * Platform-independent drawing instructions for a printed code sheet. Units are PostScript
 * points (1/72 in), with the origin at the top-left corner of the 4 x 4 in square. Text `y` is
 * the baseline. Renderers (Android PDF/PNG, JVM preview in tests) only interpret these ops.
 */
sealed interface DrawOp {
    data class Rect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val gray: Float
    ) : DrawOp

    data class Line(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val width: Float,
        val gray: Float = 0f
    ) : DrawOp

    data class Text(
        val text: String,
        val x: Float,
        val y: Float,
        val size: Float,
        val monospace: Boolean,
        val bold: Boolean,
        val align: Align
    ) : DrawOp

    enum class Align { LEFT, CENTER, RIGHT }
}

object CodeSheetLayout {
    const val SHEET_SIZE_POINTS = 288f // 4 in
    const val MARGIN = 10.8f // 0.15 in
    const val CODE_FONT_SIZE = 10f
    const val LABEL_FONT_SIZE = 7.5f
    const val HEADER_FONT_SIZE = 7f

    private const val HEADER_HEIGHT = 11f
    private const val COLUMN_HEADER_HEIGHT = 11f
    private const val FOOTER_HEIGHT = 9f
    private const val ROW_LABEL_WIDTH = 17f
    private const val ZEBRA_GRAY = 0.90f // 0 = black, 1 = white

    data class Geometry(
        val gridLeft: Float,
        val gridTop: Float,
        val cellWidth: Float,
        val rowHeight: Float,
        val columns: Int,
        val rows: Int
    ) {
        val gridRight: Float get() = gridLeft + cellWidth * columns
        val gridBottom: Float get() = gridTop + rowHeight * rows
    }

    fun geometry(columns: Int, rows: Int): Geometry {
        val gridLeft = MARGIN + ROW_LABEL_WIDTH
        val gridTop = MARGIN + HEADER_HEIGHT + COLUMN_HEADER_HEIGHT
        val gridWidth = SHEET_SIZE_POINTS - MARGIN - gridLeft
        val gridHeight = SHEET_SIZE_POINTS - MARGIN - FOOTER_HEIGHT - gridTop
        return Geometry(
            gridLeft = gridLeft,
            gridTop = gridTop,
            cellWidth = gridWidth / columns,
            rowHeight = gridHeight / rows,
            columns = columns,
            rows = rows
        )
    }

    /** Approximate width of monospace text: glyph advance is ~0.6 em in common mono fonts. */
    fun monospaceWidth(text: String, size: Float): Float = text.length * size * 0.6f

    fun build(sheet: CodeSheet, dateText: String): List<DrawOp> {
        val g = geometry(sheet.columns, sheet.rows)
        val ops = mutableListOf<DrawOp>()

        // White background, so PNG exports aren't transparent:
        ops += DrawOp.Rect(0f, 0f, SHEET_SIZE_POINTS, SHEET_SIZE_POINTS, gray = 1f)

        // Header:
        ops += DrawOp.Text(
            text = "QRAlarm E-Ink · Sheet #${sheet.shortId}",
            x = MARGIN,
            y = MARGIN + HEADER_FONT_SIZE,
            size = HEADER_FONT_SIZE,
            monospace = false,
            bold = true,
            align = DrawOp.Align.LEFT
        )
        ops += DrawOp.Text(
            text = dateText,
            x = SHEET_SIZE_POINTS - MARGIN,
            y = MARGIN + HEADER_FONT_SIZE,
            size = HEADER_FONT_SIZE,
            monospace = false,
            bold = false,
            align = DrawOp.Align.RIGHT
        )

        // Zebra stripes help the eye follow a row across:
        for (row in 1..sheet.rows) {
            if (row % 2 == 0) {
                val top = g.gridTop + (row - 1) * g.rowHeight
                ops += DrawOp.Rect(
                    MARGIN, top, g.gridRight, top + g.rowHeight, gray = ZEBRA_GRAY
                )
            }
        }

        // Column headers:
        for (column in 0 until sheet.columns) {
            ops += DrawOp.Text(
                text = "${'A' + column}",
                x = g.gridLeft + g.cellWidth * column + g.cellWidth / 2,
                y = g.gridTop - 3f,
                size = LABEL_FONT_SIZE + 1f,
                monospace = false,
                bold = true,
                align = DrawOp.Align.CENTER
            )
        }

        // Row labels and codes:
        val baselineOffset = (g.rowHeight + CODE_FONT_SIZE * 0.72f) / 2
        for (row in 1..sheet.rows) {
            val top = g.gridTop + (row - 1) * g.rowHeight
            ops += DrawOp.Text(
                text = row.toString(),
                x = g.gridLeft - 3f,
                y = top + (g.rowHeight + LABEL_FONT_SIZE * 0.72f) / 2,
                size = LABEL_FONT_SIZE,
                monospace = false,
                bold = true,
                align = DrawOp.Align.RIGHT
            )
            for (column in 0 until sheet.columns) {
                ops += DrawOp.Text(
                    text = CodeSheet.formatCode(sheet.codeAt(column, row)),
                    x = g.gridLeft + g.cellWidth * column + g.cellWidth / 2,
                    y = top + baselineOffset,
                    size = CODE_FONT_SIZE,
                    monospace = true,
                    bold = true,
                    align = DrawOp.Align.CENTER
                )
            }
        }

        // Grid lines: outer box, column separators, heavier rule every 5 rows.
        ops += DrawOp.Line(MARGIN, g.gridTop, g.gridRight, g.gridTop, 0.8f)
        ops += DrawOp.Line(MARGIN, g.gridBottom, g.gridRight, g.gridBottom, 0.8f)
        ops += DrawOp.Line(g.gridLeft, g.gridTop - COLUMN_HEADER_HEIGHT, g.gridLeft, g.gridBottom, 0.8f)
        for (column in 1 until sheet.columns) {
            val x = g.gridLeft + g.cellWidth * column
            ops += DrawOp.Line(x, g.gridTop, x, g.gridBottom, 0.3f, gray = 0.35f)
        }
        for (row in 5 until sheet.rows step 5) {
            val y = g.gridTop + g.rowHeight * row
            ops += DrawOp.Line(MARGIN, y, g.gridRight, y, 0.6f)
        }

        // Footer reminder:
        ops += DrawOp.Text(
            text = "Keep this away from your bed. Don't photograph or screenshot it.",
            x = SHEET_SIZE_POINTS / 2,
            y = SHEET_SIZE_POINTS - MARGIN - 1f,
            size = 6f,
            monospace = false,
            bold = false,
            align = DrawOp.Align.CENTER
        )

        return ops
    }

    /**
     * Crop marks and print instructions around the 4 x 4 in square when it's centred on a larger
     * page (e.g. US Letter, 612 x 792 pt). Coordinates are page coordinates.
     */
    fun buildPageExtras(squareLeft: Float, squareTop: Float): List<DrawOp> {
        val ops = mutableListOf<DrawOp>()
        val s = SHEET_SIZE_POINTS
        val gap = 6f
        val length = 18f
        val corners = listOf(
            squareLeft to squareTop,
            squareLeft + s to squareTop,
            squareLeft to squareTop + s,
            squareLeft + s to squareTop + s
        )
        for ((x, y) in corners) {
            val dx = if (x == squareLeft) -1 else 1
            val dy = if (y == squareTop) -1 else 1
            ops += DrawOp.Line(x + dx * gap, y, x + dx * (gap + length), y, 0.5f)
            ops += DrawOp.Line(x, y + dy * gap, x, y + dy * (gap + length), 0.5f)
        }
        val textX = squareLeft + s / 2
        ops += DrawOp.Text(
            text = "Print at 100% / \"Actual size\" (no fit-to-page). Cut along the corner marks.",
            x = textX,
            y = squareTop + s + 44f,
            size = 9f,
            monospace = false,
            bold = true,
            align = DrawOp.Align.CENTER
        )
        ops += DrawOp.Text(
            text = "The square should measure exactly 4 x 4 in (10.16 cm). Delete this file after printing.",
            x = textX,
            y = squareTop + s + 58f,
            size = 8f,
            monospace = false,
            bold = false,
            align = DrawOp.Align.CENTER
        )
        return ops
    }
}
