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

internal enum class KeyTool(val path:String,val label:Label) {
    NODE("keygen",Label("Ключ ноды","Node secret key")),
    X25519("system/tools/x25519/generate",Label("30 пар X25519","30 X25519 keypairs"))
}
internal fun checkedGeneratedKeys(tool:KeyTool,row:JsonObject):JsonObject {
    fun string(value:JsonElement?):String=(value as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.FORMAT)
    fun key(value:JsonElement?):String {
        val raw=string(value)
        if(!raw.matches(Regex("[A-Za-z0-9_-]{43}")))throw Problem(Fault.FORMAT)
        val decoded=runCatching{java.util.Base64.getUrlDecoder().decode(raw)}.getOrElse{throw Problem(Fault.FORMAT)}
        if(decoded.size!=32 || java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(decoded)!=raw)throw Problem(Fault.FORMAT)
        return raw
    }
    return when(tool) {
        KeyTool.NODE -> buildJsonObject {
            val value=string(row["secretKey"])
            if(value.isBlank() || value.length>32768)throw Problem(Fault.FORMAT)
            put("secretKey",value)
        }
        KeyTool.X25519 -> buildJsonObject {
            val pairs=row.getValueOrFault("keypairs").arr()
            if(pairs.size!=30)throw Problem(Fault.FORMAT)
            put("keypairs",buildJsonArray {pairs.forEach {value->
                val pair=value.obj()
                add(buildJsonObject {put("publicKey",key(pair["publicKey"]));put("privateKey",key(pair["privateKey"]))})
            }})
        }
    }
}
internal suspend fun Gateway.generateKeys(tool:KeyTool)=MetadataResult(checkedGeneratedKeys(tool,get(tool.path).obj()))
internal fun demoGeneratedKeys(tool:KeyTool)=when(tool) {
    KeyTool.NODE -> buildJsonObject {put("secretKey","DEMO-NOT-A-REAL-NODE-KEY")}
    KeyTool.X25519 -> buildJsonObject {put("keypairs",buildJsonArray {
        // Syntactically valid fixtures, deliberately not cryptographic keypairs.
        repeat(30){i->add(buildJsonObject {
            put("publicKey",java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){(i+1).toByte()}))
            put("privateKey",java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){(i+31).toByte()}))
        })}
    })}
}
@Composable internal fun KeyToolsPage(m:PanelModel) {
    var confirm by remember { mutableStateOf<KeyTool?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(screenPadding(8.dp)).testTag("key-tools"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        FocusPanel {
            SectionTitle(tr("Генерация ключей","Key generation"))
            Small(if(m.demo)tr("Демо: только тестовые значения, не настоящие ключи.","Demo: fixture values only, not real keys.") else tr("Ключи создаются панелью только после подтверждения. Не сохраняются и не копируются автоматически.","The panel generates keys only after confirmation. No automatic storage or copying."))
            KeyTool.entries.forEach {tool->
                Button(onClick={confirm=tool},enabled=!m.busy,modifier=Modifier.fillMaxWidth().testTag("key-tool-"+tool.name)) {Text(tool.label.show())}
            }
            if(m.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    confirm?.let{tool->AlertDialog(onDismissRequest={confirm=null},title={Text(tool.label.show())},text={Text(tr("Создать новые ключи?","Generate new keys?"))},
        confirmButton={TextButton(onClick={confirm=null;m.generateKeys(tool)},modifier=Modifier.testTag("key-confirm")){Text(tr("Создать","Generate"))}},
        dismissButton={TextButton(onClick={confirm=null}){Text(tr("Отмена","Cancel"))}})}
    m.metadata?.data?.let{data->Dialog(onDismissRequest=m::clearGeneratedKeys,properties=DialogProperties(usePlatformDefaultWidth=false,
        securePolicy=if(m.demo)SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp).heightIn(max=600.dp).testTag("key-result"),shape=radius,color=palette.surface) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Heading(tr("Секретные ключи","Secret keys"))
                val preview=remember(data){metadataPreview(data)}
                if(preview==null)Small(tr("Слишком большой результат для безопасного просмотра.","Result is too large for safe display."))
                else Text(preview,Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("key-json"),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick=m::clearGeneratedKeys,modifier=Modifier.fillMaxWidth().testTag("key-close")){Text(tr("Закрыть и очистить","Close and clear"))}
            }
        }
    }}
}
