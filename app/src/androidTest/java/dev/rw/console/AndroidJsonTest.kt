package dev.rw.console

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidJsonTest {
    @Test fun nestingBoundaryAndWriteOutcomeOnArt() {
        fun document(depth:Int)="[".repeat(depth)+"0"+"]".repeat(depth)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            check(parseBoundedJson(document(JSON_NESTING_LIMIT)) is JsonArray)
            try {
                parseBoundedJson(document(JSON_NESTING_LIMIT+1))
                error("Expected depth rejection")
            } catch(_:SerializationException) {}
        }
        val requests=AtomicInteger()
        val oversized="""{"response":${document(2048)}}"""
        val local=defaultHttp().addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(oversized.toResponseBody()).build()
        }
        val api=HttpsGateway(Profile.create("https://fixture.invalid","instrumentation-fixture"),local)
        runBlocking {
            for((method,expected) in listOf("GET" to Fault.FORMAT,"POST" to Fault.UNKNOWN_WRITE)) {
                try {
                    api.exchange(method,"users")
                    error("Expected rejected response")
                } catch(p:Problem) { check(p.fault==expected) }
            }
        }
        check(requests.get()==2)
    }
}
