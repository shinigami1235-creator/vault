package com.gideon.vault

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore

/** Records where a file came from when it's added, and writes it back there when it's restored. */
object Restore {

    /** The folder, such as "DCIM/Camera/", and the original date in ms (0 when unknown) of a file being added. */
    fun originOf(ctx: Context, uri: Uri): Pair<String?, Long> {
        var media: Uri? = if (uri.authority == MediaStore.AUTHORITY) uri else null
        if (media == null && DocumentsContract.isDocumentUri(ctx, uri)) {
            media = runCatching { MediaStore.getMediaUri(ctx, uri) }.getOrNull()
            if (media == null && uri.authority == "com.android.externalstorage.documents") {
                // document ids look like "primary:Documents/Scans/report.pdf"
                val path = DocumentsContract.getDocumentId(uri).substringAfter(':', "")
                val folder = path.substringBeforeLast('/', "")
                return (if (folder.isEmpty()) null else "$folder/") to 0L
            }
        }
        if (media == null) return null to 0L
        var folder: String? = null
        var taken = 0L
        ctx.contentResolver.query(media, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH).takeIf { it >= 0 }?.let { folder = c.getString(it) }
                c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN).takeIf { it >= 0 }?.let { taken = c.getLong(it) }
                if (taken <= 0) c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED).takeIf { it >= 0 }?.let { taken = c.getLong(it) * 1000 }
            }
        }
        return folder?.ifEmpty { null } to taken
    }

    private fun defaultFolder(e: Entry) = when {
        e.mime.startsWith("image/") -> "Pictures/Restored/"
        e.mime.startsWith("video/") -> "Movies/Restored/"
        e.mime.startsWith("audio/") -> "Music/Restored/"
        else -> "Download/Restored/"
    }

    private fun collection(e: Entry): Uri {
        val vol = MediaStore.VOLUME_EXTERNAL_PRIMARY
        return when {
            e.mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(vol)
            e.mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(vol)
            e.mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(vol)
            else -> MediaStore.Files.getContentUri(vol)
        }
    }

    /** The folder the file will try to go back to. */
    fun target(e: Entry) = e.origin ?: defaultFolder(e)

    /**
     * Writes the file back to its old folder, or to a Restored folder when Android doesn't let apps write there,
     * then removes it from the vault. Runs on a background thread. Returns the folder it went to.
     */
    fun restore(ctx: Context, e: Entry, onProgress: (Long) -> Unit): String {
        val tries = buildList {
            e.origin?.let { add(collection(e) to it); add(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to it) }
            add(collection(e) to defaultFolder(e))
        }
        var last: Exception? = null
        for ((coll, folder) in tries) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, e.name)
                put(MediaStore.MediaColumns.MIME_TYPE, e.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                // keeps a photo or video at its old spot in the gallery's timeline
                if (e.taken > 0 && (e.mime.startsWith("image/") || e.mime.startsWith("video/"))) put(MediaStore.MediaColumns.DATE_TAKEN, e.taken)
            }
            val uri = try {
                ctx.contentResolver.insert(coll, values) ?: continue
            } catch (ex: Exception) {
                last = ex; continue
            }
            try {
                Vault.reader(e).use { r -> ctx.contentResolver.openOutputStream(uri, "w")!!.use { r.copyTo(it, onProgress) } }
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (ex: Exception) {
                runCatching { ctx.contentResolver.delete(uri, null, null) }
                throw ex
            }
            Vault.delete(e)
            return folder
        }
        throw last ?: IllegalStateException("Android refused every folder")
    }
}
