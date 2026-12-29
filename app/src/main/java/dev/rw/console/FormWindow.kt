package dev.rw.console

import android.app.DatePickerDialog
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import android.app.TimePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.LocalDateTime
import java.time.ZoneId

@Composable fun Label.show() = tr(ru,en)

// A form belongs to the retained PanelModel. Sensitive data remains in memory and is
// cleared with the form on real background/lock/reset, not when the activity rotates.
internal class FormDraft(private val spec:ActionForm) {
    val values=mutableStateMapOf<String,String>().apply { putAll(spec.initial) }
    val checked=mutableStateMapOf<String,Boolean>()
    var invalid by mutableStateOf<FieldError?>(null)
    var review by mutableStateOf<Review?>(if(spec.fields.isEmpty())spec.prepare(values) else null)
    var discard by mutableStateOf(false)
    val hasEdits get()=values.any { (name,value)-> value!=spec.initial[name] } || checked.values.any { it }
    fun clear():Boolean {
        val edited=hasEdits
        values.clear()
        values.putAll(spec.initial)
        checked.clear()
        invalid=null
        review=if(spec.fields.isEmpty())spec.prepare(values) else null
        discard=false
        return edited
    }
}

@Composable fun FormWindow(m:PanelModel,spec:ActionForm) = key(spec) {
    val draft=spec.draft
    val values=draft.values
    val checked=draft.checked
    var invalid by draft::invalid
    var review by draft::review
    var discard by draft::discard
    val submitted=m.formError in setOf(Fault.UNKNOWN_WRITE,Fault.COUNT_CHANGED,Fault.STALE_FORM)
    val focus=LocalFocusManager.current
    val editorScroll=rememberScrollState()
    val reviewScroll=remember(review) { ScrollState(0) }
    fun close() {
        if(m.writing)return
        if(!submitted && draft.hasEdits) {
            focus.clearFocus()
            discard=true
        } else m.closeForm()
    }
    fun back() {
        if(m.writing) return
        if(!submitted && review!=null && spec.fields.isNotEmpty()){
            review=null
            m.clearFormError()
        } else close()
    }
    val secure=if(!m.demo && spec.fields.any(Field::needsSecureWindow))
        SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
    Dialog(onDismissRequest=::back,properties=DialogProperties(
        dismissOnClickOutside=false,usePlatformDefaultWidth=false,securePolicy=secure)) {
        Surface(Modifier.fillMaxSize().testTag("form"),color=canvas,contentColor=palette.onBackground) {
            GlassPage(m.dockRenderMode,modifier=Modifier.safeDrawingPadding().imePadding(),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max=740.dp).fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Lens(Modifier.size(48.dp),24.dp) {
                        IconButton(onClick=::back,enabled=!m.writing,modifier=Modifier.fillMaxSize().testTag("form-back")) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack,tr("Назад","Back"))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(spec.title.show(),style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics { heading() })
                        Small(spec.target)
                    }
                    if(m.demo)Tag(tr("ДЕМО","DEMO"),amber)
                }
                if(m.writing)LinearProgressIndicator(Modifier.fillMaxWidth())
                else SectionRule()
                key(review!=null) {
                    Column(Modifier.weight(1f).widthIn(max=740.dp).fillMaxWidth().verticalScroll(if(review==null)editorScroll else reviewScroll)
                        .padding(16.dp), verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        val preview=review
                        if(preview==null) {
                            if(spec.bulk)Small(tr("Применятся только отмеченные поля.","Only checked fields will change."))
                            spec.fields.filter { spec.visible(it,values) }.forEachIndexed { index,f ->
                                key(f.name) {
                                    f.section?.let {
                                        if(index>0)SectionRule()
                                        SectionTitle(it.show(),Modifier.padding(top=4.dp))
                                    }
                                    val included=!spec.bulk || checked[f.name]==true
                                    if(spec.bulk) {
                                        Row(Modifier.fillMaxWidth().clickable(enabled=f.enabled) {
                                            checked[f.name]=!included
                                        }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                                            Checkbox(included,{ checked[f.name]=it },enabled=f.enabled,modifier=Modifier.testTag("include-"+f.name))
                                            Text(f.label.show())
                                        }
                                    }
                                    val control=if(f.parent==null)f else f.copy(options=f.options.filter { it.parent==values[f.parent] })
                                    if(included)FieldControl(control,values.getValue(f.name),invalid?.takeIf { it.field==f.name }) { updated ->
                                        if(values[f.name]!=updated) {
                                            spec.fields.filter { it.parent==f.name }.forEach { child -> values[child.name]="" }
                                            if(f.name=="configProfileInboundUuid") {
                                                val port=control.options.find { it.id==updated }?.port
                                                if(port!=null) {
                                                    values["port"]=port
                                                    if(spec.bulk)checked["port"]=true
                                                }
                                            }
                                        }
                                        values[f.name]=updated
                                        invalid=null
                                    }
                                }
                            }
                        } else {
                            FocusPanel {
                                Heading(tr("Подтверждение","Confirmation"))
                                Value(tr("Затронуто объектов","Affected items"),spec.count.toString())
                                if(!m.demo && m.formError==null)when(m.access(preview.request)) {
                                    Access.DENIED -> Notice(Fault.FORBIDDEN)
                                    Access.UNKNOWN -> Small(tr("При отправке панель проверит право на это действие.",
                                        "The panel will check permission for this action when submitted."))
                                    Access.ALLOWED -> Unit
                                }
                                spec.warning?.let { Text(it.show(),color=amber,style=MaterialTheme.typography.bodyMedium) }
                                if(m.demo)Small(tr("Изменения действуют только в этом демо.","Changes only affect this demo."))
                            }
                            preview.fields.forEach { change ->
                                val f=change.field
                                SectionRule()
                                Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                    Heading(f.label.show())
                                    if(!f.sensitive && f.type in setOf(Input.JSON,Input.YAML)) {
                                        Text(DocumentText.changes(change.before,change.after),
                                            style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)
                                    } else {
                                        if(!spec.creating && !spec.bulk)Small(f.labelFor(change.before,m.russian))
                                        Text(f.labelFor(change.after,m.russian),style=MaterialTheme.typography.titleSmall)
                                    }
                                }
                            }
                        }
                    }
                }
                SectionRule()
                Column(Modifier.widthIn(max=740.dp).fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    invalid?.let { error ->
                        val label=spec.fields.firstOrNull { it.name==error.field }?.label?.show()
                        Text(listOfNotNull(label,error.reason.show()).joinToString(" · "),color=palette.error,
                            modifier=Modifier.testTag("invalid-field").semantics { liveRegion=LiveRegionMode.Polite })
                    }
                    DraftDiscardedNotice(m)
                    m.formError?.let { Notice(it) }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick=::close,enabled=!m.writing,shape=androidx.compose.foundation.shape.CircleShape,
                            modifier=Modifier.weight(1f).heightIn(min=52.dp).testTag("cancel")) {
                            Text(if(submitted)tr("Закрыть и обновить","Close and refresh")else tr("Отмена","Cancel"))
                        }
                        if(!submitted)Button(onClick={
                            focus.clearFocus()
                            val pending=review
                            if(pending!=null)m.save(spec,pending)
                            else try {
                                invalid=null
                                review=spec.prepare(values,checked.filterValues { it }.keys)
                            }catch(e:FieldError) { invalid=e }
                        },enabled=!m.writing && m.formError!=Fault.FORBIDDEN && review?.let { m.access(it.request)!=Access.DENIED }!=false,shape=androidx.compose.foundation.shape.CircleShape,
                            colors=if(review!=null && spec.warning!=null) ButtonDefaults.buttonColors(containerColor=palette.error,
                                contentColor=palette.onError) else ButtonDefaults.buttonColors(),
                            modifier=Modifier.weight(1.25f).heightIn(min=52.dp).testTag(if(review==null)"review" else "confirm")) {
                            Text(if(review==null)tr("Проверить","Review") else tr("Подтвердить","Confirm"))
                        }
                    }
                }
            }
        }
    }
    if(discard)AlertDialog(
        onDismissRequest={discard=false},properties=DialogProperties(securePolicy=secure),
        title={Text(tr("Отменить изменения?","Discard changes?"))},
        text={Text(tr("Несохранённые изменения будут потеряны.","Unsaved changes will be lost."))},
        confirmButton={TextButton(onClick={
            discard=false
            m.closeForm()
        },modifier=Modifier.testTag("discard-confirm")) {Text(tr("Отменить изменения","Discard changes"),color=palette.error)}},
        dismissButton={TextButton(onClick={discard=false},modifier=Modifier.testTag("discard-keep")) {
            Text(tr("Продолжить редактирование","Keep editing"))
        }}
    )
}

@Composable private fun formFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor=palette.surfaceVariant,unfocusedContainerColor=palette.surfaceVariant,
    unfocusedIndicatorColor=Color.Transparent
)

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FieldControl(field:Field,value:String,error:FieldError?,change:(String)->Unit) {
    val label=field.label.show()+if(field.required)" *" else ""
    val tag=Modifier.testTag("field-"+field.name)
    val russian=Ru.current
    val context=LocalContext.current
    val picker=field.type in setOf(Input.PICK,Input.MULTI)
    Column(Modifier.fillMaxWidth().then(if(picker)Modifier.animateContentSize(tween(280,easing=softMotion)) else Modifier),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        when {
            field.readOnly -> {
                Text(label)
                Small(tr("Только чтение","Read only"))
                OutlinedTextField(value,{},readOnly=true,modifier=tag.fillMaxWidth(),shape=radius,maxLines=8,
                    textStyle=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace))
            }
            !field.enabled -> {
                Text(label)
                Small(tr("Нет доступа к связанным данным. Поле останется без изменений.",
                    "Related data is unavailable. This field will stay unchanged."))
            }
            field.type==Input.GIB -> {
                var unit by remember { mutableStateOf(TrafficUnit.from(value)) }
                val amount=value.removeSuffix(" "+unit.name)
                TextField(amount,{change(if(it.isBlank()) "" else it+" "+unit.name)},
                    modifier=tag.fillMaxWidth(),shape=radius,colors=formFieldColors(),label={Text(label)},isError=error!=null,
                    singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    TrafficUnit.entries.forEach { next ->
                        GlassFilterChip(next==unit,{
                            if(value.isBlank()) unit=next
                            else {
                                val bytes=try { field.parse(value).jsonPrimitive.long } catch(_:FieldError) { return@GlassFilterChip }
                                unit=next
                                change(next.format(bytes.toBigDecimal()))
                            }
                        },{Text(next.name)},modifier=Modifier.testTag("unit-"+next.name))
                    }
                }
            }
            field.type==Input.HEADERS -> HeaderRows(field,value,change)
            field.type==Input.IPS -> IpList(value,change)
            field.type==Input.ORDER -> ReorderField(field,value,change)
            field.type==Input.SWITCH -> Row(tag.fillMaxWidth().toggleable(value=="true",role=Role.Switch) { change(it.toString()) }
                .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(label,Modifier.weight(1f))
                Switch(value=="true",onCheckedChange=null)
            }
            field.type==Input.PICK || field.type==Input.MULTI -> {
                val multi=field.type==Input.MULTI
                var expanded by remember { mutableStateOf(false) }
                var query by remember { mutableStateOf("") }
                val selected=if(multi)splitValues(value) else listOf(value)
                TextButton(onClick={expanded=!expanded},shape=radius,modifier=tag.fillMaxWidth().heightIn(min=58.dp),
                    colors=ButtonDefaults.textButtonColors(containerColor=palette.surfaceVariant,contentColor=palette.onSurface),
                    contentPadding=PaddingValues(horizontal=14.dp,vertical=9.dp)) {
                    Column(Modifier.weight(1f)){
                        Small(label)
                        Text(if(value.isBlank())tr("Не выбрано","Not selected")else field.labelFor(value,russian),
                            style=MaterialTheme.typography.bodyLarge)
                    }
                    MenuChevron(expanded)
                }
                if(expanded)Panel {
                    if(field.options.size>8)OutlinedTextField(query,{query=it},singleLine=true,shape=radius,
                        label={Text(tr("Поиск","Search"))},modifier=Modifier.fillMaxWidth())
                    if(!field.required || multi)TextButton(onClick={change("");expanded=false}) {
                        Text(tr("Очистить","Clear"))
                    }
                    val choices=field.options.filter { it.name.value(russian).contains(query,true) }
                    if(choices.isEmpty())Small(tr("Нет вариантов","No options"))
                    val optionRow:@Composable (Int)->Unit = { index ->
                        val option=choices[index]
                        val current=option.id in selected
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("option-${field.name}-$index").clickable {
                            if(multi) change((if(current)selected-option.id else selected+option.id).joinToString(", "))
                            else { change(option.id); expanded=false }
                        }.semantics(mergeDescendants=true) { this.selected=current },
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            if(multi) Checkbox(current,null) else RadioButton(current,null)
                            Text(option.name.show(),style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if(choices.size<=8) {
                        choices.indices.forEach { optionRow(it) }
                    } else androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max=265.dp)) {
                        items(choices.size) { index -> optionRow(index) }
                    }
                }
            }
            field.type==Input.SECRET -> ProtectedSecretField(value,change,label,modifier=tag.fillMaxWidth(),isError=error!=null)
            else -> {
                val code=field.type in setOf(Input.JSON,Input.YAML)
                val multiline=code || field.type in setOf(Input.NOTE,Input.LINES)
                val keyboard=when(field.type) {
                    Input.NUMBER-> KeyboardType.Number
                    Input.DECIMAL -> KeyboardType.Decimal
                    Input.EMAIL->KeyboardType.Email
                    else->KeyboardType.Text
                }
                TextField(value,change,modifier=tag.fillMaxWidth(),shape=radius,colors=formFieldColors(),
                    label={Text(label)},isError=error!=null,
                    singleLine=!multiline,minLines=if(code)8 else if(multiline)3 else 1,maxLines=if(code)20 else if(multiline)8 else 1,
                    keyboardOptions=KeyboardOptions(keyboardType=keyboard,autoCorrectEnabled=false),
                    textStyle=if(code) MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace)
                        else MaterialTheme.typography.bodyLarge)
                if(field.type==Input.DATE) {
                    val current=runCatching { LocalDate.parse(value) }.getOrElse { LocalDate.now(ZoneOffset.UTC) }
                    Small("YYYY-MM-DD · UTC")
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        TextButton(shape=radius,contentPadding=PaddingValues(horizontal=6.dp),onClick={
                            DatePickerDialog(context,{_,year,month,day ->
                                change(LocalDate.of(year,month+1,day).toString())
                            },current.year,current.monthValue-1,current.dayOfMonth).show()
                        }) { Text(tr("Дата","Date")) }
                        for(months in listOf(1L,3L,12L))TextButton(contentPadding=PaddingValues(horizontal=6.dp),onClick={change(current.plusMonths(months).toString())}) {
                            Text("+$months "+tr("мес.","mo"))
                        }
                    }
                }
                if(field.type==Input.TIME) {
                    val current=runCatching { LocalDateTime.parse(value,localMinutes) }.getOrElse { LocalDateTime.now() }
                    Small("YYYY-MM-DD HH:mm · "+ZoneId.systemDefault().id)
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        TextButton(shape=radius,contentPadding=PaddingValues(horizontal=6.dp),onClick={
                            DatePickerDialog(context,{_,year,month,day ->
                                TimePickerDialog(context,{_,h,mm ->
                                    val date=LocalDateTime.of(year,month+1,day,h,mm)
                                    change(date.format(localMinutes))
                                },current.hour,current.minute,true).show()
                            },current.year,current.monthValue-1,current.dayOfMonth).show()
                        }) { Text(tr("Дата и время","Date and time")) }
                        for(months in listOf(1L,3L,12L))TextButton(contentPadding=PaddingValues(horizontal=6.dp),onClick={
                            change(current.plusMonths(months).format(localMinutes))
                        }) { Text("+$months "+tr("мес.","mo")) }
                    }
                }
            }
        }
        field.hint?.let { Small(it.show()) }
        error?.let { Small(it.reason.show(),color=palette.error) }
    }
}
