package com.nimdroid.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import java.util.Locale

/**
 * Parses a short transcript into an instant local action so the agent does not
 * have to wait for NVIDIA ASR + a screenshot + the vision model. Returns null
 * when the transcript is not a recognised fast command.
 */
object FastCommandParser {

    sealed class Command {
        data class OpenApp(val packageName: String, val label: String) : Command()
        object Back : Command()
        object Home : Command()
        object Notifications : Command()
        object VolumeUp : Command()
        object VolumeDown : Command()
    }

    private val TRIGGERS = setOf(
        "افتح", "شغل", "open", "ouvre", "lance", "start", "launch"
    )

    private val APP_ALIASES = mapOf(
        "camera" to listOf("camera", "cam", "كاميرا", "الكاميرا"),
        "whatsapp" to listOf("whatsapp", "واتساب", "واتس"),
        "youtube" to listOf("youtube", "يوتيوب"),
        "facebook" to listOf("facebook", "فيسبوك"),
        "instagram" to listOf("instagram", "انستغرام", "انستا"),
        "chrome" to listOf("chrome", "كروم"),
        "settings" to listOf("settings", "الاعدادات", "الإعدادات", "اعدادات"),
        "phone" to listOf("phone", "الهاتف", "هاتف", "dialer", "dial"),
        "messages" to listOf("messages", "الرسائل", "رسائل", "sms"),
        "gallery" to listOf("gallery", "المعرض", "معرض", "photos"),
        "maps" to listOf("maps", "الخرائط", "خرائط", "map")
    )

    fun parse(transcript: String, context: Context): Command? {
        val norm = normalize(transcript)
        if (norm.isBlank()) return null

        // Simple control commands.
        if (containsAny(norm, listOf("back", "رجوع", "retour", "عودة"))) return Command.Back
        if (containsAny(norm, listOf("home", "الرئيسية", "الصفحة الرئيسية", "accueil", "main"))) {
            if (norm.contains("app") || norm.contains("تطبيق")) {
                // treat "home" only as the home button when not "open home app"
            }
            if (!norm.contains("open") && !norm.contains("افتح") && !norm.contains("شغل") && !norm.contains("ouvre")) {
                return Command.Home
            }
        }
        if (containsAny(norm, listOf("notifications", "الإشعارات", "الاشعارات", "notification"))) return Command.Notifications
        if (containsAny(norm, listOf("volume up", "رفع الصوت", "زيادة الصوت", "augmenter"))) return Command.VolumeUp
        if (containsAny(norm, listOf("volume down", "خفض الصوت", "تنقيص الصوت", "diminuer"))) return Command.VolumeDown

        // Open app.
        val hasTrigger = TRIGGERS.any { norm.contains(it) }
        if (!hasTrigger) return null

        // Extract the app name part.
        var name = norm
        for (t in TRIGGERS) name = name.replace(t, " ")
        for (w in listOf("تطبيق", "app", "التطبيق", "ال", "le", "la", "l", "the")) {
            // remove whole words only
            name = name.replace(Regex("\\b${Regex.escape(w)}\\b"), " ")
        }
        name = name.trim().replace(Regex("\\s+"), " ")
        if (name.isBlank()) return null

        // Alias handling.
        for ((target, aliases) in APP_ALIASES) {
            if (aliases.any { a -> name.contains(normalize(a)) }) {
                val pkg = findAppPackage(context, target)
                if (pkg != null) return Command.OpenApp(pkg, target)
                // Fall back to intent-based launch for camera.
                if (target == "camera") {
                    return Command.OpenApp("__camera_intent__", "camera")
                }
            }
        }

        // Generic label match.
        val pkg = findAppByLabel(context, name)
        if (pkg != null) return Command.OpenApp(pkg.first, pkg.second)
        return null
    }

    private fun findAppPackage(context: Context, alias: String): String? {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val searchTerms = when (alias) {
            "camera" -> listOf("camera", "cam")
            "settings" -> listOf("settings", "إعدادات", "اعدادات")
            "phone" -> listOf("phone", "dialer", "هاتف")
            "messages" -> listOf("message", "sms", "رسائل", "رسالة")
            "gallery" -> listOf("gallery", "photos", "معرض")
            "maps" -> listOf("maps", "map", "خرائط")
            else -> listOf(alias)
        }
        for (ri in apps) {
            val label = normalize(ri.loadLabel(pm).toString())
            val pkg = ri.activityInfo.packageName.lowercase(Locale.ROOT)
            if (searchTerms.any { term -> label.contains(normalize(term)) || pkg.contains(normalize(term)) }) {
                return ri.activityInfo.packageName
            }
        }
        return null
    }

    private fun findAppByLabel(context: Context, name: String): Pair<String, String>? {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val nName = normalize(name)
        // exact / contains / prefix scoring
        var best: Triple<String, String, Int>? = null // pkg, label, score
        for (ri in apps) {
            val label = ri.loadLabel(pm).toString()
            val nLabel = normalize(label)
            var score = 0
            if (nLabel == nName) score = 100
            else if (nLabel.contains(nName)) score = 80
            else if (nName.contains(nLabel) && nLabel.length >= 3) score = 70
            else if (nLabel.startsWith(nName) || nName.startsWith(nLabel)) score = 60
            else if (nName.split(" ").any { w -> w.length >= 3 && nLabel.contains(w) }) score = 40
            if (score > (best?.third ?: 0)) {
                best = Triple(ri.activityInfo.packageName, label, score)
            }
        }
        return if (best != null && (best.third ?: 0) >= 40) best.first to best.second else null
    }

    fun normalize(s: String): String {
        var t = s.lowercase(Locale.ROOT)
        // Remove Arabic diacritics (tashkeel).
        t = t.replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
        // Collapse whitespace.
        t = t.replace(Regex("\\s+"), " ").trim()
        return t
    }

    private fun containsAny(text: String, words: List<String>): Boolean {
        return words.any { w -> text.contains(normalize(w)) }
    }

    fun isCompleteOpenAppPhrase(text: String): Boolean {
        val norm = normalize(text)
        if (!TRIGGERS.any { norm.contains(it) }) return false
        // Must contain an app name or alias after trigger.
        val name = extractName(norm)
        if (name.isBlank()) return false
        return true
    }

    private fun extractName(norm: String): String {
        var name = norm
        for (t in TRIGGERS) name = name.replace(t, " ")
        for (w in listOf("تطبيق", "app", "التطبيق", "ال", "le", "la", "l", "the")) {
            name = name.replace(Regex("\\b${Regex.escape(w)}\\b"), " ")
        }
        return name.trim().replace(Regex("\\s+"), " ")
    }
}
