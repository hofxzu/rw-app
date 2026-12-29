package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HostTest {
    private fun obj(s:String)=Json.parseToJsonElement(s).obj()
    private val profile=obj("""{"uuid":"p","name":"Sample","inbounds":[{"uuid":"i","port":443,"tag":"TEST"}]}""")
    private val host=obj("""{"uuid":"h","remark":"Lab","port":443,"address":"192.0.2.34","isDisabled":true,
        "inbound":{"configProfileUuid":"p","configProfileInboundUuid":"i"},"internalSquads":{"mode":"EXCLUDE","squads":["s"]},
        "alpn":"h2,http/1.1","mapper":{"base64":[{"op":"unset","to":"sni"}]},"unknown":123}""")
    private fun form(row:JsonObject?=host,bulk:Boolean=false)=hostForm(row,
        if(bulk)listOf(host,host.withFields("uuid" to JsonPrimitive("j"))) else emptyList(),
        listOf(profile),emptyList(),options(listOf("s")),emptyList(),listOf("Mobile, wifi","Web"),dev=true)
    private fun invalid(name:String,run:()->Unit) {
        try { run();fail("Expected a field error") } catch(e:FieldError){assertEquals(name,e.field)}
    }
    @Test fun createDisabledWithLinkedInbound() {
        val form=form(null)
        val data=form.initial+mapOf("remark" to "Lab","address" to "192.0.2.1","configProfileUuid" to "p",
            "configProfileInboundUuid" to "i","port" to "443")
        val request=form.prepare(data).request
        assertEquals("POST",request.method)
        assertEquals("hosts",request.path)
        assertTrue(request.body!!.flag("isDisabled"))
        assertEquals(host["inbound"],request.body!!["inbound"])
        assertEquals("443",form.fields.single {it.name=="configProfileInboundUuid"}.options.single().port)
        invalid("port") { form.prepare(data+("port" to "65536")) }
        invalid("configProfileInboundUuid") { form.prepare(data+("configProfileInboundUuid" to "x")) }
        invalid("squads") { form.prepare(data+("mode" to "ALLOW_ONLY")) }
    }
    @Test fun editPreservesAllUntouchedFields() {
        val f=form()
        val body=f.prepare(f.initial+("remark" to "Changed")).request.body
        assertEquals(obj("""{"uuid":"h","remark":"Changed"}"""),body)
        val next=f.prepare(f.initial+("mode" to "ALLOW_ONLY")).request.body!!
        assertEquals(listOf("s"),next.child("internalSquads").strings("squads"))
        val rule=f.prepare(f.initial+("includeInSrrRules" to "0")).request.body!!
        assertEquals(listOf("Mobile, wifi"),rule.strings("includeInSrrRules"))
        invalid("serverDescription") { f.prepare(f.initial+("serverDescription" to "x".repeat(31))) }
        invalid("vlessRouteId") { f.prepare(f.initial+("vlessRouteId" to "-1")) }
    }
    @Test fun limitedReadAccessPreservesHiddenAssignments() {
        val f=hostForm(host,emptyList(),null,null,null,null,null,dev=true)
        val fields=f.initial+mapOf("nodes" to "n","squads" to "x","configProfileUuid" to "unset","visible" to "true")
        assertEquals(obj("""{"uuid":"h","isDisabled":false}"""),f.prepare(fields).request.body)
    }
    @Test fun bulkOnlySendsExplicitSelection() {
        val f=form(null,true)
        val values=f.initial+mapOf("port" to "8443","remark" to "unselected")
        val req=f.prepare(values,setOf("port")).request
        assertEquals("hosts/bulk/update",req.path)
        assertEquals(obj("""{"uuids":["h","j"],"port":8443}"""),req.body)
        invalid("mode") {f.prepare(values,setOf("mode"))}
        invalid("") {f.prepare(values)}
    }
    @Test fun validateMapperAndPreserveProtocol() {
        checkMapper(obj("""{"base64":[{"op":"copy","from":"source","to":"target","when":{"match":[{"path":"a","exists":true}]}}],
            "xrayJson":[{"op":"set","to":"t","value":false}],"singbox":[{"op":"pick","to":"t","values":[1,true]}],"mihomo":[{"op":"unset","to":"t"}]}"""),dev=true)
        for(bad in listOf("""{"unknown":[]}""","""{"base64":[{"op":"copy","to":"t"}]}""",
            """{"singbox":[{"op":"set","to":"t","value":null}]}""","""{"mihomo":[{"op":"pick","values":[],"to":"a"}]}""",
            """{"xrayJson":[{"op":"unset","to":"a","when":{"match":[{"path":"p","exists":"true"}]}}]}"""))
            invalid("mapper"){ checkMapper(obj(bad),dev=true) }
    }
}
