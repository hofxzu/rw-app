package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AuditRegressionTest {
    private fun demo()=DemoGateway(File("src/main/assets/demo.json").readText())

    @Test fun secretAndDocumentFieldsAreSecureWithoutHidingTheirReview() {
        for(type in listOf(Input.SECRET,Input.JSON,Input.YAML,Input.HEADERS))
            assertTrue(Field("field",Label("Fixture"),type).needsSecureWindow())
        assertTrue(Field("field",Label("Fixture"),sensitive=true).needsSecureWindow())
        assertFalse(Field("field",Label("Fixture"),Input.TEXT).needsSecureWindow())
    }

    @Test fun staleReplacementIsRejectedByFreshnessPredicate()=runTest {
        val api=demo()
        val profile=api.catalog(Area.PROFILE).first()
        val config=editConfig(profile)
        assertTrue(config.checkFresh!!.invoke(api))
        val next=profile.child("config").withFields("auditFixture" to JsonPrimitive(true))
        config.prepare(config.initial+("config" to next.toString())).request.send(api)
        assertFalse(config.checkFresh!!.invoke(api))
        val snippet=api.catalog(Area.SNIPPET).first()
        val edit=editSnippet(snippet)
        assertTrue(edit.checkFresh!!.invoke(api))
        edit.prepare(edit.initial+("snippet" to """[{"tag":"fixture"}]""")).request.send(api)
        assertFalse(edit.checkFresh!!.invoke(api))
        val squad=api.catalog(Area.INTERNAL).first()
        val inbounds=api.squadInbounds(squad)
        assertTrue(inbounds.checkFresh!!.invoke(api))
        inbounds.prepare(inbounds.initial+("inbounds" to "")).request.send(api)
        assertFalse(inbounds.checkFresh!!.invoke(api))
    }

    @Test fun statusDeleteUsesFixedIdsAndDetectsReplacementAtSameCount()=runTest {
        val api=demo()
        val before=api.statusDeleteSnapshot("ACTIVE")!!
        val active=before.first()
        val disabled=api.statusDeleteSnapshot("DISABLED")!!.first()
        val form=api.bulkUsers(AccountAction.DELETE,emptySet(),all=true,status="ACTIVE")
        val request=form.prepare(form.initial).request
        assertEquals("users/bulk/delete",request.path)
        assertEquals(before,request.body!!.getValue("userIds").arr().map{it.jsonPrimitive.content}.toSet())
        assertTrue(form.checkFresh!!.invoke(api))
        api.exchange("POST","users/$active/actions/disable")
        api.exchange("POST","users/$disabled/actions/enable")
        assertEquals(before.size,api.statusDeleteSnapshot("ACTIVE")!!.size)
        assertFalse(form.checkFresh!!.invoke(api))
    }

    @Test fun detailIdentityAndUnknownTrafficAreNotInvented()=runTest {
        val api=demo()
        val user=api.get("users/1001").obj()
        assertEquals(user,user.checkedUser("1001"))
        assertEquals(Fault.FORMAT,(runCatching{user.checkedUser("1002")}.exceptionOrNull() as Problem).fault)
        val node=api.get("nodes").arr().first().obj()
        assertEquals(node,node.checkedNode(node.required("uuid")))
        assertEquals(Fault.FORMAT,(runCatching{node.checkedNode("00000000-0000-4000-8000-000000000099")}.exceptionOrNull() as Problem).fault)
        assertEquals(Fault.FORMAT,(runCatching{node.withFields("uuid" to JsonPrimitive("-".repeat(36))).checkedNode()}.exceptionOrNull() as Problem).fault)
        fun bytes(value:JsonElement?)=buildJsonObject{value?.let{put("amount",it)}}.trafficBytes("amount")
        assertEquals(0L,bytes(JsonPrimitive(0)))
        assertEquals(75L,bytes(JsonPrimitive(75)))
        assertNull(bytes(null));assertNull(bytes(JsonNull));assertNull(bytes(JsonPrimitive("0")));assertNull(bytes(JsonPrimitive(-1)))
    }

    @Test fun restartAllFreshnessChecksIdsNotCount()=runTest {
        val api=demo()
        val nodes=api.get("nodes").arr().map{it.obj().checkedNode()}
        var replacement=nodes
        val fake=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertEquals("nodes",path)
                return JsonArray(replacement)
            }
        }
        val form=nodeAction(nodes,NodeAction.RESTART,all=true)
        assertTrue(form.checkFresh!!.invoke(fake))
        replacement=nodes.dropLast(1)+nodes.last().withFields("uuid" to JsonPrimitive("00000000-0000-4000-8000-000000000099"))
        assertFalse(form.checkFresh!!.invoke(fake))
    }
}
