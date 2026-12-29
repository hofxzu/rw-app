package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PanelDiagnosticsTest {
    private val id="00000000-0000-4000-8000-000000000001"
    private fun result(uuid:String=id)=buildJsonObject {
        put("isCompleted",true);put("isFailed",false);put("result",buildJsonObject {
            put("success",true);put("nodeUuid",uuid);put("image",buildJsonObject{put("data","untrusted-svg")});put("rawReport",buildJsonObject{put("fixture",true)})
        })
    }
    @Test fun srrNoMatchOmittedFieldsAndNoHeaders()=runTest {
        val config=buildJsonObject{put("version","1");put("rules",JsonArray(emptyList()))}
        var calls=0
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                calls++;assertEquals("POST",method);assertEquals(srrTestPath,path);assertEquals(config,body!!.obj()["responseRules"])
                return buildJsonObject{put("matched",false);put("inputHeaders",buildJsonObject{put("authorization","fixture-secret")});put("outputHeaders",JsonArray(emptyList()))}
            }
        }
        val data=api.testSrr(config,dev=true).data!!;assertEquals(1,calls);assertEquals(setOf("matched"),data.keys);assertEquals(JsonPrimitive(false),data["matched"])
    }
    @Test fun srrMatchedOnlyNameAndType() {
        val r=checkedSrrResult(buildJsonObject{put("matched",true);put("responseType","BLOCK");put("matchedRule",buildJsonObject{put("name","fixture");put("secret","omit")});put("inputHeaders",buildJsonObject{put("authorization","omit")})})
        assertEquals(setOf("matched","responseType","matchedRule"),r.keys);assertEquals("fixture",r.text("matchedRule"));assertFalse(r.toString().contains("omit"))
    }
    @Test fun geocheckExactPathsPollAndStripImage()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                calls+="$method $path"
                if(method=="POST") {assertEquals("192.0.2.1",body!!.obj().text("ip"));return buildJsonObject{put("jobId","42")}}
                assertNull(body)
                return if(calls.size==2)buildJsonObject{put("isCompleted",false);put("isFailed",false);put("result",JsonNull)}else result()
            }
        }
        val r=api.geocheck(id,geoBody(GeoSource.IP,"192.0.2.1")).data!!
        assertEquals(listOf("POST connections/geocheck/$id","GET connections/geocheck/42","GET connections/geocheck/42"),calls)
        assertEquals(setOf("success","nodeUuid","rawReport"),r.keys);assertFalse(r.toString().contains("untrusted-svg"))
        assertEquals("connections:geocheck",connectionScope("POST","connections/geocheck/$id"));assertEquals("connections:geocheck-result",connectionScope("GET","connections/geocheck/42"));assertNull(connectionScope("GET","connections/geocheck/../42"))
    }
    @Test fun geocheckFailuresMapOnlyKnownSafeMessages() {
        fun failure(message:JsonElement?,uuid:String=id):Problem {
            val failed=buildJsonObject{put("isCompleted",true);put("isFailed",false);put("result",buildJsonObject{
                put("success",false);put("nodeUuid",uuid);message?.let{put("message",it)}
            })}
            return runCatching{checkedGeoResult(failed,id)}.exceptionOrNull() as Problem
        }
        assertEquals(Fault.MISSING,failure(JsonPrimitive("Node not found.")).fault)
        assertEquals(Fault.FORMAT,failure(JsonPrimitive("Node not found."),"00000000-0000-4000-8000-000000000002").fault)
        val generic=failure(JsonPrimitive("https://example.invalid/fixture-secret Authorization: test-only"))
        assertEquals(Fault.GEO_FAILED,generic.fault);assertEquals("GEO_FAILED",generic.message)
        assertEquals(Fault.GEO_FAILED,failure(JsonNull).fault)
        assertEquals(Fault.GEO_FAILED,(runCatching{checkedGeoResult(buildJsonObject{put("isFailed",true);put("isCompleted",false)},id)}.exceptionOrNull() as Problem).fault)
    }
    @Test fun geocheckVersionUnknownDiffersFromKnownUnsupported() {
        fun row(value:JsonElement)=buildJsonObject{put("versions",buildJsonObject{put("node",value)})}
        assertEquals(true,geocheckSupport(row(JsonPrimitive("v3.3.0"))))
        assertEquals(false,geocheckSupport(row(JsonPrimitive("3.2.9"))))
        assertNull(geocheckSupport(row(JsonPrimitive("unknown"))))
        assertNull(geocheckSupport(buildJsonObject{put("versions",JsonNull)}))
        assertFalse(supportsGeocheck(row(JsonNull)))
    }
    @Test fun invalidGeoSourceAndIdentity() {
        fun fault(f:()->Unit)=(runCatching{f()}.exceptionOrNull() as Problem).fault
        assertEquals(Fault.VALIDATION,fault{geoBody(GeoSource.IP,"example.invalid")});assertEquals(Fault.VALIDATION,fault{geoBody(GeoSource.INTERFACE,"../bad")})
        assertEquals(Fault.FORMAT,fault{checkedGeoResult(result("00000000-0000-4000-8000-000000000002"),id)})
        assertEquals(Fault.FORMAT,fault{checkedSrrResult(buildJsonObject{put("matched","false")})})
        assertTrue(supportsGeocheck(buildJsonObject{put("versions",buildJsonObject{put("node","3.3.0")})}));assertFalse(supportsGeocheck(buildJsonObject{put("versions",buildJsonObject{put("node","3.2.9")})}))
    }
}
