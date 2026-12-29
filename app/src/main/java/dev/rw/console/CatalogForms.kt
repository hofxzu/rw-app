package dev.rw.console

import kotlinx.serialization.json.*

enum class Area(val title:Label,val path:String,val listKey:String?) {
    INTERNAL(Label("Внутренние сквады","Internal squads"),"internal-squads","internalSquads"),
    EXTERNAL(Label("Внешние сквады","External squads"),"external-squads","externalSquads"),
    PROFILE(Label("Конфиг-профили","Config profiles"),"config-profiles","configProfiles"),
    SNIPPET(Label("Сниппеты","Snippets"),"snippets","snippets"),
    HOST(Label("Хосты","Hosts"),"hosts",null),
    TEMPLATE(Label("Шаблоны подписки","Subscription templates"),"subscription-templates","templates"),
    PAGE(Label("Страницы подписки","Subscription pages"),"subscription-page-configs","configs");

    fun key(record:JsonObject)=record.required(if(this==SNIPPET)"name" else "uuid")
    fun caption(record:JsonObject)=record.required(if(this==HOST)"remark" else "name")
    val named get()=this!=SNIPPET
    val squad get()=this==INTERNAL || this==EXTERNAL
}

suspend fun Gateway.catalog(area:Area):List<JsonObject> {
    val data=get(area.path)
    return (area.listKey?.let {data.obj().getValueOrFault(it)} ?: data).arr().map {
        it.obj().apply { area.key(this); area.caption(this) }
    }
}
suspend fun Gateway.record(area:Area,key:String):JsonObject {
    if(area==Area.SNIPPET) return catalog(area).singleOrNull { area.key(it)==key } ?: throw Problem(Fault.MISSING)
    if(!uuidPattern.matches(key))throw Problem(Fault.FORMAT)
    val row=get("${area.path}/$key").obj()
    if(area.key(row)!=key)throw Problem(Fault.FORMAT)
    return row
}

val groupName=Field("name",Label("Название","Name"),required=true,min=2,max=30,
    pattern=Regex("[A-Za-z0-9_ -]+"),hint=Label("2–30 символов. Латиница, цифры, пробел, дефис или _",
        "2–30 characters. Latin letters, digits, spaces, hyphens or _"))
val squadRisk=Label("Изменение сквада может повлиять на доступ пользователей и выдачу подписок.",
    "Squad changes may affect user access and subscriptions.")
val configRisk=Label("Изменения могут затронуть подключённые ноды. Перед сохранением проверьте конфигурацию.",
    "Changes may affect connected nodes. Check the configuration before saving.")
val configLabel=Label("Конфигурация Xray","Xray configuration")
val snippetLabel=Label("Сниппет","Snippet")
private val snippetName=groupName.copy(max=255,pattern=Regex("[A-Za-z0-9_ -]+(/[A-Za-z0-9_ -]+)*"),
    hint=Label("Путь из латиницы, цифр, пробелов, _ и -, разделитель /","Use Latin letters, digits, spaces, _ and - with / between groups"))
private val snippetContent=Field("snippet",Label("Массив JSON","JSON array"),Input.JSON,true)
val templateTypes=listOf("XRAY_JSON","MIHOMO","STASH","SINGBOX","CLASH")

private fun startConfig():JsonObject {
    val tag="Shadowsocks_"+kotlin.random.Random.nextInt(1,1000000)
    return parseBoundedJson("""
        {
          "log":{"loglevel":"info"},
          "inbounds":[{"protocol":"shadowsocks","port":1234,"tag":"$tag",
            "settings":{"method":"chacha20-ietf-poly1305","clients":[],"network":"tcp,udp"},
            "sniffing":{"enabled":true,"destOverride":["http","tls","quic"]}}],
          "routing":{"rules":[]},
          "outbounds":[{"tag":"DIRECT","protocol":"freedom"},{"tag":"BLOCK","protocol":"blackhole"}]
        }
    """).obj()
}
fun checkConfig(value:JsonElement) {
    fun fail() : Nothing = throw FieldError("config",Label("Проверьте объект JSON, массивы и уникальность тегов инбаундов.",
        "Check the JSON object, arrays and unique inbound tags."))
    if(value !is JsonObject) fail()
    val tags=mutableSetOf<String>()
    for(name in listOf("inbounds","outbounds")) {
        val rows=value[name] ?: continue
        if(rows !is JsonArray || rows.any { it !is JsonObject })fail()
        if(name=="inbounds")rows.forEach {
            val tag=it.obj().text("tag")
            if(tag.isNotBlank() && !tags.add(tag)) fail()
        }
    }
}
fun checkedSnippet(values:JsonObject):JsonObject {
    val items=values["snippet"]
    if(items !is JsonArray || items.isEmpty() || items.any { it !is JsonObject || it.isEmpty() })
        throw FieldError("snippet",Label("Нужен непустой массив непустых объектов","Provide a non-empty array of non-empty objects"))
    return values
}

fun createRecord(area:Area):ActionForm {
    val fields=when(area){
        Area.PROFILE -> listOf(groupName,Field("config",configLabel,Input.JSON,true,readOnly=true,
            hint=Label("Стартовый конфиг. Редактор доступен после создания.",
                "Initial configuration. The editor is available after creation.")))
        Area.SNIPPET -> listOf(snippetName,snippetContent)
        Area.INTERNAL,Area.EXTERNAL,Area.PAGE -> listOf(groupName)
        Area.TEMPLATE -> error("Use newTemplate with a template type")
        Area.HOST -> error("Use hostEditor with the panel’s related records")
    }
    val defaults=when(area) {
        Area.PROFILE -> buildJsonObject { put("config",startConfig()) }
        Area.SNIPPET -> buildJsonObject { put("snippet",JsonArray(emptyList())) }
        else -> JsonObject(emptyMap())
    }
    val note=when(area) {
        Area.INTERNAL -> Label("Сквад создаётся без инбаундов. Выберите их в новой карточке.",
            "The new squad starts without inbounds. Choose them in its details.")
        Area.PROFILE -> configRisk
        Area.PAGE -> subscriptionWarning
        else -> null
    }
    return ActionForm(Label("Создать","Create"),"",note,fields,defaults,creating=true) { values ->
        val body=when(area) {
            Area.INTERNAL -> values.withFields("inbounds" to JsonArray(emptyList()))
            Area.SNIPPET -> checkedSnippet(values)
            else -> values
        }
        Change("POST",area.path,body,Screen.RECORD,if(area==Area.SNIPPET)body.required("name") else null)
    }
}

fun patchRecord(area:Area,row:JsonObject,values:JsonObject,subpath:String="") =
    Change("PATCH",area.path+subpath,values.withFields("uuid" to row.getValueOrFault("uuid")))

fun editName(area:Area,row:JsonObject)=ActionForm(Label("Переименовать","Rename"),area.caption(row),
    fields=listOf(if(area==Area.TEMPLATE)templateName else groupName),original=row) {
        if(area==Area.TEMPLATE)validateTemplateName(it)
        patchRecord(area,row,it)
    }
fun editTags(area:Area,row:JsonObject)=ActionForm(multiTagField.label,area.caption(row),
    fields=listOf(multiTagField),original=row) { patchRecord(area,row,it,"/tags") }

fun editConfig(row:JsonObject):ActionForm {
    val config=row["config"] as? JsonObject ?: throw Problem(Fault.FORMAT)
    return ActionForm(configLabel,row.required("name"),configRisk,
        listOf(Field("config",Label("JSON"),Input.JSON,true,hint=Label("Проверяется структура JSON и теги. Полной проверки Xray нет.",
            "JSON structure and tags are checked. Full Xray validation is unavailable."))),
        buildJsonObject {put("config",config)},
        checkFresh={record(Area.PROFILE,row.required("uuid"))["config"]==config}) {
        checkConfig(it.getValue("config"))
        patchRecord(Area.PROFILE,row,it)
    }
}
fun editSnippet(row:JsonObject)=ActionForm(snippetLabel,row.required("name"),configRisk,
    listOf(snippetContent),row,checkFresh={record(Area.SNIPPET,row.required("name"))["snippet"]==row["snippet"]}) { values ->
    Change("PATCH","snippets",checkedSnippet(values).withFields("name" to row.getValue("name")))
}
fun syncSnippet(row:JsonObject)=ActionForm(Label("Синхронизировать","Sync"),row.required("name"),configRisk) {
    Change("POST","snippets/actions/sync",row.keep("name"))
}

suspend fun Gateway.squadInbounds(row:JsonObject):ActionForm {
    val profiles=profiles() ?: throw Problem(Fault.FORBIDDEN)
    val choices=profiles.inboundOptions()
    if(row.items("inbounds").any { old-> choices.none { it.id==old.text("uuid") } })throw Problem(Fault.FORBIDDEN)
    return ActionForm(Label("Инбаунды","Inbounds"),row.required("name"),squadRisk,
        listOf(Field("inbounds",Label("Профиль и инбаунд","Profile and inbound"),Input.MULTI,true,
            options=choices,hint=Label("Сохранение заменит весь список привязок.","Saving replaces all linked inbounds."))),
        row,checkFresh={record(Area.INTERNAL,row.required("uuid"))["inbounds"]==row["inbounds"]}) { patchRecord(Area.INTERNAL,row,it) }
}
suspend fun Gateway.squadMembers(area:Area,row:JsonObject,add:Boolean):ActionForm {
    require(area.squad)
    val id=area.key(row)
    val affected:suspend Gateway.()->Int = {
        if(add)users(UserFilter()).total else record(area,id).child("info").required("membersCount").toInt()
    }
    val count=affected()
    if(count<1)throw Problem(Fault.MISSING)
    val label=if(add)Label("Добавить всех пользователей","Add all users")
        else Label("Исключить всех участников","Remove all members")
    val risk=if(add && area==Area.EXTERNAL) Label("Это назначит всем данный внешний сквад и заменит прежние назначения.",
        "This replaces all existing external squad assignments.") else squadRisk
    val dynamicRisk=Label(risk.ru+" Область динамическая: все подходящие пользователи в момент выполнения.",
        risk.en+" Scope is dynamic: all matching users at execution time.")
    return ActionForm(label,area.caption(row),dynamicRisk,count=count,checkCount=affected) {
        val action=if(add)"add-users" else "remove-users"
        Change(if(add)"POST" else "DELETE","${area.path}/$id/bulk-actions/$action")
    }
}
internal fun canDeleteCatalogRecord(area:Area,row:JsonObject):Boolean=when(area) {
    Area.TEMPLATE -> row.required("name")!="Default"
    Area.PAGE -> area.key(row)!=defaultPageId
    else -> true
}
fun deleteRecord(area:Area,row:JsonObject):ActionForm {
    if(!canDeleteCatalogRecord(area,row))throw Problem(Fault.UNSUPPORTED)
    val members=row.child("info").number("membersCount")
    val nodes=(row["nodes"] as? JsonArray).orEmpty().size
    val context=buildString {
        append(area.caption(row))
        if(members>0)append(" · 👤 ").append(members)
        if(nodes>0)append(" · Nodes ").append(nodes)
    }
    val freshCheck:(suspend Gateway.()->Boolean)?=if(area in setOf(Area.TEMPLATE,Area.PAGE)) {{
        val latest=record(area,area.key(row))
        canDeleteCatalogRecord(area,latest) && latest==row
    }} else null
    return ActionForm(Label("Удалить","Delete"),context,deleteWarning,checkFresh=freshCheck) {
        if(area==Area.SNIPPET)Change("DELETE",area.path,row.keep("name"),Screen.CATALOG)
        else Change("DELETE","${area.path}/${area.key(row)}",after=Screen.CATALOG)
    }
}
