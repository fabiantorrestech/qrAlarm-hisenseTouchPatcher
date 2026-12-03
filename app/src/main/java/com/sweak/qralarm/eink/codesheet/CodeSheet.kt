package com.sweak.qralarm.eink.codesheet

import kotlinx.serialization.Serializable
import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * A printed sheet of 8-digit codes laid out in a grid. Cells are named by a column letter and a
 * 1-based row number, e.g. "C14". [codes] are stored row by row.
 */
@Serializable
data class CodeSheet(
    val shortId: String,
    val createdAtMillis: Long,
    val columns: Int,
    val rows: Int,
    val codes: List<String>
) {
    init {
        require(columns in 1..26) { "columns must be 1..26" }
        require(rows >= 1) { "rows must be positive" }
        require(codes.size == columns * rows) { "codes must fill the grid" }
    }

    val cellNames: List<String>
        get() = (1..rows).flatMap { row -> (0 until columns).map { cellName(it, row) } }

    fun codeAt(cell: String): String? {
        val (columnIndex, row) = parseCell(cell) ?: return null
        if (columnIndex >= columns || row !in 1..rows) return null
        return codes[(row - 1) * columns + columnIndex]
    }

    fun codeAt(columnIndex: Int, row: Int): String = codes[(row - 1) * columns + columnIndex]

    companion object {
        const val DEFAULT_COLUMNS = 4
        const val DEFAULT_ROWS = 20
        const val CODE_LENGTH = 8

        fun cellName(columnIndex: Int, row: Int): String = "${'A' + columnIndex}$row"

        /** Returns (zero-based column index, one-based row) or null for a malformed name. */
        fun parseCell(cell: String): Pair<Int, Int>? {
            val trimmed = cell.trim().uppercase()
            if (trimmed.length < 2) return null
            val column = trimmed[0]
            if (column !in 'A'..'Z') return null
            val row = trimmed.substring(1).toIntOrNull() ?: return null
            return (column - 'A') to row
        }

        /** "12345678" -> "1234 5678" for printing and display. */
        fun formatCode(code: String): String =
            if (code.length == CODE_LENGTH) code.substring(0, 4) + " " + code.substring(4)
            else code

        /** Keeps only the digits of what the user typed. */
        fun normalizeInput(input: String): String = input.filter { it in '0'..'9' }
    }
}

class CodeSheetGenerator(
    private val random: Random = SecureRandom().asKotlinRandom()
) {
    fun generate(
        createdAtMillis: Long,
        columns: Int = CodeSheet.DEFAULT_COLUMNS,
        rows: Int = CodeSheet.DEFAULT_ROWS
    ): CodeSheet {
        val codes = LinkedHashSet<String>()

        while (codes.size < columns * rows) {
            val candidate = buildString {
                repeat(CodeSheet.CODE_LENGTH) { append('0' + random.nextInt(10)) }
            }
            if (isAcceptable(candidate)) codes += candidate
        }

        val shortId = buildString {
            repeat(4) { append("0123456789ABCDEF"[random.nextInt(16)]) }
        }

        return CodeSheet(
            shortId = shortId,
            createdAtMillis = createdAtMillis,
            columns = columns,
            rows = rows,
            codes = codes.toList()
        )
    }

    companion object {
        /**
         * Rejects codes that are easy to remember or guess: fewer than 4 distinct digits,
         * runs of 3+ equal digits, ascending/descending sequences and repeated halves.
         */
        fun isAcceptable(code: String): Boolean {
            if (code.length != CodeSheet.CODE_LENGTH || !code.all { it in '0'..'9' }) return false
            if (code.toSet().size < 4) return false

            for (i in 0..code.length - 3) {
                if (code[i] == code[i + 1] && code[i + 1] == code[i + 2]) return false
            }

            val steps = code.zipWithNext { a, b -> b - a }
            if (steps.all { it == 1 } || steps.all { it == -1 }) return false

            val half = CodeSheet.CODE_LENGTH / 2
            if (code.substring(0, half) == code.substring(half)) return false

            return true
        }
    }
}

object CodeChallengePicker {
    /**
     * Picks a random cell, avoiding [recentCells] (most recent last) when possible and never
     * repeating [currentCell].
     */
    fun pickCell(
        sheet: CodeSheet,
        recentCells: List<String>,
        avoidCount: Int,
        currentCell: String? = null,
        random: Random = Random.Default
    ): String {
        val all = sheet.cellNames
        val avoid = recentCells.takeLast(avoidCount).toSet() + listOfNotNull(currentCell)
        val candidates = all.filterNot { it in avoid }.ifEmpty { all.filterNot { it == currentCell } }
        return candidates.ifEmpty { all }.random(random)
    }

    fun appendRecent(recentCells: List<String>, cell: String, keep: Int): List<String> =
        (recentCells.filterNot { it == cell } + cell).takeLast(keep)
}
