package dev.rw.console

import kotlinx.serialization.json.*
import java.net.InetAddress

val ipStates=listOf("INBOUND","OUTBOUND","MANAGEMENT","TRANSIT","MONITORING","RESERVE","BLOCKED","FLAGGED","DEPRECATED","UNKNOWN")
fun checkedIps(input:String):JsonArray {
    val rows=parseBoundedJson(input).arr()
    if(rows.size>64)throw FieldError("ips",Label("До 64 адресов","Up to 64 addresses"))
    rows.forEachIndexed { i,r ->
        val ip=r.obj().text("ip")
        val valid=if(':' in ip) {
            ip.matches(Regex("[0-9a-fA-F:.]{2,45}")) && runCatching { InetAddress.getByName(ip) }.isSuccess
        } else {
            val parts=ip.split('.')
            parts.size==4 && parts.all { p->p.toIntOrNull()?.let { it in 0..255 && it.toString()==p }==true }
        }
        if(!valid || r.obj().text("status") !in ipStates)
            throw FieldError("ips",Label("Проверьте адрес № ${i+1}","Check address ${i+1}"))
    }
    return rows
}
val profileSection=Label("Профиль конфигурации","Config profile")
val nodeRestart=Label("Соединения пользователей могут прерваться.","User connections may be interrupted.")
val multiTagField=Field("tags",Label("Теги","Tags"),Input.TAGS,max=10,
    hint=Label("До 10 тегов через запятую. В каждом до 36 символов A–Z, 0–9, _ или :",
        "Up to 10 comma-separated tags. Each up to 36 characters A–Z, 0–9, _ or :"))
private val multiplierRule=Regex("""\d{1,3}(?:[.,]\d)?""")
private val proxyRule=Regex("""socks5://(?:[^:@/\s]+(?::[^@/\s]*)?@)?[^:@/\s]+:\d{1,5}""")
private val tracking="isTrafficTrackingActive" to "true"

fun List<JsonObject>.inboundOptions()=flatMap { p ->
    p.items("inbounds").map { i ->
        Option(i.required("uuid"),Label(p.required("name")+" · "+i.required("tag")),p.required("uuid"))
    }
}
suspend fun Gateway.profiles():List<JsonObject>? = try {
    get("config-profiles").obj().items("configProfiles")
} catch(e:Problem) { if(e.fault==Fault.FORBIDDEN)null else throw e }

fun profileFields(profiles:List<JsonObject>?,bulk:Boolean=false)=listOf(
    Field("activeConfigProfileUuid",profileSection,Input.PICK,true,
        options=profiles.orEmpty().options(),enabled=profiles!=null,section=profileSection),
    Field("activeInbounds",Label("Активные инбаунды","Active inbounds"),Input.MULTI,true,
        min=if(bulk)1 else 0,options=profiles.orEmpty().inboundOptions(),enabled=profiles!=null,parent="activeConfigProfileUuid")
)

fun nodeFields(create:Boolean,bulk:Boolean,profiles:List<JsonObject>?,plugins:List<Option>?,
               providers:List<Option>?,integrations:List<Option>?):List<Field> = buildList {
    if(!bulk)add(Field("name",Label("Название","Name"),required=true,min=3,max=30))
    add(Field("countryCode",Label("Код страны","Country code"),max=2,pattern=Regex("[A-Za-z]{2}"),
        hint=Label("Две буквы, XX для неизвестной страны","Two letters, XX for an unknown country")))
    if(!bulk){
        add(Field("address",Label("Адрес","Address"),required=true,min=2))
        add(Field("port",Label("Порт","Port"),Input.NUMBER,true,min=1,max=65535))
        if(!create)add(Field("proxyUrl",Label("Прокси SOCKS5","SOCKS5 proxy"),Input.SECRET,nullable=true,pattern=proxyRule,
            hint=Label("Адрес SOCKS5 с портом. Логин и пароль необязательны.","SOCKS5 address and port. Credentials are optional."),sensitive=true))
        addAll(profileFields(profiles))
    }
    add(Field("activePluginUuid",Label("Активный плагин","Active plugin"),Input.PICK,nullable=true,
        options=plugins.orEmpty(),enabled=plugins!=null))
    add(multiTagField)
    if(!create) {
        add(Field("integrationUuids",Label("Интеграции","Integrations"),Input.MULTI,max=20,
            options=integrations.orEmpty(),enabled=integrations!=null))
        add(Field("providerUuid",Label("Провайдер","Provider"),Input.PICK,nullable=true,
            section=Label("Инфра-биллинг","Infra billing"),options=providers.orEmpty(),enabled=providers!=null))
        if(!bulk) {
            add(Field("isTrafficTrackingActive",Label("Учитывать трафик","Track traffic"),Input.SWITCH))
            add(Field("trafficLimitBytes",Label("Лимит","Limit"),Input.GIB,min=0,whenSet=tracking))
            add(Field("trafficResetDay",Label("День сброса","Reset day"),Input.NUMBER,min=1,max=31,whenSet=tracking))
            add(Field("notifyPercent",Label("Порог уведомления, %","Notification threshold, %"),Input.NUMBER,min=0,max=100,whenSet=tracking))
        }
        add(Field("consumptionMultiplier",Label("Коэффициент трафика пользователя","User consumption multiplier"),
            Input.DECIMAL,min=0,max=100,pattern=multiplierRule,section=trafficSection,hint=Label("0–100 · 0,1","0–100 · 0.1")))
        add(Field("nodeConsumptionMultiplier",Label("Коэффициент трафика ноды","Node consumption multiplier"),
            Input.DECIMAL,min=0,max=100,pattern=multiplierRule,hint=Label("0–100 · 0,1","0–100 · 0.1")))
        add(Field("note",Label("Примечание","Note"),Input.NOTE,nullable=true,max=255))
        if(!bulk)add(Field("ips",Label("IP-адреса","IP addresses"),Input.IPS))
    }
}

fun buildNodeChange(node:JsonObject?,patch:JsonObject,selection:List<String> = emptyList()):Change {
    val body=patch.exclude("activeConfigProfileUuid","activeInbounds").toMutableMap()
    if("countryCode" in body)body["countryCode"]=JsonPrimitive(patch.text("countryCode").uppercase())
    if("activeConfigProfileUuid" in patch || "activeInbounds" in patch){
        val original=node?.child("configProfile")
        val originalId=original?.text("activeConfigProfileUuid")
        val id=patch.text("activeConfigProfileUuid").ifBlank { originalId.orEmpty() }
        if(id.isEmpty())throw FieldError("activeConfigProfileUuid",Label("Выберите профиль","Choose a profile"))
        val inbounds=patch["activeInbounds"] as? JsonArray ?: if(originalId==id)
            jsonIds(original?.items("activeInbounds").orEmpty().map { it.required("uuid") }) else JsonArray(emptyList())
        body["configProfile"]=buildJsonObject { put("activeConfigProfileUuid",id);put("activeInbounds",inbounds) }
    }
    if(selection.isNotEmpty()){
        val profile=body["configProfile"]
        if(profile!=null && profile.obj().getValue("activeInbounds").arr().isEmpty())
            throw FieldError("activeInbounds",Label("Выберите инбаунд","Choose an inbound"))
        return Change("POST",if(profile!=null)"nodes/bulk-actions/profile-modification" else "nodes/bulk-actions/update",
            buildJsonObject {
                put("uuids",jsonIds(selection))
                if(profile!=null)put("configProfile",profile) else put("fields",JsonObject(body))
            })
    }
    if(node==null)return Change("POST","nodes",JsonObject(body),Screen.NODE)
    body["uuid"]=JsonPrimitive(node.required("uuid"))
    return Change("PATCH","nodes",JsonObject(body))
}
suspend fun Gateway.nodeForm(node:JsonObject?=null,selected:List<JsonObject> = emptyList(),profileOnly:Boolean=false,
                             integrationsEnabled:Boolean=false):ActionForm {
    val bulk=selected.isNotEmpty()
    val create=node==null && !bulk
    val profiles=if(!bulk || profileOnly) profiles() else null
    if(profiles==null && (create || profileOnly))throw Problem(Fault.FORBIDDEN)
    val fields=if(profileOnly)profileFields(profiles,true)
        else nodeFields(create,bulk,profiles,related("node-plugins","nodePlugins"),
            if(!create)related("infra-billing/providers","providers") else null,
            if(!create && integrationsEnabled)related("node-integrations","nodeIntegrations") else null)
                .filterNot { it.name=="integrationUuids" && !integrationsEnabled }
    val initial=when {
        node!=null -> JsonObject(node+node.child("configProfile"))
        create -> buildJsonObject { put("port",2222);put("countryCode","XX");put("activeInbounds",JsonArray(emptyList())) }
        else -> JsonObject(emptyMap())
    }
    val title=when {
        create -> Label("Создать ноду","Create node")
        profileOnly -> Label("Сменить профиль","Change profile")
        bulk -> Label("Изменить ноды","Edit nodes")
        else -> Label("Изменить ноду","Edit node")
    }
    val scope=if(bulk)selected.joinToString { it.text("name") } else node?.text("name").orEmpty()
    return ActionForm(title,scope,nodeRestart,fields,initial,creating=create || profileOnly,
        count=selected.size.coerceAtLeast(1),bulk=bulk && !profileOnly) { values ->
        buildNodeChange(node,values,selected.map { it.required("uuid") })
    }
}

enum class NodeAction(val label:Label,val risk:Label) {
    ENABLE(Label("Включить","Enable"),nodeRestart),
    DISABLE(Label("Отключить","Disable"),nodeRestart),
    RESTART(Label("Перезапустить","Restart"),nodeRestart),
    RESET_TRAFFIC(Label("Сбросить трафик","Reset traffic"),resetWarning),
    DELETE(Label("Удалить","Delete"),deleteWarning)
}
fun nodeAction(items:List<JsonObject>,action:NodeAction,bulk:Boolean=false,all:Boolean=false):ActionForm {
    require(items.isNotEmpty() && (!all || action==NodeAction.RESTART && !bulk))
    val fields=if(action==NodeAction.RESTART && !bulk)listOf(
        Field("forceRestart",Label("Принудительный перезапуск","Force restart"),Input.SWITCH,true)
    ) else emptyList()
    val key=items.first().required("uuid")
    return ActionForm(if(all)Label("Перезапустить все ноды","Restart all nodes") else action.label,
        items.joinToString { it.required("name") },action.risk,fields,
        original=buildJsonObject { put("forceRestart",false) },creating=true,count=items.size,
        checkFresh=if(all)({get("nodes").arr().map{it.obj().checkedNode().required("uuid")}.sorted()==items.map{it.required("uuid")}.sorted()})else null) { values ->
        when {
            bulk -> {
                require(action!=NodeAction.DELETE)
                Change("POST","nodes/bulk-actions",buildJsonObject {
                    put("uuids",jsonIds(items.map { it.required("uuid") }))
                    put("action",action.name)
                })
            }
            all -> Change("POST","nodes/actions/restart-all",values)
            action==NodeAction.DELETE -> Change("DELETE","nodes/$key",after=Screen.NODES)
            else -> Change("POST","nodes/$key/actions/"+action.name.lowercase().replace('_','-'),
                if(action==NodeAction.RESTART)values else null)
        }
    }
}
