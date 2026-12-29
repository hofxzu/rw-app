package dev.rw.console

import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.textclassifier.TextClassifier
import android.widget.EditText
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

// Never pass clear credentials into Compose's text selection/classification pipeline.
internal class ProtectedEditText(context:Context):EditText(context) {
    var changed:((String)->Unit)?=null
    private var fromModel=false
    private val noToolbar=object:ActionMode.Callback {
        override fun onCreateActionMode(mode:ActionMode,menu:Menu)=false
        override fun onPrepareActionMode(mode:ActionMode,menu:Menu)=false
        override fun onActionItemClicked(mode:ActionMode,item:MenuItem)=false
        override fun onDestroyActionMode(mode:ActionMode)=Unit
    }
    init {
        setSingleLine(true)
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        transformationMethod=PasswordTransformationMethod.getInstance()
        setTextClassifier(TextClassifier.NO_OP)
        customSelectionActionModeCallback=noToolbar
        customInsertionActionModeCallback=noToolbar
        isLongClickable=false
        isSaveEnabled=false
        setSaveFromParentEnabled(false)
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        imeOptions=EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background=null
        setPadding(0,0,0,0)
        addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int)=Unit
            override fun afterTextChanged(s:Editable?) {
                if(!fromModel)changed?.invoke(s?.toString().orEmpty())
            }
        })
    }
    fun display(value:String) {
        if(text.toString()==value)return
        fromModel=true
        try { setText(value);setSelection(length()) } finally { fromModel=false }
    }
    override fun onTextContextMenuItem(id:Int):Boolean =
        if(id==android.R.id.paste || id==android.R.id.pasteAsPlainText || id==android.R.id.selectAll)
            super.onTextContextMenuItem(id) else false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ProtectedSecretField(
    value:String,change:(String)->Unit,label:String,modifier:Modifier=Modifier,
    enabled:Boolean=true,isError:Boolean=false,leadingIcon:(@Composable ()->Unit)?=null,onDone:(()->Unit)?=null
) {
    val context=LocalContext.current
    val changeNow by rememberUpdatedState(change)
    val doneNow by rememberUpdatedState(onDone)
    val interaction=remember { MutableInteractionSource() }
    var focus by remember { mutableStateOf<FocusInteraction.Focus?>(null) }
    val color=palette.onSurface.toArgb()
    val colors=OutlinedTextFieldDefaults.colors()
    // Let the native editor own both focus and its password accessibility node.
    Box(modifier.heightIn(min=56.dp)) {
        OutlinedTextFieldDefaults.DecorationBox(
            value=if(value.isEmpty())"" else "•",
            innerTextField={
                AndroidView(
                    factory={ctx->ProtectedEditText(ctx).apply {
                        changed={changeNow(it)}
                        setOnFocusChangeListener { _,hasFocus->
                            if(hasFocus && focus==null) {
                                val next=FocusInteraction.Focus()
                                focus=next
                                interaction.tryEmit(next)
                            } else if(!hasFocus) {
                                focus?.let { interaction.tryEmit(FocusInteraction.Unfocus(it)) }
                                focus=null
                            }
                        }
                        setOnEditorActionListener { view,action,_->
                            val done=doneNow
                            if(action==EditorInfo.IME_ACTION_DONE && done!=null) {
                                view.clearFocus();done();true
                            } else false
                        }
                    }},
                    modifier=Modifier.fillMaxWidth(),
                    update={view->
                        view.isEnabled=enabled
                        view.setTextColor(color)
                        view.contentDescription=label
                        view.display(value)
                    },
                    onRelease={view->view.changed=null;view.display("")}
                )
            },
            enabled=enabled,singleLine=true,visualTransformation=VisualTransformation.None,
            interactionSource=interaction,isError=isError,label={Text(label)},leadingIcon=leadingIcon,
            trailingIcon={TextButton(enabled=enabled,onClick={
                // Explicit user action only; do not resolve clipboard URIs or send text to another app.
                val clip=(context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
                if(clip!=null && clip.itemCount>0)clip.getItemAt(0).text?.let { changeNow(it.toString()) }
            }) {Text(tr("Вставить","Paste"))}},
            colors=colors,container={OutlinedTextFieldDefaults.Container(enabled=enabled,isError=isError,interactionSource=interaction,colors=colors,shape=radius)}
        )
    }
}
