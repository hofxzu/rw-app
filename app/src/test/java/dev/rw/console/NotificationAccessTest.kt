package dev.rw.console

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

class NotificationAccessTest {
    private val first="00000000-0000-4000-8000-000000000001"
    private val second="00000000-0000-4000-8000-000000000002"
    private fun token(id:String,extra:String="",role:String="API",exp:Long=4102444800L):String {
        val payload="""{"uuid":"$id","role":"$role","username":null,"iat":1000,"exp":$exp$extra}"""
        val part=Base64.getUrlEncoder().withoutPadding().encodeToString(payload.encodeToByteArray())
        return "fixture.$part.synthetic"
    }
    private fun account(origin:String="https://panel.example",id:String=first)=
        checkNotNull(AlertAccount.from(Profile.create(origin,token(id))))

    @Test fun onlySeparateExplicitlyConfirmedApiKeyIsAccepted() {
        val user=account()
        fun denied(raw:String,confirmed:Boolean=true) {
            assertEquals(Fault.TOKEN,assertThrows(Problem::class.java) {
                AlertCredential.prepare(user,raw,confirmed)
            }.fault)
        }
        denied(token(second),false)
        denied("  Bearer "+token(first)+"  ")
        denied(token(first,exp=4000000000L))
        denied("malformed-key")
        denied(token(second).substringBeforeLast('.')+".")
        denied(token("invalid"))
        denied(token(second,role="ADMIN"))
        for(hint in listOf(""""scopes":["*"]""",""""scopes":["users:*"]""",
            """"scopes":["nodes:list","users:write"]""",""""scopes":[]""",
            """"scope":"*"""",""""permissions":["admin"]""",""""fullAccess":true"""))
            denied(token(second,",$hint"))
        val key=AlertCredential.prepare(user,"Bearer "+token(second),true)
        assertEquals(token(second),key.profile.token)
        assertEquals("https://panel.example/",key.profile.origin.toString())
        assertEquals("AlertCredential(redacted)",key.toString())
        AlertCredential.prepare(user,token(second,""","scopes":["nodes:list","users:list"]"""),true)
        assertNull(AlertAccount.from(null))
        assertNull(AlertAccount.from(Profile.admin(user.origin,token(first,role="ADMIN"))))
        assertNotEquals(user.stamp("one"),user.stamp("two"))
        assertNotEquals(user.stamp("one"),account("https://another.example").stamp("one"))
        assertNotEquals(user.stamp("one"),account(id=second).stamp("one"))
        assertEquals(user.stamp("one"),account("https://panel.example/api").stamp("one"))
    }

    @Test fun rejectsMutationsAndAnyOtherPathOrQueryBeforeSending()=runBlocking {
        val key=AlertCredential.prepare(account(),token(second),true)
        val api=NotificationGateway(key,OkHttpClient.Builder().addInterceptor { error("Unexpected network access") })
        val page=UserFilter(desc=false).query(ALERT_PAGE_SIZE)
        suspend fun blocked(method:String,path:String,query:Map<String,String> = emptyMap()) {
            assertTrue(runCatching { api.exchange(method,path,query) }.exceptionOrNull() is IllegalArgumentException)
        }
        for(method in listOf("POST","PUT","PATCH","DELETE","HEAD","OPTIONS","get")) {
            blocked(method,"nodes")
            blocked(method,"users",page)
        }
        for(path in listOf("tokens","tokens/scopes","system/metadata","nodes/$first","users/1",
            "auth/status","nodes/../tokens","nodes?test","/nodes","nodes/","nodes%2F"))blocked("GET",path)
        assertTrue(runCatching { api.exchange("GET","nodes",body=JsonNull) }
            .exceptionOrNull() is IllegalArgumentException)
        blocked("GET","nodes",page)
        blocked("GET","users")
        for(query in listOf(page+("start" to "-1"),page+("start" to "+0"),
            page+("start" to Int.MAX_VALUE.toString()),page+("size" to "101"),
            page+("filters" to "[]"),page- "sorting",UserFilter().query(ALERT_PAGE_SIZE)))
            blocked("GET","users",query)
    }

    private fun https(block:suspend (MockWebServer,(Long)->NotificationGateway)->Unit) {
        val cert=HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverKeys=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientKeys=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverKeys.sslSocketFactory(),false)
            server.start()
            val user=account(server.url("/").toString())
            fun reader(exp:Long)=NotificationGateway(
                AlertCredential.prepare(user,token(second,exp=exp),true),
                OkHttpClient.Builder().callTimeout(5,TimeUnit.SECONDS).sslSocketFactory(clientKeys.sslSocketFactory(),clientKeys.trustManager))
            runBlocking { block(server,::reader) }
        }
    }

    @Test fun sendsOnlyTheSecondaryBearerAndRefusesRedirectsAndExcessPages()=https { server,reader ->
        val expired=runCatching { reader(1).get("nodes") }.exceptionOrNull() as Problem
        assertEquals(Fault.SESSION_EXPIRED,expired.fault)
        assertEquals(0,server.requestCount)
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location",server.url("/api/tokens")))
        val api=reader(4102444800L)
        assertEquals(Fault.REDIRECT,(runCatching { api.get("nodes") }.exceptionOrNull() as Problem).fault)
        assertTrue(runCatching { api.get("nodes") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("/api/nodes",server.takeRequest().path)
        repeat(ALERT_PAGES) { index ->
            server.enqueue(MockResponse().setBody("""{"response":{"users":[],"total":0}}"""))
            val filter=UserFilter(start=index*ALERT_PAGE_SIZE,desc=false)
            api.users(filter,ALERT_PAGE_SIZE)
            val request=server.takeRequest()
            assertEquals("GET",request.method)
            val url=checkNotNull(request.requestUrl)
            assertEquals("/api/users",url.encodedPath)
            assertEquals(filter.query(ALERT_PAGE_SIZE),url.queryParameterNames.associateWith(url::queryParameter))
            assertEquals("Bearer "+token(second),request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
            assertEquals(0L,request.bodySize)
        }
        assertTrue(runCatching { api.users(UserFilter(desc=false),ALERT_PAGE_SIZE) }
            .exceptionOrNull() is IllegalArgumentException)
        assertEquals(ALERT_PAGES+1,server.requestCount)
    }

    @Test fun notificationPollUsesExistingReadScopesAndStopsOnThrottling() = https { server,reader ->
        val api=reader(4102444800L)
        val fixture=Json.parseToJsonElement(File("src/main/assets/demo.json").readText()).obj()
        val nodes=fixture.getValue("nodes")
        val row=fixture.items("users").first()
        server.enqueue(MockResponse().setBody("""{"response":$nodes}"""))
        server.enqueue(MockResponse().setBody("""{"response":{"total":2,"users":[$row]}}"""))
        server.enqueue(MockResponse().setResponseCode(429))
        val result=api.pollAlerts(AlertSettings(enabled=true),0,java.time.Instant.now())
        assertEquals(Fault.RATE_LIMIT,result.fault)
        assertEquals(1,result.nextStart)
        assertFalse(result.usersComplete)
        assertEquals(3,server.requestCount)
        for((index,path) in listOf("/api/nodes","/api/users","/api/users").withIndex()) {
            val request=server.takeRequest()
            val url=request.requestUrl!!
            assertEquals("GET",request.method)
            assertEquals("Bearer "+token(second),request.getHeader("Authorization"))
            assertEquals(path,url.encodedPath)
            if(index>0) {
                assertEquals((index-1).toString(),url.queryParameter("start"))
                assertEquals("100",url.queryParameter("size"))
                assertEquals("""[{"id":"id","desc":false}]""",url.queryParameter("sorting"))
            }
        }
    }

    @Test fun revokedAndInsufficientTokensStopAtTheFirstDeniedRead()=https { server,reader ->
        for((status,fault) in listOf(401 to Fault.UNAUTHORIZED,403 to Fault.FORBIDDEN)) {
            server.enqueue(MockResponse().setResponseCode(status))
            val error=runCatching {
                reader(4102444800L).pollAlerts(AlertSettings(enabled=true),0,java.time.Instant.now())
            }.exceptionOrNull() as Problem
            assertEquals(fault,error.fault)
            assertTrue(error.fault.stopsMonitoring)
            assertEquals("/api/nodes",server.takeRequest().path)
        }
        assertEquals(2,server.requestCount)
    }
}
