# Nemetron AI

Проект состоит из приложения Vela для Xiaomi Watch и Android-компаньона Nemetron Bridge.

## Структура

- `NemetronWatch/` — приложение для часов (Vela Quick App).
- `NemetronBridge/` — Android-приложение на Kotlin/Jetpack Compose.
- GitHub Actions собирает Android APK и watch RPK при push и вручную.

## Сборка в GitHub Actions

Workflow **Build Nemetron AI** скачивает Xiaomi Wearable SDK AAR из официального Interconnect demo archive во время CI, затем:

1. Собирает Android APK: `NemetronBridge/app/build/outputs/apk/debug/app-debug.apk`.
2. Собирает Vela-приложение часов: `NemetronWatch/dist/`.
3. Загружает результаты как workflow artifacts.

AAR не хранится в репозитории: это закрытая библиотека поставщика, поэтому CI получает её из официального архива при сборке.

## Локальная сборка

Требуются JDK 17, Android SDK 35, Gradle 8.11.1, Node.js 20 и npm.

Android:
```bash
curl -L https://cdn.cnbj3-fusion.fds.api.mi-img.com/quickapp-vela/interconnect_dev_test_demo.zip -o /tmp/xiaomi-demo.zip
mkdir -p NemetronBridge/app/libs
unzip -j /tmp/xiaomi-demo.zip '*/xms-wearable-lib_1.4_release.aar' -d NemetronBridge/app/libs
gradle -p NemetronBridge :app:assembleDebug
```

Watch:
```bash
cd NemetronWatch
npm install
npm run build
```

## Подписи и секреты

Не добавляйте в Git приватные ключи, PEM/JKS, API keys или пароли. Для установки RPK на реальные часы подпись Vela-приложения и Android companion должна быть согласована; CI собирает debug APK и не создаёт пользовательскую release-подпись.


## Подписание приложения

Инструкция по созданию Android Keystore, подписанию APK и отдельной подписи Xiaomi Watch RPK находится в [docs/SIGNING.md](docs/SIGNING.md).
