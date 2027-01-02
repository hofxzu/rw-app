package dev.rw.console

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

enum class Screen { HOME, USERS, NODES, MORE, USER, NODE, CATALOG, RECORD, HWID_INSPECTOR, SRH_INSPECTOR, SESSIONS_EXPLORER, SUBSCRIPTION_SETTINGS, INFRA_BILLING, SYSTEM_STATISTICS, RECAP, SQUAD_USAGE, SQUAD_NODES, GROUP_USAGE, USER_USAGE, NODE_USAGE, ALL_USAGE, USER_METADATA, NODE_METADATA, TORRENT_REPORTS, PROFILE_COMPUTED, SYSTEM_CONFIGURATION, KEY_TOOLS, NODE_GEOCHECK, NOTIFICATIONS }
internal val inspectorScreens=setOf(Screen.HWID_INSPECTOR,Screen.SRH_INSPECTOR,Screen.TORRENT_REPORTS,Screen.SESSIONS_EXPLORER)
private val sensitiveToolScreens=inspectorScreens+setOf(Screen.SUBSCRIPTION_SETTINGS,Screen.INFRA_BILLING,Screen.SYSTEM_STATISTICS,Screen.RECAP,Screen.SQUAD_USAGE,Screen.SQUAD_NODES,Screen.GROUP_USAGE,Screen.USER_USAGE,Screen.NODE_USAGE,Screen.ALL_USAGE,Screen.USER_METADATA,Screen.NODE_METADATA,Screen.PROFILE_COMPUTED,Screen.SYSTEM_CONFIGURATION,Screen.KEY_TOOLS,Screen.NODE_GEOCHECK)
enum class Appearance { SYSTEM, DARK, OLED, LIGHT }
class PanelModel internal constructor(
    application:Application,private val http:()->okhttp3.OkHttpClient.Builder,internal val notifications:PanelNotifications
) : AndroidViewModel(application) {
    internal constructor(application:Application,http:()->okhttp3.OkHttpClient.Builder):
        this(application,http,PanelNotifications.get(application))
    constructor(application: Application):this(application,::defaultHttp)
    private var expiry: Job? = null
    var session by mutableStateOf<SessionKind?>(null)
        private set
    var signInEpoch by mutableIntStateOf(0)
        private set
    private val vault = Vault(application)
    internal val localLock=ProfileLock()
    private var relock:Job?=null
    private var watchingEnrollment=false
    var covered by mutableStateOf(false)
        private set
    private var gateway: Gateway? = null
    private var task: Job? = null
    private val settings = application.getSharedPreferences("appearance",0)
    private val writeState=application.getSharedPreferences("write_outcome",0)
    private val writeOutcome=WriteOutcome(writeState.getBoolean("pending",false)) {
        writeState.edit().putBoolean("pending",it).commit()
    }
    var previousOperationUnknown by mutableStateOf(writeOutcome.unknown)
        private set
    internal val loginDraft=LoginDraft()
    var draftDiscarded by mutableStateOf(false)
        private set
    fun acknowledgeDiscardedDraft() { draftDiscarded=false }
    private fun discardDrafts() {
        if(loginDraft.clear())draftDiscarded=true
        if(form?.clearDraft()==true)draftDiscarded=true
    }
    fun acknowledgeUnknownWrite() {
        if(writing || busy)return
        if(!writeOutcome.acknowledge())error=Fault.STORAGE
        previousOperationUnknown=writeOutcome.unknown
    }
    private suspend fun <T> trackWrite(send:suspend ()->T):T {
        if(demo)return send()
        val ticket=writeOutcome.begin()
        var known=false
        try {
            val reply=send()
            known=true
            return reply
        } catch(e:CancellationException) { throw e }
        catch(e:Problem) {
            known=knownWriteFailure(e.fault)
            throw if(known)e else Problem(Fault.UNKNOWN_WRITE)
        } catch(_:Exception) {
            throw Problem(Fault.UNKNOWN_WRITE)
        } finally {
            writeOutcome.finish(ticket,known)
            previousOperationUnknown=writeOutcome.unknown
        }
    }
    var russian by mutableStateOf(settings.getBoolean("ru", java.util.Locale.getDefault().language=="ru"))
        private set
    var appearance by mutableStateOf(runCatching {Appearance.valueOf(settings.getString("theme","DARK")!!)}.getOrDefault(Appearance.DARK))
        private set
    internal var accentRgb by mutableStateOf((settings.all[ACCENT_KEY] as? Int)?.takeIf { it in 0..0xffffff })
        private set
    internal fun applyAccent(rgb:Int?) {
        require(rgb==null || rgb in 0..0xffffff)
        if(rgb==null)settings.edit().remove(ACCENT_KEY).apply()
        else settings.edit().putInt(ACCENT_KEY,rgb).apply()
        accentRgb=rgb
    }
    internal var dockRenderMode by mutableStateOf(DockRenderMode.fromWire(settings.getString("dockQuality",null)))
        private set
    internal fun dockRenderMode(value:DockRenderMode) {
        dockRenderMode=value
        settings.edit().putString("dockQuality",value.wire).apply()
    }
    var nodeIntegrations by mutableStateOf(settings.getBoolean("nodeIntegrations",false))
        private set
    fun showIntegrations(value:Boolean) {
        nodeIntegrations=value
        settings.edit().putBoolean("nodeIntegrations",value).apply()
    }
    var connected by mutableStateOf(false)
        private set
    var demo by mutableStateOf(false)
        private set
    var panelEdition by mutableStateOf<PanelEdition?>(null)
        private set
    val panelVersionLabel:String get()=panelEdition?.let { "${it.label} · $PANEL_VERSION" }.orEmpty()
    var stored by mutableStateOf(vault.exists)
        private set
    internal var notificationTap by mutableStateOf<String?>(null)
    internal var alertAccount:AlertAccount?=null
        private set
    internal val canConfigureAlerts get()=connected && !demo && !covered && session==SessionKind.API &&
        notifications.owns(alertAccount)

    private fun releaseAlerts(forget:Boolean=false) {
        if(notifications.owns(alertAccount) || forget && alertAccount==null)notifications.detach(forget)
        alertAccount=null
    }

    internal fun openNotification() {
        if(!canConfigureAlerts || busy || writing || form!=null)return
        val action=notificationTap ?: return
        notificationTap=null
        val target=notifications.consume(alertAccount,action) ?: return
        val id=target.id
        if(target.topic==AlertTopic.BILLING) {
            go(Screen.INFRA_BILLING)
        } else if(target.topic.forNode) {
            nodeTerm=""
            nodeTag=null
            nodeStatus=""
            go(if(id==null)Screen.NODES else Screen.NODE,id.orEmpty())
        } else if(target.topic.forUser) {
            filter=UserFilter()
            page=null
            go(if(id==null)Screen.USERS else Screen.USER,id.orEmpty())
        } else go(Screen.NOTIFICATIONS)
    }

    override fun onCleared() {
        releaseAlerts()
        super.onCleared()
    }
    var screen by mutableStateOf(Screen.HOME)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Fault?>(null)
    var summary by mutableStateOf<Summary?>(null)
        private set
    var filter by mutableStateOf(UserFilter())
        private set
    var userSnapshot by mutableStateOf<UserSnapshot?>(null)
        private set
    var page by mutableStateOf<UserPage?>(null)
        private set
    var nodes by mutableStateOf<List<JsonObject>?>(null)
        private set
    var detail by mutableStateOf<JsonObject?>(null)
        private set
    var area by mutableStateOf(Area.INTERNAL)
        private set
    var records by mutableStateOf<List<JsonObject>?>(null)
        private set
    var templateType by mutableStateOf(templateTypes.first())
    var recordSearch by mutableStateOf("")
    var recordSort by mutableIntStateOf(0)
    var catalogTag by mutableStateOf<String?>(null)
    fun browse(value:Area) {
        if(writing || form!=null)return
        area=value
        recordSearch=""
        recordSort=0
        catalogTag=null
        go(Screen.CATALOG)
    }
    internal var usage by mutableStateOf<UsageData?>(null)
        private set
    internal var usageSelection by mutableStateOf(UsageRange.recent(7))
        private set
    internal fun changeUsageRange(range:UsageRange) {
        if(writing || busy || form!=null || screen !in usageScreens)return
        usageSelection=range
        usage=null
        reload()
    }
    internal fun openUsage() {
        if(screen!=Screen.USER && screen!=Screen.NODE || detail==null || busy || writing || form!=null)return
        val from=inspectorReturn
        go(if(screen==Screen.USER)Screen.USER_USAGE else Screen.NODE_USAGE,key)
        inspectorReturn=from
    }
    internal var metadata by mutableStateOf<MetadataResult?>(null)
        private set
    internal fun testSrr(config:JsonObject) {
        if(screen!=Screen.SUBSCRIPTION_SETTINGS || busy || writing || form!=null || covered)return
        val api=gateway ?: return
        metadata=null
        launchTask {
            val result=api.testSrr(config,panelEdition==PanelEdition.DEV)
            currentCoroutineContext().ensureActive()
            if(screen==Screen.SUBSCRIPTION_SETTINGS && !covered)metadata=result
        }
    }
    internal fun openGeocheck() {
        if(screen!=Screen.NODE || detail==null || busy || writing || form!=null)return
        go(Screen.NODE_GEOCHECK,key)
    }
    internal fun startGeocheck(source:GeoSource,value:String) {
        if(screen!=Screen.NODE_GEOCHECK || busy || writing || form!=null || covered)return
        val api=gateway ?: return
        val id=key
        metadata=null
        launchTask {
            val fresh=api.get("nodes/$id").obj().checkedNode(id)
            if(!demo && !supportsGeocheck(fresh))throw Problem(Fault.UNSUPPORTED)
            val body=geoBody(source,value)
            val job=trackWrite {api.startGeocheckJob(id,body)}
            val result=api.readGeocheckJob(id,job)
            currentCoroutineContext().ensureActive()
            if(screen==Screen.NODE_GEOCHECK && key==id && !covered)metadata=result
        }
    }
    internal fun clearDiagnostic() {if(screen in setOf(Screen.NODE_GEOCHECK,Screen.SUBSCRIPTION_SETTINGS))metadata=null}
    internal fun generateKeys(tool:KeyTool) {
        if(screen!=Screen.KEY_TOOLS || busy || writing || form!=null || covered)return
        val api=gateway ?: return
        metadata=null
        launchTask {
            val result=api.generateKeys(tool)
            currentCoroutineContext().ensureActive()
            if(screen==Screen.KEY_TOOLS && !covered)metadata=result
        }
    }
    internal fun clearGeneratedKeys() { if(screen==Screen.KEY_TOOLS)metadata=null }
    internal fun openMetadata() {
        if(screen!=Screen.USER && screen!=Screen.NODE || detail==null || busy || writing || form!=null)return
        val from=inspectorReturn
        go(if(screen==Screen.USER)Screen.USER_METADATA else Screen.NODE_METADATA,key)
        inspectorReturn=from
    }
    internal fun openComputedProfile() {
        if(screen!=Screen.RECORD || area!=Area.PROFILE || detail==null || busy || writing || form!=null)return
        go(Screen.PROFILE_COMPUTED,key)
    }
    internal var groupNodes by mutableStateOf<List<GroupNode>?>(null)
        private set
    internal var groupRequest by mutableStateOf<GroupUsageFilter?>(null)
        private set
    internal var groupResult by mutableStateOf<GroupUsageResult?>(null)
        private set
    internal fun requestGroupUsage(filter:GroupUsageFilter) {
        if(screen!=Screen.GROUP_USAGE || busy || writing || form!=null)return
        if(groupNodes?.map{it.uuid}?.containsAll(filter.ids)!=true)return
        groupRequest=filter
        groupResult=null
        reload()
    }
    internal var squadNodes by mutableStateOf<List<SquadAccessibleNode>?>(null)
        private set
    internal fun openSquadNodes() {
        if(screen!=Screen.RECORD || area!=Area.INTERNAL || detail==null || busy || writing || form!=null)return
        val name=area.caption(detail!!)
        go(Screen.SQUAD_NODES,key)
        squadName=name
    }
    internal var squadUsage by mutableStateOf<SquadUsagePage?>(null)
        private set
    internal var squadFilter by mutableStateOf(SquadUsageFilter())
        private set
    internal var squadUser by mutableStateOf<Long?>(null)
        private set
    internal var squadDaily by mutableStateOf<List<SquadDay>?>(null)
        private set
    internal var squadName by mutableStateOf("")
        private set
    private var squadCursors by mutableStateOf(listOf<Long?>(null))
    internal val squadPageNumber get()=squadCursors.size
    internal fun openSquadUsage() {
        if(screen!=Screen.RECORD || area!=Area.INTERNAL || detail==null || busy || writing || form!=null)return
        val name=area.caption(detail!!)
        go(Screen.SQUAD_USAGE,key)
        squadName=name
    }
    internal fun changeSquadFilter(filter:SquadUsageFilter) {
        if(screen!=Screen.SQUAD_USAGE || busy || writing || form!=null || squadUser!=null)return
        squadFilter=filter
        squadCursors=listOf(null)
        squadUsage=null
        reload()
    }
    internal fun squadPage(next:Boolean) {
        if(screen!=Screen.SQUAD_USAGE || busy || writing || form!=null || squadUser!=null)return
        if(next) {
            val cursor=squadUsage?.nextCursor ?: return
            if(cursor in squadCursors)return
            squadCursors=squadCursors+cursor
        } else {
            if(squadCursors.size<2)return
            squadCursors=squadCursors.dropLast(1)
        }
        squadUsage=null
        reload()
    }
    internal fun chooseSquadUser(id:Long) {
        if(screen!=Screen.SQUAD_USAGE || busy || writing || form!=null || squadUsage?.users?.none {it.id==id}!=false)return
        squadUser=id
        squadDaily=null
        reload()
    }
    internal var recap by mutableStateOf<RecapOverview?>(null)
        private set
    internal var recapMask by mutableStateOf(false)
    internal var recapRange by mutableStateOf(UsageRange.recent(7,java.time.LocalDate.now(java.time.ZoneOffset.UTC)))
        private set
    internal fun changeRecapRange(range:UsageRange) {
        if(writing || busy || form!=null || screen!=Screen.RECAP)return
        recapRange=range
        recap=null
        reload()
    }
    internal var systemStatistics by mutableStateOf<SystemStatistics?>(null)
        private set
    internal var billing by mutableStateOf<BillingOverview?>(null)
        private set
    private var billingStart=0
    internal fun billingHistoryPage(start:Int) {
        if(writing || busy || form!=null || screen!=Screen.INFRA_BILLING || start<0)return
        billingStart=start
        reload()
    }
    internal var globalSettings by mutableStateOf<JsonObject?>(null)
        private set
    internal var hwidInspector by mutableStateOf<HwidInspectorData?>(null)
        private set
    internal var hwidFilter by mutableStateOf(HwidFilter())
        private set
    internal var srhInspector by mutableStateOf<SrhInspectorData?>(null)
        private set
    internal var srhFilter by mutableStateOf(SrhFilter())
        private set
    internal var torrentOverview by mutableStateOf<TorrentOverview?>(null)
        private set
    internal var torrentFilter by mutableStateOf(TorrentFilter())
        private set
    internal fun searchTorrent(value:TorrentFilter) {
        if(writing || busy || form!=null || screen!=Screen.TORRENT_REPORTS)return
        torrentFilter=value
        torrentOverview=null
        reload()
    }
    internal val sessionsExplorer=SessionExplorerState()
    private var inspectorReturn:Screen?=null
    internal fun searchHwid(value:HwidFilter) {
        if(writing || form!=null || screen!=Screen.HWID_INSPECTOR)return
        hwidFilter=value
        hwidInspector=null
        reload()
    }
    internal fun searchSrh(value:SrhFilter) {
        if(writing || form!=null || screen!=Screen.SRH_INSPECTOR)return
        srhFilter=value
        srhInspector=null
        reload()
    }
    fun startSessionScan() {
        if(screen!=Screen.SESSIONS_EXPLORER || busy || writing || form!=null)return
        val api=gateway ?: return
        launchTask { sessionsExplorer.scan(api) }
    }
    fun clearSessionScan() {
        if(screen!=Screen.SESSIONS_EXPLORER || writing || form!=null)return
        task?.cancel()
        busy=false
        error=null
        sessionsExplorer.clearResults()
    }
    fun openInspectorUser(id:String) {
        if(screen !in inspectorScreens || writing || form!=null ||
            id.toLongOrNull()?.let {it>0}!=true || !id.all {it in '0'..'9'})return
        val from=screen
        go(Screen.USER,id)
        if(screen==Screen.USER)inspectorReturn=from
    }
    private fun clearInspectors() {
        if(screen !in sensitiveToolScreens)return
        if(!writing) {
            task?.cancel()
            busy=false
            error=null
        }
        usage=null
        systemStatistics=null
        recap=null
        metadata=null
        groupNodes=null
        groupRequest=null
        groupResult=null
        squadUsage=null
        squadDaily=null
        squadNodes=null
        squadUser=null
        squadCursors=listOf(null)
        billing=null
        billingStart=0
        globalSettings=null
        hwidInspector=null
        srhInspector=null
        torrentOverview=null
        torrentFilter=TorrentFilter()
        hwidFilter=HwidFilter()
        srhFilter=SrhFilter()
        sessionsExplorer.reset()
    }
    var connections by mutableStateOf<Connections?>(null)
        private set
    var readingResult by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Int?>(null)
        private set
    var addresses by mutableStateOf<List<ConnectionRow>?>(null)
        private set
    fun showConnections() {
        if(writing || busy || form!=null || userPart!=null || detail==null || connections!=null)return
        connections=when(screen) {
            Screen.USER -> Connections.USER
            Screen.NODE -> Connections.NODE
            else -> return
        }
        reload()
    }
    private fun closeConnections() {
        if(connections==null)return
        task?.cancel()
        busy=false
        error=null
        progress=null
        addresses=null
        readingResult=false
        connections=null
    }
    var userPart by mutableStateOf<UserPart?>(null)
        private set
    var partData by mutableStateOf<JsonObject?>(null)
        private set
    var copyingSubscription by mutableStateOf(false)
        private set
    fun copySubscription() {
        if(busy || writing || covered || screen!=Screen.USER || userPart!=null || form!=null)return
        val api=gateway ?: return
        val id=key
        if(id.isBlank() || detail?.text("id")!=id)return
        notice=null
        launchTask {
            copyingSubscription=true
            try {
                val link=api.get(UserPart.SUBSCRIPTION.path(id)).obj().subscriptionLink()
                currentCoroutineContext().ensureActive()
                if(gateway!==api || screen!=Screen.USER || key!=id || covered || userPart!=null)return@launchTask
                if(link==null)notice=Label("Панель не вернула ссылку на подписку","No subscription URL returned")
                else copyPrivateValue(link)
            } catch(e:Problem) {
                currentCoroutineContext().ensureActive()
                notice=when(e.fault) {
                    Fault.FORBIDDEN -> Label("Нет доступа к подписке (subscriptions:by-id)","Subscription access denied (subscriptions:by-id)")
                    Fault.MISSING -> Label("Подписка недоступна","Subscription unavailable")
                    else -> throw e
                }
            } finally { copyingSubscription=false }
        }
    }
    fun inspectUser(part:UserPart) {
        if(writing || screen!=Screen.USER)return
        userPart=part
        partData=null
        reload()
    }
    private var key = ""
    var nodeTag by mutableStateOf<String?>(null)
    var nodeTerm by mutableStateOf("")
    var nodeStatus by mutableStateOf("")
    var nodeOrder by mutableIntStateOf(0)

    var form by mutableStateOf<ActionForm?>(null)
        private set
    var formError by mutableStateOf<Fault?>(null)
        private set
    var writing by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Label?>(null)
    private var loadingForm=false
    fun edit(build:suspend Gateway.()->ActionForm) {
        val api=gateway ?: return
        if (writing || loadingForm || form!=null) return
        launchTask {
            loadingForm=true
            try {
                val prepared=api.build()
                currentCoroutineContext().ensureActive()
                formError=null
                form=prepared
            } finally { loadingForm=false }
        }
    }
    fun clearFormError() { formError=null }
    fun closeForm() {
        if(writing) return
        val refresh=formError in setOf(Fault.UNKNOWN_WRITE,Fault.COUNT_CHANGED,Fault.STALE_FORM)
        form?.clearDraft()
        form=null
        formError=null
        if(refresh)reload()
    }
    fun save(spec:ActionForm,review:Review) {
        val api=gateway ?: return
        if(writing || form!==spec || formError in setOf(Fault.UNKNOWN_WRITE,Fault.COUNT_CHANGED,Fault.STALE_FORM)) return
        val request=review.request
        writing=true
        formError=null
        launchTask {
            val reply=try {
                if(spec.checkCount!=null && spec.checkCount.invoke(api)!=spec.count)throw Problem(Fault.COUNT_CHANGED)
                if(spec.checkFresh?.invoke(api)==false)throw Problem(Fault.STALE_FORM)
                trackWrite {request.send(api)}
            } catch(e:Problem) {
                if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,Fault.SESSION_EXPIRED))throw e
                formError=e.fault
                return@launchTask
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) {
                // Unexpected preparation/freshness failure, before trackWrite.
                // Ambiguous failures within real dispatch are mapped by trackWrite.
                formError=Fault.FORMAT
                return@launchTask
            } finally { writing=false }
            currentCoroutineContext().ensureActive()
            spec.clearDraft()
            draftDiscarded=false
            form=null
            selected=emptySet()
            notice=Label("Запрос принят. Данные обновляются.","Request accepted. Refreshing data.")
            if(request.path=="connections/drop" && screen==Screen.SESSIONS_EXPLORER)sessionsExplorer.clearResults()
            val destination=request.after
            if(destination!=null) {
                screen=destination
                key=request.targetKey ?: (reply as? JsonObject)?.text(if(destination==Screen.USER)"id" else "uuid").orEmpty()
                detail=null
                if(destination==Screen.CATALOG)recordSearch=""
                if(destination==Screen.RECORD && key.isEmpty())screen=Screen.CATALOG
                if(destination in setOf(Screen.USER,Screen.NODE) && key.isEmpty()) {
                    screen=if(destination==Screen.USER)Screen.USERS else Screen.NODES
                }
            }
            page=null
            nodes=null
            summary=null
            records=null
            load()
            notice=when {
                demo -> Label("Изменено в демо","Updated in the demo")
                request.queued -> Label("Задание принято. Обновите данные для проверки результата.",
                    "Job accepted. Refresh to check the result.")
                else -> Label("Запрос принят. Данные перечитаны.","Request accepted. Data reloaded.")
            }
        }
    }
    var selected by mutableStateOf<Set<String>>(emptySet())
        private set
    fun select(keys:Collection<String>) { if(keys.size<=500)selected=keys.toSet() }
    fun toggle(key:String) { select(if(key in selected) selected-key else selected+key) }

    fun language(ru: Boolean) {
        russian = ru
        settings.edit().putBoolean("ru",ru).apply()
        notifications.refresh()
    }
    fun theme(value: Appearance) {
        appearance=value
        settings.edit().putString("theme",value.name).apply()
    }

    private fun launchTask(action: suspend () -> Unit) {
        task?.cancel()
        error=null
        busy=true
        task=viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Problem) {
                if (isActive) {
                    if (e.fault in setOf(Fault.SESSION_EXPIRED,Fault.ADMIN_RESTRICTED,Fault.UNAUTHORIZED)) reset(forgetAlerts=true)
                    error=e.fault
                }
            }
            catch (e: Exception) { if (isActive) error=Fault.FORMAT }
            finally {
                if(isActive) {
                    busy=false
                    if(!connected)localLock.reset()
                }
            }
        }
    }

    fun offline() {
        releaseAlerts(forget=true)
        notificationTap=null
        localLock.reset()
        launchTask {
            gateway=withContext(Dispatchers.IO) {
                val text=getApplication<Application>().assets.open("demo.json").bufferedReader().use { it.readText() }
                DemoGateway(text)
            }
            loginDraft.clear()
            draftDiscarded=false
            demo=true
            panelEdition=PanelEdition.DEV
            connected=true
            screen=Screen.HOME
            load()
        }
    }

    fun connect(input:LoginInput,save:Boolean) = launchTask {
        if(!input.canSave)releaseAlerts(forget=true)
        login(input.authenticate(http()), save && input.canSave)
    }
    fun access(request:Change):Access = if(demo) Access.ALLOWED else
        (gateway as? ObservedGateway)?.access(request.method,request.path) ?: Access.UNKNOWN
    fun restore() = launchTask {
        val p = try { withContext(Dispatchers.IO) { vault.load() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw Problem(Fault.STORAGE) }
        login(HttpsGateway(p,http()), false)
    }
    private suspend fun login(api: HttpsGateway, save: Boolean) {
        val profile=api.profile
        val account=AlertAccount.from(profile)
        if(!notifications.select(account))notificationTap=null
        val edition=try { api.checkVersion() } catch(e:Problem) {
            if(e.fault==Fault.VERSION)releaseAlerts(forget=true)
            throw e
        }
        if (save) {
            try { withContext(Dispatchers.IO) { vault.save(profile) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { throw Problem(Fault.STORAGE) }
        }
        stored=vault.exists
        if(stored) watchingEnrollment=withContext(Dispatchers.IO) { vault.watchEnrollment() }
        val verified=ObservedGateway(api)
        gateway=verified
        panelEdition=edition
        session=profile.kind
        profile.expiresAt?.let { deadline ->
            expiry=viewModelScope.launch {
                delay((deadline-System.currentTimeMillis()).coerceAtLeast(1L))
                if (gateway===verified) {
                    reset(forgetAlerts=true)
                    error=Fault.SESSION_EXPIRED
                }
            }
        }
        loginDraft.clear()
        draftDiscarded=false
        connected=true
        demo=false
        screen=Screen.HOME
        if(session==SessionKind.API) {
            alertAccount=account
            notifications.attach(account)
        }
        load()
    }

    private fun reset(auto:Boolean=false,forgetAlerts:Boolean=false) {
        releaseAlerts(forgetAlerts)
        if(forgetAlerts)notificationTap=null
        writeOutcome.interrupt()
        previousOperationUnknown=writeOutcome.unknown
        discardDrafts()
        closeConnections()
        clearInspectors()
        squadName=""
        inspectorReturn=null
        relock?.cancel()
        relock=null
        localLock.reset(auto)
        covered=false
        watchingEnrollment=false
        task?.cancel()
        busy=false
        connected=false
        demo=false
        panelEdition=null
        screen=Screen.HOME
        gateway=null
        form=null
        formError=null
        writing=false
        loadingForm=false
        notice=null
        selected=emptySet()
        session=null
        expiry?.cancel()
        expiry=null
        signInEpoch++
        summary=null
        userSnapshot=null
        page=null
        nodes=null
        detail=null
        userPart=null
        partData=null
        copyingSubscription=false
        key=""
        records=null
        area=Area.INTERNAL
        templateType=templateTypes.first()
        recordSearch=""
        recordSort=0
        catalogTag=null
        nodeTerm=""
        nodeTag=null
        nodeStatus=""
        nodeOrder=0
        filter=UserFilter()
        error=null
        stored=vault.exists
    }
    fun lock() {
        if (!demo) reset()
    }
    fun deviceLocked() {
        discardDrafts()
        if(!demo && (connected || busy || localLock.awaiting)) reset(auto=stored)
    }
    fun leaveForeground() {
        if(canConfigureAlerts && notifications.provisioning)notifications.disable()
        discardDrafts()
        closeConnections()
        if((copyingSubscription || userPart in setOf(UserPart.SUBSCRIPTION,UserPart.KEYS)) && !writing && form==null) {
            task?.cancel()
            busy=false
            error=null
            partData=null
            userPart=null
        }
        if(screen in sensitiveToolScreens && !writing && form==null)clearInspectors()
        if(demo || localLock.awaiting || localLock.away)return
        if(!connected || !stored || !watchingEnrollment) {
            if(connected || busy || !stored)reset(auto=stored)
            return
        }
        covered=true
        localLock.background(SystemClock.elapsedRealtime())
        if(!localLock.away) {
            reset(auto=true)
            return
        }
        relock=viewModelScope.launch {
            delay(ProfileLock.GRACE)
            if(localLock.expired(SystemClock.elapsedRealtime()))reset(auto=true)
        }
    }
    fun enterForeground(enrolled:Boolean) {
        if(!localLock.away)return
        relock?.cancel()
        relock=null
        val same=enrolled && stored && watchingEnrollment && vault.sameEnrollment()
        if(!localLock.resume(SystemClock.elapsedRealtime(),same))reset(auto=true)
        covered=false
        if(connected && screen in sensitiveToolScreens && !writing && form==null)reload()
    }
    fun logout() {
        val forget = !demo && session!=SessionKind.ADMIN
        reset(forgetAlerts=true)
        if (forget && stored) launchTask {
            try { withContext(Dispatchers.IO) { vault.delete() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { throw Problem(Fault.STORAGE) }
            finally { stored=vault.exists }
        }
    }
    fun go(target: Screen, id: String="") {
        if(writing || form!=null)return
        closeConnections()
        clearInspectors()
        inspectorReturn=null
        selected=emptySet()
        notice=null
        userPart=null
        partData=null
        screen=target
        if(target==Screen.SQUAD_USAGE)squadFilter=SquadUsageFilter() else squadName=""
        if(target==Screen.RECAP)recapMask=false
        if(target==Screen.RECAP)recapRange=UsageRange.recent(7,java.time.LocalDate.now(java.time.ZoneOffset.UTC))
        if(target in usageScreens)usageSelection=UsageRange.recent(7)
        records=null
        detail=null
        key=id
        reload()
    }
    fun back() {
        if(connections!=null)return closeConnections()
        when(screen) {
            Screen.USER -> if(userPart!=null) {
                val previous=inspectorReturn
                go(Screen.USER,key)
                inspectorReturn=previous
            } else go(inspectorReturn ?: Screen.USERS)
            Screen.USER_USAGE,Screen.NODE_USAGE,Screen.USER_METADATA,Screen.NODE_METADATA -> {
                val previous=inspectorReturn
                go(if(screen==Screen.USER_USAGE || screen==Screen.USER_METADATA)Screen.USER else Screen.NODE,key)
                inspectorReturn=previous
            }
            Screen.SQUAD_USAGE -> if(squadUser!=null) {
                if(writing || form!=null)return
                task?.cancel()
                busy=false
                error=null
                squadUser=null
                squadDaily=null
                if(squadUsage==null)reload()
            } else go(Screen.RECORD,key)
            Screen.SQUAD_NODES,Screen.PROFILE_COMPUTED -> go(Screen.RECORD,key)
            Screen.SYSTEM_CONFIGURATION,Screen.KEY_TOOLS,Screen.NOTIFICATIONS -> go(Screen.MORE)
            Screen.NODE_GEOCHECK -> go(Screen.NODE,key)
            Screen.ALL_USAGE -> go(Screen.MORE)
            Screen.NODE -> go(Screen.NODES)
            Screen.RECORD -> go(Screen.CATALOG)
            Screen.CATALOG,Screen.HWID_INSPECTOR,Screen.SRH_INSPECTOR,Screen.TORRENT_REPORTS,Screen.SESSIONS_EXPLORER,Screen.SUBSCRIPTION_SETTINGS,Screen.INFRA_BILLING,Screen.SYSTEM_STATISTICS,Screen.RECAP,Screen.GROUP_USAGE -> go(Screen.MORE)
            else -> go(Screen.HOME)
        }
    }
    fun search(value: UserFilter) {
        if(value.copy(start=0)!=filter.copy(start=0))selected=emptySet()
        filter=value
        page=null
        reload()
    }
    fun reload() {
        if(!writing && form==null)launchTask { load() }
    }
    private suspend fun load() {
        val api=gateway ?: return
        connections?.let { target ->
            readingResult=false
            progress=null
            addresses=null
            val result=ConnectionRead(target,key).fetch(api) { percent ->
                readingResult=true
                progress=percent
            }
            currentCoroutineContext().ensureActive()
            addresses=result
            if(target==Connections.NODE && result.isNotEmpty()) {
                readingResult=false;progress=null
                resolveConnectionNames(api,result) {addresses=it}
            }
            return
        }
        when(screen) {
            Screen.HOME -> summary=api.summary()
            Screen.USERS -> {
                page=api.users(filter)
                userSnapshot=UserSnapshot.current()
            }
            Screen.NODES -> nodes=api.get("nodes").arr().map { it.obj().checkedNode() }
            Screen.USER -> {
                val part=userPart
                if(part==null) {
                    detail=api.get("users/$key").obj().checkedUser(key)
                    userSnapshot=UserSnapshot.current()
                }
                else {
                    if(part==UserPart.SUBSCRIPTION || part==UserPart.KEYS)partData=null
                    val data=api.get(part.path(key)).obj()
                    currentCoroutineContext().ensureActive()
                    partData=data
                }
            }
            Screen.NODE -> detail=api.get("nodes/$key").obj().checkedNode(key)
            Screen.CATALOG -> records=api.catalog(area)
            Screen.RECORD -> detail=api.record(area,key)
            Screen.HWID_INSPECTOR -> hwidInspector=api.hwidInspector(hwidFilter)
            Screen.SRH_INSPECTOR -> srhInspector=api.srhInspector(srhFilter)
            Screen.TORRENT_REPORTS -> torrentOverview=api.torrentOverview(torrentFilter)
            Screen.SESSIONS_EXPLORER -> sessionsExplorer.loadNodes(api)
            Screen.USER_USAGE,Screen.NODE_USAGE,Screen.ALL_USAGE -> usage=api.readUsage(screen,key,usageSelection)
            Screen.USER_METADATA,Screen.NODE_METADATA -> {
                metadata=null
                metadata=api.readMetadata(screen,key)
            }
            Screen.PROFILE_COMPUTED -> {metadata=null;metadata=api.computedProfile(key)}
            Screen.SYSTEM_CONFIGURATION -> {metadata=null;metadata=api.systemConfiguration()}
            Screen.KEY_TOOLS -> metadata=null
            Screen.NODE_GEOCHECK -> {metadata=null;detail=api.get("nodes/$key").obj().checkedNode(key)}
            Screen.SYSTEM_STATISTICS -> systemStatistics=api.systemStatistics()
            Screen.RECAP -> recap=api.recapOverview(recapRange)
            Screen.GROUP_USAGE -> {
                val fresh=api.readGroupNodes()
                groupNodes=fresh
                val filter=groupRequest
                if(filter!=null) {
                    if(!fresh.map{it.uuid}.containsAll(filter.ids)) {
                        groupRequest=null
                        groupResult=null
                        throw Problem(Fault.MISSING)
                    }
                    groupResult=api.readGroupUsage(filter)
                }
            }
            Screen.SQUAD_USAGE -> {
                val user=squadUser
                if(user==null)squadUsage=api.readSquadUsage(key,squadFilter,squadCursors.last())
                else squadDaily=api.readSquadDaily(key,user,squadFilter.range)
            }
            Screen.SQUAD_NODES -> {
                squadNodes=null
                squadNodes=api.readSquadNodes(key)
            }
            Screen.INFRA_BILLING -> billing=api.billingOverview(billingStart)
            Screen.SUBSCRIPTION_SETTINGS -> {metadata=null;globalSettings=api.get("subscription-settings").obj().checkedGlobalSettings()}
            Screen.MORE,Screen.NOTIFICATIONS -> Unit
        }
    }
}
