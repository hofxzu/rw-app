package dev.rw.console

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal enum class PageFileMode { IMPORT, EXPORT }
internal val PageFileAction=staticCompositionLocalOf<((PageFileMode)->Unit)?> {null}
internal const val PAGE_DOCUMENT_LIMIT=1024*1024
internal fun readPageDocument(stream:InputStream):JsonObject {
    val out=ByteArrayOutputStream(); val bytes=ByteArray(8192)
    while(true) {
        val n=stream.read(bytes);if(n<0)break
        if(n==0)continue
        if(out.size()+n>PAGE_DOCUMENT_LIMIT)throw Problem(Fault.FORMAT)
        out.write(bytes,0,n)
    }
    val text=out.toByteArray().decodeToString(throwOnInvalidSequence=true)
    val config=DocumentText.json(text) as? JsonObject ?: throw Problem(Fault.FORMAT)
    validatePageDocument(config)
    return config
}

@Composable internal fun PageTransferOptions(m:PanelModel,row:JsonObject) {
    val action=PageFileAction.current
    val context=LocalContext.current
    var copying by remember {mutableStateOf(false)}
    Panel {
        Heading(tr("Импорт и экспорт","Import and export"))
        Small(tr("JSON-конфиг страницы. Не содержит токен входа в приложение.","Page JSON configuration. Does not include your app login token."))
        OutlinedButton(onClick={m.edit {pageImportForm(row)}},shape=radius,enabled=!m.busy,
            modifier=Modifier.fillMaxWidth().testTag("page-import-text")) {Text(tr("Вставить JSON","Paste JSON"))}
        OutlinedButton(onClick={copying=true},shape=radius,modifier=Modifier.fillMaxWidth().testTag("page-export-copy")) {Text(tr("Копировать JSON","Copy JSON"))}
        if(action!=null) {
            // A saved/verified profile can resume within the grace period. A demo never exposes live data.
            if(m.demo || m.stored) {
                OutlinedButton(onClick={action(PageFileMode.IMPORT)},shape=radius,enabled=!m.busy,
                    modifier=Modifier.fillMaxWidth().testTag("page-import-file")){Text(tr("Импорт из файла","Import file"))}
                OutlinedButton(onClick={action(PageFileMode.EXPORT)},shape=radius,enabled=!m.busy,
                    modifier=Modifier.fillMaxWidth().testTag("page-export-file")){Text(tr("Сохранить JSON-файл","Save JSON file"))}
            } else Small(tr("Для системного выбора файла нужен сохранённый защищённый профиль. Вставить или скопировать JSON можно без сохранения токена.",
                "The system file picker needs a saved protected profile. Paste or copy JSON without saving a token."))
        }
        if(copying)AlertDialog(onDismissRequest={copying=false},title={Text(tr("Копировать конфиг страницы?","Copy page configuration?"))},
            text={Text(tr("JSON может содержать настроенные ссылки и другие данные страницы. В буфер попадёт полный конфиг.","JSON may include configured links and other page data. The entire configuration is copied."))},
            confirmButton={TextButton(onClick={
                copying=false
                val clip=ClipData.newPlainText("RW App page JSON",jsonPretty.encodeToString(JsonElement.serializer(),row.child("config")))
                if(Build.VERSION.SDK_INT>=33)clip.description.extras=PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                m.notice=Label("JSON скопирован","JSON copied")
            }) {Text(tr("Копировать","Copy"))}},dismissButton={TextButton(onClick={copying=false}){Text(tr("Отмена","Cancel"))}})
    }
}
