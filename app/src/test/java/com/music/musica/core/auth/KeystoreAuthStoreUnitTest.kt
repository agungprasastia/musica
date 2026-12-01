package com.music.musica.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.ProviderException
import javax.crypto.AEADBadTagException

class KeystoreAuthStoreUnitTest {

    private class InMemoryStore : AuthKeyValueStore {
        val data = linkedMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun putString(key: String, value: String) {
            data[key] = value
        }
        override fun remove(key: String) {
            data.remove(key)
        }
    }

    private class FakeCrypto(
        var failEncryptWith: Throwable? = null,
        var failDecryptWith: Throwable? = null,
    ) : AuthCryptoEngine {
        var decryptCalls = 0
        override fun encrypt(plainText: String): String {
            failEncryptWith?.let { throw it }
            return "ENC:" + plainText.reversed()
        }

        override fun decrypt(encoded: String): String {
            decryptCalls++
            failDecryptWith?.let { throw it }
            require(encoded.startsWith("ENC:")) { "Invalid blob" }
            return encoded.removePrefix("ENC:").reversed()
        }
    }

    @Test
    fun transientEncryptFailure_doesNotOverwriteValidSessionOrCorruptPersistedBlob() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)

        val original = GoogleSession(cookie = "SAPISID=valid_1; SID=s1")
        assertTrue(store.saveSession(original))
        val persistedBefore = kv.data[KeystoreAuthStore.KEY_SESSION]
        assertNotNull(persistedBefore)

        // Simulate transient Keystore failure while updating session
        crypto.failEncryptWith = ProviderException("Keystore temporarily busy")
        val updated = GoogleSession(cookie = "SAPISID=new_2; SID=s2")
        assertFalse(store.saveSession(updated))

        // Previous valid session and persisted blob remain intact; notice emitted
        assertEquals(original, store.session.value)
        assertEquals(persistedBefore, kv.data[KeystoreAuthStore.KEY_SESSION])
        assertEquals(AuthStoreNotice.SESSION_SAVE_FAILED, store.notice.value)

        // New instance can still decrypt the original valid session
        crypto.failEncryptWith = null
        val reloaded = KeystoreAuthStore(kv, crypto)
        assertEquals(original, reloaded.session.value)
        assertNull(reloaded.notice.value)
    }

    @Test
    fun corruptSessionBlob_reportedOnceAndDeletedSoNextLaunchIsClean() {
        val kv = InMemoryStore()
        kv.putString(KeystoreAuthStore.KEY_SESSION, "ENC:corrupted-ciphertext")
        val crypto = FakeCrypto(failDecryptWith = AEADBadTagException("tag mismatch"))

        val firstLaunch = KeystoreAuthStore(kv, crypto)
        assertNull(firstLaunch.session.value)
        assertEquals(AuthStoreNotice.SESSION_UNREADABLE, firstLaunch.notice.value)
        assertNull(kv.data[KeystoreAuthStore.KEY_SESSION])
        assertEquals(1, crypto.decryptCalls)

        firstLaunch.consumeNotice()
        assertNull(firstLaunch.notice.value)

        // Second launch should not retry decrypt or re-emit notice
        val secondLaunch = KeystoreAuthStore(kv, crypto)
        assertNull(secondLaunch.session.value)
        assertNull(secondLaunch.notice.value)
        assertEquals(1, crypto.decryptCalls)
    }

    @Test
    fun transientDecryptFailure_reportsNoticeWithoutDeletingPersistedBlob() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val writer = KeystoreAuthStore(kv, crypto)
        val expected = GoogleSession(cookie = "SAPISID=keep_me; SID=1")
        assertTrue(writer.saveSession(expected))

        crypto.failDecryptWith = ProviderException("Keystore daemon restarting")
        val failedLaunch = KeystoreAuthStore(kv, crypto)
        assertNull(failedLaunch.session.value)
        assertEquals(AuthStoreNotice.SESSION_UNREADABLE, failedLaunch.notice.value)
        assertNotNull(kv.data[KeystoreAuthStore.KEY_SESSION])

        // Once Keystore recovers, next launch restores the session cleanly
        crypto.failDecryptWith = null
        val recoveredLaunch = KeystoreAuthStore(kv, crypto)
        assertEquals(expected, recoveredLaunch.session.value)
        assertNull(recoveredLaunch.notice.value)
    }

    @Test
    fun visitorData_storedEncryptedAndMigratesLegacyPlaintextKey() {
        val kv = InMemoryStore()
        kv.putString(KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA, "legacy_visitor_token")
        val crypto = FakeCrypto()

        val migrated = KeystoreAuthStore(kv, crypto)
        assertEquals("legacy_visitor_token", migrated.getVisitorData())
        assertNull(kv.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA])
        val encryptedStored = kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC]
        assertNotNull(encryptedStored)
        assertFalse(encryptedStored!!.contains("legacy_visitor_token"))

        // Saving new visitorData also stores encrypted only
        migrated.saveVisitorData("fresh_visitor_999")
        assertEquals("fresh_visitor_999", migrated.getVisitorData())
        assertNull(kv.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA])
        assertFalse(kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC]!!.contains("fresh_visitor_999"))
    }
}
