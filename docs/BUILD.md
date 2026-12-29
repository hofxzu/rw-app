# Build / Сборка

Requirements: JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. Install the Android command-line tools or Android Studio and accept the SDK licenses.

```bash
./gradlew --no-daemon :app:assembleDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

For a release, run `./gradlew --no-daemon :app:assembleRelease`, align the APK and sign it with your own release key using the Android SDK tools. Keep signing keys outside the repository.

Для сборки нужны JDK 17, Android SDK Platform 35 и Build Tools 35.0.0. Используйте Gradle Wrapper и команды выше. Для релизной подписи используйте собственный ключ, хранящийся вне репозитория.
