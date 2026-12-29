package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal const val srrTestPath="system/testers/srr-matcher"
private fun JsonObject.strictBool(key:String):Boolean=(get(key) as? JsonPrimitive)?.takeUnless{it.isString}?.booleanOrNull ?: throw Problem(Fault.FORMAT)
internal fun checkedSrrResult(row:JsonObject):JsonObject {
    val matched=row.strictBool("matched")
    // The pinned service omits rule/type on no match and echoes request headers including Authorization.
    // Never retain or display any header values or the full matched rule.
    return buildJsonObject {
        put("matched",matched)
        if(matched) {
            val type=(row["responseType"] as? JsonPrimitive)?.takeIf{it.isString}?.content
            if(type !in ruleTypes)throw Problem(Fault.FORMAT)
            put("responseType",type!!)
            (row["matchedRule"] as? JsonObject)?.let{rule->
                val name=(rule["name"] as? JsonPrimitive)?.takeIf{it.isString}?.content
                if(name.isNullOrBlank() || name.length>50)throw Problem(Fault.FORMAT)
                put("matchedRule",name)
            }
        }
    }
}
internal suspend fun Gateway.testSrr(config:JsonObject,dev:Boolean):MetadataResult {
    try{validateRuleConfig(config,dev)}catch(_:FieldError){throw Problem(Fault.VALIDATION)}
    return MetadataResult(checkedSrrResult(exchange("POST",srrTestPath,body=buildJsonObject{put("responseRules",config)}).obj()))
}
internal enum class GeoSource(val label:Label) {
    DEFAULT(Label("По умолчанию","Default")),IP(Label("IP","IP")),INTERFACE(Label("Интерфейс","Interface"))
}
private const val geoBase="connections/geocheck"
internal fun geoScope(method:String,path:String):String? {
    if(!path.startsWith("$geoBase/"))return null
    val id=path.removePrefix("$geoBase/")
    return when {
        method=="POST" && uuidPattern.matches(id)->"connections:geocheck"
        method=="GET" && jobIdPattern.matches(id)->"connections:geocheck-result"
        else->null
    }
}
internal fun geocheckSupport(row:JsonObject):Boolean? {
    val version=(row.child("versions")["node"] as? JsonPrimitive)?.takeIf{it.isString}?.content ?: return null
    val m=Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)(?:[-+].*)?$").matchEntire(version) ?: return null
    val major=m.groupValues[1].toIntOrNull() ?: return null
    val minor=m.groupValues[2].toIntOrNull() ?: return null
    return major>3 || major==3 && minor>=3
}
internal fun supportsGeocheck(row:JsonObject)=geocheckSupport(row)==true
internal fun geoBody(source:GeoSource,value:String):JsonObject=buildJsonObject {
    val v=value.trim()
    when(source) {
        GeoSource.DEFAULT -> Unit
        GeoSource.IP -> {
            val ipv4=v.split('.')
            val valid=if(':' in v) v.length<=45 && v.all{it in "0123456789abcdefABCDEF:."} && runCatching{okhttp3.HttpUrl.Builder().host(v)}.isSuccess
                else ipv4.size==4 && ipv4.all{it.length in 1..3 && it.all{c->c in '0'..'9'} && it.toIntOrNull() in 0..255}
            if(!valid)throw Problem(Fault.VALIDATION)
            put("ip",v)
        }
        GeoSource.INTERFACE -> {if(!v.matches(Regex("[A-Za-z0-9_.:@-]{1,64}")))throw Problem(Fault.VALIDATION);put("interface",v)}
    }
}
internal fun checkedGeoResult(row:JsonObject,id:String):JsonObject? {
    if(row.strictBool("isFailed"))throw Problem(Fault.GEO_FAILED)
    if(!row.strictBool("isCompleted"))return null
    val result=row["result"] as? JsonObject ?: throw Problem(Fault.GEO_FAILED)
    if(!uuidPattern.matches(id) || result.required("nodeUuid")!=id)throw Problem(Fault.FORMAT)
    if(!result.strictBool("success")) {
        // Backend can forward Axios/node error text (including origins, tokens and arbitrary body data).
        // Recognize only the pinned processor's constant; never echo or persist raw failure text.
        val message=(result["message"] as? JsonPrimitive)?.takeIf{it.isString}?.content
        throw Problem(if(message=="Node not found.")Fault.MISSING else Fault.GEO_FAILED)
    }
    val raw=result["rawReport"]
    if(raw!=null && raw!=JsonNull && raw !is JsonObject)throw Problem(Fault.FORMAT)
    // Omit the untrusted SVG entirely; do not render or export external markup.
    return buildJsonObject {put("success",true);put("nodeUuid",id);put("rawReport",raw ?: JsonNull)}
}
internal suspend fun Gateway.startGeocheckJob(id:String,body:JsonObject):String {
    if(!uuidPattern.matches(id))throw Problem(Fault.FORMAT)
    if(body.size>1 || body.keys.any{it !in setOf("ip","interface")})throw Problem(Fault.VALIDATION)
    val checked=when {
        body.containsKey("ip")->geoBody(GeoSource.IP,(body["ip"] as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.VALIDATION))
        body.containsKey("interface")->geoBody(GeoSource.INTERFACE,(body["interface"] as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.VALIDATION))
        else->geoBody(GeoSource.DEFAULT,"")
    }
    val response=exchange("POST","$geoBase/$id",body=checked)
    val job=(response as? JsonObject)?.text("jobId") ?: throw Problem(Fault.UNKNOWN_WRITE)
    if(!jobIdPattern.matches(job))throw Problem(Fault.UNKNOWN_WRITE)
    return job
}
internal suspend fun Gateway.readGeocheckJob(id:String,job:String):MetadataResult {
    if(!uuidPattern.matches(id) || !jobIdPattern.matches(job))throw Problem(Fault.FORMAT)
    val result=withTimeoutOrNull(65_000L) {
        repeat(33) {
            val row=try{get("$geoBase/$job").obj()}catch(e:Problem){if(e.fault==Fault.MISSING)throw Problem(Fault.JOB_MISSING);throw e}
            checkedGeoResult(row,id)?.let{return@withTimeoutOrNull it}
            delay(2_000L)
        }
        throw Problem(Fault.TIMEOUT)
    } ?: throw Problem(Fault.TIMEOUT)
    return MetadataResult(result)
}
internal suspend fun Gateway.geocheck(id:String,body:JsonObject):MetadataResult =
    readGeocheckJob(id,startGeocheckJob(id,body))

internal fun demoGeocheck(method:String,path:String,body:JsonElement?,nodes:List<JsonObject>):JsonObject {
    val key=path.substringAfterLast('/')
    if(method=="POST") {
        if(nodes.none{it.text("uuid")==key})throw Problem(Fault.MISSING)
        val req=body?.obj() ?: throw Problem(Fault.FORMAT)
        if(req.keys.any{it !in setOf("ip","interface")} || req.size>1)throw Problem(Fault.FORMAT)
        return buildJsonObject{put("jobId","demo-$key")}
    }
    val id=key.removePrefix("demo-")
    if(nodes.none{it.text("uuid")==id})throw Problem(Fault.MISSING)
    return buildJsonObject{put("isCompleted",true);put("isFailed",false);put("result",buildJsonObject{
        put("success",true);put("nodeUuid",id);put("image",JsonNull);put("message",JsonNull);put("rawReport",buildJsonObject{put("fixture",true);put("country","ZZ")})
    })}
}
@Composable internal fun GeocheckPage(m:PanelModel,node:JsonObject) {
    var source by remember{mutableStateOf(GeoSource.DEFAULT)}
    var input by remember{mutableStateOf("")}
    val valid=runCatching{geoBody(source,input)}.isSuccess
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(screenPadding(8.dp)).testTag("geo-page"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        FocusPanel {
            SectionTitle(node.text("name"))
            Small(if(m.demo)tr("Демо: синтетический отчёт, без сети.","Demo: synthetic report, offline.")else tr("Проверка запускается на ноде. Результат до минуты; карта SVG не отображается, доступен JSON-отчёт.","Runs on the node. Up to one minute; SVG map is not rendered, JSON report is available."))
            GeoSource.entries.forEach{item->Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                RadioButton(selected=source==item,onClick={source=item;input=""},enabled=!m.busy,modifier=Modifier.testTag("geo-source-"+item.name))
                Text(item.label.show())
            }}
            if(source!=GeoSource.DEFAULT)OutlinedTextField(value=input,onValueChange={if(it.length<=64)input=it},label={Text(source.label.show())},enabled=!m.busy,singleLine=true,modifier=Modifier.fillMaxWidth().testTag("geo-input"))
            Button(onClick={m.startGeocheck(source,input)},enabled=!m.busy && valid,modifier=Modifier.fillMaxWidth().testTag("geo-start")){Text(tr("Запустить проверку","Start geocheck"))}
            if(m.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    m.metadata?.data?.let{DiagnosticResultDialog(m,it,Label("Результат геопроверки","Geocheck result"))}
}
@Composable internal fun DiagnosticResultDialog(m:PanelModel,data:JsonObject,title:Label) {
    Dialog(onDismissRequest=m::clearDiagnostic,properties=DialogProperties(usePlatformDefaultWidth=false,
        securePolicy=if(m.demo)SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp).heightIn(max=600.dp).testTag("diagnostic-result"),shape=radius,color=palette.surface) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Heading(title.show())
                val preview=remember(data){metadataPreview(data)}
                if(preview==null)Small(tr("Слишком большой отчёт для безопасного просмотра.","Report is too large for safe display."))
                else Text(preview,Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("diagnostic-json"),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick=m::clearDiagnostic,modifier=Modifier.fillMaxWidth().testTag("diagnostic-close")){Text(tr("Закрыть","Close"))}
            }
        }
    }
}
