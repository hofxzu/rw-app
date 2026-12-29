package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogLabTest:PanelLab() {
    @Test fun internalCreate() {
        signIn()
        createItem(Area.INTERNAL,"Atlas Internal")
        submit()
        waitFor("record")
        check(model.detail!!.items("inbounds").isEmpty())
        tag("record-edit").performClick()
        waitFor("field-inbounds")
        pick("inbounds")
        submit()
        check(model.detail!!.items("inbounds").size==1)
        tagItem()
        recordAction("rename")
        waitFor("field-name")
        fill("field-name","Atlas Internal A")
        submit()
        check(model.detail!!.text("name")=="Atlas Internal A")
        check(model.detail!!.items("inbounds").size==1)
    }
    @Test fun externalCreate() {
        signIn()
        createItem(Area.EXTERNAL,"Atlas External")
        submit()
        waitFor("record")
        tagItem()
        openSubform("squad-SETTINGS")
        click("field-use-randomizeHosts")
        click("field-randomizeHosts")
        submit()
        check(model.detail!!.child("subscriptionSettings").flag("randomizeHosts"))
        openSubform("squad-HOSTS")
        click("field-use-serverDescription")
        fill("field-serverDescription","Synthetic")
        tag("field-serverDescription").assertTextContains("Synthetic")
        submit()
        check(model.detail!!.child("hostOverrides").text("serverDescription")=="Synthetic")
        openSubform("squad-HWID")
        click("field-override")
        fill("field-fallbackDeviceLimit","8")
        submit()
        check(model.detail!!.child("hwidSettings").number("fallbackDeviceLimit")==8L)
        openSubform("squad-REMARKS")
        click("field-override")
        fill("field-expiredUsers","Fixture expired")
        submit()
        check(model.detail!!.child("customRemarks").strings("expiredUsers")==listOf("Fixture expired"))
        openSubform("squad-HEADERS")
        click("add-header")
        fill("header-0","X-Lab")
        fill("value-0","fixture")
        fill("field-responseHeadersRemove","x-lab-old")
        submit()
        check(model.detail!!.child("responseHeadersAdd").text("x-lab")=="fixture")
        check(model.detail!!.strings("responseHeadersRemove")==listOf("x-lab-old"))
        check(model.detail!!.child("hwidSettings").number("fallbackDeviceLimit")==8L)
        check(model.detail!!.child("subscriptionSettings").flag("randomizeHosts"))
        check(model.detail!!.child("hostOverrides").text("serverDescription")=="Synthetic")
        for(tab in listOf("TEMPLATES","SUBPAGE")) {
            openSubform("squad-"+tab)
            tag("cancel").performClick()
        }
    }
    @Test fun profileCreate() {
        signIn()
        createItem(Area.PROFILE,"Atlas Profile")
        submit()
        waitFor("record")
        val before=model.detail!!
        check(before.items("inbounds").size==1)
        val config=before.child("config")
        val changed=config.withFields("log" to buildJsonObject { put("loglevel","warning") })
        tag("record-edit").performClick()
        waitFor("field-config")
        fill("field-config",changed.toString())
        submit()
        val updated=model.detail!!.child("config")
        check(updated.child("log").text("loglevel")=="warning")
        check(updated["inbounds"]==config["inbounds"])
        tagItem()
        check(model.detail!!.child("config")==updated)
    }
    @Test fun snippetCreate() {
        signIn()
        createItem(Area.SNIPPET,"atlas/demo")
        fill("field-snippet","""[{"tag":"SAMPLE","protocol":"freedom"}]""")
        submit()
        waitFor("record")
        tag("record-edit").performClick()
        waitFor("field-snippet")
        fill("field-snippet","""[{"tag":"ANDROID","protocol":"freedom"}]""")
        submit()
        check(model.detail!!.items("snippet").single().text("tag")=="ANDROID")
        recordAction("sync")
        confirmAction()
    }
    @Test fun fromWeb() {
        signIn()
        for((area,name) in listOf(Area.INTERNAL to "Atlas Internal Web",Area.EXTERNAL to "Atlas External Web",
            Area.PROFILE to "Atlas Profile Web",Area.SNIPPET to "atlas/demo")) {
            openArea(area)
            openRecord(name)
            val row=model.detail!!
            ui.onNodeWithText(name).assertIsDisplayed()
            if(area.named)check(row.strings("tags")==listOf("ANDROID"))
            when(area) {
                Area.HOST,Area.TEMPLATE,Area.PAGE -> error("Other catalog tests cover these sections")
                Area.INTERNAL -> check(row.items("inbounds").size==1)
                Area.EXTERNAL -> check(row.child("hostOverrides").text("serverDescription")=="Synthetic")
                Area.PROFILE -> check(row.child("config").child("log").text("loglevel")=="warning")
                Area.SNIPPET -> {
                    check(row.items("snippet").single().text("tag")=="WEB")
                    tag("record-edit").performClick()
                    waitFor("field-snippet")
                    tag("field-snippet").assertTextContains("WEB",substring=true)
                    tag("cancel").performClick()
                }
            }
        }
    }
    @Test fun memberActions() {
        signIn()
        for((area,name) in listOf(Area.INTERNAL to "Atlas Internal Web",Area.EXTERNAL to "Atlas External Web")) {
            openArea(area)
            openRecord(name)
            check(model.detail!!.child("info").number("membersCount")==0L)
            recordAction("add-users")
            waitFor("confirm")
            val expected=model.form!!.count.toLong()
            confirmForm()
            reloadUntil { model.detail!!.child("info").number("membersCount")==expected }
            recordAction("remove-users")
            confirmAction()
            reloadUntil { model.detail!!.child("info").number("membersCount")==0L }
        }
    }

    @Test fun orderAndDelete() {
        signIn()
        for(area in listOf(Area.INTERNAL,Area.EXTERNAL,Area.PROFILE,Area.SNIPPET)) {
            val name="Temp "+area.name
            createItem(area,name)
            if(area==Area.SNIPPET)fill("field-snippet","""[{"protocol":"blackhole"}]""")
            submit()
            waitFor("record")
            val key=area.key(model.detail!!)
            if(area.named) {
                backTo("catalog")
                val old=model.records!!.sortedBy { it.number("viewPosition") }.map {area.key(it)}
                check(old.size>1)
                action("record-menu","record-order")
                waitFor("down-0")
                click("down-0")
                submit()
                ready()
                val fresh=model.records!!.sortedBy {it.number("viewPosition")}.map {area.key(it)}
                check(fresh.first()==old[1] && fresh[1]==old[0])
                openRecord(name)
            }
            check(area.key(model.detail!!)==key)
            recordAction("record-delete")
            confirmAction()
            waitFor("catalog")
            check(model.records!!.none {area.key(it)==key})
        }
    }
}
