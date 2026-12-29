package dev.rw.console

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BoundedJsonTest {
    @Test fun permitsNormalJsonAndQuotedBrackets() {
        val text=buildJsonObject {
            put("nested",buildJsonArray {add(buildJsonObject {put("value",1)})})
            put("string","[".repeat(JSON_NESTING_LIMIT+200)+"\\\"}]]")
        }.toString()
        assertEquals(Json.parseToJsonElement(text),parseBoundedJson(text))
    }
    @Test fun boundsArraysObjectsAndMixedNestingBeforeDecode() {
        fun deep(n:Int,open:String,close:String)=open.repeat(n)+"0"+close.repeat(n)
        assertEquals(Json.parseToJsonElement(deep(JSON_NESTING_LIMIT,"[","]")),parseBoundedJson(deep(JSON_NESTING_LIMIT,"[","]")))
        for(text in listOf(deep(JSON_NESTING_LIMIT+1,"[","]"),
            "{\"a\":".repeat(4096)+"0"+"}".repeat(4096),
            "{\"a\":[".repeat(JSON_NESTING_LIMIT)+"0"+"]}".repeat(JSON_NESTING_LIMIT))) {
            try {parseBoundedJson(text);fail("Expected bounded rejection")}
            catch(e:SerializationException) {assertEquals("JSON nesting exceeds limit",e.message)}
        }
    }
    @Test fun malformedStructureRejected() {
        for(text in listOf("[}","[","{\"a\":\"unfinished")) {
            try {parseBoundedJson(text);fail("Expected rejection")}
            catch(e:SerializationException) {assertEquals("Invalid JSON structure",e.message)}
        }
    }
}
