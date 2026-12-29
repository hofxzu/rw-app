package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*

internal data class SquadAccessibleNode(
    val uuid:String,val name:String,val country:String,
    val profileUuid:String,val profileName:String,val inbounds:List<String>
)
private fun JsonElement.asString()=(this as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.FORMAT)
private fun JsonObject.strictText(key:String)=getValueOrFault(key).asString()
private fun uuid(value:String)=value.takeIf{uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT)
internal fun checkedSquadNodes(row:JsonObject,squad:String):List<SquadAccessibleNode> {
    if(uuid(row.strictText("squadUuid"))!=uuid(squad))throw Problem(Fault.FORMAT)
    val nodes=row.getValueOrFault("accessibleNodes").arr().map {element->
        val node=element.obj()
        SquadAccessibleNode(uuid(node.strictText("uuid")),node.strictText("nodeName"),node.strictText("countryCode"),
            uuid(node.strictText("configProfileUuid")),node.strictText("configProfileName"),
            node.getValueOrFault("activeInbounds").arr().map{it.asString()})
    }
    if(nodes.map{it.uuid}.distinct().size!=nodes.size)throw Problem(Fault.FORMAT)
    return nodes
}
internal suspend fun Gateway.readSquadNodes(squad:String):List<SquadAccessibleNode> =
    checkedSquadNodes(get("internal-squads/${uuid(squad)}/accessible-nodes").obj(),squad)

internal fun demoSquadNodes(path:String,squads:List<JsonObject>,nodes:List<JsonObject>,profiles:List<JsonObject>):JsonObject {
    val parts=path.split('/')
    if(parts.size!=3 || parts[0]!="internal-squads" || parts[2]!="accessible-nodes")throw Problem(Fault.FORMAT)
    val squad=squads.singleOrNull{it.text("uuid")==parts[1]} ?: throw Problem(Fault.MISSING)
    val allowed=squad.items("inbounds").map{it.text("uuid")}.toSet()
    return buildJsonObject {
        put("squadUuid",squad.required("uuid"))
        put("accessibleNodes",buildJsonArray {
            for(node in nodes.sortedBy{it.number("viewPosition")}) {
                val config=node.child("configProfile")
                val profile=profiles.singleOrNull{it.text("uuid")==config.text("activeConfigProfileUuid")} ?: continue
                val inbounds=config.items("activeInbounds").filter{it.text("uuid") in allowed && it.text("profileUuid")==profile.text("uuid")}
                if(inbounds.isEmpty())continue
                add(buildJsonObject {
                    put("uuid",node.required("uuid"));put("nodeName",node.required("name"));put("countryCode",node.required("countryCode"))
                    put("configProfileUuid",profile.required("uuid"));put("configProfileName",profile.required("name"))
                    put("activeInbounds",buildJsonArray{inbounds.map{it.text("tag")}.distinct().forEach{add(it)}})
                })
            }
        })
    }
}
@Composable internal fun SquadNodesScreen(m:PanelModel) {
    val nodes=m.squadNodes ?: return
    LazyColumn(Modifier.fillMaxSize().testTag("squad-nodes-page"),
        contentPadding=screenPadding(top=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {FocusPanel {
            SectionTitle(m.squadName)
            Value(tr("Доступные ноды","Accessible nodes"),nodes.size.toString())
            Small(tr("Ноды с привязанными инбаундами сквада. Доступность не означает, что нода онлайн.",
                "Nodes with linked squad inbounds. Accessibility does not imply online status."))
            if(nodes.isEmpty())Small(tr("Нет доступных нод","No accessible nodes"))
        }}
        items(nodes,key={it.uuid}) {node->Panel {
            Column(Modifier.fillMaxWidth().testTag("squad-accessible-node")) {
                Heading(node.name)
                Value(tr("Страна","Country"),node.country)
                Value(tr("Конфиг-профиль","Config profile"),node.profileName)
                Value(tr("Инбаунды","Inbounds"),node.inbounds.joinToString(" · "))
                Value("UUID",node.uuid)
                Value(tr("UUID профиля","Profile UUID"),node.profileUuid)
            }
        }}
    }
}
