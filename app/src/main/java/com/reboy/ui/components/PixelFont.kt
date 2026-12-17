package com.reboy.ui.components

/** Police 5 × 7 pixels pour le logo et le fond animé « REBOY ». */
object PixelFont {
    private val glyphs = mapOf(
        'R' to listOf("XXXX.", "X...X", "X...X", "XXXX.", "X.X..", "X..X.", "X...X"),
        'E' to listOf("XXXXX", "X....", "X....", "XXXX.", "X....", "X....", "XXXXX"),
        'B' to listOf("XXXX.", "X...X", "X...X", "XXXX.", "X...X", "X...X", "XXXX."),
        'O' to listOf(".XXX.", "X...X", "X...X", "X...X", "X...X", "X...X", ".XXX."),
        'Y' to listOf("X...X", "X...X", ".X.X.", "..X..", "..X..", "..X..", "..X.."),
    )

    const val WIDTH = 5
    const val HEIGHT = 7

    /** Cases pleines d'un mot : (colonne, ligne), lettres espacées d'une colonne. */
    fun cells(text: String): List<Pair<Int, Int>> = buildList {
        text.uppercase().forEachIndexed { index, ch ->
            val glyph = glyphs[ch] ?: return@forEachIndexed
            glyph.forEachIndexed { y, row ->
                row.forEachIndexed { x, c -> if (c == 'X') add(index * (WIDTH + 1) + x to y) }
            }
        }
    }

    fun columns(text: String) = text.length * (WIDTH + 1) - 1
}
