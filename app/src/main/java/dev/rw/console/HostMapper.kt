package dev.rw.console

import kotlinx.serialization.json.*

/** The selected stable or dev HostMapperSchema, including semantic version-dependent paths. */
fun checkMapper(value:JsonElement,dev:Boolean) {
    fun invalid():Nothing=throw FieldError("mapper",Label(
        "Проверьте группу клиента, операцию, пути и условия Host Mapper.",
        "Check the client group, operation, paths and Host Mapper conditions."))
    fun valid(ok:Boolean) { if(!ok)invalid() }
    fun requireDev() { if(!dev)throw FieldError("mapper",Label("pick, when и \$self. доступны только в dev.","pick, when and \$self. are dev-only.")) }
    fun JsonElement?.path(max:Int=512)=this is JsonPrimitive && isString && content.length in 1..max
    fun JsonElement?.scalar()=this is JsonPrimitive && this!=JsonNull
    fun JsonElement?.array()=this as? JsonArray ?: invalid()
    fun JsonElement?.objectValue()=this as? JsonObject ?: invalid()
    fun condition(condition:JsonElement) {
        val checks=condition.objectValue()
        valid(checks.keys.all { it=="srrRule" || it=="match" })
        checks["srrRule"]?.array()?.let { names -> valid(names.isNotEmpty() && names.all {it.path(255)}) }
        checks["match"]?.array()?.let { matches ->
            valid(matches.size in 1..20)
            for(item in matches) {
                val fields=item.objectValue()
                valid(fields.size==2 && fields["path"].path())
                val key=fields.keys.single { it!="path" }
                val x=fields.getValue(key)
                valid(when(key) {
                    "in" -> x.array().let { it.isNotEmpty() && it.all { member->member.scalar() } }
                    "exists" -> x is JsonPrimitive && !x.isString && x.booleanOrNull!=null
                    "equals","contains" -> x.scalar()
                    else -> false
                })
            }
        }
    }
    for((target,items) in value.objectValue()) {
        valid(target in setOf("xrayJson","mihomo","base64","singbox"))
        for(item in items.array()) {
            val op=item.objectValue()
            valid(op["to"].path())
            op["when"]?.let { requireDev(); condition(it) }
            val extra=when(op.text("op")) {
                "copy" -> "from".also {valid(op[it].path()); if(op.text(it).startsWith("\$self."))requireDev()}
                "set" -> "value".also {valid(it in op && op[it]!=JsonNull)}
                "pick" -> "values".also {requireDev(); valid(op[it].array().let {list->list.size in 1..100 && JsonNull !in list})}
                "unset" -> null
                else -> invalid()
            }
            valid(op.keys.all { it in setOf("op","to","when") || it==extra })
        }
    }
}
