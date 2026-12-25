package au.com.whiterabbit.secretsquirrels.privacy

import android.app.AlertDialog
import android.content.Intent
import androidx.core.net.toUri
import au.com.whiterabbit.secretsquirrels.MainActivity
import au.com.whiterabbit.secretsquirrels.ui.Ui

internal fun MainActivity.openPolicyUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (e: Exception) {
            Ui.toast(this, url)
        }
    }

internal fun MainActivity.showPolicyDialog(title: String, message: String, url: String) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message + "\n\n" + url)
            .setPositiveButton("Open on secret.comsend.com.au") { _, _ -> openPolicyUrl(url) }
            .setNegativeButton("Close", null)
            .create()
        Ui.secureDialog(this, dialog)
    }
