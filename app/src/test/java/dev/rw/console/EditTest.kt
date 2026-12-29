package dev.rw.console

import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class EditTest {
    private val source=File("src/main/assets/demo.json").readText()
    private val fixture=Json.parseToJsonElement(source).obj()
    private val user=fixture.items("users").first()
    private val groups=fixture.items("squads").options()
    @Test fun updateSendsOnlyChangedFields() {
        val form=userForm(user,groups,emptyList())
        val change=form.prepare(form.initial+("description" to "Changed")).request
        assertEquals("PATCH",change.method)
        assertEquals("users",change.path)
        assertEquals(setOf("id","description"),change.body!!.keys)
        assertEquals(user.number("id"),change.body.number("id"))
        assertFalse(form.fields.any { it.name in listOf("username","status","tgPassword","createdAt","shortUuid") })
        assertThrows(FieldError::class.java){form.prepare(form.initial)}
    }
    @Test fun noSquadScopePreservesAssignments() {
        val form=userForm(user,null,null)
        val attempted=form.initial+mapOf("activeInternalSquads" to "","description" to "Changed")
        assertEquals(setOf("id","description"),form.prepare(attempted).request.body!!.keys)
    }
    @Test fun creationFollowsWebDefaults() {
        val form=userForm(null,groups,emptyList(),Instant.parse("2034-05-21T08:00:00Z"))
        for(name in listOf("", "ab", "two words","юзер","a".repeat(37))) {
            assertThrows(FieldError::class.java){ form.prepare(form.initial+("username" to name)) }
        }
        val body=form.prepare(form.initial+("username" to "Atlas_9")).request.body!!
        assertEquals("ACTIVE",body.text("status"))
        assertEquals("2034-05-22T08:00:00Z",body.text("expireAt"))
        assertEquals("NO_RESET",body.text("trafficLimitStrategy"))
        assertEquals(0L,body.number("trafficLimitBytes"))
        assertEquals(setOf("expireAt","status","username","trafficLimitBytes","trafficLimitStrategy","activeInternalSquads"),body.keys)
    }
    @Test fun noChangeToExpiredDateWhenEditingNotes() {
        val record=user.withFields("expireAt" to JsonPrimitive("2000-01-01T00:00:00Z"))
        val form=userForm(record,groups,emptyList())
        assertFalse("expireAt" in form.prepare(form.initial+("tag" to "UPDATED")).request.body!!)
        assertThrows(FieldError::class.java){form.prepare(form.initial+("expireAt" to "2001-01-01 00:00"))}
    }
    @Test fun validationAndNullableFields() {
        val form=userForm(user,groups,emptyList())
        for((key,value) in mapOf("tag" to "lowercase","email" to "invalid","hwidDeviceLimit" to "-1",
            "trafficLimitBytes" to "-50","activeInternalSquads" to "fake","expireAt" to "2100-02-30 09:00",
            "trafficLimitStrategy" to "YEAR","telegramId" to "1e50")) {
            val error=assertThrows(FieldError::class.java) { form.prepare(form.initial+(key to value)) }
            assertEquals(key,error.field)
        }
        assertEquals(JsonNull,form.prepare(form.initial+("tag" to "")).request.body!!["tag"])
        val limit=form.fields.single { it.name=="hwidDeviceLimit" }
        assertEquals(JsonPrimitive(0),limit.parse("0"))
        assertEquals(JsonNull,limit.parse(""))
    }
    @Test fun unitsAndTimeNeverShiftSilently() {
        val gib=Field("bytes",Label("Traffic"),Input.GIB,min=0)
        assertEquals(JsonPrimitive(1610612736L),gib.parse("1,5"))
        for(v in listOf(1L,3L,1000L,4294967297L))assertEquals(JsonPrimitive(v),gib.parse(gib.format(JsonPrimitive(v))))
        val f=Field("time",Label("Date"),Input.TIME)
        val zone=ZoneId.of("Europe/Berlin")
        assertThrows(FieldError::class.java){f.parse("2028-03-26 02:10",zone=zone)}
        assertEquals("2029-01-01T10:00:00Z",f.parse("2029-01-01 11:00",zone=zone).jsonPrimitive.content)
    }
    @Test fun affectedIdsHaveExplicitBounds() {
        assertThrows(IllegalArgumentException::class.java){userIds(emptyList())}
        assertThrows(IllegalArgumentException::class.java){userIds(listOf("1","1"))}
        assertThrows(IllegalArgumentException::class.java){userIds((1..501).map { it.toString() })}
        assertEquals(500,userIds((1..500).map { it.toString() }).size)
    }
    @Test fun bulkRequiresChosenFieldsOnly() = runBlocking {
        val demo=DemoGateway(source)
        val spec=demo.bulkUsers(AccountAction.UPDATE,setOf("1001","1002"))
        val values=spec.initial+mapOf("description" to "Keep","email" to "unused")
        val change=spec.prepare(values,setOf("description")).request
        assertEquals("users/bulk/update",change.path)
        assertEquals(setOf("description"),change.body!!.child("fields").keys)
        assertEquals(listOf(1001,1002),change.body.getValue("userIds").arr().map { it.jsonPrimitive.int })
        assertEquals(2,spec.count)
    }
    @Test fun demoChangesStayInOneSession() = runBlocking {
        val api=DemoGateway(source)
        val spec=api.userEditor(null)
        try {
            spec.prepare(spec.initial+("username" to "atlas")).request.send(api)
            fail("Duplicate demo username accepted")
        } catch (e:Problem) { assertEquals(Fault.VALIDATION,e.fault) }
        val created=spec.prepare(spec.initial+("username" to "solo_fixture")).request.send(api).obj()
        val id=created.required("id")
        assertEquals("solo_fixture",api.get("users/$id").obj().text("username"))
        accountAction(created,AccountAction.DISABLE).prepare(emptyMap()).request.send(api)
        assertEquals("DISABLED",api.get("users/$id").obj().text("status"))
        assertEquals(32,DemoGateway(source).users(UserFilter()).total)
        accountAction(created,AccountAction.DELETE).prepare(emptyMap()).request.send(api)
        assertEquals(32,api.users(UserFilter()).total)
    }
    @Test fun documentsRejectDuplicateKeysAndUnsafeInput() {
        assertEquals("1",DocumentText.json("""{"test":1}""").obj().text("test"))
        DocumentText.yaml("proxies: []")
        for(bad in listOf("""{"test":1,"test":2}""","{","null","unquoted property","[] ..."))
            assertThrows(Exception::class.java) { DocumentText.json(bad) }
        for(bad in listOf("test: 1\ntest: 2","!!java.lang.String 'text'","[".repeat(80)+"]".repeat(80)))
            assertThrows(Exception::class.java) { DocumentText.yaml(bad) }
        assertTrue(DocumentText.changes("A\nB\nC","A\nD\nC").contains("+ 2  D"))
    }

    @Test fun trafficUnitsKeepExactBytesWhenSwitchingUnits() {
        val bytes=Field("trafficLimitBytes",Label("Limit"),Input.GIB,min=0)
        assertEquals("0 GiB",bytes.format(JsonPrimitive(0)))
        assertEquals("1 MiB",bytes.format(JsonPrimitive(1048576)))
        for(unit in TrafficUnit.entries) {
            val original=1073741825L
            assertEquals(JsonPrimitive(original),bytes.parse(unit.format(original.toBigDecimal())))
        }
        assertEquals(JsonPrimitive(1610612736L),bytes.parse("1536 MiB"))
        assertThrows(FieldError::class.java){bytes.parse("1 GB")}
        assertThrows(FieldError::class.java){bytes.parse("-0.00001 KiB")}
        assertThrows(FieldError::class.java){bytes.parse("8 PiB")}
    }
}
