package dev.rw.console

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val MAX_APK_BYTES=128L*1024*1024
private const val MAX_SUM_BYTES=64L*1024
private val sha256Hex=Regex("[0-9a-fA-F]{64}")

// Only this selection can reach the downloader. Never derive paths from asset labels or release notes.
internal class ReleaseApk private constructor(val version:AppVersion,val asset:Asset,val checksums:List<Asset>) {
    class Asset(val name:String,val url:HttpUrl,val size:Long,val digest:String?)

    companion object {
        fun select(version:AppVersion,assets:JsonArray?):ReleaseApk? {
            val stem="RW-App-${version.number}"
            val name="$stem.apk"
            val sumNames=setOf("$name.sha256","$name.sha256.txt","$stem.sha256","$stem.sha256.txt",
                "SHA256SUMS","SHA256SUMS.txt","SHA256SUMS-${version.number}.txt","sha256sums.txt","checksums.txt")
            val selected=mutableMapOf<String,Asset>()
            for(entry in assets ?: return null) {
                val row=entry as? JsonObject ?: continue
                val file=(row["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                if(file!=name && file !in sumNames)continue
                val url=version.downloadBase+file
                if(file in selected || row["state"]!=JsonPrimitive("uploaded") ||
                    row["browser_download_url"]!=JsonPrimitive(url))return null
                val size=(row["size"] as? JsonPrimitive)?.longOrNull ?: return null
                val limit=if(file==name)MAX_APK_BYTES else MAX_SUM_BYTES
                if(size !in 1..limit || row["size"]!=JsonPrimitive(size))return null
                val digest=when(val value=row["digest"]) {
                    null,JsonNull -> null
                    else -> {
                        if(value !is JsonPrimitive || !value.isString || !value.content.startsWith("sha256:"))return null
                        value.content.removePrefix("sha256:").takeIf(sha256Hex::matches)?.lowercase() ?: return null
                    }
                }
                selected[file]=Asset(file,url.toHttpUrl(),size,digest)
            }
            val apk=selected.remove(name) ?: return null
            if(selected.size>2)return null
            return ReleaseApk(version,apk,selected.values.toList())
        }
    }

    fun checksum(file:Asset,text:String):String? {
        // A bare digest is meaningful only on a sidecar named for this APK.
        val bare=text.trim()
        if(file.name.startsWith("RW-App-") && sha256Hex.matches(bare))return bare.lowercase()
        val name=Regex.escape(asset.name)
        val gnu=Regex("""([0-9a-fA-F]{64})[ \t]+\*?$name""")
        val bsd=Regex("""SHA256 \($name\) = ([0-9a-fA-F]{64})""")
        return text.lineSequence().mapNotNull { line->
            (gnu.matchEntire(line) ?: bsd.matchEntire(line))?.groupValues?.get(1)
        }.singleOrNull()?.lowercase()
    }
}

private const val MAX_REDIRECTS=2
private val assetHosts=setOf("release-assets.githubusercontent.com","objects.githubusercontent.com")
private val assetPath=Regex("""/github-production-release-asset(-2e65be)?/[1-9][0-9]{0,19}/[a-zA-Z0-9_-]{1,128}""")
internal fun assetRedirect(location:String,hops:Int):HttpUrl? {
    if(hops !in 0 until MAX_REDIRECTS || location.length>8192 || location.any { it !in '!'..'~' || it=='\\' || it=='#' })return null
    val url=location.toHttpUrlOrNull() ?: return null
    if(!url.isHttps || url.host !in assetHosts || !assetPath.matches(url.encodedPath))return null
    // Keep GitHub's signed query, but reject raw userinfo, explicit ports and paths changed by normalization.
    return url.takeIf { location.substringBefore('?')=="https://${url.host}${url.encodedPath}" }
}
