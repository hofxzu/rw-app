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
import kotlinx.serialization.json.*

internal data class MetadataResult(val data:JsonObject?)
private const val metadataLimit=65536
internal fun isMetadataReadPath(path:String):Boolean {
    val parts=path.split('/')
    if(parts.size!=5 || parts[0]!="" || parts[1]!="api" || parts[2]!="metadata")return false
    val screen=when(parts[3]) {
        "user"->Screen.USER_METADATA
        "node"->Screen.NODE_METADATA
        else->return false
    }
    return runCatching { "/api/"+metadataPath(screen,parts[4])==path }.getOrDefault(false)
}
internal fun isMetadataAbsent(raw:String)=runCatching {
    val code=parseBoundedJson(raw).obj()["errorCode"] as? JsonPrimitive
    code?.isString==true && code.content=="A226"
}.getOrDefault(false)
internal fun metadataPath(screen:Screen,id:String):String=when(screen) {
    Screen.USER_METADATA -> {
        if(!id.all{it in '0'..'9'} || id.toLongOrNull()?.let{it in 1..9007199254740991L}!=true)throw Problem(Fault.FORMAT)
        "metadata/user/$id"
    }
    Screen.NODE_METADATA -> {
        if(!uuidPattern.matches(id))throw Problem(Fault.FORMAT)
        "metadata/node/$id"
    }
    else->throw Problem(Fault.FORMAT)
}
internal suspend fun Gateway.readMetadata(screen:Screen,id:String):MetadataResult {
    val path=metadataPath(screen,id)
    return try { MetadataResult(get(path).obj().getValueOrFault("metadata").obj()) }
    catch(e:Problem) {if(e.fault==Fault.METADATA_MISSING)MetadataResult(null) else throw e}
}
internal fun demoMetadata(path:String,nodes:List<JsonObject>,users:List<JsonObject>):JsonObject {
    val parts=path.split('/')
    if(parts.size!=3)throw Problem(Fault.FORMAT)
    val source=when(parts[1]) {
        "user"->users.singleOrNull{it.text("id")==parts[2]}
        "node"->nodes.singleOrNull{it.text("uuid")==parts[2]}
        else->throw Problem(Fault.FORMAT)
    } ?: throw Problem(Fault.MISSING)
    val first=if(parts[1]=="user")users.firstOrNull() else nodes.firstOrNull()
    if(source!=first)throw Problem(Fault.METADATA_MISSING)
    return buildJsonObject {put("metadata",buildJsonObject {
        put("fixture",true)
        put("labels",buildJsonArray {add("demo");add("read-only")})
        put("settings",buildJsonObject {put("value",1)})
    })}
}
internal fun metadataPreview(data:JsonObject):String? {
    if(data.toString().length>metadataLimit)return null
    return jsonPretty.encodeToString(JsonElement.serializer(),data).takeIf{it.length<=metadataLimit}
}
@Composable internal fun MetadataPage(m:PanelModel,result:MetadataResult,title:Label=Label("Метаданные","Metadata")) {
    // All values are confined to a secure dialog; do not copy/export or retain UI state.
    var show by remember(result){mutableStateOf(false)}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(screenPadding(8.dp)).testTag("metadata-page"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        SettingsPanel {
            SectionTitle(title.show())
            Small(tr("Только просмотр. JSON может содержать конфиденциальные данные.","Read only. JSON may contain confidential data."))
            if(result.data==null)Small(tr("Метаданные отсутствуют.","No metadata exists."))
            else Button(onClick={show=true},modifier=Modifier.fillMaxWidth().testTag("metadata-show")) {
                Text(tr("Показать JSON","Show JSON"))
            }
        }
    }
    if(show && result.data!=null)Dialog(onDismissRequest={show=false},properties=DialogProperties(
        usePlatformDefaultWidth=false,securePolicy=if(m.demo)SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp).heightIn(max=600.dp).testTag("metadata-dialog"),shape=radius,color=palette.surface) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Heading(title.show()+" · JSON")
                val preview=remember(result){metadataPreview(result.data)}
                if(preview==null)Small(tr("JSON слишком большой для безопасного просмотра.","JSON is too large for safe display."))
                else Text(preview,Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("metadata-json"),
                    fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick={show=false},modifier=Modifier.fillMaxWidth().testTag("metadata-close")) {
                    Text(tr("Закрыть","Close"))
                }
            }
        }
    }
}
