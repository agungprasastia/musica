package com.music.musica.core.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import android.util.Log
import androidx.annotation.RequiresApi
import com.music.musica.core.model.AccountProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class GoogleSession(
    val cookie: String,
    val visitorData: String? = null,
    val dataSyncId: String? = null,
    val profile: AccountProfile? = null,
    val delegatedSessionId: String? = null,
    val authUser: String? = null,
    val clientVersion: String? = null,
) {
    val isSignedIn: Boolean
        get() = SapisidHashSigner.extractSapisid(cookie) != null
}

enum class AuthStoreNotice {
    /** Stored session could not be decrypted and was cleared once; user must sign in again. */
    SESSION_UNREADABLE,
    /** Encrypting or persisting the new session failed; previous state was preserved. */
    SESSION_SAVE_FAILED,
    /** Clearing the persisted session failed; it may reappear on next launch. */
    SESSION_CLEAR_FAILED,
}

internal interface AuthKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String): Boolean
    fun remove(key: String): Boolean
    fun removeAll(vararg keys: String): Boolean {
        var ok = true
        keys.forEach { if (!remove(it)) ok = false }
        return ok
    }
    fun putStringAndRemove(putKey: String, putValue: String, vararg removeKeys: String): Boolean {
        var ok = putString(putKey, putValue)
        removeKeys.forEach { if (!remove(it)) ok = false }
        return ok
    }
}

internal interface AuthCryptoEngine {
    fun encrypt(plainText: String): String
    fun decrypt(encoded: String): String

    /**
     * Deletes a permanently invalidated Keystore alias so a subsequent [encrypt] can generate a
     * fresh key instead of hitting the same broken alias forever. Never called on transient errors.
     */
    fun resetInvalidatedKey(): Boolean = false
}

// Uses raw Editor.commit() instead of core-ktx prefs.edit(commit = true) because core-ktx
// returns Unit and discards the Boolean durability result needed on full-disk failures.
@SuppressLint("ApplySharedPref", "UseKtx")
private class SharedPrefsAuthStore(
    private val prefs: SharedPreferences,
) : AuthKeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String): Boolean =
        prefs.edit().putString(key, value).commit()

    override fun remove(key: String): Boolean =
        prefs.edit().remove(key).commit()

    override fun removeAll(vararg keys: String): Boolean {
        val editor = prefs.edit()
        keys.forEach(editor::remove)
        return editor.commit()
    }

    override fun putStringAndRemove(putKey: String, putValue: String, vararg removeKeys: String): Boolean {
        val editor = prefs.edit().putString(putKey, putValue)
        removeKeys.forEach(editor::remove)
        return editor.commit()
    }
}

@RequiresApi(Build.VERSION_CODES.P)
private object StrongBoxKeyGenerator {
    fun tryGenerate(
        generator: KeyGenerator,
        builder: KeyGenParameterSpec.Builder,
        logTag: String,
    ): SecretKey? = try {
        builder.setIsStrongBoxBacked(true)
        generator.init(builder.build())
        generator.generateKey()
    } catch (_: StrongBoxUnavailableException) {
        Log.i(logTag, "StrongBox unavailable; falling back to TEE Keystore")
        null
    } catch (err: ProviderException) {
        Log.w(logTag, "StrongBox ProviderException; falling back to TEE Keystore", err)
        null
    } catch (err: KeyStoreException) {
        Log.w(logTag, "StrongBox KeyStoreException; falling back to TEE Keystore", err)
        null
    }
}

private class AndroidKeystoreCryptoEngine(
    private val preferStrongBox: Boolean = true,
) : AuthCryptoEngine {

    private fun generateKey(): SecretKey {
        if (preferStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val strongBoxKey = StrongBoxKeyGenerator.tryGenerate(
                generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE),
                builder = newKeySpecBuilder(),
                logTag = TAG,
            )
            if (strongBoxKey != null) return strongBoxKey
        }
        return generateTeeKey()
    }

    private val keyLock = Any()

    private fun getOrCreateKeyLocked(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        return generateKey()
    }

    override fun resetInvalidatedKey(): Boolean = synchronized(keyLock) {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to delete invalidated Keystore alias $KEY_ALIAS", err)
        }.getOrDefault(false)
    }

    private fun newKeySpecBuilder(): KeyGenParameterSpec.Builder =
        KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)

    private fun generateTeeKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(newKeySpecBuilder().build())
        return generator.generateKey()
    }

    override fun encrypt(plainText: String): String = synchronized(keyLock) {
        val key = getOrCreateKeyLocked()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > GCM_IV_LENGTH) { "Invalid encrypted blob" }
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val cipherBytes = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        return synchronized(keyLock) {
            val key = getOrCreateKeyLocked()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }
    }

    companion object {
        private const val TAG = "MusicaAuthCrypto"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "musica_auth_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Stores YouTube Music session cookies and guest visitorData encrypted at rest using Android Keystore
 * (AES-256-GCM, StrongBox-backed when available).
 *
 * Security invariants:
 * - Transient Keystore encrypt failures never delete or recreate the key and never mutate [_session].
 * - Undecryptable/corrupt persisted blobs are cleaned up once and reported via [notice] so the user
 *   is prompted to sign in again instead of failing silently on every launch.
 * - `visitorData` is encrypted with the same AES-256-GCM key; any legacy plaintext entry is migrated
 *   and removed immediately.
 */
class KeystoreAuthStore internal constructor(
    private val store: AuthKeyValueStore,
    private val crypto: AuthCryptoEngine,
    eagerLoad: Boolean = true,
) {
    constructor(context: Context, eagerLoad: Boolean = true) : this(
        store = SharedPrefsAuthStore(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)),
        crypto = AndroidKeystoreCryptoEngine(),
        eagerLoad = eagerLoad,
    )

    private val stateLock = Any()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Volatile
    private var loaded = false

    private val _isLoaded = MutableStateFlow(eagerLoad)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val _notice = MutableStateFlow<AuthStoreNotice?>(null)
    val notice: StateFlow<AuthStoreNotice?> = _notice.asStateFlow()

    private val _session = MutableStateFlow<GoogleSession?>(null)
    val session: StateFlow<GoogleSession?> = _session.asStateFlow()

    @Volatile
    private var cachedVisitorData: String? = null

    init {
        if (eagerLoad) {
            ensureLoaded()
        }
    }

    /**
     * Loads persisted session & visitorData from SharedPreferences + Android Keystore once.
     * Safe to call on a background dispatcher during app startup so `Application.onCreate()`
     * never blocks the Main thread on Keystore2 Binder IPC or disk I/O.
     */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(stateLock) {
            ensureLoadedLocked()
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        // A pending sign-out journal means the previous process intended to be
        // signed out but the persisted session may not have been removed (e.g.
        // its disk commit failed). Finish that clear BEFORE loading anything:
        // loading first would resurrect the signed-in session while startup
        // replay wipes the account library. The journal itself stays pending
        // until startup replay completes it (or retries the clear if this
        // attempt also fails), so a failed clear here never loads the session.
        if (pendingAccountTransitionReason() == REASON_SIGN_OUT) {
            clearSessionLocked()
            return
        }
        _session.value = loadSession()
        cachedVisitorData = loadVisitorData()
        _isLoaded.value = true
        // Publish loaded = true LAST so lock-free fast-path readers in ensureLoaded()
        // never observe partially initialized session/visitorData state.
        loaded = true
    }

    val currentCookie: String?
        get() = _session.value?.cookie?.takeIf { it.isNotBlank() }

    val isSignedIn: Boolean
        get() = _session.value?.isSignedIn == true

    /**
     * Collision-resistant identity key (64-bit SHA-256 prefix) for scoping caches such as
     * Top Picks without relying on 32-bit `String.hashCode()`.
     */
    fun authIdentityKey(): String {
        val cookie = currentCookie ?: return "guest"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cookie.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        return "signed:$digest"
    }

    /**
     * Crash-safe account transition journal (persisted synchronously via `.commit()`).
     * Call [beginAccountTransition] BEFORE mutating session or clearing Room on sign-out / account
     * switch, and [completeAccountTransition] AFTER Room account data and caches are wiped.
     * If the process dies in the middle, [hasPendingAccountClear] stays `true` on the next launch.
     * Returns false (and emits [AuthStoreNotice.SESSION_SAVE_FAILED]) when the journal
     * could not be persisted, so crash-mid-transition recovery cannot be relied on.
     */
    fun beginAccountTransition(reason: String = "switch"): Boolean {
        val cleanReason = reason.trim().ifBlank { "switch" }
        val committed = store.putString(
            KEY_PENDING_ACCOUNT_CLEAR,
            "$cleanReason:${System.currentTimeMillis()}",
        )
        if (!committed) {
            Log.e(TAG, "Failed to persist account transition journal")
            _notice.value = AuthStoreNotice.SESSION_SAVE_FAILED
        }
        return committed
    }

    fun hasPendingAccountClear(): Boolean =
        !store.getString(KEY_PENDING_ACCOUNT_CLEAR).isNullOrBlank()

    /** Reason recorded by [beginAccountTransition] ("signin" / "switch" / "signout"),
     *  or null when no account transition is pending. */
    fun pendingAccountTransitionReason(): String? =
        store.getString(KEY_PENDING_ACCOUNT_CLEAR)
            ?.substringBefore(':')
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    /** Returns false when the journal could not be removed; it then stays pending and
     *  the next launch replays account cleanup (safe, but worth surfacing in logs). */
    fun completeAccountTransition(): Boolean {
        val committed = store.remove(KEY_PENDING_ACCOUNT_CLEAR)
        if (!committed) {
            Log.e(TAG, "Failed to clear account transition journal; cleanup will replay next launch")
        }
        return committed
    }

    fun consumeNotice() {
        _notice.value = null
    }

    private fun encryptWithInvalidationRecovery(plainText: String): String {
        return try {
            crypto.encrypt(plainText)
        } catch (err: Throwable) {
            if (isKeyInvalidatedFailure(err)) {
                Log.w(TAG, "Keystore key invalidated during encrypt; resetting alias and retrying once", err)
                crypto.resetInvalidatedKey()
                crypto.encrypt(plainText)
            } else {
                throw err
            }
        }
    }

    /**
     * Encrypts and persists [session] synchronously. Returns true on success.
     * On permanent Keystore key invalidation, deletes the dead alias and retries once.
     * On transient Keystore failure, preserves the previous persisted and in-memory session and
     * emits [AuthStoreNotice.SESSION_SAVE_FAILED] without deleting the Keystore key.
     */
    fun saveSession(session: GoogleSession): Boolean = synchronized(stateLock) {
        ensureLoadedLocked()
        val raw = json.encodeToString(session)
        val encrypted = runCatching { encryptWithInvalidationRecovery(raw) }.getOrElse { err ->
            Log.e(TAG, "Failed to encrypt session; preserving previous session", err)
            _notice.value = AuthStoreNotice.SESSION_SAVE_FAILED
            return@synchronized false
        }
        val prevSession = _session.value
        val prevCookie = prevSession?.cookie?.takeIf { it.isNotBlank() }
        val switchedAccount = prevCookie != null && prevCookie != session.cookie
        val incomingVisitor = session.visitorData?.trim()?.takeIf { it.isNotBlank() }
        val prevSessionVisitor = prevSession?.visitorData?.trim()?.takeIf { it.isNotBlank() }
        val shouldClearVisitorKeys = switchedAccount || (incomingVisitor != null && incomingVisitor != prevSessionVisitor)

        val committed = if (shouldClearVisitorKeys) {
            store.putStringAndRemove(KEY_SESSION, encrypted, KEY_VISITOR_DATA_ENC, KEY_LEGACY_VISITOR_DATA)
        } else {
            store.putString(KEY_SESSION, encrypted)
        }
        if (!committed) {
            Log.e(TAG, "Failed to persist encrypted session to disk; preserving previous session")
            _notice.value = AuthStoreNotice.SESSION_SAVE_FAILED
            return@synchronized false
        }
        if (shouldClearVisitorKeys) {
            cachedVisitorData = incomingVisitor
        } else if (cachedVisitorData.isNullOrBlank() && incomingVisitor != null) {
            cachedVisitorData = incomingVisitor
        }
        _session.value = session
        true
    }

    /**
     * Updates the active session's [profile]. When [expectedCookie] is supplied, drops the update
     * if the active session changed while the network profile fetch was in flight.
     */
    fun updateProfile(
        profile: AccountProfile,
        expectedCookie: String? = null,
    ) = synchronized(stateLock) {
        ensureLoadedLocked()
        val current = _session.value ?: return@synchronized
        if (expectedCookie != null && current.cookie != expectedCookie) {
            Log.w(TAG, "Ignoring stale profile update; active session cookie changed")
            return@synchronized
        }
        saveSession(current.copy(profile = profile))
    }

    /**
     * Persists [visitorData] encrypted. Returns false when encryption or the disk commit
     * failed; the fresh value is still kept in memory for this process, and any legacy
     * plaintext entry is only removed in the same atomic commit that stores the
     * encrypted replacement, so a failed commit loses neither.
     */
    fun saveVisitorData(visitorData: String): Boolean = synchronized(stateLock) {
        ensureLoadedLocked()
        val clean = visitorData.trim()
        if (clean.isBlank()) return@synchronized false
        val encrypted = runCatching { encryptWithInvalidationRecovery(clean) }.getOrElse { err ->
            Log.w(TAG, "Failed to encrypt visitorData; keeping in memory only", err)
            cachedVisitorData = clean
            return@synchronized false
        }
        val committed = store.putStringAndRemove(KEY_VISITOR_DATA_ENC, encrypted, KEY_LEGACY_VISITOR_DATA)
        if (!committed) {
            Log.e(TAG, "Failed to persist encrypted visitorData; keeping in memory only")
        }
        cachedVisitorData = clean
        committed
    }

    /**
     * Returns the freshest visitorData, preferring rotated [cachedVisitorData] over the initial
     * value captured when the session was first saved.
     */
    fun getVisitorData(): String? =
        cachedVisitorData?.takeIf { it.isNotBlank() }
            ?: _session.value?.visitorData?.takeIf { it.isNotBlank() }

    /**
     * Clears the session in memory unconditionally (sign-out intent) and removes the
     * persisted blobs. Returns false and emits [AuthStoreNotice.SESSION_CLEAR_FAILED]
     * when the disk commit failed, because the persisted session may then reappear on
     * the next launch; callers should keep the account-transition journal pending in
     * that case so the next launch retries this clear before loading any session.
     */
    fun clearSession(): Boolean = synchronized(stateLock) { clearSessionLocked() }

    private fun clearSessionLocked(): Boolean {
        val committed = store.removeAll(KEY_SESSION, KEY_VISITOR_DATA_ENC, KEY_LEGACY_VISITOR_DATA)
        if (!committed) {
            Log.e(TAG, "Failed to clear persisted session; it may reappear on next launch")
            _notice.value = AuthStoreNotice.SESSION_CLEAR_FAILED
        }
        cachedVisitorData = null
        _session.value = null
        _isLoaded.value = true
        loaded = true
        committed
    }

    private fun loadSession(): GoogleSession? {
        val blob = store.getString(KEY_SESSION) ?: return null
        val plain = try {
            crypto.decrypt(blob)
        } catch (err: Throwable) {
            if (isKeyInvalidatedFailure(err)) {
                Log.e(TAG, "Keystore key permanently invalidated; resetting alias and clearing unreadable session", err)
                crypto.resetInvalidatedKey()
                store.remove(KEY_SESSION)
            } else if (isPermanentDecryptFailure(err)) {
                Log.e(TAG, "Persisted session cannot be decrypted; clearing corrupt blob once", err)
                store.remove(KEY_SESSION)
            } else {
                Log.w(TAG, "Transient Keystore decrypt failure; keeping persisted blob intact", err)
            }
            _notice.value = AuthStoreNotice.SESSION_UNREADABLE
            return null
        }
        return runCatching { json.decodeFromString<GoogleSession>(plain) }.getOrElse { err ->
            Log.e(TAG, "Persisted session JSON is corrupt; clearing once", err)
            store.remove(KEY_SESSION)
            _notice.value = AuthStoreNotice.SESSION_UNREADABLE
            null
        }
    }

    private fun loadVisitorData(): String? {
        val encBlob = store.getString(KEY_VISITOR_DATA_ENC)
        if (!encBlob.isNullOrBlank()) {
            val decrypted = try {
                crypto.decrypt(encBlob)
            } catch (err: Throwable) {
                if (isKeyInvalidatedFailure(err)) {
                    Log.w(TAG, "Keystore key invalidated while loading visitorData; resetting alias and clearing blob", err)
                    crypto.resetInvalidatedKey()
                    store.remove(KEY_VISITOR_DATA_ENC)
                } else if (isPermanentDecryptFailure(err)) {
                    Log.w(TAG, "Corrupt encrypted visitorData blob; clearing once", err)
                    store.remove(KEY_VISITOR_DATA_ENC)
                } else {
                    Log.w(TAG, "Transient Keystore failure loading visitorData; keeping persisted blob intact", err)
                    return null
                }
                null
            }
            if (!decrypted.isNullOrBlank()) {
                if (store.getString(KEY_LEGACY_VISITOR_DATA) != null) {
                    store.remove(KEY_LEGACY_VISITOR_DATA)
                }
                return decrypted
            }
            if (decrypted != null) {
                // Decrypted cleanly to blank string; drop empty entry.
                store.remove(KEY_VISITOR_DATA_ENC)
            }
        }

        // One-time migration of legacy plaintext visitorData to encrypted storage.
        // Encrypt first and remove the legacy entry only in the same atomic commit
        // that stores the encrypted replacement: if encryption or the commit fails,
        // the legacy value survives for a retry on the next launch instead of being
        // deleted before its replacement exists.
        val legacy = store.getString(KEY_LEGACY_VISITOR_DATA)?.takeIf { it.isNotBlank() } ?: return null
        val encrypted = runCatching { encryptWithInvalidationRecovery(legacy) }.getOrElse { err ->
            Log.w(TAG, "Failed to encrypt legacy visitorData; keeping legacy entry for retry", err)
            return legacy
        }
        if (!store.putStringAndRemove(KEY_VISITOR_DATA_ENC, encrypted, KEY_LEGACY_VISITOR_DATA)) {
            Log.e(TAG, "Failed to persist migrated visitorData; keeping legacy entry for retry")
        }
        return legacy
    }

    private fun isPermanentDecryptFailure(err: Throwable): Boolean =
        err is AEADBadTagException ||
            err is BadPaddingException ||
            err is IllegalArgumentException ||
            isKeyInvalidatedFailure(err)

    companion object {
        private const val TAG = "MusicaAuthStore"
        internal const val PREFS_NAME = "musica_secure_auth"
        internal const val KEY_SESSION = "encrypted_session"
        internal const val KEY_VISITOR_DATA_ENC = "encrypted_visitor_data"
        internal const val KEY_LEGACY_VISITOR_DATA = "guest_visitor_data"
        internal const val KEY_PENDING_ACCOUNT_CLEAR = "pending_account_clear"
        internal const val REASON_SIGN_OUT = "signout"

        internal fun isKeyInvalidatedFailure(err: Throwable): Boolean {
            var cur: Throwable? = err
            var depth = 0
            while (cur != null && depth < 8) {
                if (cur is KeyPermanentlyInvalidatedException || cur is UnrecoverableKeyException) {
                    return true
                }
                cur = cur.cause?.takeIf { it !== cur }
                depth++
            }
            return false
        }
    }
}
