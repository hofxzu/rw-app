<div align="center">
  <img src="assets/brand/logo.svg" width="104" alt="RW App">
  <h1>RW App</h1>
  <p>Remnawave in your pocket</p>
  <p><a href="README.md">Русский</a> · English</p>
  <a href="https://github.com/hofxzu/rw-app/releases/latest"><img alt="Download APK" src="https://img.shields.io/badge/Download_APK-8B5CF6?style=for-the-badge&logo=github&logoColor=white"></a>
  <a href="LICENSE"><img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-555555?style=for-the-badge&logo=opensourceinitiative&logoColor=white"></a>
  <p>
    <a href="https://developer.android.com/"><img alt="Android 8.0+" width="117" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white"></a>
    <a href="https://kotlinlang.org/"><img alt="Kotlin" width="64" src="https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white"></a>
    <a href="https://developer.android.com/compose"><img alt="Jetpack Compose" width="137" src="https://img.shields.io/badge/Jetpack_Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white"></a>
  </p>
</div>

**RW App** is an unofficial Android administration client for [Remnawave](https://github.com/remnawave). Manage users, nodes and subscriptions, track infrastructure status and change panel configuration directly from your phone. Open source, with no need to open a web dashboard.

## 📱 Screenshots

<div align="center">
  <img src="screenshots/dashboard.png" width="23%" alt="Dashboard">
  <img src="screenshots/users.png" width="23%" alt="Users">
  <img src="screenshots/nodes.png" width="23%" alt="Nodes">
  <img src="screenshots/more.png" width="23%" alt="More">
</div>
<p align="center"><sub>Dashboard · Users · Nodes · More</sub></p>

### Themes and personalization

<div align="center">
  <img src="screenshots/graphite.png" width="23%" alt="Graphite theme">
  <img src="screenshots/light.png" width="23%" alt="Light theme">
  <img src="screenshots/accent.png" width="23%" alt="Blue accent">
  <img src="screenshots/color-picker.png" width="23%" alt="Color wheel">
</div>
<p align="center"><sub>Graphite · Light · Custom accent · Color picker</sub></p>

*All images show the demo mode with fictional data.*

## ✨ Features

### 📊 Dashboard and statistics

- **Overview:** online users, subscription status and traffic trends.
- **Traffic history:** users, nodes, node groups and squads.
- **Monitoring:** panel resource usage, node metrics and HTTP request statistics.

### 👥 Users

- **Management:** search, filter, sort, create, edit and delete.
- **Subscriptions:** expiration, extension, reissue, key rotation, traffic quotas and reset policy. Bulk edit, extend, reset traffic and delete.
- **Access:** status, squads, tags and HWID limits; view and remove HWID devices.
- **Connection:** copy subscription URLs and keys, display subscription QR codes.
- **Activity:** IP connections, subscription requests, accessible nodes.

### 🖥️ Nodes and hosts

- **Node monitoring:** status, online counts, Xray versions and uptime.
- **Node management:** create, edit, enable, disable, restart, reset traffic and perform bulk actions.
- **Configuration:** profiles, inbounds, quotas, traffic multipliers and tags.
- **Hosts:** create and edit hosts, connection settings, visibility and squad access.
- **Diagnostics:** IP connections, node metadata and geolocation.

### ⚙️ Configuration and subscriptions

- **Squads:** internal and external squads, members, inbounds and accessible nodes.
- **Xray:** edit profiles, view computed configurations and manage snippets.
- **Subscriptions:** templates, page settings, import and export.
- **Global settings:** messages, response headers, HWID, response rules and SRR rule testing.
- **Editors:** JSON and YAML with a preview of changes before confirmation.

### 🛠️ Administration tools

- **Diagnostics:** HWID and SRH inspectors, sessions explorer and Torrent Blocker reports.
- **Configuration:** view panel settings, generate node keys and X25519 key pairs.
- **Infrastructure billing:** providers, expenses, due dates and payment history.

### 🎨 Interface and personalization

- **Liquid Glass:** floating navigation and adjustable rendering quality.
- **Themes:** light, graphite and OLED; follow system appearance.
- **Color:** color wheel, hue, saturation and brightness, HEX input and reset to the default accent.
- **Adaptability:** phone and tablet layouts, Russian and English, offline demo mode.

### 🔔 Notifications

Choose events, interval and thresholds under **More → Connection → Notifications**. Checks are off by default. Upgrading from 1.2.0 keeps your previous categories. Each new category requires opt-in. The first successful check of each source is silent, including after a filter or threshold change.

Create a **separate read-only API token** with only the permissions you need from the table. Exclude full access and write permissions.

| Events | Permissions |
|---|---|
| Node availability, node traffic limits, online user count, a drop in Xray uptime | `nodes:list` |
| Subscription expiry, user traffic usage, first connection | `users:list` |
| Upcoming VPS payments and overdue bills starting the following UTC day | `infra-billing:list-billing-nodes` |
| New HWID device | `hwid-user-devices:list` |
| Personal HWID device limit | `users:list`, `hwid-user-devices:list`, `subscription-settings:get`. Also `external-squads:list` for external squad members |
| Panel availability and access diagnostics | Reuse the selected checks. Only when monitored on their own do these events require `system:metadata` |

Allow notifications in Android, enter the separate token and tap **Verify and enable**. The app never changes permissions or falls back to your main token. Verify permissions in the panel because Remnawave 3.4.11 does not expose all grants. Other checks continue if only some reads return 403. After correcting permissions, tap **Check now**. If the token is rejected, configure it again.

- Choose nodes and users from the last list you opened or enter a node UUID or user ID. Filters apply locally to the entire event group. Each check covers up to 800 users and resumes on the next run. HWID requires a complete panel snapshot of up to 4,000 devices. Incomplete lists are skipped.
- A panel connectivity alert requires two consecutive failed checks on a validated network. A successful response signals recovery. The online user count must reach the threshold twice in a row. Recovery requires two readings at or below 90% of the threshold.
- The default interval is 30 minutes. Unlock the device once after a reboot. Checks can then run with the screen locked without biometrics. Doze, Android background limits and pauses after errors can delay delivery. Reopen the app after a force stop.

The address and background token are encrypted on this device even if you leave the main profile unsaved. **Notification history** keeps up to 100 delivered summaries for 30 days without names, addresses or identifiers. You can clear it separately. Tap a notification to open a record in an active session or the relevant section after signing in with the same main token.

Turning off notifications, signing out, switching connections or entering demo mode deletes the background token and history. With no saved main profile you can also turn off checks on the sign-in screen. Revoke the token in the panel.

## ⬇️ Download

1. Download RW App from the [latest release](https://github.com/hofxzu/rw-app/releases/latest).
2. Install the APK on Android 8.0 or later.
3. Open the app and enter your panel HTTPS address and API token.

Try the demo to explore the interface without connecting to a server.

## 🔐 Security

- HTTPS with Android certificate validation and no automatic redirects to other addresses.
- Saved panel addresses and API tokens are encrypted locally with Android Keystore.
- Unlock saved connections with device authentication; sensitive screens are protected from capture.
- App data backups are disabled and generated keys are not stored automatically.

See the [security policy and vulnerability reporting guidance](SECURITY.md#security-and-privacy).

## 💬 Feedback

Found a bug or have an idea? Open an [issue](https://github.com/hofxzu/rw-app/issues). Pull requests are welcome.

## 🤝 Credits

Thanks to [Remnawave](https://github.com/remnawave) for the panel, and to [FlClash](https://github.com/concord-net/FlClash) / [FlClashX](https://github.com/flclashx/FlClashX) for the bottom navigation animation code adapted for RW App.

## 📄 License

[GNU General Public License v3.0](LICENSE). Third-party licenses: [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
