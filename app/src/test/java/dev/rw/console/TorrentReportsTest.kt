package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TorrentReportsTest {
    @Test fun exactReadRequests()=runTest {
        val calls=mutableSetOf<String>();val filter=TorrentFilter(user="1001")
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertNull(body);calls+=path
                assertEquals(if(path==torrentPath)filter.query() else emptyMap<String,String>(),query)
                return demoTorrent(path,query)
            }
        }
        val result=api.torrentOverview(filter)
        assertEquals(setOf(torrentPath,"$torrentPath/stats"),calls)
        assertEquals(1L,result.page.data!!.total);assertTrue(result.page.data!!.rows.single().blocked)
        assertEquals(1L,result.stats.data!!.reports)
        assertEquals("equals",Json.parseToJsonElement(filter.query()["filterModes"]!!).obj().text("userId"))
    }
    @Test fun deniedStatsAndMalformedRows()=runTest {
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                if(path.endsWith("stats"))throw Problem(Fault.FORBIDDEN)
                return buildJsonObject{put("total",1);put("records",buildJsonArray{add(JsonObject(emptyMap()))})}
            }
        }
        val result=api.torrentOverview(TorrentFilter());assertEquals(Fault.FORBIDDEN,result.stats.fault);assertEquals(Fault.FORMAT,result.page.fault)
    }
    @Test fun badIdentityAndWrongFilterRejected() {
        val fixture=demoTorrent(torrentPath,TorrentFilter().query());assertEquals(Fault.FORMAT,(runCatching{checkedTorrentPage(fixture,TorrentFilter(user="2"))}.exceptionOrNull() as Problem).fault)
        assertTrue(validTorrentUser(""));assertFalse(validTorrentUser("0"));assertFalse(validTorrentUser("9007199254740992"));assertFalse(validTorrentUser("1a"))
        assertTrue(checkedTorrentPage(demoTorrent(torrentPath,TorrentFilter(user="2").query()),TorrentFilter(user="2")).rows.isEmpty())
    }
}
