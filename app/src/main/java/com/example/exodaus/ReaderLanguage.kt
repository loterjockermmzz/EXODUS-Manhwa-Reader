package com.example.exodaus

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

internal enum class ReaderLanguage(val label: String, val translateCode: String?) {
    AUTO("Auto detect", null),
    ENGLISH("English", "en"),
    KOREAN("Korean", "ko"),
    JAPANESE("Japanese", "ja"),
    CHINESE_SIMPLIFIED("Chinese (Simplified)", "zh"),
    CHINESE_TRADITIONAL("Chinese (Traditional)", "zh"),
    HINDI("Hindi", "hi");

    companion object {
        fun fromStorage(value: String?): ReaderLanguage =
            entries.firstOrNull { it.name == value } ?: AUTO

        fun detectScript(text: String): ReaderLanguage {
            val counts = mutableMapOf<ReaderLanguage, Int>()
            text.codePoints().forEach { code ->
                val language = when (code) {
                    in 0xAC00..0xD7AF, in 0x1100..0x11FF -> KOREAN
                    in 0x3040..0x30FF -> JAPANESE
                    in 0x4E00..0x9FFF -> CHINESE_SIMPLIFIED
                    in 0x0900..0x097F -> HINDI
                    in 0x0041..0x024F -> ENGLISH
                    else -> null
                }
                if (language != null) counts[language] = (counts[language] ?: 0) + 1
            }
            if ((counts[JAPANESE] ?: 0) > 0) return JAPANESE
            return counts.maxByOrNull { it.value }?.key ?: AUTO
        }
    }
}

/** Owns the small set of script recognizers and tries a single script for manually selected input.
 * Auto mode runs Latin first, then checks non-Latin recognizers only when Latin OCR yields nothing.
 */
internal class ComicOcrEngine {
    private val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val chinese = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private val devanagari = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    private val japanese = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    private val korean = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())

    fun process(image: InputImage, language: ReaderLanguage): Task<List<RecognizedLine>> {
        val recognizer = when (language) {
            ReaderLanguage.KOREAN -> korean
            ReaderLanguage.JAPANESE -> japanese
            ReaderLanguage.CHINESE_SIMPLIFIED, ReaderLanguage.CHINESE_TRADITIONAL -> chinese
            ReaderLanguage.HINDI -> devanagari
            ReaderLanguage.ENGLISH -> latin
            ReaderLanguage.AUTO -> latin
        }
        if (language != ReaderLanguage.AUTO) {
            return recognizer.process(image).continueWith { task ->
                if (task.isSuccessful) ReaderText.lines(task.result) else throw (task.exception ?: IllegalStateException("OCR failed"))
            }
        }
        val result = TaskCompletionSource<List<RecognizedLine>>()
        latin.process(image).addOnCompleteListener { latinTask ->
            if (latinTask.isSuccessful) {
                val latinLines = ReaderText.lines(latinTask.result)
                if (latinLines.isNotEmpty()) {
                    result.trySetResult(latinLines)
                } else {
                    runAutoFallback(image, result)
                }
            } else {
                runAutoFallback(image, result)
            }
        }
        return result.task
    }

    private fun runAutoFallback(image: InputImage, output: TaskCompletionSource<List<RecognizedLine>>) {
        val recognizers = listOf(japanese, korean, chinese, devanagari)
        val accumulated = mutableListOf<RecognizedLine>()
        var lastFailure: Exception? = null
        fun next(index: Int) {
            if (index >= recognizers.size) {
                if (accumulated.isEmpty() && lastFailure != null) {
                    output.trySetException(lastFailure!!)
                } else {
                    output.trySetResult(ReaderText.order(accumulated))
                }
                return
            }
            recognizers[index].process(image).addOnCompleteListener { task ->
                if (task.isSuccessful) accumulated += ReaderText.lines(task.result)
                else if (task.exception != null) lastFailure = task.exception
                next(index + 1)
            }
        }
        next(0)
    }

    fun close() {
        latin.close()
        chinese.close()
        devanagari.close()
        japanese.close()
        korean.close()
    }
}
