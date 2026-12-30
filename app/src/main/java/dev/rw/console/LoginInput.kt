package dev.rw.console

import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/** Add a default scheme only for bare panel origins. Explicit non-HTTPS stays invalid. */
internal fun panelAddress(raw:String):String {
    val trimmed=raw.trim()
    return if(trimmed.isEmpty() || "://" in trimmed || trimmed.startsWith("//"))trimmed
    else "https://$trimmed"
}

/** A single sign-in submission has exactly one destination and one credential. No fallback. */
class LoginInput private constructor(
    private val address:String,private val username:String,private val secret:String,
    private val keyProfile:Profile?
) {
    val canSave get()=keyProfile!=null
    internal val alertAccount get()=AlertAccount.from(keyProfile)
    override fun toString()="LoginInput(redacted)"
    suspend fun authenticate(http:OkHttpClient.Builder) =
        keyProfile?.let { HttpsGateway(it,http) } ?: HttpsGateway.login(address,username,secret,http)
    companion object {
        fun prepare(address:String,username:String,secret:String):LoginInput {
            val origin=Profile.origin(panelAddress(address)).toString()
            if(secret.isBlank()) throw Problem(Fault.LOGIN_INPUT)
            val role=Profile.claims(secret.trim().removePrefix("Bearer ").trim())?.text("role")
            if(username.isNotBlank()) {
                if(!role.isNullOrEmpty())throw Problem(Fault.LOGIN_INPUT)
                return LoginInput(origin,username,secret,null)
            }
            // The pinned deployment issues role-bearing JWTs. Never send a bare password as a bearer.
            if(role!=SessionKind.API.name) throw Problem(Fault.LOGIN_INPUT)
            return LoginInput(origin,"","",Profile.create(origin,secret))
        }
    }
}

enum class Access { UNKNOWN, ALLOWED, DENIED }

/** Evidence for this session only, scoped to the exact method and resource. Never probe with writes. */
class ObservedGateway(private val delegate:Gateway):Gateway {
    private val outcomes=ConcurrentHashMap<String,Access>()
    private fun key(method:String,path:String)=connectionScope(method,path) ?: "$method $path"
    fun access(method:String,path:String)=outcomes[key(method,path)] ?: Access.UNKNOWN
    override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
        val key=key(method,path)
        if(method!="GET" && outcomes[key]==Access.DENIED)throw Problem(Fault.FORBIDDEN)
        return try {
            val value=delegate.exchange(method,path,query,body)
            outcomes[key]=Access.ALLOWED
            value
        } catch(e:Problem) {
            if(e.fault==Fault.FORBIDDEN || e.fault==Fault.ADMIN_RESTRICTED)outcomes[key]=Access.DENIED
            throw e
        }
    }
}
