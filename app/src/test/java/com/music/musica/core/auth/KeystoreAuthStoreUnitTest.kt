package com.music.musica.core.auth

import com.music.musica.core.model.AccountProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.AEADBadTagException

class KeystoreAuthStoreUnitTest {

    private class InMemoryStore : AuthKeyValueStore {
        val data = linkedMapOf<String, String>()
        var commitResult: Boolean = true
        var removeCalls = 0
        override fun getString(key: String): String? = data[key]
        override fun putString(key: String, value: String): Boolean {
            if (!commitResult) return false
            data[key] = value
            return true
        }
        override fun remove(key: String): Boolean {
            removeCalls++
            if (!commitResult) return false
            data.remove(key)
            return true
        }
    }

    private class FakeCrypto(
        var failEncryptWith: Throwable? = null,
        var failDecryptWith: Throwable? = null,
        var keyInvalidated: Boolean = false,
    ) : AuthCryptoEngine {
        var decryptCalls = 0
        var resetKeyCalls = 0
        override fun encrypt(plainText: String): String {
            if (keyInvalidated) throw UnrecoverableKeyException("Key permanently invalidated")
            failEncryptWith?.let { throw it }
            return "ENC:" + plainText.reversed()
        }

        override fun decrypt(encoded: String): String {
            decryptCalls++
            if (keyInvalidated) throw UnrecoverableKeyException("Key permanently invalidated")
            failDecryptWith?.let { throw it }
            require(encoded.startsWith("ENC:")) { "Invalid blob" }
            return encoded.removePrefix("ENC:").reversed()
        }

        override fun resetInvalidatedKey(): Boolean {
            resetKeyCalls++
            keyInvalidated = false
            return true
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

    @Test
    fun keyInvalidationOnDecryptAndEncrypt_deletesDeadAliasAndRecoversSignIn() {
        val kv = InMemoryStore()
        kv.putString(KeystoreAuthStore.KEY_SESSION, "ENC:old-session-blob")
        val crypto = FakeCrypto(keyInvalidated = true)

        val launch = KeystoreAuthStore(kv, crypto)
        assertNull(launch.session.value)
        assertEquals(AuthStoreNotice.SESSION_UNREADABLE, launch.notice.value)
        assertNull(kv.data[KeystoreAuthStore.KEY_SESSION])
        assertEquals("Invalidated key must be deleted on decrypt failure", 1, crypto.resetKeyCalls)

        // Simulate key invalidated right before a new saveSession -> must delete alias and retry once
        crypto.keyInvalidated = true
        val fresh = GoogleSession(cookie = "SAPISID=recovered_1; SID=s1")
        assertTrue("saveSession must recover from permanent key invalidation via reset + retry", launch.saveSession(fresh))
        assertEquals(2, crypto.resetKeyCalls)
        assertEquals(fresh, launch.session.value)
        assertEquals(fresh, KeystoreAuthStore(kv, crypto).session.value)
    }

    @Test
    fun visitorData_prefersRotatedValuePreservesOnProfileUpdateAndClearsOnAccountSwitch() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)

        assertTrue(store.saveSession(GoogleSession(cookie = "SAPISID=acct_a", visitorData = "initial_a")))
        assertEquals("initial_a", store.getVisitorData())

        // Rotating visitorData must take precedence over session.visitorData
        store.saveVisitorData("rotated_a")
        assertEquals("rotated_a", store.getVisitorData())

        // Updating profile on the same account must NOT revert rotated visitorData
        store.updateProfile(AccountProfile(name = "Alice", handle = "@alice"), expectedCookie = "SAPISID=acct_a")
        assertEquals("rotated_a", store.getVisitorData())
        assertEquals("Alice", store.session.value?.profile?.name)

        // Switching to Account B without visitorData must clear Account A's cached and persisted visitorData
        assertTrue(store.saveSession(GoogleSession(cookie = "SAPISID=acct_b", visitorData = null)))
        assertNull("Account A visitorData must not leak to Account B", store.getVisitorData())
        assertNull(kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])
    }

    @Test
    fun updateProfile_withExpectedCookieGuardRejectsStaleAccountProfile() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)

        store.saveSession(GoogleSession(cookie = "SAPISID=acct_a"))
        // User switches to Account B before Account A's slow profile fetch returns
        store.saveSession(GoogleSession(cookie = "SAPISID=acct_b"))

        store.updateProfile(
            profile = AccountProfile(name = "Account A Stale"),
            expectedCookie = "SAPISID=acct_a",
        )
        assertNull("Stale profile from Account A must NOT overwrite Account B", store.session.value?.profile)

        store.updateProfile(
            profile = AccountProfile(name = "Account B Fresh"),
            expectedCookie = "SAPISID=acct_b",
        )
        assertEquals("Account B Fresh", store.session.value?.profile?.name)
    }

    @Test
    fun transientVisitorDataDecryptFailure_keepsPersistedBlobIntact() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val writer = KeystoreAuthStore(kv, crypto)
        writer.saveVisitorData("keep_visitor_123")
        val persisted = kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC]
        assertNotNull(persisted)

        crypto.failDecryptWith = ProviderException("Keystore temporarily busy")
        val transientLaunch = KeystoreAuthStore(kv, crypto)
        assertNull(transientLaunch.getVisitorData())
        assertEquals("Transient decrypt error must NOT delete encrypted visitorData", persisted, kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])

        crypto.failDecryptWith = null
        val recovered = KeystoreAuthStore(kv, crypto)
        assertEquals("keep_visitor_123", recovered.getVisitorData())
    }

    @Test
    fun accountTransitionJournalAndAuthIdentityKey_workCrashSafely() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)

        assertFalse(store.hasPendingAccountClear())
        assertEquals("guest", store.authIdentityKey())

        store.beginAccountTransition("account_switch")
        assertTrue(store.hasPendingAccountClear())
        // Simulate process death & restart before completeAccountTransition()
        val afterCrash = KeystoreAuthStore(kv, crypto)
        assertTrue("Pending transition marker must survive restart", afterCrash.hasPendingAccountClear())
        afterCrash.completeAccountTransition()
        assertFalse(afterCrash.hasPendingAccountClear())

        afterCrash.saveSession(GoogleSession(cookie = "SAPISID=acct_1"))
        val id1 = afterCrash.authIdentityKey()
        assertTrue(id1.startsWith("signed:"))
        assertEquals(7 + 16, id1.length)
        afterCrash.saveSession(GoogleSession(cookie = "SAPISID=acct_2"))
        val id2 = afterCrash.authIdentityKey()
        assertNotEquals(id1, id2)
    }

    @Test
    fun diskCommitFailure_preservesPreviousSessionAndEmitsNotice() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)

        val original = GoogleSession(cookie = "SAPISID=original_1; SID=s1", visitorData = "vis_old")
        assertTrue(store.saveSession(original))

        kv.commitResult = false
        val incoming = GoogleSession(cookie = "SAPISID=new_2; SID=s2", visitorData = "vis_new")
        assertFalse("Full-disk SharedPreferences.commit()=false must return false", store.saveSession(incoming))
        assertEquals("Previous session must remain intact on commit failure", original.cookie, store.currentCookie)
        assertEquals(AuthStoreNotice.SESSION_SAVE_FAILED, store.notice.value)
    }

    @Test
    fun lazyLoadDefersKeystoreDecryptUntilEnsureLoadedAndSkipsRedundantLegacyRemove() {
        val kv = InMemoryStore()
        val writerCrypto = FakeCrypto()
        val writer = KeystoreAuthStore(kv, writerCrypto)
        assertTrue(writer.saveSession(GoogleSession(cookie = "SAPISID=lazy_sid", visitorData = "vis_1")))
        writer.saveVisitorData("vis_rotated")
        kv.removeCalls = 0

        val readerCrypto = FakeCrypto()
        val lazyStore = KeystoreAuthStore(kv, readerCrypto, eagerLoad = false)
        assertEquals("Lazy constructor must not run Keystore decrypt synchronously", 0, readerCrypto.decryptCalls)
        assertNull(lazyStore.session.value)

        lazyStore.ensureLoaded()
        assertEquals("SAPISID=lazy_sid", lazyStore.currentCookie)
        assertEquals("vis_rotated", lazyStore.getVisitorData())
        assertEquals("Must skip blocking remove() when legacy plaintext key is absent", 0, kv.removeCalls)
        val decryptsAfterFirst = readerCrypto.decryptCalls
        assertTrue(decryptsAfterFirst >= 2)

        // Idempotent second call must not re-decrypt
        lazyStore.ensureLoaded()
        assertEquals(decryptsAfterFirst, readerCrypto.decryptCalls)
    }

    @Test
    fun ensureLoaded_blocksConcurrentCallersUntilDecryptionPublishesSessionAndVisitorData() {
        val kv = InMemoryStore()
        val writer = KeystoreAuthStore(kv, FakeCrypto())
        assertTrue(writer.saveSession(GoogleSession(cookie = "SAPISID=race_sid", visitorData = "vis_race_0")))
        writer.saveVisitorData("vis_race_1")

        val enteredDecrypt = CountDownLatch(1)
        val releaseDecrypt = CountDownLatch(1)
        val blockingCrypto = object : AuthCryptoEngine {
            private val delegate = FakeCrypto()
            override fun encrypt(plainText: String): String = delegate.encrypt(plainText)
            override fun decrypt(encoded: String): String {
                enteredDecrypt.countDown()
                assertTrue(releaseDecrypt.await(5, TimeUnit.SECONDS))
                return delegate.decrypt(encoded)
            }
            override fun resetInvalidatedKey(): Boolean = delegate.resetInvalidatedKey()
        }

        val lazyStore = KeystoreAuthStore(kv, blockingCrypto, eagerLoad = false)
        assertFalse(lazyStore.isLoaded.value)

        val t1Error = AtomicReference<Throwable?>(null)
        val t2Cookie = AtomicReference<String?>(null)
        val t2Visitor = AtomicReference<String?>(null)
        val t2Loaded = AtomicReference<Boolean?>(null)

        val t1 = Thread {
            runCatching { lazyStore.ensureLoaded() }.onFailure { t1Error.set(it) }
        }
        t1.start()
        assertTrue("Thread 1 must enter Keystore decrypt", enteredDecrypt.await(5, TimeUnit.SECONDS))

        val t2Done = CountDownLatch(1)
        val t2 = Thread {
            lazyStore.ensureLoaded()
            t2Cookie.set(lazyStore.currentCookie)
            t2Visitor.set(lazyStore.getVisitorData())
            t2Loaded.set(lazyStore.isLoaded.value)
            t2Done.countDown()
        }
        t2.start()

        // Thread 2 must wait while Thread 1 is mid-decrypt (cannot bypass via premature loaded=true).
        assertFalse("Concurrent ensureLoaded() must block until decryption finishes", t2Done.await(120, TimeUnit.MILLISECONDS))

        releaseDecrypt.countDown()
        t1.join(5_000)
        t2.join(5_000)
        assertNull(t1Error.get())
        assertEquals("SAPISID=race_sid", t2Cookie.get())
        assertEquals("vis_race_1", t2Visitor.get())
        assertEquals(true, t2Loaded.get())
    }
    @Test
    fun clearSession_commitFailureReturnsFalseEmitsNoticeAndClearsMemoryOnly() {
        val kv = InMemoryStore()
        val store = KeystoreAuthStore(kv, FakeCrypto())
        assertTrue(store.saveSession(GoogleSession(cookie = "SAPISID=clear_me; SID=1")))
        store.saveVisitorData("visitor_clear")

        kv.commitResult = false
        assertFalse("Failed disk commit must propagate", store.clearSession())
        assertNull("In-memory session is cleared on sign-out intent", store.session.value)
        assertNull(store.getVisitorData())
        assertEquals(AuthStoreNotice.SESSION_CLEAR_FAILED, store.notice.value)
        assertNotNull(
            "Persisted blob survives a failed commit (hence the notice)",
            kv.data[KeystoreAuthStore.KEY_SESSION],
        )

        kv.commitResult = true
        assertTrue(store.clearSession())
        assertNull(kv.data[KeystoreAuthStore.KEY_SESSION])
        assertNull(kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])
    }

    @Test
    fun legacyVisitorDataMigration_encryptOrCommitFailureKeepsLegacyEntry() {
        // Encryption failure: legacy plaintext must not be deleted before a
        // replacement exists.
        val kvEncFail = InMemoryStore()
        kvEncFail.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA] = "legacy_keep_1"
        val crypto = FakeCrypto(failEncryptWith = ProviderException("Keystore busy"))
        val encFailStore = KeystoreAuthStore(kvEncFail, crypto)
        assertEquals("legacy_keep_1", encFailStore.getVisitorData())
        assertEquals(
            "Legacy entry must survive failed migration encryption",
            "legacy_keep_1",
            kvEncFail.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA],
        )
        assertNull(kvEncFail.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])

        // Commit failure: same guarantee, and the next launch retries cleanly.
        val kvCommitFail = InMemoryStore()
        kvCommitFail.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA] = "legacy_keep_2"
        kvCommitFail.commitResult = false
        val commitFailStore = KeystoreAuthStore(kvCommitFail, FakeCrypto())
        assertEquals("legacy_keep_2", commitFailStore.getVisitorData())
        assertEquals(
            "Legacy entry must survive failed migration commit",
            "legacy_keep_2",
            kvCommitFail.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA],
        )
        assertNull(kvCommitFail.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])

        kvCommitFail.commitResult = true
        val retried = KeystoreAuthStore(kvCommitFail, FakeCrypto())
        assertEquals("legacy_keep_2", retried.getVisitorData())
        assertNull(kvCommitFail.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA])
        assertNotNull(kvCommitFail.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])
    }

    @Test
    fun saveVisitorData_commitFailureReturnsFalseAndKeepsLegacyEntry() {
        val kv = InMemoryStore()
        kv.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA] = "legacy_old"
        val store = KeystoreAuthStore(kv, FakeCrypto())
        // Construction migrated the legacy entry; restore it to prove a failed
        // saveVisitorData commit does not delete it without a replacement.
        kv.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA] = "legacy_old"
        kv.data.remove(KeystoreAuthStore.KEY_VISITOR_DATA_ENC)

        kv.commitResult = false
        assertFalse(store.saveVisitorData("visitor_new"))
        assertEquals("visitor_new", store.getVisitorData())
        assertEquals("legacy_old", kv.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA])
        assertNull(kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])

        kv.commitResult = true
        assertTrue(store.saveVisitorData("visitor_new"))
        assertNull(kv.data[KeystoreAuthStore.KEY_LEGACY_VISITOR_DATA])
        assertNotNull(kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])
    }

    @Test
    fun pendingSignOut_failedClearCommitIsRetriedOnRestartBeforeSessionLoads() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)
        assertTrue(store.saveSession(GoogleSession(cookie = "SAPISID=signout_me; SID=1")))
        store.saveVisitorData("visitor_signout")
        assertTrue(store.beginAccountTransition("signout"))

        // Sign-out clear cannot reach disk; journal + persisted session survive.
        kv.commitResult = false
        assertFalse(store.clearSession())
        assertNull(store.session.value)
        assertNotNull(kv.data[KeystoreAuthStore.KEY_SESSION])
        assertTrue(store.hasPendingAccountClear())

        // Restart while commits still fail: the old session must NOT load
        // (no signed-in resurrection), the journal stays pending for retry,
        // and the failure is surfaced instead of silently signing back in.
        val stillFailing = KeystoreAuthStore(kv, crypto, eagerLoad = false)
        stillFailing.ensureLoaded()
        assertNull("Pending sign-out must never load the old session", stillFailing.session.value)
        assertFalse(stillFailing.isSignedIn)
        assertEquals(AuthStoreNotice.SESSION_CLEAR_FAILED, stillFailing.notice.value)
        assertTrue(stillFailing.hasPendingAccountClear())
        assertNotNull(kv.data[KeystoreAuthStore.KEY_SESSION])

        // Restart after disk recovers: clear completes before any load, the
        // persisted blobs are gone, and only then may the journal complete.
        kv.commitResult = true
        val recovered = KeystoreAuthStore(kv, crypto, eagerLoad = false)
        recovered.ensureLoaded()
        assertNull(recovered.session.value)
        assertFalse(recovered.isSignedIn)
        assertNull(kv.data[KeystoreAuthStore.KEY_SESSION])
        assertNull(kv.data[KeystoreAuthStore.KEY_VISITOR_DATA_ENC])
        assertEquals("signout", recovered.pendingAccountTransitionReason())
        assertTrue(recovered.completeAccountTransition())
        assertFalse(recovered.hasPendingAccountClear())

        // A fresh sign-in afterwards works normally (no lockout).
        assertTrue(recovered.saveSession(GoogleSession(cookie = "SAPISID=fresh; SID=2")))
        assertTrue(recovered.isSignedIn)
    }

    @Test
    fun pendingSwitchJournal_doesNotClearSessionOnLoad() {
        val kv = InMemoryStore()
        val crypto = FakeCrypto()
        val store = KeystoreAuthStore(kv, crypto)
        assertTrue(store.saveSession(GoogleSession(cookie = "SAPISID=keep_me; SID=1")))
        assertTrue(store.beginAccountTransition("switch"))

        // Only a pending sign-out suppresses session loading; an interrupted
        // switch keeps whichever session was persisted (startup replay wipes
        // account data and the library re-syncs).
        val restarted = KeystoreAuthStore(kv, crypto, eagerLoad = false)
        restarted.ensureLoaded()
        assertEquals("SAPISID=keep_me; SID=1", restarted.currentCookie)
        assertEquals("switch", restarted.pendingAccountTransitionReason())
    }

    @Test
    fun accountTransitionJournal_commitFailuresPropagate() {
        val kv = InMemoryStore()
        val store = KeystoreAuthStore(kv, FakeCrypto())

        kv.commitResult = false
        assertFalse(store.beginAccountTransition("signout"))
        assertFalse(store.hasPendingAccountClear())
        assertEquals(AuthStoreNotice.SESSION_SAVE_FAILED, store.notice.value)

        kv.commitResult = true
        assertTrue(store.beginAccountTransition("signout"))
        assertTrue(store.hasPendingAccountClear())

        kv.commitResult = false
        assertFalse(store.completeAccountTransition())
        assertTrue("Journal stays pending when its removal fails", store.hasPendingAccountClear())

        kv.commitResult = true
        assertTrue(store.completeAccountTransition())
        assertFalse(store.hasPendingAccountClear())
    }

}
