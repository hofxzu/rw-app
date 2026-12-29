package dev.rw.console

import java.util.Base64
import kotlinx.serialization.json.*

val subscriptionWarning=Label("Изменения могут затронуть все подписки, использующие этот объект.",
    "Changes may affect every subscription using this object.")
private val reservedTemplate=Label("Имя Default зарезервировано.","The name Default is reserved.")
val templateName=groupName.copy(max=255,hint=Label("2–255 знаков. Латиница, цифры, пробел, дефис или _",
    "2–255 characters. Latin letters, digits, spaces, hyphens or _"))
const val defaultPageId="00000000-0000-0000-0000-000000000000"

fun validateTemplateName(data:JsonObject) {
    if(data.text("name")=="Default")throw FieldError("name",reservedTemplate)
}
fun newTemplate(type:String):ActionForm {
    require(type in templateTypes)
    return ActionForm(Label("Новый шаблон","New template"),type,subscriptionWarning,listOf(templateName),creating=true) {
        validateTemplateName(it)
        Change("POST","subscription-templates",it.withFields("templateType" to JsonPrimitive(type)),Screen.RECORD)
    }
}

fun editTemplate(row:JsonObject):ActionForm {
    val type=row.required("templateType")
    if(type !in templateTypes)throw Problem(Fault.UNSUPPORTED)
    val yaml=type in listOf("MIHOMO","STASH","CLASH")
    val field=if(yaml)Field("yaml",Label("YAML"),Input.YAML,true)else Field("templateJson",Label("JSON"),Input.JSON,true)
    val key=if(yaml)"encodedTemplateYaml" else "templateJson"
    val current=if(yaml) {
        try { JsonPrimitive(Base64.getDecoder().decode(row.text(key)).decodeToString(throwOnInvalidSequence=true)) }
        catch(_:IllegalArgumentException) { throw Problem(Fault.FORMAT) }
        catch(_:java.nio.charset.CharacterCodingException) { throw Problem(Fault.FORMAT) }
    } else row.getValueOrFault(key)
    return ActionForm(Label("Шаблон подписки","Subscription template"),type+" · "+row.required("name"),subscriptionWarning,
        listOf(field),buildJsonObject { put(field.name,current) },
        checkFresh={ record(Area.TEMPLATE,row.required("uuid"))[key]==row[key] }) { patch ->
        val value=if(yaml)JsonPrimitive(Base64.getEncoder().encodeToString(patch.required("yaml").encodeToByteArray()))
            else patch["templateJson"] as? JsonObject ?: throw FieldError("templateJson",Label("Нужен объект JSON","Expected a JSON object"))
        patchRecord(Area.TEMPLATE,row,buildJsonObject {put(key,value)})
    }
}

enum class PageSection(val label:Label,val key:String) {
    BASE(Label("Общие настройки","Base settings"),"baseSettings"),
    BRAND(Label("Брендинг","Branding"),"brandingSettings"),
    STYLE(Label("Оформление","Appearance"),"uiConfig"),
    TRANSLATIONS(Label("Базовые переводы","Base translations"),"baseTranslations")
}

fun pageForm(row:JsonObject,section:PageSection):ActionForm {
    val config=row["config"] as? JsonObject ?: throw Problem(Fault.FORMAT)
    if(config.text("version")!="1")throw Problem(Fault.UNSUPPORTED)
    val original=config.child(section.key)
    val locales=config.strings("locales")
    val fields=when(section) {
        PageSection.BASE -> listOf(
            Field("metaTitle",Label("Заголовок страницы","Page title"),required=true),
            Field("metaDescription",Label("Описание страницы","Page description"),Input.NOTE,true),
            Field("showConnectionKeys",Label("Показывать ключи подключения","Show connection keys"),Input.SWITCH),
            Field("hideGetLinkButton",Label("Скрыть кнопку получения ссылки","Hide get link button"),Input.SWITCH))
        PageSection.BRAND -> listOf(Field("title",Label("Название","Title"),required=true),
            Field("logoUrl",Label("Адрес логотипа","Logo URL"),required=true),
            Field("supportUrl",Label("Ссылка на поддержку","Support URL"),required=true))
        PageSection.STYLE -> listOf(
            Field("subscriptionInfoBlockType",Label("Блок подписки","Subscription information"),Input.PICK,true,
                options=options(listOf("collapsed","expanded","cards","hidden"))),
            Field("installationGuidesBlockType",Label("Блок установки","Installation guides"),Input.PICK,true,
                options=options(listOf("cards","accordion","minimal","timeline"))))
        PageSection.TRANSLATIONS -> translationLabels.flatMap { (key,label) ->
            locales.mapIndexed { i,locale -> Field("$key.$locale",Label(locale.uppercase()),Input.NOTE,true,section=if(i==0)label else null) }
        }
    }
    val source=if(section==PageSection.TRANSLATIONS) buildJsonObject {
        for(key in translationLabels.keys)for(locale in locales)put("$key.$locale",original.child(key).text(locale))
    } else original
    return ActionForm(section.label,row.required("name"),pageNormalization(config).warning(),fields,source,
        checkFresh={record(Area.PAGE,row.required("uuid"))["config"]==config}) { changes ->
        if("supportUrl" in changes && !runCatching { java.net.URI(changes.text("supportUrl")).isAbsolute }.getOrDefault(false))
            throw FieldError("supportUrl",Label("Нужна полная ссылка","Enter an absolute URL"))
        val next=if(section==PageSection.TRANSLATIONS) {
            val result=original.toMutableMap()
            for((field,value) in changes) {
                val key=field.substringBefore('.')
                result[key]=(result[key] as? JsonObject ?: JsonObject(emptyMap())).withFields(field.substringAfter('.') to value)
            }
            JsonObject(result)
        } else JsonObject(original+changes)
        patchRecord(Area.PAGE,row,buildJsonObject {put("config",config.withFields(section.key to next))})
    }
}
internal val translationLabels=mapOf(
    "installationGuideHeader" to Label("Установка","Installation guide"),
    "connectionKeysHeader" to Label("Ключи подключения","Connection keys"),
    "linkCopied" to Label("Ссылка скопирована","Link copied"),
    "linkCopiedToClipboard" to Label("Скопировано в буфер","Copied to clipboard"),
    "getLink" to Label("Получить ссылку","Get link"),
    "scanQrCode" to Label("Сканировать QR-код","Scan QR code"),
    "scanQrCodeDescription" to Label("Описание QR-кода","QR code description"),
    "copyLink" to Label("Копировать ссылку","Copy link"),
    "name" to Label("Имя","Name"),"status" to Label("Статус","Status"),
    "active" to Label("Активна","Active"),"inactive" to Label("Неактивна","Inactive"),
    "expires" to Label("Истекает","Expires"),"bandwidth" to Label("Трафик","Bandwidth"),
    "scanToImport" to Label("Сканировать для импорта","Scan to import"),
    "expiresIn" to Label("Осталось","Expires in"),"expired" to Label("Истекла","Expired"),
    "unknown" to Label("Неизвестно","Unknown"),"indefinitely" to Label("Бессрочно","Indefinitely"))
