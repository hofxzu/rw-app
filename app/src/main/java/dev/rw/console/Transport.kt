package dev.rw.console

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val PANEL_VERSION = "3.4.11"
const val BACKEND_SHA = "1f64d22b5e1c44968a0ec4a7f29d97fd7d871dd0"
const val FRONTEND_SHA = "a0a132546eb3651ab55c9d62ff0e83e716d600c1"
const val STABLE_BACKEND_SHA = "6853666801d6d1925b6aec55824106100485777a"
const val STABLE_FRONTEND_SHA = "20fabab0d788af97273d646614c6b9980f6f29d1"
enum class PanelEdition(val label:String) { DEV("dev"), STABLE("stable") }
enum class Fault {
    ADDRESS, TOKEN, NETWORK, TIMEOUT, CERTIFICATE, UNAUTHORIZED, FORBIDDEN, VERSION,
    REDIRECT, MISSING, METADATA_MISSING, VALIDATION, RATE_LIMIT, SERVER, FORMAT, STORAGE, UNKNOWN_WRITE, UNSUPPORTED,
    LOGIN_INPUT, LOGIN_DISABLED, LOGIN_REJECTED, LOGIN_UNSUPPORTED, LOGIN_STEP, ADMIN_RESTRICTED, SESSION_EXPIRED, COUNT_CHANGED, STALE_FORM, JOB_FAILED, JOB_MISSING, GEO_FAILED
}
class Problem(val fault: Fault) : Exception(fault.name)

enum class SessionKind { API, ADMIN }

class Profile private constructor(
    val origin: HttpUrl, internal val token: String, val kind: SessionKind, val expiresAt: Long?
) {
    override fun toString() = "Profile(redacted)"
    companion object {
        fun origin(address: String): HttpUrl {
            val value = address.trim()
            val u = value.toHttpUrlOrNull()
            if (u == null || !u.isHttps || u.username.isNotEmpty() || u.password.isNotEmpty() ||
                u.query != null || u.fragment != null ||
                !Regex("""(?i)https://[^/@\\\s?#]+(?:/api)?/?""").matches(value)
            ) throw Problem(Fault.ADDRESS)
            return u.newBuilder().encodedPath("/").build()
        }
        fun create(address: String, token: String) =
            checked(origin(address), token.trim().removePrefix("Bearer ").trim(), SessionKind.API)

        internal fun admin(origin: HttpUrl, token: String) = checked(origin,token,SessionKind.ADMIN)

        internal fun claims(bare:String):JsonObject? {
            if(bare.length !in 12..8192)return null
            val parts=bare.split('.')
            return if(parts.size==3) runCatching {
                parseBoundedJson(Base64.getUrlDecoder().decode(parts[1]).decodeToString()).obj()
            }.getOrNull() else null
        }

        // Decoded claims can only shorten a session or reject the wrong kind. The server grants access.
        private fun checked(root: HttpUrl, bare: String, kind: SessionKind): Profile {
            val fault = if (kind==SessionKind.API) Fault.TOKEN else Fault.LOGIN_STEP
            if (!bare.matches(Regex("[a-zA-Z0-9._~+/=-]{12,8192}"))) throw Problem(fault)
            val hints=claims(bare)
            val role = hints?.text("role").orEmpty()
            if (role.isNotEmpty() && role!=kind.name) throw Problem(fault)
            val expires = hints?.number("exp")?.takeIf { it in 1..253402300799L }?.times(1000)
            return Profile(root,bare,kind,expires)
        }
    }
}
interface Gateway {
    suspend fun exchange(method: String, path: String, query: Map<String, String> = emptyMap(), body: JsonElement? = null): JsonElement
    suspend fun get(path: String, query: Map<String, String> = emptyMap()) = exchange("GET",path,query)
    // Called only after the caller validated a complete device page sequence.
    fun devicePassComplete() {}
}

private class SingleBody(private val bytes: ByteArray) : RequestBody() {
    override fun contentType() = "application/json; charset=utf-8".toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
    override fun isOneShot() = true
    fun clear() = bytes.fill(0)
}

internal fun defaultHttp() = OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS)
    .readTimeout(15,TimeUnit.SECONDS).callTimeout(22,TimeUnit.SECONDS)

private fun secureClient(builder: OkHttpClient.Builder) = builder.build().newBuilder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .cookieJar(CookieJar.NO_COOKIES).cache(null)
    .addNetworkInterceptor { chain ->
        val req = chain.request()
        if (req.tag(AtomicBoolean::class.java)?.getAndSet(true)==true) throw IOException("Repeated exchange refused")
        chain.proceed(req)
    }.build()

class HttpsGateway private constructor(internal val profile: Profile, private val client: OkHttpClient) : Gateway {
    constructor(profile: Profile, builder: OkHttpClient.Builder = defaultHttp()) : this(profile,secureClient(builder))

    override suspend fun exchange(method: String, path: String, query: Map<String,String>, body: JsonElement?): JsonElement {
        require(method in setOf("GET","POST","DELETE","PATCH","PUT"))
        require(path.matches(Regex("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*")))
        val group = path.substringBefore('/')
        require(group !in setOf("auth","node-ssh","sub"))
        if (group in setOf("passkeys","tokens","remnawave-settings")) {
            require(profile.kind == SessionKind.ADMIN && path!="tokens/ott")
        }
        if (profile.expiresAt?.let { it<=System.currentTimeMillis() }==true) throw Problem(Fault.SESSION_EXPIRED)
        return client.send(profile.origin,method,path,profile,query,body)
    }

    companion object {
        suspend fun login(address: String, username: String, password: String,
                          builder: OkHttpClient.Builder = defaultHttp()): HttpsGateway {
            val origin = Profile.origin(address)
            if (username.isBlank() || password.isEmpty()) throw Problem(Fault.LOGIN_INPUT)
            val client = secureClient(builder)
            val status = client.send(origin,"GET","auth/status").obj()
            if (!status.containsKey("isLoginAllowed")) throw Problem(Fault.LOGIN_UNSUPPORTED)
            if (!status.flag("isLoginAllowed") || !status.child("authentication").child("password").flag("enabled"))
                throw Problem(Fault.LOGIN_DISABLED)
            val response = client.send(origin,"POST","auth/login",body=buildJsonObject {
                put("username",username)
                put("password",password)
            })
            val issued = (response as? JsonObject)?.text("accessToken").orEmpty()
            if (issued.isEmpty()) throw Problem(Fault.LOGIN_STEP)
            return HttpsGateway(Profile.admin(origin,issued),client)
        }
    }
}

// One isolated client per alert scan. Reuse the TLS policy, bounded decoder
// and cancellation handling only. No management gateway or session fallback.
internal class NotificationGateway(
    private val credential:AlertCredential,builder:OkHttpClient.Builder=defaultHttp()
):Gateway {
    private val profile=credential.profile
    private val client=secureClient(builder)
    private val reads=mutableMapOf<AlertSource,Int>()
    private var devicePass=0
    private var devicePassReads=0

    override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
        require(method=="GET" && body==null)
        val source=requireNotNull(credential.routes.firstOrNull { it.path==path })
        val calls=reads[source] ?: 0
        val allowed=when(source) {
            AlertSource.USERS -> {
                val start=requireNotNull(query["start"]?.toIntOrNull())
                require(start in 0..Int.MAX_VALUE-ALERT_PAGE_SIZE && calls<ALERT_PAGES)
                UserFilter(start=start,desc=false).query(ALERT_PAGE_SIZE)
            }
            AlertSource.DEVICES -> {
                require(calls<ALERT_DEVICE_REQUESTS)
                require(devicePass in 0 until ALERT_DEVICE_PASSES)
                require(devicePassReads in 0 until ALERT_DEVICE_PAGES)
                alertDeviceQuery(devicePassReads*ALERT_DEVICE_PAGE_SIZE)
            }
            else -> {
                require(calls==0)
                emptyMap()
            }
        }
        require(query==allowed)
        reads[source]=calls+1
        if(source==AlertSource.DEVICES)devicePassReads++
        if(checkNotNull(profile.expiresAt)<=System.currentTimeMillis())throw Problem(Fault.SESSION_EXPIRED)
        if(credential.declared?.contains(source)==false)throw Problem(Fault.FORBIDDEN)
        return client.send(profile.origin,"GET",path,profile,allowed,notification=true)
    }

    override fun devicePassComplete() {
        require(AlertSource.DEVICES in credential.routes)
        require(devicePass in 0 until ALERT_DEVICE_PASSES)
        require(devicePassReads in 1..ALERT_DEVICE_PAGES)
        devicePass++
        devicePassReads=0
    }
}

private suspend fun OkHttpClient.send(
    origin: HttpUrl, method: String, path: String, profile: Profile?=null,
    query: Map<String,String> = emptyMap(), body: JsonElement?=null, notification:Boolean=false
): JsonElement = suspendCancellableCoroutine { continuation ->
    val url = origin.newBuilder().addPathSegment("api").addPathSegments(path)
    query.forEach { (name,value) -> url.addQueryParameter(name,value) }
    val payload = if (method=="GET") null else SingleBody((body?.toString()?:"").encodeToByteArray())
    // A geocheck POST starts a remote job even though its token scope is read.
    // Keep pure SRR/usage/connection reads separate from a lost job submission.
    val geoSubmit=method=="POST" && geoScope(method,path)!=null
    val write = profile!=null && payload!=null && (geoSubmit || connectionScope(method,path)==null && !isGroupUsageRead(method,path) && !(method=="POST" && path in setOf("users/resolve",srrTestPath)))
    val request = Request.Builder().url(url.build())
        .apply { if (profile!=null) header("Authorization","Bearer "+profile.token) }
        .header("Accept","application/json").header("Cache-Control","no-store")
        .tag(AtomicBoolean::class.java,AtomicBoolean()).method(method,payload).build()
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            payload?.clear()
            continuation.resumeWithException(Problem(e.asFault(write)))
        }
        override fun onResponse(call: Call, response: Response) {
            payload?.clear()
            try {
                val value = response.use { it.decode(profile,write,notification) }
                continuation.resume(value)
            } catch (e: IOException) {
                continuation.resumeWithException(Problem(e.asFault(write)))
            } catch (e: SerializationException) {
                continuation.resumeWithException(Problem(if(write) Fault.UNKNOWN_WRITE else Fault.FORMAT))
            } catch (e: Problem) {
                val fault=when {
                    write && e.fault==Fault.FORMAT -> Fault.UNKNOWN_WRITE
                    profile==null && e.fault==Fault.FORMAT -> Fault.LOGIN_UNSUPPORTED
                    else -> e.fault
                }
                continuation.resumeWithException(Problem(fault))
            }
        }
    })
}

private fun Response.decode(profile: Profile?, write: Boolean,notification:Boolean): JsonElement = when(code) {
    204 -> JsonNull
    in 200..299 -> {
        val source = body?.source() ?: throw Problem(Fault.FORMAT)
        if (source.request(8L*1024*1024+1)) throw Problem(Fault.FORMAT)
        val content = source.readUtf8()
        if (content.isBlank() && write) JsonNull
        else (parseBoundedJson(content) as? JsonObject)?.get("response") ?: throw Problem(Fault.FORMAT)
    }
    in 300..399 -> throw Problem(Fault.REDIRECT)
    401 -> throw Problem(when(profile?.kind) {
        SessionKind.API -> Fault.UNAUTHORIZED
        SessionKind.ADMIN -> Fault.SESSION_EXPIRED
        null -> Fault.LOGIN_REJECTED
    })
    403 -> {
        // This is a specific stable/dev backend ForbiddenException (request-auth.service.ts).
        // A proxy/unknown 403 or a different error field is not evidence of this refusal.
        val refused = profile?.kind==SessionKind.ADMIN && runCatching {
            (parseBoundedJson(peekBody(4096).string()) as? JsonObject)?.text("message")==
                "For API requests you must create own API-token in the admin dashboard."
        }.getOrDefault(false)
        throw Problem(when {
            refused -> Fault.ADMIN_RESTRICTED
            profile==null -> Fault.LOGIN_REJECTED
            else -> Fault.FORBIDDEN
        })
    }
    404,405 -> {
        val missingMetadata=code==404 && profile!=null && request.method=="GET" &&
            isMetadataReadPath(request.url.encodedPath) && isMetadataAbsent(peekBody(4096).string())
        throw Problem(if(profile==null)Fault.LOGIN_UNSUPPORTED else if(missingMetadata)Fault.METADATA_MISSING else Fault.MISSING)
    }
    400,409,422 -> throw Problem(if(profile==null) Fault.LOGIN_REJECTED else Fault.VALIDATION)
    429 -> throw Problem(Fault.RATE_LIMIT)
    else -> throw Problem(when {
        write -> Fault.UNKNOWN_WRITE
        notification && code !in 500..599 -> Fault.VALIDATION
        else -> Fault.SERVER
    })
}
private fun IOException.asFault(write: Boolean): Fault {
    val causes = generateSequence<Throwable>(this) { it.cause }.take(12)
    return when {
        this is SSLException && causes.any {
            it is javax.net.ssl.SSLPeerUnverifiedException || it is java.security.cert.CertificateException ||
                it is java.security.cert.CertPathValidatorException
        } -> Fault.CERTIFICATE
        write -> Fault.UNKNOWN_WRITE
        causes.any { it is InterruptedIOException } -> Fault.TIMEOUT
        else -> Fault.NETWORK
    }
}

suspend fun Gateway.checkVersion(): PanelEdition {
    val result = try { get("system/metadata") } catch (e: Problem) {
        throw if (e.fault==Fault.MISSING) Problem(Fault.VERSION) else e
    }
    val version = result.obj().text("version").removePrefix("v")
    val git = result.obj().child("git")
    if(version != PANEL_VERSION) throw Problem(Fault.VERSION)
    // Native API compatibility depends on the backend, not on the separately built Web UI.
    return when(git.child("backend").text("commitSha")) {
        BACKEND_SHA -> PanelEdition.DEV
        STABLE_BACKEND_SHA -> PanelEdition.STABLE
        else -> throw Problem(Fault.VERSION)
    }
}
