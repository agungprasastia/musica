package com.music.musica.core.auth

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
import androidx.core.content.edit
import com.music.musica.core.model.AccountProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.UnrecoverableKeyException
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
) {
    val isSignedIn: Boolean
        get() = SapisidHashSigner.extractSapisid(cookie) != null
}

enum class AuthStoreNotice {
    /** Stored session could not be decrypted and was cleared once; user must sign in again. */
    SESSION_UNREADABLE,
    /** Encrypting or persisting the new session failed; previous state was preserved. */
    SESSION_SAVE_FAILED,
}

internal interface AuthKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal interface AuthCryptoEngine {
    fun encrypt(plainText: String): String
    fun decrypt(encoded: String): String
}

private class SharedPrefsAuthStore(
    private val prefs: SharedPreferences,
) : AuthKeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit { putString(key, value) }
    }
    override fun remove(key: String) {
        prefs.edit { remove(key) }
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
    }
}

private class AndroidKeystoreCryptoEngine(
    private val preferStrongBox: Boolean = true,
) : AuthCryptoEngine {

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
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

    override fun encrypt(plainText: String): String {
        // Never delete/recreate an existing key on transient encrypt failures, which would destroy
        // a valid previously encrypted session.
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > GCM_IV_LENGTH) { "Invalid encrypted blob" }
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val cipherBytes = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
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
) {
    constructor(context: Context) : this(
        store = SharedPrefsAuthStore(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)),
        crypto = AndroidKeystoreCryptoEngine(),
    )

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private val _notice = MutableStateFlow<AuthStoreNotice?>(null)
    val notice: StateFlow<AuthStoreNotice?> = _notice.asStateFlow()

    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<GoogleSession?> = _session.asStateFlow()

    @Volatile
    private var cachedVisitorData: String? = loadVisitorData()

    val currentCookie: String?
        get() = _session.value?.cookie?.takeIf { it.isNotBlank() }

    val isSignedIn: Boolean
        get() = _session.value?.isSignedIn == true

    fun consumeNotice() {
        _notice.value = null
    }

    /**
     * Encrypts and persists [session]. Returns true on success.
     * On transient Keystore failure, preserves the previous persisted and in-memory session and emits
     * [AuthStoreNotice.SESSION_SAVE_FAILED] without deleting the Keystore key.
     */
    fun saveSession(session: GoogleSession): Boolean {
        val raw = json.encodeToString(session)
        val encrypted = runCatching { crypto.encrypt(raw) }.getOrElse { err ->
            Log.e(TAG, "Failed to encrypt session; preserving previous session", err)
            _notice.value = AuthStoreNotice.SESSION_SAVE_FAILED
            return false
        }
        store.putString(KEY_SESSION, encrypted)
        _session.value = session
        if (!session.visitorData.isNullOrBlank()) {
            cachedVisitorData = session.visitorData
        }
        return true
    }

    fun updateProfile(profile: AccountProfile) {
        val current = _session.value ?: return
        saveSession(current.copy(profile = profile))
    }

    fun saveVisitorData(visitorData: String) {
        val clean = visitorData.trim()
        if (clean.isBlank()) return
        val encrypted = runCatching { crypto.encrypt(clean) }.getOrElse { err ->
            Log.w(TAG, "Failed to encrypt visitorData; keeping in memory only", err)
            cachedVisitorData = clean
            return
        }
        store.putString(KEY_VISITOR_DATA_ENC, encrypted)
        // Always purge any legacy plaintext visitorData entry.
        store.remove(KEY_LEGACY_VISITOR_DATA)
        cachedVisitorData = clean
    }

    fun getVisitorData(): String? =
        _session.value?.visitorData?.takeIf { it.isNotBlank() }
            ?: cachedVisitorData?.takeIf { it.isNotBlank() }

    fun clearSession() {
        store.remove(KEY_SESSION)
        store.remove(KEY_VISITOR_DATA_ENC)
        store.remove(KEY_LEGACY_VISITOR_DATA)
        cachedVisitorData = null
        _session.value = null
    }

    private fun loadSession(): GoogleSession? {
        val blob = store.getString(KEY_SESSION) ?: return null
        val plain = try {
            crypto.decrypt(blob)
        } catch (err: Throwable) {
            if (isPermanentDecryptFailure(err)) {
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
            val decrypted = runCatching { crypto.decrypt(encBlob) }.getOrNull()
            if (!decrypted.isNullOrBlank()) {
                store.remove(KEY_LEGACY_VISITOR_DATA)
                return decrypted
            }
            // Corrupt encrypted visitorData blob: purge cleanly so future launches don't keep failing.
            store.remove(KEY_VISITOR_DATA_ENC)
        }

        // One-time migration of legacy plaintext visitorData to encrypted storage.
        val legacy = store.getString(KEY_LEGACY_VISITOR_DATA)?.takeIf { it.isNotBlank() } ?: return null
        store.remove(KEY_LEGACY_VISITOR_DATA)
        runCatching { crypto.encrypt(legacy) }.getOrNull()?.let { enc ->
            store.putString(KEY_VISITOR_DATA_ENC, enc)
        }
        return legacy
    }

    private fun isPermanentDecryptFailure(err: Throwable): Boolean =
        err is AEADBadTagException ||
            err is BadPaddingException ||
            err is IllegalArgumentException ||
            err is KeyPermanentlyInvalidatedException ||
            err is UnrecoverableKeyException

    companion object {
        private const val TAG = "MusicaAuthStore"
        internal const val PREFS_NAME = "musica_secure_auth"
        internal const val KEY_SESSION = "encrypted_session"
        internal const val KEY_VISITOR_DATA_ENC = "encrypted_visitor_data"
        internal const val KEY_LEGACY_VISITOR_DATA = "guest_visitor_data"
    }
}
