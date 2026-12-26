package com.gideon.vault

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher

/** [origin] is the folder the file came from, such as "DCIM/Camera/", and [taken] its original date in ms. Both are unknown for files added before 1.6. */
class Entry(val id: String, var name: String, val mime: String, val size: Long, val added: Long, val origin: String? = null, val taken: Long = 0) {
    val kind: String get() = when {
        mime.startsWith("video/") -> "Videos"
        mime.startsWith("image/") -> "Photos"
        mime.startsWith("audio/") -> "Audio"
        mime == "application/pdf" || mime.startsWith("text/") || mime.contains("document") ||
            mime.contains("msword") || mime.contains("sheet") || mime.contains("excel") ||
            mime.contains("presentation") || mime.contains("powerpoint") -> "Documents"
        else -> "Other"
    }
    val badge: String get() {
        val ext = name.substringAfterLast('.', "").uppercase()
        return if (ext.length in 1..4) ext else kind.take(3).uppercase()
    }
}

class LockedOut(val waitMs: Long) : Exception()

/** Why the app is about to leave the screen. */
enum class Leave { NONE, PICKER, PLAYER }

object Vault {
    private const val PATTERN_ITER = 150_000
    private const val PASSWORD_ITER = 300_000
    private const val FREE_TRIES = 5
    /** A file picker or settings screen opened from the vault may stay open this long without locking it. */
    private const val PICKER_GRACE_MS = 10 * 60_000L

    private lateinit var app: Context
    private lateinit var files: File
    private lateinit var configFile: File
    private lateinit var indexFile: File
    private var config = JSONObject()

    @Volatile var masterKey: ByteArray? = null
        private set
    val entries = mutableListOf<Entry>()
    var backgroundSince = 0L
    @Volatile var leaving = Leave.NONE

    fun init(ctx: Context) {
        app = ctx.applicationContext
        files = File(ctx.filesDir, "vault").apply { mkdirs() }
        configFile = File(ctx.filesDir, "config.json")
        indexFile = File(ctx.filesDir, "index.bin")
        config = if (configFile.exists()) JSONObject(configFile.readText()) else JSONObject()
    }

    val isSetUp get() = config.has("patternBlob")
    val isUnlocked get() = masterKey != null
    val bioEnabled get() = config.has("bioBlob")

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private fun saveConfig() {
        val tmp = File(configFile.path + ".tmp")
        tmp.writeText(config.toString())
        tmp.renameTo(configFile)
    }

    private fun patternSecret(dots: List<Int>) = ("pattern:" + dots.joinToString("-")).toCharArray()

    // ---- setup and unlock ----

    fun setUp(pattern: List<Int>, password: CharArray) {
        val mk = VaultCrypto.random(VaultCrypto.KEY_LEN)
        masterKey = mk
        writePattern(pattern)
        writePassword(password)
        entries.clear()
        saveIndex()
    }

    fun writePattern(pattern: List<Int>) {
        val mk = masterKey ?: error("locked")
        val salt = VaultCrypto.random(16)
        val k = VaultCrypto.pbkdf2(patternSecret(pattern), salt, PATTERN_ITER)
        val inner = VaultCrypto.seal(k, mk)
        k.fill(0)
        config.put("patternSalt", b64(salt))
        config.put("patternBlob", b64(Keys.wrapDevice(inner)))
        saveConfig()
    }

    fun writePassword(password: CharArray) {
        val mk = masterKey ?: error("locked")
        val salt = VaultCrypto.random(16)
        val k = VaultCrypto.pbkdf2(password, salt, PASSWORD_ITER)
        config.put("passwordSalt", b64(salt))
        config.put("passwordBlob", b64(VaultCrypto.seal(k, mk)))
        k.fill(0)
        saveConfig()
    }

    /** Milliseconds left before another try is allowed, or 0. */
    fun lockoutLeft(): Long = maxOf(0L, config.optLong("lockUntil", 0) - System.currentTimeMillis())

    fun triesLeft(): Int = maxOf(0, FREE_TRIES - config.optInt("fails", 0))

    private fun failed() {
        val fails = config.optInt("fails", 0) + 1
        config.put("fails", fails)
        if (fails >= FREE_TRIES) {
            val wait = minOf(30_000L shl minOf(fails - FREE_TRIES, 5), 15 * 60_000L)
            config.put("lockUntil", System.currentTimeMillis() + wait)
        }
        saveConfig()
    }

    private fun succeeded(mk: ByteArray) {
        config.put("fails", 0)
        config.remove("lockUntil")
        saveConfig()
        masterKey = mk
        loadIndex()
    }

    /** Runs on a background thread. Returns false for a wrong pattern. */
    fun unlockWithPattern(pattern: List<Int>): Boolean {
        val left = lockoutLeft()
        if (left > 0) throw LockedOut(left)
        val inner = Keys.unwrapDevice(unb64(config.getString("patternBlob")))
        val k = VaultCrypto.pbkdf2(patternSecret(pattern), unb64(config.getString("patternSalt")), PATTERN_ITER)
        return try {
            succeeded(VaultCrypto.open(k, inner)); true
        } catch (e: AEADBadTagException) {
            failed(); false
        } finally {
            k.fill(0)
        }
    }

    fun unlockWithPassword(password: CharArray): Boolean {
        val left = lockoutLeft()
        if (left > 0) throw LockedOut(left)
        val k = VaultCrypto.pbkdf2(password, unb64(config.getString("passwordSalt")), PASSWORD_ITER)
        return try {
            succeeded(VaultCrypto.open(k, unb64(config.getString("passwordBlob")))); true
        } catch (e: AEADBadTagException) {
            failed(); false
        } finally {
            k.fill(0)
        }
    }

    fun bioIv(): ByteArray = unb64(config.getString("bioIv"))

    fun unlockWithBio(cipher: Cipher) {
        succeeded(cipher.doFinal(unb64(config.getString("bioBlob"))))
    }

    fun enableBio(cipher: Cipher) {
        val mk = masterKey ?: error("locked")
        config.put("bioBlob", b64(cipher.doFinal(mk)))
        config.put("bioIv", b64(cipher.iv))
        saveConfig()
    }

    fun disableBio() {
        Keys.deleteBio()
        config.remove("bioBlob")
        config.remove("bioIv")
        saveConfig()
    }

    fun lock() {
        masterKey?.fill(0)
        masterKey = null
        entries.clear()
    }

    /** Runs [start] with the reason the app is leaving the screen, so a picker coming back doesn't lock it. */
    fun leaveFor(why: Leave, start: () -> Unit) {
        leaving = why
        try { start() } catch (e: Exception) { leaving = Leave.NONE; throw e }
    }

    /**
     * Called when no vault screen is showing any more. Minimizing or turning the screen off locks at once and stops
     * players from opening the files again. Handing a file to a player locks too while the player keeps that file.
     */
    fun onBackground(ctx: Context) {
        when (leaving) {
            Leave.PICKER -> backgroundSince = SystemClock.elapsedRealtime()
            Leave.PLAYER -> lock()
            Leave.NONE -> { lock(); VaultProvider.revokeAll(ctx) }
        }
    }

    /** Called when the app comes back to the screen. */
    fun checkAutoLock() {
        if (backgroundSince != 0L && SystemClock.elapsedRealtime() - backgroundSince > PICKER_GRACE_MS) lock()
        backgroundSince = 0L
        // an outside app that was given a file loses it once Vault is back on screen
        if (leaving == Leave.PLAYER) VaultProvider.revokeAll(app)
        leaving = Leave.NONE
    }

    // ---- files ----

    private fun loadIndex() {
        entries.clear()
        if (!indexFile.exists()) return
        val json = JSONArray(String(VaultCrypto.open(masterKey!!, indexFile.readBytes(), "index".toByteArray())))
        for (i in 0 until json.length()) {
            val o = json.getJSONObject(i)
            entries += Entry(o.getString("id"), o.getString("name"), o.getString("mime"), o.getLong("size"), o.getLong("added"),
                o.optString("origin").ifEmpty { null }, o.optLong("taken", 0))
        }
    }

    @Synchronized fun saveIndex() {
        val json = JSONArray()
        for (e in entries) json.put(JSONObject().put("id", e.id).put("name", e.name).put("mime", e.mime).put("size", e.size).put("added", e.added)
            .apply { e.origin?.let { put("origin", it) }; if (e.taken > 0) put("taken", e.taken) })
        val tmp = File(indexFile.path + ".tmp")
        tmp.writeBytes(VaultCrypto.seal(masterKey ?: error("locked"), json.toString().toByteArray(), "index".toByteArray()))
        tmp.renameTo(indexFile)
    }

    fun fileFor(e: Entry) = File(files, e.id + ".v")

    fun nameAndMime(ctx: Context, uri: Uri): Pair<String, String> {
        var name: String? = null
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0)
        }
        val n = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        val ext = n.substringAfterLast('.', "").lowercase()
        val mime = ctx.contentResolver.getType(uri)?.takeIf { it != "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        return n to mime
    }

    /** Encrypts one file into the vault. Runs on a background thread. */
    fun import(ctx: Context, uri: Uri, onProgress: (Long) -> Unit): Entry {
        val (name, mime) = nameAndMime(ctx, uri)
        val (origin, taken) = runCatching { Restore.originOf(ctx, uri) }.getOrDefault(null to 0L)
        val id = UUID.randomUUID().toString().replace("-", "")
        val tmp = File(files, "$id.tmp")
        val size = try {
            ctx.contentResolver.openInputStream(uri)!!.use { VaultCrypto.encryptStream(masterKey ?: error("locked"), it, tmp, onProgress) }
        } catch (e: Exception) {
            tmp.delete(); throw e
        }
        val e = Entry(id, name, mime, size, System.currentTimeMillis(), origin, taken)
        tmp.renameTo(fileFor(e))
        synchronized(entries) { entries.add(0, e) }
        saveIndex()
        return e
    }

    fun delete(e: Entry) {
        fileFor(e).delete()
        entries.remove(e)
        saveIndex()
    }

    fun rename(e: Entry, name: String) {
        e.name = name
        saveIndex()
    }

    fun reader(e: Entry) = VaultCrypto.openReader(masterKey ?: error("locked"), fileFor(e))

    /** Remove leftovers from an import that was cut off. */
    fun cleanTemp() {
        files.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
    }
}
