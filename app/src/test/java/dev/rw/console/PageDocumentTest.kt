package dev.rw.console

import java.io.ByteArrayInputStream
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PageDocumentTest {
    private val config=buildJsonObject {
        put("version","1");put("locales",jsonIds(listOf("en","ru")))
        put("brandingSettings",buildJsonObject {put("title","Old");put("logoUrl","");put("supportUrl","about:blank")})
        put("baseSettings",buildJsonObject {put("metaTitle","Title");put("metaDescription","Description");put("showConnectionKeys",false);put("hideGetLinkButton",false)})
        put("uiConfig",buildJsonObject {put("subscriptionInfoBlockType","cards");put("installationGuidesBlockType","timeline")})
        put("baseTranslations",buildJsonObject {translationLabels.keys.forEach {put(it,buildJsonObject {put("en",it);put("ru",it)})}})
        put("svgLibrary",buildJsonObject {put("Icon","<svg viewBox=\"0 0 24 24\"><path d=\"M0 0h24v24z\"/></svg>")})
        put("platforms",buildJsonObject {put("android",buildJsonObject {put("displayName",buildJsonObject {put("en","Android");put("ru","Android")});put("svgIconKey","Icon");put("apps",JsonArray(emptyList()))})})
    }
    @Test fun strictDocumentReadAndLimit() {
        assertEquals(config,readPageDocument(ByteArrayInputStream(config.toString().encodeToByteArray())))
        assertTrue(runCatching{readPageDocument(ByteArrayInputStream(ByteArray(PAGE_DOCUMENT_LIMIT+1)))}.isFailure)
        assertTrue(runCatching{validatePageDocument(config.withFields("locales" to jsonIds(listOf("de"))))}.isFailure)
    }
    @Test fun exactUpstreamMergeModes() {
        val next=config.withFields("brandingSettings" to config.child("brandingSettings").withFields("title" to JsonPrimitive("New")),
            "svgLibrary" to config.child("svgLibrary").withFields("Another" to JsonPrimitive("<svg/>") ),"platforms" to JsonObject(emptyMap()))
        assertEquals(next,mergePageDocument(config,next,"full"))
        val icon=mergePageDocument(config,next,"svgLibrary")
        assertEquals(next.child("svgLibrary"),icon.child("svgLibrary"));assertEquals(config.exclude("svgLibrary"),icon.exclude("svgLibrary"))
        val platform=mergePageDocument(config,next,"platforms")
        assertEquals(next.child("platforms"),platform.child("platforms"));assertEquals(config.child("brandingSettings"),platform.child("brandingSettings"))
        assertEquals(config,mergePageDocument(config,next,"baseTranslations"))
    }
    @Test fun incompatiblePartialLocalesCannotBeWritten() {
        val next=config.withFields("locales" to jsonIds(listOf("en","de")),"platforms" to JsonObject(emptyMap()),
            "baseTranslations" to buildJsonObject {translationLabels.keys.forEach {put(it,buildJsonObject {put("en",it);put("de",it)})}})
        assertTrue(runCatching{mergePageDocument(config,next,"baseTranslations")}.isFailure)
        validatePageDocument(mergePageDocument(config,next,"platforms"))
    }
    @Test fun importRequiresExplicitModeAndPreservesUuid() {
        val row=buildJsonObject {put("uuid","00000000-0000-4000-8000-000000000081");put("name","Fixture");put("config",config)}
        val form=pageImportForm(row,config)
        assertTrue(runCatching{form.prepare(form.initial)}.isFailure)
        val request=form.prepare(form.initial+("mode" to "full")).request
        assertEquals(row.text("uuid"),request.body!!.text("uuid"));assertEquals(config,request.body.child("config"))
    }
}
