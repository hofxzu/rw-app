package dev.rw.console

import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal const val BILLING_NODES="infra-billing/nodes"
internal const val BILLING_HISTORY="infra-billing/history"
private val billingInfo=Label("Изменяется только учёт. Оплата не производится.","Only accounting changes. No payment is made.")
private val paymentDate=Field("nextBillingAt",Label("Следующая оплата (UTC)","Next payment (UTC)"),Input.DATE,required=true)
private fun providerField(providers:List<JsonObject>)=Field("providerUuid",Label("Провайдер","Provider"),Input.PICK,required=true,options=providers.options())
private fun providerIdentity(rows:List<JsonObject>)=rows.associate {it.required("uuid") to it.required("name")}
internal fun billingNodeName(row:JsonObject)=row.child("node").text("name").ifBlank {row.required("name")}
private fun billingToday()=JsonPrimitive(LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant().toString())
private fun billingId(value:JsonObject,name:String):String=value.required(name).takeIf {uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT)
private fun billingIsoDay(value:JsonObject,name:String):String {
    val date=runCatching {Instant.parse(value.required(name))}.getOrElse {throw Problem(Fault.FORMAT)}
    if(date!=date.atOffset(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant())throw Problem(Fault.FORMAT)
    return date.toString()
}
internal fun createBillingNode(providers:List<JsonObject>,nodes:BillingNodes):ActionForm {
    if(providers.isEmpty())throw Problem(Fault.VALIDATION)
    val mode=Field("mode",Label("Тип записи","Record type"),Input.PICK,required=true,
        options=(if(nodes.available.isNotEmpty())listOf(Option("node",Label("Существующая нода","Existing node")))else emptyList())+
            Option("name",Label("Отдельная запись","Standalone record")))
    val fields=listOf(providerField(providers),mode,
        Field("nodeUuid",Label("Нода","Node"),Input.PICK,required=true,options=nodes.available.options(),whenSet="mode" to "node"),
        Field("name",Label("Название","Name"),required=true,min=1,max=255,whenSet="mode" to "name"),paymentDate)
    return ActionForm(Label("Добавить ноду в учёт","Add billing node"),"",billingInfo,fields,
        buildJsonObject {put("mode",if(nodes.available.isEmpty())"name" else "node");put("nextBillingAt",billingToday())},
        creating=true,checkFresh={
            providerIdentity(billingProviders())==providerIdentity(providers) &&
                billingNodes().available==nodes.available
        }) {value->
        val linked=value.required("mode")=="node"
        val providerId=billingId(value,"providerUuid")
        val body=buildJsonObject {
            put("providerUuid",providerId)
            put("nodeUuid",if(linked)JsonPrimitive(billingId(value,"nodeUuid"))else JsonNull)
            put("name",if(linked)JsonNull else JsonPrimitive(value.required("name")))
            put("nextBillingAt",billingIsoDay(value,"nextBillingAt"))
        }
        Change("POST",BILLING_NODES,body)
    }
}
private fun freshBillingRows(rows:List<JsonObject>):suspend Gateway.()->Boolean = {
    val actual=billingNodes().rows.associateBy {it.required("uuid")}
    rows.all {actual[it.required("uuid")]==it}
}
internal fun updateBillingDates(rows:List<JsonObject>):ActionForm {
    require(rows.size in 1..500 && rows.distinctBy {billingId(it,"uuid")}.size==rows.size)
    val target=if(rows.size==1)billingNodeName(rows.single())
        else rows.take(4).joinToString(", ",transform=::billingNodeName)+(if(rows.size>4)" …"else "")
    return ActionForm(Label("Изменить дату оплаты","Change billing date"),target,billingInfo,listOf(paymentDate),
        if(rows.size==1)rows.single().keep("nextBillingAt")else JsonObject(emptyMap()),
        count=rows.size,checkFresh=freshBillingRows(rows)) {value->
        Change("PATCH",BILLING_NODES,buildJsonObject {
            put("uuids",jsonIds(rows.map {billingId(it,"uuid")}))
            put("nextBillingAt",billingIsoDay(value,"nextBillingAt"))
        })
    }
}
internal fun removeBillingNode(row:JsonObject)=ActionForm(Label("Убрать из учёта","Remove billing node"),
    billingNodeName(row),Label("Удаляется только запись о дате оплаты. Сама нода и история платежей сохранятся.",
        "Only the billing date record is deleted. The actual node and payment history are preserved."),
    checkFresh=freshBillingRows(listOf(row))) {Change("DELETE","$BILLING_NODES/${billingId(row,"uuid")}")}
internal fun createBillingHistory(providers:List<JsonObject>):ActionForm {
    require(providers.isNotEmpty())
    val fields=listOf(providerField(providers),Field("amount",Label("Сумма, USD","Amount, USD"),Input.DECIMAL,required=true,min=0),
        Field("billedAt",Label("Дата оплаты (UTC)","Payment date (UTC)"),Input.DATE,required=true))
    return ActionForm(Label("Добавить запись оплаты","Add payment record"),"",billingInfo,fields,
        buildJsonObject {put("billedAt",billingToday())},creating=true,checkFresh={providerIdentity(billingProviders())==providerIdentity(providers)}) {v->
        Change("POST",BILLING_HISTORY,buildJsonObject {
            put("providerUuid",billingId(v,"providerUuid"));put("amount",v.getValueOrFault("amount"))
            put("billedAt",billingIsoDay(v,"billedAt"))
        })
    }
}
internal fun removeBillingHistory(row:JsonObject,start:Int)=ActionForm(Label("Удалить запись оплаты","Delete payment record"),
    row.child("provider").required("name")+" · "+billingMoney(row,"amount"),
    Label("Запись учёта будет удалена; это не возврат средств.","Accounting record will be deleted; no refund is made."),
    checkFresh={billingHistory(start).records.any {it==row}}) {
    Change("DELETE","$BILLING_HISTORY/${billingId(row,"uuid")}")
}
