package dev.personalhub.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class TokenSealingTest {
    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val key = newKey()
    private val sealer = AesGcmSealer { key }
    private val token = "made-up-token-0123456789abcdef"

    @Test
    fun sealsAndOpens() {
        val sealed = sealer.seal(token)
        assertTrue(sealed.startsWith(AesGcmSealer.PREFIX))
        assertFalse(sealed.contains(token))
        assertEquals(token, sealer.open(sealed))
    }

    @Test
    fun everySealIsDifferent() {
        // A new IV each time: the same token never gives the same text.
        assertNotEquals(sealer.seal(token), sealer.seal(token))
    }

    @Test
    fun anotherKeyOrATamperedTextDoesntOpen() {
        val sealed = sealer.seal(token)
        val other = AesGcmSealer { newKey() }
        assertThrows(Exception::class.java) { other.open(sealed) }
        val last = sealed.last()
        val tampered = sealed.dropLast(1) + (if (last == 'A') 'B' else 'A')
        assertThrows(Exception::class.java) { sealer.open(tampered) }
        assertThrows(IllegalArgumentException::class.java) { sealer.open(token) }
    }

    @Test
    fun readsSealedPlainAndBrokenValues() {
        assertEquals(StoredToken(token, needsReseal = false), TokenSealing.read(sealer.seal(token), sealer))
        // Saved in plain text by an app before 1.2.0: still read, and flagged to be saved sealed.
        assertEquals(StoredToken(token, needsReseal = true), TokenSealing.read(token, sealer))
        // The key is gone (another key now): not paired any more, instead of a crash.
        assertNull(TokenSealing.read(AesGcmSealer { newKey() }.seal(token), sealer))
        assertNull(TokenSealing.read("", sealer))
        assertNull(TokenSealing.read(null, sealer))
    }

    @Test
    fun theAndroidKeystoreIsOnlyThereOnAndroid() {
        // On the JVM there's no "AndroidKeyStore" provider: using it fails clearly instead of sealing with something else.
        val android = TokenSealing.androidKeystore()
        assertThrows(Exception::class.java) { android.seal(token) }
    }
}
