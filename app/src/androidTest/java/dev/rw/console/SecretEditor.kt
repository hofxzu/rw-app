package dev.rw.console

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo

/** Test the Android editor that the keyboard talks to. There is no Compose proxy for the secret. */
internal fun Activity.secretEditor():ProtectedEditText {
    fun find(view:View):ProtectedEditText? {
        if(view is ProtectedEditText && view.isShown)return view
        if(view is ViewGroup)for(i in 0 until view.childCount)
            find(view.getChildAt(i))?.let { return it }
        return null
    }
    return checkNotNull(find(window.decorView))
}

internal fun Activity.typeSecret(value:String) {
    val field=secretEditor()
    check(field.requestFocus())
    val info=EditorInfo()
    val keyboard=checkNotNull(field.onCreateInputConnection(info))
    check(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)
    field.selectAll()
    check(keyboard.commitText(value,1))
    check(field.text.toString()==value)
}
