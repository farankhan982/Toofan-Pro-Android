package com.farankhan.toofan

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class BrainResult(
    val spokenText: String,
    val actionBadge: String? = null,
    val voiceChanged: Boolean = false,
    val pauseMic: Boolean = false,
    val triggerVisionPrompt: String? = null
)

object ToofanBrain {

    private const val HISTORY_PREFS = "toofan_chat_history_v3"
    private const val HISTORY_KEY = "messages_json"
    private const val MAX_HISTORY = 36

    @Volatile
    private var lastWorkingGeminiModel: String? = null

    @Volatile
    private var torchEnabled: Boolean = false

    fun clearMemory(context: Context) {
        context.applicationContext
            .getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(HISTORY_KEY)
            .apply()
    }

    fun processCommand(context: Context, rawInput: String): BrainResult {
        val text = rawInput.trim()
        if (text.isEmpty()) return BrainResult("Haan bolo, main sun raha hoon.")

        val prefs = ToofanPrefs(context)
        val lower = text.lowercase(Locale.ROOT)
        val romanLower = ToofanContacts.devanagariToRoman(lower).lowercase(Locale.ROOT)

        // 0. Custom User Shortcuts Expansion
        checkShortcutCreateOrRun(context, prefs, text, romanLower)?.let { return it }

        // 0.5 Pause / Sleep Mic Command
        if (romanLower.contains("so jao") || romanLower.contains("stop listening") || romanLower.contains("mic band")) {
            return BrainResult("Theek hai, mic pause kar diya hai. Jab zaroorat ho orb ya notification se resume kar lena.", "⏸️ Hands-Free Mic Paused", pauseMic = true)
        }

        // 0.7 Live AI Camera Vision Trigger
        checkVisionCommand(text, romanLower)?.let { return it }

        // 0.9 Multi-Step AI Routines (Good Morning / Study Mode / Night Mode / Driving Mode)
        checkMultiStepRoutine(context, prefs, romanLower)?.let { return it }

        // 1. Voice Gender Switch (ALWAYS before Volume)
        checkVoiceSwitch(prefs, romanLower)?.let { return it }

        // 2. Save Contact
        checkSaveContact(context, prefs, text, romanLower)?.let { return it }

        // 3. Direct Phone Call (100% On-Device Private Contact Lookup)
        checkCallCommand(context, prefs, text, romanLower)?.let { return it }

        // 4. WhatsApp Message
        checkWhatsAppCommand(context, prefs, text, romanLower)?.let { return it }

        // 5. SMS Message
        checkSmsCommand(context, prefs, text, romanLower)?.let { return it }

        // 6. Google Maps Directions / Navigation
        checkNavigationCommand(context, text, romanLower)?.let { return it }

        // 7. Calendar Reminder / Event
        checkCalendarReminder(context, text, romanLower)?.let { return it }

        // 8. Brightness Control (OEM Auto-Scaling)
        checkBrightnessCommand(context, romanLower)?.let { return it }

        // 9. Volume & Sound Mode
        checkVolumeCommand(context, romanLower)?.let { return it }

        // 10. Torch / Flashlight
        checkTorchCommand(context, romanLower)?.let { return it }

        // 11. Battery, Time, Date & Offline Quick Math
        checkSystemInfoAndMath(context, romanLower)?.let { return it }

        // 12. Native Alarm & Timer
        checkAlarmAndTimer(context, romanLower)?.let { return it }

        // 13. Music Playback & Media Controls
        checkMusicCommand(context, text, romanLower)?.let { return it }

        // 14. Permanent Memory & Quick Notes
        checkMemoryAndNotes(prefs, text, romanLower)?.let { return it }

        // 15. Live Weather & Live Hindi News
        checkWeatherAndNews(prefs, romanLower)?.let { return it }

        // 16. Quick System Settings (Wi-Fi / Bluetooth) & Web/YouTube Search
        checkQuickSettingsAndSearch(context, text, romanLower)?.let { return it }

        // 17. Home Screen & Dynamic Any-App Launcher
        checkHomeAndAppLauncher(context, romanLower)?.let { return it }

        // 18. Smart Multi-Provider AI Brain + Action Tags
        return askAiAndExecuteActions(context, prefs, text)
    }

    // =========================================================================
    // 0. CUSTOM SHORTCUTS, CAMERA VISION & MULTI-STEP ROUTINES
    // =========================================================================
    private fun checkShortcutCreateOrRun(context: Context, prefs: ToofanPrefs, raw: String, q: String): BrainResult? {
        if (q.startsWith("shortcut banao ") || q.startsWith("create shortcut ")) {
            val body = raw.replace(Regex("(?i)^(shortcut\\s+banao|create\\s+shortcut)\\s+"), "").trim()
            val parts = body.split("=", " means ", " matlab ").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                prefs.saveShortcut(parts[0], parts[1])
                return BrainResult("Shortcut save ho gaya! Ab '${parts[0]}' bolne par '${parts[1]}' chalega.", "⚡ Shortcut Saved: ${parts[0]}")
            }
        }
        val saved = prefs.getShortcuts()[q.trim()]
        if (saved != null && !saved.equals(raw, ignoreCase = true)) {
            return processCommand(context, saved)
        }
        return null
    }

    private fun checkVisionCommand(raw: String, q: String): BrainResult? {
        val isVision = q.contains("camera dekho") || q.contains("yeh kya hai dekho") || q.contains("ye kya hai dekho") ||
            q.contains("photo dekh") || q.contains("scan karo") || q.contains("vision mode") ||
            q.contains("question solve karo camera") || q.contains("isko padh kar batao") || q == "vision"
        if (!isVision) return null
        return BrainResult(
            spokenText = "Camera Vision khol raha hoon, jis cheez ko dikhana hai uski photo click karo.",
            actionBadge = "👁 Opening Live AI Camera Vision",
            triggerVisionPrompt = raw
        )
    }

    private fun checkMultiStepRoutine(context: Context, prefs: ToofanPrefs, q: String): BrainResult? {
        return when {
            q.contains("good morning") || q.contains("subah ho gayi") || q.contains("morning routine") -> {
                executeBrightness(context, 75)
                try { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode = AudioManager.RINGER_MODE_NORMAL } catch (_: Exception) {}
                val bat = getBatteryPercent(context)
                val weather = fetchWeatherShort(prefs.defaultCity)
                val news = fetchTopNewsShort(2)
                BrainResult(
                    spokenText = "Good morning ${prefs.userName}! Brightness 75 percent aur ring mode set kar diya hai. Battery $bat percent hai. $weather $news",
                    actionBadge = "☀️ Good Morning Routine Executed"
                )
            }
            q.contains("study mode") || q.contains("padhai ka time") || q.contains("focus mode") -> {
                executeBrightness(context, 55)
                try { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode = AudioManager.RINGER_MODE_VIBRATE } catch (_: Exception) {}
                executeTimer(context, 45 * 60)
                BrainResult(
                    spokenText = "Study Mode active! Phone vibrate par hai, brightness 55 percent aur 45 minute ka focus timer start kar diya hai. All the best ${prefs.userName}!",
                    actionBadge = "📚 Study Mode: Vibrate · 55% · 45m Timer"
                )
            }
            q.contains("night mode") || q.contains("sone ja raha") || q.contains("good night routine") -> {
                executeBrightness(context, 10)
                try { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode = AudioManager.RINGER_MODE_SILENT } catch (_: Exception) {}
                executeTorch(context, false)
                BrainResult(
                    spokenText = "Good night ${prefs.userName}! Brightness 10 percent, phone silent aur flashlight off kar di hai. Subah ka alarm lagana ho toh bata dena.",
                    actionBadge = "🌙 Night Mode: Silent · 10% Brightness"
                )
            }
            q.contains("driving mode") || q.contains("travel mode") -> {
                executeBrightness(context, 85)
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                adjustVolume(audio, 90)
                BrainResult(
                    spokenText = "Driving Mode on kar diya hai! Brightness 85 percent aur volume high hai — hands-free calls aur navigation ke liye ready hoon.",
                    actionBadge = "🚗 Driving Mode Active"
                )
            }
            else -> null
        }
    }

    // =========================================================================
    // 1. VOICE SWITCH
    // =========================================================================
    private fun checkVoiceSwitch(prefs: ToofanPrefs, q: String): BrainResult? {
        val mentionsVoice = q.contains("voice") || q.contains("awaaz") || q.contains("awaz") || q.contains("awaj") || q.contains("swara") || q.contains("madhur")
        if (!mentionsVoice) return null
        val wantsFemale = q.contains("female") || q.contains("ladki") || q.contains("girl") || q.contains("woman") || q.contains("swara") || q.contains("mahila")
        val wantsMale = q.contains("male") || q.contains("ladka") || q.contains("boy") || q.contains("man") || q.contains("madhur")
        return when {
            wantsFemale && !wantsMale -> {
                prefs.voiceGender = "female"
                BrainResult("Done! Ab main Swara ki soft female voice me baat karungi.", "🎙 Voice → Swara (Female HD)", voiceChanged = true)
            }
            wantsMale -> {
                prefs.voiceGender = "male"
                BrainResult("Done! Ab main Madhur ki male voice me baat karunga.", "🎙 Voice → Madhur (Male HD)", voiceChanged = true)
            }
            else -> null
        }
    }

    // =========================================================================
    // 2. SAVE CONTACT
    // =========================================================================
    private fun checkSaveContact(context: Context, prefs: ToofanPrefs, raw: String, q: String): BrainResult? {
        val isSaveIntent = (q.contains("save") || q.contains("add") || q.contains("store")) &&
            (q.contains("contact") || q.contains("number") || q.contains("no.") || Regex("\\+?\\d[\\d\\s\\-]{6,}").containsMatchIn(raw))
        if (!isSaveIntent) return null

        val numMatch = Regex("(\\+?\\d[\\d\\s\\-]{6,16}\\d)").find(raw) ?: return null
        val number = numMatch.value.trim()
        val withoutNum = raw.replace(number, " ")
        val nameCandidate = withoutNum
            .replace(Regex("(?i)\\b(toofan|tufan|save|add|store|contact|contacts|phonebook|phone|number|no|naam|name|se|ka|ki|ke|ko|karo|kar|kro|kr|do|de|dena|please|plz|as|new|in|my|me|ye|yeh|is)\\b"), " ")
            .replace(Regex("[^\\p{L}0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (nameCandidate.length < 2) {
            return BrainResult("Number mil gaya ($number), par kis naam se save karna hai? Dobara naam aur number saath bolo.")
        }
        return executeSaveContact(context, prefs, nameCandidate, number)
    }

    private fun executeSaveContact(context: Context, prefs: ToofanPrefs, name: String, number: String): BrainResult {
        return when (val res = ToofanContacts.saveContactToPhone(context, prefs, name, number)) {
            is ToofanContacts.SaveResult.SavedToPhonebook ->
                BrainResult("${res.name} ka number ${res.number} tumhare phonebook me save ho gaya hai.", "👤 Saved to Phonebook: ${res.name} (${res.number})")
            is ToofanContacts.SaveResult.SavedBackupOnly ->
                BrainResult("${res.name} ka number Toofan me save kar diya hai, ab tum unhe call kar sakte ho. Direct phonebook save ke liye Settings me Contacts allow kar dena.", "👤 Saved (Backup): ${res.name} (${res.number})")
            is ToofanContacts.SaveResult.InvalidInput -> BrainResult(res.reason)
        }
    }

    // =========================================================================
    // 3. SMART CALLING
    // =========================================================================
    private fun checkCallCommand(context: Context, prefs: ToofanPrefs, raw: String, q: String): BrainResult? {
        if (q.contains("whatsapp") || q.contains("sms") || q.contains("message") || q.contains("msg")) return null
        val isCall = Regex("\\b(call|dial|ring|phone\\s+lagao|phone\\s+milao|phone\\s+karo|phone\\s+kar|call\\s+lagao|call\\s+karo|call\\s+kar|call\\s+kro)\\b").containsMatchIn(q)
        if (!isCall) return null

        val directNum = Regex("(\\+?\\d[\\d\\s\\-]{6,15}\\d)").find(raw)?.value
        if (directNum != null) {
            val clean = ToofanContacts.cleanDialNumber(directNum)
            return placeCallIntent(context, clean, clean)
        }

        val targetName = raw
            .replace(Regex("(?i)\\b(toofan|tufan|please|plz|call|dial|ring|phone|lagao|laga|milao|mila|karo|kar|kro|kr|do|de|dena|ko|pe|par|to|a|the|my|zara|jara|ek|bar)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (targetName.isEmpty()) return BrainResult("Kisko call lagani hai? Naam ya number bolo.")
        return executeCallByName(context, prefs, targetName)
    }

    private fun executeCallByName(context: Context, prefs: ToofanPrefs, targetName: String): BrainResult {
        return when (val lookup = ToofanContacts.findContact(context, prefs, targetName)) {
            is ToofanContacts.LookupResult.Found -> placeCallIntent(context, lookup.contact.displayName, lookup.contact.phoneNumber)
            is ToofanContacts.LookupResult.PermissionDenied ->
                BrainResult("Contacts permission abhi off hai, isliye main phonebook nahi padh pa raha. Settings me jaakar Contacts allow kar do, phir turant call lag jayegi.", "🔒 Contacts Permission Needed")
            is ToofanContacts.LookupResult.NotFound ->
                BrainResult("${lookup.query} naam ka koi contact tumhari phonebook (${lookup.scannedCount} contacts) me nahi mila.")
        }
    }

    private fun placeCallIntent(context: Context, displayName: String, rawNumber: String): BrainResult {
        val number = ToofanContacts.cleanDialNumber(rawNumber)
        val hasCallPerm = ToofanContacts.hasCallPermission(context)
        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        return try {
            val intent = Intent(action, Uri.parse("tel:${Uri.encode(number)}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            if (hasCallPerm) BrainResult("$displayName ko call laga raha hoon.", "📞 Calling $displayName ($number)")
            else BrainResult("$displayName ka number dialer me khol diya hai.", "📞 Dialer: $displayName ($number)")
        } catch (e: Exception) {
            BrainResult("Call lagane me dikkat aayi: ${e.message}")
        }
    }

    // =========================================================================
    // 4-7. WHATSAPP, SMS, MAPS NAVIGATION, CALENDAR REMINDER
    // =========================================================================
    private fun checkWhatsAppCommand(context: Context, prefs: ToofanPrefs, raw: String, q: String): BrainResult? {
        if (!q.contains("whatsapp")) return null
        val match = Regex("(?i)whatsapp\\s+(?:message|msg|karo|kar|send|bhejo|pe|par|to|ko)?\\s*([\\p{L}0-9\\s]+?)(?:\\s+(?:ko|saying|ki|message|msg|likho|bhejo)\\s+(.+))?$").find(raw)
        val target = match?.groupValues?.getOrNull(1)?.trim() ?: ""
        val body = match?.groupValues?.getOrNull(2)?.trim() ?: ""
        if (target.isEmpty()) return openAppByQuery(context, "whatsapp")
        return executeWhatsApp(context, prefs, target, body)
    }

    private fun executeWhatsApp(context: Context, prefs: ToofanPrefs, target: String, msg: String): BrainResult {
        val digits = target.filter { it.isDigit() }
        val (name, rawNum) = if (digits.length >= 10) target to target else {
            when (val res = ToofanContacts.findContact(context, prefs, target)) {
                is ToofanContacts.LookupResult.Found -> res.contact.displayName to res.contact.phoneNumber
                is ToofanContacts.LookupResult.PermissionDenied -> return BrainResult("Settings me Contacts permission allow kar do.", "🔒 Contacts Permission Needed")
                is ToofanContacts.LookupResult.NotFound -> return BrainResult("$target naam ka contact nahi mila.")
            }
        }
        val waNum = ToofanContacts.formatForWhatsApp(rawNum)
        val url = if (msg.isNotBlank()) "https://wa.me/$waNum?text=${URLEncoder.encode(msg, "UTF-8")}" else "https://wa.me/$waNum"
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            BrainResult("$name ki WhatsApp chat khol di hai.", "💬 WhatsApp → $name")
        } catch (_: Exception) { BrainResult("WhatsApp open nahi ho paya.") }
    }

    private fun checkSmsCommand(context: Context, prefs: ToofanPrefs, raw: String, q: String): BrainResult? {
        if (!q.contains("sms") && !q.contains("text message")) return null
        val cleaned = raw.replace(Regex("(?i)\\b(send|bhejo|karo|sms|text|message|to|ko)\\b"), "|")
            .split("|").map { it.trim() }.filter { it.isNotEmpty() }
        val target = cleaned.firstOrNull() ?: return BrainResult("Kisko SMS bhejna hai?")
        return executeSms(context, prefs, target, cleaned.drop(1).joinToString(" "))
    }

    private fun executeSms(context: Context, prefs: ToofanPrefs, target: String, body: String): BrainResult {
        val (name, num) = when (val res = ToofanContacts.findContact(context, prefs, target)) {
            is ToofanContacts.LookupResult.Found -> res.contact.displayName to res.contact.phoneNumber
            is ToofanContacts.LookupResult.PermissionDenied -> return BrainResult("SMS ke liye Settings me Contacts permission allow karo.")
            is ToofanContacts.LookupResult.NotFound -> return BrainResult("$target contact nahi mila.")
        }
        return try {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(num)}")).apply {
                putExtra("sms_body", body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            BrainResult("$name ke liye SMS ready kar diya hai.", "✉️ SMS → $name")
        } catch (_: Exception) { BrainResult("SMS app open nahi ho paya.") }
    }

    private fun checkNavigationCommand(context: Context, raw: String, q: String): BrainResult? {
        val isNav = q.contains("navigate") || q.contains("direction") || q.contains("rasta") ||
            q.contains("route") || q.contains("map pe") || q.contains("maps me") || q.contains("nearest")
        if (!isNav) return null
        val place = raw
            .replace(Regex("(?i)\\b(toofan|navigate|directions?|rasta|route|dikhao|batao|le\\s+chalo|map|maps|pe|me|to|for|ka|ki|ke|tak|jaana|jana|hai|open|google)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (place.length < 2) return null
        return executeNavigation(context, place)
    }

    private fun executeNavigation(context: Context, place: String): BrainResult {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(place)}")).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try { context.startActivity(intent) } catch (_: Exception) {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(place)}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            }
            BrainResult("$place ke liye Google Maps navigation shuru kar diya hai.", "🗺️ Navigating → $place")
        } catch (_: Exception) { BrainResult("Google Maps open nahi ho paya.") }
    }

    private fun checkCalendarReminder(context: Context, raw: String, q: String): BrainResult? {
        if (!q.contains("reminder") && !q.contains("calendar") && !q.contains("event") && !q.contains("yaad dila")) return null
        val title = raw
            .replace(Regex("(?i)\\b(toofan|set|add|create|ek|calendar|event|reminder|yaad|dilana|dila|dena|karo|lagao|for|ka|ki|ke)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim().ifEmpty { "Toofan Reminder" }
        return try {
            val cal = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, cal.timeInMillis)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, cal.timeInMillis + 3600_000L)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            BrainResult("'$title' ka reminder calendar me khol diya hai.", "📅 Reminder: $title")
        } catch (_: Exception) { BrainResult("Calendar app open nahi ho paya.") }
    }

    // =========================================================================
    // 8-12. BRIGHTNESS, VOLUME, TORCH, SYSTEM INFO + MATH, ALARM/TIMER
    // =========================================================================
    private fun checkBrightnessCommand(context: Context, q: String): BrainResult? {
        if (!q.contains("brightness") && !q.contains("roshni") && !q.contains("light screen")) return null
        val pctMatch = Regex("(\\d{1,3})\\s*%?").find(q)?.groupValues?.get(1)?.toIntOrNull()
        val targetPct = when {
            pctMatch != null -> pctMatch.coerceIn(5, 100)
            q.contains("full") || q.contains("max") -> 100
            q.contains("low") || q.contains("min") || q.contains("sabse kam") -> 12
            q.contains("badha") || q.contains("zyada") || q.contains("up") || q.contains("high") -> -1
            q.contains("kam") || q.contains("down") || q.contains("dim") -> -2
            else -> return null
        }
        return executeBrightness(context, targetPct)
    }

    private fun executeBrightness(context: Context, targetPct: Int): BrainResult {
        if (!Settings.System.canWrite(context)) {
            return BrainResult("Brightness control ke liye Settings me Brightness permission allow karo.", "☀️ Enable Brightness Permission")
        }
        return try {
            val cr = context.contentResolver
            val maxVal = getMaxScreenBrightness(context)
            val currentVal = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, maxVal / 2)
            val currentPct = ((currentVal.toFloat() / maxVal.toFloat()) * 100f).roundToInt().coerceIn(5, 100)
            val finalPct = when (targetPct) {
                -1 -> (currentPct + 25).coerceAtMost(100)
                -2 -> (currentPct - 25).coerceAtLeast(8)
                else -> targetPct.coerceIn(5, 100)
            }
            val newVal = ((finalPct / 100f) * maxVal).roundToInt().coerceIn(1, maxVal)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, newVal)
            BrainResult("Screen brightness $finalPct percent set kar di hai.", "☀️ Brightness → $finalPct%")
        } catch (e: Exception) { BrainResult("Brightness change error: ${e.message}") }
    }

    private fun getMaxScreenBrightness(context: Context): Int {
        val resId = context.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val sysMax = if (resId > 0) try { context.resources.getInteger(resId) } catch (_: Exception) { 255 } else 255
        val current = try { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) } catch (_: Exception) { 128 }
        return when {
            sysMax > 255 -> sysMax
            current > 2047 -> 4095
            current > 1023 -> 2047
            current > 255 -> 1023
            else -> 255
        }
    }

    private fun checkVolumeCommand(context: Context, q: String): BrainResult? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when {
            q.contains("silent") && !q.contains("un") -> {
                try { audio.ringerMode = AudioManager.RINGER_MODE_SILENT } catch (_: Exception) {}
                BrainResult("Phone silent mode par kar diya hai.", "🔇 Silent Mode")
            }
            q.contains("vibrate") -> {
                try { audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE } catch (_: Exception) {}
                BrainResult("Phone vibrate mode par set kar diya hai.", "📳 Vibrate Mode")
            }
            q.contains("ring mode") || q.contains("normal mode") || q.contains("unmute") -> {
                try { audio.ringerMode = AudioManager.RINGER_MODE_NORMAL } catch (_: Exception) {}
                BrainResult("Phone normal ring mode par wapas kar diya hai.", "🔔 Ring Mode")
            }
            (q.contains("volume") || q.contains("sound") || q.contains("awaz") || q.contains("awaaz")) &&
                (q.contains("up") || q.contains("badha") || q.contains("zyada") || q.contains("high") || q.contains("full") || q.contains("max") || q.contains("tez")) ->
                adjustVolume(audio, if (q.contains("full") || q.contains("max")) 100 else +20)
            (q.contains("volume") || q.contains("sound") || q.contains("awaz") || q.contains("awaaz")) &&
                (q.contains("down") || q.contains("kam") || q.contains("low") || q.contains("dheeme") || q.contains("mute") || q.contains("zero")) ->
                adjustVolume(audio, if (q.contains("mute") || q.contains("zero")) 0 else -20)
            else -> null
        }
    }

    private fun adjustVolume(audio: AudioManager, deltaOrAbs: Int): BrainResult {
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val step = (maxVol * 0.20f).roundToInt().coerceAtLeast(1)
        val target = when (deltaOrAbs) {
            100 -> maxVol
            90 -> (maxVol * 0.9f).roundToInt()
            0 -> 0
            else -> (cur + if (deltaOrAbs > 0) step else -step).coerceIn(0, maxVol)
        }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        val pct = ((target.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
        return BrainResult("Volume $pct percent par set kar diya hai.", "🔊 Volume → $pct%")
    }

    private fun checkTorchCommand(context: Context, q: String): BrainResult? {
        if (!q.contains("torch") && !q.contains("flashlight") && !q.contains("flash light")) return null
        val target = when {
            q.contains("off") || q.contains("band") || q.contains("close") -> false
            q.contains("on") || q.contains("chalu") || q.contains("jala") || q.contains("open") -> true
            else -> !torchEnabled
        }
        return executeTorch(context, target)
    }

    private fun executeTorch(context: Context, enable: Boolean): BrainResult {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull() ?: return BrainResult("Camera flash nahi mila.")
            cm.setTorchMode(camId, enable)
            torchEnabled = enable
            if (enable) BrainResult("Flashlight on kar di hai.", "🔦 Flashlight ON")
            else BrainResult("Flashlight band kar di hai.", "🔦 Flashlight OFF")
        } catch (_: Exception) { BrainResult("Flashlight toggle nahi ho payi.") }
    }

    private fun getBatteryPercent(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) (level * 100 / scale) else -1
    }

    private fun checkSystemInfoAndMath(context: Context, q: String): BrainResult? {
        if (q.contains("battery")) {
            val pct = getBatteryPercent(context)
            return BrainResult("Abhi phone ki battery $pct percent hai.", "🔋 Battery: $pct%")
        }
        if (q.contains("time kya") || q.contains("kitne baje") || q == "time" || q.contains("what time")) {
            val now = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            return BrainResult("Abhi $now baj rahe hain.", "🕒 $now")
        }
        if (q.contains("aaj ki tareekh") || q.contains("aaj kya date") || q.contains("today date") || q == "date") {
            val today = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.getDefault()).format(Date())
            return BrainResult("Aaj $today hai.", "📆 $today")
        }
        // Quick offline percentage calculator (e.g. "4500 ka 18 percent")
        val pctCalc = Regex("(\\d+(?:\\.\\d+)?)\\s+ka\\s+(\\d+(?:\\.\\d+)?)\\s*(?:%|percent)").find(q)
        if (pctCalc != null) {
            val base = pctCalc.groupValues[1].toDoubleOrNull()
            val rate = pctCalc.groupValues[2].toDoubleOrNull()
            if (base != null && rate != null) {
                val ans = (base * rate) / 100.0
                val formatted = if (ans == ans.toLong().toDouble()) ans.toLong().toString() else String.format(Locale.US, "%.2f", ans)
                return BrainResult("${pctCalc.groupValues[1]} ka ${pctCalc.groupValues[2]} percent $formatted hota hai.", "🧮 Result = $formatted")
            }
        }
        return null
    }

    private fun checkAlarmAndTimer(context: Context, q: String): BrainResult? {
        if (q.contains("alarm")) {
            val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|subah|shaam|raat)?").find(q)
            if (m != null) {
                var hr = m.groupValues[1].toIntOrNull() ?: 7
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val period = m.groupValues[3]
                if ((period == "pm" || period == "shaam" || period == "raat") && hr < 12) hr += 12
                if ((period == "am" || period == "subah") && hr == 12) hr = 0
                return executeAlarm(context, hr.coerceIn(0, 23), min.coerceIn(0, 59))
            }
        }
        if (q.contains("timer")) {
            val num = Regex("(\\d+)").find(q)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            val secs = when {
                q.contains("hour") || q.contains("ghanta") -> num * 3600
                q.contains("sec") -> num
                else -> num * 60
            }
            return executeTimer(context, secs)
        }
        return null
    }

    private fun executeAlarm(context: Context, hour: Int, minute: Int): BrainResult {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val label = String.format(Locale.US, "%02d:%02d", hour, minute)
            BrainResult("$label ka alarm set kar diya hai.", "⏰ Alarm → $label")
        } catch (_: Exception) { BrainResult("Alarm set karne me dikkat aayi.") }
    }

    private fun executeTimer(context: Context, seconds: Int): BrainResult {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(5))
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val mins = seconds / 60
            val label = if (mins > 0) "$mins min" else "$seconds sec"
            BrainResult("$label ka timer shuru kar diya hai.", "⏱️ Timer → $label")
        } catch (_: Exception) { BrainResult("Timer set karne me dikkat aayi.") }
    }

    // =========================================================================
    // 13-17. MUSIC, MEMORY, WEATHER/NEWS, SYSTEM SETTINGS/SEARCH, APP LAUNCHER
    // =========================================================================
    private fun checkMusicCommand(context: Context, raw: String, q: String): BrainResult? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (q.contains("pause") || (q.contains("music") && q.contains("band")) || (q.contains("gaana") && q.contains("band"))) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PAUSE)
            return BrainResult("Music pause kar diya hai.", "⏸️ Music Paused")
        }
        if (q.contains("resume") || (q.contains("music") && q.contains("chalu"))) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY)
            return BrainResult("Music resume kar diya hai.", "▶️ Music Resumed")
        }
        if (q.contains("next song") || q.contains("agla gaana") || q.contains("next track")) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
            return BrainResult("Agla gaana laga diya hai.", "⏭️ Next Track")
        }
        if (q.contains("previous song") || q.contains("pichla gaana") || q.contains("previous track")) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return BrainResult("Pichla gaana chala diya hai.", "⏮️ Previous Track")
        }
        val isPlaySong = (q.contains("play ") || q.contains("chalao") || q.contains("bajao") || q.contains("lagao")) &&
            (q.contains("song") || q.contains("gaana") || q.contains("gana") || q.contains("music") || q.startsWith("play "))
        if (!isPlaySong) return null
        val query = raw
            .replace(Regex("(?i)\\b(toofan|play|chalao|bajao|lagao|sunao|song|songs|gaana|gana|music|on|youtube|spotify)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (query.isEmpty()) return null
        return executePlayMusic(context, query)
    }

    private fun sendMediaKey(audio: AudioManager, keyCode: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun executePlayMusic(context: Context, query: String): BrainResult {
        return try {
            val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(android.app.SearchManager.QUERY, query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
            else context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${URLEncoder.encode(query, "UTF-8")}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            BrainResult("'$query' play kar raha hoon.", "🎵 Playing: $query")
        } catch (_: Exception) { BrainResult("Music play karne me dikkat aayi.") }
    }

    private fun checkMemoryAndNotes(prefs: ToofanPrefs, raw: String, q: String): BrainResult? {
        if (q.startsWith("yaad rakh") || q.startsWith("remember ")) {
            val fact = raw.replace(Regex("(?i)^(yaad\\s+rakhna|yaad\\s+rakho|yaad\\s+rakh|remember)\\s*(ki|that)?\\s*"), "").trim()
            if (fact.isNotEmpty()) {
                prefs.addMemory(fact)
                return BrainResult("Done, maine yaad rakh liya hai: $fact", "🧠 Memory Saved")
            }
        }
        if (q.contains("bhool jao") || q.contains("forget ")) {
            val kw = raw.replace(Regex("(?i)(bhool\\s+jao|forget)\\s*"), "").trim()
            val ok = prefs.forgetMemory(kw)
            return if (ok) BrainResult("Theek hai, '$kw' memory se hata diya hai.", "🧠 Memory Updated")
            else BrainResult("'$kw' se judi koi saved memory nahi mili.")
        }
        if (q.startsWith("note ") || q.contains("note likho") || q.contains("note save")) {
            val note = raw.replace(Regex("(?i)(note\\s+likho|note\\s+save\\s+karo|note\\s+karo|note)\\s*:?\\s*"), "").trim()
            if (note.isNotEmpty()) {
                prefs.addNote(note)
                return BrainResult("Note save kar diya: $note", "📝 Note Saved")
            }
        }
        if (q.contains("mere notes") || q.contains("show notes") || q.contains("notes padho")) {
            val notes = prefs.getNotes()
            return if (notes.isEmpty()) BrainResult("Abhi koi note save nahi hai.")
            else BrainResult("Tumhare recent notes: " + notes.take(5).joinToString(". "), "📝 ${notes.size} Notes")
        }
        return null
    }

    private fun checkWeatherAndNews(prefs: ToofanPrefs, q: String): BrainResult? {
        if (q.contains("weather") || q.contains("mausam") || q.contains("temperature")) {
            val cityMatch = Regex("(?:in|of|at|me)\\s+([a-z]+)").find(q)?.groupValues?.get(1)
            val city = cityMatch?.replaceFirstChar { it.uppercase() } ?: prefs.defaultCity
            val text = fetchWeatherShort(city)
            return BrainResult(text, "🌤️ Weather · $city")
        }
        if (q.contains("news") || q.contains("khabar") || q.contains("samachar") || q.contains("headlines")) {
            val text = fetchTopNewsShort(4)
            return BrainResult(text, "📰 Live Hindi Headlines")
        }
        return null
    }

    private fun fetchWeatherShort(city: String): String {
        return try {
            val url = URL("https://wttr.in/${URLEncoder.encode(city, "UTF-8")}?format=j1")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", "ToofanUltraAI/3.0")
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val cur = JSONObject(body).getJSONArray("current_condition").getJSONObject(0)
            val tempC = cur.optString("temp_C", "?")
            val desc = cur.getJSONArray("weatherDesc").getJSONObject(0).optString("value", "Clear")
            val hum = cur.optString("humidity", "?")
            "$city me abhi $tempC degree hai, mausam $desc aur humidity $hum percent hai."
        } catch (_: Exception) { "$city ka live weather abhi fetch nahi ho paya." }
    }

    private fun fetchTopNewsShort(limit: Int): String {
        return try {
            val url = URL("https://news.google.com/rss?hl=hi&gl=IN&ceid=IN:hi")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            val xml = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val titles = Regex("<item>.*?<title>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</title>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml)
                .map { it.groupValues[1].replace("&amp;", "&").replace("&quot;", "\"").trim() }
                .filter { it.isNotEmpty() }
                .take(limit).toList()
            if (titles.isEmpty()) "Abhi taza headlines nahi mili."
            else "Aaj ki top headlines hain: " + titles.joinToString(". ")
        } catch (_: Exception) { "Live news abhi fetch nahi ho paayi." }
    }

    private fun checkQuickSettingsAndSearch(context: Context, raw: String, q: String): BrainResult? {
        if (q.contains("wifi") || q.contains("wi-fi")) {
            context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            return BrainResult("Wi-Fi settings khol di hain.", "📶 Wi-Fi Settings")
        }
        if (q.contains("bluetooth")) {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            return BrainResult("Bluetooth settings khol di hain.", "🔵 Bluetooth Settings")
        }
        if (q.contains("youtube pe ") || q.contains("youtube search ")) {
            val term = raw.replace(Regex("(?i)(youtube\\s+pe|youtube\\s+search|search\\s+karo|search|dekho)"), " ").replace(Regex("\\s+"), " ").trim()
            if (term.isNotEmpty()) {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${URLEncoder.encode(term, "UTF-8")}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                return BrainResult("YouTube par '$term' search kar diya hai.", "▶️ YouTube: $term")
            }
        }
        if (q.contains("google pe ") || q.startsWith("google search ")) {
            val term = raw.replace(Regex("(?i)(google\\s+pe|google\\s+search|search\\s+karo|search)"), " ").replace(Regex("\\s+"), " ").trim()
            if (term.isNotEmpty()) {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${URLEncoder.encode(term, "UTF-8")}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                return BrainResult("Google par '$term' search kar diya hai.", "🔍 Google: $term")
            }
        }
        return null
    }

    private fun checkHomeAndAppLauncher(context: Context, q: String): BrainResult? {
        if (q.contains("home screen") || q == "go home" || q.contains("home pe jao")) {
            context.startActivity(Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            return BrainResult("Home screen par aa gaye hain.", "🏠 Home Screen")
        }
        val openMatch = Regex("^(?:open|kholo|khol|launch|start)\\s+(.+)$").find(q)
            ?: Regex("^(.+?)\\s+(?:kholo|khol\\s+do|open\\s+karo|open\\s+kar)$").find(q)
        if (openMatch != null) {
            val appQuery = openMatch.groupValues[1].trim()
            if (appQuery.isNotEmpty() && appQuery.length <= 28) return openAppByQuery(context, appQuery)
        }
        return null
    }

    private fun openAppByQuery(context: Context, appQuery: String): BrainResult {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        val q = appQuery.lowercase(Locale.ROOT).trim()
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT) == q }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT).contains(q) }
        return if (match != null) {
            val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                val appName = match.loadLabel(pm).toString()
                BrainResult("$appName open kar diya hai.", "📱 Opened $appName")
            } else BrainResult("$appQuery launch nahi ho paya.")
        } else BrainResult("Tumhare phone me '$appQuery' naam ka app nahi mila.")
    }

    // =========================================================================
    // 18. MULTI-PROVIDER AI BRAIN + ACTION TAGS
    // =========================================================================
    private fun askAiAndExecuteActions(context: Context, prefs: ToofanPrefs, userMessage: String): BrainResult {
        val history = loadHistory(context)
        val systemPrompt = buildSystemPrompt(prefs)
        var reply: String? = null
        if (prefs.geminiApiKey.isNotEmpty()) reply = callGemini(prefs.geminiApiKey, systemPrompt, history, userMessage)
        if (reply.isNullOrBlank() && prefs.groqApiKey.isNotEmpty()) reply = callGroq(prefs.groqApiKey, systemPrompt, history, userMessage)
        if (reply.isNullOrBlank()) reply = callPollinations(systemPrompt, userMessage)
        if (reply.isNullOrBlank()) return BrainResult("Abhi AI server se connect nahi ho paya. Apna internet ya Settings me Gemini API key check kar lena.")

        val cleanReply = reply.trim()
        saveHistoryTurn(context, userMessage, cleanReply)
        return parseAndExecuteActionTags(context, prefs, cleanReply)
    }

    private fun buildSystemPrompt(prefs: ToofanPrefs): String {
        val langRule = when (prefs.replyLanguage) {
            "english" -> "Reply in warm, natural, polite English."
            "hindi" -> "Reply in warm, polite Hindi."
            else -> "Reply in warm, polite, natural Hinglish (Hindi written in English script)."
        }
        return buildString {
            appendLine("You are Toofan Ultra, ${prefs.userName}'s ultra-advanced, warm, polite close-friend AI assistant on Android.")
            appendLine("- Tone: Warm, respectful, intelligent, never rude or robotic. NEVER call the user Sir or Boss.")
            appendLine("- Occasionally use ${prefs.userName}'s name naturally (NOT in every single sentence).")
            appendLine("- $langRule")
            appendLine("- Keep spoken replies clear and natural without markdown symbols like ** or ##.")
            appendLine("- YOU HAVE FULL ANDROID POWERS! Never say you cannot call, save numbers, see via camera, or control the phone. Append the exact tag at the end:")
            appendLine("[ACTION:CALL|ContactNameOrNumber]")
            appendLine("[ACTION:SAVE_CONTACT|ContactName|PhoneNumber]")
            appendLine("[ACTION:WHATSAPP|ContactName|MessageText]")
            appendLine("[ACTION:SMS|ContactName|MessageText]")
            appendLine("[ACTION:NAVIGATE|DestinationPlace]")
            appendLine("[ACTION:PLAY_MUSIC|SongOrArtist]")
            appendLine("[ACTION:OPEN_APP|AppName]")
            appendLine("[ACTION:BRIGHTNESS|5-100]")
            appendLine("[ACTION:TORCH|on/off]")
            appendLine("[ACTION:VISION|UserQuestion]")
            appendLine("[ACTION:VOICE_MALE]")
            appendLine("[ACTION:VOICE_FEMALE]")
            appendLine("[ACTION:REMEMBER|FactToRemember]")
            val mem = prefs.buildMemoryPromptBlock()
            if (mem.isNotEmpty()) appendLine(mem)
        }.trim()
    }

    private fun parseAndExecuteActionTags(context: Context, prefs: ToofanPrefs, aiReply: String): BrainResult {
        val tagRegex = Regex("\\[ACTION:([A-Z_]+)(?:\\|([^\\]]*))?\\]")
        val match = tagRegex.find(aiReply)
        val cleanText = aiReply.replace(tagRegex, "").replace("**", "").replace("##", "").trim()
        if (match == null) return BrainResult(cleanText)

        val action = match.groupValues[1].trim()
        val payload = match.groupValues.getOrNull(2)?.trim() ?: ""
        val parts = payload.split("|").map { it.trim() }

        val actionResult: BrainResult? = when (action) {
            "CALL" -> if (parts.isNotEmpty() && parts[0].isNotEmpty()) executeCallByName(context, prefs, parts[0]) else null
            "SAVE_CONTACT" -> if (parts.size >= 2) executeSaveContact(context, prefs, parts[0], parts[1]) else null
            "WHATSAPP" -> if (parts.isNotEmpty() && parts[0].isNotEmpty()) executeWhatsApp(context, prefs, parts[0], parts.getOrNull(1) ?: "") else null
            "SMS" -> if (parts.isNotEmpty() && parts[0].isNotEmpty()) executeSms(context, prefs, parts[0], parts.getOrNull(1) ?: "") else null
            "NAVIGATE" -> if (parts.isNotEmpty() && parts[0].isNotEmpty()) executeNavigation(context, parts[0]) else null
            "PLAY_MUSIC" -> if (parts.isNotEmpty() && parts[0].isNotEmpty()) executePlayMusic(context, parts[0]) else null
            "OPEN_APP" -> if (parts.isNotEmpty() && parts[0].isNotEmpty()) openAppByQuery(context, parts[0]) else null
            "BRIGHTNESS" -> parts.firstOrNull()?.toIntOrNull()?.let { executeBrightness(context, it) }
            "TORCH" -> executeTorch(context, parts.firstOrNull()?.equals("on", true) == true)
            "VISION" -> BrainResult("Camera Vision khol raha hoon.", "👁 Opening Camera Vision", triggerVisionPrompt = payload)
            "VOICE_MALE" -> { prefs.voiceGender = "male"; BrainResult("Madhur male voice set kar di hai.", "🎙 Voice → Madhur (Male HD)", voiceChanged = true) }
            "VOICE_FEMALE" -> { prefs.voiceGender = "female"; BrainResult("Swara female voice set kar di hai.", "🎙 Voice → Swara (Female HD)", voiceChanged = true) }
            "REMEMBER" -> { if (payload.isNotEmpty()) prefs.addMemory(payload); BrainResult("Maine yaad rakh liya hai.", "🧠 Memory Saved") }
            else -> null
        }

        return if (actionResult != null) {
            val spoken = if (actionResult.actionBadge?.startsWith("🔒") == true || cleanText.isEmpty()) actionResult.spokenText else cleanText
            BrainResult(spoken, actionResult.actionBadge, actionResult.voiceChanged, actionResult.pauseMic, actionResult.triggerVisionPrompt)
        } else BrainResult(cleanText)
    }

    private fun callGemini(apiKey: String, systemPrompt: String, history: List<Pair<String, String>>, userMsg: String): String? {
        val candidates = ArrayList<String>()
        lastWorkingGeminiModel?.let { candidates.add(it) }
        listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemini-2.0-flash").forEach { if (!candidates.contains(it)) candidates.add(it) }

        for (model in candidates) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 6000
                    readTimeout = 12000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                val contents = JSONArray()
                for ((role, msg) in history.takeLast(MAX_HISTORY)) {
                    contents.put(JSONObject().apply {
                        put("role", if (role == "user") "user" else "model")
                        put("parts", JSONArray().put(JSONObject().put("text", msg)))
                    })
                }
                contents.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", userMsg)))
                })
                val body = JSONObject().apply {
                    put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                    put("contents", contents)
                }
                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                if (conn.responseCode in 200..299) {
                    val resp = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    val text = JSONObject(resp).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text", "")?.trim()
                    if (!text.isNullOrEmpty()) {
                        lastWorkingGeminiModel = model
                        return text
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun callGroq(apiKey: String, systemPrompt: String, history: List<Pair<String, String>>, userMsg: String): String? {
        for (model in listOf("llama-3.3-70b-versatile", "openai/gpt-oss-20b")) {
            try {
                val url = URL("https://api.groq.com/openai/v1/chat/completions")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 6000
                    readTimeout = 12000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
                val msgs = JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    for ((role, text) in history.takeLast(MAX_HISTORY)) {
                        put(JSONObject().put("role", if (role == "user") "user" else "assistant").put("content", text))
                    }
                    put(JSONObject().put("role", "user").put("content", userMsg))
                }
                val body = JSONObject().apply {
                    put("model", model)
                    put("messages", msgs)
                    put("max_tokens", 900)
                }
                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                if (conn.responseCode in 200..299) {
                    val resp = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    val text = JSONObject(resp).optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content", "")?.trim()
                    if (!text.isNullOrEmpty()) return text
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun callPollinations(systemPrompt: String, userMsg: String): String? {
        return try {
            val prompt = URLEncoder.encode("$systemPrompt\nUser: $userMsg\nToofan:", "UTF-8")
            val conn = (URL("https://text.pollinations.ai/$prompt").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 12000
            }
            if (conn.responseCode in 200..299) BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }.trim().take(2500)
            else null
        } catch (_: Exception) { null }
    }

    private fun loadHistory(context: Context): List<Pair<String, String>> {
        val raw = context.applicationContext.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE).getString(HISTORY_KEY, "[]") ?: "[]"
        val out = ArrayList<Pair<String, String>>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                out.add(obj.optString("r", "user") to obj.optString("t", ""))
            }
        } catch (_: Exception) {}
        return out
    }

    private fun saveHistoryTurn(context: Context, userMsg: String, aiMsg: String) {
        val list = loadHistory(context).toMutableList()
        list.add("user" to userMsg)
        list.add("model" to aiMsg)
        val arr = JSONArray()
        for ((r, t) in list.takeLast(MAX_HISTORY)) arr.put(JSONObject().put("r", r).put("t", t))
        context.applicationContext.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE).edit().putString(HISTORY_KEY, arr.toString()).apply()
    }
}
