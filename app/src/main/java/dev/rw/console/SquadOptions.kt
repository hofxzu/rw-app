package dev.rw.console

import kotlinx.serialization.json.*

val overrideLabel=Label("Переопределить настройки","Override defaults")
val useOverride="override" to "true"
val hwidFields=listOf(
    Field("enabled",Label("Проверять HWID","Enable HWID checks"),Input.SWITCH,true),
    Field("fallbackDeviceLimit",Label("Лимит устройств по умолчанию","Default device limit"),Input.NUMBER,true,min=0,max=9999),
    Field("maxDevicesAnnounce",Label("Сообщение при превышении лимита","Device limit message"),Input.NOTE,nullable=true,max=200)
)
val remarkFields=listOf(
    "expiredUsers" to Label("Срок истёк","Expired users"),
    "limitedUsers" to Label("Лимит исчерпан","Limited users"),
    "disabledUsers" to Label("Пользователь отключён","Disabled users"),
    "emptyHosts" to Label("Нет хостов","No hosts"),
    "HWIDMaxDevicesExceeded" to Label("Превышен лимит устройств","HWID device limit exceeded"),
    "HWIDNotSupported" to Label("HWID не поддерживается","HWID not supported")
).map { (k,label)->Field(k,label,Input.LINES,true,
    hint=Label("По одному сообщению на строку","One message per line")) }

enum class SquadTab(val title:Label) {
    TEMPLATES(Label("Шаблоны подписки","Subscription templates")),
    SUBPAGE(Label("Страница подписки","Subscription page")),
    SETTINGS(Label("Настройки подписки","Subscription settings")),
    HOSTS(Label("Настройки хостов","Host overrides")),
    HEADERS(Label("Заголовки ответа","Response headers")),
    HWID(Label("Настройки HWID","HWID settings")),
    REMARKS(Label("Сообщения","Custom remarks"))
}
private val headerName=Regex("""[!#$%&'*+\-.0-9A-Z^_`a-z|~]+""")
fun checkedHeaders(field:String,value:String):JsonObject {
    val additions=linkedMapOf<String,JsonElement>()
    parseBoundedJson(value).arr().forEachIndexed { i,it ->
        val key=it.obj().text("key").trim().lowercase()
        val text=it.obj().text("value").trim()
        if(key.isEmpty() && text.isEmpty())return@forEachIndexed
        if(!headerName.matches(key))throw FieldError(field,Label("Неверное имя в строке ${i+1}","Invalid name in row ${i+1}"))
        additions[key]=JsonPrimitive(text)
    }
    additions.forEach { (_,v)->
        val text=v.jsonPrimitive.content
        if(!text.startsWith("rwEncodeBase64:") && text.any { it.code !in 32..126 })
            throw FieldError(field,Label("Для нескольких строк и Unicode используйте префикс rwEncodeBase64:",
                "Use the rwEncodeBase64: prefix for multiple lines and Unicode"))
    }
    return JsonObject(additions)
}
fun removeHeaders(field:String,items:JsonArray):JsonArray {
    val keys=items.map { it.jsonPrimitive.content.trim().lowercase() }.filter(String::isNotBlank).distinct()
    if(keys.any { !headerName.matches(it) })throw FieldError(field,Label("Проверьте имена заголовков","Check header names"))
    return jsonIds(keys)
}
val headerAdd=Field("responseHeadersAdd",Label("Добавить заголовки","Add headers"),Input.HEADERS,sensitive=true,
    hint=Label("При повторении имени используется последнее значение.","The last value for each header name is used."))
val headerRemove=Field("responseHeadersRemove",Label("Удалить заголовки","Remove headers"),Input.LINES,
    hint=Label("По одному имени на строку","One name per line"))
val subOverrides=listOf(
    Field("serveJsonAtBaseSubscription",Label("Выдавать JSON по основному адресу","Serve JSON at the base URL"),Input.SWITCH),
    Field("isShowCustomRemarks",Label("Показывать свои сообщения","Show custom remarks"),Input.SWITCH),
    Field("randomizeHosts",Label("Перемешать хосты","Shuffle hosts"),Input.SWITCH)
)
val hostOverrides=listOf(
    Field("serverDescription",Label("Описание сервера","Server description"),max=30,nullable=true),
    Field("vlessRouteId",Label("ID маршрута VLESS","VLESS route ID"),Input.NUMBER,nullable=true,min=0,max=65535)
)

private fun squadPatch(squad:JsonObject,key:String,value:JsonElement) =
    patchRecord(Area.EXTERNAL,squad,buildJsonObject { put(key,value) })

fun overridesForm(squad:JsonObject,tab:SquadTab):ActionForm {
    val hosts=tab==SquadTab.HOSTS
    val key=if(hosts)"hostOverrides" else "subscriptionSettings"
    val fields=if(hosts)hostOverrides else subOverrides
    val current=squad.child(key)
    val initial=buildJsonObject {
        fields.forEach {
            put("use-"+it.name,it.name in current)
            put(it.name,current[it.name] ?: if(it.type==Input.SWITCH)JsonPrimitive(false)else JsonNull)
        }
    }
    val controls=fields.flatMap { f->
        val flag="use-"+f.name
        listOf(Field(flag,Label("Задать · "+f.label.ru,"Override · "+f.label.en),Input.SWITCH),
            f.copy(whenSet=flag to "true"))
    }
    return ActionForm(tab.title,squad.required("name"),squadRisk,controls,initial) { changed ->
        val all=initial+changed
        val result=current.toMutableMap()
        fields.forEach { f->
            if(all["use-"+f.name]?.jsonPrimitive?.boolean==true) result[f.name]=all.getValue(f.name)
            else result.remove(f.name)
        }
        squadPatch(squad,key,JsonObject(result))
    }
}
fun optionalGroup(squad:JsonObject,tab:SquadTab):ActionForm {
    val hwid=tab==SquadTab.HWID
    val key=if(hwid)"hwidSettings" else "customRemarks"
    val fields=if(hwid)hwidFields else remarkFields
    val current=squad.child(key)
    val defaults=if(hwid)buildJsonObject {
        put("enabled",false);put("fallbackDeviceLimit",999);put("maxDevicesAnnounce",JsonNull)
    } else buildJsonObject {
        val defaults=listOf("Subscription expired","Subscription limited","Subscription disabled","No hosts found",
            "HWID device limit exceeded","HWID not supported")
        fields.forEachIndexed { i,f ->put(f.name,jsonIds(if(i<3)listOf(defaults[i],"Contact support")else listOf(defaults[i]))) }
    }
    val initial=JsonObject(defaults+current+("override" to JsonPrimitive(squad[key] is JsonObject)))
    return ActionForm(tab.title,squad.required("name"),squadRisk,
        listOf(Field("override",overrideLabel,Input.SWITCH))+fields.map {it.copy(whenSet=useOverride)},initial) { patch ->
        val all=JsonObject(initial+patch)
        val updated=if(all.flag("override"))all.exclude("override") else JsonNull
        squadPatch(squad,key,updated)
    }
}
fun templateChoices(squad:JsonObject,templates:List<JsonObject>):ActionForm {
    val existing=squad.items("templates")
    val initial=buildJsonObject {existing.forEach { put(it.required("templateType"),it.required("templateUuid")) }}
    val fields=templateTypes.map { type->
        val list=templates.filter { it.text("templateType")==type && !it.text("name").equals("default",true) }
        Field(type,Label(type),Input.PICK,nullable=true,options=list.options(),enabled=list.isNotEmpty() || initial.containsKey(type))
    }
    return ActionForm(SquadTab.TEMPLATES.title,squad.required("name"),squadRisk,fields,initial) { patch ->
        val replacements=(initial+patch).filterValues { it!=JsonNull }
        squadPatch(squad,"templates",buildJsonArray {
            replacements.forEach { (type,uuid)->add(buildJsonObject { put("templateType",type);put("templateUuid",uuid) }) }
        })
    }
}
suspend fun Gateway.squadOptions(squad:JsonObject,tab:SquadTab):ActionForm = when(tab) {
    SquadTab.SETTINGS,SquadTab.HOSTS -> overridesForm(squad,tab)
    SquadTab.HWID,SquadTab.REMARKS -> optionalGroup(squad,tab)
    SquadTab.TEMPLATES -> templateChoices(squad,get("subscription-templates").obj().getValueOrFault("templates").arr().map { it.obj() })
    SquadTab.SUBPAGE -> {
        val list=related("subscription-page-configs","configs") ?: throw Problem(Fault.FORBIDDEN)
        ActionForm(tab.title,squad.required("name"),squadRisk,
            listOf(Field("subpageConfigUuid",tab.title,Input.PICK,nullable=true,options=list)),squad) {
            patchRecord(Area.EXTERNAL,squad,it)
        }
    }
    SquadTab.HEADERS -> ActionForm(tab.title,squad.required("name"),squadRisk,listOf(headerAdd,headerRemove),squad) {
        val removed=it[headerRemove.name]
        val values=if(removed==null)it else it.withFields(headerRemove.name to removeHeaders(headerRemove.name,removed.arr()))
        patchRecord(Area.EXTERNAL,squad,values)
    }
}
