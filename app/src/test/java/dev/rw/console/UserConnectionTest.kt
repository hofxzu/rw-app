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
import java.util.concurrent.TimeUnit

/** Subscription link and connection key reads use the official read-only endpoints only. */
class UserConnectionTest {
    private fun obj(s:String)=Json.parseToJsonElement(s).obj()
    private fun expect(f:Fault,block:suspend ()->Unit) {
        try { runBlocking { block() }; fail("Expected $f") } catch(e:Problem) { assertEquals(f,e.fault) }
    }
    private fun https(run:(MockWebServer,HttpsGateway)->Unit) {
        val cert=HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverKeys=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientKeys=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverKeys.sslSocketFactory(),false)
            server.start()
            val builder=OkHttpClient.Builder().readTimeout(2500,TimeUnit.MILLISECONDS).callTimeout(5,TimeUnit.SECONDS)
                .sslSocketFactory(clientKeys.sslSocketFactory(),clientKeys.trustManager)
            run(server,HttpsGateway(Profile.create(server.url("/").toString(),"synthetic-credential"),builder))
        }
    }

    @Test fun partsKeepTheOfficialReadOnlyPaths() {
        assertEquals("subscriptions/by-id/1001",UserPart.SUBSCRIPTION.path("1001"))
        assertEquals("subscriptions/connection-keys/1001",UserPart.KEYS.path("1001"))
    }

    @Test fun subscriptionLinkIsTakenFromTheResponseOnlyWhenFound() {
        assertEquals("rw-fixture-sub.invalid",obj("""{"isFound":true,"subscriptionUrl":"rw-fixture-sub.invalid"}""").subscriptionLink())
        for(raw in listOf(
            """{"isFound":false,"subscriptionUrl":"rw-fixture-sub.invalid"}""",
            """{"isFound":true}""",
            """{"isFound":true,"subscriptionUrl":null}""",
            """{"isFound":true,"subscriptionUrl":""}""",
            """{"isFound":true,"subscriptionUrl":"   "}""",
            """{"isFound":true,"subscriptionUrl":7}""",
            """{"isFound":true,"subscriptionUrl":{"value":"rw-fixture-sub.invalid"}}""",
            """{}"""
        )) assertNull(raw,obj(raw).subscriptionLink())
    }

    @Test fun unsupportedLinkAndKeyEntriesAreNeverRendered() {
        assertEquals(listOf("rw-fixture-link"),privateStrings(obj("""{"links":["rw-fixture-link"]}""")["links"]))
        for(raw in listOf("""{"links":[]}""","""{"links":null}""","""{}""","""{"links":"rw-fixture-link"}""",
            """{"links":[1,true,null,{"url":"rw-fixture-link"},"", "  "]}"""))
            assertEquals(raw,emptyList<String>(),privateStrings(obj(raw)["links"]))
        val mixed=obj("""{"links":["rw-fixture-link",3,null,"",{"url":"rw-fixture-hidden"}]}""")
        assertEquals(listOf("rw-fixture-link"),privateStrings(mixed["links"]))
        assertFalse(privateStrings(mixed["links"]).any { it.contains("rw-fixture-hidden") })
        assertEquals(listOf("rw-fixture-ss"),privateStringValues(obj("""{"ssConfLinks":{"Demo":"rw-fixture-ss"}}""")["ssConfLinks"]))
        val nested=obj("""{"ssConfLinks":{"Demo":"rw-fixture-ss","Bad":{"link":"rw-fixture-hidden"},"Empty":"","Number":5}}""")
        assertEquals(listOf("rw-fixture-ss"),privateStringValues(nested["ssConfLinks"]))
        for(raw in listOf("""{"ssConfLinks":{}}""","""{"ssConfLinks":[]}""","""{"ssConfLinks":null}""","""{}"""))
            assertEquals(raw,emptyList<String>(),privateStringValues(obj(raw)["ssConfLinks"]))
    }

    @Test fun connectionKeysSplitIntoTheThreeOfficialGroups() {
        val data=obj("""{"enabledKeys":["rw-fixture-enabled"],"hiddenKeys":[],"disabledKeys":["rw-fixture-disabled",{"key":"rw-fixture-hidden"}]}""")
        assertEquals(listOf("rw-fixture-enabled"),privateStrings(data["enabledKeys"]))
        assertEquals(emptyList<String>(),privateStrings(data["hiddenKeys"]))
        assertEquals(listOf("rw-fixture-disabled"),privateStrings(data["disabledKeys"]))
        assertEquals(emptyList<String>(),privateStrings(data["missing"]))
    }

    @Test fun subscriptionAndKeysAreReadOverHttpsAtTheDocumentedPaths() = https { server,api ->
        val link="rw-fixture-sub.invalid"
        server.enqueue(MockResponse().setBody("""{"response":{"isFound":true,"subscriptionUrl":"$link",
            "links":["rw-fixture-link"],"ssConfLinks":{"Demo":"rw-fixture-ss"},"user":{"username":"fixture"}}}"""))
        val subscription=runBlocking { api.get(UserPart.SUBSCRIPTION.path("1001")).obj() }
        assertEquals(link,subscription.subscriptionLink())
        assertEquals(listOf("rw-fixture-link"),privateStrings(subscription["links"]))
        assertEquals(listOf("rw-fixture-ss"),privateStringValues(subscription["ssConfLinks"]))
        assertEquals("/api/subscriptions/by-id/1001",server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""{"response":{"enabledKeys":["rw-fixture-enabled"],"hiddenKeys":[],"disabledKeys":[]}}"""))
        val keys=runBlocking { api.get(UserPart.KEYS.path("1001")).obj() }
        assertEquals(listOf("rw-fixture-enabled"),privateStrings(keys["enabledKeys"]))
        assertEquals("/api/subscriptions/connection-keys/1001",server.takeRequest().path)
    }

    @Test fun missingScopeAndEmptyAnswersStayReadableStates() = https { server,api ->
        // A token without subscriptions:by-id must not be bypassed: the read stops with FORBIDDEN.
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Forbidden resource"}"""))
        expect(Fault.FORBIDDEN) { api.get(UserPart.SUBSCRIPTION.path("1001")) }
        assertEquals("/api/subscriptions/by-id/1001",server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"User not found"}"""))
        expect(Fault.MISSING) { api.get(UserPart.KEYS.path("1001")) }
        assertEquals("/api/subscriptions/connection-keys/1001",server.takeRequest().path)
        // The panel answered without a subscription: no link and no guessed value.
        server.enqueue(MockResponse().setBody("""{"response":{"isFound":false,"subscriptionUrl":"","links":[],"ssConfLinks":{}}}"""))
        val empty=runBlocking { api.get(UserPart.SUBSCRIPTION.path("1001")).obj() }
        assertNull(empty.subscriptionLink())
        assertEquals(emptyList<String>(),privateStrings(empty["links"]))
        assertEquals(emptyList<String>(),privateStringValues(empty["ssConfLinks"]))
        server.takeRequest()
        // A blank or non-object answer is a format error, never an empty link.
        server.enqueue(MockResponse().setBody("""{"response":null}"""))
        expect(Fault.FORMAT) { api.get(UserPart.SUBSCRIPTION.path("1001")).obj() }
    }
}
