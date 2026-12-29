package dev.rw.console

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.*

@Composable private fun StatusPicker(choices:List<String>,value:String,onSelect:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick={open=true},shape=radius,
            modifier=Modifier.widthIn(max=170.dp).heightIn(min=48.dp).testTag("status-picker"),
            contentPadding=PaddingValues(horizontal=5.dp,vertical=2.dp),
            colors=ButtonDefaults.textButtonColors(
                contentColor=if(value.isBlank())palette.primary else statusColor(value))) {
            Text(if(value.isBlank())tr("Все статусы","All statuses")else statusText(value),
                style=MaterialTheme.typography.labelMedium,modifier=Modifier.weight(1f,fill=false),maxLines=2,overflow=TextOverflow.Ellipsis)
            MenuChevron(open)
        }
        DropdownMenu(open,{open=false}) {
            choices.forEach { v ->
                DropdownMenuItem(text={Text(if(v.isBlank())tr("Все","All")else statusText(v))},
                    onClick={open=false;onSelect(v)},modifier=Modifier.testTag("status-$v"),
                    trailingIcon=if(v==value){ {Icon(Icons.Outlined.Check,null,tint=palette.primary)} }else null)
            }
        }
    }
}

@Composable internal fun CompactAction(icon:ImageVector,label:String,tag:String,enabled:Boolean=true,
                                       active:Boolean=false,neutralAdd:Boolean=false,onClick:()->Unit) {
    if(icon==Icons.Outlined.Add) {
        val button:@Composable ()->Unit = {
            Lens(Modifier.size(52.dp),26.dp,accent=!neutralAdd) {
                IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxSize().testTag(tag),
                    colors=IconButtonDefaults.iconButtonColors(contentColor=Color.White)) {
                    Icon(icon,label,Modifier.size(25.dp))
                }
            }
        }
        // Keep the white glyph on the dark refresh material, even on a light page.
        if(neutralAdd && !Dark.current) PanelTheme(Appearance.DARK,Ru.current,content=button) else button()
    } else IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.size(48.dp).testTag(tag),
        colors=IconButtonDefaults.iconButtonColors(
            containerColor=if(active)palette.primaryContainer else Color.Transparent,
            contentColor=if(active)palette.onPrimaryContainer else palette.onSurface)) {
        Icon(icon,label,Modifier.size(23.dp))
    }
}

@Composable internal fun SearchLens(
    modifier:Modifier,filter:(@Composable ()->Unit)?=null,field:@Composable RowScope.()->Unit
) {
    Lens(modifier,32.dp) {
        Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=3.dp),verticalAlignment=Alignment.CenterVertically) {
            field()
            if(filter!=null) {
                VerticalDivider(Modifier.height(22.dp),color=palette.onSurface.copy(alpha=.21f))
                filter()
            }
        }
    }
}

@Composable internal fun ListSearchField(value:String,change:(String)->Unit,hint:String,modifier:Modifier,
                                         search:(()->Unit)?=null,showFocusBorder:Boolean=true,clear:()->Unit) {
    val interaction=remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    BasicTextField(value,change,modifier=modifier,singleLine=true,
        textStyle=MaterialTheme.typography.bodyMedium.copy(color=palette.onSurface),
        cursorBrush=SolidColor(palette.primary),interactionSource=interaction,
        keyboardOptions=KeyboardOptions(imeAction=if(search!=null)ImeAction.Search else ImeAction.Done),
        keyboardActions=KeyboardActions(onSearch={search?.invoke()}),
        decorationBox={field ->
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                .then(if(showFocusBorder && focused)Modifier.border(1.dp,palette.primary,radius) else Modifier),
                verticalAlignment=Alignment.CenterVertically) {
                if(search!=null)IconButton(onClick=search,modifier=Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Search,tr("Найти","Search"),tint=glassInk)
                } else Box(Modifier.size(48.dp),contentAlignment=Alignment.Center) {
                    Icon(Icons.Outlined.Search,null,tint=glassInk)
                }
                Box(Modifier.weight(1f).padding(vertical=8.dp),contentAlignment=Alignment.CenterStart) {
                    if(value.isEmpty())Text(hint,color=glassInk,style=MaterialTheme.typography.bodyMedium,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    field()
                }
                if(value.isNotEmpty())IconButton(onClick=clear,modifier=Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Close,tr("Очистить","Clear"),tint=glassInk)
                }else Spacer(Modifier.width(12.dp))
            }
        })
}
@Composable fun fieldName(key:String) = when(key) {
    "username" -> tr("Юзернейм","Username")
    "tag" -> tr("Тег","Tag")
    "description" -> tr("Описание","Description")
    "email" -> "Email"
    "telegramId" -> "Telegram ID"
    "id" -> "ID"
    "expireAt" -> tr("Истекает","Expires")
    "createdAt" -> tr("Дата создания","Created")
    "userTraffic.usedTrafficBytes" -> tr("Израсходовано","Usage")
    else -> key
}
@Composable fun Choose(label:String,values:List<String>,current:String,select:(String)->Unit,
                       display:@Composable (String)->String={it}) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick={open=true},shape=radius,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
            Column(Modifier.weight(1f)) {
                Small(label)
                Text(display(current))
            }
            MenuChevron(open)
        }
        DropdownMenu(expanded=open,onDismissRequest={open=false}) {
            values.forEach { v -> DropdownMenuItem(text={Text(display(v))},onClick={open=false;select(v)}) }
        }
    }
}

@Composable fun Users(m:PanelModel,state:LazyListState=rememberLazyListState()) {
    val f=m.filter
    val page=m.page
    var term by remember(f.term) { mutableStateOf(f.term) }
    var expand by remember { mutableStateOf(false) }
    val focus=LocalFocusManager.current
    fun search() { focus.clearFocus();m.search(f.copy(term=term.trim(),start=0)) }
    LazyColumn(Modifier.fillMaxSize().testTag("users"),state=state,contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                SearchLens(Modifier.weight(1f),filter={
                    IconButton(onClick={expand=!expand},modifier=Modifier.testTag("filters")) {
                        Icon(Marks.Filter,tr("Поиск и сортировка","Search and sort"),Modifier.size(22.dp),tint=if(expand)violet else glassInk)
                    }
                }) {
                    ListSearchField(term,{term=it},if(f.field=="username")tr("Поиск по имени","Search users")else fieldName(f.field),
                        Modifier.weight(1f).testTag("search"),search=::search,showFocusBorder=false,clear={term="";search()})
                }
                if(page!=null && m.selected.isEmpty())CompactAction(Icons.Outlined.Add,tr("Создать пользователя","Create user"),"new-user",
                    enabled=!m.busy,neutralAdd=true){m.edit { userEditor(null) }}
            }
            Column(Modifier.animateContentSize(tween(280,easing=softMotion))) {
                if(expand) Column(Modifier.padding(top=10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Choose(tr("Поиск по полю","Search by"),searchFields,f.field,
                    {term="";m.search(f.copy(field=it,term="",start=0))}) {fieldName(it)}
                Choose(tr("Сортировка","Sort by"),userSorts,f.order,{m.search(f.copy(order=it,start=0))}) {fieldName(it)}
                TextButton(onClick={m.search(f.copy(desc=!f.desc,start=0))}) {
                    Text(if(f.desc) tr("↓ По убыванию","↓ Descending") else tr("↑ По возрастанию","↑ Ascending"))
                }
            }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().testTag("list-controls"),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                StatusPicker(listOf("")+statuses,f.status) { m.search(f.copy(term=term.trim(),status=it,start=0)) }
                if(page!=null) {
                    Text(tr("Найдено  ","Results  ")+page.total,Modifier.weight(1f).padding(end=6.dp),
                        style=MaterialTheme.typography.bodySmall,color=muted,textAlign=androidx.compose.ui.text.style.TextAlign.End)
                    if(!m.demo)UserToolbar(m,page.rows)
                }
            }
            SectionRule()
        }
        if(page!=null) {
            if(page.rows.isEmpty()) item { EmptyResults() }
            items(page.rows,key={it.text("id")}) { user ->
                UserCard(m,user,Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null)) { if(m.selected.isNotEmpty()) m.toggle(user.text("id")) else m.go(Screen.USER,user.text("id")) }
            }
            item {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    OutlinedIconButton(onClick={m.search(f.copy(start=(f.start-PAGE_SIZE).coerceAtLeast(0)))},
                        enabled=page.start>0 && !m.busy,modifier=Modifier.testTag("previous")) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft,tr("Предыдущая страница","Previous page"))
                    }
                    Small("${if(page.rows.isEmpty()) 0 else page.start+1}–${page.start+page.rows.size} / ${page.total}")
                    OutlinedIconButton(onClick={m.search(f.copy(start=page.nextOffset()))},
                        enabled=page.hasNext && !m.busy,modifier=Modifier.testTag("next")) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,tr("Следующая страница","Next page"))
                    }
                }
            }
        }
    }
}

@Composable fun EmptyResults() {
    Panel { Heading(tr("Ничего не найдено","No matches"));Small(tr("Измените запрос или фильтр.","Try another filter or search.")) }
}
@Composable internal fun Initial(name:String,big:Boolean=false) {
    val accent=LocalAccent.current
    val tones=accent?.avatar ?: if(Dark.current)listOf(Color(0xFFB389F7),Color(0xFF7661C6)) else listOf(Color(0xFFB68BFC),Color(0xFF7561CD))
    val color=lerp(tones[0],tones[1],(name.hashCode().ushr(1)%19)/18f)
    Box(Modifier.size(if(big)54.dp else 38.dp).clip(CircleShape)
        .background(Brush.linearGradient(listOf(color.copy(.43f),color.copy(.11f)))),
        contentAlignment=Alignment.Center) {
        Text(name.take(1).uppercase(),color=accent?.ink ?: if(Dark.current)Color(0xFFF3E9FF) else Color(0xFF42266F),
            style=if(big)MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium)
    }
}

@Composable internal fun Identity(
    name:String,reference:String,status:String,big:Boolean=false,avatar:Boolean=true,node:Boolean=false
) {
    val large=LocalDensity.current.fontScale>1.16f
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        if(avatar && !large) {
            if(node) {
                Box(Modifier.size(if(big)54.dp else 38.dp).background(violet.copy(alpha=.15f),CircleShape),
                    contentAlignment=Alignment.Center) {
                    Icon(Marks.Nodes,null,Modifier.size(if(big)27.dp else 21.dp),tint=if(big)glassInk else violet)
                }
            } else Initial(name,big)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(name,modifier=if(big)Modifier.semantics { heading() } else Modifier,
                style=if(big)MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium.copy(fontSize=17.sp))
            if(reference.isNotBlank())Small(reference,color=if(big)glassInk else muted)
            if(large)Status(status)
        }
        if(!large) {
            Spacer(Modifier.width(6.dp))
            val badge=if(big)Modifier.background(if(Dark.current)LocalAccent.current?.container?.copy(alpha=.6f) ?: Color(0x99211735) else Color(0xB3FFFFFF),CircleShape)
                .padding(horizontal=10.dp,vertical=5.dp) else Modifier
            Text(statusText(status),modifier=badge,style=MaterialTheme.typography.labelMedium,color=statusColor(status))
        }
        if(!big)Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,null,Modifier.padding(start=3.dp).size(17.dp),tint=muted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun UsageLine(used:Long?,limit:Long?,note:String) {
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
        verticalArrangement=Arrangement.spacedBy(3.dp)) {
        val total=when {limit==null -> tr("Нет данных","No data");limit==0L -> tr("Без лимита","Unlimited");else -> bytes(limit)}
        Row(Modifier.padding(end=8.dp).semantics(mergeDescendants=true){}) {
            Text(used?.let(::bytes) ?: "—",style=MaterialTheme.typography.labelMedium)
            Small(" / $total")
        }
        Small(note)
    }
    if(used!=null && limit!=null && limit>0)TrafficTrack((used.toDouble()/limit).coerceIn(0.0,1.0).toFloat(),3.dp,chartColor)
}

@Composable private fun UserCard(m:PanelModel,user:JsonObject,modifier:Modifier=Modifier,open:()->Unit) {
    val id=user.text("id")
    val selected=id in m.selected
    ListRow(modifier.clickable(onClick=open).testTag("user-"+id),selected) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            if(!m.demo) {
                val description=tr("Выбор пользователя","Select user")+": "+user.text("username")
                Checkbox(selected,{m.toggle(id)},modifier=Modifier.testTag("select-"+id)
                    .semantics {contentDescription=description})
            }
            Identity(user.text("username"),"#$id"+user.text("tag").let { if(it.isBlank()) "" else " · $it" },user.text("status"),avatar=m.demo)
        }
        PresenceLine(user,m.userSnapshot)
        UsageLine(user.child("userTraffic").trafficBytes("usedTrafficBytes"),user.trafficBytes("trafficLimitBytes"),
            tr("До ","Until ")+date(user.text("expireAt")))
    }
}

@Composable fun Nodes(m: PanelModel,state:LazyListState=rememberLazyListState()) {
    val order = listOf(tr("Порядок панели","Panel order"),tr("Название","Name"),tr("Сейчас онлайн","Online now"),tr("Трафик","Traffic"))
    var expand by remember { mutableStateOf(false) }
    val all=m.nodes.orEmpty()
    val tags=remember(all){hostTagCounts(all)}
    val activeTag=m.nodeTag?.takeIf {it in tags}
    LaunchedEffect(tags,activeTag){if(m.nodeTag!=activeTag)m.nodeTag=activeTag}
    val subset=all.filter { n ->
        (m.nodeStatus.isEmpty() || n.nodeState==m.nodeStatus) && matchesHostTag(n,activeTag) &&
            (listOf(n.text("name"),n.text("countryCode"),n.text("address"),n["tags"].toString()).any { it.contains(m.nodeTerm.trim(),true) })
    }
    val rows=when(m.nodeOrder) {
        1 -> subset.sortedBy { it.text("name") }
        2 -> subset.sortedByDescending { it.number("usersOnline") }
        3 -> subset.sortedByDescending { it.number("trafficUsedBytes") }
        else -> subset.sortedBy { it.number("viewPosition") }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("nodes"),state=state,contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                SearchLens(Modifier.weight(1f),filter={
                    IconButton(onClick={expand=!expand},modifier=Modifier.testTag("node-filters")) {
                        Icon(Marks.Filter,tr("Сортировка","Sort"),Modifier.size(22.dp),tint=if(expand)violet else glassInk)
                    }
                }) {
                    ListSearchField(m.nodeTerm,{m.nodeTerm=it},tr("Поиск нод","Search nodes"),
                        Modifier.weight(1f).testTag("nodeSearch"),showFocusBorder=false,clear={m.nodeTerm=""})
                }
                if(m.selected.isEmpty())CompactAction(Icons.Outlined.Add,tr("Создать ноду","Create node"),"new-node",
                    enabled=!m.busy,neutralAdd=true){m.edit { nodeForm() }}
            }
            Column(Modifier.animateContentSize(tween(280,easing=softMotion))) {
                if(expand) {
                    Choose(tr("Сортировка","Sort by"),order,order[m.nodeOrder],{m.nodeOrder=order.indexOf(it)})
                    if(tags.keys.any{it!=NoHostTag})MenuButton(activeTag?.let{if(it==NoHostTag)tr("Без тегов","Untagged")else it}?:tr("Все теги","All tags"),"node-tags"){close->
                        MenuOption(tr("Все теги","All tags"),"node-tag-all"){close();m.nodeTag=null}
                        tags.forEach{(tag,count)->MenuOption((if(tag==NoHostTag)tr("Без тегов","Untagged")else tag)+" · "+count,"node-tag-$tag"){close();m.nodeTag=tag}}
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().testTag("list-controls"),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                StatusPicker(listOf("","ONLINE","OFFLINE","DISABLED","CONNECTING"),m.nodeStatus) { m.nodeStatus=it }
                Small(tr("Всего","Total")+" · ${rows.size}   "+tr("Онлайн","Online")+" · ${rows.count { it.nodeState=="ONLINE" }}",Modifier.weight(1f))
                if(!m.demo && all.isNotEmpty())NodeToolbar(m,rows)
            }
            SectionRule()
        }
        if(!m.busy && rows.isEmpty()) item { EmptyResults() }
        items(rows,key={it.text("uuid")}) { node ->
            val id=node.text("uuid")
            ListRow(Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null).clickable {
                if(m.selected.isEmpty())m.go(Screen.NODE,id)else m.toggle(id)
            }.testTag("node-"+node.text("id")),selected=id in m.selected) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    if(!m.demo) {
                        val description=tr("Выбор ноды","Select node")+": "+node.text("name")
                        Checkbox(id in m.selected,{m.toggle(id)},modifier=Modifier.testTag("select-node-"+node.text("id"))
                            .semantics { contentDescription=description })
                    }
                    Identity(node.text("name"),node.text("countryCode")+" · "+node.text("address"),node.nodeState,avatar=m.demo,node=true)
                }
                val people=node.text("usersOnline")+" "+tr("онлайн","online")
                val version="Xray "+node.child("versions").text("xray").ifBlank { "—" }
                if(node.flag("isTrafficTrackingActive")) {
                    UsageLine(node.trafficBytes("trafficUsedBytes"),node.trafficBytes("trafficLimitBytes"),"$people · $version")
                } else Small("$people · $version")
            }
        }
    }
}
