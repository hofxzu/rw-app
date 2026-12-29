package dev.rw.console

import kotlinx.serialization.json.*

/** Forecast of the pinned server's v1 schema and cleanLocalizedTexts. Never used to build the request. */
class PageNormalization(val result:JsonObject,val removed:List<String>,val trimmed:List<String>) {
    fun warning():Label {
        if(removed.isEmpty() && trimmed.isEmpty())return subscriptionWarning
        fun message(ru:Boolean)=buildString {
            append(subscriptionWarning.value(ru))
            append(if(ru)"\nПри сохранении сервер также изменит следующие поля." else "\nThe server will also change these fields on save.")
            if(removed.isNotEmpty())append((if(ru)"\nУдалит " else "\nRemove ")+removed.joinToString())
            if(trimmed.isNotEmpty())append((if(ru)"\nУберёт крайние пробелы в " else "\nTrim whitespace in ")+trimmed.joinToString())
        }
        return Label(message(true),message(false))
    }
}

fun pageNormalization(config:JsonObject):PageNormalization {
    val locales=config.strings("locales")
    val removed=mutableListOf<String>()
    val trimmed=mutableListOf<String>()
    fun normalized(item:JsonElement,path:String):JsonElement {
        if(item is JsonArray)return JsonArray(item.mapIndexed {i,value->normalized(value,"$path[$i]")})
        if(item !is JsonObject)return item
        val translations=item.keys.any {it.length==2} && item.values.all {it is JsonPrimitive && it.isString}
        return buildJsonObject {
            for((key,value) in item) {
                val field="$path.$key"
                if(path=="baseTranslations" && key !in translationLabels) {
                    removed.add(field)
                } else if(translations) {
                    val raw=value.jsonPrimitive.content
                    if(key !in locales || raw.isBlank()) removed.add(field)
                    else {
                        if(raw!=raw.trim())trimmed.add(field)
                        put(key,raw.trim())
                    }
                } else put(key,normalized(value,field))
            }
        }
    }
    val result=config.toMutableMap()
    for(key in listOf("baseTranslations","platforms"))config[key]?.let {result[key]=normalized(it,key)}
    return PageNormalization(JsonObject(result),removed,trimmed)
}
