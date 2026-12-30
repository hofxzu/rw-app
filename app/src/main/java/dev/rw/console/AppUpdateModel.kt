package dev.rw.console

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal sealed interface ApkStep {
    data object Offer:ApkStep
    class Downloading(val size:Long):ApkStep {
        var received by mutableLongStateOf(0L)
    }
    class Permission(val apk:CheckedApk,val granted:Boolean):ApkStep
    data object Rechecking:ApkStep
    class Error(val issue:ApkIssue,val checked:CheckedApk?=null):ApkStep
}

// Independent of panel sessions. Retain the checked file across a trip to Settings, never an Activity.
internal class AppUpdateModel(private val latest:suspend (AppVersion)->AppUpdate={AppReleases.check(it)}):ViewModel() {
    private val current=AppVersion.installed(BuildConfig.VERSION_NAME)
    val label=current?.let { "RW App ${it.number}" } ?: "RW App"
    var visible by mutableStateOf(false)
        private set
    var result by mutableStateOf<AppUpdate?>(null)
        private set
    var step by mutableStateOf<ApkStep>(ApkStep.Offer)
        private set
    private var work:Job?=null

    fun check() {
        if(work?.isActive==true)return
        visible=true
        result=null
        step=ApkStep.Offer
        work=viewModelScope.launch {
            val value=try { if(current==null)AppUpdate.Failed else latest(current) }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { AppUpdate.Failed }
            ensureActive()
            result=value
        }
    }

    fun close() {
        work?.cancel()
        work=null
        visible=false
        result=null
        step=ApkStep.Offer
    }

    fun interrupt() {
        if(!visible)return
        if(result==null)close()
        else if(step is ApkStep.Downloading || step==ApkStep.Rechecking) {
            work?.cancel()
            work=null
            step=ApkStep.Error(ApkIssue.CANCELLED)
        }
    }

    fun refreshPermission(actions:ApkActions) {
        val waiting=step as? ApkStep.Permission ?: return
        step=try { ApkStep.Permission(waiting.apk,actions.allowed()) }
        catch(_:RuntimeException) { ApkStep.Error(ApkIssue.INSTALLER,waiting.apk) }
    }

    fun proceed(actions:ApkActions,foreground:()->Boolean) {
        val release=(result as? AppUpdate.Available)?.apk ?: return
        if(!foreground() || work?.isActive==true)return
        val waiting=step as? ApkStep.Permission
        if(waiting!=null && !waiting.granted) {
            try { actions.settings() } catch(_:Exception) { step=ApkStep.Error(ApkIssue.INSTALLER,waiting.apk) }
            return
        }
        val cached=waiting?.apk ?: (step as? ApkStep.Error)?.checked
        val download=ApkStep.Downloading(release.asset.size)
        step=if(cached==null)download else ApkStep.Rechecking
        work=viewModelScope.launch {
            var verified:CheckedApk?=null
            try {
                val checked=if(cached==null)actions.download(release) { download.received=it }
                    else cached.also { actions.recheck(it) }
                ensureActive()
                verified=checked
                when {
                    !foreground() -> step=ApkStep.Error(ApkIssue.CANCELLED)
                    !actions.allowed() -> step=ApkStep.Permission(checked,false)
                    else -> {
                        actions.install(checked)
                        work=null
                        close()
                    }
                }
            } catch(e:CancellationException) { throw e }
            catch(e:ApkFailure) {
                ensureActive()
                step=ApkStep.Error(e.issue,verified)
            } catch(_:Exception) {
                ensureActive()
                step=ApkStep.Error(if(verified==null)ApkIssue.PACKAGE else ApkIssue.INSTALLER,verified)
            }
        }
    }
}
