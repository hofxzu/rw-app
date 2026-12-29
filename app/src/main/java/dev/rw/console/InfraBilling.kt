package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneOffset
import java.time.LocalDate

internal const val BILLING_PAGE_SIZE=25
internal data class BillingHistory(val records:List<JsonObject>,val total:Int,val start:Int) {
    val hasNext get()=records.isNotEmpty() && start.toLong()+records.size<total
    fun next()=if(hasNext)start+records.size else start
    fun previous()=(start-BILLING_PAGE_SIZE).coerceAtLeast(0)
    fun range()=if(records.isEmpty())"0 / $total" else "${start+1}–${start+records.size} / $total"
}
internal data class BillingNodes(val rows:List<JsonObject>,val available:List<JsonObject>,val stats:JsonObject)
internal data class BillingSection<T>(val data:T?=null,val fault:Fault?=null)
internal data class BillingOverview(
    val providers:BillingSection<List<JsonObject>>,
    val nodes:BillingSection<BillingNodes>,
    val history:BillingSection<BillingHistory>
)

private fun JsonObject.uuidField(key:String):String=required(key).takeIf {uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT)
private fun JsonObject.billingCount(key:String):Int=(get(key) as? JsonPrimitive)?.takeUnless {it.isString}
    ?.intOrNull?.takeIf {it>=0} ?: throw Problem(Fault.FORMAT)
private fun JsonObject.billingAmount(key:String):BigDecimal=(get(key) as? JsonPrimitive)?.takeUnless {it.isString}
    ?.contentOrNull?.takeIf {it.length<=100}?.toBigDecimalOrNull()
    ?.takeIf {it.signum()>=0 && it.precision()<=40 && it.scale() in -40..40} ?: throw Problem(Fault.FORMAT)
internal fun billingMoney(value:JsonObject,key:String):String =
    "$"+value.billingAmount(key).setScale(2,RoundingMode.HALF_UP).toPlainString()

private fun JsonObject.billingDate(key:String):Instant=runCatching {Instant.parse(required(key))}.getOrElse {throw Problem(Fault.FORMAT)}
internal fun billingOverdue(value:String,today:LocalDate):Boolean =
    Instant.parse(value).atOffset(ZoneOffset.UTC).toLocalDate().isBefore(today)
private fun JsonObject.nullableString(key:String):String? {
    val p=getValueOrFault(key)
    if(p==JsonNull)return null
    return (p as? JsonPrimitive)?.takeIf {it.isString}?.content ?: throw Problem(Fault.FORMAT)
}
private fun JsonObject.providerRef() {
    uuidField("uuid");required("name")
}
private fun JsonObject.nodeRef() {
    uuidField("uuid");required("name");required("countryCode")
}
private fun JsonObject.billingRows(key:String,check:(JsonObject)->Unit):List<JsonObject> {
    val rows=getValueOrFault(key).arr().map {it.obj().also(check)}
    if(rows.map{it.uuidField("uuid")}.toSet().size!=rows.size)throw Problem(Fault.FORMAT)
    return rows
}
internal fun JsonObject.checkedProvider() {
    providerRef()
    nullableString("loginUrl");nullableString("faviconLink")
    child("billingHistory").billingAmount("totalAmount")
    child("billingHistory").billingCount("totalBills")
    billingDate("createdAt");billingDate("updatedAt")
    getValueOrFault("billingNodes").arr().forEach { value ->
        val row=value.obj();row.required("name")
        val details=row.getValueOrFault("details")
        if(details!=JsonNull) {details.obj().uuidField("nodeUuid");details.obj().required("countryCode")}
    }
}
private suspend fun <T> billingSection(read:suspend ()->T):BillingSection<T> = try {
    BillingSection(data=read())
} catch(e:Problem) {
    if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,Fault.SESSION_EXPIRED))throw e
    BillingSection(fault=e.fault)
}
internal suspend fun Gateway.billingProviders():List<JsonObject> {
    val result=get(BILLING_PROVIDERS).obj()
    return result.billingRows("providers"){it.checkedProvider()}.also {
        if(result.billingCount("total")!=it.size)throw Problem(Fault.FORMAT)
    }
}
internal suspend fun Gateway.billingNodes():BillingNodes {
    val result=get("infra-billing/nodes").obj()
    val rows=result.billingRows("billingNodes"){row->
        val nodeId=row.nullableString("nodeUuid")
        val name=row.nullableString("name")
        val providerId=row.uuidField("providerUuid")
        val provider=row.getValueOrFault("provider").obj()
        provider.providerRef()
        if(provider.text("uuid")!=providerId)throw Problem(Fault.FORMAT)
        val node=row.getValueOrFault("node")
        if(node!=JsonNull){
            node.obj().nodeRef()
            if(node.obj().text("uuid")!=nodeId)throw Problem(Fault.FORMAT)
        } else if(nodeId!=null || name.isNullOrBlank())throw Problem(Fault.FORMAT)
        row.billingDate("nextBillingAt")
        row.billingDate("createdAt");row.billingDate("updatedAt")
    }
    val available=result.billingRows("availableBillingNodes"){it.nodeRef()}
    val stats=result.getValueOrFault("stats").obj()
    stats.billingCount("upcomingNodesCount")
    stats.billingAmount("currentMonthPayments");stats.billingAmount("totalSpent")
    if(result.billingCount("totalBillingNodes")!=rows.size ||
        result.billingCount("totalAvailableBillingNodes")!=available.size)throw Problem(Fault.FORMAT)
    return BillingNodes(rows,available,stats)
}
internal suspend fun Gateway.billingHistory(start:Int):BillingHistory {
    require(start>=0)
    val result=get("infra-billing/history",mapOf("start" to start.toString(),"size" to BILLING_PAGE_SIZE.toString())).obj()
    val rows=result.billingRows("records"){row->
        val providerId=row.uuidField("providerUuid");val provider=row.getValueOrFault("provider").obj()
        provider.providerRef()
        if(provider.text("uuid")!=providerId)throw Problem(Fault.FORMAT)
        row.billingAmount("amount");row.billingDate("billedAt")
    }
    val total=result.billingCount("total")
    if(rows.size>BILLING_PAGE_SIZE || rows.isNotEmpty() && start.toLong()+rows.size>total)throw Problem(Fault.FORMAT)
    return BillingHistory(rows,total,start)
}
/** Each scoped endpoint can independently fail. */
internal suspend fun Gateway.billingOverview(start:Int=0):BillingOverview=coroutineScope {
    require(start>=0)
    val providers=async {billingSection {billingProviders()}}
    val nodes=async {billingSection {billingNodes()}}
    val history=async {billingSection {billingHistory(start)}}
    BillingOverview(providers.await(),nodes.await(),history.await())
}

private enum class BillingTab { NODES, PROVIDERS, HISTORY }
@Composable private fun BillingTab.label()=when(this) {
    BillingTab.NODES->tr("Ноды","Nodes")
    BillingTab.PROVIDERS->tr("Провайдеры","Providers")
    BillingTab.HISTORY->tr("История","History")
}
@Composable private fun BillingFault(fault:Fault,scope:String,m:PanelModel) {
    Panel {
        Notice(fault,if(fault==Fault.FORBIDDEN)null else m::reload)
        if(fault==Fault.FORBIDDEN)Small(tr("Требуется право ","Required scope ")+scope)
    }
}
@Composable internal fun InfraBilling(m:PanelModel,data:BillingOverview) {
    var tab by remember { mutableStateOf(BillingTab.NODES) }
    val state=rememberLazyListState()
    LaunchedEffect(tab){m.select(emptySet());state.scrollToItem(0)}
    val today=LocalDate.now(ZoneOffset.UTC)
    LazyColumn(Modifier.fillMaxSize().testTag("infra-billing"),state=state,
        contentPadding=screenPadding(top=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item { FocusPanel {
            SectionTitle(tr("Расходы на инфраструктуру","Infrastructure costs"))
            Small(tr("Учёт · суммы в USD, как в панели","Accounting · amounts in USD, as in the panel"))
            Small(tr("Учёт оплат, не платёжная система.","Payment accounting, not a payment system."))
            data.nodes.data?.let { nodes ->
                val overdue=nodes.rows.count {billingOverdue(it.text("nextBillingAt"),today)}
                Value(tr("Просрочено (UTC)","Overdue (UTC)"),overdue.toString())
                Value(tr("К оплате до конца месяца","Due this month"),nodes.stats.text("upcomingNodesCount"))
                Value(tr("Оплачено за месяц","Paid this month"),billingMoney(nodes.stats,"currentMonthPayments"))
                Value(tr("Всего расходов","Total spent"),billingMoney(nodes.stats,"totalSpent"))
            }
            data.nodes.fault?.let { fault ->
                Small(tr("Сводка недоступна","Summary unavailable"),color=palette.error)
                if(fault==Fault.FORBIDDEN)Small("infra-billing:list-billing-nodes")
            }
        } }
        item { Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            BillingTab.entries.forEach { value ->
                GlassFilterChip(tab==value,{tab=value},{Text(value.label(),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)},
                    modifier=Modifier.weight(1f).testTag("billing-tab-${value.name}"))
            }
        } }
        when(tab) {
            BillingTab.NODES->{
                data.nodes.fault?.let {fault->item {BillingFault(fault,"infra-billing:list-billing-nodes",m)}}
                data.nodes.data?.let {nodes->
                    item {
                        val chosen=nodes.rows.filter {it.text("uuid") in m.selected}
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                            Small(tr("В учёте","Tracked")+" · ${nodes.rows.size}    "+tr("Доступных","Available")+" · ${nodes.available.size}",Modifier.weight(1f))
                            val providers=data.providers.data.orEmpty()
                            CompactAction(Icons.Outlined.Add,tr("Добавить ноду в учёт","Add billing node"),"billing-node-create",
                                enabled=!m.busy && providers.isNotEmpty(),active=true){m.edit {createBillingNode(providers,nodes)}}
                            if(chosen.isNotEmpty())CompactMenu(Icons.Outlined.DateRange,tr("Выбрано","Selected")+" · "+chosen.size,"billing-node-bulk",chosen.size) {close->
                                MenuOption(tr("Изменить дату оплаты","Change billing date"),"billing-bulk-date"){close();m.edit {updateBillingDates(chosen)}}
                                MenuOption(tr("Снять выделение","Clear selection"),"billing-bulk-clear"){close();m.select(emptySet())}
                            }
                        }
                    }
                    if(nodes.rows.isEmpty())item {EmptyResults()}
                    items(nodes.rows,key={it.text("uuid")}) {row->
                        Panel(Modifier.testTag("billing-node"),selected=row.text("uuid") in m.selected) {
                            val node=row.child("node")
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(row.text("uuid") in m.selected,{m.toggle(row.text("uuid"))},
                                    modifier=Modifier.testTag("billing-node-select-"+row.text("uuid")))
                                Heading(billingNodeName(row),Modifier.weight(1f))
                                CompactMenu(Icons.Outlined.MoreVert,tr("Действия","Actions"),"billing-node-menu-"+row.text("uuid")){close->
                                    MenuOption(tr("Изменить дату","Change date"),"billing-node-date"){close();m.edit {updateBillingDates(listOf(row))}}
                                    MenuOption(tr("Убрать из учёта","Remove billing node"),"billing-node-remove",true){close();m.edit {removeBillingNode(row)}}
                                }
                            }
                            Small(row.child("provider").text("name")+node.text("countryCode").let {if(it.isBlank())"" else " · $it"})
                            Value(tr("Следующая оплата (UTC)","Next payment (UTC)"),Instant.parse(row.text("nextBillingAt")).atOffset(ZoneOffset.UTC).toLocalDate().toString())
                            if(billingOverdue(row.text("nextBillingAt"),today))Tag(tr("Просрочено","Overdue"),palette.error)
                        }
                    }
                }
            }
            BillingTab.PROVIDERS->{
                data.providers.fault?.let {fault->item {BillingFault(fault,"infra-billing:list-providers",m)}}
                data.providers.data?.let {rows->
                    item {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                            Small(tr("Провайдеров","Providers")+" · "+rows.size)
                            CompactAction(Icons.Outlined.Add,tr("Создать провайдера","Create provider"),"billing-provider-create",
                                enabled=!m.busy,active=true){m.edit {createBillingProvider()}}
                        }
                    }
                    if(rows.isEmpty())item {EmptyResults()}
                    items(rows,key={it.text("uuid")}){row->
                        Panel(Modifier.testTag("billing-provider")) {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Heading(row.text("name"),Modifier.weight(1f))
                                CompactMenu(Icons.Outlined.MoreVert,tr("Действия","Actions"),"billing-provider-menu-"+row.text("uuid")) {close->
                                    MenuOption(tr("Изменить","Edit"),"billing-provider-edit") {
                                        close();m.edit {editBillingProvider(billingProvider(row.required("uuid")))}
                                    }
                                    MenuOption(tr("Удалить","Delete"),"billing-provider-delete",true) {
                                        close();m.edit {removeBillingProvider(billingProvider(row.required("uuid")))}
                                    }
                                }
                            }
                            val history=row.child("billingHistory")
                            Value(tr("Расходы","Spent"),billingMoney(history,"totalAmount"))
                            Value(tr("Платежей","Payments"),history.text("totalBills"))
                            val attached=row.items("billingNodes")
                            Value(tr("Нод в учёте","Tracked nodes"),attached.size.toString())
                            attached.forEach { n -> Small(n.text("name")+n.child("details").text("countryCode").let {if(it.isBlank())"" else " · $it"}) }
                            row.text("loginUrl").takeIf {it.isNotBlank()}?.let {Value(tr("Адрес кабинета","Account URL"),it)}
                        }
                    }
                }
            }
            BillingTab.HISTORY->{
                data.history.fault?.let {fault->item {BillingFault(fault,"infra-billing:list-bill-records",m)}}
                data.history.data?.let {history->
                    item {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                            Small(tr("Записей","Records")+" · "+history.total)
                            val providers=data.providers.data.orEmpty()
                            CompactAction(Icons.Outlined.Add,tr("Добавить запись оплаты","Add payment record"),"billing-history-create",
                                enabled=!m.busy && providers.isNotEmpty(),active=true){m.edit {createBillingHistory(providers)}}
                        }
                    }
                    if(history.records.isEmpty())item {EmptyResults()}
                    items(history.records,key={it.text("uuid")}){row->
                        Panel(Modifier.testTag("billing-record")) {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Heading(row.child("provider").text("name"),Modifier.weight(1f))
                                CompactMenu(Icons.Outlined.MoreVert,tr("Действия","Actions"),"billing-history-menu-"+row.text("uuid")){close->
                                    MenuOption(tr("Удалить запись","Delete record"),"billing-history-remove",true){close();m.edit {removeBillingHistory(row,history.start)}}
                                }
                            }
                            Value(tr("Сумма","Amount"),billingMoney(row,"amount"))
                            Value(tr("Оплачено","Billed at"),date(row.text("billedAt"),true))
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                            OutlinedIconButton(onClick={m.billingHistoryPage(history.previous())},enabled=!m.busy && history.start>0,modifier=Modifier.testTag("billing-prev")) {
                                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft,tr("Предыдущая страница","Previous page"))
                            }
                            Small(history.range())
                            OutlinedIconButton(onClick={m.billingHistoryPage(history.next())},enabled=!m.busy && history.hasNext,modifier=Modifier.testTag("billing-next")) {
                                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,tr("Следующая страница","Next page"))
                            }
                        }
                    }
                }
            }
        }
    }
}
