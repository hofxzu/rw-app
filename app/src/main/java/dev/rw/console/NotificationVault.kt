package dev.rw.console

import android.content.Context
import android.os.UserManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class AlertBinding(val owner:String,val stamp:String) {
    init { require(uuidPattern.matches(owner) && stamp.length==44) }
    fun matches(account:AlertAccount?)=account?.stamp(owner)==stamp
    fun aad()="rw.notifications.v1/$owner/$stamp".encodeToByteArray()
}

// Two independent random values for hashing record IDs and sealing threshold
// marks. Their only persistent copy is inside the authenticated envelope.
internal class AlertSecrets(
    val credential:AlertCredential,
    val historyKeys:ByteArray=ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
):Closeable {
    override fun close()=historyKeys.fill(0)
    companion object { const val KEY_BYTES=64 }
}

// Private credential-encrypted storage. A separate Keystore alias is usable
// after first unlock even when the screen subsequently locks. Never open Vault.
internal class NotificationVault(context:Context,suffix:String="") {
    private val file=AtomicFile(File(context.noBackupFilesDir,"notifications.v1"))
    private val alias="rw.notifications.v1$suffix"
    private val user=context.getSystemService(UserManager::class.java)
    private val store get()=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val exists get()=file.baseFile.exists()

    private fun generateKey():SecretKey {
        val spec=KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(false)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    fun save(binding:AlertBinding,secrets:AlertSecrets) {
        check(user.isUserUnlocked)
        val profile=secrets.credential.profile
        require(!binding.matches(AlertAccount.from(profile)))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,generateKey())
        cipher.updateAAD(binding.aad())
        check(cipher.iv.size==12)
        val origin=profile.origin.toString().encodeToByteArray()
        val token=profile.token.encodeToByteArray()
        val plain=ByteBuffer.allocate(4+origin.size+token.size+AlertSecrets.KEY_BYTES)
            .putInt(origin.size).put(origin).put(token).put(secrets.historyKeys).array()
        origin.fill(0)
        token.fill(0)
        val sealed=try { cipher.doFinal(plain) } finally { plain.fill(0) }
        val stream=file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(sealed)
            file.finishWrite(stream)
        } catch(e:Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun load(binding:AlertBinding):AlertSecrets {
        check(user.isUserUnlocked)
        require(file.baseFile.length() in 29L..32768L)
        val data=file.readFully()
        val key=store.getKey(alias,null) as? SecretKey ?: throw Problem(Fault.STORAGE)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data,0,12))
        cipher.updateAAD(binding.aad())
        val plain=cipher.doFinal(data,12,data.size-12)
        return try {
            val split=4+ByteBuffer.wrap(plain).int
            val end=plain.size-AlertSecrets.KEY_BYTES
            require(split in 5 until end)
            val credential=AlertCredential.restore(plain.decodeToString(4,split),plain.decodeToString(split,end))
            require(!binding.matches(AlertAccount.from(credential.profile)))
            AlertSecrets(credential,plain.copyOfRange(end,plain.size))
        } finally { plain.fill(0) }
    }

    // Keep the 1.2.0 envelope unchanged. Selection changes use the same
    // per-install key with independent AAD and never rewrite the credential.
    private fun selectionKey():SecretKey {
        check(user.isUserUnlocked)
        return store.getKey(alias,null) as? SecretKey ?: throw Problem(Fault.STORAGE)
    }

    fun sealTargets(binding:AlertBinding,targets:AlertTargets):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,selectionKey())
        cipher.updateAAD(binding.aad()+"/targets".encodeToByteArray())
        check(cipher.iv.size==12)
        val plain=(targets.nodes.joinToString(",")+"\n"+targets.users.joinToString(",")).encodeToByteArray()
        return try { Base64.getEncoder().encodeToString(cipher.iv+cipher.doFinal(plain)) }
        finally { plain.fill(0) }
    }

    fun openTargets(binding:AlertBinding,encoded:String):AlertTargets {
        require(encoded.length in 40..8192)
        val data=Base64.getDecoder().decode(encoded)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,selectionKey(),GCMParameterSpec(128,data,0,12))
        cipher.updateAAD(binding.aad()+"/targets".encodeToByteArray())
        val plain=cipher.doFinal(data,12,data.size-12)
        return try {
            val parts=plain.decodeToString().split('\n')
            require(parts.size==2)
            fun ids(value:String)=if(value.isEmpty())emptySet() else value.split(',').toSet()
            AlertTargets(ids(parts[0]),ids(parts[1]))
        } finally { plain.fill(0) }
    }

    fun delete() {
        try { file.delete() } finally { store.deleteEntry(alias) }
        check(!exists && !store.containsAlias(alias))
    }
}
