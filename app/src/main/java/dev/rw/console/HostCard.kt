package dev.rw.console

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonObject

@Composable fun hostState(row:JsonObject)=when {
    row.flag("isDisabled") -> tr("Отключён","Disabled")
    row.flag("isHidden") -> tr("Скрыт","Hidden")
    else -> tr("Включён","Enabled")
}

@Composable fun HostSelection(m:PanelModel,rows:List<JsonObject>,all:List<JsonObject>) {
    val selected=all.filter { it.text("uuid") in m.selected }
    val label=if(selected.isEmpty())tr("Выбор","Selection") else tr("Выбрано","Selected")+" · "+selected.size
    MenuButton(label,"host-selection") { close ->
        if(rows.isNotEmpty())MenuOption(tr("Выбрать найденные","Select results"),"select-hosts") {
            close()
            m.select((m.selected+rows.map {it.required("uuid")}).take(500))
        }
        if(selected.isNotEmpty()) {
            MenuOption(tr("Снять выделение","Clear selection"),"clear-hosts"){close();m.select(emptySet())}
            MenuOption(tr("Изменить","Edit"),"bulk-hosts"){close();m.edit { hostEditor(selected=selected,dev=m.panelEdition==PanelEdition.DEV) }}
            for(action in HostAction.entries)MenuOption(action.label.show(),"hosts-$action",action==HostAction.DELETE) {
                close()
                m.edit { hostAction(selected,action) }
            }
        }
    }
}

@Composable fun HostDetails(row:JsonObject) {
    Panel {
        Heading(tr("Подключение","Connection"))
        Value(tr("Защита","Security"),row.text("securityLayer"))
        for(key in listOf("host","path","sni","alpn","fingerprint","serverDescription","vlessRouteId","mihomoIpVersion"))
            if(row.text(key).isNotBlank())Value(when(key) {
                "sni","alpn" -> key.uppercase()
                "path" -> tr("Путь","Path")
                "serverDescription" -> tr("Описание","Description")
                "vlessRouteId" -> "VLESS Route ID"
                "mihomoIpVersion" -> "Mihomo IP"
                else -> key.replaceFirstChar { it.uppercaseChar() }
            },row.text(key))
        Value(tr("Ноды","Nodes"),row.strings("nodes").size.toString())
        val policy=row.child("internalSquads")
        Value(tr("Внутренние сквады","Internal squads"),policy.text("mode")+" · "+policy.strings("squads").size)
        if(row.strings("includeInSrrRules").isNotEmpty())Value(tr("Правила","Rules"),row.strings("includeInSrrRules").joinToString())
        if(row.strings("excludeFromSubscriptionTypes").isNotEmpty())
            Value(tr("Исключения","Exclusions"),row.strings("excludeFromSubscriptionTypes").joinToString())
    }
}
