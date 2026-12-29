package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BulkLabTest:PanelLab() {
    private val batch=setOf("atlas_batch_a","atlas_batch_b")
    private fun rows()=model.page!!.rows
    private fun selectUsers(choice:String) {
        check(rows().map {it.text("username")}.toSet()==batch && model.page!!.total==2)
        action("selection","select-page")
        check(model.selected.size==2)
        action("selection","bulk-"+choice)
        waitFor("form")
        check(model.form!!.count==2)
    }
    private fun search(term:String) {
        fill("search",term)
        tag("search").performImeAction()
        ready()
    }
    @Test fun selectedUsers() {
        signIn()
        users()
        check(model.page!!.total==1 && rows().single().text("username")=="atlas_android")
        for(name in batch) {
            tag("new-user").performClick()
            waitFor("field-username")
            fill("field-username",name)
            submit()
            waitFor("detail")
            backTo("users")
        }
        search("atlas_batch")
        selectUsers("UPDATE")
        click("include-description")
        fill("field-description","trial")
        reviewForm()
        discardEditedForm()
        check(rows().none {it.text("description")=="trial"})
        action("selection","select-none")
        selectUsers("UPDATE")
        click("include-description")
        fill("field-description","batch-updated")
        submit()
        reloadUntil { rows().size==2 && rows().all {it.text("description")=="batch-updated"} }
        selectUsers("SQUADS")
        pick("activeInternalSquads")
        submit()
        reloadUntil { rows().size==2 && rows().all { it.items("activeInternalSquads").size==1 } }
        val old=rows().associate { it.required("id") to java.time.Instant.parse(it.required("expireAt")) }
        selectUsers("EXTEND")
        fill("field-extendDays","2")
        submit()
        reloadUntil {
            rows().size==2 && rows().all {
                java.time.Instant.parse(it.required("expireAt"))==old.getValue(it.required("id")).plusSeconds(172800)
            }
        }
        selectUsers("RESET")
        confirmAction()
        reloadUntil { rows().size==2 && rows().all { it.text("lastTrafficResetAt").isNotEmpty() } }
        val links=rows().map {it.required("shortUuid")}
        selectUsers("REVOKE")
        confirmAction()
        reloadUntil { rows().size==2 && rows().none { it.required("shortUuid") in links } }
        search("")
        check(model.page!!.total==3)
        check(rows().single {it.text("username")=="atlas_android"}.text("description")=="web-reviewed")
    }

    @Test fun allUsers() {
        signIn()
        users()
        check(model.page!!.total==3 && rows().map { it.required("username") }.toSet()==batch+"atlas_android")
        val old=rows().associate { it.required("id") to java.time.Instant.parse(it.required("expireAt")) }
        action("all-users","all-UPDATE")
        waitFor("form")
        check(model.form!!.count==3)
        click("include-hwidDeviceLimit")
        fill("field-hwidDeviceLimit","9")
        submit()
        reloadUntil { rows().size==3 && rows().all { it.number("hwidDeviceLimit")==9L } }
        action("all-users","all-EXTEND")
        waitFor("field-extendDays")
        check(model.form!!.count==3)
        fill("field-extendDays","1")
        submit()
        reloadUntil {
            rows().size==3 && rows().all {
                java.time.Instant.parse(it.required("expireAt"))==old.getValue(it.required("id")).plusSeconds(86400)
            }
        }
        action("all-users","all-RESET")
        confirmAction()
        reloadUntil {rows().size==3 && rows().all {it.text("lastTrafficResetAt").isNotEmpty()}}
    }
    @Test fun removeSelectedUsers() {
        signIn()
        users()
        check(model.page!!.total==3)
        search("atlas_batch")
        selectUsers("DELETE")
        confirmAction()
        reloadUntil { model.page!!.total==0 }
        search("")
        check(rows().single().text("username")=="atlas_android")
    }
    private fun nodes() {
        tag("tab-NODES").performClick()
        waitFor("new-node")
        ready()
    }
    private fun selectNodes(which:String) {
        check(model.nodes!!.map {it.required("name")}.toSet()==setOf("Atlas Nordic","Atlas South"))
        action("node-tools","select-nodes")
        check(model.selected.size==2)
        action("node-tools",which)
        waitFor("form")
        check(model.form!!.count==2)
    }
    @Test fun bulkNodes() {
        signIn()
        nodes()
        check(model.nodes!!.single().text("name")=="Atlas Nordic")
        tag("new-node").performClick()
        waitFor("field-name")
        fill("field-name","Atlas South")
        fill("field-countryCode","IT")
        fill("field-address","192.0.2.42")
        pick("activeConfigProfileUuid")
        pick("activeInbounds")
        submit()
        waitFor("detail")
        backTo("nodes")
        selectNodes("bulk-nodes")
        click("include-tags")
        fill("field-tags","PAIRED")
        submit()
        reloadUntil { model.nodes!!.all { it.strings("tags")==listOf("PAIRED") } }
        selectNodes("bulk-profile")
        pick("activeConfigProfileUuid",1)
        pick("activeInbounds")
        submit()
        reloadUntil {
            model.nodes!!.map {it.child("configProfile").required("activeConfigProfileUuid")}.distinct().size==1
        }
        selectNodes("bulk-node-DISABLE")
        confirmAction()
        reloadUntil {model.nodes!!.all { it.flag("isDisabled") }}
        selectNodes("bulk-node-ENABLE")
        confirmAction()
        reloadUntil {model.nodes!!.none {it.flag("isDisabled")}}
        selectNodes("bulk-node-RESET_TRAFFIC")
        confirmAction()
        selectNodes("bulk-node-RESTART")
        confirmAction()
        action("node-tools","restart-all")
        waitFor("field-forceRestart")
        check(model.form!!.count==2)
        submit()
        val order=model.nodes!!.sortedBy { it.number("viewPosition") }.map { it.text("uuid") }
        action("node-tools","reorder-nodes")
        waitFor("down-0")
        click("down-0")
        submit()
        reloadUntil { model.nodes!!.sortedBy { it.number("viewPosition") }.map {it.text("uuid")}==order.reversed() }
    }
    @Test fun removeOneNode() {
        signIn()
        nodes()
        val target=model.nodes!!.single { it.text("name")=="Atlas South" }
        val label="node-"+target.required("id")
        tag("nodes").performScrollToNode(hasTestTag(label))
        tag(label).performClick()
        waitFor("detail")
        action("node-actions","node-DELETE")
        confirmAction()
        check(model.nodes!!.single().text("name")=="Atlas Nordic")
    }
}
