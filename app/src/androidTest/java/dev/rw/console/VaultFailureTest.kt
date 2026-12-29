package dev.rw.console

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/** Synthetic malformed storage; never touches a real profile or an existing Keystore key. */
@RunWith(AndroidJUnit4::class)
class VaultFailureTest {
    @Test fun missingKeyAndMalformedCiphertextFailClosed() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName.endsWith(".debug"))
        val store=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        assumeTrue(!Vault(app).exists && !store.containsAlias("rw.connection.v1") && !store.containsAlias("rw.enrollment.v1"))
        val folder=File(app.cacheDir,"vault-test-"+java.util.UUID.randomUUID()).apply {check(mkdir())}
        val context=object:ContextWrapper(app) {override fun getNoBackupFilesDir()=folder}
        val vault=Vault(context)
        val file=File(folder,"connection.v1")
        try {
            assertFalse(vault.exists)
            assertTrue(runCatching {vault.load()}.isFailure)
            file.writeBytes(byteArrayOf(12,1))
            assertTrue(vault.exists)
            assertTrue(runCatching {vault.load()}.isFailure)
            file.writeBytes(ByteArray(32).apply {this[0]=12})
            assertEquals(Fault.STORAGE,(runCatching {vault.load()}.exceptionOrNull() as Problem).fault)
            vault.delete()
            assertFalse(vault.exists)
            assertFalse(store.containsAlias("rw.connection.v1"))
        } finally {folder.deleteRecursively()}
    }
}
