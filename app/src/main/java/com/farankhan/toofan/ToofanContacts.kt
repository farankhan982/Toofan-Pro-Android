package com.farankhan.toofan

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * 100% On-Device Privacy-First Indian Contact Engine.
 * Phonebook contacts are ONLY read and matched locally in RAM;
 * they are NEVER transmitted to Gemini, Groq, or any external server.
 */
object ToofanContacts {

    data class ContactEntry(
        val displayName: String,
        val phoneNumber: String,
        val source: String // "phone" or "backup"
    )

    sealed class LookupResult {
        data class Found(val contact: ContactEntry, val confidence: Double) : LookupResult()
        data class NotFound(val query: String, val scannedCount: Int) : LookupResult()
        object PermissionDenied : LookupResult()
    }

    sealed class SaveResult {
        data class SavedToPhonebook(val name: String, val number: String) : SaveResult()
        data class SavedBackupOnly(val name: String, val number: String, val reason: String) : SaveResult()
        data class InvalidInput(val reason: String) : SaveResult()
    }

    fun hasReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasWritePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasCallPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun getPhonebookCount(context: Context): Int {
        if (!hasReadPermission(context)) return -1
        return loadPhonebookContacts(context).size
    }

    fun loadAllContacts(context: Context, prefs: ToofanPrefs): List<ContactEntry> {
        val combined = ArrayList<ContactEntry>()
        val seen = HashSet<String>()

        if (hasReadPermission(context)) {
            for (c in loadPhonebookContacts(context)) {
                val key = "${c.displayName.lowercase(Locale.ROOT)}|${cleanDialNumber(c.phoneNumber)}"
                if (seen.add(key)) combined.add(c)
            }
        }

        for ((name, num) in prefs.getContacts()) {
            val key = "${name.lowercase(Locale.ROOT)}|${cleanDialNumber(num)}"
            if (seen.add(key)) {
                combined.add(ContactEntry(name, num, "backup"))
            }
        }
        return combined
    }

    private fun loadPhonebookContacts(context: Context): List<ContactEntry> {
        val list = ArrayList<ContactEntry>()
        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim() ?: "" else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx)?.trim() ?: "" else ""
                    if (name.isNotEmpty() && num.isNotEmpty()) {
                        list.add(ContactEntry(name, num, "phone"))
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        return list
    }

    fun findContact(context: Context, prefs: ToofanPrefs, rawQuery: String): LookupResult {
        val cleanedQuery = stripCommandFillers(devanagariToRoman(rawQuery))
        if (cleanedQuery.isBlank()) {
            return LookupResult.NotFound(rawQuery, 0)
        }

        val hasRead = hasReadPermission(context)
        val allContacts = loadAllContacts(context, prefs)
        if (!hasRead && allContacts.isEmpty()) {
            return LookupResult.PermissionDenied
        }

        val qLower = cleanedQuery.lowercase(Locale.ROOT).trim()
        val qPhonetic = indianPhonetic(qLower)
        val qAliases = expandRelationAliases(qLower)

        var bestMatch: ContactEntry? = null
        var bestScore = 0.0

        for (contact in allContacts) {
            val cName = devanagariToRoman(contact.displayName).lowercase(Locale.ROOT).trim()
            val cClean = stripNonAlnum(cName)
            val qClean = stripNonAlnum(qLower)

            var score = 0.0

            // Layer 1: Exact & case-insensitive match
            if (cClean == qClean && qClean.isNotEmpty()) {
                score = 1.0
            } else if (cClean.startsWith(qClean) && qClean.length >= 2) {
                score = 0.94
            } else if (cClean.contains(qClean) && qClean.length >= 3) {
                score = 0.90
            } else if (qClean.contains(cClean) && cClean.length >= 3) {
                score = 0.87
            }

            // Layer 2: Relation aliases (Mummy/Mom/Maa/Ammi, Papa/Dad/Abbu, etc.)
            if (score < 0.92 && qAliases.isNotEmpty()) {
                val cTokens = cClean.split(" ").filter { it.isNotBlank() }
                for (alias in qAliases) {
                    if (cClean == alias || cTokens.any { it == alias }) {
                        score = max(score, 0.93)
                    }
                }
            }

            // Layer 3: Indian Phonetic & Token Matching
            if (score < 0.88) {
                val cPhonetic = indianPhonetic(cClean)
                if (cPhonetic == qPhonetic && qPhonetic.length >= 2) {
                    score = max(score, 0.89)
                } else if (cPhonetic.contains(qPhonetic) && qPhonetic.length >= 3) {
                    score = max(score, 0.84)
                }

                // Multi-word token match (e.g. "shoban khan" vs "shoban" or "khan")
                val qTokens = qClean.split(" ").filter { it.length >= 2 }
                val cTokens = cClean.split(" ").filter { it.length >= 2 }
                if (qTokens.isNotEmpty() && cTokens.isNotEmpty()) {
                    var matchedSum = 0.0
                    for (qt in qTokens) {
                        var tokenBest = 0.0
                        val qtPh = indianPhonetic(qt)
                        for (ct in cTokens) {
                            val ctPh = indianPhonetic(ct)
                            val sim = max(
                                levenshteinSimilarity(qt, ct),
                                levenshteinSimilarity(qtPh, ctPh)
                            )
                            if (sim > tokenBest) tokenBest = sim
                        }
                        matchedSum += tokenBest
                    }
                    val avgTokenScore = matchedSum / qTokens.size
                    if (avgTokenScore >= 0.78) {
                        score = max(score, avgTokenScore * 0.92)
                    }
                }
            }

            // Layer 4: Full-string Levenshtein similarity
            if (score < 0.75) {
                val fullSim = max(
                    levenshteinSimilarity(qClean, cClean),
                    levenshteinSimilarity(qPhonetic, indianPhonetic(cClean))
                )
                score = max(score, fullSim)
            }

            if (score > bestScore) {
                bestScore = score
                bestMatch = contact
            }
        }

        return if (bestMatch != null && bestScore >= 0.72) {
            LookupResult.Found(bestMatch, bestScore)
        } else if (!hasRead) {
            LookupResult.PermissionDenied
        } else {
            LookupResult.NotFound(cleanedQuery, allContacts.size)
        }
    }

    fun saveContactToPhone(
        context: Context,
        prefs: ToofanPrefs,
        rawName: String,
        rawNumber: String
    ): SaveResult {
        val cleanName = rawName.trim().replace(Regex("\\s+"), " ")
        val cleanNum = cleanDialNumber(rawNumber)
        if (cleanName.length < 2) {
            return SaveResult.InvalidInput("Naam sahi se samajh nahi aaya.")
        }
        val digitsOnly = cleanNum.filter { it.isDigit() }
        if (digitsOnly.length < 7) {
            return SaveResult.InvalidInput("Phone number kam se kam 7 digits ka hona chahiye.")
        }

        // Always save to local backup first so calling works immediately
        prefs.saveContact(cleanName, cleanNum)

        if (!hasWritePermission(context)) {
            return SaveResult.SavedBackupOnly(
                cleanName,
                cleanNum,
                "Contacts Write permission off thi, isliye Toofan backup me save kiya hai."
            )
        }

        return try {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, cleanName)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, cleanNum)
                    .withValue(
                        ContactsContract.CommonDataKinds.Phone.TYPE,
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    )
                    .build()
            )
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            SaveResult.SavedToPhonebook(cleanName, cleanNum)
        } catch (e: Exception) {
            SaveResult.SavedBackupOnly(cleanName, cleanNum, "Phonebook error (${e.message}), backup me save kar diya.")
        }
    }

    fun cleanDialNumber(raw: String): String {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (hasPlus) "+$digits" else digits
    }

    fun formatForWhatsApp(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.length == 10 -> "91$digits"
            digits.startsWith("0") && digits.length == 11 -> "91${digits.drop(1)}"
            else -> digits
        }
    }

    private fun stripCommandFillers(input: String): String {
        var s = input.lowercase(Locale.ROOT)
        val fillers = listOf(
            "please", "plz", "toofan", "tufan", "ko", "ka", "ke", "ki", "pe", "par",
            "phone", "call", "lagao", "laga", "milao", "mila", "karo", "kar", "kro",
            "kr", "do", "de", "dena", "number", "no", "dial", "ring", "to", "bhai", "ji"
        )
        val tokens = s.replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        val filtered = tokens.filterNot { it in fillers }
        s = if (filtered.isNotEmpty()) filtered.joinToString(" ") else tokens.joinToString(" ")
        return s.trim()
    }

    private fun stripNonAlnum(s: String): String =
        s.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun expandRelationAliases(q: String): List<String> = when (q) {
        "mom", "maa", "ma", "mummy", "mami", "mommy", "ammi", "amma", "mother" ->
            listOf("mom", "maa", "mummy", "mami", "mommy", "ammi", "amma", "mother")
        "dad", "papa", "pappa", "abbu", "abba", "baba", "father", "pitaji" ->
            listOf("dad", "papa", "pappa", "abbu", "abba", "baba", "father", "pitaji")
        "bro", "bhai", "bhaiya", "bhaya", "brother" ->
            listOf("bro", "bhai", "bhaiya", "brother")
        "sis", "didi", "di", "behen", "bahan", "sister" ->
            listOf("sis", "didi", "behen", "sister")
        else -> emptyList()
    }

    private fun indianPhonetic(s: String): String {
        if (s.isEmpty()) return ""
        var out = s.lowercase(Locale.ROOT)
            .replace("ph", "f")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("sh", "s")
            .replace("ch", "c")
            .replace("v", "w")
            .replace("z", "j")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("aa", "a")
            .replace("y", "i")
        // Collapse consecutive duplicate characters
        val sb = StringBuilder()
        var prev = ' '
        for (ch in out) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString().trim()
    }

    private fun levenshteinSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        val dist = levenshteinDistance(a, b)
        return 1.0 - (dist.toDouble() / maxLen.toDouble())
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val dp = IntArray(n + 1) { it }
        for (i in 1..m) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..n) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
                prev = temp
            }
        }
        return dp[n]
    }

    /** Lightweight Devanagari to Roman transliterator for Hindi Speech-to-Text names. */
    fun devanagariToRoman(input: String): String {
        if (input.none { it in 'ऀ'..'ॿ' }) return input
        val map = mapOf(
            'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
            'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au",
            'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'च' to "ch", 'छ' to "chh",
            'ज' to "j", 'झ' to "jh", 'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh",
            'ण' to "n", 'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
            'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
            'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh", 'ष' to "sh",
            'स' to "s", 'ह' to "h",
            'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
            'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
            'ं' to "n", 'ँ' to "n", '्' to ""
        )
        val sb = StringBuilder()
        for (i in input.indices) {
            val ch = input[i]
            val mapped = map[ch]
            if (mapped != null) {
                sb.append(mapped)
                val isConsonant = ch in 'क'..'ह'
                val next = input.getOrNull(i + 1)
                val nextIsMatraOrHalant = next != null && (next in 'ा'..'्' || next == 'ं' || next == 'ँ')
                if (isConsonant && !nextIsMatraOrHalant && next != null && next in 'ऀ'..'ॿ') {
                    sb.append('a')
                }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}
