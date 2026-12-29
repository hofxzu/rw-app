package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MetadataTest {
    @Test fun demoUsesReadOnlySyntheticMetadata()=runTest {
        val api=DemoGateway(File("src/main/assets/demo.json").readText())
        val first=api.readMetadata(Screen.USER_METADATA,"1001").data!!
        assertTrue(first.flag("fixture"))
        assertNull(api.readMetadata(Screen.USER_METADATA,"1032").data)
        val node=api.readMetadata(Screen.NODE_METADATA,"00000000-0000-4000-8000-000000000001").data!!
        assertTrue(node.flag("fixture"))
    }
    @Test fun previewBoundAndStrictErrorCode() {
        val json=buildJsonObject{put("a",buildJsonArray{add(JsonNull);add(true);add("example")})}
        assertEquals(json,Json.parseToJsonElement(metadataPreview(json)!!))
        assertNull(metadataPreview(buildJsonObject {put("a","x".repeat(65537))}))
        assertFalse(isMetadataReadPath("/api/metadata/node/"+"-".repeat(36)))
        assertFalse(isMetadataAbsent("""{"message":"A226"}"""))
        assertFalse(isMetadataAbsent("not json"))
        assertTrue(isMetadataAbsent("""{"errorCode":"A226"}"""))
    }
}
