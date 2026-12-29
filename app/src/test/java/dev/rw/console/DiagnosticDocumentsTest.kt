package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DiagnosticDocumentsTest {
    private val id="00000000-0000-4000-8000-000000000001"
    @Test fun exactReadRoutesAndConfiguration()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertNull(body);assertTrue(query.isEmpty());calls+=path
                return if(path==systemConfigPath)demoSystemConfiguration() else buildJsonObject{put("uuid",id);put("config",buildJsonObject{put("fixture",true)})}
            }
        }
        assertEquals(JsonPrimitive(true),api.computedProfile(id).data!!["fixture"])
        assertEquals("demo.invalid",api.systemConfiguration().data!!.child("misc").text("subPublicDomain"))
        assertEquals(listOf("config-profiles/$id/computed-config",systemConfigPath),calls)
    }
    @Test fun rejectMismatchedIdentityAndMalformedConfig() {
        val row=buildJsonObject{put("uuid","00000000-0000-4000-8000-000000000002");put("config",buildJsonObject{})}
        assertEquals(Fault.FORMAT,(runCatching{checkedComputedProfile(row,id)}.exceptionOrNull() as Problem).fault)
        assertEquals(Fault.FORMAT,(runCatching{computedProfilePath("../bad")}.exceptionOrNull() as Problem).fault)
        val fixture=demoSystemConfiguration();val invalid=JsonObject(fixture+("service" to JsonObject(fixture.child("service")+("disableSrhRecords" to JsonPrimitive("false")))))
        assertEquals(Fault.FORMAT,(runCatching{checkedSystemConfiguration(invalid)}.exceptionOrNull() as Problem).fault)
    }
    @Test fun configurationDropsUnexpectedFields() {
        val input=JsonObject(demoSystemConfiguration()+ ("unexpected" to JsonPrimitive("fixture")))
        assertFalse(checkedSystemConfiguration(input).containsKey("unexpected"))
    }
}
