package dev.rw.console

import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PageStructureTest {
    private val svg="""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M0 0h24v24z"/></svg>"""
    private val row=buildJsonObject {
        put("uuid","00000000-0000-4000-8000-000000000081");put("name","Fixture")
        put("config",buildJsonObject {
            put("version","1");put("locales",jsonIds(listOf("en","ru")))
            put("baseTranslations",buildJsonObject {put("name",buildJsonObject {put("en","Name");put("ru","Имя")})})
            put("brandingSettings",buildJsonObject {put("title","Fixture")})
            put("svgLibrary",buildJsonObject {put("Icon",svg)})
            put("platforms",buildJsonObject {put("android",buildJsonObject {
                put("displayName",buildJsonObject {put("en","Android");put("ru","Андроид")});put("svgIconKey","Icon");put("apps",JsonArray(emptyList()))
            })})
        })
    }
    private fun next(form:ActionForm,changes:Map<String,String> = emptyMap())=form.prepare(form.initial+changes).request.body!!.child("config")
    private fun updated(config:JsonObject)=row.withFields("config" to config)
    private fun app(name:String,at:Int,current:JsonObject)=next(pageElementForm(current,listOf("platforms","android","apps",at.toString()),PageKind.APP),mapOf("name" to name))
    @Test fun nestedAddEditReorderRemovePreserveOtherData() {
        val first=app("App Alpha",0,row)
        val second=app("App Beta",1,updated(first))
        val prefix=listOf("platforms","android","apps","0")
        val block=pageElementForm(updated(second),prefix+listOf("blocks","0"),PageKind.BLOCK)
        val withBlock=next(block,mapOf("title.en" to "Install","title.ru" to "Установка","description.en" to "Open","description.ru" to "Откройте","svgIconKey" to "Icon"))
        val button=pageElementForm(updated(withBlock),prefix+listOf("blocks","0","buttons","0"),PageKind.BUTTON)
        val withButton=next(button,mapOf("text.en" to "Open","text.ru" to "Открыть","svgIconKey" to "Icon","link" to "https://example.invalid"))
        val apps=withButton.child("platforms").child("android").items("apps")
        assertEquals("Open",apps[0].items("blocks")[0].items("buttons")[0].child("text").text("en"))
        assertEquals("App Beta",apps[1].text("name"))
        val reordered=next(pageMoveElement(updated(withButton),prefix,1))
        assertEquals(apps.reversed(),reordered.child("platforms").child("android").items("apps"))
        val removed=next(pageDeleteElement(updated(reordered),prefix))
        assertEquals(listOf(apps.first()),removed.child("platforms").child("android").items("apps"))
        assertEquals(row.child("config").exclude("platforms"),removed.exclude("platforms"))
    }
    @Test fun localeAdditionCopiesEditableTranslationsAndRemovalRequiresAnotherLanguage() {
        val new=next(pageLocaleForm(row,"de",true),mapOf("translation-0" to "Name DE","translation-1" to "Android DE"))
        assertEquals(listOf("en","ru","de"),new.strings("locales"))
        assertEquals("Name DE",new.child("baseTranslations").child("name").text("de"))
        assertEquals("Android DE",new.child("platforms").child("android").child("displayName").text("de"))
        val removed=next(pageLocaleForm(updated(new),"ru",false))
        assertEquals(listOf("en","de"),removed.strings("locales"))
        assertEquals("Имя",removed.child("baseTranslations").child("name").text("ru")) // server normalizes on save
    }
    @Test fun svgStaticValidationAndReferencedIconProtection() {
        assertTrue(validPageSvg(svg));assertFalse(validPageSvg("<svg><script>alert(1)</script></svg>"))
        assertFalse(validPageSvg("<svg xmlns=\"http://www.w3.org/2000/svg\"><use href=\"https://example.invalid/a.svg\"/></svg>"))
        assertFalse(validPageSvg("<!DOCTYPE svg [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><svg>&x;</svg>"))
        val added=next(pageSvgForm(row),mapOf("key" to "NewIcon","svg" to svg))
        assertEquals(setOf("Icon","NewIcon"),added.child("svgLibrary").keys)
        assertEquals(row.child("config"),next(pageSvgForm(updated(added),"NewIcon",true)))
        assertTrue(runCatching {pageSvgForm(row,"Icon",true)}.isFailure)
    }
    @Test fun writeChecksEntirePriorPage() = runBlocking {
        val f=pageSvgForm(row); val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement=updated(row.child("config").withFields("version" to JsonPrimitive("2")))
        }
        assertFalse(f.checkFresh!!.invoke(api))
    }
}
