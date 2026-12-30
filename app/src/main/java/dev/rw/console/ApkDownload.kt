package dev.rw.console

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okio.ByteString.Companion.toByteString
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext

internal enum class ApkIssue {
    NETWORK, LIMITED, SOURCE, SIZE, HASH, STORAGE, PACKAGE, VERSION, SIGNATURE, INSTALLER, CANCELLED
}
internal class ApkFailure(val issue:ApkIssue):Exception(issue.name)
internal class CheckedApk(val release:ReleaseApk,val file:File,val sha256:String)

private const val RESERVE=16L*1024*1024
private const val SPACE_CHECK_INTERVAL=4L*1024*1024
private val downloadLock=Mutex()

private fun copyChecked(input:InputStream,out:OutputStream?,size:Long,context:CoroutineContext,
                        progress:(Long)->Unit):String {
    val digest=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(64*1024)
    var count=0L
    var percent=0L
    while(true) {
        context.ensureActive()
        val n=input.read(buffer)
        if(n<0)break
        count+=n
        if(count>size)throw ApkFailure(ApkIssue.SIZE)
        try { out?.write(buffer,0,n) } catch(_:IOException) { throw ApkFailure(ApkIssue.STORAGE) }
        digest.update(buffer,0,n)
        if(count*100/size!=percent) {
            percent=count*100/size
            progress(count)
        }
    }
    if(count!=size)throw ApkFailure(ApkIssue.SIZE)
    return digest.digest().toByteString().hex()
}

// Re-read private cache contents when returning from Android's source permission settings.
internal suspend fun CheckedApk.recheck(verify:(File)->Unit)=withContext(Dispatchers.IO) {
    if(!file.isFile || file.length()!=release.asset.size)throw ApkFailure(ApkIssue.SIZE)
    val digest=try {
        file.inputStream().use { copyChecked(it,null,release.asset.size,coroutineContext) {} }
    } catch(_:IOException) { throw ApkFailure(ApkIssue.STORAGE) }
    if(digest!=sha256)throw ApkFailure(ApkIssue.HASH)
    verify(file)
}

internal class ApkDownload(private val client:OkHttpClient) {
    init { require(!client.followRedirects && !client.followSslRedirects) }

    suspend fun fetch(release:ReleaseApk,cache:File,verify:(File)->Unit,progress:(Long)->Unit):CheckedApk =
        withContext(Dispatchers.IO) {
            downloadLock.withLock {
                try {
                    withTimeoutOrNull(4*60_000L) { save(release,cache,verify,progress) }
                        ?: throw ApkFailure(ApkIssue.NETWORK)
                } catch(_:IOException) { throw ApkFailure(ApkIssue.STORAGE) }
            }
        }

    private suspend fun save(release:ReleaseApk,cache:File,verify:(File)->Unit,progress:(Long)->Unit):CheckedApk {
        val root=File(cache,"app-updates")
        val ready=File(root,"ready")
        if(!ready.mkdirs() && !ready.isDirectory)throw ApkFailure(ApkIssue.STORAGE)
        // The mutex makes abandoned partials from a killed process safe to remove. Never reuse a granted URI.
        root.listFiles()?.filter { it.name.startsWith("rw-") && it.name.endsWith(".part.apk") }?.forEach { it.delete() }
        ready.listFiles()?.filter { it.name.startsWith("rw-") && it.extension=="apk" }
            ?.sortedByDescending { it.lastModified() }?.drop(1)?.forEach { it.delete() }
        val apk=release.asset
        if(root.usableSpace<apk.size+RESERVE)throw ApkFailure(ApkIssue.STORAGE)
        var expected=apk.digest
        for(sidecar in release.checksums) {
            val bytes=ByteArrayOutputStream()
            transfer(sidecar,bytes) {}
            val hash=release.checksum(sidecar,bytes.toString("UTF-8")) ?: throw ApkFailure(ApkIssue.HASH)
            if(expected!=null && expected!=hash)throw ApkFailure(ApkIssue.HASH)
            expected=hash
        }
        // PackageManager needs an .apk suffix. Partials are outside the FileProvider's only shared directory.
        val temp=File.createTempFile("rw-",".part.apk",root)
        try {
            val hash=temp.outputStream().use { out->
                var nextCheck=SPACE_CHECK_INTERVAL
                val value=transfer(apk,out) { written->
                    if(written>=nextCheck) {
                        if(root.usableSpace<apk.size-written+RESERVE)throw ApkFailure(ApkIssue.STORAGE)
                        nextCheck=written+SPACE_CHECK_INTERVAL
                    }
                    progress(written)
                }
                out.fd.sync()
                value
            }
            if(expected!=null && expected!=hash)throw ApkFailure(ApkIssue.HASH)
            if(temp.length()!=apk.size)throw ApkFailure(ApkIssue.SIZE)
            if(!temp.setReadOnly())throw ApkFailure(ApkIssue.STORAGE)
            currentCoroutineContext().ensureActive()
            verify(temp)
            currentCoroutineContext().ensureActive()
            val target=File(ready,temp.name.removeSuffix(".part.apk")+".apk")
            Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
            return CheckedApk(release,target,hash)
        } finally {
            temp.delete()
        }
    }

    private suspend fun transfer(asset:ReleaseApk.Asset,out:OutputStream,progress:(Long)->Unit):String {
        val context=currentCoroutineContext()
        var url=asset.url
        var hops=0
        while(true) {
            context.ensureActive()
            val request=Request.Builder().url(url).header("User-Agent","RW-App")
                .header("Accept","application/octet-stream").header("Accept-Encoding","identity")
                .header("Cache-Control","no-store").build()
            val result=try {
                client.newCall(request).readCancellable { response->
                    when(response.code) {
                        301,302,303,307,308 -> {
                            val location=response.headers.values("Location").singleOrNull() ?: throw ApkFailure(ApkIssue.SOURCE)
                            url=assetRedirect(location,hops++) ?: throw ApkFailure(ApkIssue.SOURCE)
                            null
                        }
                        403,429 -> throw ApkFailure(ApkIssue.LIMITED)
                        200 -> {
                            val body=response.body ?: throw ApkFailure(ApkIssue.SIZE)
                            if(response.header("Content-Range")!=null || response.headers.values("Content-Encoding").any { it!="identity" } ||
                                response.headers.values("Content-Length").any { it.toLongOrNull()!=asset.size } ||
                                body.contentLength().let { it!=-1L && it!=asset.size })throw ApkFailure(ApkIssue.SIZE)
                            copyChecked(body.byteStream(),out,asset.size,context,progress)
                        }
                        else -> throw ApkFailure(ApkIssue.NETWORK)
                    }
                }
            } catch(_:EOFException) { throw ApkFailure(ApkIssue.SIZE) }
            catch(_:IOException) { throw ApkFailure(ApkIssue.NETWORK) }
            if(result!=null) {
                if(asset.digest!=null && result!=asset.digest)throw ApkFailure(ApkIssue.HASH)
                return result
            }
        }
    }

    // Always on Dispatchers.IO. Cancellation closes the active socket even during a blocking body read.
    private suspend fun Call.readCancellable(read:(Response)->String?):String?=suspendCancellableCoroutine { continuation->
        continuation.invokeOnCancellation { cancel() }
        continuation.resumeWith(runCatching { execute().use(read) })
    }
}
