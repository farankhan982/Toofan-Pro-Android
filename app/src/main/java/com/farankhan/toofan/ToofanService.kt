package com.farankhan.toofan

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ToofanService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START_LISTEN = "com.farankhan.toofan.START_LISTEN"
        const val ACTION_STOP_SPEAKING = "com.farankhan.toofan.STOP_SPEAKING"
        const val ACTION_PROCESS_TEXT = "com.farankhan.toofan.PROCESS_TEXT"
        const val ACTION_SPEAK_TEXT = "com.farankhan.toofan.SPEAK_TEXT"
        const val ACTION_REFRESH_VOICE = "com.farankhan.toofan.REFRESH_VOICE"
        const val ACTION_TOGGLE_HANDS_FREE = "com.farankhan.toofan.TOGGLE_HANDS_FREE"
        const val ACTION_PAUSE_MIC = "com.farankhan.toofan.PAUSE_MIC"
        const val ACTION_RESUME_MIC = "com.farankhan.toofan.RESUME_MIC"
        const val EXTRA_TEXT = "extra_text"
        private const val CHANNEL_ID = "toofan_ultra_channel"
        private const val NOTIF_ID = 3030
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val brainExecutor = Executors.newSingleThreadExecutor()
    private val speechExecutor = Executors.newSingleThreadExecutor()

    private lateinit var prefs: ToofanPrefs
    private lateinit var edgeTts: ToofanEdgeTts
    private var androidTts: TextToSpeech? = null
    private var androidTtsReady = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val isListening = AtomicBoolean(false)
    private val isSpeaking = AtomicBoolean(false)
    private val isThinking = AtomicBoolean(false)
    private val stopSpeechFlag = AtomicBoolean(false)
    private val consecutiveErrors = AtomicInteger(0)
    private var hasGreeted = false

    private val listenWatchdog = Runnable {
        if (isListening.get()) {
            stopListeningInternal()
            scheduleNextListen(500L)
        }
    }

    private val autoRestartRunnable = Runnable {
        if (prefs.handsFreeEnabled && !isSpeaking.get() && !isThinking.get() && !isListening.get()) {
            startListeningInternal()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = ToofanPrefs(this)
        edgeTts = ToofanEdgeTts(this)
        androidTts = TextToSpeech(this, this)

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())
        initSpeechRecognizer()
        updateWakeLock()
        broadcastVoiceMeta()
        ToofanBus.postHandsFree(prefs.handsFreeEnabled)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_LISTEN -> {
                stopSpeakingNow()
                if (!isListening.get()) {
                    startListeningInternal()
                } else {
                    stopListeningInternal()
                    ToofanBus.postState(OrbState.IDLE, if (prefs.handsFreeEnabled) "TAP TO SPEAK" else "MIC PAUSED")
                }
            }
            ACTION_STOP_SPEAKING -> {
                stopSpeakingNow()
                stopListeningInternal()
                if (prefs.handsFreeEnabled) {
                    scheduleNextListen(650L)
                } else {
                    ToofanBus.postState(OrbState.IDLE, "MIC PAUSED")
                }
            }
            ACTION_PAUSE_MIC -> {
                prefs.handsFreeEnabled = false
                mainHandler.removeCallbacks(autoRestartRunnable)
                stopListeningInternal()
                updateWakeLock()
                refreshNotification()
                ToofanBus.postHandsFree(false)
                ToofanBus.postState(OrbState.IDLE, "MIC PAUSED · TAP TO RESUME")
            }
            ACTION_RESUME_MIC -> {
                prefs.handsFreeEnabled = true
                updateWakeLock()
                refreshNotification()
                ToofanBus.postHandsFree(true)
                scheduleNextListen(300L)
            }
            ACTION_TOGGLE_HANDS_FREE -> {
                val next = !prefs.handsFreeEnabled
                prefs.handsFreeEnabled = next
                updateWakeLock()
                refreshNotification()
                ToofanBus.postHandsFree(next)
                if (next) {
                    scheduleNextListen(300L)
                } else {
                    mainHandler.removeCallbacks(autoRestartRunnable)
                    stopListeningInternal()
                    ToofanBus.postState(OrbState.IDLE, "MIC PAUSED")
                }
            }
            ACTION_PROCESS_TEXT -> {
                val txt = intent.getStringExtra(EXTRA_TEXT)?.trim() ?: ""
                if (txt.isNotEmpty()) {
                    stopSpeakingNow()
                    stopListeningInternal()
                    handleUserQuery(txt)
                }
            }
            ACTION_SPEAK_TEXT -> {
                val txt = intent.getStringExtra(EXTRA_TEXT)?.trim() ?: ""
                if (txt.isNotEmpty()) {
                    stopSpeakingNow()
                    stopListeningInternal()
                    ToofanBus.postMessage(MessageRole.AI, txt)
                    if (prefs.voiceReplyEnabled) {
                        speakLongText(txt)
                    } else {
                        scheduleNextListen(450L)
                    }
                }
            }
            ACTION_REFRESH_VOICE -> {
                configureAndroidTtsVoice()
                broadcastVoiceMeta()
                updateWakeLock()
                refreshNotification()
                ToofanBus.postHandsFree(prefs.handsFreeEnabled)
                if (prefs.handsFreeEnabled && !isSpeaking.get() && !isThinking.get() && !isListening.get()) {
                    scheduleNextListen(400L)
                }
            }
            else -> {
                if (!hasGreeted) {
                    hasGreeted = true
                    val greeting = ToofanCustomConfig.startupGreeting(prefs.userName)
                    ToofanBus.postMessage(MessageRole.AI, greeting)
                    if (prefs.voiceReplyEnabled) {
                        speakLongText(greeting)
                    } else {
                        scheduleNextListen(500L)
                    }
                } else if (prefs.handsFreeEnabled && !isSpeaking.get() && !isThinking.get() && !isListening.get()) {
                    scheduleNextListen(400L)
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep background voice engine alive when user swipes/minimizes the app
        if (prefs.handsFreeEnabled) {
            scheduleNextListen(800L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            androidTtsReady = true
            configureAndroidTtsVoice()
        }
    }

    private fun configureAndroidTtsVoice() {
        val tts = androidTts ?: return
        if (!androidTtsReady) return
        tts.language = Locale("hi", "IN")
        val wantFemale = prefs.voiceGender.equals("female", true)
        try {
            val voices = tts.voices?.filter { it.locale.language == "hi" || it.locale.country == "IN" } ?: emptyList()
            val networkPreferred = voices.sortedByDescending { it.name.contains("network", true) }
            val picked = networkPreferred.firstOrNull { v ->
                val n = v.name.lowercase(Locale.ROOT)
                if (wantFemale) n.contains("hia") || n.contains("hic") || n.contains("female")
                else n.contains("hid") || n.contains("hie") || n.contains("male")
            } ?: networkPreferred.firstOrNull()
            if (picked != null) tts.voice = picked
        } catch (_: Exception) {}
        tts.setSpeechRate(0.95f)
        tts.setPitch(if (wantFemale) 1.03f else 0.96f)
    }

    private fun broadcastVoiceMeta() {
        val engine = if (prefs.useEdgeNeuralVoice) "Edge Neural HD" else "System TTS"
        ToofanBus.postVoiceMeta(prefs.voiceGender, engine)
    }

    private fun updateWakeLock() {
        try {
            if (prefs.handsFreeEnabled) {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ToofanUltra::BgMicLock")
                }
                if (wakeLock?.isHeld == false) {
                    wakeLock?.acquire(60 * 60 * 1000L) // 1 hour renewable
                }
            } else {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            }
        } catch (_: Exception) {}
    }

    private fun initSpeechRecognizer() {
        mainHandler.post {
            try {
                speechRecognizer?.destroy()
                speechRecognizer = null
                if (!SpeechRecognizer.isRecognitionAvailable(this)) return@post
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            consecutiveErrors.set(0)
                            ToofanBus.postState(OrbState.LISTENING, "HANDS-FREE LISTENING...")
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {
                            ToofanBus.postAudioLevel(rmsdB)
                        }
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            isListening.set(false)
                            mainHandler.removeCallbacks(listenWatchdog)
                        }
                        override fun onError(error: Int) {
                            isListening.set(false)
                            mainHandler.removeCallbacks(listenWatchdog)
                            val errs = consecutiveErrors.incrementAndGet()
                            if (errs >= 3) {
                                consecutiveErrors.set(0)
                                initSpeechRecognizer()
                            }
                            if (prefs.handsFreeEnabled && !isSpeaking.get() && !isThinking.get()) {
                                val delay = when {
                                    error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 450L
                                    errs >= 2 -> 1600L
                                    else -> 850L
                                }
                                scheduleNextListen(delay)
                            } else {
                                ToofanBus.postState(OrbState.IDLE, "MIC PAUSED")
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            isListening.set(false)
                            mainHandler.removeCallbacks(listenWatchdog)
                            consecutiveErrors.set(0)
                            val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                            if (!heard.isNullOrEmpty()) {
                                handleUserQuery(heard)
                            } else if (prefs.handsFreeEnabled) {
                                scheduleNextListen(450L)
                            } else {
                                ToofanBus.postState(OrbState.IDLE, "TAP ORB TO SPEAK")
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            } catch (_: Exception) {}
        }
    }

    private fun scheduleNextListen(delayMs: Long) {
        mainHandler.removeCallbacks(autoRestartRunnable)
        if (prefs.handsFreeEnabled && !isSpeaking.get() && !isThinking.get()) {
            mainHandler.postDelayed(autoRestartRunnable, delayMs)
        }
    }

    private fun startListeningInternal() {
        mainHandler.post {
            if (isListening.get() || isSpeaking.get() || isThinking.get()) return@post
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ToofanBus.postState(OrbState.IDLE, "ALLOW MIC PERMISSION")
                return@post
            }
            if (speechRecognizer == null) initSpeechRecognizer()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
            try {
                isListening.set(true)
                ToofanBus.postState(OrbState.LISTENING, "HANDS-FREE LISTENING...")
                speechRecognizer?.startListening(intent)
                mainHandler.removeCallbacks(listenWatchdog)
                mainHandler.postDelayed(listenWatchdog, 16_000L)
            } catch (_: Exception) {
                isListening.set(false)
                initSpeechRecognizer()
                scheduleNextListen(1200L)
            }
        }
    }

    private fun stopListeningInternal() {
        mainHandler.post {
            isListening.set(false)
            mainHandler.removeCallbacks(listenWatchdog)
            try { speechRecognizer?.cancel() } catch (_: Exception) {}
        }
    }

    private fun handleUserQuery(query: String) {
        mainHandler.removeCallbacks(autoRestartRunnable)
        isThinking.set(true)
        ToofanBus.postMessage(MessageRole.USER, query)
        ToofanBus.postState(OrbState.THINKING, "THINKING...")

        brainExecutor.execute {
            val result = try {
                ToofanBrain.processCommand(applicationContext, query)
            } catch (e: Exception) {
                BrainResult("Kuch technical error aa gaya: ${e.message}")
            }

            isThinking.set(false)

            if (result.voiceChanged) {
                configureAndroidTtsVoice()
                broadcastVoiceMeta()
            }
            if (result.pauseMic) {
                prefs.handsFreeEnabled = false
                updateWakeLock()
                refreshNotification()
                ToofanBus.postHandsFree(false)
            }
            result.actionBadge?.let { ToofanBus.postMessage(MessageRole.ACTION, it) }
            ToofanBus.postMessage(MessageRole.AI, result.spokenText)

            if (result.triggerVisionPrompt != null) {
                ToofanBus.postCameraVisionRequest(result.triggerVisionPrompt)
            }

            if (prefs.voiceReplyEnabled) {
                speakLongText(result.spokenText)
            } else {
                if (prefs.handsFreeEnabled) scheduleNextListen(400L)
                else ToofanBus.postState(OrbState.IDLE, "MIC PAUSED")
            }
        }
    }

    private fun speakLongText(fullText: String) {
        val chunks = splitIntoNaturalChunks(fullText)
        if (chunks.isEmpty()) {
            if (prefs.handsFreeEnabled) scheduleNextListen(350L)
            else ToofanBus.postState(OrbState.IDLE, "MIC PAUSED")
            return
        }

        stopSpeechFlag.set(false)
        mainHandler.removeCallbacks(autoRestartRunnable)
        stopListeningInternal()

        speechExecutor.execute {
            isSpeaking.set(true)
            val gender = prefs.voiceGender
            val voiceLabel = if (gender == "female") "SPEAKING · SWARA HD" else "SPEAKING · MADHUR HD"
            ToofanBus.postState(OrbState.SPEAKING, voiceLabel)

            for (chunk in chunks) {
                if (stopSpeechFlag.get()) break
                var spokenByEdge = false
                if (prefs.useEdgeNeuralVoice) {
                    spokenByEdge = edgeTts.speakChunkBlocking(chunk, gender)
                }
                if (!spokenByEdge && !stopSpeechFlag.get()) {
                    speakAndroidTtsBlocking(chunk)
                }
            }

            isSpeaking.set(false)
            if (prefs.handsFreeEnabled && !stopSpeechFlag.get()) {
                scheduleNextListen(380L)
            } else if (!isListening.get()) {
                ToofanBus.postState(OrbState.IDLE, if (prefs.handsFreeEnabled) "TAP ORB TO SPEAK" else "MIC PAUSED")
            }
        }
    }

    private fun speakAndroidTtsBlocking(chunk: String) {
        val tts = androidTts ?: return
        if (!androidTtsReady) return
        val latch = CountDownLatch(1)
        val uttId = "toofan_${System.currentTimeMillis()}"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { latch.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { latch.countDown() }
        })
        tts.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, uttId)
        latch.await(20, TimeUnit.SECONDS)
    }

    private fun stopSpeakingNow() {
        stopSpeechFlag.set(true)
        edgeTts.stop()
        try { androidTts?.stop() } catch (_: Exception) {}
        isSpeaking.set(false)
    }

    private fun splitIntoNaturalChunks(text: String): List<String> {
        val cleaned = text.replace(Regex("[*_`#~]"), "").replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        val sentences = cleaned.split(Regex("(?<=[.!?।])\\s+"))
        val chunks = ArrayList<String>()
        val buf = StringBuilder()
        for (s in sentences) {
            if (buf.length + s.length > 260 && buf.isNotEmpty()) {
                chunks.add(buf.toString().trim())
                buf.clear()
            }
            if (buf.isNotEmpty()) buf.append(" ")
            buf.append(s)
        }
        if (buf.isNotEmpty()) chunks.add(buf.toString().trim())
        return chunks
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Toofan Ultra Always-On Voice", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun refreshNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {}
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleAction = if (prefs.handsFreeEnabled) ACTION_PAUSE_MIC else ACTION_RESUME_MIC
        val toggleLabel = if (prefs.handsFreeEnabled) "Pause Mic" else "Resume Mic"
        val togglePi = PendingIntent.getService(
            this, 1, Intent(this, ToofanService::class.java).apply { action = toggleAction },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, ToofanService::class.java).apply { action = ACTION_STOP_SPEAKING },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val statusText = if (prefs.handsFreeEnabled) "Hands-Free Always Listening · Active in Background" else "Mic Paused · Tap Resume"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Toofan AI Ultra")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_toofan)
            .setContentIntent(openIntent)
            .addAction(0, toggleLabel, togglePi)
            .addAction(0, "Stop Voice", stopPi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopSpeakingNow()
        stopListeningInternal()
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        try { androidTts?.shutdown() } catch (_: Exception) {}
        brainExecutor.shutdownNow()
        speechExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
