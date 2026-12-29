package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*

@Composable fun NodeToolbar(m:PanelModel,visible:List<JsonObject>) {
    val all=m.nodes.orEmpty()
    val selected=all.filter { it.text("uuid") in m.selected }
    Row(verticalAlignment=Alignment.CenterVertically) {
        if(!m.demo && all.isNotEmpty())CompactMenu(Icons.Outlined.MoreVert,if(selected.isEmpty())tr("Действия","Actions")else tr("Выбрано","Selected")+" · "+selected.size,"node-tools",selected.size){ close ->
            if(visible.isNotEmpty())MenuOption(tr("Выбрать видимые","Select visible"),"select-nodes") {
                close()
                m.select(visible.map { it.required("uuid") })
            }
            if(selected.isEmpty()){
                MenuOption(tr("Изменить порядок","Reorder"),"reorder-nodes"){
                    close()
                    m.edit { reorderForm("nodes",all) }
                }
                MenuOption(tr("Перезапустить все ноды","Restart all nodes"),"restart-all",true) {
                    close()
                    m.edit { nodeAction(all,NodeAction.RESTART,all=true) }
                }
            }else {
                MenuOption(tr("Снять выделение","Clear selection"),"clear-nodes") { close();m.select(emptySet()) }
                MenuOption(tr("Изменить поля","Update fields"),"bulk-nodes") {
                    close()
                    m.edit { nodeForm(selected=selected,integrationsEnabled=m.nodeIntegrations) }
                }
                MenuOption(tr("Сменить профиль","Change profile"),"bulk-profile") {
                    close()
                    m.edit { nodeForm(selected=selected,profileOnly=true) }
                }
                NodeAction.entries.filterNot { it==NodeAction.DELETE }.forEach { action ->
                    MenuOption(action.label.show(),"bulk-node-$action"){
                        close()
                        m.edit { nodeAction(selected,action,bulk=true) }
                    }
                }
            }
        }
    }
}
@Composable fun NodeActions(m:PanelModel,node:JsonObject) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        EditAction("edit-node",!m.busy) { m.edit { nodeForm(node,integrationsEnabled=m.nodeIntegrations) } }
        if(!m.demo)MenuButton(tr("Действия","Actions"),"node-actions",Modifier.weight(1f),true){ close ->
            listOf(if(node.flag("isDisabled"))NodeAction.ENABLE else NodeAction.DISABLE,
                NodeAction.RESTART,NodeAction.RESET_TRAFFIC,NodeAction.DELETE).forEach { action ->
                MenuOption(action.label.show(),"node-$action",action==NodeAction.DELETE){
                    close()
                    m.edit { nodeAction(listOf(node),action) }
                }
            }
        }
    }
}

@Composable fun IpList(value:String,change:(String)->Unit) {
    val ips=remember(value) { (if(value.isEmpty()) JsonArray(emptyList()) else parseBoundedJson(value).arr()).map { it.obj() } }
    fun apply(index:Int,row:JsonObject?) {
        val next=ips.toMutableList()
        if(row==null)next.removeAt(index) else next[index]=row
        change(JsonArray(next).toString())
    }
    Heading(tr("IP-адреса","IP addresses"))
    ips.forEachIndexed { i,row ->
        Panel {
            Row(verticalAlignment=Alignment.CenterVertically) {
                OutlinedTextField(row.text("ip"),{apply(i,row.withFields("ip" to JsonPrimitive(it)))},
                    shape=radius,modifier=Modifier.weight(1f).testTag("ip-$i"),singleLine=true,label={Text("IPv4 / IPv6")})
                IconButton(onClick={ apply(i,null) }) { Icon(Icons.Outlined.Delete,tr("Удалить адрес","Remove address")) }
            }
            Choose(tr("Назначение","Purpose"),ipStates,row.text("status"),
                { apply(i,row.withFields("status" to JsonPrimitive(it))) })
        }
    }
    OutlinedButton(onClick={ change(JsonArray(ips+buildJsonObject {
        put("ip","")
        put("status","UNKNOWN")
    }).toString()) },enabled=ips.size<64,shape=radius,modifier=Modifier.testTag("add-ip")) {
        Text(tr("Добавить IP","Add IP"))
    }
}
