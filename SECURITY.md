# Безопасность / Security

Русский · [English](#security-and-privacy)

## Безопасность и приватность

RW App работает с панелью Remnawave, которую вы указываете при подключении.

- **Соединение.** Приложение использует HTTPS с системной проверкой сертификатов Android. Автоматические перенаправления на другие адреса отключены.
- **Хранение подключения.** Если вы выбираете сохранение профиля, адрес панели и API-токен шифруются с помощью Android Keystore и хранятся локально. Резервное копирование данных приложения отключено.
- **Разблокировка.** Сохранённое подключение защищено системной аутентификацией Android: биометрией или кодом блокировки устройства. Экраны с конфиденциальными данными защищены от захвата.
- **Фоновые уведомления.** При явном согласии адрес и отдельный токен только для чтения сохраняются в закрытом файле без резервного копирования. Для него используется отдельный ключ AES-GCM в Android Keystore без биометрии. После первой разблокировки устройство может проверять панель при заблокированном экране. История содержит хешированные идентификаторы и зашифрованные отметки порогов. Фоновый токен не открывает интерфейс управления.
- **Права фонового токена.** Выдайте только `nodes:list` и/или `users:list`. Фоновый клиент допускает только `GET /api/nodes` и `GET /api/users`. В Remnawave 3.4.11 [права загружаются на сервере](https://github.com/remnawave/backend/blob/6853666801d6d1925b6aec55824106100485777a/src/common/request-auth/request-auth.service.ts), а [список токенов и каталог прав доступны администратору](https://github.com/remnawave/backend/blob/6853666801d6d1925b6aec55824106100485777a/src/modules/api-tokens/api-tokens.controllers.ts). Успешное чтение само по себе не подтверждает отсутствие прав записи.
- **Управление доступом.** Используйте токен с необходимыми для вашей работы правами. Если токен скомпрометирован, отзовите его в панели. Удаление локального профиля само по себе не отзывает серверный токен.
- **Установка.** Скачивайте APK из [официальных релизов этого проекта](https://github.com/hofxzu/rw-app/releases). Рядом с APK публикуются контрольные суммы SHA-256.

### Сообщение об уязвимости

Если обнаружили проблему безопасности, сообщите о ней конфиденциально через вкладку **Security → Report a vulnerability** на GitHub, если эта функция доступна. Опишите проблему, шаги воспроизведения и затронутую версию. Не публикуйте приватные адреса панели, токены, ключи подключения, данные пользователей или чувствительные логи в открытых Issues.

## Security and privacy

RW App connects to the Remnawave panel you configure.

- **Connection.** HTTPS with Android's standard certificate validation. Automatic redirects to other addresses are disabled.
- **Stored connections.** If you opt in to saving a connection, its panel address and API token are encrypted locally using Android Keystore. App data backups are disabled.
- **Unlock.** Saved connections are protected by Android device authentication, using biometrics or the device credential. Sensitive screens are protected from screen capture.
- **Background notifications.** With explicit consent, the app encrypts the address and a separate read-only token in a private file excluded from backups. This file uses a separate AES-GCM key in Android Keystore without biometric authentication. After the first unlock, checks can run with the screen locked. Check history uses hashed identifiers and encrypted threshold records. The background token cannot unlock the management interface.
- **Background token permissions.** Grant only `nodes:list` and/or `users:list`. The background client allows only `GET /api/nodes` and `GET /api/users`. Remnawave 3.4.11 [loads permissions on the server](https://github.com/remnawave/backend/blob/6853666801d6d1925b6aec55824106100485777a/src/common/request-auth/request-auth.service.ts) and [restricts the token list and scope catalog to administrators](https://github.com/remnawave/backend/blob/6853666801d6d1925b6aec55824106100485777a/src/modules/api-tokens/api-tokens.controllers.ts). Successful reads alone cannot prove the absence of write access.
- **Access control.** Use a token with the permissions needed for your work. Revoke compromised tokens in the panel. Deleting a local profile does not revoke a server-side token.
- **Installation.** Download APKs from this project's [official releases](https://github.com/hofxzu/rw-app/releases). SHA-256 checksums are provided with the APK.

### Reporting a vulnerability

Report security issues privately using **Security → Report a vulnerability** on GitHub if available. Include the affected version, a description and reproduction steps. Do not include live tokens, connection keys, private addresses, user records or sensitive logs in public issues.
