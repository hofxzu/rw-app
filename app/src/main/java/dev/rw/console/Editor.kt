package dev.rw.console

import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

data class Label(val ru:String, val en:String=ru) {
    fun value(russian:Boolean) = if(russian)ru else en
}
data class Option(val id:String,val name:Label=Label(id),val parent:String?=null,val port:String?=null)
enum class Input {
    TEXT, NOTE, NUMBER, DECIMAL, SWITCH, PICK, MULTI, TIME, DATE, GIB, TAG, TAGS, EMAIL, SECRET, JSON, YAML, IPS, ORDER, LINES, HEADERS
}
val localMinutes: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)
fun minuteString(value:Instant,zone:ZoneId=ZoneId.systemDefault())=localMinutes.format(value.atZone(zone))
enum class TrafficUnit {
    KiB, MiB, GiB, TiB, PiB;
    val factor: BigDecimal get() = BigDecimal(1L shl ((ordinal+1)*10))
    fun format(bytes:BigDecimal)=bytes.divide(factor).stripTrailingZeros().toPlainString()+" "+name
    companion object {
        fun from(value:String)=entries.find { value.endsWith(" "+it.name) } ?: GiB
        fun best(bytes:BigDecimal)=when {
            bytes.signum()==0 -> GiB
            else -> entries.lastOrNull { bytes>=it.factor } ?: KiB
        }
    }
}
private val invalidInput=Label("Проверьте значение","Check the value")
private val emailPattern=Regex("""^(?!\.)(?!.*\.\.)[A-Za-z0-9_'+.-]*[A-Za-z0-9_+-]@(?:[A-Za-z0-9][A-Za-z0-9-]*\.)+[A-Za-z]{2,}$""")
private val tagPattern=Regex("[A-Z0-9_]{1,16}")
class FieldError(val field:String,val reason:Label):Exception(field)
internal fun Field.needsSecureWindow()=sensitive || type in setOf(Input.SECRET,Input.JSON,Input.YAML,Input.HEADERS)
data class Field(
    val name:String,
    val label:Label,
    val type:Input=Input.TEXT,
    val required:Boolean=false,
    val nullable:Boolean=false,
    val min:Long?=null,
    val max:Long?=null,
    val pattern:Regex?=null,
    val hint:Label?=null,
    val options:List<Option> = emptyList(),
    val section:Label?=null,
    val enabled:Boolean=true,
    val whenSet:Pair<String,String>?=null,
    val future:Boolean=false,
    val parent:String?=null,
    val readOnly:Boolean=false,
    val sensitive:Boolean=false
) {
    fun format(value:JsonElement?):String {
        if(value==null || value==JsonNull) return ""
        val str=(value as? JsonPrimitive)?.content.orEmpty()
        return when(type) {
            Input.MULTI,Input.ORDER,Input.TAGS -> value.arr().joinToString(", ") {
                if(it is JsonObject) it.required("uuid") else it.jsonPrimitive.content
            }
            Input.TIME -> minuteString(Instant.parse(str))
            Input.DATE -> Instant.parse(str).atOffset(ZoneOffset.UTC).toLocalDate().toString()
            Input.GIB -> BigDecimal(str).let { TrafficUnit.best(it).format(it) }
            Input.LINES -> value.arr().joinToString("\n") {it.jsonPrimitive.content}
            Input.HEADERS -> JsonArray(value.obj().map { (k,v)->buildJsonObject { put("key",k);put("value",v) } }).toString()
            Input.IPS -> value.toString()
            Input.JSON -> jsonPretty.encodeToString(JsonElement.serializer(),value)
            else -> str
        }
    }
    fun labelFor(raw:String,russian:Boolean):String {
        if(sensitive || type==Input.SECRET) return if(raw.isBlank()) "—" else "••••••"
        if(raw.isBlank()) return "—"
        fun option(s:String) = options.firstOrNull { it.id==s }?.name?.value(russian) ?: s
        return when(type) {
            Input.SWITCH -> if(raw=="true") Label("Да","Yes").value(russian) else Label("Нет","No").value(russian)
            Input.MULTI,Input.ORDER -> splitValues(raw).joinToString { option(it) }
            Input.PICK -> option(raw)
            else -> raw
        }
    }
    fun parse(raw:String, now:Instant=Instant.now(),zone:ZoneId=ZoneId.systemDefault()):JsonElement {
        fun invalid(reason:Label=invalidInput):Nothing = throw FieldError(name,reason)
        if(raw.isBlank()) {
            if(min!=null && min>0 && type in setOf(Input.MULTI,Input.ORDER,Input.TAGS))invalid(Label("Выберите хотя бы один вариант","Choose at least one item"))
            if(required && type !in setOf(Input.MULTI,Input.ORDER,Input.TAGS)) invalid(Label("Обязательное поле","Required field"))
            if(nullable) return JsonNull
            if(type in setOf(Input.MULTI,Input.ORDER,Input.TAGS)) return JsonArray(emptyList())
            if(type==Input.LINES)return JsonArray(emptyList())
            if(type==Input.HEADERS)return JsonObject(emptyMap())
            if(type in setOf(Input.TEXT,Input.NOTE,Input.SECRET)) return JsonPrimitive("")
            invalid()
        }
        fun bounds(number:BigDecimal) {
            if(min!=null && number<BigDecimal(min)) invalid(Label("Минимум · $min","Minimum · $min"))
            if(max!=null && number>BigDecimal(max)) invalid(Label("Максимум · $max","Maximum · $max"))
        }
        val value=if(type in setOf(Input.NOTE,Input.SECRET)) raw else raw.trim()
        if(pattern!=null && !pattern.matches(value)) invalid(hint ?: invalidInput)
        return when(type) {
            Input.NUMBER,Input.DECIMAL,Input.GIB -> {
                val unit=TrafficUnit.from(value)
                val digits=if(type==Input.GIB)value.removeSuffix(" "+unit.name) else value
                if (!Regex(if(type==Input.NUMBER) "-?[0-9]{1,16}" else """-?[0-9]{1,16}(?:[.,][0-9]{1,50})?""").matches(digits))
                    invalid(Label("Введите число в допустимом диапазоне","Enter a number in the allowed range"))
                val amount=digits.replace(',','.').toBigDecimal()
                if(type==Input.GIB && amount.signum()<0)invalid()
                val number=if(type==Input.GIB) amount.multiply(unit.factor).setScale(0,RoundingMode.HALF_UP) else amount
                bounds(number)
                if(number.abs()>BigDecimal(9007199254740991L)) invalid()
                if(type==Input.DECIMAL) JsonPrimitive(number) else JsonPrimitive(number.toLong())
            }
            Input.SWITCH -> JsonPrimitive(value.toBooleanStrictOrNull() ?: invalid())
            Input.PICK -> {
                if(options.none {it.id==value}) invalid()
                JsonPrimitive(value)
            }
            Input.MULTI, Input.ORDER, Input.TAGS -> {
                val ids=splitValues(value)
                bounds(ids.size.toBigDecimal())
                if(type in setOf(Input.MULTI,Input.ORDER) && ids.any { s->options.none { it.id==s } }) invalid()
                if(type==Input.TAGS && ids.any { !Regex("[A-Z0-9_:]{1,36}").matches(it) }) invalid(hint?:invalidInput)
                JsonArray(ids.map { JsonPrimitive(it) })
            }
            Input.TIME -> {
                val time=runCatching { LocalDateTime.parse(value,localMinutes) }.getOrNull()
                    ?: invalid(Label("Формат ГГГГ-ММ-ДД ЧЧ:ММ","Use YYYY-MM-DD HH:mm"))
                if(zone.rules.getValidOffsets(time).isEmpty())invalid()
                val instant=time.atZone(zone).toInstant()
                if(future && instant<=now)invalid(Label("Укажите будущее время","Choose a time in the future"))
                JsonPrimitive(instant.toString())
            }
            Input.DATE -> {
                val day=runCatching { LocalDate.parse(value,DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()
                    ?: invalid(Label("Формат ГГГГ-ММ-ДД","Use YYYY-MM-DD"))
                if(day.year !in 1..9999)invalid()
                JsonPrimitive(day.atStartOfDay(ZoneOffset.UTC).toInstant().toString())
            }
            Input.EMAIL -> if(emailPattern.matches(value))JsonPrimitive(value) else invalid(Label("Проверьте email","Check the email address"))
            Input.TAG -> if(tagPattern.matches(value)) JsonPrimitive(value) else invalid(Label("От 1 до 16 символов A–Z, 0–9 или _","Use 1–16 characters A–Z, 0–9 or _"))
            Input.LINES -> jsonIds(raw.lines().filter { it.isNotBlank() })
            Input.HEADERS -> if(name=="customResponseHeaders")checkedGlobalHeaders(value)else checkedHeaders(name,value)
            Input.IPS -> checkedIps(value)
            Input.JSON -> runCatching { DocumentText.json(value) }.getOrElse { invalid(Label("Проверьте синтаксис JSON и ключи","Check JSON syntax and keys")) }
            Input.YAML -> runCatching { DocumentText.yaml(raw);JsonPrimitive(raw) }.getOrElse { invalid(Label("Проверьте YAML и ключи","Check YAML syntax and keys")) }
            else -> {
                bounds(value.length.toBigDecimal())
                JsonPrimitive(value)
            }
        }
    }
}
fun splitValues(value:String)=value.split(',').map(String::trim).filter(String::isNotEmpty).distinct()
val jsonPretty = Json { prettyPrint=true }

/** The only mutation type UI forms can submit. Neither path nor verb comes from text input. */
data class Change(
    val method:String, val path:String, val body:JsonObject?=null,
    val after:Screen?=null, val targetKey:String?=null,
    val query:Map<String,String> = emptyMap()
) {
    init { require(method in setOf("POST","PATCH","DELETE","PUT")) }
    // These pinned operations return HTTP 202. The subsequent GET may still show the previous state.
    val queued get()=path in setOf("users/bulk/delete-by-status","users/bulk/revoke-subscription","users/bulk/reset-traffic",
        "users/bulk/update","users/bulk/all/update","users/bulk/all/reset-traffic","users/bulk/all/extend-expiration-date",
        "snippets/actions/sync","nodes/actions/restart-all","node-plugins/shared-lists/actions/sync","node-plugins/actions/sync",
        "node-plugins/executor","connections/drop") ||
        (path.startsWith("nodes/") && path.endsWith("/actions/restart")) ||
        (path.substringBefore('/') in setOf("internal-squads","external-squads") && path.contains("/bulk-actions/"))
    suspend fun send(api:Gateway) = api.exchange(method,path,query,body)
}
class ActionForm(
    val title:Label,
    val target:String,
    val warning:Label?=null,
    val fields:List<Field> = emptyList(),
    val original:JsonObject=JsonObject(emptyMap()),
    val creating:Boolean=false,
    val count:Int=1,
    val bulk:Boolean=false,
    val checkCount:(suspend Gateway.()->Int)?=null,
    val checkFresh:(suspend Gateway.()->Boolean)?=null,
    val change:(JsonObject)->Change
) {
    val initial:Map<String,String> = fields.associate { it.name to it.format(original[it.name]) }
    init { require(count>0 && fields.size==initial.size) }
    // Retained by PanelModel only: never serialize values, reviews, or checks into a Bundle.
    private val draftState=lazy { FormDraft(this) }
    internal val draft get()=draftState.value
    internal fun clearDraft():Boolean = draftState.isInitialized() && draft.clear()
    fun visible(field:Field,values:Map<String,String>) = field.whenSet?.let { (key,value) ->
        values[key]==value
    } ?: true
    fun prepare(values:Map<String,String>,selected:Set<String> = emptySet()):Review {
        val changed=linkedMapOf<String,JsonElement>()
        val diff=mutableListOf<Edited>()
        fields.forEach { f ->
            if(!f.enabled || !visible(f,values)) return@forEach
            val before=initial.getValue(f.name)
            val value=if(f.readOnly)before else values.getValue(f.name)
            if(bulk && f.name !in selected) return@forEach
            if(!creating && !bulk && value==before) return@forEach
            if(creating && value.isBlank() && !f.required && f.name !in original) return@forEach
            val parsed=f.parse(value)
            if(f.parent!=null && splitValues(value).any { id -> f.options.none { it.id==id && it.parent==values[f.parent] } })
                throw FieldError(f.name,Label("Проверьте связанный профиль","Check the linked profile"))
            if(!creating && !bulk && parsed==original[f.name]) return@forEach
            diff+=Edited(f,before,value)
            changed[f.name]=parsed
        }
        if(fields.isNotEmpty() && diff.isEmpty()) throw FieldError("", Label("Нет изменений","No changes"))
        return Review(diff,change(JsonObject(changed)))
    }
}
class Edited(val field: Field, val before:String, val after:String)
class Review(val fields:List<Edited>, val request:Change)

fun JsonObject.withFields(vararg entries:Pair<String,JsonElement>)=JsonObject(this+entries)
fun JsonObject.keep(vararg names:String)=JsonObject(filterKeys { it in names })
fun JsonObject.exclude(vararg names:String)=JsonObject(filterKeys { it !in names })
fun List<JsonObject>.options(name:String="name",key:String="uuid")=map { Option(it.required(key),Label(it.required(name))) }
fun options(values:List<String>) = values.map { Option(it) }
fun jsonIds(ids:Collection<String>) = JsonArray(ids.map { JsonPrimitive(it) })
fun userIds(ids:Collection<String>):JsonArray {
    require(ids.size in 1..500 && ids.size==ids.toSet().size)
    return JsonArray(ids.map { JsonPrimitive(it.toLong().also { n->require(n>0) }) })
}
