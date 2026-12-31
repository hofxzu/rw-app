package dev.rw.console

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.rememberGraphicsLayer
import android.os.Build
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.core.view.SoftwareKeyboardControllerCompat
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.*

typealias VerifyIdentity = (() -> Unit) -> Unit

// Model-owned, in-memory only: an activity recreation retains the draft, process death does not.
internal class LoginDraft {
    var address by mutableStateOf("")
    var secret by mutableStateOf("")
    var save by mutableStateOf(false)
    fun clear():Boolean {
        val edited=address.isNotEmpty() || secret.isNotEmpty() || save
        address="";secret="";save=false
        return edited
    }
}

private fun forgetsProfile(m:PanelModel)=!m.demo && m.stored && m.session!=SessionKind.ADMIN
@Composable internal fun logoutLabel(m:PanelModel)=when {
    m.demo->tr("Выйти из демо","Leave demo")
    forgetsProfile(m)->tr("Выйти и удалить профиль","Sign out and forget profile")
    else->tr("Выйти","Sign out")
}

@Composable
fun Console(m: PanelModel,verify: VerifyIdentity) {
    Surface(Modifier.fillMaxSize(),color=palette.background,contentColor=palette.onBackground) {
        BoxWithConstraints(Modifier.fillMaxSize().background(canvas).safeDrawingPadding().imePadding()) {
            val wide = maxWidth>=720.dp && LocalDensity.current.fontScale<1.6f
            var askForget by remember(m.signInEpoch) { mutableStateOf(false) }
            fun logout() {
                if(m.busy || m.writing || m.form!=null)return
                if(forgetsProfile(m))askForget=true else m.logout()
            }
            if (m.covered) return@BoxWithConstraints
            if (askForget)AlertDialog(
                onDismissRequest={askForget=false},
                title={Text(tr("Удалить сохранённый профиль?","Forget saved profile?"))},
                text={Text(tr("Подключение, токены и история уведомлений будут удалены с этого устройства. На сервере ничего не изменится.",
                    "The connection, tokens and notification history will be removed from this device. Nothing will change on the server."))},
                confirmButton={TextButton(onClick={
                    askForget=false
                    if(forgetsProfile(m) && !m.busy && !m.writing && m.form==null)m.logout()
                },modifier=Modifier.testTag("forget-confirm")) {Text(tr("Удалить профиль","Forget profile"),color=palette.error)}},
                dismissButton={TextButton(onClick={askForget=false},modifier=Modifier.testTag("forget-cancel")) {Text(tr("Отмена","Cancel"))}}
            )
            if (!m.connected) {
                key(m.signInEpoch) {
                    GlassPage(m.dockRenderMode) { SignIn(m,verify,::logout) }
                }
                return@BoxWithConstraints
            }
            val tabTransition=updateTransition(parent(m.screen),label="root tabs")
            val requestTab=rememberTabRequest(tabTransition,{parent(m.screen)},!wide,m.screen in tabs,{m.go(it)})
            val userScroll=remember(m.filter) { LazyListState() }
            val nodeScroll=remember(m.nodeTerm,m.nodeStatus,m.nodeOrder) { LazyListState() }
            val moreScroll=remember {LazyListState()}
            m.form?.let { FormWindow(m,it) }
            BackHandler(enabled=m.screen!=Screen.HOME && m.form==null) { m.back() }
            Row(Modifier.fillMaxSize()) {
                if(wide) {
                    Sidebar(m,::logout)
                    VerticalDivider(color=palette.outlineVariant)
                }
                val showDock=!wide && WindowInsets.ime.getBottom(LocalDensity.current)==0
                val mode=m.dockRenderMode
                val source=if(showDock && mode.capture && Build.VERSION.SDK_INT>=31)rememberGraphicsLayer() else null
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    BackdropPage(source) {
                        CompositionLocalProvider(DockInset provides if(showDock)DockHeight+DockGap+8.dp else 0.dp) {
                            if(m.screen in tabs) {
                                SharedSlidingTabs(tabTransition,{tabs.indexOf(it)},!wide,Modifier.fillMaxSize()) { root,active ->
                                    val scroll=when(root) {
                                        Screen.USERS -> userScroll
                                        Screen.NODES -> nodeScroll
                                        Screen.MORE -> moreScroll
                                        else -> null
                                    }
                                    GlassPage(mode,scroll) {
                                        Top(m,root,active)
                                        PageNotice(m,active)
                                        Box(Modifier.weight(1f).fillMaxWidth()) {
                                            if(active && m.error!=null && root!=Screen.MORE) {
                                                Column(Modifier.fillMaxWidth().padding(16.dp)) {Notice(m.error!!,m::reload)}
                                            } else when(root) {
                                                Screen.HOME -> m.summary?.let { Dashboard(m,it) } ?: LoadingCards()
                                                Screen.USERS -> Users(m,userScroll)
                                                Screen.NODES -> Nodes(m,nodeScroll)
                                                Screen.MORE -> More(m,moreScroll,::logout)
                                                else -> Unit
                                            }
                                        }
                                    }
                                }
                            } else GlassPage(mode) {
                                Top(m)
                                PageNotice(m,true)
                                val waiting=when(m.screen) {
                                    Screen.USER,Screen.NODE -> if(m.userPart!=null)m.partData==null else m.detail==null
                                    Screen.CATALOG -> m.records==null
                                    Screen.RECORD -> m.detail==null
                                    Screen.SUBSCRIPTION_SETTINGS -> m.globalSettings==null
                                    Screen.INFRA_BILLING -> m.billing==null
                                    Screen.SYSTEM_STATISTICS -> m.systemStatistics==null
                                    Screen.RECAP -> m.recap==null
                                    Screen.SQUAD_USAGE -> if(m.squadUser!=null)m.squadDaily==null else m.squadUsage==null
                                    Screen.SQUAD_NODES -> m.squadNodes==null
                                    Screen.USER_METADATA,Screen.NODE_METADATA,Screen.PROFILE_COMPUTED,Screen.SYSTEM_CONFIGURATION -> m.metadata==null
                                    Screen.GROUP_USAGE -> m.groupNodes==null
                                    Screen.USER_USAGE,Screen.NODE_USAGE,Screen.ALL_USAGE -> m.usage==null
                                    else -> false
                                }
                                EnterScreen(listOf(m.screen,m.userPart,m.connections!=null),Modifier.weight(1f).fillMaxWidth()) {
                                    if(m.connections!=null)ConnectionList(m)
                                    else if(m.error!=null) {
                                        Column(Modifier.fillMaxWidth().padding(16.dp)) {Notice(m.error!!,m::reload)}
                                    } else if(waiting && m.busy)LoadingCards()
                                    else when(m.screen) {
                                        Screen.USER,Screen.NODE -> {
                                            val part=m.userPart
                                            if(part!=null)m.partData?.let {UserPanel(m,part,it)}
                                            else m.detail?.let {Detail(m,it)}
                                        }
                                        Screen.CATALOG -> m.records?.let {Catalog(m,m.area,it)}
                                        Screen.RECORD -> m.detail?.let {RecordCard(m,m.area,it)}
                                        Screen.HWID_INSPECTOR -> HwidInspector(m)
                                        Screen.SRH_INSPECTOR -> SrhInspector(m)
                                        Screen.TORRENT_REPORTS -> TorrentReportsPage(m)
                                        Screen.SESSIONS_EXPLORER -> SessionsExplorer(m,onStart=m::startSessionScan,onClear=m::clearSessionScan)
                                        Screen.SUBSCRIPTION_SETTINGS -> m.globalSettings?.let {GlobalSubscription(m,it)}
                                        Screen.INFRA_BILLING -> m.billing?.let {InfraBilling(m,it)}
                                        Screen.SYSTEM_STATISTICS -> m.systemStatistics?.let {SystemStatisticsPage(m,it)}
                                        Screen.RECAP -> m.recap?.let {RecapPage(m,it)}
                                        Screen.SQUAD_USAGE -> SquadUsageScreen(m)
                                        Screen.SQUAD_NODES -> SquadNodesScreen(m)
                                        Screen.USER_METADATA,Screen.NODE_METADATA -> m.metadata?.let{MetadataPage(m,it)}
                                        Screen.PROFILE_COMPUTED -> m.metadata?.let{MetadataPage(m,it,Label("Итоговый конфиг","Computed config"))}
                                        Screen.SYSTEM_CONFIGURATION -> m.metadata?.let{MetadataPage(m,it,Label("Конфигурация панели","Panel configuration"))}
                                        Screen.KEY_TOOLS -> KeyToolsPage(m)
                                        Screen.NOTIFICATIONS -> NotificationSettings(m)
                                        Screen.NODE_GEOCHECK -> m.detail?.let{GeocheckPage(m,it)}
                                        Screen.GROUP_USAGE -> GroupUsageScreen(m)
                                        Screen.USER_USAGE,Screen.NODE_USAGE,Screen.ALL_USAGE -> m.usage?.let {UsagePage(m,it)}
                                        else -> Unit
                                    }
                                }
                            }
                        }
                    }
                    if(showDock) DockTheme {
                        Bottom(m,source,requestTab,mode,Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }
}

@Composable fun Wordmark() {
    Row(horizontalArrangement=Arrangement.spacedBy(9.dp),verticalAlignment=Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_brand),null,tint=LocalAccent.current?.primary ?: Color.Unspecified,modifier=Modifier.size(38.dp))
        Row {
            Text("RW",style=MaterialTheme.typography.titleLarge,color=palette.primary,fontWeight=FontWeight.Bold)
            Text(" App",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            if(BuildConfig.BUILD_TYPE=="beta") Text(" Beta",style=MaterialTheme.typography.titleLarge,color=muted)
        }
    }
}

@Composable private fun SignIn(m: PanelModel, verify: VerifyIdentity, logout:()->Unit) {
    val draft=m.loginDraft
    var address by draft::address
    var secret by draft::secret
    var save by draft::save
    val focus=LocalFocusManager.current
    val host=LocalView.current
    // On Oreo the fingerprint dialog can restore the editor's IME after submit().
    if (Build.VERSION.SDK_INT < 28) {
        DisposableEffect(host) {
            onDispose {
                if (m.connected) host.post { SoftwareKeyboardControllerCompat(host).hide() }
            }
        }
    }
    val scroll=rememberScrollState()
    fun submit() {
        if(m.busy) return
        focus.clearFocus()
        // The native password editor can leave the IME covering navigation after Compose clears focus.
        SoftwareKeyboardControllerCompat(host).hide()
        val input=try { LoginInput.prepare(address,"",secret) }
            catch(e:Problem) { m.error=e.fault;if(e.fault!=Fault.ADDRESS)secret="";return }
        secret=""
        val persist=save && input.canSave
        if(persist)verify { m.connect(input,true) } else m.connect(input,false)
    }
    LaunchedEffect(m.error) { if(m.error!=null) scroll.animateScrollTo(scroll.maxValue) }
    Box(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal=20.dp,vertical=18.dp),
        contentAlignment=Alignment.Center) {
        Column(Modifier.widthIn(max=440.dp).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Wordmark()
                TextButton(onClick={m.language(!m.russian)},modifier=Modifier.testTag("language")) { Text(tr("EN","RU")) }
            }
            if(m.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(tr("Подключение к панели","Connect to panel"),style=MaterialTheme.typography.headlineMedium)
            if(m.stored) {
                FocusPanel {
                    Heading(tr("Сохранённое подключение","Saved connection"))
                    Small(tr("Для доступа подтвердите личность на устройстве.","Verify your identity on this device to continue."))
                    Button(onClick={verify(m::restore)},enabled=!m.busy,modifier=Modifier.testTag("unlock").fillMaxWidth().heightIn(min=50.dp),shape=radius) {
                        Icon(Icons.Outlined.Lock,null); Spacer(Modifier.width(10.dp)); Text(tr("Разблокировать","Unlock"))
                    }
                    TextButton(onClick=logout,enabled=!m.busy,modifier=Modifier.testTag("profile-logout")) { Text(tr("Удалить сохранённый профиль","Forget saved profile"),color=palette.error) }
                }
            } else {
                FocusPanel {
                    OutlinedTextField(address,{address=it;m.error=null},label={Text(tr("Адрес панели","Panel URL"))},
                        placeholder={Text("panel.example",maxLines=1,overflow=TextOverflow.Ellipsis)},leadingIcon={Icon(Marks.Globe,null)},singleLine=true,
                        prefix={if(address.trim().isEmpty() || panelAddress(address)!=address.trim())Text("https://",color=muted)},
                        enabled=!m.busy,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri,imeAction=ImeAction.Next),
                        modifier=Modifier.fillMaxWidth().testTag("address"),shape=radius)
                    ProtectedSecretField(secret,{secret=it;m.error=null},tr("API-токен","API token"),
                        leadingIcon={Icon(Icons.Outlined.Lock,null)},enabled=!m.busy,
                        modifier=Modifier.fillMaxWidth().testTag("credential"),onDone={submit()})
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("save").toggleable(save,enabled=!m.busy,role=Role.Checkbox) { save=it },
                        verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked=save,onCheckedChange=null,enabled=!m.busy)
                        Spacer(Modifier.width(12.dp))
                        Text(tr("Сохранить токен на устройстве","Save the token on this device"),style=MaterialTheme.typography.bodyMedium)
                    }
                    Small(tr("Для сохранения токена требуется защита устройства.",
                        "Device security is required to store a token."))
                    Small(tr("Незавершённый ввод очищается при уходе из приложения или завершении процесса.",
                        "Unsubmitted input is cleared when leaving the app or ending its process."))
                    Button(onClick=::submit,enabled=!m.busy,modifier=Modifier.fillMaxWidth().heightIn(min=50.dp).testTag("connect"),shape=radius) {
                        Text(tr("Проверить и войти","Check and connect"))
                    }
                }
            }
            DraftDiscardedNotice(m)
            m.error?.let { Notice(it) }
            if(!m.stored && m.notifications.settings.enabled) {
                TextButton(onClick={m.notifications.disable();m.notificationTap=null},
                    modifier=Modifier.testTag("notify-remove-signed-out")) {
                    Text(tr("Выключить уведомления и удалить фоновый токен","Turn off notifications and remove background token"))
                }
            }
            OutlinedButton(onClick={draft.clear();m.offline()},enabled=!m.busy,
                modifier=Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("demo"),shape=RoundedCornerShape(26.dp)) {
                Icon(Icons.Outlined.PlayArrow,null); Spacer(Modifier.width(8.dp))
                Text(tr("Открыть демо без сети","Open offline demo"))
            }
            Small(tr("В демо только вымышленные данные. Адрес и токен не нужны.","Demo data is fictional. No address or token required."),Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

private val tabs = listOf(Screen.HOME,Screen.USERS,Screen.NODES,Screen.MORE)
private val tabIcons = listOf(Marks.Grid, Marks.People, Marks.Nodes, Marks.More)
@Composable private fun screenName(tab: Screen) = when(tab) {
    Screen.HOME -> tr("Главная","Home")
    Screen.USERS -> tr("Пользователи","Users")
    Screen.NODES -> tr("Ноды","Nodes")
    Screen.MORE -> tr("Ещё","More")
    Screen.NOTIFICATIONS -> tr("Уведомления","Notifications")
    Screen.USER -> tr("Пользователь","User")
    Screen.NODE -> tr("Нода","Node")
    Screen.CATALOG,Screen.RECORD -> tr("Управление","Management")
    Screen.HWID_INSPECTOR -> tr("Инспектор HWID","HWID inspector")
    Screen.SRH_INSPECTOR -> tr("Инспектор SRH","SRH inspector")
    Screen.TORRENT_REPORTS -> tr("Torrent Blocker","Torrent Blocker")
    Screen.SESSIONS_EXPLORER -> tr("Обозреватель сессий","Sessions explorer")
    Screen.SUBSCRIPTION_SETTINGS -> tr("Настройки подписки","Subscription settings")
    Screen.INFRA_BILLING -> tr("Инфра-биллинг","Infra billing")
    Screen.SYSTEM_STATISTICS -> tr("Статистика","Statistics")
    Screen.RECAP -> tr("Сводка","Recap")
    Screen.SQUAD_USAGE -> tr("Трафик сквада","Squad traffic")
    Screen.SQUAD_NODES -> tr("Доступные ноды","Accessible nodes")
    Screen.USER_METADATA,Screen.NODE_METADATA -> tr("Метаданные","Metadata")
    Screen.PROFILE_COMPUTED -> tr("Итоговый конфиг","Computed config")
    Screen.SYSTEM_CONFIGURATION -> tr("Конфигурация панели","Panel configuration")
    Screen.KEY_TOOLS -> tr("Генерация ключей","Key generation")
    Screen.NODE_GEOCHECK -> tr("Геопроверка ноды","Node geocheck")
    Screen.GROUP_USAGE -> tr("Трафик группы нод","Node group traffic")
    Screen.USER_USAGE,Screen.NODE_USAGE,Screen.ALL_USAGE -> tr("История трафика","Traffic history")
}
private fun parent(tab: Screen) = when(tab) {
    Screen.NOTIFICATIONS -> Screen.MORE
    Screen.USER,Screen.USER_USAGE,Screen.USER_METADATA -> Screen.USERS
    Screen.NODE,Screen.NODE_USAGE,Screen.NODE_METADATA,Screen.NODE_GEOCHECK -> Screen.NODES
    Screen.CATALOG,Screen.RECORD,Screen.HWID_INSPECTOR,Screen.SRH_INSPECTOR,Screen.TORRENT_REPORTS,Screen.SESSIONS_EXPLORER,Screen.SUBSCRIPTION_SETTINGS,Screen.INFRA_BILLING,Screen.SYSTEM_STATISTICS,Screen.RECAP,Screen.SQUAD_USAGE,Screen.SQUAD_NODES,Screen.GROUP_USAGE,Screen.ALL_USAGE,Screen.PROFILE_COMPUTED,Screen.SYSTEM_CONFIGURATION,Screen.KEY_TOOLS -> Screen.MORE
    else -> tab
}
@Composable internal fun DraftDiscardedNotice(m:PanelModel) {
    if(!m.draftDiscarded)return
    Row(Modifier.fillMaxWidth().noticeBand().padding(horizontal=12.dp)
        .testTag("draft-discarded"),verticalAlignment=Alignment.CenterVertically) {
        Text(tr("Несохранённый ввод очищен в целях безопасности. Введите заново.",
            "Unsubmitted input was cleared for security. Enter it again."),
            Modifier.weight(1f).semantics {liveRegion=LiveRegionMode.Polite},style=MaterialTheme.typography.bodySmall)
        IconButton(onClick=m::acknowledgeDiscardedDraft,modifier=Modifier.testTag("draft-discarded-dismiss")) {
            Icon(Icons.Outlined.Close,tr("Закрыть","Close"))
        }
    }
}
@Composable private fun PageNotice(m:PanelModel,active:Boolean) {
    if(active && m.form==null)DraftDiscardedNotice(m)
    if(active)m.notice?.let { notice ->
        Row(Modifier.fillMaxWidth().noticeBand().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(notice.show(),Modifier.weight(1f).semantics {liveRegion=LiveRegionMode.Polite},style=MaterialTheme.typography.bodySmall)
            IconButton(onClick={m.notice=null}) {Icon(Icons.Outlined.Close,tr("Закрыть","Close"))}
        }
    }
    if(active && !m.demo && m.previousOperationUnknown) {
        Row(Modifier.fillMaxWidth().background(palette.errorContainer).padding(horizontal=12.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text(tr("Исход предыдущей операции неизвестен. Проверьте результат перед повтором.",
                "Previous operation outcome unknown. Verify the result before retrying."),
                Modifier.weight(1f).semantics {liveRegion=LiveRegionMode.Polite},color=palette.onErrorContainer,
                style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=m::acknowledgeUnknownWrite, enabled=!m.writing && !m.busy,modifier=Modifier.testTag("unknown-write-ack")) {
                Text(tr("Проверено","Verified"))
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if(active && m.busy)LinearProgressIndicator(Modifier.fillMaxSize())
    }
}

@Composable private fun Top(m: PanelModel,screen:Screen=m.screen,active:Boolean=true) {
    val back=screen!=parent(screen)
    val title=when(screen) {
        Screen.CATALOG,Screen.RECORD -> m.area.title.show()
        in tabs -> screenName(screen)
        else -> if(m.connections!=null)tr("Подключения","Connections") else m.userPart?.label?.show() ?: screenName(screen)
    }
    val large=LocalDensity.current.fontScale>1.16f
    val stacked=large || title.length>14
    Row(Modifier.fillMaxWidth().heightIn(min=68.dp).padding(start=12.dp,end=16.dp,top=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        if(back) IconButton(onClick=m::back,enabled=active,modifier=Modifier.testTag("back")) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack,tr("Назад","Back"))
        }
        Icon(painterResource(R.drawable.ic_brand),null,Modifier.size(if(back)26.dp else 38.dp)
            .testTag("header-brand"),tint=LocalAccent.current?.primary ?: Color.Unspecified)
        Column(Modifier.weight(1f)) {
            Text(title,Modifier.semantics { heading() },style=MaterialTheme.typography.headlineSmall.copy(
                fontSize=if(stacked)18.sp else 22.sp,lineHeight=if(stacked)23.sp else 29.sp,letterSpacing=(-.65).sp))
            if(m.demo && stacked)Small(tr("ДЕМО","DEMO"),color=amber)
        }
        if(m.demo && !stacked)Text(tr("ДЕМО","DEMO"),color=amber,style=MaterialTheme.typography.labelSmall,
            letterSpacing=.6.sp)
        if(screen!=Screen.MORE && screen!=Screen.NOTIFICATIONS)Lens(Modifier.size(48.dp),24.dp) {
            IconButton(onClick=m::reload,enabled=active && !m.busy,modifier=Modifier.fillMaxSize().testTag("refresh")) {
                Icon(Icons.Outlined.Refresh,tr("Обновить","Refresh"),Modifier.size(22.dp))
            }
        }
    }
}

@Composable private fun Bottom(m:PanelModel,source:androidx.compose.ui.graphics.layer.GraphicsLayer?,request:TabRequest<Screen>,mode:DockRenderMode,modifier:Modifier=Modifier) {
    val weights=tabs.map {1f}
    GlassDock(tabs,tabIcons,tabs.map {screenName(it)},tabs.indexOf(parent(m.screen)).coerceAtLeast(0),weights,source,tabs.indexOf(request.intended).coerceAtLeast(0),request.select,mode,modifier,activateSelected=m.screen!=parent(m.screen) || m.connections!=null)
}
@Composable private fun Sidebar(m: PanelModel,logout:()->Unit) {
    Column(Modifier.width(222.dp).fillMaxHeight().background(palette.surface).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.height(10.dp))
        Wordmark()
        Spacer(Modifier.height(16.dp))
        tabs.forEachIndexed { i,tab ->
            val active=parent(m.screen)==tab
            val activeFill=palette.primaryContainer
            val fill by animateColorAsState(if(active)activeFill else Color.Transparent,tween(QUICK_MOTION),label="sidebar selection")
            Row(Modifier.fillMaxWidth().clip(radius)
                .background(fill)
                .clickable { m.go(tab) }.testTag("tab-$tab").semantics { selected=active;role=Role.Tab }
                .padding(horizontal=12.dp,vertical=15.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(tabIcons[i],null,tint=if(active)palette.primary else muted)
                Text(screenName(tab),style=MaterialTheme.typography.titleSmall,color=if(active)palette.primary else muted)
            }
        }
        Spacer(Modifier.weight(1f))
        if(!m.demo)Tag(m.panelVersionLabel)
        TextButton(onClick=logout,enabled=!m.busy && !m.writing,
            colors=ButtonDefaults.textButtonColors(contentColor=palette.error),modifier=Modifier.testTag("sidebar-logout")) {
            Icon(Icons.AutoMirrored.Outlined.ExitToApp,null);Spacer(Modifier.width(8.dp))
            Text(logoutLabel(m))
        }
    }
}
