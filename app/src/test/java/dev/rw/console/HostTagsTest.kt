package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HostTagsTest {
    private fun host(vararg tags:String)=buildJsonObject {put("tags",JsonArray(tags.map(::JsonPrimitive)))}
    @Test fun exactTagsMultiTagCountsAndUntagged() {
        val a=host("MOBILE","EDGE");val b=host("EDGE");val c=host();val d=JsonObject(emptyMap())
        val rows=listOf(a,b,c,d)
        assertEquals(linkedMapOf("EDGE" to 2,"MOBILE" to 1,NoHostTag to 2),hostTagCounts(rows))
        assertEquals(listOf(a,b),rows.filter {matchesHostTag(it,"EDGE")})
        assertEquals(listOf(c,d),rows.filter {matchesHostTag(it,NoHostTag)})
        assertEquals(rows,rows.filter {matchesHostTag(it,null)})
        assertFalse(matchesHostTag(a,"ED"))
        assertFalse(matchesHostTag(a,"edge"))
    }
    @Test fun sortMatchesPanelArrayComparisonAndKeepsTies() {
        val a=host("EDGE");val b=host("MOBILE");val c=host();val d=host("EDGE","MOBILE");val e=host("EDGE")
        val rows=listOf(b,a,d,c,e)
        assertEquals(listOf(c,a,e,d,b),sortHostTags(rows,false))
        assertEquals(listOf(b,d,a,e,c),sortHostTags(rows,true))
        assertEquals(listOf(b,a,d,c,e),rows)
    }
}
