package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import org.w3c.dom.Element

private val platformNames=mapOf("ios" to "iOS","android" to "Android","linux" to "Linux","macos" to "macOS",
    "windows" to "Windows","androidTV" to "Android TV","appleTV" to "Apple TV")
internal val pageLanguages=listOf("en","ru","zh","fr","fa","uz","de","hi","tr","az","es","vi","ja","be","uk","pt","pl","id","tk","th")
private val colors=setOf("blue","cyan","dark","grape","gray","green","indigo","lime","orange","pink","red","teal","violet","yellow")
private val missing=Label("Проверьте значение","Check the value")
private val keys=Regex("[A-Za-z]+")

internal enum class PageKind(val title:Label,val childKey:String?) {
    PLATFORM(Label("Платформа","Platform"),"apps"), APP(Label("Приложение","App"),"blocks"),
    BLOCK(Label("Блок инструкции","Instruction block"),"buttons"), BUTTON(Label("Кнопка","Button"),null);
    fun next()=entries[ordinal+1]
}
internal typealias PagePath=List<String>
private fun JsonElement.at(path:PagePath):JsonElement? = path.fold(this as JsonElement?) { node,k ->
    when(node) { is JsonObject -> node[k]; is JsonArray -> k.toIntOrNull()?.let { node.getOrNull(it) }; else -> null }
}
private fun JsonElement.replace(path:PagePath,value:JsonElement?):JsonElement {
    require(path.isNotEmpty())
    val key=path.first()
    val rest=path.drop(1)
    return when(this) {
        is JsonObject -> {
            val next=toMutableMap()
            if(rest.isEmpty()) { if(value==null)next.remove(key) else next[key]=value }
            else next[key]=getValue(key).replace(rest,value)
            JsonObject(next)
        }
        is JsonArray -> {
            val i=key.toInt(); val next=toMutableList()
            if(rest.isNotEmpty())next[i]=next[i].replace(rest,value)
            else if(value==null)next.removeAt(i) else if(i==next.size)next.add(value) else next[i]=value
            JsonArray(next)
        }
        else -> throw Problem(Fault.FORMAT)
    }
}
private fun pageConfig(row:JsonObject)=row.getValueOrFault("config").obj().also {
    if(it.text("version")!="1")throw Problem(Fault.UNSUPPORTED)
}
private fun changePage(row:JsonObject,config:JsonObject)=patchRecord(Area.PAGE,row,buildJsonObject { put("config",config) })
private fun pageFresh(row:JsonObject,config:JsonObject):suspend Gateway.()->Boolean = {
    record(Area.PAGE,row.required("uuid"))["config"]==config
}
private fun labelPath(path:PagePath)=path.joinToString(" / ") { segment -> platformNames[segment] ?: segment.toIntOrNull()?.let { "#${it+1}" } ?: segment }

internal fun pageElementForm(row:JsonObject,path:PagePath,kind:PageKind):ActionForm {
    val config=pageConfig(row)
    val current=config.at(path) as? JsonObject
    val iconKeys=config.child("svgLibrary").keys.sorted()
    val locales=config.strings("locales")
    if(iconKeys.isEmpty())throw Problem(Fault.FORMAT)
    val fields=mutableListOf<Field>()
    val source=linkedMapOf<String,JsonElement>()
    fun field(f:Field,default:JsonElement?=null) {
        fields+=f
        (current?.get(f.name)?:default)?.let {source[f.name]=it}
    }
    fun translations(key:String,title:Label) {
        locales.forEachIndexed { i,locale ->
            val name="$key.$locale"
            fields+=Field(name,Label(locale.uppercase()),Input.NOTE,true,section=if(i==0)title else null)
            source[name]=current?.child(key)?.get(locale)?:JsonPrimitive("")
        }
    }
    val icon=Field("svgIconKey",Label("Значок SVG","SVG icon"),Input.PICK,kind!=PageKind.APP,nullable=kind==PageKind.APP,options=options(iconKeys))
    when(kind) {
        PageKind.PLATFORM -> { translations("displayName",Label("Название","Display name"));field(icon) }
        PageKind.APP -> {field(Field("name",Label("Название","Name"),required=true,min=2));field(icon);field(Field("featured",Label("Рекомендованное","Featured"),Input.SWITCH),JsonPrimitive(false))}
        PageKind.BLOCK -> { translations("title",Label("Заголовок","Title"));translations("description",Label("Описание","Description"));field(icon)
            field(Field("svgIconColor",Label("Цвет значка","Icon color"),required=true,hint=Label("Цвет Mantine или HEX","Mantine color or HEX")),JsonPrimitive("cyan")) }
        PageKind.BUTTON -> { translations("text",Label("Текст кнопки","Button text"));field(icon)
            field(Field("type",Label("Тип","Type"),Input.PICK,true,options=options(listOf("external","subscriptionLink","copyButton"))),JsonPrimitive("external"))
            field(Field("link",Label("Ссылка или шаблон","Link or template"),Input.NOTE),JsonPrimitive("")) }
    }
    return ActionForm(kind.title,row.required("name")+" · "+labelPath(path),pageNormalization(config).warning(),fields,JsonObject(source),
        creating=current==null,checkFresh=pageFresh(row,config)) { changes ->
        val next=(current?:JsonObject(emptyMap())).toMutableMap()
        for((name,value) in changes) {
            if(name.contains('.')) {
                val key=name.substringBefore('.');val locale=name.substringAfter('.')
                next[key]=((next[key] as? JsonObject)?:JsonObject(emptyMap())).withFields(locale to value)
            } else if(value==JsonNull)next.remove(name) else next[name]=value
        }
        kind.childKey?.let { if(it !in next)next[it]=JsonArray(emptyList()) }
        if(kind==PageKind.BLOCK) {
            val tint=next["svgIconColor"]?.jsonPrimitive?.content.orEmpty()
            if(tint !in colors && !hexColorPattern.matches(tint))throw FieldError("svgIconColor",missing)
        }
        changePage(row,config.replace(path,JsonObject(next)).obj())
    }
}
internal fun pageDeleteElement(row:JsonObject,path:PagePath):ActionForm {
    val config=pageConfig(row)
    check(config.at(path)!=null)
    return ActionForm(Label("Удалить элемент","Remove item"),labelPath(path),subscriptionWarning,checkFresh=pageFresh(row,config)){
        changePage(row,config.replace(path,null).obj())
    }
}
internal fun pageMoveElement(row:JsonObject,path:PagePath,direction:Int):ActionForm {
    val config=pageConfig(row)
    val parent=path.dropLast(1);val from=path.last().toInt();val to=from+direction
    val items=config.at(parent)!!.arr().toMutableList();require(direction in listOf(-1,1) && to in items.indices)
    val item=items.removeAt(from);items.add(to,item)
    return ActionForm(Label("Изменить порядок","Change order"),labelPath(path),subscriptionWarning,checkFresh=pageFresh(row,config)){
        changePage(row,config.replace(parent,JsonArray(items)).obj())
    }
}

private fun translationPaths(config:JsonObject):List<PagePath> = buildList {
    fun visit(node:JsonElement,path:PagePath) {
        when(node) {
            is JsonObject -> if(node.isNotEmpty() && node.keys.all {it.length==2} && node.values.all {it is JsonPrimitive && it.isString})add(path)
                else node.forEach { (k,v)->visit(v,path+k) }
            is JsonArray -> node.forEachIndexed { i,v->visit(v,path+i.toString()) }
            else -> Unit
        }
    }
    translationLabels.keys.forEach { if(config.child("baseTranslations")[it]!=null)add(listOf("baseTranslations",it)) }
    config["platforms"]?.let { visit(it,listOf("platforms")) }
}
internal fun pageLocaleForm(row:JsonObject,locale:String,add:Boolean):ActionForm {
    val config=pageConfig(row);val old=config.strings("locales");require(locale in pageLanguages)
    require(if(add)locale !in old else locale in old && old.size>1)
    val paths=if(add)translationPaths(config) else emptyList()
    val fields=paths.mapIndexed { i,path -> Field("translation-$i",Label(labelPath(path)),Input.NOTE,true) }
    val source=buildJsonObject { paths.forEachIndexed { i,path ->
        val map=config.at(path)?.obj()?:throw Problem(Fault.FORMAT)
        put("translation-$i",map.text("en").ifBlank { old.firstNotNullOfOrNull { code->map.text(code).takeIf { it.isNotBlank() } }.orEmpty() })
    } }
    val next=if(add)old+locale else old-locale
    val warning=if(add)Label("${subscriptionWarning.ru}\nПроверьте все переводы: предложены копии текста имеющегося языка.","${subscriptionWarning.en}\nReview all translations: existing text is copied as a starting point.")
        else Label("${subscriptionWarning.ru}\nПереводы языка $locale будут удалены сервером.","${subscriptionWarning.en}\nTranslations for $locale will be removed by the server.")
    return ActionForm(if(add)Label("Добавить язык","Add language")else Label("Удалить язык","Remove language"),locale,warning,fields,source,
        creating=add,checkFresh=pageFresh(row,config)) { values ->
        var result=config.withFields("locales" to jsonIds(next))
        for((i,path) in paths.withIndex()) {
            val v=values.getValue("translation-$i")
            result=result.replace(path,(result.at(path)!!.obj()).withFields(locale to v)).obj()
        }
        changePage(row,result)
    }
}

private fun referenced(node:JsonElement,key:String):Boolean=when(node) {
    is JsonObject -> node.text("svgIconKey")==key || node.values.any {referenced(it,key)}
    is JsonArray -> node.any {referenced(it,key)}
    else -> false
}
// Do not render or load arbitrary SVG. Only static markup accepted for new/changed icons.
internal fun validPageSvg(text:String):Boolean=runCatching {
    require(text.length in 1..131072 && !Regex("<!DOCTYPE|<!ENTITY|<\\?(?!xml\\s)",RegexOption.IGNORE_CASE).containsMatchIn(text))
    val parser=DocumentBuilderFactory.newInstance().apply {isNamespaceAware=true;isExpandEntityReferences=false}.newDocumentBuilder()
    parser.setErrorHandler(object:org.xml.sax.helpers.DefaultHandler() {
        override fun error(e:org.xml.sax.SAXParseException){throw e}
        override fun fatalError(e:org.xml.sax.SAXParseException){throw e}
    })
    val root=parser.parse(InputSource(StringReader(text))).documentElement
    require(root.localName=="svg" && root.namespaceURI in listOf(null,"http://www.w3.org/2000/svg"))
    fun safe(element:Element) {
        require(element.namespaceURI in listOf(null,"http://www.w3.org/2000/svg"))
        require(element.localName.lowercase() !in setOf("script","foreignobject","iframe","object","embed","image","style","animate","set","animatetransform","animatemotion"))
        val attrs=element.attributes
        for(i in 0 until attrs.length) {
            val attr=attrs.item(i);val name=(attr.localName?:attr.nodeName).lowercase();val value=attr.nodeValue.trim()
            require(!name.startsWith("on") && name!="base")
            if(name=="href"||name=="src")require(value.startsWith('#'))
            if(name=="style" || value.contains("url(",true)) {
                require(!value.contains('@') && !value.contains('\\'))
                require(Regex("url\\(\\s*['\"]?#[A-Za-z0-9_.:-]+['\"]?\\s*\\)",RegexOption.IGNORE_CASE).replace(value,"").contains("url(",true).not())
            }
        }
        val children=element.childNodes
        for(i in 0 until children.length) (children.item(i) as? Element)?.let(::safe)
    }
    safe(root);true
}.getOrDefault(false)
internal fun pageSvgForm(row:JsonObject,key:String?=null,delete:Boolean=false):ActionForm {
    val config=pageConfig(row);val icons=config.child("svgLibrary");require(key==null || key in icons)
    if(delete) {
        require(key!=null && !referenced(config.child("platforms"),key))
        return ActionForm(Label("Удалить SVG","Remove SVG"),key,subscriptionWarning,checkFresh=pageFresh(row,config)) {
            changePage(row,config.withFields("svgLibrary" to icons.exclude(key)))
        }
    }
    val fields=buildList {if(key==null)add(Field("key",Label("Ключ","Key"),required=true,pattern=keys,max=80))
        add(Field("svg",Label("SVG разметка","SVG markup"),Input.NOTE,true,max=131072))}
    return ActionForm(Label(if(key==null)"Добавить SVG" else "Изменить SVG",if(key==null)"Add SVG" else "Edit SVG"),key?:row.required("name"),subscriptionWarning,
        fields,buildJsonObject {if(key!=null)put("svg",icons.text(key))},creating=key==null,checkFresh=pageFresh(row,config)) { values ->
        val name=key?:values.text("key")
        if(key==null && name in icons)throw FieldError("key",Label("Ключ уже существует","Key already exists"))
        val svg=values.text("svg")
        if(!validPageSvg(svg))throw FieldError("svg",Label("Требуется безопасный статический SVG","Use a safe static SVG"))
        changePage(row,config.withFields("svgLibrary" to icons.withFields(name to JsonPrimitive(svg))))
    }
}

@Composable internal fun PageStructure(m:PanelModel,row:JsonObject) {
    val c=row.child("config");if(c.text("version")!="1")return
    val platforms=c.child("platforms");val icons=c.child("svgLibrary");val locales=c.strings("locales")
    var showLanguages by remember { mutableStateOf(false) };var showIcons by remember { mutableStateOf(false) };var showPlatforms by remember { mutableStateOf(false) }
    Panel {
        ActionLine(tr("Языки · ${locales.size}","Languages · ${locales.size}"),Marks.Globe,tag="page-locales") { showLanguages=!showLanguages }
        if(showLanguages) {
            locales.forEach { locale -> Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text(locale.uppercase(),Modifier.weight(1f));TextButton(enabled=locales.size>1,onClick={m.edit {pageLocaleForm(row,locale,false)}},modifier=Modifier.testTag("remove-locale-$locale")){Text(tr("Удалить","Remove"))}
            } }
            if(pageLanguages.any {it !in locales})MenuButton(tr("Добавить язык","Add language"),"add-locale") { close ->
                pageLanguages.filter {it !in locales}.forEach { locale ->MenuOption(locale.uppercase(),"locale-$locale") {close();m.edit {pageLocaleForm(row,locale,true)}} }
            }
        }
        SectionRule()
        ActionLine(tr("Библиотека SVG · ${icons.size}","SVG library · ${icons.size}"),Marks.Grid,tag="page-svg") {showIcons=!showIcons}
        if(showIcons) {
            OutlinedButton(onClick={m.edit {pageSvgForm(row)}},modifier=Modifier.testTag("add-svg")){Text(tr("Добавить SVG","Add SVG"))}
            icons.keys.sorted().forEach { key -> Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text(key,Modifier.weight(1f));MenuButton(tr("Действия","Actions"),"svg-$key") { close ->
                    MenuOption(tr("Изменить","Edit"),"svg-edit-$key"){close();m.edit {pageSvgForm(row,key)}}
                    if(!referenced(platforms,key))MenuOption(tr("Удалить","Remove"),"svg-delete-$key",true){close();m.edit {pageSvgForm(row,key,true)}}
                }
            } }
        }
        SectionRule()
        ActionLine(tr("Платформы · ${platforms.size}","Platforms · ${platforms.size}"),Marks.Nodes,tag="page-platforms") {showPlatforms=!showPlatforms}
        if(showPlatforms) {
            if(icons.isEmpty()) Small(tr("Сначала добавьте SVG-значок.","Add an SVG icon first."))
            else if(platformNames.keys.any {it !in platforms})MenuButton(tr("Добавить платформу","Add platform"),"add-platform"){close->
                platformNames.filterKeys {it !in platforms}.forEach { (id,name)->MenuOption(name,"platform-$id"){close();m.edit {pageElementForm(row,listOf("platforms",id),PageKind.PLATFORM)}} }
            }
            platforms.forEach { (id,element)-> key(id){ StructureItem(m,row,listOf("platforms",id),PageKind.PLATFORM,element.obj(),null) } }
        }
    }
}
@Composable private fun StructureItem(m:PanelModel,row:JsonObject,path:PagePath,kind:PageKind,item:JsonObject,position:Pair<Int,Int>?) {
    var expanded by remember {mutableStateOf(false)}
    val locale=if(Ru.current)"ru" else "en"
    fun titleOf(key:String)=item.child(key).text(locale).ifBlank { item.child(key).values.firstOrNull()?.jsonPrimitive?.content.orEmpty() }
    val title=when(kind) {PageKind.PLATFORM->titleOf("displayName");PageKind.APP->item.text("name");PageKind.BLOCK->titleOf("title");PageKind.BUTTON->titleOf("text")}
    Panel {
        ActionLine(title.ifBlank {kind.title.show()},Marks.Grid,tag="structure-"+path.joinToString("-")){expanded=!expanded}
        if(expanded) {
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                MenuButton(tr("Действия","Actions"),"actions-"+path.joinToString("-")){close->
                    MenuOption(tr("Изменить","Edit"),"edit-"+path.joinToString("-")){close();m.edit {pageElementForm(row,path,kind)}}
                    if(position!=null && position.first>0)MenuOption(tr("Выше","Move up"),"up-"+path.joinToString("-")){close();m.edit {pageMoveElement(row,path,-1)}}
                    if(position!=null && position.first<position.second-1)MenuOption(tr("Ниже","Move down"),"down-"+path.joinToString("-")){close();m.edit {pageMoveElement(row,path,1)}}
                    MenuOption(tr("Удалить","Remove"),"delete-"+path.joinToString("-"),true){close();m.edit {pageDeleteElement(row,path)}}
                }
            }
            kind.childKey?.let { k ->
                val children=item.items(k)
                OutlinedButton(onClick={m.edit {pageElementForm(row,path+k+children.size.toString(),kind.next())}},modifier=Modifier.testTag("add-"+path.joinToString("-") +"-$k")) {Text(tr("Добавить","Add")+" · "+kind.next().title.show())}
                children.forEachIndexed { i,child -> key(i,child){StructureItem(m,row,path+k+i.toString(),kind.next(),child,i to children.size)} }
            }
        }
    }
}
