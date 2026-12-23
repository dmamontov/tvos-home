[English](../README.md) · **Русский** · [简体中文](../zh/BUILD.md)

# Сборка tvOS Home

[Обзор и установка](README.md) · [Правила проекта](../../AGENTS.md) · [GitHub Actions](../../.github/workflows/ci.yml)

## Структура проекта

| Каталог | Содержимое |
| --- | --- |
| `src/main/kotlin/com/dmamontov/tvoshome/` | Точка входа Android и исходники Kotlin по функциям |
| `src/main/cpp/` | Модули C++, связующий код JNI и сторонние библиотеки |
| `src/main/res/`, `src/main/assets/` | Ресурсы Android, шрифты, изображения и локальные веб-страницы |
| `src/test/kotlin/`, `src/test/cpp/` | Тесты для JVM и C++ |
| `tools/build/`, `tools/test/` | Сценарии сборки и запуска проверок |

## Инструменты

Установите JDK 17, Kotlin CLI 1.9.23, Python 3.10 или новее, curl, zip и командные инструменты Android SDK. Для тестов на компьютере нужен Clang с AddressSanitizer и UndefinedBehaviorSanitizer. В [сценарии CI](../../.github/workflows/ci.yml) есть ссылки на Kotlin и библиотеку JSON с контрольными суммами SHA-256.

Укажите пути к JDK и Android SDK в `JAVA_HOME` и `ANDROID_HOME`. Проверьте, что команды `kotlinc`, `sdkmanager` и `java` доступны в терминале. На macOS или Linux выполните из корня проекта следующие команды.

```sh
sdkmanager "platforms;android-34" "build-tools;34.0.0" "ndk;27.2.12479018"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/build-tools/34.0.0:$PATH"
bash build.sh
zipalign -c 4 build/tvos-home.apk
apksigner verify --verbose --print-certs build/tvos-home.apk
```

В Windows установите те же пакеты SDK и запустите `./build.ps1` в PowerShell. В переменной `PATH` должны быть пути к Python, curl и Kotlin CLI. Для тестов используйте macOS или Linux.

Оба сценария пересоздают каталог `build/`, компилируют Kotlin, упаковывают ресурсы через AAPT2 и сокращают размер библиотеки Kotlin с помощью R8. NDK собирает библиотеку tvOS Home и модуль сопряжения AirPlay для ARMv7, ARM64 и x86-64. Без NDK часть операций выполняет Kotlin. Для полной сборки и тестов нужен NDK.

## Тесты

Вместо заглушек Android SDK тесты используют библиотеку `org.json:json:20140107`. Укажите путь к ней в `JSON_JAR` или скачайте JAR и проверьте его контрольную сумму.

```sh
mkdir -p builds/test
export JSON_JAR="$PWD/builds/test/json.jar"
curl -fsSL --retry 3 -o "$JSON_JAR" https://repo.maven.apache.org/maven2/org/json/json/20140107/json-20140107.jar
echo "8e5aa0a368bee60347b5a4ad861d9f68c7793f60deeea89efd449eb70d5ae622  $JSON_JAR" | shasum -a 256 -c -
JNI_EXPORTS=1 python3 -u tools/test/run.py
```

Без JAR сценарий пропустит часть тестов поиска, лент, истории и форматов хранения. Параметр `JNI_EXPORTS=1` включает сверку методов в подписанном APK с сигнатурами JVM и отдельной сборкой D8. В конце сценарий запускает тесты C++ с проверками памяти и неопределённого поведения. Подключение к телевизору не требуется.

## Исходники приёмника AirPlay

При первой сборке сценарий сохранит зависимости в `builds/dependencies/`. При каждой сборке он проверяет их SHA-256. [Импортёр каталога](../../tools/build/import_tv_catalog.py) берёт из [CleanYourTV](https://github.com/Gathin23/cleanyourtv/tree/1c3254d68d3f0e530de8d31e0076d179cd578ab9) только лицензию и данные устройств. Все 545 профилей доступны на ТВ без интернета.

| Источник | Что входит в сборку |
| --- | --- |
| [Android AirPlay Server v0.0.36](https://github.com/jqssun/android-airplay-server/releases/tag/v0.0.36) | Библиотеки приёмника, Oboe, криптографии и среды выполнения C++ из APK. |
| [Исходники сервера, a46cca0](https://github.com/jqssun/android-airplay-server/tree/a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea) | Связующий код Kotlin, выбор декодера, вывод звука и видео, адаптер JNI, сценарии сборки и версии зависимостей. |
| [UxPlay, df67c21](https://github.com/FDH2/UxPlay/tree/df67c212a433cf6dda3676dd40c097900d24e645) | Исходники приёмника и заголовочные файлы для адаптера. |

Чтобы изучить или пересобрать библиотеки, скачайте указанную версию сервера вместе с подмодулями. Дальше следуйте инструкции по сборке в его репозитории.

```sh
git clone https://github.com/jqssun/android-airplay-server.git builds/server
git -C builds/server checkout --detach a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea
git -C builds/server submodule update --init --recursive
```

[airplay.py](../../tools/build/airplay.py) выбирает исходники, настраивает обработку видео и проверяет обратные вызовы JNI. [airplay_peers.py](../../tools/build/airplay_peers.py) собирает модуль сопряжения. tvOS Home отвечает за экран приёмника, обнаружение в сети, управление сеансом и вывод видео.

## Подпись и выпуск

При первой локальной сборке появится `debug.keystore`. При отправке изменений в `main` и в запросах на слияние GitHub Actions собирает и проверяет отладочный APK. Скачать его можно в разделе Artifacts на странице запуска. Ключ релиза храните отдельно от CI.

Для выпуска используйте чистую копию нужного коммита и файл `build/aligned.apk` из проверенной сборки. Укажите путь к хранилищу в `KEYSTORE` и псевдоним ключа в `KEY_ALIAS`. Введите пароль, когда его запросит `apksigner`.

```sh
apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --out tvos-home.apk build/aligned.apk
zipalign -c 4 tvos-home.apk
apksigner verify --verbose --print-certs tvos-home.apk
aapt2 dump badging tvos-home.apk
shasum -a 256 tvos-home.apk
```

Подписывайте все версии `com.dmamontov.tvoshome` одним ключом. Прикрепите к релизу GitHub только `tvos-home.apk`. В описании укажите SHA-256 и ссылку на эту инструкцию для тега выпуска.
