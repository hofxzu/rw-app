package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

/** Faults are injected only in the Android test client. Real mutations require the disposable lab. */
@RunWith(AndroidJUnit4::class)
class FailureLabTest:PanelLab() {
    @Test fun connectionRecoversOnRefresh() {
        val base=transport
        val offline=AtomicBoolean(false)
        transport={ base().addInterceptor { chain ->
            if(offline.get())throw IOException("Test route unavailable")
            chain.proceed(chain.request())
        } }
        signIn("limited")
        users()
        offline.set(true)
        tag("refresh").performClick()
        waitFor("error-NETWORK")
        check(model.connected && model.session==SessionKind.API)
        offline.set(false)
        tag("refresh").performClick()
        ready()
        check(model.connected && model.page!=null)
        tag("error-NETWORK").assertDoesNotExist()
    }

    @Test fun timeoutAfterServerCommit() {
        val base=transport
        val attempts=AtomicInteger()
        val accepted=AtomicBoolean()
        transport={ base().addInterceptor { chain ->
            val request=chain.request()
            if(request.method=="POST" && request.url.encodedPath=="/api/users") {
                if(attempts.incrementAndGet()>1)throw IOException("Unexpected repeated create")
                chain.proceed(request).use { accepted.set(it.isSuccessful) }
                throw SocketTimeoutException("Lost reply in test client")
            }
            chain.proceed(request)
        } }
        signIn()
        users()
        val before=model.page!!.total
        val name="fixture_lost_reply"
        check(model.page!!.rows.none {it.text("username")==name})
        tag("new-user").performClick()
        waitFor("field-username")
        fill("field-username",name)
        reviewForm()
        tag("confirm").performClick()
        waitFor("error-UNKNOWN_WRITE")
        check(accepted.get() && model.previousOperationUnknown)
        tag("confirm").assertDoesNotExist()
        tag("cancel").performClick()
        ready()
        check(model.page!!.total==before+1)
        check(model.page!!.rows.count {it.text("username")==name}==1)
        waitFor("unknown-write-ack")
        tag("unknown-write-ack").performClick()
        ui.waitForIdle()
        check(!model.previousOperationUnknown && attempts.get()==1)
    }

    @Test fun templateConflictBlocksSave() {
        val base=transport
        val patches=AtomicInteger()
        transport={ base().addInterceptor { chain ->
            if(chain.request().method=="PATCH")patches.incrementAndGet()
            chain.proceed(chain.request())
        } }
        signIn()
        openArea(Area.TEMPLATE)
        if(model.templateType!="XRAY_JSON")action("template-type","choose-XRAY_JSON")
        openRecord("Atlas JSON Web")
        val before=model.detail!!
        fun doc(label:String)="""{"outbounds":[{"tag":"$label","protocol":"freedom"}]}"""
        check(before["templateJson"]==parseBoundedJson(doc("WEB")))
        tag("record-edit").performClick()
        waitFor("field-templateJson")
        fill("field-templateJson",doc("PENDING"))
        reviewForm()
        val other=HttpsGateway(Profile.create(address,auth.required("token")),base())
        val expected=parseBoundedJson(doc("OTHER"))
        runBlocking {
            patchRecord(Area.TEMPLATE,before,buildJsonObject {put("templateJson",expected)}).send(other)
        }
        tag("confirm").performClick()
        waitFor("error-STALE_FORM")
        tag("confirm").assertDoesNotExist()
        tag("cancel").performClick()
        ready()
        check(patches.get()==0 && model.detail!!["templateJson"]==expected)
    }
}
