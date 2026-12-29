@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.rw.console

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*

@Composable fun HeaderRows(field:Field,value:String,change:(String)->Unit) {
    val rows=remember(value) { if(value.isEmpty())emptyList() else parseBoundedJson(value).arr().map {it.obj()} }
    fun save(index:Int,key:String,text:String) {
        val result=rows.toMutableList()
        result[index]=result[index].withFields(key to JsonPrimitive(text))
        change(JsonArray(result).toString())
    }
    Heading(field.label.show())
    rows.forEachIndexed { i,row ->
        Panel {
            Row(verticalAlignment=Alignment.CenterVertically) {
                OutlinedTextField(row.text("key"),{save(i,"key",it)},singleLine=true,shape=radius,
                    modifier=Modifier.weight(1f).testTag("header-$i"),label={Text(tr("Имя заголовка","Header name"))},
                    keyboardOptions=KeyboardOptions(autoCorrectEnabled=false,keyboardType=KeyboardType.Ascii))
                IconButton(onClick={change(JsonArray(rows.filterIndexed { k,_->k!=i }).toString())}) {
                    Icon(Icons.Outlined.Delete,tr("Убрать","Remove"))
                }
            }
            OutlinedTextField(row.text("value"),{save(i,"value",it)},shape=radius,maxLines=6,
                modifier=Modifier.fillMaxWidth().testTag("value-$i"),label={Text(tr("Значение","Value"))},
                keyboardOptions=KeyboardOptions(autoCorrectEnabled=false))
        }
    }
    OutlinedButton(onClick={change(JsonArray(rows+JsonObject(emptyMap())).toString())},shape=radius,
        modifier=Modifier.testTag("add-header")) { Text(tr("Добавить заголовок","Add header")) }
}
fun JsonObject.strings(key:String)=(this[key] as? JsonArray).orEmpty().mapNotNull {(it as? JsonPrimitive)?.contentOrNull}
@Composable private fun RecordSummary(area:Area,row:JsonObject,onGlass:Boolean=false) {
    val info=row.child("info")
    val lines=when(area) {
        Area.TEMPLATE -> listOf(row.text("templateType"),if(row.text("templateType") in listOf("CLASH","STASH","MIHOMO"))"YAML" else "JSON")
        Area.PAGE -> listOf(if(row.text("uuid")==defaultPageId)tr("Основная страница","Default page")else tr("Страница подписки","Subscription page"))
        Area.HOST -> listOf(row.text("address")+":"+row.text("port"),hostState(row))
        Area.INTERNAL -> listOf(tr("Участники","Members")+" · "+info.number("membersCount"),
            tr("Инбаунды","Inbounds")+" · "+info.number("inboundsCount"))
        Area.EXTERNAL -> listOf(tr("Участники","Members")+" · "+info.number("membersCount"),
            tr("Шаблоны","Templates")+" · "+row.items("templates").size)
        Area.PROFILE -> listOf(tr("Ноды","Nodes")+" · "+row.items("nodes").size,
            tr("Инбаунды","Inbounds")+" · "+row.items("inbounds").size)
        Area.SNIPPET -> listOf(tr("Объекты","Objects")+" · "+(row["snippet"] as? JsonArray).orEmpty().size)
    }
    val ink=if(onGlass)glassInk else muted
    Small(lines.joinToString("    "),color=ink)
    val tags=row.strings("tags")
    if(tags.isNotEmpty()) Small(tags.joinToString(" · "),color=ink)
}
@Composable fun Catalog(m:PanelModel,area:Area,all:List<JsonObject>) {
    val term=m.recordSearch.trim()
    var hostFilter by remember(area) { mutableIntStateOf(0) }
    val hostFilters=listOf(tr("Все","All"),tr("Включённые","Enabled"),tr("Скрытые","Hidden"),tr("Отключённые","Disabled"))
    val scope=remember(all,area,m.templateType) {
        if(area==Area.TEMPLATE)all.filter { it.text("templateType")==m.templateType }else all
    }
    val tagCounts=remember(scope,area) { if(area.named)hostTagCounts(scope) else emptyMap() }
    val activeTag=m.catalogTag?.takeIf {tagCounts.containsKey(it)}
    LaunchedEffect(tagCounts,activeTag,area) {
        if(m.catalogTag!=activeTag)m.catalogTag=activeTag
    }
    val rows=remember(scope,term,m.recordSort,hostFilter,activeTag) {
        val filtered=scope.filter { row->
            val nameOrTag=area.caption(row).contains(term,true) || row.strings("tags").any { it.contains(term,true) }
            if(area!=Area.HOST)nameOrTag && matchesHostTag(row,activeTag) else {
                val status=when {
                    row.flag("isDisabled")->3
                    row.flag("isHidden")->2
                    else->1
                }
                (hostFilter==0 || hostFilter==status) && matchesHostTag(row,activeTag) && (nameOrTag ||
                    listOf("address","port","sni","host","path","serverDescription").any { row.text(it).contains(term,true) })
            }
        }
        when(m.recordSort) {
            1 -> filtered.sortedBy { area.caption(it).lowercase() }
            2 -> filtered.sortedByDescending { area.caption(it).lowercase() }
            3 -> if(area==Area.HOST)sortHostTags(filtered,false) else filtered.sortedBy { it.number("viewPosition") }
            4 -> if(area==Area.HOST)sortHostTags(filtered,true) else filtered.sortedBy { it.number("viewPosition") }
            else -> filtered.sortedBy { it.number("viewPosition") }
        }
    }
    val order=listOf(tr("Порядок панели","Panel order"),"A → Z","Z → A")+
        if(area==Area.HOST)listOf(tr("Теги A → Z","Tags A → Z"),tr("Теги Z → A","Tags Z → A")) else emptyList()
    val state=pageScroll()
    LaunchedEffect(term,m.recordSort,hostFilter,m.templateType,activeTag) { state.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize().testTag("catalog"),state=state,contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item { Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(area==Area.TEMPLATE)MenuButton(m.templateType,"template-type") { close->
                for(type in templateTypes)MenuOption(type,"choose-$type") {
                    close()
                    m.templateType=type
                    m.recordSearch=""
                    m.catalogTag=null
                }
            }
            SearchLens(Modifier.fillMaxWidth()) {
                ListSearchField(m.recordSearch,{m.recordSearch=it},if(area==Area.HOST)tr("Хост, адрес или тег","Host, address or tag")
                    else tr("Название или тег","Name or tag"),Modifier.fillMaxWidth().testTag("record-search"),clear={m.recordSearch=""})
            }
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Button(onClick={m.edit {
                    when(area) {
                        Area.HOST -> hostEditor(dev=m.panelEdition==PanelEdition.DEV)
                        Area.TEMPLATE -> newTemplate(m.templateType)
                        else -> createRecord(area)
                    }
                }},shape=radius,enabled=!m.busy,
                    modifier=Modifier.heightIn(min=48.dp).testTag("record-create")) {
                    Icon(Icons.Outlined.Add,null)
                    Spacer(Modifier.width(5.dp))
                    Text(tr("Создать","Create"))
                }
                MenuButton(tr("Сортировка","Sort"),"record-menu"){close->
                    order.forEachIndexed { i,label ->MenuOption(label,"sort-$i"){close();m.recordSort=i} }
                    if(area.named && scope.size>1)MenuOption(tr("Изменить порядок","Reorder"),"record-order") {
                        close();m.edit { reorderForm(area.path,scope) }
                    }
                }
                if(area==Area.HOST) {
                    MenuButton(hostFilters[hostFilter],"host-filter"){close->
                        hostFilters.forEachIndexed { i,label->MenuOption(label,"host-filter-$i"){
                            close();hostFilter=i
                        }}
                    }
                    if(!m.demo && all.isNotEmpty())HostSelection(m,rows,all)
                }
            }
            if(area.named && tagCounts.keys.any {it!=NoHostTag}) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("host-tags"),
                    horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                    GlassFilterChip(selected=activeTag==null,onClick={m.catalogTag=null},
                        label={Text(tr("Все","All")+" · "+scope.size)},modifier=Modifier.testTag("host-tag-all"))
                    tagCounts.forEach { (tag,count) ->
                        GlassFilterChip(selected=activeTag==tag,onClick={m.catalogTag=tag},
                            label={Text((if(tag==NoHostTag)tr("Без тегов","Untagged")else tag)+" · "+count)},
                            modifier=Modifier.testTag(if(tag==NoHostTag)"host-tag-untagged" else "host-tag-$tag"))
                    }
                }
            }
            Small(tr("Найдено","Showing")+" · "+rows.size+" / "+scope.size+"     "+order.getOrElse(m.recordSort){order.first()})
            SectionRule()
        } }
        if(rows.isEmpty())item { EmptyResults() }
        itemsIndexed(rows,key={_,row->area.key(row)}) { i,row->
            ListRow(Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null).clickable { m.go(Screen.RECORD,area.key(row)) }.testTag("record-$i"),selected=area.key(row) in m.selected) {
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Heading(area.caption(row))
                        RecordSummary(area,row)
                    }
                    if(area==Area.HOST && !m.demo) {
                        val id=area.key(row)
                        Checkbox(id in m.selected,{m.toggle(id)},modifier=Modifier.testTag("host-select-$i"))
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,null,Modifier.size(18.dp),tint=muted)
                }
            }
        }
    }
}

@Composable fun RecordCard(m:PanelModel,area:Area,row:JsonObject) {
    val defaultTemplate=area==Area.TEMPLATE && row.text("name")=="Default"
    val defaultPage=area==Area.PAGE && area.key(row)==defaultPageId
    LazyColumn(Modifier.fillMaxSize().testTag("record"),state=pageScroll(),contentPadding=screenPadding(6.dp),verticalArrangement=Arrangement.spacedBy(gap)) {
        item { FocusPanel {
            SectionTitle(area.caption(row))
            RecordSummary(area,row,onGlass=true)
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Button(onClick={m.edit { when(area) {
                    Area.TEMPLATE -> editTemplate(row)
                    Area.PAGE -> pageForm(row,PageSection.BASE)
                    Area.HOST -> hostEditor(row,dev=m.panelEdition==PanelEdition.DEV)
                    Area.INTERNAL -> squadInbounds(row)
                    Area.EXTERNAL -> editName(area,row)
                    Area.PROFILE -> editConfig(row)
                    Area.SNIPPET -> editSnippet(row)
                } }},shape=radius,enabled=!m.busy,modifier=Modifier.heightIn(min=48.dp).testTag("record-edit")){
                    Text(when(area){
                        Area.PAGE->tr("Настройки","Settings")
                        Area.INTERNAL->tr("Инбаунды","Inbounds")
                        Area.EXTERNAL->tr("Название","Name")
                        else->tr("Изменить","Edit")
                    })
                }
                MenuButton(tr("Действия","Actions"),"record-actions"){close->
                    if(area in listOf(Area.HOST,Area.PAGE) && !m.demo)MenuOption(tr("Создать копию","Clone"),
                        if(area==Area.HOST)"clone-host" else "clone-page") {
                        close();m.edit { cloneRecord(area,row) }
                    }
                    if(area.named && area!=Area.HOST) {
                        if(area!=Area.EXTERNAL && !defaultTemplate)MenuOption(tr("Переименовать","Rename"),"rename") {
                            close();m.edit { editName(area,row) }
                        }
                        MenuOption(tr("Теги","Tags"),"tags") { close();m.edit { editTags(area,row) } }
                    }
                    if(area.squad && !m.demo) {
                        MenuOption(tr("Добавить всех пользователей","Add all users"),"add-users") {
                            close();m.edit { squadMembers(area,row,true) }
                        }
                        MenuOption(tr("Исключить всех участников","Remove all members"),"remove-users",true) {
                            close();m.edit { squadMembers(area,row,false) }
                        }
                    }
                    if(area==Area.SNIPPET && !m.demo)MenuOption(tr("Синхронизировать","Sync"),"sync") {
                        close();m.edit { syncSnippet(row) }
                    }
                    if((!m.demo || area==Area.SNIPPET) && !defaultTemplate && !defaultPage)MenuOption(tr("Удалить","Delete"),"record-delete",true) {close();m.edit { deleteRecord(area,row) }}
                }
            }
            if(area.named) {
                Value("UUID",area.key(row))
                if(row.text("updatedAt").isNotEmpty())Value(tr("Изменено","Updated"),date(row.text("updatedAt"),true))
            }
        } }
        if(area==Area.PAGE)item { LowerSection {
            val config=row.child("config")
            Value(tr("Версия","Version"),config.text("version"))
            Value(tr("Языки","Languages"),config.strings("locales").joinToString(" · "))
            Value(tr("Название","Brand title"),config.child("brandingSettings").text("title"))
            for(section in PageSection.entries.drop(1)) {
                SectionRule()
                ActionLine(section.label.show(),Marks.Grid,tag="page-$section") { m.edit { pageForm(row,section) } }
            }
        } }
        if(area==Area.PAGE)item { PageStructure(m,row) }
        if(area==Area.PAGE)item { PageTransferOptions(m,row) }
        if(area==Area.INTERNAL)item { Group {
            ActionLine(tr("Доступные ноды","Accessible nodes"),Marks.Grid,tag="squad-nodes") {m.openSquadNodes()}
            SectionRule()
            ActionLine(tr("История трафика","Traffic history"),Marks.Pulse,tag="squad-usage") {m.openSquadUsage()}
        } }
        if(area==Area.HOST)item { HostDetails(row) }
        if(area==Area.EXTERNAL)item { Group {
            SquadTab.entries.forEachIndexed { i,tab->
                if(i>0)SectionRule()
                ActionLine(tab.title.show(),Marks.Grid,tag="squad-$tab") { m.edit { squadOptions(row,tab) } }
            }
        } }
        if(area==Area.PROFILE)item { Panel {
            ActionLine(tr("Итоговый конфиг","Computed config"),Marks.Grid,tag="profile-computed"){m.openComputedProfile()}
            SectionRule()
            Heading(tr("Активные ноды","Active nodes"))
            if(row.items("nodes").isEmpty())Small(tr("Нет привязанных нод","No linked nodes"))
            row.items("nodes").forEach { Value(it.text("countryCode"),it.text("name")) }
        } }
        if(area==Area.INTERNAL || area==Area.PROFILE) {
            item { Heading(tr("Инбаунды","Inbounds")) }
            if(row.items("inbounds").isEmpty())item { Small(tr("Нет инбаундов","No inbounds")) }
            items(row.items("inbounds")) { inbound->Panel {
                Heading(inbound.text("tag"))
                Small(listOf("type","network","security","port").map {inbound.text(it)}.filter {it.isNotBlank()}.joinToString(" · "))
                Value("UUID",inbound.text("uuid"))
            }}
        }
    }
}
