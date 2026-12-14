package com.gideon.vault

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Plain-JVM crypto used by the app and by the unit tests. Nothing here touches Android. */
object VaultCrypto {
    private val rng = SecureRandom()
    const val KEY_LEN = 32
    const val NONCE_LEN = 12
    const val TAG_LEN = 16
    const val CHUNK = 64 * 1024

    fun random(n: Int) = ByteArray(n).also { rng.nextBytes(it) }

    fun pbkdf2(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(secret, salt, iterations, KEY_LEN * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Returns nonce + ciphertext + tag. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val nonce = random(NONCE_LEN)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LEN * 8, nonce))
        if (aad != null) c.updateAAD(aad)
        return nonce + c.doFinal(plain)
    }

    /** Throws javax.crypto.AEADBadTagException when the key is wrong or the data was changed. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray? = null): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LEN * 8, sealed, 0, NONCE_LEN))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(sealed, NONCE_LEN, sealed.size - NONCE_LEN)
    }

    // ---- Chunked file format ----
    // header: "GVLT" | version(1) | chunkSize(4) | plainSize(8) | noncePrefix(8) | wrappedFileKey(60)
    // then chunks: AES-GCM(chunk) + tag, nonce = prefix + index, aad = index + lastFlag
    private val MAGIC = byteArrayOf('G'.code.toByte(), 'V'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte())
    private const val WRAPPED_KEY_LEN = NONCE_LEN + KEY_LEN + TAG_LEN
    const val HEADER_LEN = 4 + 1 + 4 + 8 + 8 + WRAPPED_KEY_LEN

    private fun chunkNonce(prefix: ByteArray, index: Int) =
        ByteBuffer.allocate(NONCE_LEN).put(prefix).putInt(index).array()

    private fun chunkAad(index: Int, last: Boolean) =
        ByteBuffer.allocate(5).putInt(index).put(if (last) 1 else 0).array()

    /** Encrypts [input] into [dest] under a fresh file key wrapped by [masterKey]. Returns the plain size. */
    fun encryptStream(masterKey: ByteArray, input: InputStream, dest: File, onProgress: (Long) -> Unit = {}): Long {
        val fileKey = random(KEY_LEN)
        val prefix = random(8)
        val wrapped = seal(masterKey, fileKey, MAGIC)
        val key = SecretKeySpec(fileKey, "AES")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        var total = 0L
        RandomAccessFile(dest, "rw").use { out ->
            out.setLength(0)
            out.write(ByteArray(HEADER_LEN))
            var cur = ByteArray(CHUNK)
            var next = ByteArray(CHUNK)
            var curLen = readFull(input, cur)
            var index = 0
            while (true) {
                val nextLen = if (curLen == CHUNK) readFull(input, next) else 0
                val last = nextLen == 0
                c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_LEN * 8, chunkNonce(prefix, index)))
                c.updateAAD(chunkAad(index, last))
                out.write(c.doFinal(cur, 0, curLen))
                total += curLen
                onProgress(total)
                if (last) break
                val t = cur; cur = next; next = t
                curLen = nextLen
                index++
            }
            val header = ByteBuffer.allocate(HEADER_LEN)
                .put(MAGIC).put(1).putInt(CHUNK).putLong(total).put(prefix).put(wrapped).array()
            out.seek(0)
            out.write(header)
        }
        fileKey.fill(0)
        return total
    }

    private fun readFull(input: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    class Header(val chunkSize: Int, val plainSize: Long, val prefix: ByteArray, val fileKey: ByteArray)

    fun readHeader(masterKey: ByteArray, file: RandomAccessFile): Header {
        val h = ByteArray(HEADER_LEN)
        file.seek(0)
        file.readFully(h)
        val b = ByteBuffer.wrap(h)
        val magic = ByteArray(4).also { b.get(it) }
        require(magic.contentEquals(MAGIC)) { "Not a vault file" }
        require(b.get().toInt() == 1) { "Unknown vault file version" }
        val chunk = b.int
        val size = b.long
        val prefix = ByteArray(8).also { b.get(it) }
        val wrapped = ByteArray(WRAPPED_KEY_LEN).also { b.get(it) }
        return Header(chunk, size, prefix, open(masterKey, wrapped, MAGIC))
    }

    /** Random-access reader over one vault file. Not thread safe; one per open. */
    class Reader(private val file: RandomAccessFile, private val header: Header) : AutoCloseable {
        val size get() = header.plainSize
        private val key = SecretKeySpec(header.fileKey, "AES")
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private val chunkCount = if (header.plainSize == 0L) 1 else ((header.plainSize + header.chunkSize - 1) / header.chunkSize).toInt()
        private var cachedIndex = -1
        private var cached = ByteArray(0)
        private val enc = ByteArray(header.chunkSize + TAG_LEN)

        private fun chunk(index: Int): ByteArray {
            if (index == cachedIndex) return cached
            val plainLen = if (index == chunkCount - 1) (header.plainSize - index.toLong() * header.chunkSize).toInt() else header.chunkSize
            val encLen = plainLen + TAG_LEN
            file.seek(HEADER_LEN + index.toLong() * (header.chunkSize + TAG_LEN))
            file.readFully(enc, 0, encLen)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LEN * 8, chunkNonce(header.prefix, index)))
            cipher.updateAAD(chunkAad(index, index == chunkCount - 1))
            cached = cipher.doFinal(enc, 0, encLen)
            cachedIndex = index
            return cached
        }

        /** Reads up to [len] bytes at [pos]. Returns bytes read, 0 at end of file. */
        fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            if (pos >= header.plainSize || len == 0) return 0
            var done = 0
            var p = pos
            while (done < len && p < header.plainSize) {
                val idx = (p / header.chunkSize).toInt()
                val inChunk = (p % header.chunkSize).toInt()
                val data = chunk(idx)
                val n = minOf(len - done, data.size - inChunk)
                System.arraycopy(data, inChunk, dst, off + done, n)
                done += n
                p += n
            }
            return done
        }

        fun copyTo(out: OutputStream, onProgress: (Long) -> Unit = {}) {
            val buf = ByteArray(header.chunkSize)
            var p = 0L
            while (true) {
                val n = read(p, buf, 0, buf.size)
                if (n == 0) break
                out.write(buf, 0, n)
                p += n
                onProgress(p)
            }
        }

        override fun close() {
            header.fileKey.fill(0)
            file.close()
        }
    }

    fun openReader(masterKey: ByteArray, f: File): Reader {
        val raf = RandomAccessFile(f, "r")
        try {
            return Reader(raf, readHeader(masterKey, raf))
        } catch (e: Exception) {
            raf.close()
            throw e
        }
    }
}
