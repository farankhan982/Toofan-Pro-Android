package com.farankhan.toofan

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class OrbState {
    IDLE, LISTENING, THINKING, SPEAKING
}

enum class MessageRole {
    USER, AI, ACTION
}

data class ChatMessage(
    val role: MessageRole,
    val text: String,
    val timestamp: String = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
)

object ToofanBus {
    interface Listener {
        fun onOrbStateChanged(state: OrbState, label: String) {}
        fun onAudioLevel(rmsdB: Float) {}
        fun onChatMessage(message: ChatMessage) {}
        fun onVoiceMetaChanged(gender: String, engineName: String) {}
        fun onHandsFreeChanged(enabled: Boolean) {}
        fun onRequestCameraVision(prompt: String) {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val recentMessages = CopyOnWriteArrayList<ChatMessage>()

    @Volatile
    var currentState: OrbState = OrbState.IDLE
        private set

    @Volatile
    var currentLabel: String = "HANDS-FREE READY"
        private set

    fun register(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun unregister(listener: Listener) {
        listeners.remove(listener)
    }

    fun getHistorySnapshot(): List<ChatMessage> = recentMessages.toList()

    fun clearChatHistory() {
        recentMessages.clear()
    }

    fun postState(state: OrbState, label: String) {
        currentState = state
        currentLabel = label
        mainHandler.post { listeners.forEach { it.onOrbStateChanged(state, label) } }
    }

    fun postAudioLevel(rmsdB: Float) {
        mainHandler.post { listeners.forEach { it.onAudioLevel(rmsdB) } }
    }

    fun postMessage(role: MessageRole, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val msg = ChatMessage(role, clean)
        recentMessages.add(msg)
        while (recentMessages.size > 60) recentMessages.removeAt(0)
        mainHandler.post { listeners.forEach { it.onChatMessage(msg) } }
    }

    fun postVoiceMeta(gender: String, engineName: String) {
        mainHandler.post { listeners.forEach { it.onVoiceMetaChanged(gender, engineName) } }
    }

    fun postHandsFree(enabled: Boolean) {
        mainHandler.post { listeners.forEach { it.onHandsFreeChanged(enabled) } }
    }

    fun postCameraVisionRequest(prompt: String) {
        mainHandler.post { listeners.forEach { it.onRequestCameraVision(prompt) } }
    }
}
