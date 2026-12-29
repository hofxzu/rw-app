package dev.rw.console

import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

private const val ENABLED = """{"response":{"isLoginAllowed":true,"authentication":{"password":{"enabled":true}}}}"""
class SignInTest {
    private fun lab(test: suspend MockWebServer.(OkHttpClient.Builder) -> Unit) {
        val cert=HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverKeys=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val client=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverKeys.sslSocketFactory(), false)
            server.start()
            runBlocking { server.test(OkHttpClient.Builder().sslSocketFactory(client.sslSocketFactory(),client.trustManager)) }
        }
    }
    private suspend fun failure(fault: Fault, action: suspend () -> Unit) {
        try { action(); fail("Expected rejection") } catch (e: Problem) { assertEquals(fault,e.fault) }
    }
    private fun fake(role: String, exp: Long=2140000000L): String {
        val hint="""{"role":"$role","exp":$exp}"""
        return "local."+Base64.getUrlEncoder().withoutPadding().encodeToString(hint.encodeToByteArray())+".fixture"
    }
    private fun MockWebServer.answer(text:String) = enqueue(MockResponse().setBody(text))
    private suspend fun MockWebServer.signIn(builder:OkHttpClient.Builder) =
        HttpsGateway.login(url("/").toString(),"operator",UUID.randomUUID().toString(),builder)

    @Test fun disabledLoginSendsNoCredentials() = lab { builder ->
        for (reply in listOf(ENABLED.replace("true","false"),ENABLED.replace("enabled\":true","enabled\":false"))) {
            answer(reply)
            failure(Fault.LOGIN_DISABLED) { signIn(builder) }
            val req=takeRequest()
            assertEquals("/api/auth/status",req.path)
            assertNull(req.getHeader("Authorization"))
            assertEquals(0L,req.bodySize)
        }
        assertEquals(2,requestCount)
    }
    @Test fun unavailableEndpointClosesFlow() = lab { builder ->
        enqueue(MockResponse().setResponseCode(404))
        failure(Fault.LOGIN_UNSUPPORTED) { signIn(builder) }
        assertEquals(1,requestCount)
    }
    @Test fun redirectDoesNotResendPassword() = lab { builder ->
        answer(ENABLED)
        enqueue(MockResponse().setResponseCode(307).setHeader("Location",url("/elsewhere")))
        failure(Fault.REDIRECT) { signIn(builder) }
        assertEquals(2,requestCount)
    }
    @Test fun rejectOrAdditionalStepNeverGrantsAccess() = lab { builder ->
        for (code in listOf(401,403)) {
            answer(ENABLED)
            enqueue(MockResponse().setResponseCode(code))
            failure(Fault.LOGIN_REJECTED) { signIn(builder) }
        }
        answer(ENABLED)
        answer("""{"response":{}}""")
        failure(Fault.LOGIN_STEP) { signIn(builder) }
        assertEquals(6,requestCount)
    }
    @Test fun noBrowserIdentityOrTokenAtLogin() = lab { builder ->
        answer(ENABLED)
        val admin=fake("ADMIN")
        answer("""{"response":{"accessToken":"$admin"}}""")
        enqueue(MockResponse().setResponseCode(403).setBody("""{"statusCode":403,"message":"For API requests you must create own API-token in the admin dashboard.","error":"Forbidden"}"""))
        val api=signIn(builder)
        assertEquals(SessionKind.ADMIN,api.profile.kind)
        assertEquals(url("/"),api.profile.origin)
        failure(Fault.ADMIN_RESTRICTED) { api.checkVersion() }
        val status=takeRequest()
        val login=takeRequest()
        val metadata=takeRequest()
        for (r in listOf(status,login,metadata)) {
            assertNull(r.getHeader("X-Remnawave-Client-Type"))
            assertNull(r.getHeader("Cookie"))
            assertNull(r.requestUrl?.query)
        }
        assertNull(status.getHeader("Authorization"))
        assertNull(login.getHeader("Authorization"))
        assertEquals("POST",login.method)
        assertEquals("/api/auth/login",login.path)
        assertEquals(setOf("username","password"),Json.parseToJsonElement(login.body.readUtf8()).obj().keys)
        assertEquals("/api/system/metadata",metadata.path)
        assertTrue(metadata.getHeader("Authorization")=="Bearer $admin")
        failure(Fault.TOKEN) { Profile.create(url("/").toString(),admin) }
    }
    @Test fun adminRefusalIsNotInferredFromProxyOrUnrelatedFields() = lab { builder ->
        answer(ENABLED)
        answer("""{"response":{"accessToken":"${fake("ADMIN")}"}}""")
        val api=signIn(builder)
        val message="For API requests you must create own API-token in the admin dashboard."
        for(body in listOf(
            "<html>$message</html>",
            """{"message":"Forbidden","details":"$message"}""",
            """{"message":"Unexpected prefix. $message"}""",
            """{"message":["$message"]}"""
        )) {
            enqueue(MockResponse().setResponseCode(403).setBody(body))
            failure(Fault.FORBIDDEN) { api.get("system/metadata") }
        }
        assertEquals(6,requestCount)
    }
    @Test fun expiredSessionCannotBeReused() = lab { builder ->
        answer(ENABLED)
        answer("""{"response":{"accessToken":"${fake("ADMIN",1)}"}}""")
        val api=signIn(builder)
        failure(Fault.SESSION_EXPIRED) { api.get("tokens") }
        assertEquals(2,requestCount)
    }
    @Test fun permissionDenialAndExpiryAreDistinct() = lab { builder ->
        answer(ENABLED)
        answer("""{"response":{"accessToken":"${fake("ADMIN")}"}}""")
        val api=signIn(builder)
        enqueue(MockResponse().setResponseCode(403))
        failure(Fault.FORBIDDEN) { api.get("remnawave-settings") }
        enqueue(MockResponse().setResponseCode(401))
        failure(Fault.SESSION_EXPIRED) { api.get("tokens") }
    }
}
