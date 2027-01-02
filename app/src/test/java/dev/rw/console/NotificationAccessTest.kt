package dev.rw.console

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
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

    @Test fun expandedReadsMatchThePinnedGetContractAndRequireAnExplicitSelection()=runBlocking {
        val contract=Json.parseToJsonElement(File("../docs/contract.json").readText()).arr().map { it.obj() }
        for(source in AlertSource.entries) {
            val row=contract.single { it.text("path")=="/api/"+source.path && it.text("method")=="GET" }
            assertEquals("read",row.text("kind"))
            assertEquals("api",row.text("role"))
            assertEquals(source.scope,row.text("scope"))
        }
        val key=AlertCredential.prepare(account(),token(second,""","scopes":["hwid-user-devices:list"]"""),true)
        val client=OkHttpClient.Builder().addInterceptor { error("Unexpected network access") }
        val api=NotificationGateway(key.forScan(setOf(AlertSource.BILLING,AlertSource.DEVICES)),client)
        suspend fun blocked(path:String,query:Map<String,String> = emptyMap()) {
            assertTrue(runCatching { api.get(path,query) }.exceptionOrNull() is IllegalArgumentException)
        }
        for(path in listOf("nodes","users","system/metadata","hwid/devices/42","hwid/devices/stats",
            "infra-billing/providers","subscription-settings","external-squads","hwid/devices?start=0"))
            blocked(path)
        blocked("infra-billing/nodes",mapOf("size" to "1"))
        assertEquals(Fault.FORBIDDEN,(runCatching { api.get("infra-billing/nodes") }.exceptionOrNull() as Problem).fault)
        val page=alertDeviceQuery(0)
        for(query in listOf(emptyMap(),page+("filters" to "[]"),page+("sorting" to "[]"),
            page+("start" to "1"),page+("size" to "1001")))blocked("hwid/devices",query)
        assertTrue(runCatching { api.exchange("POST","hwid/devices",page) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun https(
        routes:Set<AlertSource> = setOf(AlertSource.NODES,AlertSource.USERS),
        block:suspend (MockWebServer,(Long)->NotificationGateway)->Unit
    ) {
        val cert=HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverKeys=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientKeys=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverKeys.sslSocketFactory(),false)
            server.start()
            val user=account(server.url("/").toString())
            fun reader(exp:Long)=NotificationGateway(
                AlertCredential.prepare(user,token(second,exp=exp),true).forScan(routes),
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

    @Test fun anUnknownClientErrorIsNotEvidenceOfAPanelOutage()=https { server,reader ->
        for((code,fault) in listOf(418 to Fault.VALIDATION,429 to Fault.RATE_LIMIT,503 to Fault.SERVER)) {
            server.enqueue(MockResponse().setResponseCode(code))
            val problem=runCatching { reader(4102444800L).get("nodes") }.exceptionOrNull() as Problem
            assertEquals(fault,problem.fault)
        }
    }

    @Test fun standaloneHealthUsesOneSmallAuthenticatedMetadataRead()=https(setOf(AlertSource.METADATA)) { server,reader ->
        val settings=AlertSettings(true,setOf(AlertTopic.ACCESS,AlertTopic.PANEL))
        server.enqueue(MockResponse().setBody(
            """{"response":{"version":"$PANEL_VERSION","git":{"backend":{"commitSha":"$STABLE_BACKEND_SHA"}}}}"""))
        val api=reader(4102444800L)
        val result=api.pollAlerts(settings,0,java.time.Instant.now()).withPanel(validated=true)
        assertEquals(setOf(AlertSource.METADATA),result.succeeded)
        assertTrue(result.samples.all { it.crossing(null)==null })
        val request=server.takeRequest()
        assertEquals("/api/system/metadata",request.path)
        assertEquals("Bearer "+token(second),request.getHeader("Authorization"))
        assertTrue(runCatching { api.get("nodes") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(1,server.requestCount)
    }

    @Test fun billingAndDeviceQueriesAreFixedBoundedAndUseOnlyTheBackgroundBearer()=
        https(setOf(AlertSource.BILLING,AlertSource.DEVICES,AlertSource.HWID_SETTINGS,AlertSource.SQUADS)) { server,reader ->
            val api=reader(4102444800L)
            suspend fun verify(path:String,query:Map<String,String> = emptyMap()) {
                server.enqueue(MockResponse().setBody("""{"response":{}}"""))
                api.get(path,query)
                val request=server.takeRequest()
                assertEquals("GET",request.method)
                assertEquals("Bearer "+token(second),request.getHeader("Authorization"))
                assertNull(request.getHeader("Cookie"))
                val url=checkNotNull(request.requestUrl)
                assertEquals("/api/$path",url.encodedPath)
                assertEquals(query,url.queryParameterNames.associateWith(url::queryParameter))
                assertTrue(runCatching { api.get(path,query) }.exceptionOrNull() is IllegalArgumentException)
            }
            for(path in listOf("infra-billing/nodes","subscription-settings","external-squads"))verify(path)
            repeat(ALERT_DEVICE_PASSES) {
                repeat(ALERT_DEVICE_PAGES) { index ->
                    verify("hwid/devices",alertDeviceQuery(index*ALERT_DEVICE_PAGE_SIZE))
                }
                api.devicePassComplete()
            }
            assertTrue(runCatching { api.get("hwid/devices",alertDeviceQuery(0)) }
                .exceptionOrNull() is IllegalArgumentException)
            assertEquals(3+ALERT_DEVICE_REQUESTS,server.requestCount)
        }

    private fun deviceRow(user:Int,code:String)=buildJsonObject {
        put("userId",user);put("hwid",code)
        put("createdAt","2028-04-15T12:00:00Z");put("updatedAt","2028-04-15T12:00:00Z")
    }
    private fun deviceBody(devices:List<JsonObject>,start:Int,total:Int=devices.size)=buildJsonObject {
        put("response",buildJsonObject {
            put("total",total)
            put("devices",JsonArray(devices.drop(start).take(ALERT_DEVICE_PAGE_SIZE)))
        })
    }.toString()

    @Test fun realGatewayPollWalksShortListsTwiceAndResumesAtNextPage()=
        https(setOf(AlertSource.DEVICES)) { server,reader ->
            val settings=AlertSettings(enabled=true,topics=setOf(AlertTopic.NEW_DEVICE))
            val now=java.time.Instant.parse("2028-04-15T12:00:00Z")
            suspend fun poll(devices:List<JsonObject>,expected:List<Int>) {
                for(start in expected)server.enqueue(MockResponse().setBody(deviceBody(devices,start)))
                val result=reader(4102444800L).pollAlerts(settings,0,now)
                assertNull(result.fault)
                assertFalse(result.oversized)
                assertTrue(result.incomplete.isEmpty())
                assertEquals(devices.size,result.devices?.owners?.size)
                assertEquals(expected,List(expected.size) {
                    val request=server.takeRequest()
                    assertEquals("GET",request.method)
                    assertEquals("Bearer "+token(second),request.getHeader("Authorization"))
                    assertNull(request.getHeader("Cookie"))
                    assertEquals(0L,request.bodySize)
                    val url=checkNotNull(request.requestUrl)
                    assertEquals("/api/hwid/devices",url.encodedPath)
                    val start=url.queryParameter("start")!!.toInt()
                    assertEquals(alertDeviceQuery(start),url.queryParameterNames.associateWith(url::queryParameter))
                    start
                })
            }
            for(size in listOf(0,1,333,500))
                poll((1..size).map { deviceRow(1,"fixture-$it") },listOf(0,0))
            poll((1..ALERT_DEVICE_PAGE_SIZE+1).map { deviceRow(1,"fixture-$it") },listOf(0,500,0,500))
            val full=List(ALERT_DEVICE_PAGES*ALERT_DEVICE_PASSES) {
                (it%ALERT_DEVICE_PAGES)*ALERT_DEVICE_PAGE_SIZE
            }
            poll((1..ALERT_DEVICE_LIMIT).map { deviceRow(1,"fixture-$it") },full)
            assertEquals(4*2+4+ALERT_DEVICE_REQUESTS,server.requestCount)
        }

    @Test fun realGatewayPollNeverPublishesDifferentDevicePasses()=
        https(setOf(AlertSource.DEVICES)) { server,reader ->
            val settings=AlertSettings(enabled=true,topics=setOf(AlertTopic.NEW_DEVICE))
            val now=java.time.Instant.parse("2028-04-15T12:00:00Z")
            val original=(1..ALERT_DEVICE_PAGE_SIZE+1).map { deviceRow(1,"fixture-$it") }
            val changed=original.toMutableList().also { it[250]=deviceRow(1,"fixture-replacement") }
            for((devices,start) in listOf(original to 0,original to ALERT_DEVICE_PAGE_SIZE,
                changed to 0,changed to ALERT_DEVICE_PAGE_SIZE))
                server.enqueue(MockResponse().setBody(deviceBody(devices,start)))
            val result=reader(4102444800L).pollAlerts(settings,0,now)
            assertNull(result.fault)
            assertNull(result.devices)
            assertTrue(result.samples.isEmpty())
            assertEquals(setOf(AlertSource.DEVICES),result.incomplete)
            assertEquals(listOf(0,500,0,500),List(4) {
                val request=server.takeRequest()
                assertEquals("GET",request.method)
                request.requestUrl!!.queryParameter("start")!!.toInt()
            })
            assertEquals(4,server.requestCount)
        }

    @Test fun realGatewayPollRejectsDuplicateChangedTotalAndFailedDevicePages()=
        https(setOf(AlertSource.DEVICES)) { server,reader ->
            val settings=AlertSettings(enabled=true,topics=setOf(AlertTopic.NEW_DEVICE))
            val now=java.time.Instant.parse("2028-04-15T12:00:00Z")
            suspend fun poll(fault:Fault,requests:Int) {
                val result=reader(4102444800L).pollAlerts(settings,0,now)
                assertEquals(fault,result.fault)
                assertNull(result.devices)
                assertTrue(result.samples.isEmpty())
                repeat(requests) {
                    val request=server.takeRequest()
                    assertEquals("GET",request.method)
                    assertEquals("/api/hwid/devices",request.requestUrl!!.encodedPath)
                }
            }
            server.enqueue(MockResponse().setBody(buildJsonObject {
                put("response",buildJsonObject {
                    put("total",2)
                    put("devices",JsonArray(listOf(deviceRow(1,"duplicate"),deviceRow(1,"duplicate"))))
                })
            }.toString()))
            poll(Fault.FORMAT,1)
            val first=(1..ALERT_DEVICE_PAGE_SIZE).map { deviceRow(1,"fixture-$it") }
            server.enqueue(MockResponse().setBody(deviceBody(first,0,total=ALERT_DEVICE_PAGE_SIZE+1)))
            server.enqueue(MockResponse().setBody(deviceBody(first,ALERT_DEVICE_PAGE_SIZE,total=ALERT_DEVICE_PAGE_SIZE)))
            poll(Fault.COUNT_CHANGED,2)
            server.enqueue(MockResponse().setBody(deviceBody(first,0,total=ALERT_DEVICE_PAGE_SIZE+1)))
            server.enqueue(MockResponse().setResponseCode(503))
            poll(Fault.SERVER,2)
            assertEquals(5,server.requestCount)
        }

    @Test fun realGatewayRefusesEarlyDeviceRestartAndThirdPass()=
        https(setOf(AlertSource.DEVICES)) { server,reader ->
            suspend fun rejected(block:suspend ()->Unit) {
                assertTrue(runCatching { block() }.exceptionOrNull() is IllegalArgumentException)
            }
            suspend fun accept(api:NotificationGateway,start:Int) {
                server.enqueue(MockResponse().setBody("""{"response":{"total":0,"devices":[]}}"""))
                api.get("hwid/devices",alertDeviceQuery(start))
                val request=server.takeRequest()
                assertEquals("GET",request.method)
                assertEquals(start.toString(),request.requestUrl!!.queryParameter("start"))
            }
            val api=reader(4102444800L)
            accept(api,0)
            rejected { api.get("hwid/devices",alertDeviceQuery(0)) }
            rejected { api.get("hwid/devices",alertDeviceQuery(1000)) }
            assertEquals(1,server.requestCount)
            accept(api,500)
            api.devicePassComplete()
            accept(api,0)
            rejected { api.get("hwid/devices",alertDeviceQuery(0)) }
            accept(api,500)
            api.devicePassComplete()
            val before=server.requestCount
            rejected { api.get("hwid/devices",alertDeviceQuery(0)) }
            rejected { api.get("hwid/devices",alertDeviceQuery(500)) }
            rejected { api.devicePassComplete() }
            assertEquals(before,server.requestCount)
            val full=reader(4102444800L)
            repeat(ALERT_DEVICE_PASSES) {
                repeat(ALERT_DEVICE_PAGES) { index ->
                    accept(full,index*ALERT_DEVICE_PAGE_SIZE)
                }
                full.devicePassComplete()
            }
            val total=server.requestCount
            assertEquals(4+ALERT_DEVICE_REQUESTS,total)
            rejected { full.get("hwid/devices",alertDeviceQuery(0)) }
            rejected { full.devicePassComplete() }
            assertEquals(total,server.requestCount)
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

    @Test fun revokedAndInsufficientTokensCannotRunTheOnlySelectedRead()=https { server,reader ->
        for((status,fault) in listOf(401 to Fault.UNAUTHORIZED,403 to Fault.FORBIDDEN)) {
            server.enqueue(MockResponse().setResponseCode(status))
            val error=runCatching {
                reader(4102444800L).pollAlerts(AlertSettings(enabled=true,topics=setOf(AlertTopic.NODES)),0,java.time.Instant.now())
            }.exceptionOrNull() as Problem
            assertEquals(fault,error.fault)
            assertTrue(error.fault.stopsMonitoring)
            assertEquals("/api/nodes",server.takeRequest().path)
        }
        assertEquals(2,server.requestCount)
    }
}
