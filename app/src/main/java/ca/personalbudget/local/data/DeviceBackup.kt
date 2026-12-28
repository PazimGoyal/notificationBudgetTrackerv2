package ca.personalbudget.local.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-bound authenticated recovery copies. The key stays in Android Keystore. */
object DeviceBackup {
    const val FORMAT = "personal-budget-device-v1"
    private const val ALIAS = "personal-budget-local-recovery"
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS,null) as? SecretKey)?.let { return it }
        require(create) { "This device does not have the backup key." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());generateKey()
        }
    }
    @Synchronized fun encrypt(raw: String): String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true))
        cipher.updateAAD(FORMAT.toByteArray())
        val b64=Base64.getEncoder()
        return listOf(FORMAT,b64.encodeToString(cipher.iv),b64.encodeToString(cipher.doFinal(raw.toByteArray(Charsets.UTF_8)))).joinToString(".")
    }
    @Synchronized fun decrypt(raw: String): String {
        val parts=raw.split(".");require(parts.size==3&&parts[0]==FORMAT){"Invalid device recovery copy."}
        val decoder=Base64.getDecoder();val iv=decoder.decode(parts[1]);require(iv.size==12)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,iv));cipher.updateAAD(FORMAT.toByteArray())
        return String(cipher.doFinal(decoder.decode(parts[2])),Charsets.UTF_8)
    }
    fun file(context:Context)=File(context.noBackupFilesDir,"daily-recovery.enc")
    fun write(file:File, encrypted: String) {
        val atomic=AtomicFile(file);val stream=atomic.startWrite()
        try{stream.write(encrypted.toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}
        catch(e:Exception){atomic.failWrite(stream);throw e}
    }
}
