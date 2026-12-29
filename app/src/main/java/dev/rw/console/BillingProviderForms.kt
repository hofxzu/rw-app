package dev.rw.console

import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val BILLING_PROVIDERS="infra-billing/providers"
private val providerName=Field("name",Label("Название","Name"),required=true,min=2,max=30)
private val providerLinks=listOf(
    Field("faviconLink",Label("Ссылка на иконку","Icon URL"),nullable=true,
        hint=Label("Необязательно, HTTP(S)","Optional, HTTP(S)")),
    Field("loginUrl",Label("Адрес кабинета","Account URL"),nullable=true,
        hint=Label("Необязательно, HTTP(S)","Optional, HTTP(S)"))
)
internal fun validatedProviderBody(values:JsonObject,creating:Boolean):JsonObject {
    val result=linkedMapOf<String,JsonElement>()
    if(values.keys.any { it !in setOf("name","faviconLink","loginUrl") })throw Problem(Fault.FORMAT)
    if(creating || "name" in values) {
        val name=(values["name"] as? JsonPrimitive)?.takeIf {it.isString}?.content.orEmpty()
        if(name.length !in 2..30 || name.isBlank())throw FieldError("name",Label("От 2 до 30 символов","2–30 characters"))
        result["name"]=JsonPrimitive(name)
    }
    for(field in providerLinks) {
        val v=values[field.name] ?: continue
        if(v==JsonNull) {
            if(!creating)result[field.name]=JsonNull
            continue
        }
        val raw=(v as? JsonPrimitive)?.takeIf {it.isString}?.content.orEmpty()
        val url=raw.toHttpUrlOrNull()
        if(url==null || url.username.isNotEmpty() || url.password.isNotEmpty())
            throw FieldError(field.name,Label("HTTP(S)-адрес без логина и пароля","HTTP(S) URL without embedded credentials"))
        result[field.name]=JsonPrimitive(raw)
    }
    return JsonObject(result)
}
internal suspend fun Gateway.billingProvider(uuid:String):JsonObject {
    if(!uuidPattern.matches(uuid))throw Problem(Fault.FORMAT)
    val result=get("$BILLING_PROVIDERS/$uuid").obj()
    result.checkedProvider()
    if(result.text("uuid")!=uuid)throw Problem(Fault.FORMAT)
    return result
}
private val accountingWarning=Label("Изменяется только учёт инфраструктуры. Оплата не производится.",
    "This edits infrastructure accounting only. No payment is made.")
internal fun createBillingProvider()=ActionForm(
    Label("Создать провайдера","Create provider"),"",accountingWarning,listOf(providerName)+providerLinks,creating=true
) {values->Change("POST",BILLING_PROVIDERS,validatedProviderBody(values,true))}
internal fun editBillingProvider(row:JsonObject):ActionForm {
    row.checkedProvider()
    val uuid=row.required("uuid")
    return ActionForm(Label("Изменить провайдера","Edit provider"),row.required("name"),accountingWarning,
        listOf(providerName)+providerLinks,row,checkFresh={billingProvider(uuid)==row}) {values->
        Change("PATCH",BILLING_PROVIDERS,validatedProviderBody(values,false).withFields("uuid" to JsonPrimitive(uuid)))
    }
}
internal fun removeBillingProvider(row:JsonObject):ActionForm {
    row.checkedProvider()
    val uuid=row.required("uuid")
    val bills=row.child("billingHistory").required("totalBills")
    val nodes=row.items("billingNodes").size
    val warning=Label("Провайдер и его история ($bills записей) и учёт нод ($nodes) будут удалены безвозвратно. Связи с провайдером у рабочих нод будут сняты; сами ноды не удаляются.",
        "The provider, its payment history ($bills records), and billing node records ($nodes) will be permanently deleted. Linked nodes lose the provider assignment; the nodes themselves are not deleted.")
    return ActionForm(Label("Удалить провайдера","Delete provider"),row.required("name"),warning,
        checkFresh={billingProvider(uuid)==row}) {Change("DELETE","$BILLING_PROVIDERS/$uuid")}
}
