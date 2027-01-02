package dev.rw.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

// Use only the lists the signed-in user already opened. No new foreground
// requests, no names in preferences, saved state or accessibility test tags.
@Composable internal fun NotificationPicker(
    m:PanelModel,users:Boolean,initial:Set<String>,close:()->Unit,save:(Set<String>)->Unit
) {
    val rows=if(users)m.page?.rows else m.nodes
    val known=remember(rows,users) {
        rows.orEmpty().associate {
            if(users)it.text("id") to it.text("username") else it.text("uuid").lowercase() to it.text("name")
        }
    }
    var selected by remember { mutableStateOf(initial) }
    var term by remember { mutableStateOf("") }
    val id=term.trim().lowercase()
    val canAdd=if(users)validAlertUser(id) else uuidPattern.matches(id)
    val choices=remember(known,selected,id) {
        (initial+known.keys+selected).filter { it.contains(id) || known[it]?.contains(id,ignoreCase=true)==true }
    }
    BackHandler(onBack=close)
    LazyColumn(Modifier.fillMaxSize().testTag("notify-picker"),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { SettingsPanel {
            SectionTitle(if(users)tr("Пользователи","Users") else tr("Ноды","Nodes"))
            Small(if(users)tr("Введите ID или выберите из последней открытой страницы пользователей.",
                "Enter a user ID or choose from the last user page you opened.")
                else tr("Введите UUID или выберите из последнего открытого списка нод.",
                    "Enter a UUID or choose from the node list you last opened."))
            Small(tr("Выбрано","Selected")+" · ${selected.size} / $ALERT_SELECTION_LIMIT")
            OutlinedTextField(term,{ term=it.take(128) },Modifier.fillMaxWidth().testTag("notify-picker-input"),
                label={ Text(if(users)tr("ID или имя","ID or name") else tr("UUID или название","UUID or name")) },
                singleLine=true,shape=radius)
            if(canAdd && id !in selected)OutlinedButton(onClick={
                selected=selected+id
                term=""
            },enabled=selected.size<ALERT_SELECTION_LIMIT,shape=radius,
                modifier=Modifier.fillMaxWidth().testTag("notify-picker-add")) {
                Text(tr("Добавить","Add"))
            }
            if(selected.isEmpty())Small(tr("Без фильтра события отслеживаются для всех.",
                "Without a filter, events are monitored for everyone."))
            if(selected.isNotEmpty())Button(onClick={save(selected)},shape=radius,
                modifier=Modifier.fillMaxWidth().testTag("notify-picker-save")) {
                Text(tr("Только выбранные","Only selected"))
            }
            OutlinedButton(onClick={save(emptySet())},shape=radius,
                modifier=Modifier.fillMaxWidth().testTag("notify-picker-all")) {
                Text(if(users)tr("Все пользователи","All users") else tr("Все ноды","All nodes"))
            }
            TextButton(onClick=close,modifier=Modifier.testTag("notify-picker-cancel")) { Text(tr("Отмена","Cancel")) }
        } }
        if(choices.isEmpty() && id.isNotEmpty() && !canAdd)item { Panel {
            Small(if(users)tr("Нет совпадений. Укажите числовой ID.","No matches. Enter a numeric ID.")
                else tr("Нет совпадений. Укажите полный UUID.","No matches. Enter the full UUID."))
        } }
        items(choices) { value ->
            val checked=value in selected
            val enabled=checked || selected.size<ALERT_SELECTION_LIMIT
            Group {
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).testTag("notify-picker-row")
                    .toggleable(checked,enabled=enabled,role=Role.Checkbox) {
                        selected=if(it)selected+value else selected-value
                    },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Checkbox(checked,onCheckedChange=null,enabled=enabled)
                    Column(Modifier.weight(1f)) {
                        known[value]?.let { Text(it,style=MaterialTheme.typography.titleMedium) }
                        Small(value)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun NotificationLog(alerts:PanelNotifications,account:AlertAccount,close:()->Unit) {
    var rows by remember { mutableStateOf<List<DeliveredAlert>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var clearFailed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<AlertTopic?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    val zone=ZoneId.systemDefault()
    LaunchedEffect(account,alerts.historyVersion) {
        if(!clearing) {
            val entries=alerts.history(account)
            if(!clearing) {
                rows=entries
                failed=entries==null
                if(entries.orEmpty().none { it.topic==selected })selected=null
            }
        }
    }
    BackHandler(onBack=close)
    val all=rows.orEmpty()
    val groups=all.filter { selected==null || selected==it.topic }
        .groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
    LazyColumn(Modifier.fillMaxSize().testTag("notify-log"),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { SettingsPanel {
            SectionTitle(tr("История уведомлений","Notification history"))
            Small(tr("До $ALERT_HISTORY_LIMIT доставленных сводок за 30 дней. Время местное. Имена, адреса и идентификаторы в журнал не попадают.",
                "Up to $ALERT_HISTORY_LIMIT delivered summaries from the last 30 days, in local time. No names, addresses or identifiers are logged."))
            TextButton(onClick=close,modifier=Modifier.testTag("notify-log-back")) {
                Text(tr("К настройкам","Back to settings"))
            }
            if(clearFailed)Small(tr("Не удалось очистить историю. Повторите попытку.",
                "Could not clear history. Try again."),color=palette.error)
            when {
                failed -> Small(tr("Не удалось открыть журнал.","Could not open history."),color=palette.error)
                rows==null || clearing -> Small(tr("Загрузка…","Loading…"))
                all.isEmpty() -> Small(tr("Пока нет доставленных уведомлений.","No notifications delivered yet."),
                    Modifier.testTag("notify-log-empty"))
                else -> {
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        GlassFilterChip(selected==null,{selected=null},{Text(tr("Все","All"))})
                        for(topic in all.map { it.topic }.distinct()) {
                            GlassFilterChip(selected==topic,{selected=topic},{Text(topic.title.show())},
                                Modifier.testTag("notify-log-${topic.channel}"))
                        }
                    }
                    TextButton(onClick={confirm=true},modifier=Modifier.testTag("notify-log-clear")) {
                        Text(tr("Очистить историю","Clear history"),color=palette.error)
                    }
                }
            }
        } }
        for((date,entries) in groups) {
            item { SectionTitle(date.toString()) }
            items(entries) { entry ->
                Panel(Modifier.testTag("notify-log-entry")) {
                    Heading(entry.topic.title.show()+" · "+minuteString(Instant.ofEpochMilli(entry.at),zone).substringAfter(' '))
                    for((level,count) in entry.counts.toSortedMap()) {
                        val label=entry.topic.event(level).show()
                        if(entry.topic==AlertTopic.PANEL || entry.topic==AlertTopic.ACCESS)Small(label)
                        else Value(label,count.toString())
                    }
                }
            }
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},
        title={Text(tr("Очистить историю?","Clear history?"))},
        text={Text(tr("Пороги и очередь отправки сохранятся.","Thresholds and pending notifications will be kept."))},
        confirmButton={TextButton(onClick={
            confirm=false
            clearing=true
            clearFailed=false
            scope.launch {
                val updated=alerts.history(account,clear=true)
                clearFailed=updated==null
                if(updated!=null) {
                    rows=updated
                    selected=null
                }
                clearing=false
            }
        },modifier=Modifier.testTag("notify-log-confirm")) { Text(tr("Очистить","Clear"),color=palette.error) }},
        dismissButton={TextButton(onClick={confirm=false}) { Text(tr("Отмена","Cancel")) }})
}
