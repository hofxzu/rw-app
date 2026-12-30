package dev.rw.console

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.*
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val REPOSITORY="hofxzu/rw-app"
private const val MAX_RELEASE_BYTES=512L*1024

internal class AppVersion private constructor(
    private val tag:String,private val major:Int,private val minor:Int,private val patch:Int
):Comparable<AppVersion> {
    val number get()="$major.$minor.$patch"
    val releasePage get()="https://github.com/$REPOSITORY/releases/tag/$tag"
    val downloadBase get()="https://github.com/$REPOSITORY/releases/download/$tag/"

    override fun compareTo(other:AppVersion)=compareValuesBy(this,other,
        AppVersion::major,AppVersion::minor,AppVersion::patch)

    companion object {
        // Only local build variants may have suffixes. Never strip a prerelease suffix from a remote tag.
        fun installed(versionName:String)=parse(versionName.substringBefore('-').substringBefore('+'))

        fun parse(tag:String):AppVersion? {
            if(tag.length !in 5..33)return null
            val parts=tag.removePrefix("v").split('.')
            if(parts.size!=3)return null
            val numbers=parts.map { part->
                val value=part.toIntOrNull() ?: return null
                if(value<0 || value.toString()!=part)return null
                value
            }
            return AppVersion(tag,numbers[0],numbers[1],numbers[2])
        }
    }
}

internal sealed interface AppUpdate {
    data object Current:AppUpdate
    class Available(val version:AppVersion,val apk:ReleaseApk?=null):AppUpdate
    data object NoRelease:AppUpdate
    data object Restricted:AppUpdate
    data object RateLimited:AppUpdate
    data object Offline:AppUpdate
    data object Timeout:AppUpdate
    data object Failed:AppUpdate
}

// No panel gateway, credentials, cookies or configurable destination.
internal object AppReleases {
    val request=Request.Builder().url("https://api.github.com/repos/$REPOSITORY/releases/latest")
        .header("Accept","application/vnd.github+json")
        .header("User-Agent","RW-App")
        .header("Cache-Control","no-store").build()
    private val client=OkHttpClient.Builder()
        .connectTimeout(8,TimeUnit.SECONDS).readTimeout(10,TimeUnit.SECONDS).callTimeout(15,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES).cache(null).build()

    val downloader by lazy {
        ApkDownload(client.newBuilder().readTimeout(20,TimeUnit.SECONDS).callTimeout(3,TimeUnit.MINUTES).build())
    }

    suspend fun check(current:AppVersion):AppUpdate=suspendCancellableCoroutine { continuation->
        val call=client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object:Callback {
            override fun onFailure(call:Call,e:IOException) {
                continuation.resume(failure(e))
            }
            override fun onResponse(call:Call,response:Response) {
                val result=try {
                    response.use { decode(it,current) }
                } catch(e:IOException) { failure(e) }
                continuation.resume(result)
            }
        })
    }

    fun failure(error:IOException):AppUpdate=when(error) {
        is InterruptedIOException -> AppUpdate.Timeout
        is UnknownHostException,is SocketException -> AppUpdate.Offline
        else -> AppUpdate.Failed
    }

    fun decode(response:Response,current:AppVersion):AppUpdate {
        when(response.code) {
            403 -> return if(response.header("X-RateLimit-Remaining")=="0" || response.header("Retry-After")!=null)
                AppUpdate.RateLimited else AppUpdate.Restricted
            429 -> return AppUpdate.RateLimited
            404 -> return AppUpdate.NoRelease
            200 -> Unit
            else -> return AppUpdate.Failed
        }
        val source=response.body?.source() ?: return AppUpdate.Failed
        if(source.request(MAX_RELEASE_BYTES+1))return AppUpdate.Failed
        val release=try {
            parseBoundedJson(source.readUtf8()) as? JsonObject ?: return AppUpdate.Failed
        } catch(_:IllegalArgumentException) { return AppUpdate.Failed }
        for(key in listOf("draft","prerelease")) {
            when(release[key]) {
                JsonPrimitive(true) -> return AppUpdate.NoRelease
                JsonPrimitive(false) -> Unit
                else -> return AppUpdate.Failed
            }
        }
        val tag=(release["tag_name"] as? JsonPrimitive)?.takeIf { it.isString } ?: return AppUpdate.Failed
        val latest=AppVersion.parse(tag.content) ?: return AppUpdate.Failed
        // Require the exact canonical page. Never open strings from notes, assets or the API itself.
        if(release["html_url"]!=JsonPrimitive(latest.releasePage))return AppUpdate.Failed
        if(latest<=current)return AppUpdate.Current
        return AppUpdate.Available(latest,ReleaseApk.select(latest,release["assets"] as? JsonArray))
    }
}
