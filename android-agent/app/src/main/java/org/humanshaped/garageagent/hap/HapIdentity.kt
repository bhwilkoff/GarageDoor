package org.humanshaped.garageagent.hap

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Pairing(val id: String, val publicKey: ByteArray, val admin: Boolean)

/**
 * The accessory's long-term identity and its paired controllers. Holds the
 * Ed25519 secret, so it lives only in an AES-GCM file whose key never
 * leaves the Android Keystore.
 */
class HapIdentity private constructor(
    private val file: File?,
    val deviceId: String,
    val secretSeed: ByteArray,
    val setupCode: String,
    var configNumber: Int,
    var dbHash: String,
    pairings: List<Pairing>,
) {
    private val pairingList = pairings.toMutableList()
    val publicKey: ByteArray = Ed25519.publicKey(secretSeed)

    @get:Synchronized
    val pairings: List<Pairing> get() = pairingList.toList()

    @get:Synchronized
    val isPaired: Boolean get() = pairingList.isNotEmpty()

    @Synchronized
    fun find(id: String): Pairing? = pairingList.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(p: Pairing) {
        pairingList.removeAll { it.id == p.id }
        pairingList.add(p)
        save()
    }

    @Synchronized
    fun remove(id: String) {
        pairingList.removeAll { it.id == id }
        if (pairingList.none { it.admin }) pairingList.clear()
        save()
    }

    @Synchronized
    fun clearPairings() {
        pairingList.clear()
        save()
    }

    @Synchronized
    fun save() {
        val json = JSONObject()
            .put("deviceId", deviceId)
            .put("seed", secretSeed.hex())
            .put("setupCode", setupCode)
            .put("configNumber", configNumber)
            .put("dbHash", dbHash)
            .put("pairings", JSONArray(pairingList.map {
                JSONObject().put("id", it.id).put("pk", it.publicKey.hex()).put("admin", it.admin)
            }))
        Vault.write(file ?: return, json.toString().toByteArray())
    }

    /** True when a saved identity could not be read and this new one replaced it: Home must add the door again. */
    var replacedUnreadable = false
        private set

    companion object {
        private val INVALID_CODES = setOf(
            "00000000", "11111111", "22222222", "33333333", "44444444", "55555555",
            "66666666", "77777777", "88888888", "99999999", "12345678", "87654321",
        )

        /** An identity that is never saved, for tests. */
        fun inMemory(setupCode: String): HapIdentity =
            HapIdentity(null, "AA:BB:CC:DD:EE:FF", randomBytes(32), setupCode, 1, "", emptyList())

        private fun parse(file: File, bytes: ByteArray): HapIdentity {
            val j = JSONObject(String(bytes))
            val arr = j.getJSONArray("pairings")
            val list = (0 until arr.length()).map {
                val p = arr.getJSONObject(it)
                Pairing(p.getString("id"), p.getString("pk").unhex(), p.getBoolean("admin"))
            }
            return HapIdentity(
                file, j.getString("deviceId"), j.getString("seed").unhex(),
                j.getString("setupCode"), j.getInt("configNumber"), j.optString("dbHash"), list,
            )
        }

        fun load(context: Context, fileName: String = "hap-identity.bin"): HapIdentity {
            val file = File(context.filesDir, fileName)
            var unreadable = false
            try {
                Vault.load(file) { parse(file, it) }?.let { return it }
            } catch (e: Vault.Damaged) {
                // Crashing here would repeat on every start. Keep the damaged files aside and start over.
                // Any other failure is the Keystore not answering: the pairing is intact, so let the next start try.
                Vault.setAside(file)
                unreadable = true
            }
            val id = randomBytes(6).joinToString(":") { "%02X".format(it) }
            var digits: String
            do {
                digits = (1..8).map { secureRandom.nextInt(10) }.joinToString("")
            } while (digits in INVALID_CODES)
            val code = "${digits.substring(0, 3)}-${digits.substring(3, 5)}-${digits.substring(5)}"
            return HapIdentity(file, id, randomBytes(32), code, 1, "", emptyList()).also {
                it.replacedUnreadable = unreadable
                it.save()
            }
        }
    }
}

object Vault {
    private const val ALIAS = "garage_agent_vault"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun backup(file: File) = File(file.parentFile, file.name + ".bak")

    fun exists(file: File): Boolean = file.exists() || backup(file).exists()

    /** Writes the file and then a second copy, each complete on disk before it replaces the old one. */
    fun write(file: File, plain: ByteArray, key: SecretKey = key()) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        val iv = c.iv
        val sealed = byteArrayOf(iv.size.toByte()) + iv + c.doFinal(plain)
        for (target in listOf(file, backup(file))) {
            val tmp = File(target.parentFile, target.name + ".tmp")
            FileOutputStream(tmp).use { it.write(sealed); it.fd.sync() }
            if (!tmp.renameTo(target)) throw IOException("could not save ${target.name}")
        }
    }

    /** The saved file itself is beyond reading, although the Keystore works. */
    class Damaged(cause: Exception) : Exception(cause)

    /**
     * Reads and parses a saved file; null when there is none. The Keystore can fail for a moment, so
     * a failure is tried again, and [Damaged] is thrown only once the key has proven that it works.
     */
    fun <T : Any> load(file: File, pauseMs: Long = 500, keyOf: () -> SecretKey = { key() }, parse: (ByteArray) -> T): T? {
        if (!exists(file)) return null
        var failure: Exception? = null
        repeat(3) { attempt ->
            if (attempt > 0) Thread.sleep(pauseMs)
            try {
                return parse(read(file, keyOf())!!)
            } catch (e: Exception) {
                failure = e
            }
        }
        prove(keyOf())
        throw Damaged(failure!!)
    }

    /** Seals and opens one byte; throws when the key cannot do it. */
    private fun prove(key: SecretKey) {
        val seal = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val sealed = seal.doFinal(byteArrayOf(1))
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, seal.iv)) }.doFinal(sealed)
    }

    /** Renames a file that cannot be read, and its copy, out of the way without deleting them. */
    fun setAside(file: File) {
        for (f in listOf(file, backup(file))) {
            if (f.exists()) f.renameTo(File(f.parentFile, f.name + ".unreadable"))
        }
    }

    fun read(file: File, key: SecretKey? = null): ByteArray? {
        if (!exists(file)) return null
        var failure: Exception? = null
        for (f in listOf(file, backup(file)).filter { it.exists() }) {
            try {
                val all = f.readBytes()
                val ivLen = all[0].toInt()
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key ?: key(), GCMParameterSpec(128, all, 1, ivLen))
                return c.doFinal(all, 1 + ivLen, all.size - 1 - ivLen)
            } catch (e: Exception) {
                failure = e
            }
        }
        throw failure!!
    }
}
