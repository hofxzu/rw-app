package dev.rw.console

import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Base64
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionLabTest:PanelLab() {
    private fun templates(type:String) {
        openArea(Area.TEMPLATE)
        if(type!=model.templateType)action("template-type","choose-$type")
        check(model.templateType==type)
    }
    private fun createTemplate(type:String,name:String) {
        templates(type)
        check(model.records!!.none {it.text("name")==name})
        tag("record-create").performClick()
        waitFor("field-name")
        fill("field-name",name)
        submit()
        waitFor("record")
        check(model.detail!!.text("templateType")==type)
    }
    private fun checkTemplate(yaml:Boolean) {
        val before=model.detail!!
        val key=if(yaml)"yaml" else "templateJson"
        val updated=if(yaml)"# Android\nmode: rule\nproxies: []\n" else """{"outbounds":[{"tag":"ANDROID","protocol":"freedom"}]}"""
        tag("record-edit").performClick()
        waitFor("field-$key")
        fill("field-$key",updated)
        discardEditedForm()
        tag("refresh").performClick()
        ready()
        check(model.detail==before)
        tag("record-edit").performClick()
        waitFor("field-$key")
        fill("field-$key",updated)
        submit()
        val fresh=model.detail!!
        if(yaml)check(Base64.getDecoder().decode(fresh.required("encodedTemplateYaml")).decodeToString()==updated)
        else check(fresh["templateJson"]==Json.parseToJsonElement(updated))
        check(before.exclude(key,"encodedTemplateYaml","updatedAt")==fresh.exclude(key,"encodedTemplateYaml","updatedAt"))
        tagItem()
    }
    @Test fun json() {
        signIn()
        createTemplate("XRAY_JSON","Atlas JSON")
        checkTemplate(false)
    }
    @Test fun yaml() {
        signIn()
        createTemplate("MIHOMO","Atlas YAML")
        checkTemplate(true)
    }
    @Test fun page() {
        signIn()
        createItem(Area.PAGE,"Atlas Page")
        submit()
        waitFor("record")
        updatePage()
    }
    private fun updatePage() {
        val original=model.detail!!.child("config")
        check(original.text("version")=="1")
        tag("record-edit").performClick()
        waitFor("field-metaTitle")
        fill("field-metaTitle","Android Page")
        submit()
        val edited=model.detail!!.child("config")
        // The pinned server removes an obsolete seed translation and trims four localized descriptions.
        val expected=original.withFields("baseSettings" to original.child("baseSettings").withFields("metaTitle" to JsonPrimitive("Android Page")))
        check(edited==pageNormalization(expected).result)
        check("at" !in edited.child("baseTranslations"))
        updateAppearance()
    }
    @Test fun continuePage() {
        signIn()
        openArea(Area.PAGE)
        openRecord("Atlas Page")
        val current=model.detail!!.child("config")
        check(current.child("baseSettings").text("metaTitle")=="Android Page")
        check(current.child("brandingSettings").text("title")=="Subscription")
        check("at" !in current.child("baseTranslations"))
        updateAppearance()
    }
    private fun updateAppearance() {
        val edited=model.detail!!.child("config")
        openSubform("page-BRAND")
        fill("field-title","Android Brand")
        submit()
        val branded=model.detail!!.child("config")
        check(branded==edited.withFields("brandingSettings" to edited.child("brandingSettings").withFields("title" to JsonPrimitive("Android Brand"))))
        openSubform("page-STYLE")
        val key="subscriptionInfoBlockType"
        val idx=if(branded.child("uiConfig").text(key)=="cards")1 else 2
        pick(key,idx)
        submit()
        val styled=model.detail!!.child("config")
        val variant=if(idx==1)"expanded" else "cards"
        check(styled==branded.withFields("uiConfig" to branded.child("uiConfig").withFields(key to JsonPrimitive(variant))))
        openSubform("page-TRANSLATIONS")
        val locale=styled.strings("locales").first()
        fill("field-installationGuideHeader.$locale","Android Guide")
        submit()
        val localized=model.detail!!.child("config")
        val block=styled.child("baseTranslations")
        val translated=block.child("installationGuideHeader").withFields(locale to JsonPrimitive("Android Guide"))
        check(localized==styled.withFields("baseTranslations" to block.withFields("installationGuideHeader" to translated)))
        tagItem()
    }
    @Test fun afterWeb() {
        signIn()
        for((type,name) in listOf("XRAY_JSON" to "Atlas JSON Web","MIHOMO" to "Atlas YAML Web")) {
            templates(type)
            openRecord(name)
            check(model.detail!!.strings("tags")==listOf("ANDROID"))
            tag("record-edit").performClick()
            val yaml=type=="MIHOMO"
            val field=if(yaml)"field-yaml" else "field-templateJson"
            waitFor(field)
            tag(field).assertTextContains(if(yaml)"# Web" else "WEB",substring=true)
            tag("cancel").performClick()
        }
        openArea(Area.PAGE)
        openRecord("Atlas Page Web")
        val config=model.detail!!.child("config")
        check(config.child("brandingSettings").text("title")=="Web Brand")
        check(config.child("baseSettings").text("metaTitle")=="Android Page")
        check(config.child("baseTranslations").child("installationGuideHeader").text(config.strings("locales").first())=="Android Guide")
    }
    private fun reorder() {
        val area=model.area
        val type=model.templateType
        fun ids()=model.records!!.filter { area!=Area.TEMPLATE || it.text("templateType")==type }
            .sortedBy {it.number("viewPosition")}.map {it.required("uuid")}
        val old=ids()
        check(old.size==2)
        action("record-menu","record-order")
        waitFor("down-0")
        click("down-0")
        submit()
        check(ids()==old.reversed())
    }
    private fun delete(name:String) {
        openRecord(name)
        val id=model.detail!!.required("uuid")
        recordAction("record-delete")
        confirmAction()
        waitFor("catalog")
        check(model.records!!.none {it.text("uuid")==id})
    }
    @Test fun removeTemplates() {
        signIn()
        for((type,name) in listOf("XRAY_JSON" to "Atlas JSON Web","MIHOMO" to "Atlas YAML Web")) {
            templates(type)
            reorder()
            delete(name)
        }
    }
    @Test fun removePage() {
        signIn()
        openArea(Area.PAGE)
        reorder()
        delete("Atlas Page Web")
    }
    @Test fun clonePage() {
        signIn()
        openArea(Area.PAGE)
        openRecord("Atlas Page Web")
        val original=model.detail!!
        recordAction("clone-page")
        confirmAction()
        waitFor("record")
        check(original["config"]==model.detail!!["config"] && original["uuid"]!=model.detail!!["uuid"])
        recordAction("record-delete")
        confirmAction()
        waitFor("catalog")
        check(model.records!!.count {it.text("name")=="Atlas Page Web"}==1)
    }
}
