package dev.rw.console

import kotlinx.serialization.json.*
import java.time.Instant
import java.time.temporal.ChronoUnit

suspend fun Gateway.related(path:String,key:String?=null, label:String="name"):List<Option>? =
    try {
        val data=get(path)
        (if(key==null)data else data.obj().getValueOrFault(key)).arr().map { it.obj() }.options(label)
    } catch(e:Problem) {
        if(e.fault==Fault.FORBIDDEN)null else throw e
    }

val accessSettings=Label("Настройки доступа","Access settings")
val trafficSection=Label("Трафик и лимиты","Traffic and limits")
val daysLabel=Label("Количество дней","Number of days")
val userScopeWarning=Label("Действие применяется к указанным записям. Проверьте выбор и количество.",
    "This action applies to the specified records. Review the selection and count.")
val resetWarning=Label("Текущий счётчик трафика будет обнулён.","The current traffic counter will be reset.")
val revokeWarning=Label("Существующие ключи и ссылка на подписку перестанут работать.",
    "The old connection keys and subscription link will stop working.")
val deleteWarning=Label("Восстановить удалённые данные из приложения нельзя.","Deleted data cannot be recovered from this app.")
val resetOptions=listOf(
    Option("NO_RESET",Label("Без сброса","No reset")),
    Option("DAY",Label("Каждый день","Daily")),
    Option("WEEK",Label("Каждую неделю","Weekly")),
    Option("MONTH",Label("Каждый месяц","Monthly")),
    Option("MONTH_ROLLING",Label("Скользящий месяц","Rolling month"))
)
val userStatusOptions=listOf(Option("ACTIVE",Label("Активен","Active")),Option("DISABLED",Label("Отключён","Disabled")))
val usernameRule=Regex("[a-zA-Z0-9_-]{3,36}")
fun userName(u:JsonObject)="#"+u.required("id")+" · "+u.required("username")

fun userFields(create:Boolean,internal:List<Option>?,external:List<Option>?,bulk:Boolean=false,all:Boolean=false) = buildList {
    if(create) add(Field("username",Label("Юзернейм","Username"),required=true,pattern=usernameRule,
        hint=Label("3–36 символов A–Z, a–z, 0–9, _ или -. Имя нельзя изменить.",
            "3–36 characters A–Z, a–z, 0–9, _ or -. This name cannot be changed.")))
    if(bulk)add(Field("status",Label("Статус","Status"),Input.PICK,true,options=userStatusOptions))
    add(Field("expireAt",Label("Дата истечения","Expiration date"),Input.TIME,true,section=accessSettings,future=true))
    if(!bulk)add(Field("activeInternalSquads",Label("Внутренние сквады","Internal squads"),Input.MULTI,
        options=internal.orEmpty(),enabled=internal!=null))
    if(!all)add(Field("externalSquadUuid",Label("Внешний сквад","External squad"),Input.PICK,nullable=true,
        options=external.orEmpty(),enabled=external!=null))
    add(Field("trafficLimitBytes",Label("Лимит трафика","Traffic limit"),Input.GIB,true,min=0,
        hint=Label("0 — без ограничений","0 means unlimited"),section=trafficSection))
    add(Field("trafficLimitStrategy",Label("Стратегия сброса","Reset strategy"),Input.PICK,true,options=resetOptions))
    add(Field("hwidDeviceLimit",Label("Лимит устройств HWID","HWID device limit"),Input.NUMBER,nullable=!create,min=0,
        section=Label("Устройства и тег","Devices and tag"),hint=Label("Пусто — наследовать лимит, 0 — отключить.",
            "Leave empty to inherit the limit, or use 0 to disable.")))
    add(Field("tag",Label("Тег","Tag"),Input.TAG,nullable=true))
    add(Field("description",Label("Описание","Description"),Input.NOTE,nullable=bulk))
    add(Field("telegramId",Label("Telegram ID"),Input.NUMBER,nullable=true,section=Label("Контактные данные","Contact information")))
    add(Field("email",Label("Email"),Input.EMAIL,nullable=true))
}

fun userForm(original:JsonObject?,internal:List<Option>?,external:List<Option>?,now:Instant=Instant.now()):ActionForm {
    val create=original==null
    val values=original ?: buildJsonObject {
        put("expireAt",now.plus(1,ChronoUnit.DAYS).toString())
        put("trafficLimitStrategy","NO_RESET")
        put("trafficLimitBytes",0)
        put("activeInternalSquads",JsonArray(emptyList()))
    }
    val fields=userFields(create,internal,external)
    return ActionForm(
        if(create)Label("Создать пользователя","Create user")else Label("Изменить пользователя","Edit user"),
        original?.let { userName(it) }.orEmpty(),fields=fields,original=values,creating=create
    ) { patch ->
        if(original==null)Change("POST","users",patch.withFields("status" to JsonPrimitive("ACTIVE")),Screen.USER)
        else Change("PATCH","users",patch.withFields("id" to JsonPrimitive(original.number("id"))))
    }
}
suspend fun Gateway.userEditor(user:JsonObject?) = userForm(user,
    related("internal-squads","internalSquads"),related("external-squads","externalSquads"))

enum class AccountAction(val label:Label,val risk:Label?=null) {
    ENABLE(Label("Активировать","Enable")),
    DISABLE(Label("Отключить","Disable"),Label("Доступ будет закрыт.","Access will be disabled.")),
    RESET(Label("Сбросить трафик","Reset traffic"),resetWarning),
    REVOKE(Label("Переиздать подписку","Revoke subscription"),revokeWarning),
    PASSWORDS(Label("Сменить ключи","Rotate keys"),Label("Ссылка сохранится. Ключи перестанут работать.",
        "The link will stay the same. Existing keys will stop working.")),
    DELETE(Label("Удалить","Delete"),deleteWarning),
    EXTEND(Label("Продлить","Extend")),
    UPDATE(Label("Изменить поля","Update fields"),userScopeWarning),
    SQUADS(Label("Заменить сквады","Replace squads"),Label("У выбранных пользователей заменятся все внутренние сквады.",
        "All internal squad memberships will be replaced for the selected users."))
}
fun accountAction(user:JsonObject,action:AccountAction):ActionForm {
    val id=user.number("id").also { require(it>0) }
    val path="users/$id"
    val fields=if(action==AccountAction.EXTEND)listOf(Field("days",daysLabel,Input.NUMBER,true,min=1)) else emptyList()
    return ActionForm(action.label,userName(user),action.risk,fields,creating=true) { values ->
        when(action) {
            AccountAction.ENABLE -> Change("POST","$path/actions/enable")
            AccountAction.DISABLE -> Change("POST","$path/actions/disable")
            AccountAction.RESET -> Change("POST","$path/actions/reset-traffic")
            AccountAction.DELETE -> Change("DELETE",path,after=Screen.USERS)
            AccountAction.EXTEND -> Change("POST","$path/actions/extend",values)
            AccountAction.REVOKE,AccountAction.PASSWORDS -> Change("POST","$path/actions/revoke",
                buildJsonObject { put("revokeOnlyPasswords",action==AccountAction.PASSWORDS) })
            else -> error("Unsupported single action")
        }
    }
}

// Exact ID snapshots are bounded by the pinned bulk-delete contract (500).
internal suspend fun Gateway.statusDeleteSnapshot(status:String):Set<String>? {
    require(status in statuses)
    val ids=linkedSetOf<String>()
    var page=users(UserFilter(status=status))
    val total=page.total
    if(total>500)return null
    while(true) {
        if(page.total!=total || page.rows.any{it.text("status")!=status})throw Problem(Fault.STALE_FORM)
        for(row in page.rows)if(!ids.add(row.required("id")))throw Problem(Fault.STALE_FORM)
        if(ids.size>total)throw Problem(Fault.STALE_FORM)
        if(!page.hasNext)break
        page=users(UserFilter(status=status,start=page.nextOffset()))
    }
    if(ids.size!=total)throw Problem(Fault.STALE_FORM)
    return ids
}
suspend fun Gateway.bulkUsers(action:AccountAction,selection:Set<String>,all:Boolean=false,
                              status:String="",russian:Boolean=true):ActionForm {
    require(if(all) selection.isEmpty() else selection.isNotEmpty())
    if(all && action==AccountAction.DELETE)require(status in statuses)
    val snapshot=if(all && action==AccountAction.DELETE)statusDeleteSnapshot(status) else null
    val ids=if(snapshot!=null && snapshot.isNotEmpty())userIds(snapshot) else if(all)null else userIds(selection)
    val usersBody=buildJsonObject { if(ids!=null)put("userIds",ids) }
    val count:suspend Gateway.()->Int = { users(UserFilter(status=status)).total }
    val total=if(all) snapshot?.size ?: count() else selection.size
    if(total<1)throw Problem(Fault.MISSING)
    val label=if(all)Label("Вся база пользователей","All users").value(russian)+" · "+status
              else "ID · "+selection.joinToString()
    val fields=when(action) {
        AccountAction.UPDATE ->userFields(false,null,if(all)null else related("external-squads","externalSquads"),true,all)
        AccountAction.SQUADS -> {
            val squads=related("internal-squads","internalSquads") ?: throw Problem(Fault.FORBIDDEN)
            listOf(Field("activeInternalSquads",Label("Внутренние сквады","Internal squads"),
                Input.MULTI,true,options=squads,hint=Label("Пустой выбор снимет все назначения.","An empty selection removes all memberships.")))
        }
        AccountAction.EXTEND ->listOf(Field("extendDays",daysLabel,Input.NUMBER,true,min=1,max=if(all)null else 9999))
        else -> emptyList()
    }
    val warning=if(snapshot!=null)Label(
        "Удалятся подтверждённые ID пользователей с выбранным статусом. Требуется users:bulk-delete. Восстановление невозможно.",
        "The confirmed user IDs in the selected status will be deleted. Requires users:bulk-delete. This cannot be undone.")
        else if(all)Label((action.risk ?: userScopeWarning).ru+" Область динамическая: все записи, подходящие при выполнении.",
            (action.risk ?: userScopeWarning).en+" Scope is dynamic: all records matching at execution time.")
        else action.risk ?: userScopeWarning
    return ActionForm(action.label,label,warning,fields,
        creating=action!=AccountAction.UPDATE,count=total,bulk=action==AccountAction.UPDATE,
        checkCount=if(all && snapshot==null)count else null,
        checkFresh=if(snapshot!=null)({statusDeleteSnapshot(status)==snapshot})else null) { values ->
        val path="users/bulk/"+if(all)"all/" else ""
        when(action) {
            AccountAction.EXTEND -> Change("POST",path+"extend-expiration-date",JsonObject(usersBody+values))
            AccountAction.UPDATE -> Change("POST",path+"update",if(all)values else usersBody.withFields("fields" to values))
            AccountAction.RESET -> Change("POST",path+"reset-traffic",if(all)null else usersBody)
            AccountAction.DELETE -> if(all && snapshot==null) Change("POST","users/bulk/delete-by-status",
                buildJsonObject { put("status",status) }) else Change("POST","users/bulk/delete",usersBody)
            AccountAction.REVOKE -> { require(!all); Change("POST",path+"revoke-subscription",usersBody) }
            AccountAction.SQUADS -> { require(!all); Change("POST",path+"update-squads",JsonObject(usersBody+values)) }
            else -> error("Unsupported bulk action")
        }
    }
}
