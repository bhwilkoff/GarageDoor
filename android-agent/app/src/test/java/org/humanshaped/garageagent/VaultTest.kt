package org.humanshaped.garageagent

import org.humanshaped.garageagent.hap.Vault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.ProviderException
import javax.crypto.KeyGenerator

/** A power cut can leave a saved file empty; that must not lose the pairing or crash the agent for good. */
class VaultTest {
    @get:Rule val dir = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test fun anEmptiedFileIsReadFromItsCopy() {
        val file = File(dir.root, "identity.bin")
        Vault.write(file, "secret".toByteArray(), key)
        file.writeBytes(ByteArray(0))
        assertArrayEquals("secret".toByteArray(), Vault.read(file, key))
    }

    @Test fun aKeystoreThatFailsForAMomentLosesNothing() {
        val file = File(dir.root, "identity.bin")
        Vault.write(file, "secret".toByteArray(), key)
        var asked = 0
        val flaky = { if (++asked == 1) throw ProviderException("busy") else key }
        assertArrayEquals("secret".toByteArray(), Vault.load(file, 0, flaky) { it })
    }

    @Test fun aKeystoreThatIsDownIsNotADamagedFile() {
        val file = File(dir.root, "identity.bin")
        Vault.write(file, "secret".toByteArray(), key)
        assertThrows(ProviderException::class.java) { Vault.load(file, 0, { throw ProviderException("down") }) { it } }
    }

    @Test fun twoDamagedCopiesAreAnErrorNotAnEmptyValue() {
        val file = File(dir.root, "identity.bin")
        Vault.write(file, "secret".toByteArray(), key)
        dir.root.listFiles()!!.forEach { it.writeBytes(byteArrayOf(12, 1, 2)) }
        assertThrows(Vault.Damaged::class.java) { Vault.load(file, 0, { key }) { it } }
    }
}
