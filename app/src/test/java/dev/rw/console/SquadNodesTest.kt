package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SquadNodesTest {
    private val squad="a0000000-0000-4000-8000-000000000001"
    private val node="a0000000-0000-4000-8000-000000000002"
    private val profile="a0000000-0000-4000-8000-000000000003"
    private fun response(id:String=squad,inbounds:String="""["EDGE"]""",duplicate:Boolean=false):JsonObject {
        val n="""{"uuid":"$node","nodeName":"Fixture","countryCode":"FI","configProfileUuid":"$profile","configProfileName":"Demo","activeInbounds":$inbounds}"""
        return Json.parseToJsonElement("""{"squadUuid":"$id","accessibleNodes":[$n${if(duplicate)",$n" else ""}]}""").obj()
    }

    @Test fun exactReadPathAndFields()=runTest {
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertEquals("internal-squads/$squad/accessible-nodes",path)
                assertTrue(query.isEmpty());assertNull(body)
                return response()
            }
        }
        assertEquals(SquadAccessibleNode(node,"Fixture","FI",profile,"Demo",listOf("EDGE")),api.readSquadNodes(squad).single())
    }
    @Test fun emptyIdentityAndTypeValidation() {
        val empty=Json.parseToJsonElement("""{"squadUuid":"$squad","accessibleNodes":[]}""").obj()
        assertTrue(checkedSquadNodes(empty,squad).isEmpty())
        for(bad in listOf(response(node),response(inbounds="[42]"),response(inbounds="null"),response(duplicate=true))) {
            assertEquals(Fault.FORMAT,(runCatching{checkedSquadNodes(bad,squad)}.exceptionOrNull() as Problem).fault)
        }
    }
    @Test fun fixtureOnlyIncludesIntersectingActiveInbounds() {
        fun obj(text:String)=Json.parseToJsonElement(text).obj()
        val p=obj("""{"uuid":"$profile","name":"Demo"}""")
        val inbound="""{"uuid":"$node","tag":"EDGE","profileUuid":"$profile"}"""
        val m=obj("""{"uuid":"$squad","inbounds":[$inbound]}""")
        val n=obj("""{"uuid":"$node","name":"Fixture","countryCode":"FI","viewPosition":1,"configProfile":{"activeConfigProfileUuid":"$profile","activeInbounds":[$inbound,{"uuid":"$squad","tag":"OTHER","profileUuid":"$profile"}]}}""")
        val path="internal-squads/$squad/accessible-nodes"
        assertEquals(listOf("EDGE"),checkedSquadNodes(demoSquadNodes(path,listOf(m),listOf(n),listOf(p)),squad).single().inbounds)
        assertTrue(checkedSquadNodes(demoSquadNodes(path,listOf(m.withFields("inbounds" to JsonArray(emptyList()))),listOf(n),listOf(p)),squad).isEmpty())
    }
}
