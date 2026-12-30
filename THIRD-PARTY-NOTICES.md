# Third-party notices

RW App is an independent Android client for compatible Remnawave panels, not an official product.

- FlClash — https://github.com/concord-net/FlClash (GPL-3.0), original navigation dock; FlClashX — https://github.com/flclashx/FlClashX (GPL-3.0), fork and direct source of the port. The dock motion was translated and adapted from `lib/ui/navigation_dock.dart` at commit `64d0ef0b758f6b466478cd9b38611c569b483133` (adapted on 2026-12-23). See `FlDockMotion.kt`, the [upstream license](https://github.com/flclashx/FlClashX/blob/64d0ef0b758f6b466478cd9b38611c569b483133/LICENSE), and bundled [notice](app/src/main/assets/third_party/flclashx-notice.txt).
- Remnawave frontend and backend — https://github.com/remnawave (AGPL-3.0-only). The local reference checkouts inform compatible API behavior; upstream application code and official branding assets are not packaged.
- Montserrat font — SIL Open Font License 1.1; see [bundled license](app/src/main/assets/licenses/Montserrat-OFL.txt).
- AndroidX and Jetpack Compose, Kotlin and kotlinx libraries, OkHttp, SnakeYAML and ZXing — Apache License 2.0; dependencies are declared in `app/build.gradle.kts` and retain their applicable licenses and notices. See the [bundled Apache license](app/src/main/assets/licenses/Apache-2.0.txt) and dependency notices. OkHttp's Public Suffix List data is separately under [MPL-2.0](app/src/main/assets/licenses/MPL-2.0.txt); see its [NOTICE](app/src/main/assets/licenses/OkHttp-Public-Suffix-NOTICE.txt).

- JUnit 4.13.2 — Eclipse Public License 1.0, test-only dependency; not part of the production APK.
- Hamcrest Core, Library and Integration 1.3 (`org.hamcrest:hamcrest-core`, `hamcrest-library`, `hamcrest-integration`) — BSD 3-Clause (New BSD). Used only by tests and excluded from the production APK.

RW App is distributed under GPL-3.0-only; separately licensed dependencies and assets retain their respective licenses.
