package dev.rw.console

import kotlinx.serialization.json.*
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class AppUpdatesTest {
    private val current=version("1.0.0")
    private val page="https://github.com/hofxzu/rw-app/releases/tag/"

    private fun version(tag:String)=checkNotNull(AppVersion.parse(tag))
    private fun release(tag:String="v1.2.3",url:String=page+tag)=buildJsonObject {
        put("tag_name",tag)
        put("html_url",url)
        put("draft",false)
        put("prerelease",false)
        put("name","RW App 99.0.0")
        put("body","[Download](https://example.invalid/untrusted.apk)")
        putJsonArray("assets") {
            addJsonObject { put("browser_download_url","https://example.invalid/other.apk") }
        }
    }.toString()

    private fun decode(text:String,code:Int=200,extraHeaders:Map<String,String> = emptyMap())=Response.Builder()
        .request(AppReleases.request).apply { extraHeaders.forEach { (key,value)->header(key,value) } }
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture").body(text.toResponseBody()).build()
        .use { AppReleases.decode(it,current) }

    @Test fun versionOrderIsNumericAtEveryPosition() {
        val ordered=listOf("0.0.0","1.0.9","v1.0.10","1.9.100","1.10.0","9.99.99","v10.0.0")
        for((a,b) in ordered.zipWithNext()) {
            assertTrue(version(a)<version(b))
            assertTrue(version(b)>version(a))
        }
        assertEquals(0,current.compareTo(version("v1.0.0")))
        for(tag in listOf("1.0.0","v1.0.0","v0.99.999"))assertSame(AppUpdate.Current,decode(release(tag)))
    }

    @Test fun onlyInstalledVersionsCanHaveBuildSuffixes() {
        for(suffix in listOf("-debug","-beta.3","-optimized","+71")) {
            val name="1.0.0$suffix"
            assertEquals("1.0.0",AppVersion.installed(name)?.number)
            assertNull(AppVersion.parse(name))
        }
        assertEquals("1.0.0",AppVersion.installed("1.0.0")?.number)
        for(tag in listOf("","v1","1.0","1.0.0.1","v1.00.0","-1.0.0","1.+2.0","１.2.3",
            " v1.2.3","1.2.3\n","v1.2.3-rc.1","2147483648.0.0","1.2.3/../4","1.2.3%2F")) {
            assertNull(tag,AppVersion.parse(tag))
            assertSame(tag,AppUpdate.Failed,decode(release(tag)))
        }
    }

    @Test fun requestIsAnonymousAndHasOnlyOneFixedDestination() {
        val request=AppReleases.request
        assertEquals("GET",request.method)
        assertEquals("https://api.github.com/repos/hofxzu/rw-app/releases/latest",request.url.toString())
        assertNull(request.body)
        assertEquals(setOf("Accept","User-Agent","Cache-Control"),request.headers.names())
        assertEquals("application/vnd.github+json",request.header("Accept"))
        assertEquals("RW-App",request.header("User-Agent"))
        assertEquals("no-store",request.header("Cache-Control"))
    }

    @Test fun onlyTheStableTagDeterminesTheVersionAndReleasePage() {
        for(tag in listOf("1.2.3","v1.2.3")) {
            val update=decode(release(tag)) as AppUpdate.Available
            assertEquals("1.2.3",update.version.number)
            assertEquals(page+tag,update.version.releasePage)
        }
        for(flag in listOf("draft","prerelease")) {
            val field="\"$flag\":false"
            assertSame(AppUpdate.NoRelease,decode(release().replace(field,"\"$flag\":true")))
            for(value in listOf("\"false\"","null","0","{}")) {
                assertSame(AppUpdate.Failed,decode(release().replace(field,"\"$flag\":$value")))
            }
        }
    }

    @Test fun rejectsMalformedMissingAndUnboundedData() {
        for(key in listOf("tag_name","html_url","draft","prerelease")) {
            assertSame(AppUpdate.Failed,decode(release().replace("\"$key\"","\"missing\"")))
        }
        for(text in listOf("", "not JSON","{}","[]","null","{",release().replace("\"v1.2.3\"","123"),
            "[".repeat(JSON_NESTING_LIMIT+1)+"0"+"]".repeat(JSON_NESTING_LIMIT+1),
            release()+" ".repeat(512*1024))) {
            assertSame(AppUpdate.Failed,decode(text))
        }
    }

    @Test fun refusesAnyPageExceptTheExactOfficialTagUrl() {
        val url=page+"v1.2.3"
        for(unsafe in listOf("","intent://example.invalid","javascript:alert(1)",
            url.replace("https:","http:"),url.replace("github.com","github.com.example.invalid"),
            url.replace("github.com","github.com@example.invalid"),url.replace("github.com","user@github.com"),
            url.replace("github.com","github.com:443"),url.replace("hofxzu","other"),url.replace("rw-app","rw-app-fork"),
            page+"v1.2.4",page+"../tag/v1.2.3",page+"%761.2.3",url+"/",url+"?download=1",url+"#asset",url+"\n")) {
            assertSame(unsafe,AppUpdate.Failed,decode(release(url=unsafe)))
        }
    }

    @Test fun errorsNeverBecomeUpdatesEvenWithAValidReleaseBody() {
        assertSame(AppUpdate.Restricted,decode(release(),403))
        assertSame(AppUpdate.RateLimited,decode(release(),403,mapOf("X-RateLimit-Remaining" to "0")))
        assertSame(AppUpdate.RateLimited,decode(release(),403,mapOf("Retry-After" to "60")))
        assertSame(AppUpdate.RateLimited,decode(release(),429))
        assertSame(AppUpdate.NoRelease,decode(release(),404))
        for(code in listOf(204,301,302,307,308,401,500,503))assertSame(AppUpdate.Failed,decode(release(),code))
        assertSame(AppUpdate.Offline,AppReleases.failure(UnknownHostException()))
        assertSame(AppUpdate.Offline,AppReleases.failure(ConnectException()))
        assertSame(AppUpdate.Timeout,AppReleases.failure(SocketTimeoutException()))
        assertSame(AppUpdate.Failed,AppReleases.failure(EOFException()))
        assertSame(AppUpdate.Failed,AppReleases.failure(SSLHandshakeException("fixture")))
    }
}
