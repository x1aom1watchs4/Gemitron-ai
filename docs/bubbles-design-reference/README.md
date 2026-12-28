# Nemetron AI, версия 0.1 (не проверена сборкой и на часах)

## Сборка
1. Создайте ключ в NemetronBridge/:
   keytool -genkeypair -keystore nemetron.jks -alias nemetron -keyalg RSA -keysize 2048 -validity 10000
2. Скачайте демо Xiaomi: https://cdn.cnbj3-fusion.fds.api.mi-img.com/quickapp-vela/interconnect_dev_test_demo.zip
   Положите xms-wearable-lib_1.4_release.aar в NemetronBridge/app/libs/.
3. Извлеките из того же ключа private.pem и certificate.pem (инструкция:
   https://iot.mi.com/vela/quickapp/en/features/network/interconnect.html)
   и положите в NemetronWatch/sign/debug/. Подписи и имя пакета обязаны совпадать.
4. Android: задайте KS_PASS, затем в NemetronBridge/ выполните
   gradle wrapper --gradle-version 8.11.1 && ./gradlew assembleDebug
5. Часы: в NemetronWatch/ выполните npm install && npm run build

## Установка
1. Свяжите часы с Mi Fitness, установите APK.
2. RPK из NemetronWatch/dist/ ставится через отладочное меню Mi Fitness. Официального магазина нет;
   доступ зависит от прошивки и версии приложения. Инструменты:
   https://github.com/oryonatan/xiaomi-band-development
3. Ключи: Gemini берётся в Google AI Studio, OpenRouter на openrouter.ai/keys. Введите их в Bridge.
4. Откройте приложение на часах, в Bridge нажмите «Подключить часы», затем коснитесь названия модели.

Bridge должен оставаться открытым.
