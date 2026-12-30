package dev.rw.console

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

class UpdateFileProvider:FileProvider()

internal class ApkIdentity(val id:String,val name:String?,val code:Long,val signers:Set<String>)

internal fun verifyIdentity(installed:ApkIdentity,archive:ApkIdentity,version:AppVersion) {
    if(installed.id.isEmpty() || archive.id!=installed.id)throw ApkFailure(ApkIssue.PACKAGE)
    val current=installed.name?.let { AppVersion.installed(it) }
    if(current==null || version<=current || archive.name!=version.number || archive.code<=installed.code)
        throw ApkFailure(ApkIssue.VERSION)
    if(installed.signers.isEmpty() || "" in installed.signers || archive.signers!=installed.signers)
        throw ApkFailure(ApkIssue.SIGNATURE)
}

@Suppress("DEPRECATION")
internal fun updateIdentityFlags(sdk:Int,archive:Boolean):Int=when {
    sdk<28 -> PackageManager.GET_SIGNATURES
    archive && sdk<30 -> PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
    else -> PackageManager.GET_SIGNING_CERTIFICATES
}

@Suppress("DEPRECATION")
internal fun Context.updateIdentity(archive:File?=null):ApkIdentity {
    val flags=updateIdentityFlags(Build.VERSION.SDK_INT,archive!=null)
    val info=if(archive==null)packageManager.getPackageInfo(packageName,flags)
        else packageManager.getPackageArchiveInfo(archive.absolutePath,flags) ?: throw ApkFailure(ApkIssue.PACKAGE)
    return info.identity()
}

@Suppress("DEPRECATION")
private fun PackageInfo.identity():ApkIdentity {
    // Match the complete current signer set, never just one common certificate from a rotation history.
    val certificates=if(Build.VERSION.SDK_INT>=28) {
        val signing=signingInfo
        when {
            signing==null -> emptyList()
            signing.hasMultipleSigners() -> signing.apkContentsSigners.orEmpty().toList()
            else -> signing.signingCertificateHistory.orEmpty().takeLast(1)
        }
    } else signatures.orEmpty().toList()
    val code=if(Build.VERSION.SDK_INT>=28)longVersionCode else versionCode.toLong()
    return ApkIdentity(packageName,versionName,code,certificates.map { it.toCharsString() }.toSet())
}

internal interface ApkActions {
    suspend fun download(release:ReleaseApk,progress:(Long)->Unit):CheckedApk
    suspend fun recheck(apk:CheckedApk)
    fun allowed():Boolean
    fun settings()
    fun install(apk:CheckedApk)
}

internal fun sourceSettings(packageName:String)=Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
    Uri.fromParts("package",packageName,null))

@Suppress("DEPRECATION")
internal fun installerIntent(context:Context,file:File):Intent {
    val uri=FileProvider.getUriForFile(context,context.packageName+".updates",file)
    return Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri,"application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

internal class AndroidApkActions(private val context:Context):ApkActions {
    private val manager get()=context.packageManager

    private fun verify(file:File,version:AppVersion) {
        verifyIdentity(context.updateIdentity(),context.updateIdentity(file),version)
    }

    override suspend fun download(release:ReleaseApk,progress:(Long)->Unit)=
        AppReleases.downloader.fetch(release,context.cacheDir,{ verify(it,release.version) },progress)

    override suspend fun recheck(apk:CheckedApk)=apk.recheck { verify(it,apk.release.version) }

    override fun allowed()=manager.canRequestPackageInstalls()

    override fun settings()=launchSystem(sourceSettings(context.packageName))

    override fun install(apk:CheckedApk) {
        if(!allowed())throw ApkFailure(ApkIssue.INSTALLER)
        launchSystem(installerIntent(context,apk.file))
    }

    // Resolve only system components before granting temporary read access to this one URI.
    @Suppress("DEPRECATION")
    private fun launchSystem(intent:Intent) {
        val flags=PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        val target=manager.queryIntentActivities(intent,flags).firstOrNull { it.activityInfo.exported }?.activityInfo
            ?: throw ApkFailure(ApkIssue.INSTALLER)
        context.startActivity(intent.setClassName(target.packageName,target.name))
    }
}
