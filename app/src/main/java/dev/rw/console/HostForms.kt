package dev.rw.console

import kotlinx.serialization.json.*

val hostWarning=Label("Изменения хоста влияют на конфигурации, которые получат пользователи.",
    "Changing a host can change the configuration delivered to users.")
private val hostTypes=listOf("XRAY_JSON","XRAY_BASE64","MIHOMO","STASH","SINGBOX","CLASH")
private val hostModes=listOf(Option("EXCLUDE",Label("Исключить сквады","Exclude squads")),
    Option("ALLOW_ONLY",Label("Разрешить только выбранным","Allow selected squads only")))
private val alpn=listOf("h3","h2","http/1.1","h2,http/1.1","h3,h2,http/1.1","h3,h2")

suspend fun Gateway.hostEditor(row:JsonObject?=null,selected:List<JsonObject> = emptyList(),dev:Boolean):ActionForm {
    val profiles=profiles()
    if(profiles==null && row==null && selected.isEmpty())throw Problem(Fault.FORBIDDEN)
    val nodes=related("nodes")
    val squads=related("internal-squads","internalSquads")
    val templates=try {
        get("subscription-templates").obj().items("templates").filter { it.text("templateType")=="XRAY_JSON" }.options()
    } catch(e:Problem) { if(e.fault==Fault.FORBIDDEN)null else throw e }
    val rules=try {
        get("subscription-settings").obj().child("responseRules").items("rules")
            .filter { it.text("responseType") in hostTypes }.map { it.required("name") }.distinct()
    } catch(e:Problem) { if(e.fault==Fault.FORBIDDEN)null else throw e }
    return hostForm(row,selected,profiles,nodes,squads,templates,rules,dev)
}

fun hostForm(row:JsonObject?,selected:List<JsonObject>,profiles:List<JsonObject>?,nodes:List<Option>?,
             squads:List<Option>?,templates:List<Option>?,rules:List<String>?,dev:Boolean):ActionForm {
    val bulk=selected.isNotEmpty()
    require(!bulk || row==null)
    val create=row==null && !bulk
    val inboundOptions=profiles.orEmpty().flatMap { p ->
        p.items("inbounds").map { entry ->
            val port=entry.number("port").takeIf { it in 1L..65535L }?.toString()
            val suffix=if(port.isNullOrEmpty())"" else " · $port"
            Option(entry.required("uuid"),Label(entry.required("tag")+suffix),p.required("uuid"),port)
        }
    }
    val activeRules=row?.strings("includeInSrrRules").orEmpty()
    val ruleNames=(rules.orEmpty()+activeRules).distinct()
    val ruleOptions=ruleNames.mapIndexed { i,name->Option(i.toString(),Label(name)) }
    val initial=buildJsonObject {
        put("visible",row!=null && !row.flag("isDisabled"))
        put("securityLayer","DEFAULT")
        put("mode","EXCLUDE")
        put("squads",JsonArray(emptyList()))
        if(bulk)for(key in listOf("isHidden","overrideSniFromAddress","keepSniBlank","shuffleHost","mihomoX25519"))put(key,false)
        if(row!=null) {
            row.forEach { (k,v)->put(k,v) }
            row.child("inbound").forEach { (k,v)->put(k,v) }
            row.child("internalSquads").forEach { (k,v)->put(k,v) }
            put("includeInSrrRules",jsonIds(activeRules.map { ruleNames.indexOf(it).toString() }))
        }
    }
    val fields=listOf(
        Field("remark",Label("Название хоста","Remark"),required=true,min=1,max=100),
        Field("configProfileUuid",profileSection,Input.PICK,true,
            options=profiles.orEmpty().options(),enabled=profiles!=null),
        Field("configProfileInboundUuid",Label("Инбаунд","Inbound"),Input.PICK,true,
            parent="configProfileUuid",options=inboundOptions,enabled=profiles!=null),
        Field("address",Label("Адрес","Address"),required=true,hint=Label("IP-адрес или доменное имя.","IP address or domain name.")),
        Field("port",Label("Порт","Port"),Input.NUMBER,true,min=1,max=65535),
        Field("visible",Label("Хост включён","Host enabled"),Input.SWITCH),
        multiTagField,
        Field("isHidden",Label("Скрыть хост","Hide host"),Input.SWITCH),
        Field("nodes",Label("Ноды","Nodes"),Input.MULTI,options=nodes.orEmpty(),enabled=nodes!=null,section=accessSettings),
        Field("mode",Label("Режим доступа сквадов","Squad access mode"),Input.PICK,true,options=hostModes,enabled=squads!=null),
        Field("squads",Label("Внутренние сквады","Internal squads"),Input.MULTI,options=squads.orEmpty(),enabled=squads!=null),
        Field("excludeFromSubscriptionTypes",Label("Исключить из типов подписок","Exclude from subscription types"),
            Input.MULTI,options=options(hostTypes)),
        Field("includeInSrrRules",Label("Включить в правила ответов","Include in response rules"),Input.MULTI,
            options=ruleOptions,enabled=rules!=null),
        Field("xrayJsonTemplateUuid",Label("Шаблон Xray JSON","Xray JSON template"),Input.PICK,nullable=true,
            options=templates.orEmpty(),enabled=templates!=null),
        Field("securityLayer",Label("Уровень защиты","Security layer"),Input.PICK,true,
            options=options(listOf("DEFAULT","TLS","NONE")),section=Label("Параметры соединения","Connection settings")),
        Field("sni",Label("SNI"),nullable=true),
        Field("overrideSniFromAddress",Label("SNI из адреса","Override SNI from address"),Input.SWITCH),
        Field("keepSniBlank",Label("Оставить SNI пустым","Keep SNI blank"),Input.SWITCH),
        Field("host",Label("Хост","Host"),nullable=true),
        Field("path",Label("Путь","Path"),nullable=true),
        Field("alpn",Label("ALPN"),Input.PICK,nullable=true,options=options(alpn)),
        Field("fingerprint",Label("Отпечаток","Fingerprint"),nullable=true,
            hint=Label("chrome, firefox, safari, android, ios, edge, qq, 360, random, randomized")),
        Field("pinnedPeerCertSha256",Label("SHA-256 сертификата","Pinned peer certificate SHA-256"),nullable=true),
        Field("verifyPeerCertByName",Label("Имя для проверки сертификата","Verify peer certificate by name"),nullable=true),
        Field("serverDescription",Label("Описание сервера","Server description"),nullable=true,max=30),
        Field("vlessRouteId",Label("VLESS Route ID"),Input.NUMBER,nullable=true,min=0,max=65535),
        Field("shuffleHost",Label("Перемешать хост","Shuffle host"),Input.SWITCH),
        Field("mihomoX25519",Label("Mihomo X25519"),Input.SWITCH),
        Field("mihomoIpVersion",Label("Версия IP Mihomo","Mihomo IP version"),Input.PICK,nullable=true,
            options=options(listOf("dual","ipv4","ipv6","ipv4-prefer","ipv6-prefer"))),
        Field("xhttpExtraParams",Label("XHTTP Extra"),Input.JSON,nullable=true,section=Label("Дополнительно · JSON","Advanced · JSON")),
        Field("muxParams",Label("Mux"),Input.JSON,nullable=true),
        Field("sockoptParams",Label("Sockopt"),Input.JSON,nullable=true),
        Field("finalMask",Label("FinalMask"),Input.JSON,nullable=true),
        Field("mapper",Label("Host Mapper"),Input.JSON,nullable=true,
            hint=if(dev)Label("xrayJson, mihomo, base64, singbox · copy, set, pick, unset")else
                Label("Stable · copy, set, unset. pick, when и \$self. только dev.","Stable · copy, set, unset. pick, when and \$self. are dev-only."))
    )
    val title=when {
        bulk -> Label("Изменить хосты","Edit hosts")
        create -> Label("Создать хост","Create host")
        else -> Label("Изменить хост","Edit host")
    }
    val target=row?.required("remark") ?: selected.joinToString(limit=8) { it.required("remark") }
    return ActionForm(title,target,hostWarning,fields,initial,creating=create,count=if(bulk)selected.size else 1,bulk=bulk) { patch ->
        val body=patch.exclude("configProfileUuid","configProfileInboundUuid","mode","squads","visible").toMutableMap()
        if("visible" in patch)body["isDisabled"]=JsonPrimitive(!patch.flag("visible"))
        if("configProfileUuid" in patch || "configProfileInboundUuid" in patch) {
            val profile=patch.text("configProfileUuid").ifEmpty { initial.text("configProfileUuid") }
            val inbound=patch.text("configProfileInboundUuid")
            if(inboundOptions.none { it.id==inbound && it.parent==profile })throw FieldError("configProfileInboundUuid",
                Label("Выберите инбаунд этого профиля.","Choose an inbound belonging to this profile."))
            body["inbound"]=buildJsonObject {
                put("configProfileUuid",profile)
                put("configProfileInboundUuid",inbound)
            }
        }
        if("mode" in patch || "squads" in patch) {
            if(bulk && !patch.keys.containsAll(listOf("mode","squads")))throw FieldError("mode",
                Label("Отметьте режим и список сквадов вместе.","Select both squad mode and squads."))
            val policy=JsonObject((initial+patch).filterKeys { it=="mode" || it=="squads" })
            if(policy.text("mode")=="ALLOW_ONLY" && policy.strings("squads").isEmpty())throw FieldError("squads",
                Label("Выберите хотя бы один сквад.","Choose at least one squad."))
            body["internalSquads"]=policy
        }
        if("mapper" in patch) {
            val mapper=patch.getValue("mapper").takeUnless { it==JsonNull } ?: JsonObject(emptyMap())
            checkMapper(mapper,dev)
            body["mapper"]=mapper
        }
        if("includeInSrrRules" in patch)body["includeInSrrRules"]=jsonIds(patch.strings("includeInSrrRules").map {ruleNames[it.toInt()]})
        when {
            bulk -> Change("PATCH","hosts/bulk/update",JsonObject(body).withFields("uuids" to jsonIds(selected.map {it.required("uuid")})))
            row!=null -> Change("PATCH","hosts",JsonObject(body).withFields("uuid" to row.getValue("uuid")))
            else -> Change("POST","hosts",JsonObject(body),Screen.RECORD)
        }
    }
}

fun cloneRecord(area:Area,row:JsonObject)=ActionForm(Label("Создать копию","Clone"),area.caption(row),
    if(area==Area.HOST)hostWarning else subscriptionWarning) {
    Change("POST",area.path+"/actions/clone",buildJsonObject { put("cloneFromUuid",area.key(row)) },Screen.RECORD)
}
enum class HostAction(val label:Label) {
    ENABLE(Label("Включить","Enable")), DISABLE(Label("Отключить","Disable")), DELETE(Label("Удалить","Delete"))
}
fun hostAction(items:List<JsonObject>,action:HostAction):ActionForm {
    val ids=items.map { it.required("uuid") }
    return ActionForm(action.label,items.joinToString(limit=8) { it.required("remark") },
        if(action==HostAction.DELETE)deleteWarning else hostWarning,count=items.size) {
        Change("POST","hosts/bulk/"+action.name.lowercase(),buildJsonObject { put("uuids",jsonIds(ids)) })
    }
}
