package dev.rw.console

import kotlinx.serialization.json.*

internal val pageImportModes=listOf(
    Option("full",Label("Заменить весь конфиг","Replace full configuration")),
    Option("platforms",Label("Платформы, локали и значки","Platforms, locales and icons")),
    Option("svgLibrary",Label("Объединить библиотеку SVG","Merge SVG library")),
    Option("baseTranslations",Label("Базовые переводы и локали","Base translations and locales")))

internal fun validatePageDocument(c:JsonObject,validateSvg:Boolean=true) {
    fun requireObject(o:JsonObject,k:String)=o[k] as? JsonObject ?: throw Problem(Fault.FORMAT)
    fun requireArray(o:JsonObject,k:String)=o[k] as? JsonArray ?: throw Problem(Fault.FORMAT)
    fun string(o:JsonObject,k:String,min:Int=0):String {
        val p=o[k] as? JsonPrimitive ?: throw Problem(Fault.FORMAT)
        if(!p.isString || p.content.length<min)throw Problem(Fault.FORMAT)
        return p.content
    }
    fun bool(o:JsonObject,k:String) {
        val p=o[k] as? JsonPrimitive ?: throw Problem(Fault.FORMAT)
        if(p.isString || p.booleanOrNull==null)throw Problem(Fault.FORMAT)
    }
    if(string(c,"version")!="1")throw Problem(Fault.UNSUPPORTED)
    val localeArray=requireArray(c,"locales")
    val locales=localeArray.map {p->(p as? JsonPrimitive)?.takeIf {it.isString}?.content?:throw Problem(Fault.FORMAT)}
    if(locales.isEmpty() || locales.size!=locales.distinct().size || locales.any {it !in pageLanguages})throw Problem(Fault.FORMAT)
    fun translations(o:JsonObject,k:String) {
        val t=requireObject(o,k)
        if(t.keys.any { !Regex("[a-z]{2}").matches(it) } || t.values.any { it !is JsonPrimitive || !it.isString })throw Problem(Fault.FORMAT)
        for(l in locales)if(string(t,l).isBlank())throw Problem(Fault.FORMAT)
    }
    val b=requireObject(c,"brandingSettings");string(b,"title");string(b,"logoUrl")
    if(!runCatching {java.net.URI(string(b,"supportUrl")).isAbsolute}.getOrDefault(false))throw Problem(Fault.FORMAT)
    val base=requireObject(c,"baseSettings");string(base,"metaTitle");string(base,"metaDescription");bool(base,"showConnectionKeys");bool(base,"hideGetLinkButton")
    val ui=requireObject(c,"uiConfig")
    if(string(ui,"subscriptionInfoBlockType") !in listOf("collapsed","expanded","cards","hidden") ||
        string(ui,"installationGuidesBlockType") !in listOf("cards","accordion","minimal","timeline"))throw Problem(Fault.FORMAT)
    val baseText=requireObject(c,"baseTranslations")
    translationLabels.keys.forEach {translations(baseText,it)}
    val icons=requireObject(c,"svgLibrary")
    for(k in icons.keys)if(!Regex("[A-Za-z]+").matches(k) || (validateSvg && !validPageSvg(string(icons,k))))throw Problem(Fault.FORMAT)
    fun icon(o:JsonObject) {if(string(o,"svgIconKey") !in icons)throw Problem(Fault.FORMAT)}
    val platforms=requireObject(c,"platforms")
    if(platforms.keys.any {it !in listOf("ios","android","linux","macos","windows","androidTV","appleTV")})throw Problem(Fault.FORMAT)
    for(p in platforms.values) {
        val platform=p.obj();icon(platform);translations(platform,"displayName")
        for(a in requireArray(platform,"apps")) {
            val app=a.obj();string(app,"name",2);bool(app,"featured");if("svgIconKey" in app)icon(app)
            for(bk in requireArray(app,"blocks")) {
                val block=bk.obj();icon(block);translations(block,"title");translations(block,"description")
                val color=string(block,"svgIconColor")
                if(color !in listOf("blue","cyan","dark","grape","gray","green","indigo","lime","orange","pink","red","teal","violet","yellow") && !hexColorPattern.matches(color))throw Problem(Fault.FORMAT)
                for(bu in requireArray(block,"buttons")) {
                    val button=bu.obj();icon(button);translations(button,"text");string(button,"link")
                    if(string(button,"type") !in listOf("external","subscriptionLink","copyButton"))throw Problem(Fault.FORMAT)
                }
            }
        }
    }
}
internal fun mergePageDocument(current:JsonObject,imported:JsonObject,mode:String):JsonObject {
    validatePageDocument(imported)
    fun part(k:String)=imported.getValue(k)
    val svg=current.child("svgLibrary").withFields(*imported.child("svgLibrary").map{it.key to it.value}.toTypedArray())
    val result=when(mode) {
        "full"->imported
        "platforms"->current.withFields("platforms" to part("platforms"),"locales" to part("locales"),"baseTranslations" to part("baseTranslations"),"svgLibrary" to svg)
        "svgLibrary"->current.withFields("svgLibrary" to svg)
        "baseTranslations"->current.withFields("locales" to part("locales"),"baseTranslations" to part("baseTranslations"))
        else->throw Problem(Fault.FORMAT)
    }
    // Existing unedited SVG is not reinterpreted; only newly supplied icons were checked above.
    validatePageDocument(result,validateSvg=false)
    return result
}
internal fun pageImportForm(row:JsonObject,document:JsonObject?=null):ActionForm {
    val current=row.getValueOrFault("config").obj()
    if(current.text("version")!="1")throw Problem(Fault.UNSUPPORTED)
    val mode=Field("mode",Label("Режим импорта","Import mode"),Input.PICK,true,options=pageImportModes)
    val payload=Field("document",Label("JSON страницы","Page JSON"),Input.JSON,true,sensitive=true,readOnly=document!=null)
    val source=buildJsonObject { if(document!=null)put("document",document) }
    return ActionForm(Label("Импорт страницы","Import page"),row.required("name"),Label(
        "${subscriptionWarning.ru}\nИзменение применяется только после проверки. Импорт может заменить настройки, переводы, платформы и значки.",
        "${subscriptionWarning.en}\nNothing is changed until you confirm. Import can replace settings, translations, platforms and icons."),
        listOf(mode,payload),source,creating=true,checkFresh={record(Area.PAGE,row.required("uuid"))["config"]==current}) { values ->
        val incoming=values["document"] as? JsonObject ?: throw FieldError("document",Label("Нужен объект JSON","Expected JSON object"))
        val next=try {mergePageDocument(current,incoming,values.required("mode"))} catch(_:Problem) {
            throw FieldError("document",Label("Неверная схема или несовместимые переводы/значки","Invalid schema or incompatible translations/icons"))
        }
        patchRecord(Area.PAGE,row,buildJsonObject {put("config",next)})
    }
}
