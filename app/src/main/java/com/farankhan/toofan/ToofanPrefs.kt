package com.farankhan.toofan

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object ToofanCustomConfig {
    fun startupGreeting(userName: String): String {
        val clean = userName.trim()
        return if (clean.isNotEmpty()) {
            "Hello $clean, batao aaj hum kya karenge?"
        } else {
            "Hello dost, batao aaj hum kya karenge?"
        }
    }
}

class ToofanPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("toofan_ultra_prefs_v3", Context.MODE_PRIVATE)

    var userName: String
        get() = prefs.getString("user_name", "Faran") ?: "Faran"
        set(value) = prefs.edit().putString("user_name", value.trim().ifEmpty { "Faran" }).apply()

    var defaultCity: String
        get() = prefs.getString("default_city", "Ambala") ?: "Ambala"
        set(value) = prefs.edit().putString("default_city", value.trim().ifEmpty { "Ambala" }).apply()

    var replyLanguage: String
        get() = prefs.getString("reply_language", "hinglish") ?: "hinglish"
        set(value) = prefs.edit().putString("reply_language", value).apply()

    var voiceGender: String
        get() = prefs.getString("voice_gender", "male") ?: "male"
        set(value) = prefs.edit().putString("voice_gender", if (value.equals("female", true)) "female" else "male").apply()

    var useEdgeNeuralVoice: Boolean
        get() = prefs.getBoolean("use_edge_neural_voice", true)
        set(value) = prefs.edit().putBoolean("use_edge_neural_voice", value).apply()

    var voiceReplyEnabled: Boolean
        get() = prefs.getBoolean("voice_reply_enabled", true)
        set(value) = prefs.edit().putBoolean("voice_reply_enabled", value).apply()

    // Always-on Hands-Free Continuous Background Listening (default ON)
    var handsFreeEnabled: Boolean
        get() = prefs.getBoolean("hands_free_enabled", true)
        set(value) = prefs.edit().putBoolean("hands_free_enabled", value).apply()

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "")?.trim() ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var groqApiKey: String
        get() = prefs.getString("groq_api_key", "")?.trim() ?: ""
        set(value) = prefs.edit().putString("groq_api_key", value.trim()).apply()

    fun getContacts(): Map<String, String> {
        val raw = prefs.getString("backup_contacts_json", "{}") ?: "{}"
        val map = LinkedHashMap<String, String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
        } catch (_: Exception) {}
        return map
    }

    fun saveContact(name: String, number: String) {
        val cleanName = name.trim()
        val cleanNum = number.trim()
        if (cleanName.isEmpty() || cleanNum.isEmpty()) return
        val map = getContacts().toMutableMap()
        map[cleanName] = cleanNum
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        prefs.edit().putString("backup_contacts_json", obj.toString()).apply()
    }

    // Custom Voice Shortcuts (e.g. "office" -> "brightness 60 percent")
    fun getShortcuts(): Map<String, String> {
        val raw = prefs.getString("custom_shortcuts_json", "{}") ?: "{}"
        val map = LinkedHashMap<String, String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
        } catch (_: Exception) {}
        return map
    }

    fun saveShortcut(trigger: String, actionCommand: String) {
        val t = trigger.trim().lowercase()
        val a = actionCommand.trim()
        if (t.isEmpty() || a.isEmpty()) return
        val map = getShortcuts().toMutableMap()
        map[t] = a
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        prefs.edit().putString("custom_shortcuts_json", obj.toString()).apply()
    }

    fun getNotes(): List<String> {
        val raw = prefs.getString("quick_notes_json", "[]") ?: "[]"
        val list = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty()) list.add(item)
            }
        } catch (_: Exception) {}
        return list
    }

    fun addNote(note: String) {
        val clean = note.trim()
        if (clean.isEmpty()) return
        val list = getNotes().toMutableList()
        list.add(0, clean)
        val arr = JSONArray()
        list.take(50).forEach { arr.put(it) }
        prefs.edit().putString("quick_notes_json", arr.toString()).apply()
    }

    fun getMemories(): List<String> {
        val raw = prefs.getString("personal_memories_json", "[]") ?: "[]"
        val list = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty()) list.add(item)
            }
        } catch (_: Exception) {}
        return list
    }

    fun addMemory(fact: String) {
        val clean = fact.trim()
        if (clean.isEmpty()) return
        val list = getMemories().toMutableList()
        if (list.none { it.equals(clean, ignoreCase = true) }) list.add(0, clean)
        val arr = JSONArray()
        list.take(40).forEach { arr.put(it) }
        prefs.edit().putString("personal_memories_json", arr.toString()).apply()
    }

    fun forgetMemory(keyword: String): Boolean {
        val q = keyword.trim().lowercase()
        if (q.isEmpty()) return false
        val list = getMemories().toMutableList()
        val removed = list.removeAll { it.lowercase().contains(q) }
        if (removed) {
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            prefs.edit().putString("personal_memories_json", arr.toString()).apply()
        }
        return removed
    }

    fun buildMemoryPromptBlock(): String {
        val memories = getMemories()
        if (memories.isEmpty()) return ""
        return "\nUser ke saved personal facts (inhe naturally yaad rakho):\n" +
            memories.joinToString("\n") { "- $it" }
    }
}
