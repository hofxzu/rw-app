package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Separate stable 3.4.11 wire restrictions from the pinned dev extensions. */
class StableContractTest {
    private fun obj(raw:String)=Json.parseToJsonElement(raw).obj()
    private val rule=obj("""{"name":"Stable","enabled":true,"operator":"AND","responseType":"XRAY_BASE64","conditions":[{"headerName":"user-agent","operator":"CONTAINS","value":"demo","caseSensitive":false}]}""")
    private val leaf=rule.items("conditions").single()
    private fun config(value:JsonObject=rule)=buildJsonObject {
        put("version","1");put("rules",JsonArray(listOf(value)))
    }
    private fun condition(value:JsonObject)=rule.withFields("conditions" to JsonArray(listOf(value)))
    private val devRules= listOf(
        condition(obj("""{"operator":"VERSION_GTE","headerName":"x-version","value":"1.0"}""")),
        condition(obj("""{"operator":"EXISTS","headerName":"x-test"}""")),
        condition(obj("""{"operator":"NOT_EXISTS","headerName":"x-test"}""")),
        condition(buildJsonObject {put("operator","OR");put("conditions",JsonArray(listOf(leaf)))}),
        condition(leaf.withFields("value" to jsonIds(listOf("demo","test")))),
        condition(leaf.exclude("caseSensitive")),
        rule.withFields("responseModifications" to obj("""{"subscriptionTemplateByExternalSquad":[{"externalSquads":["00000000-0000-4000-8000-000000000001"],"template":"Demo"}]}"""))
    )
    @Test fun stableRulesAcceptOnlyStableWireSchema() {
        validateRuleConfig(config(),dev=false)
        validateRuleConfig(config(),dev=true)
        for(next in devRules) {
            validateRuleConfig(config(next),dev=true)
            assertTrue(runCatching {validateRuleConfig(config(next),dev=false)}.exceptionOrNull() is FieldError)
        }
    }
    @Test fun stableRuleFormsRejectDevChangesBeforeDispatch() {
        val row=demoGlobalSubscription().withFields("responseRules" to config())
        val toggle=globalRuleAction(row,0,RuleOp.TOGGLE,dev=false).prepare(emptyMap()).request.body!!
        assertFalse(toggle.child("responseRules").items("rules").single().flag("enabled"))
        val editor=globalRuleJsonForm(row,dev=false)
        for(next in devRules) {
            val result=runCatching {editor.prepare(editor.initial+("responseRules" to config(next).toString()))}
            assertTrue(result.exceptionOrNull() is FieldError)
        }
        val single=globalRuleForm(row,0,dev=false)
        val changed=single.prepare(single.initial+("name" to "Changed")).request.body!!
        assertEquals("Changed",changed.child("responseRules").items("rules").single().text("name"))
        assertEquals(rule["conditions"],changed.child("responseRules").items("rules").single()["conditions"])
    }
    @Test fun stableSrrTesterNeverSendsIncompatibleConfig()=runTest {
        var calls=0
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                calls++
                assertEquals(config(),body!!.obj()["responseRules"])
                return obj("""{"matched":false}""")
            }
        }
        for(next in devRules) {
            val fault=runCatching {api.testSrr(config(next),dev=false)}.exceptionOrNull() as Problem
            assertEquals(Fault.VALIDATION,fault.fault)
        }
        assertEquals(0,calls)
        assertFalse(api.testSrr(config(),dev=false).data!!.flag("matched"))
        assertEquals(1,calls)
    }
    private val mapper=obj("""{"base64":[{"op":"copy","from":"raw","to":"sni"},{"op":"set","to":"${'$'}link.port","value":443},{"op":"unset","to":"sni"}]}""")
    private val devMappers=listOf(
        obj("""{"base64":[{"op":"pick","to":"fp","values":["chrome","firefox"]}]}"""),
        obj("""{"base64":[{"op":"set","to":"fp","value":"chrome","when":{"srrRule":["Stable"]}}]}"""),
        obj("""{"base64":[{"op":"copy","from":"${'$'}self.sni","to":"host"}]}""")
    )
    @Test fun stableMapperRejectsDevOnlyOperationsPredicatesAndPaths() {
        checkMapper(mapper,dev=false)
        for(next in devMappers) {
            checkMapper(next,dev=true)
            assertTrue(runCatching {checkMapper(next,dev=false)}.exceptionOrNull() is FieldError)
        }
    }
    @Test fun stableHostEditorPreservesUntouchedMapperAndFailsClosedOnEdits() {
        val host=obj("""{"uuid":"h","remark":"Demo","address":"192.0.2.1","port":443}""")
            .withFields("mapper" to devMappers.first())
        val form=hostForm(host,emptyList(),null,null,null,null,null,dev=false)
        assertEquals(obj("""{"uuid":"h","remark":"Renamed"}"""),form.prepare(form.initial+("remark" to "Renamed")).request.body)
        for(next in devMappers.drop(1))assertTrue(runCatching {
            form.prepare(form.initial+("mapper" to next.toString()))
        }.exceptionOrNull() is FieldError)
        val edited=form.prepare(form.initial+("mapper" to mapper.toString())).request.body!!
        assertEquals(mapper,edited["mapper"])
    }
}
