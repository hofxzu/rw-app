package dev.rw.console

import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SubscriptionFormTest {
    private fun obj(s:String)=Json.parseToJsonElement(s).obj()
    private val base=obj("""{"uuid":"00000000-0000-4000-8000-000000000081","name":"Trial"}""")
    private val config=obj("""{"version":"1","locales":["en","ru"],"brandingSettings":{"title":"North","logoUrl":"stage","supportUrl":"https://example.invalid"},
        "baseSettings":{"metaTitle":"Title","metaDescription":"Original","showConnectionKeys":false},
        "uiConfig":{"subscriptionInfoBlockType":"expanded","installationGuidesBlockType":"timeline"},
        "baseTranslations":{"name":{"ru":"Имя","en":"Name"},"status":{"ru":"Статус","en":"Status"}},
        "platforms":{"android":{"fixture":true}},"svgLibrary":{"Icon":"sample"}}""")
    private val page=base.withFields("config" to config)
    private fun reject(name:String,action:()->Unit) {
        try {action();fail("Expected invalid field")}catch(e:FieldError){assertEquals(name,e.field)}
    }
    @Test fun onlyMenuTypesAndAllowedNames() {
        assertEquals(listOf("XRAY_JSON","MIHOMO","STASH","SINGBOX","CLASH"),templateTypes)
        val form=newTemplate("MIHOMO")
        reject("name") {form.prepare(form.initial+("name" to "Default"))}
        reject("name") {form.prepare(form.initial+("name" to "x"))}
        assertEquals(obj("""{"name":"Mobile","templateType":"MIHOMO"}"""),
            form.prepare(form.initial+("name" to "Mobile")).request.body)
    }
    @Test fun yamlRoundTripAndStrictValidation() {
        val original="mode: rule\nproxies: []\n"
        val data=base.withFields("templateType" to JsonPrimitive("MIHOMO"),
            "encodedTemplateYaml" to JsonPrimitive(Base64.getEncoder().encodeToString(original.encodeToByteArray())))
        val form=editTemplate(data)
        assertEquals(original,form.initial["yaml"])
        reject("yaml"){ form.prepare(mapOf("yaml" to "a: 1\na: 2")) }
        val edited="# Раздел\nmode: global\n"
        val payload=form.prepare(mapOf("yaml" to edited)).request.body!!
        assertEquals(setOf("uuid","encodedTemplateYaml"),payload.keys)
        assertEquals(edited,Base64.getDecoder().decode(payload.required("encodedTemplateYaml")).decodeToString())
    }
    @Test fun jsonNeedsObject() {
        val data=base.withFields("templateType" to JsonPrimitive("SINGBOX"),"templateJson" to obj("{}"))
        val form=editTemplate(data)
        reject("templateJson"){ form.prepare(mapOf("templateJson" to "[]")) }
        val body=form.prepare(mapOf("templateJson" to """{"outbounds":[]}""")).request.body!!
        assertEquals(setOf("uuid","templateJson"),body.keys)
    }
    @Test fun pagePatchPreservesOtherSectionsAndChecksCurrentCopy() {
        val form=pageForm(page,PageSection.BASE)
        val changed=form.prepare(form.initial+("metaTitle" to "New")).request.body!!
        assertEquals(setOf("uuid","config"),changed.keys)
        assertEquals(config.withFields("baseSettings" to config.child("baseSettings").withFields("metaTitle" to JsonPrimitive("New"))),
            changed["config"])
        val fixture=object:Gateway{
            var snapshot=page
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method)
                assertEquals("subscription-page-configs/"+page.required("uuid"),path)
                return snapshot
            }
        }
        runBlocking {
            assertTrue(form.checkFresh!!.invoke(fixture))
            fixture.snapshot=base.withFields("config" to config.withFields("changed" to JsonPrimitive(true)))
            assertFalse(form.checkFresh!!.invoke(fixture))
        }
    }
    @Test fun singleTranslationStaysInItsLocale() {
        val form=pageForm(page,PageSection.TRANSLATIONS)
        val changed=form.prepare(form.initial+("name.ru" to "Логин")).request.body!!.child("config")
        val translated=changed.child("baseTranslations")
        assertEquals("Логин",translated.child("name").text("ru"))
        assertEquals("Name",translated.child("name").text("en"))
        assertEquals(config.child("baseTranslations")["status"],translated["status"])
        assertEquals(config["platforms"],changed["platforms"])
    }
    @Test fun brandingRejectsRelativeSupportLink() {
        val f=pageForm(page,PageSection.BRAND)
        reject("supportUrl") {f.prepare(f.initial+("supportUrl" to "relative"))}
    }
}
