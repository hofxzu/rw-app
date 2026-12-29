package dev.rw.console

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.serialization.json.*

@Composable fun MenuButton(label:String,tag:String,modifier:Modifier=Modifier,stretch:Boolean=false,content:@Composable ColumnScope.(close:()->Unit)->Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        if(stretch) Lens(Modifier.fillMaxWidth(),26.dp) {
            TextButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag),
                contentPadding=PaddingValues(horizontal=9.dp,vertical=5.dp),colors=ButtonDefaults.textButtonColors(contentColor=glassInk)) {
                Text(label,modifier=Modifier.weight(1f,fill=false),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                MenuChevron(open)
            }
        } else OutlinedButton(onClick={open=true},shape=androidx.compose.foundation.shape.CircleShape,
            modifier=Modifier.testTag(tag).heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=14.dp,vertical=8.dp),
            colors=ButtonDefaults.outlinedButtonColors(containerColor=palette.surface,contentColor=palette.primary),
            border=BorderStroke(1.dp,quietLine)) {
            Text(label,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            MenuChevron(open)
        }
        DropdownMenu(open,{open=false}) { content { open=false } }
    }
}
@Composable fun MenuOption(title:String,tag:String,danger:Boolean=false,action:()->Unit) {
    DropdownMenuItem(text={Text(title,color=if(danger)palette.error else palette.onSurface)},
        onClick=action,modifier=Modifier.testTag(tag))
}

// Keep list actions on a single row without shrinking the 48dp touch targets.
@Composable internal fun CompactMenu(icon:ImageVector,label:String,tag:String,count:Int=0,
                                    content:@Composable ColumnScope.(close:()->Unit)->Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BadgedBox(badge={if(count>0)Badge {Text(count.toString())}}) {
            CompactAction(icon,label,tag,active=count>0){open=true}
        }
        DropdownMenu(open,{open=false}) {
            DropdownMenuItem(text={Text(label,style=MaterialTheme.typography.labelMedium)},enabled=false,onClick={})
            HorizontalDivider()
            content {open=false}
        }
    }
}

@Composable fun UserToolbar(m:PanelModel,visible:List<JsonObject>) {
    val selected=m.selected
    val many=selected.isNotEmpty()
    Row(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
        if((visible.isNotEmpty() || many) && !m.demo) {
            CompactMenu(Icons.Outlined.Check,if(many) tr("Выбрано","Selected")+" · "+selected.size else tr("Выбор","Selection"),"selection",selected.size) { close ->
                if(visible.isNotEmpty())MenuOption(tr("Выбрать страницу","Select page"),"select-page") {
                    close()
                    m.select((selected+visible.map { it.text("id") }).take(500))
                }
                if(many) {
                    MenuOption(tr("Снять выделение","Clear selection"),"select-none"){close();m.select(emptySet())}
                    HorizontalDivider()
                    listOf(AccountAction.UPDATE,AccountAction.SQUADS,AccountAction.EXTEND,AccountAction.RESET,
                        AccountAction.REVOKE,AccountAction.DELETE).forEach { action ->
                        MenuOption(action.label.show(),"bulk-$action",action==AccountAction.DELETE) {
                            close()
                            m.edit { bulkUsers(action,selected) }
                        }
                    }
                }
            }
        }
        if(!many && !m.demo)CompactMenu(Marks.People,tr("Вся база","All users"),"all-users") { close ->
            listOf(AccountAction.UPDATE,AccountAction.EXTEND,AccountAction.RESET).forEach { action ->
                MenuOption(action.label.show(),"all-$action") {
                    close()
                    m.edit { bulkUsers(action,emptySet(),true,russian=m.russian) }
                }
            }
            HorizontalDivider()
            statuses.forEach { status ->
                MenuOption(tr("Удалить","Delete")+" · "+statusText(status),"delete-$status",true){
                    close()
                    m.edit { bulkUsers(AccountAction.DELETE,emptySet(),true,status,m.russian) }
                }
            }
        }
    }
}

enum class UserPart(val label:Label) {
    SUBSCRIPTION(Label("Подписка","Subscription")),KEYS(Label("Ключи подключения","Connection keys")),
    HISTORY(Label("История запросов","Request history")),NODES(Label("Доступные ноды","Accessible nodes")),
    HWID(Label("Устройства HWID","HWID devices"));
    fun path(id:String)=when(this) {
        SUBSCRIPTION -> "subscriptions/by-id/$id"
        KEYS -> "subscriptions/connection-keys/$id"
        HISTORY -> "users/$id/subscription-request-history"
        NODES -> "users/$id/accessible-nodes"
        HWID -> "hwid/devices/$id"
    }
}

@Composable internal fun RowScope.EditAction(tag:String,enabled:Boolean,edit:()->Unit) {
    Lens(Modifier.weight(1f),26.dp,accent=true) {
        TextButton(onClick=edit,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag),
            contentPadding=PaddingValues(horizontal=9.dp,vertical=6.dp),
            colors=ButtonDefaults.textButtonColors(contentColor=Color.White)) {
            Icon(Icons.Outlined.Edit,null,Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
            Text(tr("Изменить","Edit"),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable fun UserActions(m:PanelModel,user:JsonObject) {
    val actions=buildList {
        add(if(user.text("status")=="DISABLED")AccountAction.ENABLE else AccountAction.DISABLE)
        add(AccountAction.EXTEND)
        add(AccountAction.RESET)
        if(!m.demo){ add(AccountAction.REVOKE); add(AccountAction.PASSWORDS) }
        add(AccountAction.DELETE)
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        EditAction("edit-user",!m.busy) { m.edit { userEditor(user) } }
        MenuButton(tr("Действия","Actions"),"user-actions",Modifier.weight(1f),true){ close ->
            actions.forEach { action ->
                MenuOption(action.label.show(),"action-$action",action==AccountAction.DELETE){
                    close()
                    m.edit { accountAction(user,action) }
                }
            }
        }
    }
}

// Keep the server's original string. Do not derive URLs, decode keys or stringify JSON nulls.
private fun JsonElement?.privateText()=(this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

internal fun JsonObject.subscriptionLink():String? =
    if(flag("isFound"))get("subscriptionUrl").privateText() else null

/** Only plain non-blank strings from an array: anything else is unsupported and never displayed. */
internal fun privateStrings(value:JsonElement?):List<String> =
    (value as? JsonArray).orEmpty().mapNotNull { it.privateText() }

/** Values of a name→string map such as ssConfLinks, in server order. */
internal fun privateStringValues(value:JsonElement?):List<String> =
    (value as? JsonObject)?.values.orEmpty().mapNotNull { it.privateText() }

internal fun PanelModel.copyPrivateValue(value:String) {
    if(covered || screen!=Screen.USER || value.isBlank())return
    notice=try {
        val clip=ClipData.newPlainText("RW App",value)
        val sensitive=if(Build.VERSION.SDK_INT>=33)ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE"
        clip.description.extras=PersistableBundle().apply { putBoolean(sensitive,true) }
        val clipboard=getApplication<Application>().getSystemService(ClipboardManager::class.java)
        if(clipboard==null)Label("Буфер обмена недоступен","Clipboard unavailable")
        else {
            clipboard.setPrimaryClip(clip)
            Label("Скопировано в буфер","Copied to clipboard")
        }
    } catch (_:RuntimeException) {
        Label("Не удалось скопировать","Could not copy to clipboard")
    }
}

@Composable internal fun UserResources(m:PanelModel) {
    SectionRule()
    ActionLine(if(m.copyingSubscription)tr("Получение ссылки…","Loading link…")
        else tr("Скопировать подписку","Copy subscription link"),
        Marks.Copy,tag="copy-subscription",enabled=!m.busy,onClick=m::copySubscription)
    UserPart.entries.forEach { part ->
        val icon=when(part) {
            UserPart.SUBSCRIPTION -> Marks.Globe
            UserPart.KEYS -> Marks.Shield
            UserPart.HISTORY -> Marks.Clock
            UserPart.NODES -> Marks.Nodes
            UserPart.HWID -> Marks.Chip
        }
        SectionRule()
        ActionLine(part.label.show(),icon,tag="part-$part",enabled=!m.busy) {m.inspectUser(part)}
    }
}

@Composable private fun PrivateValue(m:PanelModel,title:String,value:String,qr:Boolean=false) {
    var show by remember(value) { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(title,modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            IconButton(enabled=!m.busy,onClick={m.copyPrivateValue(value)}) {
                Icon(Marks.Copy,tr("Скопировать","Copy")+" · "+title)
            }
            TextButton(enabled=!m.busy,onClick={show=true}) { Text(tr("Показать","Show")) }
        }
        Small("••••••••••••")
    }
    if(show)Dialog(onDismissRequest={show=false},properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn)) {
        Surface(shape=radius,color=palette.surface) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Heading(title)
            Text(value,style=MaterialTheme.typography.bodySmall)
            if(qr) {
                val code=remember(value) {runCatching {
                    val matrix=QRCodeWriter().encode(value,BarcodeFormat.QR_CODE,520,520)
                    val pixels=IntArray(matrix.width*matrix.height){index->
                        if(matrix[index%matrix.width,index/matrix.width])android.graphics.Color.BLACK else android.graphics.Color.WHITE
                    }
                    Bitmap.createBitmap(pixels,matrix.width,matrix.height,Bitmap.Config.ARGB_8888).asImageBitmap()
                }.getOrNull()}
                if(code!=null) Image(code,tr("QR-код подписки","Subscription QR code"),
                    modifier=Modifier.align(Alignment.CenterHorizontally).sizeIn(maxWidth=300.dp,maxHeight=300.dp)
                        .background(Color.White).padding(6.dp))
            }
            OutlinedButton(onClick={show=false},shape=radius,modifier=Modifier.fillMaxWidth()) {Text(tr("Закрыть","Close"))}
            }
        }
    }
}
@Composable fun UserPanel(m:PanelModel,part:UserPart,data:JsonObject) {
    val user=m.detail ?: return
    val id=user.number("id")
    LazyColumn(Modifier.fillMaxSize().testTag("user-data"),contentPadding=screenPadding(),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { FocusPanel { SectionTitle(userName(user)) } }
        when(part) {
            UserPart.HISTORY -> {
                item { Small(tr("Последние 24 запроса","Last 24 requests")+" · "+(data.trafficBytes("total")?.toString() ?: "—")) }
                items(data.items("records")) { record ->
                    Panel {
                        Heading(date(record.text("requestAt"),true))
                        Value("IP",record.text("requestIp"))
                        Value("User-Agent",record.text("userAgent"))
                        Value(tr("Правило","Rule"),record.text("srrRuleName"))
                        Value(tr("Ответ","Response"),record.text("srrResponseType"))
                    }
                }
            }
            UserPart.NODES -> {
                val rows=data.items("activeNodes")
                if(rows.isEmpty())item { Small(tr("Нет доступных нод","No accessible nodes")) }
                items(rows) { n->Panel {
                    Heading(n.text("countryCode")+" · "+n.text("nodeName"))
                    Value(tr("Профиль","Profile"),n.text("configProfileName"))
                    n.items("activeSquads").forEach { group ->
                        Value(group.text("squadName"),(group["activeInbounds"] as? JsonArray)?.joinToString { it.jsonPrimitive.content }.orEmpty())
                    }
                } }
            }
            UserPart.HWID -> {
                val devices=data.items("devices")
                item {
                    Small(tr("Всего устройств","Total devices")+" · "+(data.trafficBytes("total")?.toString() ?: "—"))
                    if(devices.isNotEmpty())TextButton(onClick={
                        m.edit {
                            ActionForm(Label("Удалить все устройства","Remove all devices"),userName(user),deleteWarning,
                                count=devices.size,checkFresh={
                                    get("hwid/devices/$id").obj().getValueOrFault("devices").arr().map{it.obj().required("hwid")}.sorted()==
                                    devices.map{it.required("hwid")}.sorted()
                                }) {
                                Change("POST","hwid/devices/delete-all",buildJsonObject { put("userId",id) })
                            }
                        }
                    }){Text(tr("Удалить все","Remove all"),color=palette.error)}
                }
                items(devices) { device -> Panel {
                    Heading(device.text("deviceModel").ifEmpty { "HWID" })
                    Value("HWID",device.text("hwid"))
                    Value(tr("Платформа","Platform"),device.text("platform")+" "+device.text("osVersion"))
                    Value("IP",device.text("requestIp"))
                    Value("User-Agent",device.text("userAgent"))
                    Value(tr("Добавлено","Added"),date(device.text("createdAt"),true))
                    TextButton(onClick={
                        m.edit {
                            ActionForm(Label("Удалить устройство","Remove device"),
                                userName(user)+" · "+device.text("deviceModel")+" · …"+device.text("hwid").takeLast(6),deleteWarning) {
                                Change("POST","hwid/devices/delete",buildJsonObject {
                                    put("userId",id);put("hwid",device.required("hwid"))
                                })
                            }
                        }
                    }) {Text(tr("Удалить","Remove"),color=palette.error)}
                } }
            }
            UserPart.SUBSCRIPTION -> {
                if(!data.flag("isFound")) {
                    item {Small(tr("Подписка недоступна","Subscription unavailable"))}
                    return@LazyColumn
                }
                val profile=data.child("user")
                item { Panel {
                    Heading(profile.text("username"))
                    Status(profile.text("userStatus"))
                    Value(tr("Осталось дней","Days left"),profile.text("daysLeft"))
                    Value(tr("Истекает","Expires"),date(profile.text("expiresAt"),true))
                    Traffic(profile.text("trafficUsedBytes").toLongOrNull()?.takeIf{it>=0},profile.text("trafficLimitBytes").toLongOrNull()?.takeIf{it>=0})
                } }
                val url=data.subscriptionLink()
                item {
                    if(url==null)Small(tr("Панель не вернула ссылку на подписку","No subscription URL returned"))
                    else PrivateValue(m,tr("Ссылка на подписку","Subscription URL"),url,true)
                }
                val links=privateStrings(data["links"])
                val ssLinks=privateStringValues(data["ssConfLinks"])
                if(links.isEmpty() && ssLinks.isEmpty())item {
                    Small(tr("Панель не вернула ссылки подключения","No connection links returned"))
                }
                itemsIndexed(links) { index,link ->
                    PrivateValue(m,tr("Подключение","Connection")+" "+(index+1),link)
                }
                itemsIndexed(ssLinks) { index,link -> PrivateValue(m,"SS Conf · "+(index+1),link) }
            }
            UserPart.KEYS -> {
                val groups=listOf("enabledKeys" to Label("Активные","Enabled"),"hiddenKeys" to Label("Скрытые","Hidden"),
                    "disabledKeys" to Label("Отключённые","Disabled")).map { (name,label) ->
                    label to privateStrings(data[name])
                }
                if(groups.all { it.second.isEmpty() })item {
                    Small(tr("Панель не вернула ключи подключения","No connection keys returned"))
                }
                groups.forEach { (label,keys) ->
                    item { Heading(label.show()+" · "+keys.size) }
                    itemsIndexed(keys) { i, key -> PrivateValue(m,label.show()+" · "+(i+1),key) }
                }
            }
        }
    }
}
