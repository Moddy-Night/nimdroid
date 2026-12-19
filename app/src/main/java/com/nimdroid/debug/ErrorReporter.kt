package com.nimdroid.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import com.nimdroid.BuildConfig
import com.nimdroid.agent.AgentBus

/** Keeps the last few on-device error reports and builds a shareable plain-text report. */
object ErrorReporter {

    data class Report(
        val time: Long,
        val title: String,
        val message: String,
        val stackTrace: String?
    )

    private const val MAX_REPORTS = 5
    private val reports = mutableListOf<Report>()

    private val _latest = kotlinx.coroutines.flow.MutableStateFlow<Report?>(null)
    val latest: kotlinx.coroutines.flow.StateFlow<Report?> = _latest

    private val _all = kotlinx.coroutines.flow.MutableStateFlow<List<Report>>(emptyList())
    val all: kotlinx.coroutines.flow.StateFlow<List<Report>> = _all

    fun record(title: String, message: String, throwable: Throwable? = null) {
        val r = Report(System.currentTimeMillis(), title, message, throwable?.stackTraceToString())
        synchronized(reports) {
            reports.add(r)
            while (reports.size > MAX_REPORTS) reports.removeAt(0)
        }
        _latest.value = r
        _all.value = reports.toList()
        AgentBus.addLog("$title: ${message.take(120)}")
    }

    fun buildText(context: Context, report: Report? = _latest.value): String {
        val r = report ?: return "No error report available."
        val sb = StringBuilder()
        sb.append("Nimdroid error report\n")
        sb.append("App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
        sb.append("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
        sb.append("Device: ${Build.MANUFACTURER} ${Build.MODEL}\n")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        sb.append("Time: ${fmt.format(java.util.Date(r.time))}\n")
        sb.append("Title: ${r.title}\n")
        sb.append("Message: ${r.message}\n")
        if (!r.stackTrace.isNullOrBlank()) {
            sb.append("\nStack trace:\n${r.stackTrace}\n")
        }
        sb.append("\nActivity log (last 50 lines):\n")
        AgentBus.log.value.takeLast(50).forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    fun copyToClipboard(context: Context, report: Report? = _latest.value) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Nimdroid error report", buildText(context, report)))
    }

    fun share(context: Context, report: Report? = _latest.value) {
        val text = buildText(context, report)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, "Nimdroid error report")
        }
        context.startActivity(Intent.createChooser(intent, "Share error report"))
    }
}
