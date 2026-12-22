package au.com.whiterabbit.secretsquirrels.notifications

/** Notification-preview privacy policy shared by settings and future push handling. */
object NotificationPrivacy {
    fun previewLabel(value: String): String = when (value) {
        "full" -> "Full preview"
        "hidden" -> "Hidden"
        else -> "Sender only"
    }
}
