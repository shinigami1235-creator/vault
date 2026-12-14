package com.gideon.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Random
import javax.crypto.AEADBadTagException

class VaultCryptoTest {
    private val mk = VaultCrypto.random(32)

    private fun roundTrip(size: Int) {
        val data = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }
        val f = File.createTempFile("vault", ".bin")
        assertEquals(size.toLong(), VaultCrypto.encryptStream(mk, ByteArrayInputStream(data), f))
        VaultCrypto.openReader(mk, f).use { r ->
            assertEquals(size.toLong(), r.size)
            val out = ByteArrayOutputStream()
            r.copyTo(out)
            assertArrayEquals(data, out.toByteArray())
            // random seeks, as a video player does
            val rnd = Random(7)
            repeat(200) {
                if (size == 0) return@repeat
                val pos = rnd.nextInt(size)
                val len = 1 + rnd.nextInt(200_000)
                val buf = ByteArray(len)
                val n = r.read(pos.toLong(), buf, 0, len)
                assertEquals(minOf(len, size - pos), n)
                assertArrayEquals(data.copyOfRange(pos, pos + n), buf.copyOf(n))
            }
        }
        f.delete()
    }

    @Test fun empty() = roundTrip(0)
    @Test fun small() = roundTrip(1)
    @Test fun exactChunk() = roundTrip(VaultCrypto.CHUNK)
    @Test fun chunkPlusOne() = roundTrip(VaultCrypto.CHUNK + 1)
    @Test fun large() = roundTrip(VaultCrypto.CHUNK * 37 + 12345)

    @Test fun wrongKeyFails() {
        val f = File.createTempFile("vault", ".bin")
        VaultCrypto.encryptStream(mk, ByteArrayInputStream(ByteArray(1000)), f)
        try {
            VaultCrypto.openReader(VaultCrypto.random(32), f)
            fail("opened with the wrong key")
        } catch (e: AEADBadTagException) {
        }
    }

    @Test fun tamperedChunkFails() {
        val f = File.createTempFile("vault", ".bin")
        VaultCrypto.encryptStream(mk, ByteArrayInputStream(ByteArray(200_000)), f)
        RandomAccessFile(f, "rw").use { it.seek(VaultCrypto.HEADER_LEN + 70_000L); it.write(0x55) }
        VaultCrypto.openReader(mk, f).use { r ->
            try {
                r.read(65_536, ByteArray(10), 0, 10)
                fail("read a changed chunk")
            } catch (e: AEADBadTagException) {
            }
        }
    }

    @Test fun truncationFails() {
        val f = File.createTempFile("vault", ".bin")
        VaultCrypto.encryptStream(mk, ByteArrayInputStream(ByteArray(VaultCrypto.CHUNK * 3)), f)
        // drop the last chunk and claim the file is two chunks long
        RandomAccessFile(f, "rw").use {
            it.setLength(VaultCrypto.HEADER_LEN + 2L * (VaultCrypto.CHUNK + VaultCrypto.TAG_LEN))
            it.seek(9); it.writeLong(VaultCrypto.CHUNK * 2L)
        }
        VaultCrypto.openReader(mk, f).use { r ->
            try {
                r.read(VaultCrypto.CHUNK + 5L, ByteArray(10), 0, 10)
                fail("accepted a cut file")
            } catch (e: AEADBadTagException) {
            }
        }
    }

    @Test fun sealOpen() {
        val k = VaultCrypto.pbkdf2("1235789".toCharArray(), VaultCrypto.random(16), 1000)
        val s = VaultCrypto.seal(k, mk)
        assertArrayEquals(mk, VaultCrypto.open(k, s))
        val wrong = VaultCrypto.pbkdf2("1235780".toCharArray(), VaultCrypto.random(16), 1000)
        try { VaultCrypto.open(wrong, s); fail() } catch (e: AEADBadTagException) {}
    }
}
