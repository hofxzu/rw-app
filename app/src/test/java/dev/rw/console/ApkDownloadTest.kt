package dev.rw.console

import android.content.pm.PackageManager
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkDownloadTest {
    @get:Rule val folder=TemporaryFolder()
    private val version=checkNotNull(AppVersion.parse("v1.2.3"))
    private val name="RW-App-1.2.3.apk"
    private val base="https://github.com/hofxzu/rw-app/releases/download/v1.2.3/"
    private val cdn="https://release-assets.githubusercontent.com/github-production-release-asset/123/abc-123?sig=fixture"
    private val hash="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // abc

    private fun asset(file:String=name,url:String=base+file,size:Long=3,digest:String?="sha256:$hash")=buildJsonObject {
        put("name",file);put("browser_download_url",url);put("size",size);put("state","uploaded")
        if(digest!=null)put("digest",digest)
    }
    private fun select(vararg rows:JsonObject)=ReleaseApk.select(version,JsonArray(rows.toList()))
    private fun reply(request:Request,text:String="abc",code:Int=200,location:String?=null,chunked:Boolean=false)=Response.Builder()
        .protocol(Protocol.HTTP_1_1).request(request).message("fixture").code(code)
        .body(if(chunked)Buffer().writeUtf8(text).asResponseBody() else text.toResponseBody())
        .apply { if(location!=null)header("Location",location) }.build()
    private fun download(answer:(Request)->Response)=ApkDownload(OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).addInterceptor { answer(it.request()) }.build())
    private suspend fun expect(issue:ApkIssue,block:suspend ()->Unit) {
        try { block();fail("Expected $issue") } catch(e:ApkFailure) { assertEquals(issue,e.issue) }
    }

    @Test fun onlyOneExactUploadedApkWithBoundedMetadataIsSelected() {
        val unrelated=asset("RW-App-1.2.3-debug.apk")
        assertNull(select(unrelated))
        assertNull(select(asset(),asset()))
        assertEquals(base+name,select(unrelated,asset())?.asset?.url.toString())
        for(url in listOf(cdn,base+name+"?x=1",base+name+"#fragment",base+"../v1.2.3/"+name,
            base.replace("hofxzu","other")+name,base.replace("github.com","github.com@example.invalid")+name,
            base.replace("https:","http:")+name,base.replace("v1.2.3","v1.2.4")+name))assertNull(select(asset(url=url)))
        for(size in listOf(-1L,0L,MAX_APK_BYTES+1))assertNull(select(asset(size=size)))
        for(digest in listOf("sha256:00","sha1:$hash","sha256:"+ "g".repeat(64)))assertNull(select(asset(digest=digest)))
        assertNull(select(JsonObject(asset()+("state" to JsonPrimitive("new")))))
        assertNull(select(JsonObject(asset()+("size" to JsonPrimitive("3")))))
        assertNull(select(asset(),asset("SHA256SUMS",url="https://example.invalid/sums")))
    }

    @Test fun onlyTheNewStableReleaseCanOfferItsSelectedApk() {
        val metadata=buildJsonObject {
            put("draft",false);put("prerelease",false);put("tag_name","v1.2.3");put("html_url",version.releasePage)
            put("body","https://example.invalid/ignore.apk")
            putJsonArray("assets") { add(asset()) }
        }.toString()
        fun result(current:AppVersion)=reply(AppReleases.request,metadata).use { AppReleases.decode(it,current) }
        assertSame(AppUpdate.Current,result(version))
        val available=result(checkNotNull(AppVersion.parse("1.2.2"))) as AppUpdate.Available
        assertEquals(base+name,available.apk?.asset?.url.toString())
    }

    @Test fun redirectsAreBoundedHttpsAndOnlyToReleaseStorage() {
        assertEquals(cdn,assetRedirect(cdn,0).toString())
        assertNotNull(assetRedirect(cdn.replace("release-assets.","objects."),1))
        assertNull(assetRedirect(cdn,2))
        for(url in listOf(base+name,"/elsewhere",cdn.replace("https:","http:"),cdn+"#fragment",
            cdn.replace("release-assets.","evil."),cdn.replace("https://","https://user@"),
            cdn.replace(".com/",".com.example.invalid/"),cdn.replace(".com/",".com:8443/"),
            cdn.replace("/123/","/123/../123/"),cdn.replace("/123/","/%2e%2e/123/")))assertNull(url,assetRedirect(url,0))
    }

    @Test fun streamedRedirectPreservesPrivacyAndOnlyPublishesAfterVerification()=runBlocking {
        val requests=mutableListOf<String>()
        val client=download { req->
            requests+=req.url.toString()
            assertEquals("GET",req.method)
            assertNull(req.body)
            assertEquals(setOf("User-Agent","Cache-Control","Accept","Accept-Encoding"),req.headers.names())
            if(requests.size==1)reply(req,code=302,location=cdn) else reply(req)
        }
        val progress=mutableListOf<Long>()
        val ready=client.fetch(checkNotNull(select(asset())),folder.root,{
            assertTrue(it.name.endsWith(".part.apk"))
            assertEquals("abc",it.readText())
            assertTrue(folder.root.resolve("app-updates/ready").listFiles().orEmpty().isEmpty())
        }) { progress+=it }
        assertEquals(listOf(base+name,cdn),requests)
        assertEquals(listOf(3L),progress)
        assertEquals(hash,ready.sha256)
        assertEquals("ready",ready.file.parentFile?.name)
        assertTrue(ready.file.delete())
        ready.file.writeText("bad")
        expect(ApkIssue.HASH) { ready.recheck { fail("Modified cache must not pass") } }
    }

    @Test fun checksumsAreBoundToTheApkAndMustAgreeWithMetadata()=runBlocking {
        val sums="$hash  $name\n"
        val sidecar=asset("SHA256SUMS",size=sums.length.toLong(),digest=null)
        val apk=checkNotNull(select(asset(digest=null),sidecar))
        assertNull(apk.checksum(apk.checksums.single(),sums+sums))
        assertNull(apk.checksum(apk.checksums.single(),sums.replace(name,"other.apk")))
        val valid=download { if(it.url.toString()==base+name)reply(it) else reply(it,sums) }
        assertEquals(hash,valid.fetch(apk,folder.root,{},{}).sha256)
        val conflicting=download { reply(it,sums.replace(hash,"0".repeat(64))) }
        expect(ApkIssue.HASH) { conflicting.fetch(checkNotNull(select(asset(),sidecar)),folder.root,{},{}) }
    }

    @Test fun failuresNeverPublishAPartialOrRejectedFile()=runBlocking {
        val apk=checkNotNull(select(asset()))
        suspend fun reject(issue:ApkIssue,answer:(Request)->Response) {
            expect(issue) { download(answer).fetch(apk,folder.root,{fail("Unverified file")},{}) }
        }
        reject(ApkIssue.HASH) { reply(it,"bad") }
        for(text in listOf("ab","abcd"))for(chunked in listOf(false,true))
            reject(ApkIssue.SIZE) { reply(it,text,chunked=chunked) }
        reject(ApkIssue.SOURCE) { reply(it,code=307,location="https://example.invalid/apk") }
        reject(ApkIssue.SOURCE) { reply(it,code=302,location=cdn) }
        reject(ApkIssue.LIMITED) { reply(it,code=429) }
        reject(ApkIssue.NETWORK) { reply(it,code=503) }
        expect(ApkIssue.SIGNATURE) {
            download { reply(it) }.fetch(apk,folder.root,{throw ApkFailure(ApkIssue.SIGNATURE)},{})
        }
        assertFalse(folder.root.walk().any { it.isFile })
        expect(ApkIssue.STORAGE) {
            download { error("Storage must be checked first") }.fetch(apk,folder.newFile(),{},{})
        }
    }

    @Test fun cancellationRemovesThePartialBeforeReturning()=runBlocking {
        val payload="x".repeat(128*1024)
        val apk=checkNotNull(select(asset(size=payload.length.toLong(),digest=null)))
        val job=launch {
            download { reply(it,payload) }.fetch(apk,folder.root,{fail("Cancelled")}) { cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(folder.root.walk().any { it.isFile })
    }

    @Suppress("DEPRECATION")
    @Test fun archiveCertificateFlagsCoverAndroidNineAndTen() {
        val legacy=PackageManager.GET_SIGNATURES
        val modern=PackageManager.GET_SIGNING_CERTIFICATES
        for(sdk in 26..27)for(archive in listOf(false,true))
            assertEquals(legacy,updateIdentityFlags(sdk,archive))
        for(sdk in 28..29) {
            assertEquals(modern,updateIdentityFlags(sdk,false))
            assertEquals(legacy or modern,updateIdentityFlags(sdk,true))
        }
        for(sdk in 30..35)for(archive in listOf(false,true))
            assertEquals(modern,updateIdentityFlags(sdk,archive))
    }

    @Test fun packageVersionAndAllCurrentSignersMustMatch()=runBlocking {
        fun identity(id:String="dev.rw.console",name:String="1.2.3",code:Long=2,keys:Set<String> = setOf("a","b"))=
            ApkIdentity(id,name,code,keys)
        val current=identity(name="1.0.0",code=1)
        verifyIdentity(current,identity(keys=setOf("b","a")),version)
        expect(ApkIssue.PACKAGE) { verifyIdentity(current,identity(id="dev.rw.console.debug"),version) }
        expect(ApkIssue.VERSION) { verifyIdentity(current,identity(name="1.2.3-beta"),version) }
        for(code in 0L..1L)expect(ApkIssue.VERSION) { verifyIdentity(current,identity(code=code),version) }
        for(keys in listOf(emptySet(),setOf("a"),setOf("debug"),setOf("a","b","other")))
            expect(ApkIssue.SIGNATURE) { verifyIdentity(current,identity(keys=keys),version) }
    }
}
