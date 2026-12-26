package com.gideon.vault

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Hands one vault file to a player through a link that only that player is allowed to read.
 * The file is decrypted while the player reads it, so no unlocked copy is written to storage.
 */
class VaultProvider : ContentProvider() {

    private class Share(val file: File, val header: VaultCrypto.Header, val mime: String, val shownName: String, val created: Long)

    companion object {
        const val AUTHORITY = "com.gideon.vault.files"
        private const val LIFETIME_MS = 3 * 60 * 60 * 1000L
        private val shares = HashMap<String, Share>()
        private val thread by lazy { HandlerThread("vault-reads").apply { start() } }

        /** Neutral name shown to the player, so its history doesn't show the real file name. */
        private fun shownName(e: Entry): String {
            val ext = e.name.substringAfterLast('.', "").lowercase().ifEmpty {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(e.mime) ?: "bin"
            }
            val word = when (e.kind) { "Videos" -> "Video"; "Photos" -> "Photo"; "Audio" -> "Audio"; "Documents" -> "Document"; else -> "File" }
            return "$word.$ext"
        }

        /** Must be called while the vault is unlocked. A share keeps the real name, an opened file shows a neutral one. */
        fun linkFor(e: Entry, realName: Boolean = false): Uri {
            val raf = RandomAccessFile(Vault.fileFor(e), "r")
            val header = raf.use { VaultCrypto.readHeader(Vault.masterKey ?: error("locked"), it) }
            val token = UUID.randomUUID().toString().replace("-", "")
            val name = if (realName) e.name else shownName(e)
            synchronized(shares) {
                prune()
                shares[token] = Share(Vault.fileFor(e), header, e.mime, name, SystemClock.elapsedRealtime())
            }
            return Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(token).appendPath(name).build()
        }

        private fun prune() {
            val now = SystemClock.elapsedRealtime()
            shares.entries.removeAll { now - it.value.created > LIFETIME_MS }
        }

        /** Stops every player from opening links it was given. */
        fun revokeAll(ctx: Context) {
            synchronized(shares) {
                for ((token, s) in shares) {
                    ctx.revokeUriPermission(Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(token).appendPath(s.shownName).build(),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    s.header.fileKey.fill(0)
                }
                shares.clear()
            }
        }
    }

    private fun share(uri: Uri): Share {
        val token = uri.pathSegments.firstOrNull() ?: throw FileNotFoundException()
        return synchronized(shares) { prune(); shares[token] } ?: throw FileNotFoundException("Link expired")
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = runCatching { share(uri).mime }.getOrNull()

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val s = share(uri)
        val cols = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map { if (it == OpenableColumns.SIZE) s.header.plainSize else s.shownName })
        return c
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        val s = share(uri)
        val keyCopy = s.header.fileKey.copyOf()
        val reader = VaultCrypto.Reader(RandomAccessFile(s.file, "r"),
            VaultCrypto.Header(s.header.chunkSize, s.header.plainSize, s.header.prefix, keyCopy))
        val sm = context!!.getSystemService(StorageManager::class.java)
        return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = reader.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                reader.read(offset, data, 0, size)
            } catch (e: Exception) {
                throw ErrnoException("onRead", OsConstants.EIO)
            }
            override fun onRelease() = reader.close()
        }, Handler(thread.looper))
    }

    override fun insert(uri: Uri, values: ContentValues?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = throw UnsupportedOperationException()
}
