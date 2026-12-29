package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogFreshnessTest {
    private val id="00000000-0000-4000-8000-000000000001"
    private val other="00000000-0000-4000-8000-000000000002"
    private fun row(uuid:String=id,position:Int=0,name:String="Custom",type:String="XRAY_JSON")=buildJsonObject{put("uuid",uuid);put("viewPosition",position);put("name",name);put("templateType",type)}
    @Test fun reorderChecksExactTemplateScope()=runTest {
        val first=row();val second=row(other,1);var rows=listOf(first,second,row("00000000-0000-4000-8000-000000000003",0,type="MIHOMO"))
        val api=object:Gateway{override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertEquals("GET",method);assertEquals("subscription-templates",path);return buildJsonObject{put("templates",JsonArray(rows))}
        }}
        val check=reorderForm("subscription-templates",listOf(first,second)).checkFresh!!
        assertTrue(check(api));rows=listOf(first,row(other,2));assertFalse(check(api));rows=listOf(first);assertFalse(check(api))
    }
    @Test fun deleteChecksDefaultAndSnapshot()=runTest {
        val before=row();var now=before
        val api=object:Gateway{override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertEquals("GET",method);assertEquals("subscription-templates/$id",path);return now
        }}
        assertFalse(canDeleteCatalogRecord(Area.TEMPLATE,row(name="Default")))
        assertFalse(canDeleteCatalogRecord(Area.PAGE,row(defaultPageId)))
        val check=deleteRecord(Area.TEMPLATE,before).checkFresh!!
        assertTrue(check(api));now=row(name="Default");assertFalse(check(api));now=row(name="Changed");assertFalse(check(api))
    }
}
