package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*

private const val globalPath="subscription-settings"

private val globalHeader=Regex("[a-zA-Z0-9_-]+")
private val globalTitle=Label("Настройки подписки","Subscription settings")
private val globalWarning=Label("Изменения применяются глобально ко всем подпискам панели. Проверьте последствия.",
    "Changes apply globally to all panel subscriptions. Review the impact.")
private val rulesWarning=Label("Глобальные правила проверяются по порядку. Если ничего не совпадёт, запрос блокируется. Проверьте условия и порядок.",
    "Global rules are evaluated in order. If nothing matches, the request is blocked. Review conditions and order.")

internal enum class GlobalSection(val label:Label) {
    OPTIONS(Label("Общие параметры","General options")),
    REMARKS(Label("Сообщения подписки","Subscription remarks")),
    HEADERS(Label("Заголовки ответа","Response headers")),
    HWID(Label("Настройки HWID","HWID settings"))
}
internal fun checkedGlobalHeaders(raw:String):JsonObject {
    val result=linkedMapOf<String,JsonElement>()
    val rows=runCatching {DocumentText.json(raw).arr()}.getOrElse {
        throw FieldError("customResponseHeaders",Label("Некорректный список заголовков","Invalid headers list"))
    }
    rows.forEachIndexed { index,item ->
        val row=item.obj();val name=row.text("key").trim();val value=row.text("value").trim()
        if(name.isEmpty() && value.isEmpty())return@forEachIndexed
        if(!globalHeader.matches(name))throw FieldError("customResponseHeaders",Label("Неверное имя в строке ${index+1}","Invalid name in row ${index+1}"))
        if(!value.startsWith("rwEncodeBase64:") && value.any { it.code !in 32..126 })
            throw FieldError("customResponseHeaders",Label("Unicode и несколько строк требуют rwEncodeBase64:","Unicode and multiline values require rwEncodeBase64:"))
        val normalized=name.lowercase(java.util.Locale.ROOT)
        if(normalized in result)throw FieldError("customResponseHeaders",Label("Повторяющийся заголовок: $name","Duplicate header: $name"))
        result[normalized]=JsonPrimitive(value)
    }
    return JsonObject(result)
}
internal fun JsonObject.checkedGlobalSettings():JsonObject {
    if(!uuidPattern.matches(required("uuid")))throw Problem(Fault.FORMAT)
    for(k in subOverrides.map {it.name}) {
        val p=get(k) as? JsonPrimitive ?: throw Problem(Fault.FORMAT)
        if(p.isString || p.booleanOrNull==null)throw Problem(Fault.FORMAT)
    }
    val remarks=getValueOrFault("customRemarks").obj()
    for(f in remarkFields) {
        val rows=remarks.getValueOrFault(f.name).arr()
        if(rows.isEmpty() || rows.any {it !is JsonPrimitive || !it.isString})throw Problem(Fault.FORMAT)
    }
    for(k in listOf("customResponseHeaders","responseRules","hwidSettings")) {
        val v=getValueOrFault(k)
        if(v!=JsonNull && v !is JsonObject)throw Problem(Fault.FORMAT)
    }
    return this
}
private val defaultHwid=buildJsonObject {
    put("enabled",false);put("fallbackDeviceLimit",999);put("maxDevicesAnnounce",JsonNull)
}
private fun JsonObject.settingsObject(k:String)=get(k) as? JsonObject ?: JsonObject(emptyMap())
private fun JsonObject.globalRules()=(get("responseRules") as? JsonObject) ?: buildJsonObject {
    put("version","1");put("rules",JsonArray(emptyList()))
}
private fun freshGlobal(row:JsonObject):suspend Gateway.()->Boolean = { get(globalPath).obj()==row }
private fun globalPatch(row:JsonObject,patch:JsonObject):Change =
    Change("PATCH",globalPath,patch.withFields("uuid" to JsonPrimitive(row.required("uuid"))))

internal fun globalForm(row:JsonObject,section:GlobalSection):ActionForm {
    row.checkedGlobalSettings()
    val fields:List<Field>
    val original:JsonObject
    when(section) {
        GlobalSection.OPTIONS -> {
            fields=subOverrides;original=row.keep(*fields.map {it.name}.toTypedArray())
        }
        GlobalSection.REMARKS -> {
            // JSON arrays preserve empty strings, whitespace, and literal line breaks in legitimate configured remarks.
            fields=remarkFields.map {it.copy(type=Input.JSON,hint=Label("JSON-массив строк, минимум одна","JSON array of strings, at least one"))}
            original=row.settingsObject("customRemarks")
        }
        GlobalSection.HEADERS -> {
            fields=listOf(Field("customResponseHeaders",Label("Заголовки ответа","Response headers"),Input.HEADERS,sensitive=true))
            original=buildJsonObject {put("customResponseHeaders",row.settingsObject("customResponseHeaders"))}
        }
        GlobalSection.HWID -> {
            fields=hwidFields
            original=(row["hwidSettings"] as? JsonObject) ?: defaultHwid
        }
    }
    return ActionForm(section.label,globalTitle.ru,globalWarning,fields,original,checkFresh=freshGlobal(row)) { patch ->
        val body=when(section) {
            GlobalSection.OPTIONS,GlobalSection.HEADERS -> patch
            GlobalSection.REMARKS -> {
                for((key,v) in patch) {
                    if(v !is JsonArray || v.isEmpty() || v.any {it !is JsonPrimitive || !it.isString})
                        throw FieldError(key,Label("Нужен непустой массив строк","Expected a non-empty array of strings"))
                }
                buildJsonObject {put("customRemarks",JsonObject(original+patch))}
            }
            GlobalSection.HWID -> buildJsonObject {put("hwidSettings",JsonObject(original+patch))}
        }
        globalPatch(row,body)
    }
}
private fun changeRules(row:JsonObject,next:JsonObject,dev:Boolean):Change {
    validateRuleConfig(next,dev)
    return globalPatch(row,buildJsonObject {put("responseRules",next)})
}

internal fun globalRuleJsonForm(row:JsonObject,dev:Boolean):ActionForm {
    val config=row.globalRules()
    return ActionForm(Label("JSON правил ответа","Response rules JSON"),globalTitle.ru,rulesWarning,
        listOf(Field("responseRules",Label("Конфигурация правил","Rules configuration"),Input.JSON,true,sensitive=true)),
        buildJsonObject {put("responseRules",config)},checkFresh=freshGlobal(row)) {patch ->
        changeRules(row,patch.getValueOrFault("responseRules") as? JsonObject ?: throw FieldError("responseRules",Label("Нужен объект JSON","Expected JSON object")),dev)
    }
}
internal fun globalRuleSettingsForm(row:JsonObject,dev:Boolean):ActionForm {
    val config=row.globalRules()
    val settings=config.settingsObject("settings")
    val fields=listOf(Field("disableSubscriptionAccessByPath",Label("Отключить дополнительные пути подписки","Disable additional subscription paths"),Input.SWITCH))
    return ActionForm(Label("Параметры правил","Rule settings"),globalTitle.ru,rulesWarning,fields,
        buildJsonObject {put("disableSubscriptionAccessByPath",settings.flag("disableSubscriptionAccessByPath"))},
        checkFresh=freshGlobal(row)) {patch->
        changeRules(row,config.withFields("settings" to JsonObject(settings+patch)),dev)
    }
}
private fun defaultRule()=buildJsonObject {
    put("name","");put("enabled",false);put("operator","AND");put("responseType","XRAY_JSON")
    put("conditions",JsonArray(emptyList()))
}
internal fun globalRuleForm(row:JsonObject,index:Int?=null,dev:Boolean):ActionForm {
    val config=row.globalRules();val rules=config.getValueOrFault("rules").arr()
    val original=if(index==null)defaultRule() else rules.getOrNull(index)?.obj() ?: throw Problem(Fault.MISSING)
    val fields=listOf(
        Field("name",Label("Имя","Name"),required=true,min=1,max=50),
        Field("description",Label("Описание","Description"),Input.NOTE,nullable=true,max=250),
        Field("enabled",Label("Включено","Enabled"),Input.SWITCH,true),
        Field("operator",Label("Логика","Logic"),Input.PICK,true,options=options(listOf("AND","OR"))),
        Field("responseType",Label("Тип ответа","Response type"),Input.PICK,true,options=options(ruleTypes)),
        Field("conditions",Label("Условия","Conditions"),Input.JSON,true,sensitive=true,
            hint=if(dev)Label("JSON-массив условий; пустой массив совпадает со всем","JSON conditions array; empty matches everything")else
                Label("Stable: строковые условия, обязательный caseSensitive; без вложенных групп. Пустой массив совпадает со всем.","Stable: string conditions, required caseSensitive; no nested groups. Empty matches everything.")),
        Field("responseModifications",Label("Модификации ответа","Response modifications"),Input.JSON,nullable=true,sensitive=true,
            hint=Label("Необязательный JSON-объект. REGEX проверяет сервер.","Optional JSON object. The server validates REGEX."))
    )
    return ActionForm(if(index==null)Label("Добавить правило","Add rule")else Label("Редактировать правило","Edit rule"),
        original.text("name"),rulesWarning,fields,original,creating=index==null,checkFresh=freshGlobal(row)) {patch ->
        val values=(original+patch).toMutableMap()
        for(key in listOf("description","responseModifications"))if(values[key]==JsonNull)values.remove(key)
        val next=rules.toMutableList()
        if(index==null)next.add(JsonObject(values))else next[index]=JsonObject(values)
        changeRules(row,config.withFields("rules" to JsonArray(next)),dev)
    }
}
internal enum class RuleOp { UP, DOWN, DELETE, TOGGLE }
internal fun globalRuleAction(row:JsonObject,index:Int,action:RuleOp,dev:Boolean):ActionForm {
    val config=row.globalRules();val rules=config.getValueOrFault("rules").arr()
    val rule=rules.getOrNull(index)?.obj() ?: throw Problem(Fault.MISSING)
    val next=rules.toMutableList()
    val title=when(action) {
        RuleOp.UP -> {require(index>0);next.add(index-1,next.removeAt(index));Label("Переместить выше","Move up")}
        RuleOp.DOWN -> {require(index+1<rules.size);next.add(index+1,next.removeAt(index));Label("Переместить ниже","Move down")}
        RuleOp.DELETE -> {next.removeAt(index);Label("Удалить правило","Delete rule")}
        RuleOp.TOGGLE -> {next[index]=rule.withFields("enabled" to JsonPrimitive(!rule.flag("enabled")));if(rule.flag("enabled"))Label("Отключить правило","Disable rule")else Label("Включить правило","Enable rule")}
    }
    return ActionForm(title,rule.required("name"),rulesWarning,checkFresh=freshGlobal(row)) {
        changeRules(row,config.withFields("rules" to JsonArray(next)),dev)
    }
}

@Composable internal fun GlobalSubscription(m:PanelModel,row:JsonObject) {
    val config=row.globalRules()
    val dev=m.panelEdition==PanelEdition.DEV
    val validRules=runCatching { validateRuleConfig(config,dev) }.isSuccess
    val rules=if(validRules)config.getValueOrFault("rules").arr().map {it.obj()}else emptyList()
    val enabled=!m.busy && !m.writing && m.access(Change("PATCH",globalPath))!=Access.DENIED
    m.metadata?.data?.let{DiagnosticResultDialog(m,it,Label("Результат SRR","SRR result"))}
    LazyColumn(Modifier.fillMaxSize().testTag("global-subscription"),contentPadding=screenPadding(),verticalArrangement=Arrangement.spacedBy(gap)) {
        item {SettingsPanel {
            SectionTitle(tr("Общие параметры","General options"))
            subOverrides.forEach { f->Value(f.label.show(),if(row.flag(f.name))tr("Да","Yes")else tr("Нет","No"))}
            OutlinedButton(onClick={m.edit {globalForm(row,GlobalSection.OPTIONS)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-options")) {Text(tr("Изменить","Edit"))}
        }}
        item {LowerSection {
            SectionTitle(tr("Сообщения подписки","Subscription remarks"))
            val remarks=row.settingsObject("customRemarks")
            remarkFields.forEach {f->Value(f.label.show(),remarks.getValueOrFault(f.name).arr().size.toString())}
            OutlinedButton(onClick={m.edit {globalForm(row,GlobalSection.REMARKS)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-remarks")) {Text(tr("Изменить сообщения","Edit remarks"))}
        }}
        item {LowerSection {
            SectionTitle(tr("Заголовки ответа","Response headers"))
            val headers=row.settingsObject("customResponseHeaders")
            Value(tr("Заголовков","Headers"),headers.size.toString())
            headers.keys.forEach {Small(it)}
            OutlinedButton(onClick={m.edit {globalForm(row,GlobalSection.HEADERS)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-headers")) {Text(tr("Изменить заголовки","Edit headers"))}
        }}
        item {LowerSection {
            SectionTitle(tr("Настройки HWID","HWID settings"))
            val hwid=row["hwidSettings"] as? JsonObject
            if(hwid==null)Small(tr("Не настроено","Not configured"))
            else {
                Value(tr("Проверка HWID","HWID checks"),if(hwid.flag("enabled"))tr("Включена","Enabled")else tr("Отключена","Disabled"))
                Value(tr("Лимит устройств","Device limit"),hwid.text("fallbackDeviceLimit"))
                Value(tr("Сообщение","Message"),hwid.text("maxDevicesAnnounce").ifBlank {"—"})
            }
            OutlinedButton(onClick={m.edit {globalForm(row,GlobalSection.HWID)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-hwid")) {Text(tr("Изменить HWID","Edit HWID"))}
        }}
        item {Panel {
            Heading(tr("Правила ответа","Response rules"))
            Small(rulesWarning.show(),color=amber)
            if(!dev)Small(tr("Stable: только плоские строковые условия; VERSION_*, EXISTS/NOT_EXISTS, массивы значений и шаблоны по внешним сквадам доступны только в dev.","Stable: flat string conditions only; VERSION_*, EXISTS/NOT_EXISTS, value arrays and templates by external squad are dev-only."))
            if(row["responseRules"]==JsonNull)Small(tr("Правила не настроены","Rules not configured"))
            if(!validRules)Small(tr("Неожиданный формат. Проверьте конфигурацию в JSON-редакторе.","Unexpected format. Review the configuration in the JSON editor."),color=palette.error)
            Value(tr("Правил","Rules"),if(validRules)rules.size.toString()else "—")
            Small(tr("SRR-тестер проверяет сохранённые правила на заголовках текущего запроса; не изменяет настройки. Значения заголовков скрыты.","SRR tester checks saved rules against current request headers; it does not change settings. Header values are hidden."))
            OutlinedButton(onClick={m.testSrr(config)},enabled=!m.busy && validRules,shape=radius,modifier=Modifier.fillMaxWidth().testTag("srr-test")){Text(tr("Проверить правила SRR","Test SRR rules"))}
            Value(tr("Дополнительные пути отключены","Additional paths disabled"),if(config.settingsObject("settings").flag("disableSubscriptionAccessByPath"))tr("Да","Yes")else tr("Нет","No"))
            Button(onClick={m.edit {globalRuleForm(row,dev=dev)}},enabled=enabled&&validRules,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-rule-add")) {Text(tr("Добавить правило","Add rule"))}
            OutlinedButton(onClick={m.edit {globalRuleSettingsForm(row,dev)}},enabled=enabled&&validRules,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-rule-settings")) {Text(tr("Параметры правил","Rule settings"))}
            OutlinedButton(onClick={m.edit {globalRuleJsonForm(row,dev)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-rule-json")) {Text(tr("Редактор JSON","JSON editor"))}
        }}
        itemsIndexed(rules) {i,rule->Panel(Modifier.testTag("global-rule-$i")) {
            Heading("${i+1}. "+rule.text("name"))
            Value(tr("Включено","Enabled"),if(rule.flag("enabled"))tr("Да","Yes")else tr("Нет","No"))
            Value(tr("Тип ответа","Response type"),rule.text("responseType"))
            Value(tr("Логика","Logic"),rule.text("operator"))
            Value(tr("Условий","Conditions"),rule.getValueOrFault("conditions").arr().size.toString())
            if(rule.text("description").isNotBlank())Small(rule.text("description"))
            OutlinedButton(onClick={m.edit {globalRuleForm(row,i,dev)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-rule-edit-$i")){Text(tr("Редактировать","Edit"))}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick={m.edit {globalRuleAction(row,i,RuleOp.UP,dev)}},enabled=enabled&&i>0,modifier=Modifier.weight(1f).testTag("global-rule-up-$i")){Text("↑")}
                OutlinedButton(onClick={m.edit {globalRuleAction(row,i,RuleOp.DOWN,dev)}},enabled=enabled&&i+1<rules.size,modifier=Modifier.weight(1f).testTag("global-rule-down-$i")){Text("↓")}
            }
            OutlinedButton(onClick={m.edit {globalRuleAction(row,i,RuleOp.TOGGLE,dev)}},enabled=enabled,shape=radius,modifier=Modifier.fillMaxWidth().testTag("global-rule-toggle-$i")){Text(if(rule.flag("enabled"))tr("Отключить","Disable")else tr("Включить","Enable"))}
            TextButton(onClick={m.edit {globalRuleAction(row,i,RuleOp.DELETE,dev)}},enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("global-rule-delete-$i")){Text(tr("Удалить","Delete"),color=palette.error)}
        }}
    }
}
