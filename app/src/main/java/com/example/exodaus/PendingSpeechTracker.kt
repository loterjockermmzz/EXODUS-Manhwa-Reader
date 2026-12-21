package com.example.exodaus

import java.util.concurrent.ConcurrentHashMap

/** Tracks accepted TTS utterances without synchronous calls into the remote TTS service. */
internal class PendingSpeechTracker {
    private val utteranceIds = ConcurrentHashMap.newKeySet<String>()

    val hasPending: Boolean
        get() = utteranceIds.isNotEmpty()

    fun queued(utteranceId: String) {
        utteranceIds.add(utteranceId)
    }

    fun completed(utteranceId: String) {
        utteranceIds.remove(utteranceId)
    }

    fun clear() {
        utteranceIds.clear()
    }
}
