# Безопасность / Security

Русский · [English](#security-and-privacy)

## Безопасность и приватность

RW App работает с панелью Remnawave, которую вы указываете при подключении.

- **Соединение.** Приложение использует HTTPS с системной проверкой сертификатов Android. Автоматические перенаправления на другие адреса отключены.
- **Хранение подключения.** Если вы выбираете сохранение профиля, адрес панели и API-токен шифруются с помощью Android Keystore и хранятся локально. Резервное копирование данных приложения отключено.
- **Разблокировка.** Сохранённое подключение защищено системной аутентификацией Android: биометрией или кодом блокировки устройства. Экраны с конфиденциальными данными защищены от захвата.
- **Управление доступом.** Используйте токен с необходимыми для вашей работы правами. Если токен скомпрометирован, отзовите его в панели. Удаление локального профиля само по себе не отзывает серверный токен.
- **Установка.** Скачивайте APK из [официальных релизов этого проекта](https://github.com/hofxzu/rw-app/releases). Рядом с APK публикуются контрольные суммы SHA-256.

### Сообщение об уязвимости

Если обнаружили проблему безопасности, сообщите о ней конфиденциально через вкладку **Security → Report a vulnerability** на GitHub, если эта функция доступна. Опишите проблему, шаги воспроизведения и затронутую версию. Не публикуйте приватные адреса панели, токены, ключи подключения, данные пользователей или чувствительные логи в открытых Issues.

## Security and privacy

RW App connects to the Remnawave panel you configure.

- **Connection.** HTTPS with Android's standard certificate validation. Automatic redirects to other addresses are disabled.
- **Stored connections.** If you opt in to saving a connection, its panel address and API token are encrypted locally using Android Keystore. App data backups are disabled.
- **Unlock.** Saved connections are protected by Android device authentication, using biometrics or the device credential. Sensitive screens are protected from screen capture.
- **Access control.** Use a token with the permissions needed for your work. Revoke compromised tokens in the panel. Deleting a local profile does not revoke a server-side token.
- **Installation.** Download APKs from this project's [official releases](https://github.com/hofxzu/rw-app/releases). SHA-256 checksums are provided with the APK.

### Reporting a vulnerability

Report security issues privately using **Security → Report a vulnerability** on GitHub if available. Include the affected version, a description and reproduction steps. Do not include live tokens, connection keys, private addresses, user records or sensitive logs in public issues.
