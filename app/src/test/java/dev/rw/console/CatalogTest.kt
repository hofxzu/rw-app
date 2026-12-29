package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    private val squad=Json.parseToJsonElement("""{
        "uuid":"fixture","name":"North","info":{"membersCount":4},
        "subscriptionSettings":{"randomizeHosts":true,"extra":"unknown"},
        "hostOverrides":{"serverDescription":"same","vlessRouteId":45},
        "templates":[{"templateType":"XRAY_BASE64","templateUuid":"hidden"}]
    }""").obj()
    @Test fun createLikeWebWizard() {
        val internal=createRecord(Area.INTERNAL)
        val request=internal.prepare(internal.initial+("name" to "Orange")).request
        assertEquals("internal-squads",request.path)
        assertEquals(JsonArray(emptyList()),request.body!!["inbounds"])
        val external=createRecord(Area.EXTERNAL)
        assertEquals(setOf("name"),external.prepare(external.initial+("name" to "Sirius")).request.body!!.keys)
        assertThrows(FieldError::class.java) {external.prepare(external.initial+("name" to "!"))}
    }
    @Test fun defaultProfileIsReadOnlyAndTagsMustBeUnique() {
        val form=createRecord(Area.PROFILE)
        val input=form.initial+mapOf("name" to "Test config","config" to "broken")
        val req=form.prepare(input).request
        assertEquals("shadowsocks",req.body!!.child("config").items("inbounds").single().text("protocol"))
        assertThrows(FieldError::class.java) {
            checkConfig(Json.parseToJsonElement("""{"inbounds":[{"tag":"one"},{"tag":"one"}]}"""))
        }
    }
    @Test fun omittedValuesAndFalseAreDifferent() {
        val spec=overridesForm(squad,SquadTab.SETTINGS)
        val unset=spec.prepare(spec.initial+("use-randomizeHosts" to "false")).request.body!!
        assertEquals(setOf("uuid","subscriptionSettings"),unset.keys)
        assertEquals(setOf("extra"),unset.child("subscriptionSettings").keys)
        val disabled=spec.prepare(spec.initial+("randomizeHosts" to "false")).request.body!!
        assertEquals(JsonPrimitive(false),disabled.child("subscriptionSettings")["randomizeHosts"])
        assertEquals("unknown",disabled.child("subscriptionSettings").text("extra"))
        val hosts=overridesForm(squad,SquadTab.HOSTS)
        val patch=hosts.prepare(hosts.initial+("serverDescription" to "Test")).request.body!!
        assertEquals(45L,patch.child("hostOverrides").number("vlessRouteId"))
        assertThrows(FieldError::class.java) { hosts.prepare(hosts.initial+("vlessRouteId" to "65536")) }
    }
    @Test fun settingsAreSavedTogetherAndCanBeCleared() {
        val settings=optionalGroup(squad,SquadTab.HWID)
        val enabled=settings.prepare(settings.initial+("override" to "true")).request.body!!
        assertEquals(999L,enabled.child("hwidSettings").number("fallbackDeviceLimit"))
        assertEquals(JsonNull,enabled.child("hwidSettings")["maxDevicesAnnounce"])
        val edit=optionalGroup(JsonObject(squad+enabled),SquadTab.HWID)
        assertEquals(JsonNull,edit.prepare(edit.initial+("override" to "false")).request.body!!["hwidSettings"])
        val remarks=optionalGroup(squad,SquadTab.REMARKS)
        assertThrows(FieldError::class.java) {
            remarks.prepare(remarks.initial+mapOf("override" to "true","emptyHosts" to " "))
        }
    }
    @Test fun headerNamesAndMultilineAreValidated() {
        val raw="""[{"key":"X-Test","value":"old"},{"key":"x-test","value":"replacement"}]"""
        val headers=checkedHeaders("headers",raw)
        assertEquals(setOf("x-test"),headers.keys)
        assertEquals("replacement",headers.text("x-test"))
        assertThrows(FieldError::class.java) { checkedHeaders("headers","""[{"key":"bad key","value":"1"}]""") }
        assertThrows(FieldError::class.java) { checkedHeaders("headers","""[{"key":"x","value":"a\nb"}]""") }
        assertEquals("rwEncodeBase64:a\nb",checkedHeaders("headers","""[{"key":"x","value":"rwEncodeBase64:a\nb"}]""").text("x"))
        assertEquals(jsonIds(listOf("x")),removeHeaders("removed",jsonIds(listOf(" X","x"))))
    }
    @Test fun invisibleTemplateBindingsArePreserved() {
        val template=Json.parseToJsonElement("""{"name":"Custom","uuid":"shown","templateType":"CLASH"}""").obj()
        val spec=templateChoices(squad,listOf(template))
        assertTrue(spec.fields.none {it.name=="XRAY_BASE64"})
        val rows=spec.prepare(spec.initial+("CLASH" to "shown")).request.body!!.items("templates")
        assertEquals(setOf("shown","hidden"),rows.map { it.text("templateUuid") }.toSet())
    }
    @Test fun snippetIsAnArrayOfObjectsAndIdentityIsImmutable() {
        val form=createRecord(Area.SNIPPET)
        assertThrows(FieldError::class.java) {form.prepare(form.initial+mapOf("name" to "net/http","snippet" to "[1]"))}
        for(invalid in listOf("[]","[{}]")) assertThrows(FieldError::class.java) {
            form.prepare(form.initial+mapOf("name" to "net/http","snippet" to invalid))
        }
        val edit=editSnippet(buildJsonObject { put("name","net/http");put("snippet",JsonArray(emptyList())) })
        val req=edit.prepare(edit.initial+mapOf("snippet" to """[{"tag":"lab"}]""","name" to "forged")).request
        assertEquals("net/http",req.body!!.text("name"))
        assertEquals("snippets",req.path)
    }

    @Test fun demoCatalogIsIsolatedAndLinked()=kotlinx.coroutines.runBlocking {
        val source=java.io.File("src/main/assets/demo.json").readText()
        val api=DemoGateway(source)
        val first=api.catalog(Area.INTERNAL).first()
        val edit=api.squadInbounds(first)
        check(first.items("inbounds").isNotEmpty())
        edit.prepare(edit.initial+("inbounds" to "")).request.send(api)
        assertEquals(0L,api.record(Area.INTERNAL,first.required("uuid")).child("info").number("inboundsCount"))
        assertEquals(first,DemoGateway(source).catalog(Area.INTERNAL).first())
        for(area in listOf(Area.PROFILE,Area.EXTERNAL,Area.SNIPPET)) {
            val row=api.catalog(area).first()
            assertEquals(row,api.record(area,area.key(row)))
        }
    }
    @Test fun asyncAndSyncActionsAreDistinguished() {
        assertTrue(Change("POST","snippets/actions/sync").queued)
        assertTrue(Change("DELETE","external-squads/fixture/bulk-actions/remove-users").queued)
        assertFalse(Change("PATCH","internal-squads").queued)
        assertFalse(Change("POST","users/bulk/extend-expiration-date").queued)
    }
}
