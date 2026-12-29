package au.com.whiterabbit.secretsquirrels.reports

import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.R
import au.com.whiterabbit.secretsquirrels.ReportEntry
import au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge
import org.json.JSONObject

/** What a saved report is up to. Anything else, from older versions, stays on the phone. */
object ReportStatus {
    const val WAITING = "waiting"
    const val SENT = "sent"
    const val LOCAL = "local_only"
}

/** Off until the build carries a report key. See docs/REPORTS.md. */
internal fun MainActivity.canSendReports(): Boolean =
    SecureTextBridge.available && ReportSeal.usable(getString(R.string.report_public_key))

/**
 * Sends any report the person agreed to send that has not gone yet. Called when they press
 * Send, and again whenever the app opens, in case there was no connection.
 */
internal fun MainActivity.sendWaitingReports() {
    val waiting = data.reports.filter { it.status == ReportStatus.WAITING }
    val handle = data.identity.handle
    if (waiting.isEmpty() || handle.isBlank() || !canSendReports()) return
    val key = getString(R.string.report_public_key)
    for (report in waiting) {
        val body = report.toSend(handle)
        io.execute {
            val sealed = runCatching { ReportSeal.seal(key, body) }.getOrNull() ?: return@execute
            if (!SecureTextBridge.sendReport(handle, sealed)) return@execute
            uiHandler.post {
                if (report.status == ReportStatus.WAITING && data.reports.any { it === report }) {
                    report.status = ReportStatus.SENT
                    save()
                }
            }
        }
    }
}

private fun ReportEntry.toSend(from: String): JSONObject = JSONObject()
    .put("about", handle)
    .put("from", from)
    .put("reason", reason)
    .put("description", description)
    .put("reply_email", replyEmail)
    .put("conversation", snapshot)
    .put("written_at", createdAt)
