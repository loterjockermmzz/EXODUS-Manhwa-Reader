package com.example.exodaus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTextTest {
    @Test
    fun ordersLinesFromTopToBottomAndLeftToRight() {
        val ordered = ReaderText.orderedLines(
            listOf(
                RecognizedLine("right panel", top = 20, left = 200),
                RecognizedLine("lower panel", top = 80, left = 0),
                RecognizedLine("left panel", top = 20, left = 10),
            )
        )

        assertEquals(listOf("left panel", "right panel", "lower panel"), ordered)
    }

    @Test
    fun normalizationIgnoresCaseAndPunctuationButKeepsUnicodeLetters() {
        assertEquals("héllo世界42", ReaderText.normalize("Héllo, 世界! 42"))
    }

    @Test
    fun orderedLinesDropsBlankAndSingleCharacterNoise() {
        assertEquals(
            listOf("Hello"),
            ReaderText.orderedLines(
                listOf(
                    RecognizedLine("  ", top = 1, left = 1),
                    RecognizedLine("x", top = 2, left = 1),
                    RecognizedLine(" Hello ", top = 3, left = 1),
                )
            )
        )
    }

    @Test
    fun recentTextDeduplicatorSuppressesOverlapButExpiresOldLines() {
        val deduplicator = RecentTextDeduplicator(maxEntries = 2, retentionMs = 100)

        assertTrue(deduplicator.shouldSpeak("Wait!", nowMillis = 10))
        assertFalse(deduplicator.shouldSpeak("wait", nowMillis = 50))
        assertTrue(deduplicator.shouldSpeak("WAIT", nowMillis = 111))
    }

    @Test
    fun recentTextDeduplicatorCanRequeueCurrentPageAndBoundsMemory() {
        val deduplicator = RecentTextDeduplicator(maxEntries = 2, retentionMs = 1_000)
        deduplicator.shouldSpeak("current page", nowMillis = 1)
        deduplicator.shouldSpeak("neighbor page", nowMillis = 2)

        deduplicator.forget("current page")
        assertTrue(deduplicator.shouldSpeak("current page", nowMillis = 3))
        deduplicator.shouldSpeak("new page", nowMillis = 4)
        assertTrue(deduplicator.shouldSpeak("neighbor page", nowMillis = 5))
    }

    @Test
    fun scriptDetectionRecognizesSupportedWritingSystems() {
        assertEquals(ReaderLanguage.KOREAN, ReaderLanguage.detectScript("안녕하세요"))
        assertEquals(ReaderLanguage.JAPANESE, ReaderLanguage.detectScript("これは漫画です"))
        assertEquals(ReaderLanguage.CHINESE_SIMPLIFIED, ReaderLanguage.detectScript("这是漫画"))
        assertEquals(ReaderLanguage.HINDI, ReaderLanguage.detectScript("यह कहानी है"))
        assertEquals(ReaderLanguage.ENGLISH, ReaderLanguage.detectScript("Hello there"))
    }

    @Test
    fun japaneseMangaReadingOrderMovesAcrossColumnsRightToLeft() {
        val ordered = ReaderText.order(
            listOf(
                RecognizedLine("left bubble", top = 10, left = 10, right = 90),
                RecognizedLine("right bubble", top = 10, left = 150, right = 230),
            ),
            rightToLeft = true,
        )
        assertEquals(listOf("right bubble", "left bubble"), ordered.map { it.text })
    }

    @Test
    fun pendingSpeechTrackerTracksQueuedAndCompletedUtterances() {
        val tracker = PendingSpeechTracker()

        assertFalse(tracker.hasPending)
        tracker.queued("first")
        tracker.queued("second")
        assertTrue(tracker.hasPending)

        tracker.completed("first")
        assertTrue(tracker.hasPending)
        tracker.completed("second")
        assertFalse(tracker.hasPending)

        tracker.queued("third")
        tracker.clear()
        assertFalse(tracker.hasPending)
    }
}
