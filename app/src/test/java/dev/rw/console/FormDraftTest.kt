package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class FormDraftTest {
    @Test fun retainedDraftTracksUserInputAndClearsToInitialState() {
        val form=ActionForm(Label("Edit"),"fixture",fields=listOf(
            Field("secret",Label("Secret"),Input.SECRET),
            Field("note",Label("Note"))
        ),original=buildJsonObject {put("note","original")}) {body->Change("PATCH","nodes/fixture",body=body)}
        val draft=form.draft
        assertFalse(draft.hasEdits)
        draft.values["secret"]="fixture-token"
        draft.values["note"]="changed"
        draft.checked["note"]=true
        draft.review=form.prepare(draft.values)
        draft.discard=true
        assertSame(draft,form.draft)
        assertTrue(draft.hasEdits)
        assertTrue(form.clearDraft())
        assertFalse(form.clearDraft())
        assertEquals("",draft.values["secret"])
        assertEquals("original",draft.values["note"])
        assertTrue(draft.checked.isEmpty())
        assertNull(draft.review)
        assertFalse(draft.discard)
        assertFalse(draft.hasEdits)
    }
    @Test fun loginDraftClearsAllInput() {
        val draft=LoginDraft()
        draft.address="example.invalid"
        draft.secret="fixture-only-token"
        draft.save=true
        assertTrue(draft.clear())
        assertFalse(draft.clear())
        assertEquals("",draft.address)
        assertEquals("",draft.secret)
        assertFalse(draft.save)
    }
}
