package ca.personalbudget.local.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable authenticated password-encrypted backups, no device or cloud key dependency. */
object BackupCrypto {
    const val FORMAT = "personal-budget-encrypted-v1"
    private const val ITERATIONS = 600_000
    private val random = SecureRandom()
    private fun key(password: CharArray,salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password,salt,ITERATIONS,256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded,"AES")
        } finally { spec.clearPassword() }
    }
    fun encrypt(plain: String,password: CharArray): String {
        require(password.size >= 10) { "Use at least 10 characters for an encrypted backup." }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(password,salt),GCMParameterSpec(128,iv))
        cipher.updateAAD(FORMAT.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        return listOf(FORMAT,enc.encodeToString(salt),enc.encodeToString(iv),enc.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))).joinToString(".")
    }
    fun decrypt(value: String,password: CharArray): String {
        val parts = value.trim().split(".")
        require(parts.size == 4 && parts.first() == FORMAT) { "Invalid encrypted backup." }
        require(password.isNotEmpty()) { "Enter the backup password." }
        val dec = Base64.getDecoder()
        val salt = dec.decode(parts[1]); val iv = dec.decode(parts[2])
        require(salt.size == 16 && iv.size == 12) { "Invalid encrypted backup." }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(password,salt),GCMParameterSpec(128,iv))
            cipher.updateAAD(FORMAT.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(dec.decode(parts[3])),Charsets.UTF_8)
        } catch (_: Exception) { error("Incorrect password or corrupted backup. No data was replaced.") }
    }
}
