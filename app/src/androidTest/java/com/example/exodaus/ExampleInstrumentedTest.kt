package com.example.exodaus

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.example.exodaus", appContext.packageName)
    }

    @Test
    fun latinOcrRecognizesAndOrdersKnownComicDialogue() {
        val bitmap = makeComicPage()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val completed = CountDownLatch(1)
        var recognized: List<String>? = null
        var failure: Exception? = null

        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener {
                    recognized = ReaderText.orderedLines(it)
                    completed.countDown()
                }
                .addOnFailureListener {
                    failure = it
                    completed.countDown()
                }

            assertTrue("OCR timed out", completed.await(45, TimeUnit.SECONDS))
            assertTrue("OCR failed: $failure", failure == null)
            val lines = requireNotNull(recognized)
            val normalized = lines.map(ReaderText::normalize)
            assertEquals(
                listOf(
                    "thecityfellsilent",
                    "wehavetomove",
                    "waitforme",
                    "thenrun",
                    "iwontleaveyoubehind",
                ),
                normalized,
            )
        } finally {
            bitmap.recycle()
            recognizer.close()
        }
    }

    @Test
    fun latinOcrDialogueIsAcceptedAndCompletedByTts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = makeComicPage()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val ocrDone = CountDownLatch(1)
        val ttsReady = CountDownLatch(1)
        val speechStarted = CountDownLatch(1)
        val speechDone = CountDownLatch(1)
        var lines: List<String>? = null
        var failure: String? = null
        var initStatus = TextToSpeech.ERROR
        val engine = TextToSpeech(context) {
            initStatus = it
            ttsReady.countDown()
        }
        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    lines = ReaderText.orderedLines(result)
                    ocrDone.countDown()
                }
                .addOnFailureListener {
                    failure = "OCR failed: ${it.localizedMessage}"
                    ocrDone.countDown()
                }
            assertTrue("Comic OCR timed out", ocrDone.await(45, TimeUnit.SECONDS))
            assertEquals(null, failure)
            val recognized = requireNotNull(lines)
            assertTrue("Expected dialogue was not recognized: $recognized", recognized.any {
                ReaderText.normalize(it).contains("wehavetomove")
            })

            assertTrue("TTS initialization timed out", ttsReady.await(30, TimeUnit.SECONDS))
            assertEquals(TextToSpeech.SUCCESS, initStatus)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) { speechStarted.countDown() }
                override fun onDone(utteranceId: String) { speechDone.countDown() }
                override fun onError(utteranceId: String) {
                    failure = "TTS failed while speaking OCR output"
                    speechDone.countDown()
                }
                override fun onStop(utteranceId: String, interrupted: Boolean) {
                    failure = "TTS stopped before completing OCR output"
                    speechDone.countDown()
                }
            })
            assertTrue(engine.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE)
            assertEquals(
                TextToSpeech.SUCCESS,
                engine.speak(recognized.joinToString(". "), TextToSpeech.QUEUE_FLUSH, null, "ocr-to-tts"),
            )
            assertTrue("TTS did not start recognized dialogue", speechStarted.await(15, TimeUnit.SECONDS))
            assertTrue("TTS did not complete recognized dialogue: $failure", speechDone.await(45, TimeUnit.SECONDS))
            assertEquals(null, failure)
        } finally {
            engine.stop()
            engine.shutdown()
            recognizer.close()
            bitmap.recycle()
        }
    }

    @Test
    fun androidTtsStartsAndFinishesAnUtterance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val initialized = CountDownLatch(1)
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var initStatus = TextToSpeech.ERROR
        var utteranceError: String? = null
        val engine = TextToSpeech(context) {
            initStatus = it
            initialized.countDown()
        }

        try {
            assertTrue("TTS initialization timed out", initialized.await(30, TimeUnit.SECONDS))
            assertEquals("TTS engine initialization failed", TextToSpeech.SUCCESS, initStatus)

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) {
                    started.countDown()
                }

                override fun onDone(utteranceId: String) {
                    finished.countDown()
                }

                override fun onError(utteranceId: String) {
                    utteranceError = "TTS reported an utterance error"
                    finished.countDown()
                }

                override fun onStop(utteranceId: String, interrupted: Boolean) {
                    utteranceError = "TTS stopped the utterance (interrupted=$interrupted)"
                    finished.countDown()
                }
            })
            engine.setSpeechRate(0.9f)
            val languageStatus = engine.setLanguage(Locale.US)
            assertTrue("English voice unavailable: $languageStatus", languageStatus >= TextToSpeech.LANG_AVAILABLE)

            val result = engine.speak(
                "The city fell silent. We have to move. Wait for me. Then run. I will not leave you behind.",
                TextToSpeech.QUEUE_FLUSH,
                null,
                "stage1-tts-validation",
            )
            assertEquals("TTS did not accept the utterance", TextToSpeech.SUCCESS, result)
            assertTrue("TTS never started the utterance", started.await(15, TimeUnit.SECONDS))
            assertTrue("TTS did not finish audio playback: $utteranceError", finished.await(45, TimeUnit.SECONDS))
            assertEquals(null, utteranceError)
        } finally {
            engine.stop()
            engine.shutdown()
        }
    }

    @Test
    fun androidTtsStopInterruptsAnActiveUtterance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val initialized = CountDownLatch(1)
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        var initStatus = TextToSpeech.ERROR
        var interrupted = false
        var error: String? = null
        val engine = TextToSpeech(context) {
            initStatus = it
            initialized.countDown()
        }

        try {
            assertTrue("TTS initialization timed out", initialized.await(30, TimeUnit.SECONDS))
            assertEquals("TTS engine initialization failed", TextToSpeech.SUCCESS, initStatus)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) {
                    started.countDown()
                }

                override fun onDone(utteranceId: String) {
                    error = "Utterance completed before Stop interrupted it"
                    stopped.countDown()
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String) {
                    error = "TTS failed before Stop"
                    stopped.countDown()
                }

                override fun onStop(utteranceId: String, wasInterrupted: Boolean) {
                    interrupted = wasInterrupted
                    stopped.countDown()
                }
            })
            engine.setSpeechRate(1f)
            assertTrue(engine.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE)
            val longUtterance = List(35) { "This sentence is being spoken to verify immediate interruption." }
                .joinToString(" ")
            assertEquals(
                TextToSpeech.SUCCESS,
                engine.speak(longUtterance, TextToSpeech.QUEUE_FLUSH, null, "stage1-stop-validation"),
            )
            assertTrue("TTS never started the utterance", started.await(15, TimeUnit.SECONDS))

            engine.stop()

            assertTrue("TTS did not report the interrupted utterance", stopped.await(5, TimeUnit.SECONDS))
            assertEquals(null, error)
            assertTrue("TTS stop callback did not mark the utterance interrupted", interrupted)
        } finally {
            engine.stop()
            engine.shutdown()
        }
    }

    private fun makeComicPage(): Bitmap {
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(220, 226, 234)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 32f
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        }

        val panels = listOf(
            RectF(18f, 18f, 702f, 405f),
            RectF(18f, 425f, 702f, 835f),
            RectF(18f, 855f, 702f, 1262f),
        )
        panels.forEach { panel ->
            canvas.drawRoundRect(panel, 8f, 8f, panelPaint)
            canvas.drawRoundRect(panel, 8f, 8f, borderPaint)
        }

        val dialogue = listOf(
            Triple(RectF(38f, 58f, 672f, 138f), "THE CITY FELL SILENT.", 112f),
            Triple(RectF(38f, 170f, 672f, 252f), "WE HAVE TO MOVE.", 224f),
            Triple(RectF(38f, 480f, 672f, 562f), "WAIT FOR ME!", 536f),
            Triple(RectF(38f, 660f, 672f, 742f), "THEN RUN!", 716f),
            Triple(RectF(38f, 1010f, 672f, 1092f), "I WON'T LEAVE YOU BEHIND.", 1066f),
        )
        dialogue.forEach { (bubble, line, baseline) ->
            canvas.drawRoundRect(bubble, 34f, 34f, bubblePaint)
            val width = textPaint.measureText(line)
            canvas.drawText(line, (720f - width) / 2f, baseline, textPaint)
        }
        return bitmap
    }
}
