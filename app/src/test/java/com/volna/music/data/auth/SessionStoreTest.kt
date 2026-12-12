package com.volna.music.data.auth

import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = ByteArray(32) { it.toByte() }
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun boxRoundTripAndRandomIv() {
        val box = softwareAesBox(key)
        val a = box.encrypt("secret".toByteArray())
        val b = box.encrypt("secret".toByteArray())
        assertFalse(a.contentEquals(b))
        assertArrayEquals("secret".toByteArray(), box.decrypt(a))
    }

    @Test fun storeEncryptsOnDiskAndRestores() {
        val f = File(tmp.root, "s.bin")
        val store = SessionStore(f, softwareAesBox(key), json)
        val s = StoredSession("SAPISID=abc; SID=1", "vd==", "id||", 0, StoredAccount("Имя", "a@b.c", pageId = "123"))
        store.save(s)
        assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("SAPISID"))
        assertEquals(s, SessionStore(f, softwareAesBox(key), json).load())
        store.clear()
        assertNull(store.load())
    }

    @Test fun wrongKeyMeansLoggedOut() {
        val f = File(tmp.root, "s.bin")
        SessionStore(f, softwareAesBox(key), json).save(StoredSession("SAPISID=abc"))
        assertNull(SessionStore(f, softwareAesBox(ByteArray(32) { 7 }), json).load())
        assertTrue(!f.exists())
    }

    @Test fun corruptedBlobIsDeleted() {
        val f = File(tmp.root, "s.bin")
        f.writeBytes(ByteArray(64) { 1 })
        assertNull(SessionStore(f, softwareAesBox(key), json).load())
        assertFalse(f.exists())
    }

    @Test fun transientFailureKeepsFile() {
        val f = File(tmp.root, "s.bin")
        SessionStore(f, softwareAesBox(key), json).save(StoredSession("SAPISID=abc"))
        val flaky = object : SecretBox {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(blob: ByteArray): ByteArray = throw java.security.ProviderException("keystore busy")
        }
        val store = SessionStore(f, flaky, json)
        assertNull(store.load())
        assertTrue(f.exists())
        // позже Keystore отвечает — сессия восстановилась
        assertEquals("SAPISID=abc", SessionStore(f, softwareAesBox(key), json).load()?.cookies)
    }

    @Test fun invalidKeyDeletesFile() {
        val f = File(tmp.root, "s.bin")
        SessionStore(f, softwareAesBox(key), json).save(StoredSession("SAPISID=abc"))
        val lost = object : SecretBox {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(blob: ByteArray): ByteArray = throw java.security.InvalidKeyException("key permanently invalidated")
        }
        assertNull(SessionStore(f, lost, json).load())
        assertFalse(f.exists())
    }
}
