[English](../../README.md) · **Русский** · [简体中文](../zh/README.md)

# tvOS Home

**Настраиваемый лаунчер для Android TV.** Закрепите в доке YouTube, HDMI-вход игровой приставки и AirPlay, чтобы переключаться между ними с пульта.

На телевизорах с небольшим объёмом ОЗУ [монитор ресурсов](#сколько-памяти-занимает-tvos-home) покажет расход памяти, а [мастер оптимизации](#оптимизация-телевизора) поможет выбрать, какие фоновые службы отключить.

[Скачать APK](https://github.com/dmamontov/tvos-home/releases/latest/download/tvos-home.apk) · [Релизы](https://github.com/dmamontov/tvos-home/releases) · [Сборка из исходников](BUILD.md) · [CI](https://github.com/dmamontov/tvos-home/actions/workflows/ci.yml)

<table>
<tr>
<td align="center"><a href="../screenshots/home.png"><img src="../screenshots/home.png" width="270" alt="Главный экран"></a><br><sub>Главный экран</sub></td>
<td align="center"><a href="../screenshots/control-center.png"><img src="../screenshots/control-center.png" width="270" alt="Панель управления"></a><br><sub>Панель управления</sub></td>
<td align="center"><a href="../screenshots/search.png"><img src="../screenshots/search.png" width="270" alt="Поиск фильмов"></a><br><sub>Поиск фильмов</sub></td>
</tr>
</table>

## Установка

1. Установите `tvos-home.apk` на телевизор или приставку с Android 7.0 или новее. В одном APK есть версии для ARMv7, ARM64 и x86-64.
2. Откройте **tvOS Home** в списке приложений. Выберите язык и создайте профиль. Нажмите «Домой» и выберите tvOS Home, если телевизор предложит выбор.
3. Удерживайте **ОК** на плитке, чтобы переместить её или добавить в папку. В разделе **Настройки → Вид и сцены → Размер дока** можно выбрать от 4 до 12 плиток или задать масштаб вручную.

Оставьте штатный главный экран включённым. На некоторых телевизорах производитель закрепил за ним кнопку «Домой». Android установит tvOS Home 1.0.0 (`com.dmamontov.tvoshome`) рядом с прежней сборкой. Перед переходом сохраните настройки в разделе **О приложении**. Восстановите их в tvOS Home, выдайте нужные разрешения и проверьте кнопку «Домой». Затем можно удалить старое приложение.

Устанавливайте новые версии вручную из [релизов на GitHub](https://github.com/dmamontov/tvos-home/releases). Приложение не проверяет наличие новых версий и не скачивает APK в фоне.

## Оптимизация телевизора

Откройте **Настройки → Оптимизация телевизора**. В каталоге **545 профилей от 148 производителей**. Их можно просматривать без интернета. Перед отключением приложений по профилю tvOS Home сверяет модель, прошивку и установленные пакеты. В этой версии изменения по профилю доступны на Xiaomi MiTV-MSSP1 с Android 9 и прошивкой PI.5925 при совпадении всех проверок. Остальные профили доступны для просмотра.

- Выберите, какие службы рекомендаций, телеметрии и предустановленные приложения отключить. У приложений Google свой список. Если отключить Google Поиск, голосовой ввод с пульта может перестать работать.
- В разделе **Другие функции** можно ускорить системные анимации или включить AdGuard DNS для всего телевизора. Для части изменений нужен локальный ADB. Главный экран работает и без него.
- Проверьте список перед нажатием **Применить выбранное**. tvOS Home сохранит исходные значения и проверит каждое изменение. В разделе **История и отмена** можно вернуть один параметр или отменить всю операцию.

<table>
<tr>
<td align="center"><a href="../screenshots/optimization.png"><img src="../screenshots/optimization.png" width="270" alt="Проверка изменений"></a><br><sub>Проверка изменений</sub></td>
<td align="center"><a href="../screenshots/google-apps.png"><img src="../screenshots/google-apps.png" width="270" alt="Приложения Google"></a><br><sub>Приложения Google</sub></td>
<td align="center"><a href="../screenshots/permissions.png"><img src="../screenshots/permissions.png" width="270" alt="Разрешения и ADB"></a><br><sub>Разрешения и ADB</sub></td>
</tr>
</table>

## Сколько памяти занимает tvOS Home

На Mi TV с Android 9 два замера на главном экране тестовой сборки показали **63,6 и 51,1 МиБ PSS**. Этот показатель учитывает долю tvOS Home в памяти, которую используют несколько процессов. Расход зависит от модели ТВ, открытых приложений и кэша. На своём телевизоре откройте **Панель управления → Монитор ресурсов**.

Расчёт расположения плиток и обработку изображений выполняет код на C++. Кэш «Недавних» хранит до 12 записей. AirPlay работает в отдельном процессе. Чтобы освободить его память, закройте экран приёмника. Если просто отключить трансляцию на Mac, телевизор продолжит ждать подключения.

## Главный экран

Можно создать до трёх профилей. У каждого свой фон и порядок приложений. Нажмите на погоду рядом с часами, чтобы открыть прогноз. Индикаторы приложений и HDMI можно отключить по отдельности.

<table>
<tr>
<td align="center"><a href="../screenshots/wallpaper.png"><img src="../screenshots/wallpaper.png" width="270" alt="Обои и погода"></a><br><sub>Обои и погода</sub></td>
<td align="center"><a href="../screenshots/apps.png"><img src="../screenshots/apps.png" width="270" alt="Сетка приложений"></a><br><sub>Сетка приложений</sub></td>
<td align="center"><a href="../screenshots/dock.png"><img src="../screenshots/dock.png" width="270" alt="Док и индикаторы"></a><br><sub>Док и индикаторы</sub></td>
</tr>
</table>

## Поиск фильмов и сериалов

Введите название или нажмите на микрофон. Выберите приложение, чтобы открыть в нём поиск с готовым запросом. Если сервис отдаёт результаты tvOS Home, они появятся сразу. Для постеров и описаний включите JustWatch. Нажмите **ОК** на постере и выберите, где смотреть.

<table>
<tr>
<td align="center"><a href="../screenshots/catalogs.png"><img src="../screenshots/catalogs.png" width="270" alt="Результаты из приложений"></a><br><sub>Результаты из приложений</sub></td>
<td align="center"><a href="../screenshots/movie.png"><img src="../screenshots/movie.png" width="270" alt="Выбор приложения"></a><br><sub>Выбор приложения</sub></td>
<td align="center"><a href="../screenshots/providers.png"><img src="../screenshots/providers.png" width="270" alt="Источники поиска"></a><br><sub>Источники поиска</sub></td>
</tr>
</table>

## Входы, AirPlay и звук

В разделе **Настройки → Входы** задайте имя и значок для каждого порта. Если скрыть плитку, настройки сохранятся. Для трансляции откройте **Входы → AirPlay**. На Mac или iPhone выберите телевизор в меню «Повтор экрана» и введите код с ТВ. На Mac можно расширить рабочий стол на телевизор.

<table>
<tr>
<td align="center"><a href="../screenshots/inputs.png"><img src="../screenshots/inputs.png" width="270" alt="Переключение входов"></a><br><sub>Переключение входов</sub></td>
<td align="center"><a href="../screenshots/presets.png"><img src="../screenshots/presets.png" width="270" alt="Значки для HDMI"></a><br><sub>Значки для HDMI</sub></td>
<td align="center"><a href="../screenshots/ports.png"><img src="../screenshots/ports.png" width="270" alt="Плитки входов"></a><br><sub>Плитки входов</sub></td>
</tr>
</table>

Для работы с мышью выберите «Минимальная задержка», для фильмов попробуйте «Плавное видео». В режиме «Авто» размер буфера зависит от качества связи. В шторке можно подключить Bluetooth-колонку, посмотреть расход памяти и скорость передачи данных.

<table>
<tr>
<td align="center"><a href="../screenshots/airplay.png"><img src="../screenshots/airplay.png" width="270" alt="Режимы AirPlay"></a><br><sub>Режимы AirPlay</sub></td>
<td align="center"><a href="../screenshots/bluetooth.png"><img src="../screenshots/bluetooth.png" width="270" alt="Поиск аудиоустройств"></a><br><sub>Поиск аудиоустройств</sub></td>
<td align="center"><a href="../screenshots/hdmi-tile.png"><img src="../screenshots/hdmi-tile.png" width="270" alt="Плитка HDMI"></a><br><sub>Плитка HDMI</sub></td>
</tr>
</table>

## Файлы и хранилище

Подключите флешку или откройте **Файлы → Получить файлы**. На телефоне или компьютере в той же сети откройте адрес с экрана ТВ, введите код и выберите файл. Подтвердите приём на телевизоре. Файл появится в «Загрузках». Как только вы закроете экран приёма, tvOS Home остановит сервер загрузки.

<table>
<tr>
<td align="center"><a href="../screenshots/files.png"><img src="../screenshots/files.png" width="270" alt="Файлы"></a><br><sub>Файлы</sub></td>
<td align="center"><a href="../screenshots/storage.png"><img src="../screenshots/storage.png" width="270" alt="Анализ хранилища"></a><br><sub>Анализ хранилища</sub></td>
<td align="center"><a href="../screenshots/cleanup.png"><img src="../screenshots/cleanup.png" width="270" alt="Поиск мусора"></a><br><sub>Поиск мусора</sub></td>
</tr>
</table>

В разделе **Файлы → Приложения** удерживайте **ОК** на приложении, чтобы увидеть доступные действия. Перед очисткой проверьте список находок. Для некоторых действий телевизор откроет системные настройки.

<table>
<tr>
<td align="center"><a href="../screenshots/packages.png"><img src="../screenshots/packages.png" width="270" alt="Установленные приложения"></a><br><sub>Установленные приложения</sub></td>
<td align="center"><a href="../screenshots/cache.png"><img src="../screenshots/cache.png" width="270" alt="Очистка кэша"></a><br><sub>Очистка кэша</sub></td>
<td align="center"><a href="../screenshots/wake.png"><img src="../screenshots/wake.png" width="270" alt="Плавное пробуждение"></a><br><sub>Плавное пробуждение</sub></td>
</tr>
</table>

## Пульт и разрешения

В разделе **Настройки → Кнопки пульта** выберите действие для одиночного, двойного или тройного нажатия. Например, на двойное нажатие «Назад» можно назначить переход к предыдущему приложению. На некоторых пультах кнопка ассистента закреплена за системным поиском.

<table>
<tr>
<td align="center"><a href="../screenshots/settings.png"><img src="../screenshots/settings.png" width="270" alt="Настройки"></a><br><sub>Настройки</sub></td>
<td align="center"><a href="../screenshots/menu-button.png"><img src="../screenshots/menu-button.png" width="270" alt="Кнопка меню"></a><br><sub>Кнопка меню</sub></td>
<td align="center"><a href="../screenshots/shortcuts.png"><img src="../screenshots/shortcuts.png" width="270" alt="Двойное нажатие «Назад»"></a><br><sub>Двойное нажатие «Назад»</sub></td>
</tr>
</table>

Для показа фотографий, видео и веб-страниц по очереди включите режим презентации и подключите браузер по коду с экрана.

Выдавайте разрешения по мере необходимости. Для переназначения кнопок поверх других приложений нужна служба специальных возможностей. Для снимков в «Недавних» Android запросит доступ к экрану. Служба распознавания речи может обрабатывать голос в сети. Выбранные поисковые сервисы и JustWatch могут получать запрос. Передача файлов идёт по локальному HTTP без шифрования. Используйте доверенную сеть.

Снимки сделаны на Mi TV в разных сборках с русским интерфейсом. Нажмите на изображение, чтобы открыть его в полном размере.

## Разработка

Начните с [правил проекта](../../AGENTS.md) и [инструкции по сборке](BUILD.md). В сообщении об ошибке укажите модель ТВ, версии Android и tvOS Home и последовательность нажатий. Скройте коды, имена и личные файлы на снимках.

## Связанные проекты

За основу взят [tvOS Launcher](https://github.com/techgenius1/tvOS-Launcher) от techgenius.

| Раздел | Проекты |
| --- | --- |
| Главный экран | [Hume Launcher](https://github.com/petrobot-admin/hume-launcher) · [Couch TV](https://github.com/Seagey/couch-tv) |
| Трансляция экрана | [Android AirPlay Server](https://github.com/jqssun/android-airplay-server) · [UxPlay](https://github.com/FDH2/UxPlay) |
| Профили телевизоров | [CleanYourTV](https://github.com/Gathin23/cleanyourtv) |
| Код и данные | [Kotlin](https://github.com/JetBrains/kotlin) · [LZ4](https://github.com/lz4/lz4) · [QR Code generator](https://www.nayuki.io/page/qr-code-generator-library) |
| Шрифты и значки | [Inter](https://github.com/rsms/inter) · [Antonio](https://fonts.google.com/specimen/Antonio) · [Varela Round](https://fonts.google.com/specimen/Varela+Round) · [Font Awesome](https://github.com/FortAwesome/Font-Awesome) |

Проект не связан с Apple.
