package dev.rw.console

import kotlinx.serialization.json.*

internal val ruleTypes=templateTypes + listOf("XRAY_BASE64","BROWSER","BLOCK","STATUS_CODE_404","STATUS_CODE_451","SOCKET_DROP")
private val stringOps=setOf("EQUALS","NOT_EQUALS","CONTAINS","NOT_CONTAINS","STARTS_WITH","NOT_STARTS_WITH","ENDS_WITH","NOT_ENDS_WITH","REGEX","NOT_REGEX")
private val versionOps=setOf("VERSION_EQ","VERSION_GT","VERSION_GTE","VERSION_LT","VERSION_LTE")
private val presenceOps=setOf("EXISTS","NOT_EXISTS")
private val groupOps=setOf("AND","OR")
private val ruleHeader=Regex("[!#$%&'*+\\-.0-9A-Z^_`a-z|~]+")

private val ruleVersion=Regex("[0-9]+(?:\\.[0-9]+){0,3}")

private fun ruleInvalid(path:String):Nothing=throw FieldError("rules",Label("Недопустимое поле: $path","Invalid field: $path"))
private fun ruleDevOnly(path:String):Nothing=throw FieldError("rules",Label("Доступно только в dev: $path","Dev-only field: $path"))
private fun objectAt(v:JsonElement?,path:String)=v as? JsonObject ?: ruleInvalid(path)
private fun arrayAt(v:JsonElement?,path:String)=v as? JsonArray ?: ruleInvalid(path)
private fun stringAt(v:JsonElement?,path:String,min:Int=0,max:Int=Int.MAX_VALUE):String {
    val p=v as? JsonPrimitive ?: ruleInvalid(path)
    if(!p.isString || p.content.length !in min..max)ruleInvalid(path)
    return p.content
}
private fun boolAt(v:JsonElement?,path:String) {
    val p=v as? JsonPrimitive ?: ruleInvalid(path)
    if(p.isString || p.booleanOrNull==null)ruleInvalid(path)
}
private fun keysAt(o:JsonObject,path:String,vararg allowed:String) {
    if(o.keys.any { it !in allowed })ruleInvalid(path)
}
private fun stringsAt(v:JsonElement?,path:String,min:Int=0,max:Int=Int.MAX_VALUE,minText:Int=0,maxText:Int=Int.MAX_VALUE):List<String> {
    val a=arrayAt(v,path)
    if(a.size !in min..max)ruleInvalid(path)
    return a.mapIndexed { i,item->stringAt(item,"$path[$i]",minText,maxText) }
}
private fun conditionNode(o:JsonObject,path:String,depth:Int,dev:Boolean) {
    val op=stringAt(o["operator"],"$path.operator")
    if(op in groupOps) {
        if(!dev)ruleDevOnly("$path.operator")
        keysAt(o,path,"operator","conditions")
        if(depth>=3)ruleInvalid("$path.conditions")
        val children=arrayAt(o["conditions"],"$path.conditions")
        if(children.isEmpty())ruleInvalid("$path.conditions")
        children.forEachIndexed { i,v->conditionNode(objectAt(v,"$path.conditions[$i]"),"$path.conditions[$i]",depth+1,dev) }
        return
    }
    if(!ruleHeader.matches(stringAt(o["headerName"],"$path.headerName")))ruleInvalid("$path.headerName")
    when(op) {
        in stringOps -> {
            keysAt(o,path,"operator","headerName","value","caseSensitive")
            val value=o["value"]
            if(value is JsonArray) {
                if(!dev)ruleDevOnly("$path.value")
                stringsAt(value,"$path.value",1,100,1,255)
            } else stringAt(value,"$path.value",1,255)
            if(!dev || "caseSensitive" in o)boolAt(o["caseSensitive"],"$path.caseSensitive")
        }
        in versionOps -> {
            if(!dev)ruleDevOnly("$path.operator")
            keysAt(o,path,"operator","headerName","value","versionPattern")
            if(!ruleVersion.matches(stringAt(o["value"],"$path.value")))ruleInvalid("$path.value")
            o["versionPattern"]?.let {stringAt(it,"$path.versionPattern",1,255)}
        }
        in presenceOps -> {
            if(!dev)ruleDevOnly("$path.operator")
            keysAt(o,path,"operator","headerName")
        }
        else -> ruleInvalid("$path.operator")
    }
}
private fun ruleModifications(o:JsonObject,path:String,dev:Boolean) {
    keysAt(o,path,"headers","applyHeadersToEnd","subscriptionTemplate","subscriptionTemplateByExternalSquad",
        "ignoreHostXrayJsonTemplate","ignoreServeJsonAtBaseSubscription","additionalExtendedClientsRegex",
        "disableHwidCheck","encryption","excludeHostsByTags","respondWithRemarks")
    for(k in listOf("applyHeadersToEnd","ignoreHostXrayJsonTemplate","ignoreServeJsonAtBaseSubscription","disableHwidCheck"))
        o[k]?.let {boolAt(it,"$path.$k")}
    o["headers"]?.let { v->arrayAt(v,"$path.headers").forEachIndexed { i,entry->
        val p="$path.headers[$i]";val e=objectAt(entry,p)
        keysAt(e,p,"key","value")
        if(!ruleHeader.matches(stringAt(e["key"],"$p.key")))ruleInvalid("$p.key")
        stringAt(e["value"],"$p.value",1)
    } }
    o["subscriptionTemplate"]?.let {stringAt(it,"$path.subscriptionTemplate",1)}
    o["subscriptionTemplateByExternalSquad"]?.let {
        if(!dev)ruleDevOnly("$path.subscriptionTemplateByExternalSquad")
        val a=arrayAt(it,"$path.subscriptionTemplateByExternalSquad")
        if(a.isEmpty())ruleInvalid("$path.subscriptionTemplateByExternalSquad")
        a.forEachIndexed { i,entry->
            val p="$path.subscriptionTemplateByExternalSquad[$i]";val e=objectAt(entry,p)
            keysAt(e,p,"externalSquads","template")
            if(stringsAt(e["externalSquads"],"$p.externalSquads",min=1).any {!uuidPattern.matches(it)})ruleInvalid("$p.externalSquads")
            stringAt(e["template"],"$p.template",1)
        }
    }
    o["additionalExtendedClientsRegex"]?.let {stringsAt(it,"$path.additionalExtendedClientsRegex",minText=1)}
    o["encryption"]?.let {
        val p="$path.encryption";val e=objectAt(it,p);keysAt(e,p,"method","key")
        if(stringAt(e["method"],"$p.method") !in setOf("age1","age1pq1"))ruleInvalid("$p.method")
        stringAt(e["key"],"$p.key")
    }
    o["excludeHostsByTags"]?.let {
        if(stringsAt(it,"$path.excludeHostsByTags",min=1,minText=1,maxText=36).any {!Regex("[A-Z0-9_:]+").matches(it)})ruleInvalid("$path.excludeHostsByTags")
    }
    o["respondWithRemarks"]?.let {stringsAt(it,"$path.respondWithRemarks")}
}

/** Validate the selected stable or dev wire structure without executing regexes. The server validates ECMAScript regex semantics. */
internal fun validateRuleConfig(config:JsonObject,dev:Boolean) {
    keysAt(config,"responseRules","version","settings","rules")
    if(stringAt(config["version"],"version")!="1")ruleInvalid("version")
    config["settings"]?.let {
        val settings=objectAt(it,"settings");keysAt(settings,"settings","disableSubscriptionAccessByPath")
        settings["disableSubscriptionAccessByPath"]?.let {v->boolAt(v,"settings.disableSubscriptionAccessByPath")}
    }
    arrayAt(config["rules"],"rules").forEachIndexed { i,value ->
        val p="rules[$i]";val rule=objectAt(value,p)
        keysAt(rule,p,"name","description","enabled","operator","conditions","responseType","responseModifications")
        stringAt(rule["name"],"$p.name",1,50)
        rule["description"]?.let {stringAt(it,"$p.description",1,250)}
        boolAt(rule["enabled"],"$p.enabled")
        if(stringAt(rule["operator"],"$p.operator") !in groupOps)ruleInvalid("$p.operator")
        if(stringAt(rule["responseType"],"$p.responseType") !in ruleTypes)ruleInvalid("$p.responseType")
        arrayAt(rule["conditions"],"$p.conditions").forEachIndexed { ci,node->
            conditionNode(objectAt(node,"$p.conditions[$ci]"),"$p.conditions[$ci]",0,dev)
        }
        rule["responseModifications"]?.let {ruleModifications(objectAt(it,"$p.responseModifications"),"$p.responseModifications",dev)}
    }
}
