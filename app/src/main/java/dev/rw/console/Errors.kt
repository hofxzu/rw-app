package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable fun describe(fault: Fault) = when(fault) {
    Fault.ADDRESS -> tr("Укажите HTTPS-адрес панели без пути, параметров и пароля.","Enter the panel HTTPS origin without a path, query or password.")
    Fault.TOKEN -> tr("Проверьте формат API-токена.","Check the API token format.")
    Fault.NETWORK -> tr("Панель недоступна. Проверьте сеть, DNS и адрес панели.","Panel unreachable. Check the network, DNS and panel address.")
    Fault.TIMEOUT -> tr("Время ожидания истекло. Проверьте соединение и повторите чтение.","Request timed out. Check the connection and retry the read.")
    Fault.CERTIFICATE -> tr("Не удалось проверить TLS-соединение. Проверьте сертификат и имя сервера.","TLS verification failed. Check the certificate and server name.")
    Fault.UNAUTHORIZED -> tr("401 · Токен не принят. Проверьте его в панели.","401 · Token rejected. Check it in the panel.")
    Fault.FORBIDDEN -> tr("403 · Панель запретила это действие. Проверьте права доступа и настройки прокси.","403 · Action denied. Check permissions and proxy policy.")
    Fault.VERSION -> tr("Поддерживаются проверенные backend-сборки Remnawave 3.4.11: stable (68536668) и dev (1f64d22). Другой сервер не поддерживается.","Supported Remnawave 3.4.11 backend builds: stable (68536668) and dev (1f64d22). Other builds are unsupported.")
    Fault.REDIRECT -> tr("Сервер предложил перенаправление. Укажите конечный HTTPS-адрес.","Redirect refused. Use the final HTTPS address.")
    Fault.MISSING -> tr("Объект не найден. Обновите список.","Item not found. Refresh the list.")
    Fault.METADATA_MISSING -> tr("Метаданные отсутствуют.","No metadata exists.")
    Fault.VALIDATION -> tr("Сервер отклонил данные. Проверьте поля и конфликты.","Server rejected the data. Check fields and conflicts.")
    Fault.SERVER -> tr("Ошибка сервера. Проверьте доступность панели.","Server error. Check panel availability.")
    Fault.RATE_LIMIT -> tr("Превышен лимит запросов. Повторите позже.","Rate limit reached. Try again later.")
    Fault.FORMAT -> tr("Неожиданный формат ответа. Проверьте адрес и версию панели.","Unexpected response. Check the panel address and version.")
    Fault.STORAGE -> tr("Хранилище недоступно. Проверьте блокировку устройства или войдите без сохранения.","Storage unavailable. Check your screen lock or connect without saving.")
    Fault.UNKNOWN_WRITE -> tr("Исход операции неизвестен. Обновите данные и проверьте результат перед новой отправкой.","Outcome unknown. Refresh and verify the result before submitting again.")
    Fault.LOGIN_INPUT -> tr("Введите действительный API-токен панели.","Enter a valid panel API token.")
    Fault.LOGIN_DISABLED -> tr("Панель не разрешает вход по паролю. Данные для входа не отправлены.","Password sign-in is disabled. No credentials were sent.")
    Fault.LOGIN_REJECTED -> tr("Панель отклонила вход. Проверьте данные и условия доступа.","Sign-in rejected. Check credentials and access requirements.")
    Fault.LOGIN_UNSUPPORTED -> tr("Панель не поддерживает ожидаемый способ входа.","The expected sign-in method is unavailable.")
    Fault.LOGIN_STEP -> tr("Сессия не выдана. Дополнительный шаг входа не поддерживается.","No session was issued. Further sign-in steps are unsupported.")
    Fault.ADMIN_RESTRICTED -> tr("403 · Пароль принят. Эта сборка допускает сессию администратора только из браузера. В приложении нужен API-токен.","403 · Password accepted. This build only accepts administrator sessions from browsers. Use an API token in this app.")
    Fault.SESSION_EXPIRED -> tr("Сессия истекла или отозвана. Войдите снова.","Session expired or revoked. Sign in again.")
    Fault.STALE_FORM -> tr("Запись изменилась на панели. Закройте форму и проверьте свежие данные. Сохранение отменено.",
        "This record changed on the panel. Close the form and review the latest data. No changes were sent.")
    Fault.COUNT_CHANGED -> tr("Изменилось количество объектов. Обновите данные и проверьте выбор.","The item count changed. Refresh and review the scope.")
    Fault.JOB_FAILED -> tr("Панель не получила подключения. Проверьте доступность ноды.","The panel could not retrieve connections. Check node availability.")
    Fault.GEO_FAILED -> tr("Не удалось выполнить геопроверку. Проверьте доступность ноды и параметры проверки.","Geocheck failed. Check node availability and the geocheck parameters.")
    Fault.JOB_MISSING -> tr("Результат задания недоступен или истёк. Обновите список.","Job result unavailable or expired. Refresh the list.")
    Fault.UNSUPPORTED -> tr("Функция недоступна в этом режиме.","Unavailable in this mode.")
}

@Composable fun Notice(fault: Fault,retry: (() -> Unit)?=null) {
    Surface(Modifier.fillMaxWidth().testTag("error-$fault").semantics { liveRegion=LiveRegionMode.Polite },
        color=palette.errorContainer,contentColor=palette.onErrorContainer,shape=radius) {
        Column(Modifier.padding(12.dp),horizontalAlignment=Alignment.Start) {
            Text(describe(fault),style=MaterialTheme.typography.bodyMedium)
            if (retry!=null) TextButton(onClick=retry) {
                Text(tr("Обновить данные","Refresh data"),color=palette.onErrorContainer)
            }
        }
    }
}
