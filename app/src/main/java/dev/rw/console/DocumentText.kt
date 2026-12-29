package dev.rw.console

import kotlinx.serialization.json.*
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

object DocumentText {
    private fun load(text:String):Any {
        require(text.length<=1024*1024)
        val options=LoaderOptions().apply {
            isAllowDuplicateKeys=false
            allowRecursiveKeys=false
            maxAliasesForCollections=30
            nestingDepthLimit=64
            codePointLimit=1024*1024
        }
        val parsed=Yaml(SafeConstructor(options)).load<Any?>(text)
        require(parsed is Map<*,*> || parsed is List<*>)
        return parsed
    }
    fun yaml(text:String) { load(text) }
    fun json(text:String):JsonElement {
        load(text)
        return parseBoundedJson(text).also { require(it is JsonObject || it is JsonArray) }
    }
    /** Small, bounded line preview. Long credentials are never sent to logs or saved state. */
    fun changes(before:String,after:String):String {
        val a=before.lines()
        val b=after.lines()
        var start=0
        while(start<a.size && start<b.size && a[start]==b[start])start++
        var end=0
        while(end<a.size-start && end<b.size-start && a[a.lastIndex-end]==b[b.lastIndex-end])end++
        return buildString {
            fun part(sign:String,lines:List<String>) {
                for(i in start until minOf(lines.size-end,start+80))
                    appendLine("$sign ${i+1}  ${lines[i].take(300)}")
                if(lines.size-end-start>80) appendLine("…")
            }
            part("−",a)
            part("+",b)
        }
    }
}
