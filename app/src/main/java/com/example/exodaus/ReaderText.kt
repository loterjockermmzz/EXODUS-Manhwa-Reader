package com.example.exodaus

import com.google.mlkit.vision.text.Text

internal data class RecognizedLine(
    val text: String,
    val top: Int,
    val left: Int,
    val right: Int = left,
    val bottom: Int = top,
)

internal object ReaderText {
    fun lines(text: Text): List<RecognizedLine> =
        text.textBlocks.asSequence()
            .flatMap { block -> block.lines.asSequence() }
            .map { line ->
                val bounds = line.boundingBox
                RecognizedLine(
                    text = line.text,
                    top = bounds?.top ?: Int.MAX_VALUE,
                    left = bounds?.left ?: 0,
                    right = bounds?.right ?: 0,
                    bottom = bounds?.bottom ?: 0,
                )
            }.toList()

    fun orderedLines(text: Text): List<String> = order(lines(text)).map { it.text.trim() }

    fun orderedLines(lines: Iterable<RecognizedLine>): List<String> =
        order(lines).map { it.text.trim() }

    fun order(lines: Iterable<RecognizedLine>, rightToLeft: Boolean = false): List<RecognizedLine> {
        val sorted = lines.filter { it.text.trim().length >= 2 && normalize(it.text).isNotBlank() }
            .sortedWith(compareBy<RecognizedLine> { it.top }.thenBy { if (rightToLeft) -it.right else it.left })
        if (!rightToLeft) return sorted
        // Keep lines in the same horizontal band together, reading manga columns from right to left.
        return sorted.groupBy { it.top / 80 }.toSortedMap().values.flatMap { band ->
            band.sortedByDescending { it.right }
        }
    }

    fun normalize(text: String): String =
        text.lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
}

/** A small, time-bounded cache for text repeated by adjacent OCR frames while scrolling. */
internal class RecentTextDeduplicator(
    private val maxEntries: Int = 300,
    private val retentionMs: Long = 120_000L,
) {
    private val lastSpokenAt = LinkedHashMap<String, Long>()

    init {
        require(maxEntries > 0)
        require(retentionMs > 0)
    }

    fun shouldSpeak(text: String, nowMillis: Long): Boolean {
        val key = ReaderText.normalize(text)
        if (key.isBlank()) return false
        val iterator = lastSpokenAt.entries.iterator()
        while (iterator.hasNext()) {
            if (nowMillis - iterator.next().value > retentionMs) iterator.remove()
        }
        if (key in lastSpokenAt) return false
        lastSpokenAt[key] = nowMillis
        while (lastSpokenAt.size > maxEntries) lastSpokenAt.remove(lastSpokenAt.keys.first())
        return true
    }

    fun forget(text: String) {
        lastSpokenAt.remove(ReaderText.normalize(text))
    }

    fun clear() = lastSpokenAt.clear()
}
