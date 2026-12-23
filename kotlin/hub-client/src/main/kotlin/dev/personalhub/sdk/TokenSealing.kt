package dev.personalhub.sdk

import java.security.KeyStore
import java.security.spec.AlgorithmParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Turns the Hub token into text that's safe to keep in an app's preferences, and back.
 * On Android, [TokenSealing.androidKeystore] seals it with a key that the Keystore keeps and never hands out.
 */
interface TokenSealer {
    fun seal(token: String): String

    /** The token, or an exception if [sealed] can't be opened (another key, damaged, not sealed). */
    fun open(sealed: String): String
}

/**
 * AES-256-GCM with the key [key] gives. The sealed text is `"sealed:v1:"` + base64(IV + ciphertext + tag):
 * the prefix tells it apart from a plain token saved by an app before it sealed them.
 */
class AesGcmSealer(private val key: () -> SecretKey) : TokenSealer {
    override fun seal(token: String): String {
        // No IV is given: the provider makes a random one (the Android Keystore insists on it).
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "Unexpected IV size ${iv.size}" }
        return PREFIX + Base64.getEncoder().encodeToString(iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8)))
    }

    override fun open(sealed: String): String {
        require(sealed.startsWith(PREFIX)) { "Not a sealed token" }
        val bytes = Base64.getDecoder().decode(sealed.substring(PREFIX.length))
        require(bytes.size > IV_BYTES + TAG_BYTES) { "Sealed token too short" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BYTES * 8, bytes, 0, IV_BYTES))
        }
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    companion object {
        const val PREFIX = "sealed:v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BYTES = 16
    }
}

object TokenSealing {
    /** The Keystore key's default alias: one per app is enough (each app has its own Keystore space). */
    const val DEFAULT_ALIAS = "personal_hub_token"

    /**
     * A sealer whose key lives in the Android Keystore under [alias], created the first time. Only call it on
     * Android: the SDK is a plain JVM library, so the Android classes are reached by name.
     */
    fun androidKeystore(alias: String = DEFAULT_ALIAS): TokenSealer = AesGcmSealer { androidKeystoreKey(alias) }

    /**
     * Reads what an app stored: a sealed token is opened; a plain one (saved before the app sealed
     * them) is returned as it is, with [StoredToken.needsReseal] so the app saves it sealed.
     * Something that can't be opened (the Keystore lost the key after a system update, say) gives null:
     * the app treats it as not paired, and the user pairs again.
     */
    fun read(stored: String?, sealer: TokenSealer): StoredToken? {
        if (stored.isNullOrEmpty()) return null
        if (!stored.startsWith(AesGcmSealer.PREFIX)) return StoredToken(stored, needsReseal = true)
        return runCatching { StoredToken(sealer.open(stored), needsReseal = false) }.getOrNull()
    }

    private fun androidKeystoreKey(alias: String): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        // KeyGenParameterSpec.Builder(alias, PURPOSE_ENCRYPT | PURPOSE_DECRYPT)
        //     .setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE).setKeySize(256).build()
        val builderClass = Class.forName("android.security.keystore.KeyGenParameterSpec\$Builder")
        val builder = builderClass.getConstructor(String::class.java, Int::class.javaPrimitiveType)
            .newInstance(alias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
        builderClass.getMethod("setBlockModes", Array<String>::class.java).invoke(builder, arrayOf("GCM"))
        builderClass.getMethod("setEncryptionPaddings", Array<String>::class.java).invoke(builder, arrayOf("NoPadding"))
        builderClass.getMethod("setKeySize", Int::class.javaPrimitiveType).invoke(builder, 256)
        val spec = builderClass.getMethod("build").invoke(builder) as AlgorithmParameterSpec
        return KeyGenerator.getInstance("AES", ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val PURPOSE_ENCRYPT = 1
    private const val PURPOSE_DECRYPT = 2
}

/** A token read back from storage. [needsReseal]: it was stored in plain text; save it sealed. */
data class StoredToken(val token: String, val needsReseal: Boolean)
