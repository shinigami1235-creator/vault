package com.gideon.vault

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.widget.Toast

/** Sends a copy of a vault file to another app. The file stays in the vault. */
object Sharing {
    fun share(a: Activity, e: Entry) {
        val uri = try {
            VaultProvider.linkFor(e, realName = true)
        } catch (ex: Exception) {
            Toast.makeText(a, "Couldn't share ${e.name}: ${ex.message}", Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType(e.mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(e.name, uri)
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Vault locks while the other app has the screen. That app can read the file until Vault is opened again.
        Vault.leaveFor(Leave.PLAYER) { a.startActivity(chooser) }
    }
}
