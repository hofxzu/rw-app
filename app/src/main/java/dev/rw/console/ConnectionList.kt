package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable fun ConnectionList(m:PanelModel) {
    val target=m.connections ?: return
    val byUser=target==Connections.USER
    val data=m.addresses
    val fault=m.error
    LazyColumn(Modifier.fillMaxSize().testTag("connection-list"),contentPadding=screenPadding(),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item {
            FocusPanel {
                SectionTitle(m.detail?.text(if(byUser)"username" else "name").orEmpty())
                Small(tr("IP-подключения · только просмотр","IP connections · read only"))
                if(m.busy) {
                    val percent=m.progress
                    Small(if(data!=null && !byUser)tr("Получение имён пользователей","Looking up usernames") else if(m.readingResult)tr("Ожидание ответа нод","Waiting for nodes") else
                        tr("Запрос подключений","Requesting connections"),
                        Modifier.semantics {liveRegion=LiveRegionMode.Polite},palette.primary)
                    if(percent!=null)Value(tr("Готово","Progress"),"$percent%")
                } else if(fault!=null) {
                    Notice(fault,if(fault==Fault.FORBIDDEN)null else m::reload)
                    if(fault==Fault.FORBIDDEN)Small(tr("Для этого шага требуется ","This step requires ")+target.scope(m.readingResult))
                } else if(data!=null) {
                    if(data.isEmpty())Small(tr("Панель не вернула адресов","No addresses returned"),Modifier.testTag("connections-empty"))
                    else Value(tr("Записей","Entries"),data.size.toString())
                    if(byUser)Small(tr("Некоторые ноды могли не ответить. По этому списку нельзя определить онлайн.",
                        "Some nodes may not have responded. This list does not establish online status."))
                }
            }
        }
        items(data.orEmpty()) { row ->
            ListRow(Modifier.testTag("connection-row")) {
                Small(row.owner,color=palette.secondary)
                Text(row.ip,style=MaterialTheme.typography.titleMedium,fontFamily=mono)
                Value(tr("Последняя активность","Last seen"),row.lastSeen?.let {date(it.toString(),true)} ?: "—")
            }
        }
    }
}
