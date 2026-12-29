package dev.rw.console

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID

class UnifiedLoginTest {
    private val site="https://fixture.invalid"
    private fun fixture(role:String)="test."+Base64.getUrlEncoder().withoutPadding().encodeToString(
        """{"role":"$role"}""".encodeToByteArray())+".fixture"
    @Test fun preventAmbiguousInputAndProfileLeaks() {
        val pass=UUID.randomUUID().toString()
        val login=LoginInput.prepare(site,"operator",pass)
        assertFalse(login.canSave)
        assertFalse(login.toString().contains(pass))
        assertTrue(LoginInput.prepare(site,"",fixture("API")).canSave)
        assertThrows(Problem::class.java){LoginInput.prepare(site,"",pass)}
        assertThrows(Problem::class.java){LoginInput.prepare(site,"",fixture("ADMIN"))}
        assertThrows(Problem::class.java){LoginInput.prepare(site,"operator",fixture("API"))}
    }
    @Test fun barePanelOriginDefaultsToHttpsWithoutDowngrade() {
        val token=fixture("API")
        assertEquals("https://fixture.invalid/",Profile.origin(panelAddress(" fixture.invalid ")).toString())
        assertEquals("https://fixture.invalid:8443/",Profile.origin(panelAddress("fixture.invalid:8443/api/")).toString())
        assertEquals("https://[::1]:8443/",Profile.origin(panelAddress("[::1]:8443")).toString())
        assertEquals("https://fixture.invalid",panelAddress("https://fixture.invalid"))
        assertTrue(LoginInput.prepare("fixture.invalid","",token).canSave)
        listOf("", "http://fixture.invalid","ftp://fixture.invalid","//fixture.invalid",
            "user@fixture.invalid","fixture.invalid/admin","fixture.invalid?token=x","fixture.invalid#frag",
            "fixture.invalid\\@evil.invalid").forEach { value ->
            val fault=assertThrows(Problem::class.java){LoginInput.prepare(value,"",token)}
            assertEquals(Fault.ADDRESS,fault.fault)
        }
    }
    @Test fun denialsAreScopedAndNeverBecomeAutomaticRetries() = runBlocking {
        var writes=0
        val api=ObservedGateway(object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                if(method!="GET") { writes++;throw Problem(Fault.FORBIDDEN) }
                return JsonNull
            }
        })
        assertEquals(Access.UNKNOWN,api.access("POST","users"))
        repeat(2){
            try { api.exchange("POST","users"); fail("write accepted") }
            catch(e:Problem){assertEquals(Fault.FORBIDDEN,e.fault)}
        }
        assertEquals(1,writes)
        assertEquals(Access.DENIED,api.access("POST","users"))
        assertEquals(Access.UNKNOWN,api.access("PATCH","users"))
        api.get("users")
        assertEquals(Access.ALLOWED,api.access("GET","users"))
    }
}
