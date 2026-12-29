package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabTest:PanelLab() {
    @Test fun directLogin() {
        // A genuine discarded draft remains visible until a successful connection.
        fill("address","example.invalid")
        fill("credential","fixture-only-input")
        ui.runOnUiThread { model.deviceLocked() }
        waitFor("draft-discarded")
        // Preserve the server guard regression test without exposing an unsupported password form.
        ui.runOnUiThread { model.connect(LoginInput.prepare(address,auth.required("username"),auth.required("password")),false) }
        waitFor("error-ADMIN_RESTRICTED")
        check(!model.connected && !model.stored && model.session==null)
        tag("draft-discarded").assertExists()
        signIn("limited")
        check(model.session==SessionKind.API && !model.stored)
        tag("draft-discarded").assertDoesNotExist()
        check(ui.onAllNodesWithText(model.panelVersionLabel).fetchSemanticsNodes().isNotEmpty())
        tag("tab-USERS").performClick()
        ui.waitUntil(30000) { !model.busy }
        check(model.page!=null && model.error==null)
        tag("tab-NODES").performClick()
        ui.waitUntil(30000) { !model.busy }
        check(model.nodes!=null && model.error==null)
        ui.runOnUiThread { model.lock() }
        waitFor("credential")
        check(!model.connected && model.page==null && model.nodes==null && model.summary==null)
    }

    @Test fun userCreateEdit() {
        signIn("limited")
        users()
        val total=model.page!!.total
        tag("new-user").performClick()
        waitFor("field-username")
        fill("field-username","read_only_trial")
        reviewForm()
        tag("confirm").performClick()
        waitFor("error-FORBIDDEN")
        discardEditedForm()
        ui.runOnUiThread { model.logout() }
        waitFor("credential")
        signIn()
        users()
        check(total==model.page!!.total)
        check(model.page!!.rows.none { it.text("username")=="atlas_android" })
        tag("new-user").performClick()
        waitFor("field-username")
        fill("field-username","atlas_android")
        fill("field-tag","MOBILE")
        fill("field-email","atlas@example.invalid")
        fill("field-description","native-origin")
        fill("field-trafficLimitBytes","1.5")
        reviewForm()
        confirmForm()
        waitFor("detail")
        val created=model.detail!!
        check(created.text("username")=="atlas_android")
        check(created.number("trafficLimitBytes")==1610612736L)
        check(created.text("description")=="native-origin")
        tag("edit-user").performClick()
        waitFor("field-description")
        tag("field-username").assertDoesNotExist()
        fill("field-description","do-not-persist")
        discardEditedForm()
        tag("refresh").performClick()
        ready()
        check(model.detail!!.text("description")=="native-origin")
        tag("edit-user").performClick()
        waitFor("field-description")
        fill("field-description","android-reviewed")
        reviewForm()
        confirmForm()
        val after=model.detail!!
        check(after.text("description")=="android-reviewed")
        check(listOf("id","username","email","tag","expireAt","trafficLimitBytes","shortUuid","vlessUuid",
            "trojanPassword","ssPassword","activeInternalSquads","createdAt").all { after[it]==created[it] })
    }
    @Test fun userAfterWeb() {
        signIn()
        users()
        val record=chosenUser("atlas_android")
        check(record.text("description")=="web-reviewed")
        check(record.text("email")=="atlas@example.invalid")
        check(record.text("tag")=="MOBILE")
        fun action(which:String) {
            tag("user-actions").performClick()
            waitFor("action-"+which)
            tag("action-"+which).performClick()
            if(which=="EXTEND") {
                waitFor("field-days")
                fill("field-days","3")
                reviewForm()
            }
            waitFor("confirm")
            confirmForm()
        }
        action("DISABLE")
        check(model.detail!!.text("status")=="DISABLED")
        action("ENABLE")
        check(model.detail!!.text("status")=="ACTIVE")
        action("EXTEND")
        check(java.time.Duration.between(java.time.Instant.parse(record.required("expireAt")),
            java.time.Instant.parse(model.detail!!.required("expireAt"))).toDays()==3L)
        action("RESET")
        check(model.detail!!.child("userTraffic").number("usedTrafficBytes")==0L)
        action("PASSWORDS")
        check(model.detail!!.text("shortUuid")==record.text("shortUuid"))
        check(model.detail!!.text("vlessUuid")!=record.text("vlessUuid"))
        action("REVOKE")
        check(model.detail!!.text("shortUuid")!=record.text("shortUuid"))
        for(part in UserPart.entries) {
            click("part-$part")
            waitFor("user-data")
            ready()
            tag("back").performClick()
            waitFor("detail")
            ready()
        }
    }

    @Test fun nodeCreateEdit() {
        signIn()
        tag("tab-NODES").performClick()
        waitFor("new-node")
        ready()
        check(model.nodes!!.none { it.text("name")=="Atlas Nordic" })
        tag("new-node").performClick()
        waitFor("field-name")
        fill("field-name","Atlas Nordic")
        fill("field-countryCode","FI")
        fill("field-address","192.0.2.41")
        click("field-activeConfigProfileUuid")
        click("option-activeConfigProfileUuid-0")
        click("field-activeInbounds")
        if(ui.onAllNodesWithTag("option-activeInbounds-0").fetchSemanticsNodes().isNotEmpty())
            click("option-activeInbounds-0")
        reviewForm()
        confirmForm()
        waitFor("detail")
        val created=model.detail!!
        check(created.text("name")=="Atlas Nordic" && created.number("port")==2222L)
        tag("edit-node").performClick()
        waitFor("field-note")
        fill("field-note","android-node-review")
        reviewForm()
        confirmForm()
        val after=model.detail!!
        check(after.text("note")=="android-node-review")
        check(listOf("name","uuid","address","port","countryCode","configProfile","tags","createdAt").all { after[it]==created[it] })
    }

    private fun chosenNode():JsonObject {
        tag("tab-NODES").performClick()
        waitFor("new-node")
        ready()
        val node=model.nodes!!.single { it.text("name")=="Atlas Nordic" }
        val row="node-"+node.text("id")
        waitFor(row)
        tag(row).performClick()
        waitFor("detail")
        ready()
        return model.detail!!
    }
    @Test fun nodeAfterWeb() {
        signIn()
        val node=chosenNode()
        check(node.text("note")=="web-node-review")
        check(node.text("countryCode")=="FI" && node.text("address")=="192.0.2.41")
        tag("edit-node").performClick()
        waitFor("field-note")
        tag("field-note").assertTextContains("web-node-review")
        fill("field-note","discard")
        discardEditedForm()
        tag("refresh").performClick()
        ready()
        check(model.detail!!.text("note")=="web-node-review")
        fun action(which:NodeAction) {
            tag("node-actions").performClick()
            waitFor("node-"+which)
            tag("node-"+which).performClick()
            if(which==NodeAction.RESTART) {
                waitFor("field-forceRestart")
                reviewForm()
            }
            waitFor("confirm")
            confirmForm()
        }
        action(NodeAction.DISABLE)
        check(model.detail!!.flag("isDisabled"))
        action(NodeAction.ENABLE)
        check(!model.detail!!.flag("isDisabled"))
        action(NodeAction.RESET_TRAFFIC)
        check(model.detail!!.number("trafficUsedBytes")==0L)
        action(NodeAction.RESTART)
        check(model.detail!!.text("note")=="web-node-review")
    }
}
