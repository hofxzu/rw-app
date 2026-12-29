package dev.rw.console

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Limit nesting before the recursive decoder sees untrusted JSON (CVE-2026-135271).
internal const val JSON_NESTING_LIMIT=128
internal fun parseBoundedJson(text:String):JsonElement {
    val stack=CharArray(JSON_NESTING_LIMIT)
    var depth=0
    var quoted=false
    var escaped=false
    for(c in text) {
        if(quoted) {
            when {
                escaped -> escaped=false
                c=='\\' -> escaped=true
                c=='"' -> quoted=false
            }
            continue
        }
        when(c) {
            '"' -> quoted=true
            '{','[' -> {
                if(depth==stack.size)throw SerializationException("JSON nesting exceeds limit")
                stack[depth++]=c
            }
            '}',']' -> {
                if(depth==0 || stack[depth-1]!=(if(c=='}')'{' else '['))
                    throw SerializationException("Invalid JSON structure")
                depth--
            }
        }
    }
    if(quoted || depth!=0)throw SerializationException("Invalid JSON structure")
    return Json.parseToJsonElement(text)
}
