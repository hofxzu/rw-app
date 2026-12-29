package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HostLabTest:PanelLab() {
    @Test fun createAndEdit() {
        createHost("Atlas Edge")
        checkAndEdit()
    }
    @Test fun independentCreation() {
        createHost("Atlas Standby")
        checkAndEdit()
        check(model.detail!!.text("remark")=="Atlas Standby")
        recordAction("record-delete")
        confirmAction()
        waitFor("catalog")
        check(model.records!!.none { it.text("remark")=="Atlas Standby" })
    }
    private fun createHost(name:String) {
        signIn()
        openArea(Area.HOST)
        check(model.records!!.none {it.text("remark")==name})
        tag("record-create").performClick()
        waitFor("field-remark")
        fill("field-remark",name)
        pick("configProfileUuid")
        pick("configProfileInboundUuid")
        fill("field-address","192.0.2.45")
        val port=model.form!!.fields.single { it.name=="configProfileInboundUuid" }.options.first().port
        if(port==null)fill("field-port","8443")else tag("field-port").assertTextContains(port,substring=true)
        fill("field-tags","LAB")
        links()
        fill("field-serverDescription","Android")
        fill("field-muxParams","""{"enabled":false}""")
        fill("field-mapper","""{"base64":[{"op":"unset","to":"test"}]}""")
        submit()
        waitFor("record")
    }
    private fun links() {
        pick("nodes")
        pick("mode",1)
        pick("squads")
        pick("alpn",3)
        tag("field-alpn").assertTextContains("h2,http/1.1",substring=true)
        for(key in listOf("nodes","squads","mode")){
            val options=model.form!!.fields.single {it.name==key}.options
            tag("field-$key").assertTextContains(options[if(key=="mode")1 else 0].name.ru,substring=true)
        }
    }
    @Test fun completeFields() {
        signIn()
        openArea(Area.HOST)
        openRecord("Atlas Edge")
        val row=model.detail!!
        check(row.flag("isDisabled") && row.text("alpn").isEmpty() && row.strings("nodes").isEmpty())
        check(row.child("internalSquads").strings("squads").isEmpty() && row.text("path").isEmpty())
        tag("record-edit").performClick()
        waitFor("field-alpn")
        links()
        submit()
        checkAndEdit()
    }
    private fun checkAndEdit() {
        val first=model.detail!!
        check(first.flag("isDisabled") && first.text("alpn")=="h2,http/1.1")
        check(first.child("internalSquads").text("mode")=="ALLOW_ONLY")
        check(first.strings("nodes").size==1 && first.child("internalSquads").strings("squads").size==1)
        tag("record-edit").performClick()
        waitFor("field-path")
        fill("field-path","/test")
        discardEditedForm()
        tag("refresh").performClick()
        ready()
        check(model.detail!!.text("path").isBlank())
        tag("record-edit").performClick()
        waitFor("field-path")
        fill("field-path","/android")
        submit()
        val changed=model.detail!!
        check(changed.text("path")=="/android")
        check(first.exclude("path","updatedAt")==changed.exclude("path","updatedAt"))
    }

    @Test fun verifyWeb() {
        signIn()
        openArea(Area.HOST)
        openRecord("Atlas Web")
        val host=model.detail!!
        check(host.text("path")=="/android" && host.text("alpn")=="h2,http/1.1")
        check(host.strings("nodes").size==1 && host.child("internalSquads").strings("squads").size==1)
        tag("record-edit").performClick()
        waitFor("field-remark")
        tag("field-remark").assertTextContains("Atlas Web",substring=true)
        tag("cancel").performClick()
    }

    private fun selectHosts(choice:String) {
        check(model.records!!.size==2)
        action("host-selection","select-hosts")
        check(model.selected.size==2)
        action("host-selection",choice)
        waitFor("form")
        check(model.form!!.count==2)
    }

    @Test fun cloneBulk() {
        signIn()
        openArea(Area.HOST)
        check(model.records!!.size==1)
        openRecord("Atlas Web")
        val initial=model.detail!!.required("uuid")
        recordAction("clone-host")
        confirmAction()
        waitFor("record")
        check(model.detail!!.required("uuid")!=initial)
        backTo("catalog")
        selectHosts("bulk-hosts")
        click("include-tags")
        fill("field-tags","BOTH")
        submit()
        check(model.records!!.all {it.strings("tags")==listOf("BOTH")})
        selectHosts("hosts-ENABLE")
        confirmAction()
        check(model.records!!.none {it.flag("isDisabled")})
        selectHosts("hosts-DISABLE")
        confirmAction()
        check(model.records!!.all {it.flag("isDisabled")})
        val before=model.records!!.sortedBy {it.number("viewPosition")}.map {it.required("uuid")}
        action("record-menu","record-order")
        waitFor("down-0")
        click("down-0")
        submit()
        check(model.records!!.sortedBy {it.number("viewPosition")}.map {it.required("uuid")}==before.reversed())
    }

    @Test fun deleteHosts() {
        signIn()
        openArea(Area.HOST)
        val copy=model.records!!.single {it.text("remark")!="Atlas Web"}
        check(copy.strings("tags")==listOf("BOTH"))
        openRecord(copy.required("remark"))
        recordAction("record-delete")
        confirmAction()
        waitFor("catalog")
        check(model.records!!.single().text("remark")=="Atlas Web")
        openRecord("Atlas Web")
        recordAction("clone-host")
        confirmAction()
        backTo("catalog")
        selectHosts("hosts-DELETE")
        confirmForm()
        check(model.records!!.isEmpty())
    }
}
