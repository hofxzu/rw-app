package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GlobalSubscriptionTest {
    private val row=demoGlobalSubscription()
    private fun edit(form:ActionForm,field:String,value:String)=form.prepare(form.initial+(field to value)).request
    @Test fun optionsOnlyPatchChangedFieldsAndUuid() {
        val form=globalForm(row,GlobalSection.OPTIONS)
        val change=edit(form,"randomizeHosts","true")
        assertEquals("PATCH",change.method);assertEquals("subscription-settings",change.path)
        assertEquals(setOf("uuid","randomizeHosts"),change.body!!.keys)
        assertTrue(change.body!!.flag("randomizeHosts"))
        assertEquals(row.text("uuid"),change.body!!.text("uuid"))
    }
    @Test fun remarksKeepUnchangedGroupsAndLiteralStrings() {
        val patch=edit(globalForm(row,GlobalSection.REMARKS),"expiredUsers","[\" \", \"demo\\nline\"]").body!!
        val result=patch.child("customRemarks")
        assertEquals(row.child("customRemarks")["limitedUsers"],result["limitedUsers"])
        assertEquals(listOf(" ","demo\nline"),result["expiredUsers"]!!.arr().map {it.jsonPrimitive.content})
        assertTrue(runCatching {edit(globalForm(row,GlobalSection.REMARKS),"expiredUsers","[]")}.exceptionOrNull() is FieldError)
    }
    @Test fun globalHeadersUseActualCaseAndNameContract() {
        val patch=edit(globalForm(row,GlobalSection.HEADERS),"customResponseHeaders","""[{"key":"X-Example","value":"1"}]""").body!!
        assertEquals("1",patch.child("customResponseHeaders").text("x-example"))
        assertTrue(runCatching{checkedGlobalHeaders("""[{"key":"X-Example","value":"1"},{"key":"x-example","value":"2"}]""")}.exceptionOrNull() is FieldError)
        assertTrue(runCatching {checkedGlobalHeaders("""[{"key":"Bad.Header","value":"x"}]""")}.exceptionOrNull() is FieldError)
        assertTrue(runCatching {checkedGlobalHeaders("""[{"key":"X-Test","value":"кириллица"}]""")}.exceptionOrNull() is FieldError)
        assertEquals("rwEncodeBase64:hello",checkedGlobalHeaders("""[{"key":"X-Test","value":"rwEncodeBase64:hello"}]""").text("x-test"))
    }
    @Test fun hwidChangesPreserveOptionalValues() {
        val patch=edit(globalForm(row,GlobalSection.HWID),"fallbackDeviceLimit","3").body!!
        assertEquals(3L,patch.child("hwidSettings").number("fallbackDeviceLimit"))
        assertEquals(JsonNull,patch.child("hwidSettings")["maxDevicesAnnounce"])
        assertFalse(patch.child("hwidSettings").flag("enabled"))
    }
    @Test fun ruleAdditionAndOrderAreFullConfigPatches() {
        val form=globalRuleForm(row,dev=true)
        val change=edit(form,"name","New rule").body!!
        val config=change.child("responseRules")
        assertEquals("1",config.text("version"))
        assertEquals(3,config.items("rules").size)
        assertFalse(config.items("rules").last().flag("enabled"))
        assertEquals("New rule",config.items("rules").last().text("name"))
        val moved=globalRuleAction(row,1,RuleOp.UP,dev=true).prepare(emptyMap()).request.body!!.child("responseRules")
        assertEquals("Demo fallback",moved.items("rules").first().text("name"))
        val toggled=globalRuleAction(row,0,RuleOp.TOGGLE,dev=true).prepare(emptyMap()).request.body!!.child("responseRules")
        assertFalse(toggled.items("rules").first().flag("enabled"))
        val deleted=globalRuleAction(row,0,RuleOp.DELETE,dev=true).prepare(emptyMap()).request.body!!.child("responseRules")
        assertEquals(listOf("Demo fallback"),deleted.items("rules").map {it.text("name")})
    }
    @Test fun validatesNestedRulesAndModifications() {
        val config=Json.parseToJsonElement("""{"version":"1","settings":{"disableSubscriptionAccessByPath":true},"rules":[{"name":"Example","enabled":true,"operator":"AND","responseType":"XRAY_BASE64","conditions":[{"operator":"OR","conditions":[{"operator":"VERSION_GTE","headerName":"x-version","value":"1.2.3"},{"operator":"NOT_EXISTS","headerName":"x-hwid"}]}],"responseModifications":{"headers":[{"key":"x-test","value":"value"}],"applyHeadersToEnd":true,"subscriptionTemplate":"Demo","subscriptionTemplateByExternalSquad":[{"externalSquads":["00000000-0000-4000-8000-000000000001"],"template":"Demo"}],"encryption":{"method":"age1","key":"demo"},"excludeHostsByTags":["ONE:TAG"],"respondWithRemarks":["demo"]}}]}""").obj()
        validateRuleConfig(config,dev=true)
        val leaf=buildJsonObject {put("operator","EXISTS");put("headerName","x-demo")}
        val tooDeep=(1..4).fold(leaf) {node,_->buildJsonObject {put("operator","AND");put("conditions",JsonArray(listOf(node)))}}
        val bad=config.items("rules").first().withFields("conditions" to JsonArray(listOf(tooDeep)))
        assertTrue(runCatching {validateRuleConfig(config.withFields("rules" to JsonArray(listOf(bad))),dev=true)}.exceptionOrNull() is FieldError)
        val badHeader=leaf.withFields("headerName" to JsonPrimitive("bad header"))
        assertTrue(runCatching {validateRuleConfig(config.withFields("rules" to JsonArray(listOf(bad.withFields("conditions" to JsonArray(listOf(badHeader)))))),dev=true)}.exceptionOrNull() is FieldError)
    }
    @Test fun demoRoundTripAndStaleGuard()=runTest {
        val api=DemoGateway("{}")
        val before=api.get("subscription-settings").obj()
        val form=globalForm(before,GlobalSection.OPTIONS)
        assertTrue(form.checkFresh!!.invoke(api))
        edit(form,"randomizeHosts","true").send(api)
        val after=api.get("subscription-settings").obj()
        assertTrue(after.flag("randomizeHosts"))
        assertFalse(form.checkFresh!!.invoke(api))
        assertEquals(before["responseRules"],after["responseRules"])
        globalRuleAction(after,0,RuleOp.DELETE,dev=true).prepare(emptyMap()).request.send(api)
        assertEquals(1,api.get("subscription-settings").obj().child("responseRules").items("rules").size)
    }
}
