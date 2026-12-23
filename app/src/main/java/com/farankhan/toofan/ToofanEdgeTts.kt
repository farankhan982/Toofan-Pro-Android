package com.farankhan.toofan

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native Kotlin implementation of Microsoft Edge Neural TTS
 * using the exact same voices as the Windows desktop Toofan:
 *  - Male:   hi-IN-MadhurNeural
 *  - Female: hi-IN-SwaraNeural
 * Zero API key required; includes authentic Sec-MS-GEC SHA-256 token & instant fallback signaling.
 */
class ToofanEdgeTts(private val context: Context) {

    companion object {
        const val VOICE_MALE = "hi-IN-MadhurNeural"
        const val VOICE_FEMALE = "hi-IN-SwaraNeural"
        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "130.0.2849.68"
        private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
        private const val WIN_EPOCH = 11644473600L
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var activeSocket: WebSocket? = null

    private val cancelled = AtomicBoolean(false)

    fun stop() {
        cancelled.set(true)
        try { activeSocket?.cancel() } catch (_: Exception) {}
        activeSocket = null
        try {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    fun speakChunkBlocking(text: String, gender: String): Boolean {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return true
        cancelled.set(false)

        val audioBytes = synthesizeMp3(cleanText, gender) ?: return false
        if (cancelled.get() || audioBytes.size < 128) return false

        return playMp3Blocking(audioBytes)
    }

    private fun synthesizeMp3(text: String, gender: String): ByteArray? {
        val voice = if (gender.equals("female", true)) VOICE_FEMALE else VOICE_MALE
        val secMsGec = generateSecMsGec()
        val connId = UUID.randomUUID().toString().replace("-", "")
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$connId"

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0"
            )
            .build()

        val output = ByteArrayOutputStream()
        val latch = CountDownLatch(1)
        val success = AtomicBoolean(false)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (cancelled.get()) {
                    webSocket.close(1000, "cancelled")
                    latch.countDown()
                    return
                }
                val ts = rfc1123Timestamp()
                val configJson = "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}"
                val configMsg = "X-Timestamp:$ts\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n$configJson"
                webSocket.send(configMsg)

                val reqId = UUID.randomUUID().toString().replace("-", "")
                val escaped = escapeXml(text)
                val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='hi-IN'>" +
                    "<voice name='$voice'><prosody pitch='+0Hz' rate='+2%' volume='+0%'>$escaped</prosody></voice></speak>"
                val ssmlMsg = "X-RequestId:$reqId\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${ts}Z\r\nPath:ssml\r\n\r\n$ssml"
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (cancelled.get()) {
                    webSocket.close(1000, "cancelled")
                    latch.countDown()
                    return
                }
                val arr = bytes.toByteArray()
                if (arr.size > 2) {
                    val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                    val audioStart = headerLen + 2
                    if (audioStart < arr.size) {
                        output.write(arr, audioStart, arr.size - audioStart)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, textMsg: String) {
                if (textMsg.contains("Path:turn.end")) {
                    success.set(true)
                    webSocket.close(1000, "done")
                    latch.countDown()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                latch.countDown()
            }
        }

        activeSocket = client.newWebSocket(request, listener)
        val completed = latch.await(8, TimeUnit.SECONDS)
        if (!completed) {
            try { activeSocket?.cancel() } catch (_: Exception) {}
        }
        activeSocket = null

        return if (success.get() && !cancelled.get() && output.size() > 128) {
            output.toByteArray()
        } else {
            null
        }
    }

    private fun playMp3Blocking(mp3Data: ByteArray): Boolean {
        val tempFile = File(context.cacheDir, "toofan_edge_${System.currentTimeMillis()}.mp3")
        return try {
            FileOutputStream(tempFile).use { it.write(mp3Data) }
            val playLatch = CountDownLatch(1)
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tempFile.absolutePath)
                setOnCompletionListener { playLatch.countDown() }
                setOnErrorListener { _, _, _ ->
                    playLatch.countDown()
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            playLatch.await(30, TimeUnit.SECONDS)
            try { mp.release() } catch (_: Exception) {}
            mediaPlayer = null
            true
        } catch (_: Exception) {
            false
        } finally {
            try { tempFile.delete() } catch (_: Exception) {}
        }
    }

    private fun generateSecMsGec(): String {
        val unixSec = System.currentTimeMillis() / 1000L
        var ticks = unixSec + WIN_EPOCH
        ticks -= (ticks % 300L)
        ticks *= 10_000_000L
        val raw = "${ticks}$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }
    }

    private fun rfc1123Timestamp(): String {
        val sdf = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}
