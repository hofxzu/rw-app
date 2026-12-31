package dev.rw.console

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import java.security.MessageDigest
import java.util.Base64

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

internal class AlertCredential private constructor(internal val profile:Profile) {
    override fun toString()="AlertCredential(redacted)"

    companion object {
        private val compactJwt=Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
        private val fields=setOf("uuid","username","role","iat","exp","scopes")
        private val reads=setOf(JsonPrimitive("nodes:list"),JsonPrimitive("users:list"))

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
            claims["scopes"]?.let { scopes ->
                if(scopes !is JsonArray || scopes.isEmpty() || scopes.any { it !in reads })throw Problem(Fault.TOKEN)
            }
            return AlertCredential(profile)
        }
    }
}
