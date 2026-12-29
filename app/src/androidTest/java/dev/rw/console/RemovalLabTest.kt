package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemovalLabTest:PanelLab() {
    @Test fun devices() {
        signIn()
        users()
        val subject=chosenUser("atlas_android").number("id")
        check(subject>0)
        click("part-HWID")
        waitFor("user-data")
        ready()
        check(model.partData!!.items("devices").isEmpty())
        // Fixtures only. The pinned Web UI does not offer a form for adding an HWID.
        val service=HttpsGateway(Profile.create(address,auth.required("token")),transport())
        runBlocking {
            check(service.get("users/$subject").obj().text("username")=="atlas_android")
            for(n in 1..3) {
                val res=service.exchange("POST","hwid/devices",body=buildJsonObject {
                    put("hwid","Atlas-Mock-000$n");put("userId",subject)
                    put("platform","Android");put("deviceModel","Synthetic $n")
                }).obj()
                check(res.number("total")==n.toLong())
            }
        }
        tag("refresh").performClick()
        ready()
        val before=model.partData!!.items("devices").map {it.required("hwid")}
        check(before.size==3)
        ui.onAllNodesWithText("Удалить").onFirst().performClick()
        waitFor("confirm")
        check(model.form!!.count==1)
        val target=model.form!!.prepare(emptyMap()).request.body!!.required("hwid")
        check(target in before)
        confirmForm()
        check(model.partData!!.items("devices").map {it.required("hwid")}.toSet()==before.toSet()-target)
        ui.onNodeWithText("Удалить все").performClick()
        waitFor("confirm")
        check(model.form!!.count==2)
        confirmForm()
        check(model.partData!!.items("devices").isEmpty())
    }
    private fun create(name:String) {
        check(model.page!!.rows.none {it.text("username")==name})
        tag("new-user").performClick()
        waitFor("field-username")
        fill("field-username",name)
        submit()
        waitFor("detail")
        check(model.detail!!.text("username")==name)
    }
    @Test fun singleAndStatus() {
        signIn()
        users()
        check(model.page!!.total==1 && model.page!!.rows.single().text("username")=="atlas_android")
        create("atlas_once")
        action("user-actions","action-DELETE")
        waitFor("confirm")
        tag("cancel").performClick()
        tag("refresh").performClick()
        ready()
        check(model.detail!!.text("username")=="atlas_once")
        action("user-actions","action-DELETE")
        confirmAction()
        waitFor("users")
        check(model.page!!.total==1 && model.page!!.rows.single().text("username")=="atlas_android")
        create("atlas_disabled")
        action("user-actions","action-DISABLE")
        confirmAction()
        check(model.detail!!.text("status")=="DISABLED")
        backTo("users")
        check(model.page!!.total==2 && model.page!!.rows.single {it.text("status")=="DISABLED"}.text("username")=="atlas_disabled")
        action("all-users","delete-DISABLED")
        waitFor("confirm")
        check(model.form!!.count==1)
        confirmForm()
        reloadUntil { model.page!!.total==1 && model.page!!.rows.single().text("username")=="atlas_android" }
    }
}
