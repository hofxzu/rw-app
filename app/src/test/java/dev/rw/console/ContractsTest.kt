package dev.rw.console

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

private val demoFile = File("src/main/assets/demo.json")
private const val TEST_CREDENTIAL = "synthetic-credential"
private const val DEV_METADATA = """{"response":{"version":"3.4.11","git":{"backend":{"commitSha":"$BACKEND_SHA"},"frontend":{"commitSha":"$FRONTEND_SHA"}}}}"""

class ContractsTest {
    private fun expect(f:Fault,block: suspend ()->Unit) {
        try {
            runBlocking { block() }
            fail("Expected $f")
        } catch(e:Problem) { assertEquals(f,e.fault) }
    }
    private fun https(trustLocal:Boolean=true,timeout:Long=2500,run:(MockWebServer,HttpsGateway)->Unit) {
        val cert=HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverKeys=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientKeys=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverKeys.sslSocketFactory(),false)
            server.start()
            val builder=OkHttpClient.Builder().readTimeout(timeout,TimeUnit.MILLISECONDS).callTimeout(5,TimeUnit.SECONDS)
            if(trustLocal) builder.sslSocketFactory(clientKeys.sslSocketFactory(),clientKeys.trustManager)
            run(server,HttpsGateway(Profile.create(server.url("/").toString(),TEST_CREDENTIAL),builder))
        }
    }

    @Test fun excessiveJsonNestingFailsClosedWithoutRetry() = https { server,api ->
        val deep="[".repeat(JSON_NESTING_LIMIT+200)+"0"+"]".repeat(JSON_NESTING_LIMIT+200)
        server.enqueue(MockResponse().setBody("{\"response\":"+deep+"}"))
        expect(Fault.FORMAT) { api.get("users") }
        server.enqueue(MockResponse().setBody("{\"response\":"+deep+"}"))
        expect(Fault.UNKNOWN_WRITE) { api.exchange("POST","users",body=buildJsonObject {put("username","fixture")}) }
        assertEquals(2,server.requestCount)
    }

    @Test fun metadataReadsOnlyAndRecognizesSpecificNotFound() = https { server,api ->
        val missing="""{"errorCode":"A226","message":"Metadata not found"}"""
        server.enqueue(MockResponse().setBody("""{"response":{"metadata":{"value":true,"nested":{"a":[1,null]}}}}"""))
        val user=runBlocking {api.readMetadata(Screen.USER_METADATA,"1001")}
        assertEquals(true,user.data!!.flag("value"))
        val request=server.takeRequest();assertEquals("GET",request.method)
        assertEquals("/api/metadata/user/1001",request.path)
        val uuid="00000000-0000-4000-8000-000000000001"
        server.enqueue(MockResponse().setResponseCode(404).setBody(missing))
        assertNull(runBlocking{api.readMetadata(Screen.NODE_METADATA,uuid)}.data)
        assertEquals("/api/metadata/node/$uuid",server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"errorCode":"A001"}"""))
        expect(Fault.MISSING){api.readMetadata(Screen.USER_METADATA,"1001")}
        server.enqueue(MockResponse().setResponseCode(404).setBody(missing))
        expect(Fault.MISSING){api.get("users/1001")}
        server.enqueue(MockResponse().setResponseCode(403).setBody(missing))
        expect(Fault.FORBIDDEN){api.readMetadata(Screen.USER_METADATA,"1001")}
        server.enqueue(MockResponse().setBody("""{"response":{"metadata":[]}}"""))
        expect(Fault.FORMAT){api.readMetadata(Screen.USER_METADATA,"1001")}
        expect(Fault.FORMAT){api.readMetadata(Screen.USER_METADATA,"-1")}
        assertEquals(6,server.requestCount)
    }
    @Test fun originAndCredential() {
        listOf("http://demo.invalid","https://a@demo.invalid","https://demo.invalid/admin",
            "https://demo.invalid?token=a","https://demo.invalid#frag","https://demo.invalid/../",
            "https://demo.invalid\\@x.invalid","demo.invalid").forEach { value ->
            expect(Fault.ADDRESS) { Profile.create(value,TEST_CREDENTIAL) }
        }
        expect(Fault.TOKEN) { Profile.create("https://demo.invalid","x\r\nInject: test") }
        val p=Profile.create("https://demo.invalid:8080/api/","Bearer $TEST_CREDENTIAL")
        assertEquals("https://demo.invalid:8080/",p.origin.toString())
        assertFalse(p.toString().contains(TEST_CREDENTIAL))
        assertFalse(p.toString().contains("demo.invalid"))
    }
    @Test fun pinnedDevMetadata() = https { server,api ->
        server.enqueue(MockResponse().setBody(DEV_METADATA))
        assertEquals(PanelEdition.DEV,runBlocking { api.checkVersion() })
        val request=server.takeRequest()
        assertEquals("GET",request.method)
        assertEquals("/api/system/metadata",request.path)
        assertEquals("Bearer $TEST_CREDENTIAL",request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
        assertFalse(request.path!!.contains(TEST_CREDENTIAL))
    }
    @Test fun stableAndIndependentFrontendAccepted() = https { server,api ->
        val stable=DEV_METADATA.replace(BACKEND_SHA,STABLE_BACKEND_SHA).replace(FRONTEND_SHA,STABLE_FRONTEND_SHA)
        server.enqueue(MockResponse().setBody(stable))
        assertEquals(PanelEdition.STABLE,runBlocking{api.checkVersion()})
        server.enqueue(MockResponse().setBody(DEV_METADATA.replace(FRONTEND_SHA,"new-head")))
        assertEquals(PanelEdition.DEV,runBlocking{api.checkVersion()})
        server.enqueue(MockResponse().setBody(stable.replace("3.4.11","v3.4.11")))
        assertEquals(PanelEdition.STABLE,runBlocking{api.checkVersion()})
        assertEquals(3,server.requestCount)
    }
    @Test fun unknownBackendEvenWithSameVersion() = https { server,api ->
        listOf(DEV_METADATA.replace(BACKEND_SHA,"unknown-backend"),DEV_METADATA.replace("3.4.11","3.4.12"),
            """{"response":{"version":"3.4.11"}}""").forEach {
            server.enqueue(MockResponse().setBody(it))
            expect(Fault.VERSION) { api.checkVersion() }
        }
    }
    @Test fun redirectsNeverForwardBearer() = https { server,api ->
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location",server.url("/leak")))
        server.enqueue(MockResponse().setBody(DEV_METADATA))
        expect(Fault.REDIRECT) { api.checkVersion() }
        assertEquals(1,server.requestCount)
    }
    @Test fun authorizationAndFailureClasses() = https { server,api ->
        mapOf(401 to Fault.UNAUTHORIZED,403 to Fault.FORBIDDEN,404 to Fault.MISSING,
            422 to Fault.VALIDATION,429 to Fault.RATE_LIMIT,500 to Fault.SERVER).forEach { (code,error) ->
            server.enqueue(MockResponse().setResponseCode(code).setBody("sensitive body"))
            expect(error) { api.get("users") }
        }
        // Native API authentication cannot be mistaken for an ADMIN-only browser refusal.
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"statusCode":403,"message":"For API requests you must create own API-token in the admin dashboard.","error":"Forbidden"}"""))
        expect(Fault.FORBIDDEN) { api.get("users") }
        server.enqueue(MockResponse().setBody("<html/>"))
        expect(Fault.FORMAT) { api.get("nodes") }
    }
    @Test fun connectionRequestIsReadOnlyAndSingleShot() = https { server,api ->
        server.enqueue(MockResponse().setResponseCode(503))
        expect(Fault.SERVER) {ConnectionRead(Connections.USER,"17").fetch(api) {}}
        assertEquals(1,server.requestCount)
        val first=server.takeRequest()
        assertEquals("POST",first.method)
        assertEquals("/api/connections/by-user/17",first.path)
        assertEquals(0L,first.bodySize)
        server.enqueue(MockResponse().setBody("""{"response":{"jobId":"r-17"}}"""))
        server.enqueue(MockResponse().setResponseCode(403))
        expect(Fault.FORBIDDEN) {ConnectionRead(Connections.USER,"17").fetch(api) {}}
        assertEquals(3,server.requestCount)
        assertEquals("POST",server.takeRequest().method)
        val result=server.takeRequest()
        assertEquals("GET",result.method)
        assertEquals("/api/connections/by-user/r-17",result.path)
        assertEquals("no-store",result.getHeader("Cache-Control"))
    }
    @Test fun geocheckSubmissionUnknownNeverRetriesAndPollingIsReadOnly() = https { server,api ->
        val id="00000000-0000-4000-8000-000000000001"
        val body=buildJsonObject{}
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After","0"))
        expect(Fault.UNKNOWN_WRITE){api.startGeocheckJob(id,body)}
        val req=server.takeRequest();assertEquals("POST",req.method)
        assertEquals("/api/connections/geocheck/$id",req.path)
        assertEquals(1,server.requestCount)
        server.enqueue(MockResponse().setBody("""{"response":{}}"""))
        expect(Fault.UNKNOWN_WRITE){api.startGeocheckJob(id,body)}
        assertEquals("POST",server.takeRequest().method)
        server.enqueue(MockResponse().setBody("""{"response":{"jobId":"fixture-job"}}"""))
        val job=runBlocking{api.startGeocheckJob(id,body)}
        assertEquals("fixture-job",job)
        assertEquals("POST",server.takeRequest().method)
        server.enqueue(MockResponse().setResponseCode(503))
        expect(Fault.SERVER){api.readGeocheckJob(id,job)}
        val poll=server.takeRequest();assertEquals("GET",poll.method)
        assertEquals("/api/connections/geocheck/fixture-job",poll.path)
        assertEquals(4,server.requestCount)
    }

    @Test fun unknownCertificate() = https(trustLocal=false) { server,api ->
        server.enqueue(MockResponse().setBody(DEV_METADATA))
        expect(Fault.CERTIFICATE) { api.checkVersion() }
    }
    @Test fun timeoutAndRecovery() = https(timeout=350) { server,api ->
        server.enqueue(MockResponse().setBody(DEV_METADATA).setBodyDelay(1300,TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setBody(DEV_METADATA))
        expect(Fault.TIMEOUT) { api.checkVersion() }
        assertEquals(PanelEdition.DEV,runBlocking { api.checkVersion() })
    }
    @Test fun lostRouteDoesNotImplyInvalidToken() = https { server,api ->
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setBody(DEV_METADATA))
        expect(Fault.NETWORK) { api.checkVersion() }
        assertEquals(PanelEdition.DEV,runBlocking { api.checkVersion() })
    }
    @Test fun groupUsagePostReadErrorsAreNotWriteErrors() = https { server,api ->
        val body=buildJsonObject {put("nodesUuids",buildJsonArray {add("00000000-0000-4000-8000-000000000001")})}
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After","0"))
        expect(Fault.SERVER){api.exchange("POST","bandwidth-stats/nodes/usage",body=body)}
        server.enqueue(MockResponse().setBody("{}"))
        expect(Fault.FORMAT){api.exchange("POST","bandwidth-stats/nodes/users",body=body)}
        assertEquals(2,server.requestCount)
        assertFalse(isGroupUsageRead("POST","nodes/actions/disable"))
        assertFalse(isGroupUsageRead("PATCH","bandwidth-stats/nodes/usage"))
    }
    @Test fun resolveUserFailureIsReadFailureNotUnknownWrite() = https { server,api ->
        server.enqueue(MockResponse().setResponseCode(503))
        expect(Fault.SERVER){api.exchange("POST","users/resolve",body=buildJsonObject {put("id",1001)})}
        server.enqueue(MockResponse().setResponseCode(503))
        expect(Fault.UNKNOWN_WRITE){api.exchange("POST","users/1001/actions/disable")}
        assertEquals(2,server.requestCount)
    }
    @Test fun noRetryOn503OrDisconnect() = https { server,api ->
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After","0"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(204))
        expect(Fault.UNKNOWN_WRITE) { api.exchange("POST","users/101/actions/disable") }
        assertEquals(1,server.requestCount)
        expect(Fault.UNKNOWN_WRITE) { api.exchange("DELETE","users/101") }
        assertEquals(2,server.requestCount)
        assertEquals(JsonNull,runBlocking { api.exchange("DELETE","users/102") })
        assertEquals(3,server.requestCount)
    }
    @Test fun noAdminSessionRequests() = https { server,api ->
        for(path in listOf("tokens","node-ssh","auth/login","passkeys","remnawave-settings","../tokens","https://x.invalid","sub/foo")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.get(path) } }
        }
        assertEquals(0,server.requestCount)
    }
    @Test fun optionalScopeDoesNotHideDashboard() = https { server,api ->
        val stats=Json.parseToJsonElement(demoFile.readText()).obj().child("stats")
        server.enqueue(MockResponse().setBody("""{"response":$stats}"""))
        repeat(2) { server.enqueue(MockResponse().setResponseCode(403)) }
        val summary=runBlocking { api.summary() }
        assertEquals(32L,summary.stats.child("users").number("totalUsers"))
        assertEquals(listOf(Fault.FORBIDDEN,Fault.FORBIDDEN),summary.partial)
    }
    @Test fun paginationAndSearch() = runBlocking {
        val demo=DemoGateway(demoFile.readText())
        val first=demo.users(UserFilter())
        val next=demo.users(UserFilter(start=first.nextOffset()))
        assertEquals(25,first.rows.size)
        assertEquals(7,next.rows.size)
        assertEquals(32,(first.rows+next.rows).map { it.text("id") }.distinct().size)
        assertTrue(first.hasNext)
        assertFalse(next.hasNext)
        val hits=demo.users(UserFilter(term="Aur",status="ACTIVE"))
        assertEquals("aurora",hits.rows.single().text("username"))
        assertEquals(0,demo.users(UserFilter(term="Aur",status="EXPIRED")).total)
        assertEquals(6,demo.get("nodes").arr().map { it.obj().checkedNode() }.size)
    }
    @Test fun queryUsesJsonAndOffset() = https { server,api ->
        server.enqueue(MockResponse().setBody("""{"response":{"total":0,"users":[]}}"""))
        runBlocking { api.users(UserFilter(term="test & +",status="ACTIVE",order="username",start=25)) }
        val url=server.takeRequest().requestUrl!!
        assertEquals("25",url.queryParameter("start"))
        assertEquals("25",url.queryParameter("size"))
        val filters=Json.parseToJsonElement(url.queryParameter("filters")!!).arr()
        assertEquals("test & +",filters.first().obj().text("value"))
        assertEquals("equals",Json.parseToJsonElement(url.queryParameter("filterModes")!!).obj().text("status"))
    }
    @Test fun notificationPollUsesExistingReadScopesAndStopsOnThrottling() = https { server,api ->
        val fixture=Json.parseToJsonElement(demoFile.readText()).obj()
        val nodes=fixture.getValue("nodes")
        val row=fixture.items("users").first()
        server.enqueue(MockResponse().setBody("""{"response":$nodes}"""))
        server.enqueue(MockResponse().setBody("""{"response":{"total":2,"users":[$row]}}"""))
        server.enqueue(MockResponse().setResponseCode(429))
        val result=runBlocking { api.pollAlerts(AlertSettings(enabled=true),0,java.time.Instant.now()) }
        assertEquals(Fault.RATE_LIMIT,result.fault)
        assertEquals(1,result.nextStart)
        assertFalse(result.usersComplete)
        assertEquals(3,server.requestCount)
        for((index,path) in listOf("/api/nodes","/api/users","/api/users").withIndex()) {
            val request=server.takeRequest()
            val url=request.requestUrl!!
            assertEquals("GET",request.method)
            assertEquals("Bearer $TEST_CREDENTIAL",request.getHeader("Authorization"))
            assertEquals(path,url.encodedPath)
            if(index>0) {
                assertEquals((index-1).toString(),url.queryParameter("start"))
                assertEquals("100",url.queryParameter("size"))
                assertEquals("""[{"id":"id","desc":false}]""",url.queryParameter("sorting"))
            }
        }
    }
    @Test fun demoIsOfflineAndAnonymous() {
        val contents=demoFile.readText()
        listOf("https:","http:","Bearer ","secret","token","password","@").forEach { assertFalse(contents.contains(it,true)) }
        assertEquals("1 GiB",bytes(1073741824L))
    }
}
