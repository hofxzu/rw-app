package dev.rw.console

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One opt-in connection. Both the endpoint and bearer are authenticated ciphertext. */
class Vault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "connection.v1"))
    private val alias = "rw.connection.v1"
    private val enrollmentAlias = "rw.enrollment.v1"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val exists get() = file.baseFile.exists()

    // Called after successful sign-in only. A fresh encryption has a new IV,
    // even when the same panel is saved again. No hash of a plaintext secret.
    @Synchronized internal fun connectionStamp():String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(file.readFully()))

    private fun key(create: Boolean): SecretKey {
        (store.getKey(alias,null) as? SecretKey)?.let { return it }
        if (!create) throw Problem(Fault.STORAGE)
        val spec = KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(60,KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            spec.setUserAuthenticationValidityDurationSeconds(60)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(spec.build())
            generateKey()
        }
    }

    @Synchronized fun save(profile: Profile) {
        require(profile.kind == SessionKind.API)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true))
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeUTF(profile.origin.toString())
            it.writeUTF(profile.token)
        }
        val plain = buffer.toByteArray()
        val sealed = try { cipher.doFinal(plain) } finally { plain.fill(0) }
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv.size)
            stream.write(cipher.iv)
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized fun load(): Profile {
        val data = file.readFully()
        val n = data.first().toInt()
        require(n==12 && data.size>n+17)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,data,1,n))
        val plain = cipher.doFinal(data,n+1,data.size-n-1)
        return try {
            DataInputStream(ByteArrayInputStream(plain)).use { Profile.create(it.readUTF(),it.readUTF()) }
        } finally { plain.fill(0) }
    }

    // This separate per-use key holds no data. Enrollment invalidates it, ending the grace period.
    @Synchronized fun watchEnrollment():Boolean = runCatching {
        val spec=KeyGenParameterSpec.Builder(enrollmentAlias,KeyProperties.PURPOSE_ENCRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
        sameEnrollment()
    }.getOrDefault(false)

    @Synchronized fun sameEnrollment():Boolean = runCatching {
        val monitor=store.getKey(enrollmentAlias,null) as? SecretKey ?: return false
        Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE,monitor)
        true
    }.getOrDefault(false)

    @Synchronized fun delete() {
        file.delete()
        store.deleteEntry(alias)
        store.deleteEntry(enrollmentAlias)
        check(!exists && !store.containsAlias(alias))
    }
}
