package com.sweak.qralarm.eink

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotIn
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.sweak.qralarm.eink.codesheet.CodeChallengePicker
import com.sweak.qralarm.eink.codesheet.CodeSheet
import com.sweak.qralarm.eink.codesheet.CodeSheetGenerator
import com.sweak.qralarm.eink.codesheet.CodeSheetLayout
import com.sweak.qralarm.eink.codesheet.DrawOp
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.random.Random

class CodeSheetTest {

    private val sheet = CodeSheetGenerator(Random(42)).generate(createdAtMillis = 0L)

    @Test
    fun `generates 80 unique acceptable 8-digit codes in a 4 x 20 grid`() {
        assertThat(sheet.columns).isEqualTo(4)
        assertThat(sheet.rows).isEqualTo(20)
        assertThat(sheet.codes.size).isEqualTo(80)
        assertThat(sheet.codes.toSet().size).isEqualTo(80)
        sheet.codes.forEach { code ->
            assertThat(code.length).isEqualTo(8)
            assertThat(code.all { it in '0'..'9' }).isTrue()
            assertThat(CodeSheetGenerator.isAcceptable(code)).isTrue()
        }
        assertThat(sheet.shortId.length).isEqualTo(4)
    }

    @Test
    fun `rejects easy codes`() {
        listOf("11111111", "12345678", "87654321", "12341234", "11122233", "12221345", "1234567", "1234567a")
            .forEach { assertThat(CodeSheetGenerator.isAcceptable(it)).isFalse() }
        assertThat(CodeSheetGenerator.isAcceptable("40718293")).isTrue()
    }

    @Test
    fun `cells map to codes row by row`() {
        assertThat(sheet.codeAt("A1")).isEqualTo(sheet.codes[0])
        assertThat(sheet.codeAt("D1")).isEqualTo(sheet.codes[3])
        assertThat(sheet.codeAt("A2")).isEqualTo(sheet.codes[4])
        assertThat(sheet.codeAt("c14")).isEqualTo(sheet.codes[13 * 4 + 2])
        assertThat(sheet.codeAt("E1")).isNull()
        assertThat(sheet.codeAt("A21")).isNull()
        assertThat(sheet.codeAt("A0")).isNull()
        assertThat(sheet.codeAt("??")).isNull()
        assertThat(sheet.cellNames.size).isEqualTo(80)
    }

    @Test
    fun `input normalization and formatting`() {
        assertThat(CodeSheet.normalizeInput(" 1234 5678 ")).isEqualTo("12345678")
        assertThat(CodeSheet.formatCode("12345678")).isEqualTo("1234 5678")
    }

    @Test
    fun `picker avoids recent cells and the current cell`() {
        val recent = sheet.cellNames.take(10)
        repeat(200) { seed ->
            val cell = CodeChallengePicker.pickCell(
                sheet = sheet,
                recentCells = recent,
                avoidCount = 10,
                currentCell = "D20",
                random = Random(seed)
            )
            assertThat(cell).isNotIn(*recent.toTypedArray())
            assertThat(cell).isNotEqualTo("D20")
        }
    }

    @Test
    fun `recent list keeps the last N unique cells`() {
        var recent = emptyList<String>()
        listOf("A1", "B2", "A1", "C3", "D4").forEach {
            recent = CodeChallengePicker.appendRecent(recent, it, keep = 3)
        }
        assertThat(recent).isEqualTo(listOf("A1", "C3", "D4"))
    }

    @Test
    fun `sheet survives json round trip`() {
        val json = Json.encodeToString(CodeSheet.serializer(), sheet)
        assertThat(Json.decodeFromString(CodeSheet.serializer(), json)).isEqualTo(sheet)
    }

    @Test
    fun `layout keeps every code inside its cell and the sheet inside 4 x 4 in`() {
        val g = CodeSheetLayout.geometry(sheet.columns, sheet.rows)
        val codeWidth = CodeSheetLayout.monospaceWidth("1234 5678", CodeSheetLayout.CODE_FONT_SIZE)
        assertThat(codeWidth + 4f).isLessThanOrEqualTo(g.cellWidth)
        assertThat(CodeSheetLayout.CODE_FONT_SIZE).isLessThanOrEqualTo(g.rowHeight)
        assertThat(g.gridRight).isLessThanOrEqualTo(CodeSheetLayout.SHEET_SIZE_POINTS - CodeSheetLayout.MARGIN + 0.01f)
        assertThat(g.gridBottom).isLessThanOrEqualTo(CodeSheetLayout.SHEET_SIZE_POINTS - CodeSheetLayout.MARGIN)

        val ops = CodeSheetLayout.build(sheet, "2026-12-03")
        val texts = ops.filterIsInstance<DrawOp.Text>()
        assertThat(texts.count { it.monospace }).isEqualTo(80)
        texts.forEach {
            assertThat(it.y).isLessThanOrEqualTo(CodeSheetLayout.SHEET_SIZE_POINTS)
        }
    }
}
