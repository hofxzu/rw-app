package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NodeTest {
    private val node=buildJsonObject {
        put("uuid","fixture-id")
        put("name","Fixture")
        put("configProfile",buildJsonObject {
            put("activeConfigProfileUuid","profile")
            put("activeInbounds",buildJsonArray { add(buildJsonObject { put("uuid","inbound") }) })
        })
    }
    @Test fun noteNeverOverwritesProfile() {
        val change=buildNodeChange(node,buildJsonObject { put("note","edited") })
        assertEquals("PATCH",change.method)
        assertEquals(setOf("uuid","note"),change.body!!.keys)
        assertEquals("fixture-id",change.body.text("uuid"))
    }
    @Test fun relatedProfileAndInboundsTravelTogether() {
        val inbound=buildNodeChange(node,buildJsonObject { put("activeInbounds",jsonIds(listOf("other"))) })
        val first=inbound.body!!.child("configProfile")
        assertEquals("profile",first.text("activeConfigProfileUuid"))
        assertEquals(jsonIds(listOf("other")),first["activeInbounds"])
        val profile=buildNodeChange(node,buildJsonObject { put("activeConfigProfileUuid","new") })
        assertEquals(JsonArray(emptyList()),profile.body!!.child("configProfile")["activeInbounds"])
    }
    @Test fun editFieldConstraints() {
        val fields=nodeFields(false,false,null,null,null,null).associateBy { it.name }
        for((name,value) in mapOf("port" to "65536","trafficResetDay" to "32","notifyPercent" to "101",
            "consumptionMultiplier" to "1.11","proxyUrl" to "http://example.invalid","name" to "Hi",
            "tags" to "TOO MANY SPACES","note" to "x".repeat(256),"countryCode" to "USA")) {
            assertThrows(FieldError::class.java){fields.getValue(name).parse(value)}
        }
        assertEquals(2,fields.getValue("tags").parse("EDGE:FI, TEST_1").arr().size)
        assertEquals(JsonNull,fields.getValue("proxyUrl").parse(""))
        assertTrue(fields.getValue("proxyUrl").sensitive)
    }
    @Test fun ipFieldsRequireRealAddressSyntaxAndKnownStatus() {
        fun ips(ip:String,state:String="MANAGEMENT")=checkedIps("""[{"ip":"$ip","status":"$state"}]""")
        assertEquals(1,ips("192.0.2.1").size)
        assertEquals(1,ips("2001:db8::1").size)
        for(value in listOf("test.invalid","foo:88","256.0.2.1","127.1","0.0.0.01"))
            assertThrows(FieldError::class.java){ips(value)}
        assertThrows(FieldError::class.java){ips("192.0.2.1","WRONG")}
    }
    @Test fun restartAndBulkUseDifferentBodies() {
        val restart=nodeAction(listOf(node),NodeAction.RESTART)
        assertEquals(JsonPrimitive(false),restart.prepare(restart.initial).request.body!!["forceRestart"])
        val bulk=nodeAction(listOf(node),NodeAction.RESTART,bulk=true)
        val operation=bulk.prepare(bulk.initial).request
        assertEquals("nodes/bulk-actions",operation.path)
        assertEquals("RESTART",operation.body!!.text("action"))
        assertEquals(1,operation.body["uuids"]!!.arr().size)
    }

    @Test fun demoNodeChangesStayInMemory()=kotlinx.coroutines.runBlocking {
        val source=java.io.File("src/main/assets/demo.json").readText()
        val demo=DemoGateway(source)
        val form=demo.nodeForm()
        val profile=form.fields.single { it.name=="activeConfigProfileUuid" }.options.first()
        val created=form.prepare(form.initial+mapOf("name" to "Test node","address" to "192.0.2.42",
            "activeConfigProfileUuid" to profile.id)).request.send(demo).obj().checkedNode()
        val edit=demo.nodeForm(created)
        val changed=edit.prepare(edit.initial+("note" to "Test note")).request.send(demo).obj().checkedNode()
        assertEquals(created["configProfile"],changed["configProfile"])
        assertEquals("Test note",changed.text("note"))
        assertEquals(7,demo.get("nodes").arr().size)
        assertEquals(6,DemoGateway(source).get("nodes").arr().size)
    }
}
