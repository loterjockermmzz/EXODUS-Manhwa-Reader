package com.example.exodaus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage


class ReaderService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var recognizer: ComicOcrEngine? = null
    private var comicTranslator: ComicTranslator? = null
    private var sourceLanguage = ReaderLanguage.AUTO
    private var translationEnabled = false
    private var translationInProgress = false
    private var lastFrameFingerprint: Long? = null
    @Volatile private var ocrReady = false
    private var emptyFrameFingerprint: Long? = null
    private var emptyFrameRetryAfter = 0L
    private var textToSpeech: TextToSpeech? = null
    private var defaultVoice: Voice? = null
    private val speechQueue = PendingSpeechTracker()
    @Volatile private var ttsReady = false
    @Volatile private var isPaused = false
    @Volatile private var imageBeingAnalyzed = false
    private val lastRecognizedLines = mutableListOf<String>()
    private val pendingLines = LinkedHashSet<String>()
    private var lastAnalysisAt = 0L
    private var captureStartedAt = 0L
    private var readingSpeed = 1f
    private var voiceName = ""
    private val spokenKeys = RecentTextDeduplicator()
    private val recognizedKeys = RecentTextDeduplicator()
    private var captureWidth = 0
    private var captureHeight = 0
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: "none"
        Log.i(TAG, "Received service action: $action")
        when (intent?.action) {
            ACTION_START -> startReader(intent)
            ACTION_PAUSE -> {
                isPaused = true
                textToSpeech?.stop()
                speechQueue.clear()
                publishStatus("Paused", running = true, paused = true)
            }
            ACTION_RESUME -> {
                isPaused = false
                synchronized(lastRecognizedLines) { lastRecognizedLines.toList() }
                    .forEach(spokenKeys::forget)
                flushPendingLines()
                publishStatus("Reading", running = true, paused = false)
            }
            ACTION_REPLAY -> replayLastText()
            ACTION_STOP -> stopReader("Stopped")
            ACTION_SETTINGS -> {
                readingSpeed = intent.getFloatExtra(EXTRA_SPEED, readingSpeed)
                voiceName = intent.getStringExtra(EXTRA_VOICE).orEmpty()
                sourceLanguage = ReaderLanguage.fromStorage(intent.getStringExtra(EXTRA_LANGUAGE) ?: sourceLanguage.name)
                val enableTranslation = intent.getBooleanExtra(EXTRA_TRANSLATION, translationEnabled)
                if (enableTranslation != translationEnabled) {
                    comicTranslator?.close()
                    comicTranslator = if (enableTranslation) ComicTranslator() else null
                    translationEnabled = enableTranslation
                }
                textToSpeech?.setSpeechRate(readingSpeed)
                applyVoice()
            }
        }
        return START_NOT_STICKY
    }

    private fun startReader(intent: Intent) {
        if (projection != null) {
            Log.w(TAG, "Ignoring duplicate start request while a capture session is active")
            publishStatus("Reader is already capturing", running = true, paused = isPaused)
            return
        }
        stopping = false
        imageBeingAnalyzed = false
        readingSpeed = intent.getFloatExtra(EXTRA_SPEED, 1f)
        voiceName = intent.getStringExtra(EXTRA_VOICE).orEmpty()
        sourceLanguage = ReaderLanguage.fromStorage(intent.getStringExtra(EXTRA_LANGUAGE))
        translationEnabled = intent.getBooleanExtra(EXTRA_TRANSLATION, false)
        ocrReady = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, createNotification(), foregroundServiceType())
            } else {
                startForeground(NOTIFICATION_ID, createNotification())
            }
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            } ?: throw IllegalArgumentException("Missing screen sharing permission data")
            val manager = getSystemService(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("Android did not provide screen capture")
            Log.i(TAG, "MediaProjection session created")
            publishStatus("Screen capture started · initializing OCR", running = true, paused = false)
            captureThread = HandlerThread("ExodusScreenOCR").apply { start() }
            captureHandler = Handler(captureThread!!.looper)
            captureHandler?.post {
                try {
                    Log.i(TAG, "Initializing OCR engine")
                    recognizer = ComicOcrEngine()
                    comicTranslator = if (translationEnabled) ComicTranslator() else null
                    ocrReady = true
                    Log.i(TAG, "OCR engine ready")
                    publishStatus("OCR ready · switch to your comic", running = true, paused = false)
                } catch (exception: Exception) {
                    Log.e(TAG, "Could not initialize on-device reading models", exception)
                    stopReader("OCR initialization failed: " + (exception.localizedMessage ?: exception.javaClass.simpleName))
                }
            }
            textToSpeech = TextToSpeech(applicationContext) { status ->
                if (projection == null || stopping) return@TextToSpeech
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    Log.i(TAG, "Text-to-speech engine ready")
                    textToSpeech?.setSpeechRate(readingSpeed)
                    defaultVoice = textToSpeech?.voice
                    textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String) {
                            Log.i(TAG, "Speech playback started")
                            if (projection != null && !isPaused && !stopping) {
                                publishStatus("Reading aloud", running = true, paused = false)
                            }
                        }

                        override fun onDone(utteranceId: String) {
                            speechQueue.completed(utteranceId)
                            Log.i(TAG, "Speech playback completed")
                            if (projection != null && !isPaused && !stopping && !speechQueue.hasPending) {
                                publishStatus("Listening for new text", running = true, paused = false)
                            }
                        }

                        @Suppress("OVERRIDE_DEPRECATION")
                        override fun onError(utteranceId: String) {
                            speechQueue.completed(utteranceId)
                            Log.e(TAG, "Text-to-speech failed during playback")
                            if (projection != null && !stopping) {
                                publishStatus("Text-to-speech failed during playback", running = true, paused = isPaused)
                            }
                        }

                        override fun onStop(utteranceId: String, interrupted: Boolean) {
                            speechQueue.completed(utteranceId)
                        }
                    })
                    applyVoice()
                    flushPendingLines()
                    Log.i(TAG, "Text-to-speech initialization completed")
                } else {
                    Log.e(TAG, "Text-to-speech engine failed to initialize (status=$status)")
                    stopReader("Text-to-speech engine failed to initialize")
                }
            }
            val displayWindowManager = getSystemService(WindowManager::class.java)
            if (Build.VERSION.SDK_INT >= 30) {
                val bounds = displayWindowManager.maximumWindowMetrics.bounds
                captureWidth = bounds.width()
                captureHeight = bounds.height()
            } else {
                @Suppress("DEPRECATION")
                val metrics = android.util.DisplayMetrics().also {
                    displayWindowManager.defaultDisplay.getRealMetrics(it)
                }
                captureWidth = metrics.widthPixels
                captureHeight = metrics.heightPixels
            }
            projection?.registerCallback(projectionCallback, captureHandler)
            captureStartedAt = System.currentTimeMillis()
            createCaptureSurface(captureWidth, captureHeight)
            virtualDisplay = projection?.createVirtualDisplay(
                "ExodusManhwaReader",
                captureWidth,
                captureHeight,
                resources.configuration.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                captureHandler,
            ) ?: throw IllegalStateException("Could not create the screen capture display")
            Log.i(TAG, "Virtual display created (${captureWidth}x${captureHeight})")
            publishStatus("Capturing screen · OCR is initializing", running = true, paused = false)
        } catch (exception: Exception) {
            Log.e(TAG, "Could not start screen reading", exception)
            stopReader("Could not start screen reading: ${exception.localizedMessage ?: exception.javaClass.simpleName}")
        }
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }

    private fun createCaptureSurface(width: Int, height: Int) {
        imageReader?.close()
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).also { reader ->
            reader.setOnImageAvailableListener(::onImageAvailable, captureHandler)
        }
    }

    private fun onImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Unable to acquire captured frame", exception)
            null
        } ?: return
        val now = System.currentTimeMillis()
        if (
            isPaused ||
            !ocrReady ||
            imageBeingAnalyzed ||
            speechQueue.hasPending ||
            translationInProgress ||
            (now - captureStartedAt < CAPTURE_START_GRACE_PERIOD_MS) ||
            (now - lastAnalysisAt < ANALYSIS_INTERVAL_MS)
        ) {
            image.close()
            return
        }
        imageBeingAnalyzed = true
        lastAnalysisAt = now
        val bitmap = try {
            imageToBitmap(image)
        } catch (exception: Exception) {
            Log.w(TAG, "Unable to convert captured frame", exception)
            image.close()
            imageBeingAnalyzed = false
            return
        }
        image.close()
        val fingerprint = frameFingerprint(bitmap)
        val elapsed = SystemClock.elapsedRealtime()
        if (fingerprint == lastFrameFingerprint ||
            (fingerprint == emptyFrameFingerprint && elapsed < emptyFrameRetryAfter)
        ) {
            bitmap.recycle()
            imageBeingAnalyzed = false
            return
        }
        try {
            val task = recognizer?.process(InputImage.fromBitmap(bitmap, 0), sourceLanguage)
                ?: throw IllegalStateException("OCR engine is not available")
            task.addOnSuccessListener { lines ->
                if (stopping || projection == null) return@addOnSuccessListener
                Log.i(TAG, "OCR completed: " + lines.size + " text regions")
                if (lines.isEmpty()) {
                    emptyFrameFingerprint = fingerprint
                    emptyFrameRetryAfter = SystemClock.elapsedRealtime() + EMPTY_FRAME_RETRY_MS
                    publishStatus("No readable text detected · keep the comic text visible", running = true, paused = isPaused)
                } else {
                    lastFrameFingerprint = fingerprint
                    emptyFrameFingerprint = null
                    publishStatus("Recognized " + lines.size + " text regions · preparing speech", running = true, paused = isPaused)
                }
                if (!isPaused) speakNewText(lines)
            }.addOnFailureListener { error ->
                emptyFrameFingerprint = fingerprint
                emptyFrameRetryAfter = SystemClock.elapsedRealtime() + EMPTY_FRAME_RETRY_MS
                Log.e(TAG, "Screen OCR failed", error)
                if (!stopping && projection != null) {
                    publishStatus("OCR model unavailable or failed: " + (error.localizedMessage ?: "check the network and retry"), running = true, paused = isPaused)
                }
            }.addOnCompleteListener {
                bitmap.recycle()
                imageBeingAnalyzed = false
            }
        } catch (exception: Exception) {
            bitmap.recycle()
            imageBeingAnalyzed = false
            Log.e(TAG, "Could not submit captured frame to OCR", exception)
            if (!stopping && projection != null) {
                publishStatus("Could not process the captured screen: " + (exception.localizedMessage ?: exception.javaClass.simpleName), running = true, paused = isPaused)
            }
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes.first()
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val paddedWidth = rowStride / pixelStride
        val padded = createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        return if (paddedWidth == image.width) {
            padded
        } else {
            Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }
        }
    }

    private fun speakNewText(recognized: List<RecognizedLine>) {
        val ordered = ReaderText.order(recognized, rightToLeft = sourceLanguage == ReaderLanguage.JAPANESE)
        val now = SystemClock.elapsedRealtime()
        val lines = ordered.map { it.text.trim() }
            .filter { it.length >= 2 && recognizedKeys.shouldSpeak(it, now) }
        if (lines.isEmpty()) {
            Log.i(TAG, "OCR found no new lines after duplicate suppression")
            return
        }
        Log.i(TAG, "Accepted " + lines.size + " new lines after duplicate suppression")
        if (translationEnabled && comicTranslator != null && sourceLanguage != ReaderLanguage.ENGLISH) {
            translationInProgress = true
            comicTranslator?.translatePage(lines.joinToString(". "), sourceLanguage) { result ->
                translationInProgress = false
                if (isPaused || projection == null) return@translatePage
                result.onSuccess { translated -> queueRecognizedText(listOf(translated)) }
                    .onFailure { error ->
                        publishStatus("Translation unavailable; reading recognized source text. ${error.localizedMessage ?: "Model download or translation failed"}", running = true, paused = false)
                        queueRecognizedText(lines)
                    }
            }
        } else {
            queueRecognizedText(lines)
        }
    }

    private fun queueRecognizedText(lines: List<String>) {
        if (projection == null || stopping) return
        publishStatus(
            "Preparing speech for " + lines.size + " recognized lines",
            running = true,
            paused = isPaused,
            recognizedText = lines.joinToString("\n"),
        )
        synchronized(lastRecognizedLines) {
            lastRecognizedLines.clear()
            lastRecognizedLines.addAll(lines)
        }
        lines.forEach { text ->
            val key = normalize(text)
            if (key.isBlank() || isPaused) return@forEach
            if (!ttsReady) {
                pendingLines.add(text)
                return@forEach
            }
            if (spokenKeys.shouldSpeak(text, SystemClock.elapsedRealtime())) {
                queueSpeech(text, TextToSpeech.QUEUE_ADD, "line-${key.hashCode()}")
            }
        }
    }

    private fun flushPendingLines() {
        if (!ttsReady || isPaused) return
        pendingLines.toList().also { pendingLines.clear() }.forEach { text ->
            val key = normalize(text)
            if (spokenKeys.shouldSpeak(text, SystemClock.elapsedRealtime())) {
                queueSpeech(text, TextToSpeech.QUEUE_ADD, "line-${key.hashCode()}")
            }
        }
    }

    private fun replayLastText() {
        if (!ttsReady) {
            publishStatus("Text-to-speech is not ready yet", running = true, paused = isPaused)
            return
        }
        val lines = synchronized(lastRecognizedLines) { lastRecognizedLines.toList() }
        if (lines.isEmpty()) {
            publishStatus("No recognized text to replay yet", running = true, paused = isPaused)
            return
        }
        isPaused = false
        textToSpeech?.stop()
        speechQueue.clear()
        var allLinesQueued = true
        lines.forEachIndexed { index, text ->
            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (!queueSpeech(text, queueMode, "replay-${index}-${normalize(text).hashCode()}")) {
                allLinesQueued = false
                return@forEachIndexed
            }
        }
        if (allLinesQueued) {
            publishStatus("Replaying last recognized text", running = true, paused = false)
        }
    }

    private fun queueSpeech(text: String, queueMode: Int, utteranceId: String): Boolean {
        val engine = textToSpeech ?: return false
        if (queueMode == TextToSpeech.QUEUE_FLUSH) speechQueue.clear()
        speechQueue.queued(utteranceId)
        val result = engine.speak(text, queueMode, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            speechQueue.completed(utteranceId)
            spokenKeys.forget(text)
            Log.e(TAG, "Text-to-speech rejected an utterance (code=$result)")
            publishStatus("Text-to-speech could not start playback", running = true, paused = isPaused)
            return false
        }
        return true
    }

    private fun frameFingerprint(bitmap: Bitmap): Long {
        var hash = 1L
        val samples = 24
        for (row in 0 until samples) for (column in 0 until samples) {
            val color = bitmap.getPixel(column * bitmap.width / samples, row * bitmap.height / samples)
            val luminance = ((android.graphics.Color.red(color) * 3 +
                android.graphics.Color.green(color) * 6 + android.graphics.Color.blue(color)) / 10) / 32
            hash = hash * 31 + luminance
        }
        return hash
    }

    private fun normalize(text: String): String = ReaderText.normalize(text)

    private fun applyVoice() {
        val selectedVoice = if (voiceName.isBlank()) {
            defaultVoice
        } else {
            textToSpeech?.voices?.firstOrNull { it.name == voiceName } ?: defaultVoice
        }
        if (selectedVoice != null) textToSpeech?.voice = selectedVoice
    }

    private fun createNotification(): Notification {
        ensureNotificationChannel()
        val activityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Exodus Manhwa Reader")
                .setContentText("Reading screen text aloud")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(activityIntent)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Exodus Manhwa Reader")
                .setContentText("Reading screen text aloud")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(activityIntent)
                .setOngoing(true)
                .build()
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Screen reader", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun publishStatus(
        message: String,
        running: Boolean,
        paused: Boolean,
        recognizedText: String? = null,
    ) {
        Log.i(TAG, "Status: $message")
        val statusIntent = Intent(ACTION_STATUS)
            .setPackage(packageName)
            .putExtra(EXTRA_STATUS, message)
            .putExtra(EXTRA_RUNNING, running)
            .putExtra(EXTRA_PAUSED, paused)
        if (recognizedText != null) statusIntent.putExtra(EXTRA_RECOGNIZED_TEXT, recognizedText)
        sendBroadcast(statusIntent)
    }

    private fun stopReader(message: String) {
        if (stopping) return
        stopping = true
        Log.i(TAG, "Stopping reader and releasing capture resources")
        publishStatus(message, running = false, paused = false, recognizedText = "")
        try {
            virtualDisplay?.release()
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
            projection?.unregisterCallback(projectionCallback)
            projection?.stop()
        } catch (exception: Exception) {
            Log.w(TAG, "Error while releasing screen capture", exception)
        }
        virtualDisplay = null
        imageReader = null
        projection = null
        recognizer?.close()
        recognizer = null
        comicTranslator?.close()
        comicTranslator = null
        translationInProgress = false
        ocrReady = false
        pendingLines.clear()
        spokenKeys.clear()
        recognizedKeys.clear()
        lastFrameFingerprint = null
        emptyFrameFingerprint = null
        emptyFrameRetryAfter = 0L
        ttsReady = false
        speechQueue.clear()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (projection != null) stopReader("Stopped")
        super.onDestroy()
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopReader("Screen sharing ended")
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0 || width == captureWidth && height == captureHeight) return
            captureWidth = width
            captureHeight = height
            createCaptureSurface(width, height)
            virtualDisplay?.resize(width, height, resources.configuration.densityDpi)
            virtualDisplay?.setSurface(imageReader?.surface)
        }
    }

    companion object {
        const val PREFERENCES = "reader_settings"
        const val PREF_SPEED = "reading_speed"
        const val PREF_VOICE = "voice_name"
        const val PREF_LANGUAGE = "source_language"
        const val PREF_TRANSLATION = "translation_enabled"

        const val ACTION_START = "com.example.exodaus.action.START"
        const val ACTION_PAUSE = "com.example.exodaus.action.PAUSE"
        const val ACTION_RESUME = "com.example.exodaus.action.RESUME"
        const val ACTION_STOP = "com.example.exodaus.action.STOP"
        const val ACTION_SETTINGS = "com.example.exodaus.action.SETTINGS"
        const val ACTION_REPLAY = "com.example.exodaus.action.REPLAY"
        const val ACTION_STATUS = "com.example.exodaus.action.STATUS"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_SPEED = "speed"
        const val EXTRA_VOICE = "voice"
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_TRANSLATION = "translation_enabled"
        const val EXTRA_STATUS = "status"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_PAUSED = "paused"
        const val EXTRA_RECOGNIZED_TEXT = "recognized_text"

        private const val TAG = "ExodusReader"
        private const val CHANNEL_ID = "screen_reader"
        private const val NOTIFICATION_ID = 71
        private const val ANALYSIS_INTERVAL_MS = 1_250L
        private const val CAPTURE_START_GRACE_PERIOD_MS = 4_000L
        private const val EMPTY_FRAME_RETRY_MS = 15_000L
    }
}
