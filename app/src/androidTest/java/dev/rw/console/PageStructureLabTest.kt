package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageStructureLabTest:PanelLab() {
    private fun config()=model.detail!!.child("config")
    private fun open(name:String)=clickRecordItem(name)
    private fun reveal(section:String,child:String) {
        if(ui.onAllNodesWithTag(child).fetchSemanticsNodes().isEmpty())open(section)
        waitFor(child)
    }
    @Test fun nativePageStructure() {
        signIn()
        openArea(Area.PAGE)
        openRecord("Atlas Page Web")
        val original=config()
        reveal("page-svg","add-svg")
        open("add-svg")
        waitFor("field-key")
        fill("field-key","DotTestIcon")
        fill("field-svg","""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M0 0h24v24z"/></svg>""")
        submit()
        check("DotTestIcon" in config().child("svgLibrary"))
        check(config().exclude("svgLibrary")==original.exclude("svgLibrary"))
        reveal("page-svg","add-svg")
        open("page-svg")
        reveal("page-platforms","structure-platforms-android")
        val beforeApps=config().child("platforms").child("android").items("apps")
        reveal("structure-platforms-android","add-platforms-android-apps")
        open("add-platforms-android-apps")
        waitFor("field-name")
        fill("field-name","Dot Test App")
        submit()
        check(config().child("platforms").child("android").items("apps").last().text("name")=="Dot Test App")
        reveal("page-platforms","structure-platforms-android")
        reveal("structure-platforms-android","add-platforms-android-apps")
        val path="platforms-android-apps-"+beforeApps.size
        reveal("structure-$path","actions-$path")
        open("actions-$path")
        waitFor("delete-$path")
        tag("delete-$path").performClick()
        confirmAction()
        check(config().child("platforms").child("android").items("apps")==beforeApps)
        reveal("page-platforms","structure-platforms-android")
        open("page-platforms")
        reveal("page-svg","add-svg")
        open("svg-DotTestIcon")
        waitFor("svg-delete-DotTestIcon")
        tag("svg-delete-DotTestIcon").performClick()
        confirmAction()
        check(config()==original)
    }
}
