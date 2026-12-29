package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/** This lab has a single deliberately offline fixture node. No live IPs are requested. */
@RunWith(AndroidJUnit4::class)
class ConnectionLabTest:PanelLab() {
    @Test fun syntheticConnections() {
        signIn("limited")
        tag("tab-NODES").performClick()
        waitFor("new-node")
        ready()
        val node=model.nodes!!.single()
        check(node.text("name")=="Atlas Nordic" && node.text("address")=="192.0.2.41" && !node.flag("isConnected"))
        val row="node-"+node.required("id")
        waitFor(row)
        tag(row).performClick()
        waitFor("detail")
        click("connections")
        waitFor("error-JOB_FAILED")
        check(model.readingResult && model.addresses==null && model.connected)
        backTo("detail")
        check(model.connections==null && model.error==null)
        users()
        val user=chosenUser("atlas_android")
        check(user.lastSeen()==null)
        tag("presence-"+user.required("id")).assertTextContains("Нет данных об онлайне",substring=true)
        click("connections")
        waitFor("connections-empty")
        ready()
        check(model.readingResult && model.addresses!!.isEmpty())
        tag("refresh").performClick()
        ready()
        check(model.addresses!!.isEmpty())
        backTo("detail")
        check(model.connections==null && model.addresses==null && !model.readingResult)
    }
}
