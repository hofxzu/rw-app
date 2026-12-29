package dev.rw.console

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionReadTest {
    private val node="00000000-0000-4000-8000-000000000001"
    private val job="""{"jobId":"j_42"}"""
    private val waiting="""{"isCompleted":false,"isFailed":false,"progress":{"completed":1,"total":2,"percent":50},"result":null}"""
    private val complete="""{"isCompleted":true,"isFailed":false,"result":{"success":true,"userId":17,"nodes":[
        {"nodeUuid":"$node","nodeName":"Demo","countryCode":"FI","ips":[{"ip":"192.0.2.22","lastSeen":"1970-01-01T00:00:00Z"},
        {"ip":"2001:db8::22","lastSeen":"2026-01-01T13:45:32+03:00"}]}]}}"""
    private val user=ConnectionRead(Connections.USER,"17")
    private class Server(val next:(Int)->String):Gateway {
        val calls=mutableListOf<String>()
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertNull(body)
            assertTrue(query.isEmpty())
            calls.add("$method $path")
            return Json.parseToJsonElement(next(calls.size))
        }
    }
    private suspend fun expect(f:Fault,action:suspend ()->Unit) {
        try { action();fail("Expected $f") } catch(e:Problem) {assertEquals(f,e.fault)}
    }
    @Test fun progressThenResultForExactUser()=runTest {
        val s=Server {when(it){1->job;2->waiting;else->complete}}
        val events=mutableListOf<Int?>()
        val result=user.fetch(s) {events.add(it)}
        assertEquals(listOf(null,50),events)
        assertEquals(listOf("POST connections/by-user/17","GET connections/by-user/j_42","GET connections/by-user/j_42"),s.calls)
        assertEquals(1000L,currentTime)
        assertEquals(listOf("192.0.2.22","2001:db8::22"),result.map {it.ip})
        assertNull(result.first().lastSeen)
        assertEquals("2026-01-01T10:45:32Z",result.last().lastSeen.toString())
        assertFalse(result.toString().contains("192.0.2."))
    }
    @Test fun nodeResultContainsUserIds()=runTest {
        val s=Server {if(it==1)job else """{"isCompleted":true,"isFailed":false,"result":{"success":true,
            "nodeUuid":"$node","users":[{"userId":17,"ips":[{"ip":"198.51.100.5","lastSeen":"2026-01-01T10:45:32"}]}]}}"""}
        val rows=ConnectionRead(Connections.NODE,node).fetch(s) {}
        assertEquals(listOf("POST connections/by-node/$node","GET connections/by-node/j_42"),s.calls)
        assertEquals("ID 17",rows.single().owner)
        assertEquals("198.51.100.5",rows.single().ip)
    }
    @Test fun failedEmptyAndExpiredAreDifferent()=runTest {
        val empty="""{"isCompleted":true,"isFailed":false,"result":{"success":true,"userId":17,"nodes":[]}}"""
        assertTrue(user.fetch(Server {if(it==1)job else empty}){}.isEmpty())
        for(failure in listOf(waiting.replace("\"isFailed\":false","\"isFailed\":true"),empty.replace("\"success\":true","\"success\":false"))) {
            expect(Fault.JOB_FAILED) {user.fetch(Server {if(it==1)job else failure}) {}}
        }
        expect(Fault.JOB_MISSING) {user.fetch(Server {if(it==1)job else throw Problem(Fault.MISSING)}){}}
        expect(Fault.MISSING) {user.fetch(Server {throw Problem(Fault.MISSING)}){}}
    }
    @Test fun individualScopesStopAfterDenial()=runTest {
        for(target in Connections.entries)for(result in listOf(false,true)) {
            val s=Server {if(it==1 && result)job else throw Problem(Fault.FORBIDDEN)}
            val observed=ObservedGateway(s)
            val read=ConnectionRead(target,if(target==Connections.USER)"17" else node)
            repeat(2) {expect(Fault.FORBIDDEN) {read.fetch(observed) {}}}
            val method=if(result)"GET" else "POST"
            assertEquals(Access.DENIED,observed.access(method,target.base))
            assertEquals(if(result)2 else 1,s.calls.size)
            assertEquals("connections:"+target.route+(if(result)"-result" else ""),connectionScope(method,target.base+"/17"))
        }
        assertNull(connectionScope("POST","connections/drop"))
    }
    @Test fun malformedAndForeignDataAreRejected()=runTest {
        for(raw in listOf(complete.replace("17,","18,"),complete.replace("192.0.2.22","example.invalid"),
                complete.replace("2001:db8::22",":::"))){
            expect(Fault.FORMAT){user.fetch(Server {if(it==1)job else raw}){}}
        }
        val s=Server {"""{"jobId":"../drop"}"""}
        expect(Fault.FORMAT){user.fetch(s){}}
        assertEquals(1,s.calls.size)
    }
    @Test fun timeoutAndCancellationNeverResubmit()=runTest {
        val s=Server {if(it==1)job else waiting}
        expect(Fault.TIMEOUT) { user.fetch(s) {} }
        assertEquals(1,s.calls.count {it.startsWith("POST")})
        assertEquals(45000L,currentTime)
        val stopped=Server {if(it==1)job else waiting}
        val reader=launch { user.fetch(stopped){} }
        runCurrent()
        reader.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(2,stopped.calls.size)
    }
    @Test fun resolvesEachDistinctIdWithMinimalReadAndKeepsMissingIds()=runTest {
        val calls=mutableListOf<Long>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("POST",method);assertEquals("users/resolve",path)
                val id=body!!.obj().number("id");calls.add(id)
                if(id==4L)throw Problem(Fault.MISSING)
                return buildJsonObject {put("id",id);put("username","demo-$id")}
            }
        }
        val source=listOf(ConnectionRow("ID 2","192.0.2.1",null,2),ConnectionRow("ID 2","192.0.2.2",null,2),ConnectionRow("ID 4","192.0.2.3",null,4))
        var result=source
        resolveConnectionNames(api,source){result=it}
        assertEquals(listOf(2L,4L),calls);assertEquals(listOf("demo-2","demo-2","ID 4"),result.map{it.owner})
        assertEquals(source.map{it.ip},result.map{it.ip})
    }
    @Test fun fallsBackToPermittedDetailReadAndNeverMislabelsAnId()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                calls.add("$method $path")
                if(path=="users/resolve")throw Problem(Fault.FORBIDDEN)
                return buildJsonObject {put("id",99);put("username","wrong")}
            }
        }
        val source=listOf(ConnectionRow("ID 2","192.0.2.1",null,2))
        var result=source
        resolveConnectionNames(api,source){result=it}
        assertEquals(listOf("POST users/resolve","GET users/2"),calls)
        assertEquals("ID 2",result.single().owner)
    }

}
