package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class KeyToolsTest {
    @Test fun exactGenerationRoutesAndNoExtraFields()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertTrue(query.isEmpty());assertNull(body);calls+=path
                return JsonObject(demoGeneratedKeys(KeyTool.entries.single{it.path==path})+("unexpected" to JsonPrimitive("discard")))
            }
        }
        assertEquals(setOf("secretKey"),api.generateKeys(KeyTool.NODE).data!!.keys)
        assertEquals(30,api.generateKeys(KeyTool.X25519).data!!.getValue("keypairs").arr().size)
        assertEquals(listOf("keygen","system/tools/x25519/generate"),calls)
    }
    @Test fun rejectsMalformedKeys() {
        fun reject(tool:KeyTool,row:JsonObject)=assertEquals(Fault.FORMAT,(runCatching{checkedGeneratedKeys(tool,row)}.exceptionOrNull() as Problem).fault)
        reject(KeyTool.NODE,buildJsonObject{put("secretKey","")})
        reject(KeyTool.NODE,buildJsonObject{put("secretKey",123)})
        reject(KeyTool.X25519,buildJsonObject{put("keypairs",buildJsonArray{})})
        reject(KeyTool.X25519,buildJsonObject{put("keypairs",buildJsonArray{repeat(30){add(buildJsonObject{put("publicKey","bad");put("privateKey","bad")})}})})
    }
}
