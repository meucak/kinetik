package com.kinetik.app.spicy

import java.util.Locale
import kotlin.math.max

object SingleStrokeFont {
    private val TR_LOCALE = Locale("tr", "TR")

    private fun s(vararg pts: Pair<Float, Float>): List<Pair<Float, Float>> = pts.toList()

    private val GLYPHS: Map<Char, List<List<Pair<Float, Float>>>> = mapOf(
        'A' to listOf(s(0f to 1f, 0.5f to 0f, 1f to 1f), s(0.2f to 0.65f, 0.8f to 0.65f)),
        'B' to listOf(s(0f to 1f, 0f to 0f, 0.72f to 0f, 0.9f to 0.12f, 0.9f to 0.35f, 0.7f to 0.48f, 0f to 0.48f), s(0.7f to 0.48f, 0.95f to 0.62f, 0.95f to 0.86f, 0.72f to 1f, 0f to 1f)),
        'C' to listOf(s(0.95f to 0.2f, 0.7f to 0f, 0.3f to 0f, 0.05f to 0.22f, 0.05f to 0.78f, 0.3f to 1f, 0.7f to 1f, 0.95f to 0.8f)),
        'Ç' to listOf(s(0.95f to 0.2f, 0.7f to 0f, 0.3f to 0f, 0.05f to 0.22f, 0.05f to 0.78f, 0.3f to 1f, 0.7f to 1f, 0.95f to 0.8f), s(0.5f to 1f, 0.46f to 1.18f, 0.34f to 1.24f)),
        'D' to listOf(s(0f to 1f, 0f to 0f, 0.6f to 0f, 0.95f to 0.22f, 0.95f to 0.78f, 0.6f to 1f, 0f to 1f)),
        'E' to listOf(s(0.92f to 0f, 0f to 0f, 0f to 1f, 0.92f to 1f), s(0f to 0.5f, 0.72f to 0.5f)),
        'F' to listOf(s(0.92f to 0f, 0f to 0f, 0f to 1f), s(0f to 0.5f, 0.72f to 0.5f)),
        'G' to listOf(s(0.95f to 0.2f, 0.7f to 0f, 0.3f to 0f, 0.05f to 0.22f, 0.05f to 0.78f, 0.3f to 1f, 0.75f to 1f, 0.95f to 0.78f, 0.95f to 0.54f, 0.52f to 0.54f)),
        'Ğ' to listOf(s(0.95f to 0.2f, 0.7f to 0f, 0.3f to 0f, 0.05f to 0.22f, 0.05f to 0.78f, 0.3f to 1f, 0.75f to 1f, 0.95f to 0.78f, 0.95f to 0.54f, 0.52f to 0.54f), s(0.24f to -0.22f, 0.5f to -0.1f, 0.76f to -0.22f)),
        'H' to listOf(s(0f to 0f, 0f to 1f), s(0f to 0.5f, 0.95f to 0.5f), s(0.95f to 0f, 0.95f to 1f)),
        'I' to listOf(s(0.28f to 0f, 0.72f to 0f), s(0.5f to 0f, 0.5f to 1f), s(0.28f to 1f, 0.72f to 1f)),
        'İ' to listOf(s(0.28f to 0f, 0.72f to 0f), s(0.5f to 0f, 0.5f to 1f), s(0.28f to 1f, 0.72f to 1f), s(0.5f to -0.22f, 0.5f to -0.12f)),
        'J' to listOf(s(0.85f to 0f, 0.85f to 0.78f, 0.62f to 1f, 0.3f to 1f, 0.08f to 0.78f)),
        'K' to listOf(s(0f to 0f, 0f to 1f), s(0.92f to 0f, 0f to 0.52f, 0.95f to 1f)),
        'L' to listOf(s(0f to 0f, 0f to 1f, 0.92f to 1f)),
        'M' to listOf(s(0f to 1f, 0f to 0f, 0.5f to 0.56f, 1f to 0f, 1f to 1f)),
        'N' to listOf(s(0f to 1f, 0f to 0f, 0.95f to 1f, 0.95f to 0f)),
        'O' to listOf(s(0.3f to 0f, 0.7f to 0f, 0.95f to 0.22f, 0.95f to 0.78f, 0.7f to 1f, 0.3f to 1f, 0.05f to 0.78f, 0.05f to 0.22f, 0.3f to 0f)),
        'Ö' to listOf(s(0.3f to 0f, 0.7f to 0f, 0.95f to 0.22f, 0.95f to 0.78f, 0.7f to 1f, 0.3f to 1f, 0.05f to 0.78f, 0.05f to 0.22f, 0.3f to 0f), s(0.3f to -0.2f, 0.3f to -0.1f), s(0.7f to -0.2f, 0.7f to -0.1f)),
        'P' to listOf(s(0f to 1f, 0f to 0f, 0.72f to 0f, 0.95f to 0.14f, 0.95f to 0.38f, 0.72f to 0.52f, 0f to 0.52f)),
        'Q' to listOf(s(0.3f to 0f, 0.7f to 0f, 0.95f to 0.22f, 0.95f to 0.78f, 0.7f to 1f, 0.3f to 1f, 0.05f to 0.78f, 0.05f to 0.22f, 0.3f to 0f), s(0.58f to 0.72f, 1f to 1.05f)),
        'R' to listOf(s(0f to 1f, 0f to 0f, 0.72f to 0f, 0.95f to 0.14f, 0.95f to 0.38f, 0.72f to 0.52f, 0f to 0.52f), s(0.48f to 0.52f, 0.95f to 1f)),
        'S' to listOf(s(0.92f to 0.18f, 0.7f to 0f, 0.28f to 0f, 0.08f to 0.18f, 0.08f to 0.36f, 0.3f to 0.48f, 0.72f to 0.54f, 0.95f to 0.68f, 0.95f to 0.85f, 0.72f to 1f, 0.25f to 1f, 0.05f to 0.82f)),
        'Ş' to listOf(s(0.92f to 0.18f, 0.7f to 0f, 0.28f to 0f, 0.08f to 0.18f, 0.08f to 0.36f, 0.3f to 0.48f, 0.72f to 0.54f, 0.95f to 0.68f, 0.95f to 0.85f, 0.72f to 1f, 0.25f to 1f, 0.05f to 0.82f), s(0.5f to 1f, 0.46f to 1.18f, 0.34f to 1.24f)),
        'T' to listOf(s(0f to 0f, 1f to 0f), s(0.5f to 0f, 0.5f to 1f)),
        'U' to listOf(s(0.05f to 0f, 0.05f to 0.78f, 0.3f to 1f, 0.7f to 1f, 0.95f to 0.78f, 0.95f to 0f)),
        'Ü' to listOf(s(0.05f to 0f, 0.05f to 0.78f, 0.3f to 1f, 0.7f to 1f, 0.95f to 0.78f, 0.95f to 0f), s(0.3f to -0.2f, 0.3f to -0.1f), s(0.7f to -0.2f, 0.7f to -0.1f)),
        'V' to listOf(s(0f to 0f, 0.5f to 1f, 1f to 0f)),
        'W' to listOf(s(0f to 0f, 0.22f to 1f, 0.5f to 0.45f, 0.78f to 1f, 1f to 0f)),
        'X' to listOf(s(0f to 0f, 1f to 1f), s(1f to 0f, 0f to 1f)),
        'Y' to listOf(s(0f to 0f, 0.5f to 0.52f, 1f to 0f), s(0.5f to 0.52f, 0.5f to 1f)),
        'Z' to listOf(s(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)),
        '0' to listOf(s(0.3f to 0f, 0.7f to 0f, 0.92f to 0.22f, 0.92f to 0.78f, 0.7f to 1f, 0.3f to 1f, 0.08f to 0.78f, 0.08f to 0.22f, 0.3f to 0f), s(0.16f to 0.84f, 0.84f to 0.16f)),
        '1' to listOf(s(0.28f to 0.22f, 0.55f to 0f, 0.55f to 1f), s(0.28f to 1f, 0.82f to 1f)),
        '2' to listOf(s(0.1f to 0.22f, 0.3f to 0f, 0.75f to 0f, 0.92f to 0.2f, 0.92f to 0.38f, 0.08f to 1f, 0.95f to 1f)),
        '3' to listOf(s(0.1f to 0.15f, 0.32f to 0f, 0.75f to 0f, 0.92f to 0.18f, 0.92f to 0.34f, 0.65f to 0.48f, 0.4f to 0.48f), s(0.65f to 0.48f, 0.95f to 0.64f, 0.95f to 0.84f, 0.72f to 1f, 0.3f to 1f, 0.08f to 0.85f)),
        '4' to listOf(s(0.75f to 1f, 0.75f to 0f, 0.05f to 0.68f, 0.98f to 0.68f)),
        '5' to listOf(s(0.9f to 0f, 0.12f to 0f, 0.1f to 0.45f, 0.72f to 0.45f, 0.95f to 0.62f, 0.95f to 0.84f, 0.72f to 1f, 0.28f to 1f, 0.08f to 0.84f)),
        '6' to listOf(s(0.85f to 0.14f, 0.65f to 0f, 0.3f to 0f, 0.08f to 0.24f, 0.08f to 0.8f, 0.3f to 1f, 0.72f to 1f, 0.94f to 0.8f, 0.94f to 0.62f, 0.72f to 0.46f, 0.08f to 0.46f)),
        '7' to listOf(s(0.05f to 0f, 0.95f to 0f, 0.35f to 1f)),
        '8' to listOf(s(0.5f to 0.48f, 0.2f to 0.35f, 0.12f to 0.18f, 0.3f to 0f, 0.7f to 0f, 0.88f to 0.18f, 0.8f to 0.35f, 0.5f to 0.48f, 0.85f to 0.64f, 0.94f to 0.82f, 0.72f to 1f, 0.28f to 1f, 0.06f to 0.82f, 0.15f to 0.64f, 0.5f to 0.48f)),
        '9' to listOf(s(0.92f to 0.5f, 0.28f to 0.5f, 0.08f to 0.34f, 0.08f to 0.16f, 0.3f to 0f, 0.72f to 0f, 0.94f to 0.2f, 0.94f to 0.76f, 0.7f to 1f, 0.32f to 1f, 0.12f to 0.86f)),
        '-' to listOf(s(0.18f to 0.5f, 0.82f to 0.5f)),
        '.' to listOf(s(0.46f to 0.95f, 0.54f to 0.95f)),
        '!' to listOf(s(0.5f to 0f, 0.5f to 0.72f), s(0.5f to 0.92f, 0.5f to 1f)),
        '?' to listOf(s(0.12f to 0.2f, 0.32f to 0f, 0.72f to 0f, 0.9f to 0.18f, 0.9f to 0.34f, 0.5f to 0.56f, 0.5f to 0.74f), s(0.5f to 0.92f, 0.5f to 1f)),
        '+' to listOf(s(0.5f to 0.2f, 0.5f to 0.8f), s(0.2f to 0.5f, 0.8f to 0.5f)),
        '♥' to listOf(s(0.5f to 0.98f, 0.1f to 0.58f, 0.04f to 0.32f, 0.22f to 0.08f, 0.42f to 0.12f, 0.5f to 0.28f, 0.58f to 0.12f, 0.78f to 0.08f, 0.96f to 0.32f, 0.9f to 0.58f, 0.5f to 0.98f))
    )

    fun textToStrokes(rawText: String, maxCharsPerLine: Int = 8): List<List<NormPoint>> {
        val cleaned = rawText
            .replace("<3", "♥")
            .replace("\r\n", "\n")
            .trim()
            .uppercase(TR_LOCALE)
        if (cleaned.isEmpty()) return emptyList()

        val lines = wrapLines(cleaned, maxCharsPerLine)
        val letterSpacing = 0.32f
        val lineSpacing = 0.45f
        val glyphW = 1.0f
        val glyphH = 1.0f
        val spaceW = 0.75f

        val rawStrokes = ArrayList<List<Pair<Float, Float>>>()
        lines.forEachIndexed { lineIdx, line ->
            val yOffset = lineIdx * (glyphH + lineSpacing)
            var xCursor = 0f
            val lineWidth = line.sumOf { ch ->
                (if (ch == ' ') spaceW else glyphW + letterSpacing).toDouble()
            }.toFloat() - if (line.isNotEmpty() && line.last() != ' ') letterSpacing else 0f
            xCursor -= lineWidth * 0.5f

            for (ch in line) {
                if (ch == ' ') {
                    xCursor += spaceW
                    continue
                }
                val glyph = GLYPHS[ch]
                if (glyph != null) {
                    for (stroke in glyph) {
                        if (stroke.size >= 2) {
                            rawStrokes.add(stroke.map { (x, y) -> (x + xCursor) to (y + yOffset) })
                        }
                    }
                    xCursor += glyphW + letterSpacing
                } else {
                    xCursor += spaceW * 0.6f
                }
            }
        }

        if (rawStrokes.isEmpty()) return emptyList()

        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (st in rawStrokes) {
            for ((x, y) in st) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }

        val spanX = max(0.001f, maxX - minX)
        val spanY = max(0.001f, maxY - minY)
        val targetSpan = 0.84f // [0.08f .. 0.92f]
        val scale = targetSpan / max(spanX, spanY)
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f

        return rawStrokes.map { st ->
            st.map { (x, y) ->
                NormPoint(
                    x = 0.5f + (x - cx) * scale,
                    y = 0.5f + (y - cy) * scale
                )
            }
        }
    }

    private fun wrapLines(text: String, maxCharsPerLine: Int): List<String> {
        val out = ArrayList<String>()
        for (paragraph in text.split('\n')) {
            val trimmed = paragraph.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.length <= maxCharsPerLine) {
                out.add(trimmed)
                continue
            }
            val words = trimmed.split(Regex("\\s+"))
            var current = StringBuilder()
            for (word in words) {
                if (word.length > maxCharsPerLine) {
                    if (current.isNotEmpty()) {
                        out.add(current.toString())
                        current = StringBuilder()
                    }
                    var idx = 0
                    while (idx < word.length) {
                        val end = (idx + maxCharsPerLine).coerceAtMost(word.length)
                        out.add(word.substring(idx, end))
                        idx = end
                    }
                } else if (current.isEmpty()) {
                    current.append(word)
                } else if (current.length + 1 + word.length <= maxCharsPerLine) {
                    current.append(' ').append(word)
                } else {
                    out.add(current.toString())
                    current = StringBuilder(word)
                }
            }
            if (current.isNotEmpty()) out.add(current.toString())
        }
        return out
    }
}
