package dev.rw.console

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonElement
import android.os.PowerManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.fragment.app.FragmentActivity

private const val PENDING_NOTIFICATION="pending_notification"

class MainActivity : FragmentActivity() {
    private val model by viewModels<PanelModel>()
    private val dockPerf by lazy {if(BuildConfig.FRAME_DIAGNOSTICS)DockPerf(window) else null}
    private data class FileRequest(val mode:PageFileMode,val uuid:String,val epoch:Int)
    private var fileRequest:FileRequest?=null
    private var fileResult:Pair<FileRequest,Uri>?=null
    private val importPage=registerForActivityResult(ActivityResultContracts.OpenDocument()) { acceptPageFile(PageFileMode.IMPORT,it) }
    private val exportPage=registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { acceptPageFile(PageFileMode.EXPORT,it) }

    private fun openPageFile(mode:PageFileMode) {
        if(!model.connected || model.covered || model.screen!=Screen.RECORD || model.area!=Area.PAGE || fileRequest!=null)return
        val row=model.detail ?: return
        if(!model.demo && !model.stored)return
        val request=FileRequest(mode,row.required("uuid"),model.signInEpoch)
        fileRequest=request
        try {
            when(mode) {
                PageFileMode.IMPORT->importPage.launch(arrayOf("application/json","text/plain","application/octet-stream"))
                PageFileMode.EXPORT->exportPage.launch("subpage-${request.uuid}.json")
            }
        } catch(_:RuntimeException) {
            fileRequest=null
            model.notice=Label("Не удалось открыть выбор файла","Could not open the file picker")
        }
    }
    private fun acceptPageFile(mode:PageFileMode,uri:Uri?) {
        val request=fileRequest ?: return
        fileRequest=null
        if(mode!=request.mode || uri==null || uri.scheme!="content")return
        fileResult=request to uri
        if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))consumePageFile()
    }
    private fun targetPage(request:FileRequest)=model.detail?.takeIf {
        model.connected && !model.covered && !locked && model.signInEpoch==request.epoch && model.screen==Screen.RECORD &&
            model.area==Area.PAGE && it.text("uuid")==request.uuid
    }
    private fun consumePageFile() {
        val (request,uri)=fileResult ?: return
        fileResult=null
        val row=targetPage(request) ?: return
        lifecycleScope.launch {
            try {
                when(request.mode) {
                    PageFileMode.IMPORT-> {
                        val document=withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use(::readPageDocument) ?: throw Problem(Fault.FORMAT) }
                        val latest=targetPage(request) ?: return@launch
                        model.edit {pageImportForm(latest,document)}
                    }
                    PageFileMode.EXPORT-> {
                        val config=jsonPretty.encodeToString(JsonElement.serializer(),row.child("config")).encodeToByteArray()
                        withContext(Dispatchers.IO) {
                            contentResolver.openOutputStream(uri,"wt")?.use {it.write(config)} ?: throw Problem(Fault.STORAGE)
                        }
                        if(targetPage(request)!=null)model.notice=Label("JSON-файл сохранён","JSON file saved")
                    }
                }
            } catch(e:kotlinx.coroutines.CancellationException) {throw e}
            catch(_:Exception) {
                if(targetPage(request)!=null)model.notice=Label("Не удалось обработать JSON-файл или его схему","Unable to process the JSON file or its schema")
            }
        }
    }

    private lateinit var prompt:BiometricPrompt
    private val biometric get()=BiometricManager.from(this)
    private val enrolled get()=biometric.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)==BiometricManager.BIOMETRIC_SUCCESS
    private val locked get()=getSystemService(KeyguardManager::class.java).isDeviceLocked ||
        !getSystemService(PowerManager::class.java).isInteractive
    private val screen=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent) {
            when(intent.action) {
                Intent.ACTION_SCREEN_OFF -> screenOff()
                Intent.ACTION_USER_PRESENT -> if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))resumeProfile()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A retained model or saved state supersedes the original launch intent.
        // A saved null means the tap was already consumed or discarded.
        val pending=model.notificationTap ?: if(savedInstanceState==null)intent.notificationAction()
            else savedInstanceState.getString(PENDING_NOTIFICATION)
        model.notificationTap=pending?.takeIf(model.notifications::hasTap)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        prompt=BiometricPrompt(this,ContextCompat.getMainExecutor(this),object:BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult) {
                if(locked)screenOff() else model.localLock.approve()
            }
            override fun onAuthenticationError(code:Int,message:CharSequence) {
                if(!model.localLock.awaiting)return
                model.localLock.cancel()
                if(code !in setOf(BiometricPrompt.ERROR_USER_CANCELED,BiometricPrompt.ERROR_CANCELED,
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON))model.error=Fault.STORAGE
            }
        })
        ContextCompat.registerReceiver(this,screen,IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_USER_PRESENT)
        },ContextCompat.RECEIVER_NOT_EXPORTED)
        val transparent=androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle=transparent,navigationBarStyle=transparent)
        setContent {
            val signIn = !model.connected || model.covered
            if(model.notificationTap!=null && !signIn && !model.busy && !model.writing && model.form==null &&
                lifecycle.currentStateAsState().value==Lifecycle.State.RESUMED) {
                LaunchedEffect(model.notificationTap) {
                    if(!locked)model.openNotification()
                }
            }
            SideEffect {
                val tap=model.notificationTap
                if(intent.notificationAction()!=tap) {
                    setIntent(if(tap==null)Intent(this,MainActivity::class.java) else notificationIntent(tap))
                }
                val secure=window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0
                val protect=signIn || model.screen==Screen.NOTIFICATIONS
                if(protect!=secure) {
                    if(protect)window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            PanelTheme(model.appearance,model.russian,model.accentRgb) {
                val backdrop=canvas
                LaunchedEffect(backdrop) {
                    window.setBackgroundDrawable(backdrop.toArgb().toDrawable())
                }
                val darkBars = backdrop.luminance()<0.45f
                SideEffect {
                    val controller=androidx.core.view.WindowCompat.getInsetsController(window,window.decorView)
                    controller.isAppearanceLightStatusBars=!darkBars
                    controller.isAppearanceLightNavigationBars=!darkBars
                    if (android.os.Build.VERSION.SDK_INT>=29) {
                        window.isNavigationBarContrastEnforced=false
                        window.isStatusBarContrastEnforced=false
                    }
                }
                CompositionLocalProvider(PageFileAction provides ::openPageFile, LocalDockPerf provides dockPerf) { Console(model,::unlock) }
            }
        }
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        val tap=intent.notificationAction()?.takeIf(model.notifications::hasTap) ?: return
        setIntent(notificationIntent(tap))
        model.notificationTap=tap
    }
    override fun onSaveInstanceState(outState:Bundle) {
        outState.putString(PENDING_NOTIFICATION,model.notificationTap)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() {
        dockPerf?.stop()
        unregisterReceiver(screen)
        super.onDestroy()
    }
    private fun screenOff() {
        dockPerf?.stop()
        val active=model.localLock.awaiting
        model.deviceLocked()
        if(active)prompt.cancelAuthentication()
    }
    override fun onStop() {
        if(!isChangingConfigurations) {
            if(locked)screenOff() else model.leaveForeground()
        }
        super.onStop()
    }
    override fun onResume() {
        super.onResume()
        resumeProfile()
        if(!model.demo)model.notifications.refresh()
        consumePageFile()
    }
    private fun resumeProfile() {
        if(locked) { screenOff();return }
        if(model.localLock.away)model.enterForeground(enrolled)
        if(model.stored && !model.connected && !model.busy && model.localLock.mayPrompt && enrolled)
            unlock(model::restore)
    }
    private fun unlock(after:()->Unit) {
        if(locked || !model.localLock.begin(after))return
        val modes=if(android.os.Build.VERSION.SDK_INT >= 30)
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            else BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if(biometric.canAuthenticate(modes)!=BiometricManager.BIOMETRIC_SUCCESS) {
            model.localLock.cancel()
            model.error=Fault.STORAGE
            return
        }
        try {
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
                .setTitle(if(model.russian)"Подтвердите вход" else "Verify your identity")
                .setAllowedAuthenticators(modes).build())
        } catch(_:RuntimeException) {
            model.localLock.cancel()
            model.error=Fault.STORAGE
        }
    }
}
