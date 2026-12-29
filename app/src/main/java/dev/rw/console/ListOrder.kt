package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*

internal fun orderSnapshot(items:List<JsonObject>):Map<String,Long> {
    val pairs=items.map{row->
        val id=row.required("uuid")
        val pos=(row["viewPosition"] as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull ?: throw Problem(Fault.FORMAT)
        if(!uuidPattern.matches(id) || pos<0)throw Problem(Fault.FORMAT)
        id to pos
    }
    if(pairs.map{it.first}.distinct().size!=pairs.size)throw Problem(Fault.FORMAT)
    return pairs.toMap()
}
fun reorderForm(section:String,items:List<JsonObject>):ActionForm {
    require(section in setOf("nodes","hosts","node-plugins","config-profiles","internal-squads","external-squads",
        "subscription-templates","subscription-page-configs"))
    val sorted=items.sortedBy { it.number("viewPosition") }
    val list=sorted.options(if(section=="hosts")"remark" else "name")
    val wrap=if(section in setOf("nodes","hosts"))section else "items"
    val initial=buildJsonObject {put("order",jsonIds(list.map(Option::id)))}
    val title=Label("Изменить порядок","Reorder")
    val area=Area.entries.singleOrNull {it.path==section}
    val templateType=if(area==Area.TEMPLATE)items.map{it.required("templateType")}.distinct().singleOrNull() ?: throw Problem(Fault.FORMAT) else null
    val original=orderSnapshot(items)
    val freshCheck:suspend Gateway.()->Boolean = {
        val current=if(area!=null)catalog(area) else get(section).arr().map{it.obj()}
        val scope=if(templateType!=null)current.filter{it.text("templateType")==templateType}else current
        orderSnapshot(scope)==original
    }
    return ActionForm(title,"",Label("Проверьте новый порядок списка.","Review the new list order."),
        listOf(Field("order",Label("Порядок","Order"),Input.ORDER,true,options=list)),initial,count=items.size,checkFresh=freshCheck) { changed ->
        val ids=changed.getValue("order").arr().map { it.jsonPrimitive.content }
        require(ids.size==list.size && ids.toSet()==list.map(Option::id).toSet())
        Change("POST","$section/actions/reorder",buildJsonObject {
            put(wrap,buildJsonArray {
                ids.forEachIndexed { i,id -> add(buildJsonObject { put("uuid",id);put("viewPosition",i) }) }
            })
        })
    }
}
@Composable fun ReorderField(field:Field,value:String,change:(String)->Unit) {
    val ids=splitValues(value)
    fun move(index:Int,delta:Int) {
        val next=ids.toMutableList()
        next.add(index+delta,next.removeAt(index))
        change(next.joinToString(", "))
    }
    ids.forEachIndexed { i,id ->
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Text((i+1).toString(),color=muted)
            Text(field.options.first { it.id==id }.name.show(),Modifier.weight(1f))
            IconButton(onClick={move(i,-1)},enabled=i>0,modifier=Modifier.testTag("up-$i")){
                Icon(Icons.Outlined.KeyboardArrowUp,tr("Выше","Move up"))
            }
            IconButton(onClick={move(i,1)},enabled=i<ids.lastIndex,modifier=Modifier.testTag("down-$i")){
                Icon(Icons.Outlined.KeyboardArrowDown,tr("Ниже","Move down"))
            }
        }
    }
}
