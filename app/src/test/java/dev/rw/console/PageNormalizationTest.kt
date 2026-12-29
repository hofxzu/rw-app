package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PageNormalizationTest {
    private val config=Json.parseToJsonElement("""{"version":"1","locales":["en","ru"],"baseSettings":{"metaTitle":"Title"},
        "baseTranslations":{"at":{"ru":"в","en":"at"},"name":{"ru":"Имя","en":"Name"}},
        "platforms":{"linux":{"apps":[{"blocks":[{"description":{"ru":" Текст ","en":"Text"}}]}]}}}""").obj()
    @Test fun warningShowsEveryServerSideChangeWithoutDeletingItInTheClient() {
        val forecast=pageNormalization(config)
        assertEquals(listOf("baseTranslations.at"),forecast.removed)
        assertEquals(listOf("platforms.linux.apps[0].blocks[0].description.ru"),forecast.trimmed)
        val row=buildJsonObject {put("name","Fixture");put("uuid","test");put("config",config)}
        val edit=pageForm(row,PageSection.BASE)
        for(key in forecast.removed+forecast.trimmed) {
            assertTrue(edit.warning!!.ru.contains(key))
            assertTrue(edit.warning!!.en.contains(key))
        }
        val wire=edit.prepare(edit.initial+("metaTitle" to "Sample")).request.body!!.child("config")
        assertEquals(config["baseTranslations"],wire["baseTranslations"])
        assertEquals(config["platforms"],wire["platforms"])
        assertEquals(subscriptionWarning,pageNormalization(forecast.result).warning())
    }
    @Test fun emptyTranslationIsRejectedBeforeNetwork() {
        val row=buildJsonObject {put("name","Fixture");put("uuid","test");put("config",config)}
        val edit=pageForm(row,PageSection.TRANSLATIONS)
        assertThrows(FieldError::class.java) {edit.prepare(edit.initial+("name.en" to " "))}
    }
}
