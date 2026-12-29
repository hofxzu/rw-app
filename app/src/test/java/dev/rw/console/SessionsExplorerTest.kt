package dev.rw.console

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionsExplorerTest {
    private val a=ExplorerNode("00000000-0000-4000-8000-000000000001","A","FI")
    private val b=ExplorerNode("00000000-0000-4000-8000-000000000002","B","DE")
    private val c=ExplorerNode("00000000-0000-4000-8000-000000000003","C","US")
    private fun row(id:Long,ip:String)=ConnectionRow("ID $id",ip,null,id)
    private fun node(n:ExplorerNode,online:Boolean,disabled:Boolean=false)=buildJsonObject {
        put("uuid",n.uuid);put("name",n.name);put("countryCode",n.country);put("isConnected",online)
        put("isDisabled",disabled);put("isConnecting",false)
    }
    private fun result(node:ExplorerNode,id:Long,ip:String)=buildJsonObject {
        put("isCompleted",true);put("isFailed",false);put("result",buildJsonObject {
            put("success",true);put("nodeUuid",node.uuid)
            put("users",buildJsonArray {add(buildJsonObject {
                put("userId",id);put("ips",buildJsonArray {add(buildJsonObject {
                    put("ip",ip);put("lastSeen","2026-01-01T10:00:00Z")
                })})
            })})
        })
    }

    @Test fun aggregateSeparatesUniqueAddressesFromOccurrences() {
        val data=aggregateSessions(listOf(
            ExplorerNodeResult(a,listOf(row(1,"192.0.2.1"),row(1,"2001:db8::1"),row(2,"192.0.2.1"))),
            ExplorerNodeResult(b,listOf(row(1,"192.0.2.1"),row(2,"192.0.2.1")))
        ),failed=1)
        assertEquals(2,data.scanned);assertEquals(1,data.failed);assertEquals(5,data.totalIps);assertEquals(2,data.uniqueIps)
        assertEquals(listOf(1L,2L),data.users.map {it.id})
        assertEquals(listOf(2,1),data.users.map {it.uniqueIps})
        assertEquals(listOf(3,2),data.users.map {it.totalIps})
        assertEquals(listOf("A","B"),data.users.first().nodes.map {it.node.name})
    }

    @Test fun refreshOnlyReadsNodesAndScanSkipsDisabled()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                calls+="$method $path"
                return when {
                    path=="nodes" -> buildJsonArray {add(node(a,true));add(node(b,false));add(node(c,true,true))}
                    method=="POST" && path=="connections/by-node/${a.uuid}" -> buildJsonObject {put("jobId","job-a")}
                    method=="GET" && path=="connections/by-node/job-a" -> result(a,7,"192.0.2.1")
                    method=="POST" && path=="users/resolve" -> buildJsonObject {put("id",7);put("username","demo")}
                    else -> throw Problem(Fault.FORMAT)
                }
            }
        }
        val state=SessionExplorerState()
        state.loadNodes(api)
        assertEquals(listOf("GET nodes"),calls)
        assertNull(state.result);assertEquals(listOf(a.uuid),state.nodes!!.map {it.uuid})
        state.scan(api)
        assertEquals(listOf("GET nodes","POST connections/by-node/${a.uuid}","GET connections/by-node/job-a","POST users/resolve"),calls)
        assertEquals("demo",state.result!!.users.single().name)
        assertFalse(state.scanning)
        state.loadNodes(api)
        assertEquals(1,calls.count {it.startsWith("POST connections/")})
        state.clearResults()
        assertNull(state.result);assertEquals(1,state.nodes!!.size)
        state.reset();assertNull(state.nodes)
    }

    @Test fun cancellationDoesNotStartANewJobAndErasesResult()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                calls+="$method $path"
                return when(method) {
                    "POST" -> buildJsonObject {put("jobId","job-a")}
                    else -> if(path=="nodes")buildJsonArray {add(node(a,true))}
                        else buildJsonObject {put("isCompleted",false);put("isFailed",false);put("result",JsonNull)}
                }
            }
        }
        val state=SessionExplorerState()
        state.loadNodes(api)
        val scan=launch {state.scan(api)}
        runCurrent();assertTrue(state.scanning)
        scan.cancelAndJoin();state.clearResults()
        advanceUntilIdle()
        assertEquals(1,calls.count {it.startsWith("POST connections/")})
        assertNull(state.result);assertFalse(state.scanning)
    }

    @Test fun disconnectConfirmationTargetsExactlyOneUserAndNode()=runTest {
        val user=aggregateSessions(listOf(ExplorerNodeResult(a,listOf(row(7,"192.0.2.1")))),0).users.single()
        val form=sessionsDropForm(user,a)
        val request=form.prepare(emptyMap()).request
        assertEquals("POST",request.method);assertEquals("connections/drop",request.path)
        assertTrue(request.queued)
        val body=request.body!!
        assertEquals("userIds",body.child("dropBy").text("by"))
        assertEquals(listOf("7"),body.child("dropBy")["userIds"]!!.arr().map {it.jsonPrimitive.content})
        assertEquals("specificNodes",body.child("targetNodes").text("target"))
        assertEquals(a.uuid,body.child("targetNodes")["nodeUuids"]!!.arr().single().jsonPrimitive.content)
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertEquals("nodes",path)
                return buildJsonArray {add(node(a,false))}
            }
        }
        assertFalse(form.checkFresh!!.invoke(api))
    }
}
