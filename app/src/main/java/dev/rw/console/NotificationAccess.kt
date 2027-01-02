package dev.rw.console

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import java.security.MessageDigest
import java.util.Base64

// Remnawave 3.4.11, read endpoints in docs/contract.json. A scan gets
// only the routes for which the user explicitly enabled an event.
internal enum class AlertSource(val path:String,val scope:String) {
    NODES("nodes","nodes:list"),
    USERS("users","users:list"),
    BILLING("infra-billing/nodes","infra-billing:list-billing-nodes"),
    DEVICES("hwid/devices","hwid-user-devices:list"),
    HWID_SETTINGS("subscription-settings","subscription-settings:get"),
    SQUADS("external-squads","external-squads:list"),
    METADATA("system/metadata","system:metadata")
}

internal const val ALERT_DEVICE_PAGE_SIZE=500
internal const val ALERT_DEVICE_PAGES=8
internal const val ALERT_DEVICE_LIMIT=ALERT_DEVICE_PAGE_SIZE*ALERT_DEVICE_PAGES
// The list API has no snapshot token. A scan walks it twice and keeps only
// an identical normalized membership, so the request bound is doubled.
internal const val ALERT_DEVICE_PASSES=2
internal const val ALERT_DEVICE_REQUESTS=ALERT_DEVICE_PAGES*ALERT_DEVICE_PASSES

// The pair is unique in both supported editions. Never send a device or
// user identifier in a query or depend on the edition-specific LIKE filter.
internal fun alertDeviceQuery(start:Int)=mapOf(
    "start" to start.toString(),"size" to ALERT_DEVICE_PAGE_SIZE.toString(),
    "sorting" to """[{"id":"userId","desc":false},{"id":"hwid","desc":false}]"""
)

// Only the signed-in UI holds this identity. The monitor never needs a login
// token, even when the user chose not to save the main connection in Vault.
internal class AlertAccount private constructor(internal val origin:HttpUrl,internal val uuid:String) {
    // The process-wide coordinator may retain only this identity while signed in.
    val session=Any()
    override fun toString()="AlertAccount(redacted)"

    fun stamp(owner:String):String {
        val input="$owner\n$origin\n$uuid".encodeToByteArray()
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(input))
    }

    companion object {
        fun from(profile:Profile?):AlertAccount? {
            if(profile?.kind!=SessionKind.API)return null
            val id=Profile.claims(profile.token)?.text("uuid")?.takeIf(uuidPattern::matches) ?: return null
            return AlertAccount(profile.origin,id.lowercase())
        }
    }
}

internal class AlertCredential private constructor(
    internal val profile:Profile,
    val declared:Set<AlertSource>?,
    val routes:Set<AlertSource> = setOf(AlertSource.NODES,AlertSource.USERS)
) {
    override fun toString()="AlertCredential(redacted)"
    fun forScan(sources:Set<AlertSource>)=AlertCredential(profile,declared,sources.toSet())

    companion object {
        private val compactJwt=Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
        private val fields=setOf("uuid","username","role","iat","exp","scopes")
        private val reads=AlertSource.entries.associateBy { JsonPrimitive(it.scope) }

        fun prepare(account:AlertAccount,raw:String,confirmed:Boolean):AlertCredential {
            if(!confirmed)throw Problem(Fault.TOKEN)
            val key=restore(account.origin.toString(),raw)
            // The server identifies an API token by UUID. This also rejects
            // the main token with a Bearer prefix or a different JWT encoding.
            if(Profile.claims(key.profile.token)?.text("uuid").equals(account.uuid,true))throw Problem(Fault.TOKEN)
            return key
        }

        // 3.4.11 signs uuid, username=null and role=API with iat/exp. The
        // effective scopes are loaded server-side. Reject unexpected claims
        // and any explicit extra privileges. Only a GET can verify read access.
        fun restore(address:String,token:String):AlertCredential {
            val profile=Profile.create(address,token)
            if(!compactJwt.matches(profile.token))throw Problem(Fault.TOKEN)
            val claims=Profile.claims(profile.token) ?: throw Problem(Fault.TOKEN)
            if(claims.text("role")!="API" || !uuidPattern.matches(claims.text("uuid")) ||
                claims["username"]?.let { it!=JsonNull }==true || profile.expiresAt==null ||
                !fields.containsAll(claims.keys))throw Problem(Fault.TOKEN)
            val declared=claims["scopes"]?.let { scopes ->
                if(scopes !is JsonArray || scopes.isEmpty())throw Problem(Fault.TOKEN)
                scopes.mapTo(mutableSetOf()) { scope ->
                    if(scope !is JsonPrimitive)throw Problem(Fault.TOKEN)
                    reads[scope] ?: throw Problem(Fault.TOKEN)
                }
            }
            return AlertCredential(profile,declared)
        }
    }
}
