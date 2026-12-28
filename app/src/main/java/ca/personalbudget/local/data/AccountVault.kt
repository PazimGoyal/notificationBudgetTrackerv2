package ca.personalbudget.local.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Opt-in, device-bound vault. No plaintext secrets are persisted in Room, ordinary backups,
 * preferences, logs, or exported files. Removing the device lock can invalidate the key. */
object AccountVault {
    private const val ALIAS="personal-budget-authenticated-account-vault-v1"
    private const val FORMAT="account-vault-v1"
    val fields=listOf(
        "holder" to "Account holder",
        "number" to "Account number / card identifier",
        "client" to "Customer / client ID",
        "transit" to "Transit / branch number",
        "institution" to "Financial institution number",
        "routing" to "Routing / ABA number",
        "ifsc" to "IFSC code",
        "swift" to "SWIFT / BIC",
        "iban" to "IBAN",
        "branch" to "Branch address",
        "login" to "Online banking username",
        "password" to "Online banking password (optional)",
        "pin" to "PIN (optional)",
        "notes" to "Other account details"
    )
    private fun file(context:Context,id:String):File {
        val digest=MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString(""){"%02x".format(it)}
        return File(File(context.noBackupFilesDir,"account-vault").apply{mkdirs()},digest+".enc")
    }
    private fun key(create:Boolean):SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        require(create){"Vault key unavailable. This vault cannot be restored on a different device."}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            val builder=KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
            if(Build.VERSION.SDK_INT>=30) builder.setUserAuthenticationParameters(300,KeyProperties.AUTH_DEVICE_CREDENTIAL)
            else @Suppress("DEPRECATION") builder.setUserAuthenticationValidityDurationSeconds(300)
            init(builder.build());generateKey()
        }
    }
    @Synchronized fun prepare() { key(true) }
    private fun aad(id:String)=("$FORMAT:"+id).toByteArray(Charsets.UTF_8)
    @Synchronized fun read(context:Context,id:String):Map<String,String> {
        val f=file(context,id)
        if(!f.exists())return emptyMap()
        val encrypted=String(AtomicFile(f).readFully(),Charsets.UTF_8).split(".")
        require(encrypted.size==3&&encrypted[0]==FORMAT){"Invalid encrypted vault."}
        val decoder=Base64.getDecoder();val iv=decoder.decode(encrypted[1]);require(iv.size==12)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{
            init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,iv));updateAAD(aad(id))
        }
        val bytes=cipher.doFinal(decoder.decode(encrypted[2]))
        return try {
            val json=JSONObject(String(bytes,Charsets.UTF_8))
            fields.associate{(name,_)->name to json.optString(name,"")}
        }finally{bytes.fill(0)}
    }
    @Synchronized fun save(context:Context,id:String,values:Map<String,String>) {
        val json=JSONObject().apply{fields.forEach{(name,_)->val value=values[name].orEmpty();require(value.length<=4096){"Account detail too long."};put(name,value)}}
        val clear=json.toString().toByteArray(Charsets.UTF_8)
        try{
            val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{
                init(Cipher.ENCRYPT_MODE,key(true));updateAAD(aad(id))
            }
            val encoder=Base64.getEncoder()
            val payload=listOf(FORMAT,encoder.encodeToString(cipher.iv),encoder.encodeToString(cipher.doFinal(clear))).joinToString(".")
            DeviceBackup.write(file(context,id),payload)
        }finally{clear.fill(0)}
    }
    @Synchronized fun delete(context:Context,id:String){AtomicFile(file(context,id)).delete()}
}
