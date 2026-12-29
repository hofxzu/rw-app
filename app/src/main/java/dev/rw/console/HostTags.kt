package dev.rw.console

import kotlinx.serialization.json.JsonObject

internal const val NoHostTag="__no_tag__"

// Same tag selection and count semantics as the Remnawave dev panel's TagFilterBar.
internal fun hostTagCounts(rows:List<JsonObject>):Map<String,Int> {
    val counts=mutableMapOf<String,Int>()
    var untagged=0
    for(row in rows) {
        val tags=row.strings("tags").distinct()
        if(tags.isEmpty())untagged++ else tags.forEach {counts[it]=(counts[it] ?: 0)+1}
    }
    return linkedMapOf<String,Int>().apply {
        counts.keys.sortedWith(compareBy<String>{it.lowercase()}.thenBy{it}).forEach {put(it,counts.getValue(it))}
        if(untagged>0)put(NoHostTag,untagged)
    }
}
internal fun matchesHostTag(row:JsonObject,tag:String?):Boolean = when(tag) {
    null->true
    NoHostTag->row.strings("tags").isEmpty()
    else->tag in row.strings("tags")
}

// JS arrays in the panel's sortRecords compare by their comma-separated string.
internal fun sortHostTags(rows:List<JsonObject>,descending:Boolean):List<JsonObject> =
    if(descending)rows.sortedByDescending {it.strings("tags").joinToString(",")}
    else rows.sortedBy {it.strings("tags").joinToString(",")}
