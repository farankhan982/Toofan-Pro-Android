package com.farankhan.toofan

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object ToofanVision {

    fun analyzeBitmap(prefs: ToofanPrefs, bitmap: Bitmap, userPrompt: String): String {
        val apiKey = prefs.geminiApiKey
        if (apiKey.isEmpty()) {
            return "Camera Vision ke liye Settings me apni Gemini API key daal do, phir main kuch bhi dekh kar explain aur solve kar sakunga."
        }

        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

        val langInstruction = when (prefs.replyLanguage) {
            "english" -> "Explain clearly in natural spoken English."
            "hindi" -> "Explain clearly in polite Hindi."
            else -> "Explain clearly in warm, natural Hinglish (Hindi written in English script)."
        }

        val finalPrompt = buildString {
            append("You are Toofan, ${prefs.userName}'s smart AI voice assistant with camera vision. ")
            append(langInstruction)
            append(" Do not use markdown symbols like ** or ##. ")
            if (userPrompt.isNotBlank()) {
                append("User asked: $userPrompt. ")
            } else {
                append("Describe what you see concisely. If it is a study question, math problem, code, or text, read and solve/explain it clearly step by step.")
            }
        }

        val models = listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemini-2.0-flash")
        for (model in models) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 20000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }

                val parts = JSONArray().apply {
                    put(JSONObject().put("text", finalPrompt))
                    put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject().apply {
                                put("mime_type", "image/jpeg")
                                put("data", b64)
                            }
                        )
                    )
                }

                val body = JSONObject().put(
                    "contents",
                    JSONArray().put(JSONObject().put("parts", parts))
                )

                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                if (conn.responseCode in 200..299) {
                    val resp = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    val text = JSONObject(resp)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.replace("**", "")
                        ?.replace("##", "")
                        ?.trim()
                    if (!text.isNullOrEmpty()) return text
                }
            } catch (_: Exception) {}
        }
        return "Photo analyze karne me network dikkat aayi, ek baar internet aur Gemini API key check kar lena."
    }
}
