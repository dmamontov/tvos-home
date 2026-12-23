package com.dmamontov.tvoshome

import android.Manifest.permission
import android.app.Activity
import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout

/** A guide never switches ADB modes, grants a batch of permissions or changes Home. */
internal class PermissionGuide(
    private val a: SetupActivity,
    private val start: String,
    private val exit: () -> Unit,
    private val connect: (() -> Unit)? = null,
    private val skip: (() -> Unit)? = null,
    private val retry: Boolean = false
) {
    companion object {
        const val EXTRA = "permission_guide"
        const val ALL = "all"
        const val ADB = "adb"
        const val REMOTE = "remote"
        const val WATCH = "watch"
        const val WIFI = "wifi"
        fun title(a: Activity) = if (I18n.getLang(a) == I18n.LANG_RU) "Разрешения и ADB"
            else I18n.s(a, "Permissions & ADB", "İzinler ve ADB")
        fun prompt(a: Activity) = if (I18n.getLang(a) == I18n.LANG_RU)
            "Выдаём доступы через ADB. Подтвердите только запрос, появившийся сразу после вашего действия. Достаточно разового разрешения."
        else "Granting access over ADB. Only accept the prompt you just requested. A one-time approval is enough."

        fun confirmGrant(a: Activity, proceed: () -> Unit) {
            val ru = I18n.getLang(a) == I18n.LANG_RU
            val secure = LocalAdb.getAdbMode(a) == LocalAdb.ADB_MODE_SECURE_CLOSE
            val rights = if (ru)
                "tvOS Home запросит доступ к спецвозможностям, уведомлениям, статистике, файлам, местоположению, телепрограмме, кнопкам громкости, диагностике и системным настройкам."
            else "Requests accessibility, notifications, usage, files, location, TV listings, volume keys, diagnostics and system settings."
            val port = if (secure) {
                if (ru) "Затем tvOS Home попросит Android отключить отладку." else "Android will be asked to turn debugging off."
            } else {
                if (ru) "Отладка останется доступной в локальной сети." else "Debugging will stay available on your network."
            }
            TvDialog(a).setTitle(if (ru) "Выдать доступы через ADB?" else "Grant permissions over ADB?")
                .setMessage("$rights\n\n$port")
                .setPositiveButton(if (ru) "Продолжить" else "Continue") { _, _ -> proceed() }
                .setNegativeButton(if (ru) "Отмена" else "Cancel", null).show()
                .getButton(android.content.DialogInterface.BUTTON_NEGATIVE)?.requestFocus()
        }

        fun open(a: Activity, topic: String = ALL) {
            a.startActivity(Intent(a, SetupActivity::class.java).putExtra(EXTRA, topic))
        }
    }

    private val ru = I18n.getLang(a) == I18n.LANG_RU
    private fun t(en: String, russian: String) = if (ru) russian else en
    private val sdk = Build.VERSION.SDK_INT
    private val uri = Uri.parse("package:" + a.packageName)
    private val appSettings get() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
    private var current = start
    private var inInstructions = false
    private var returning = false
    private var checking = false
    private var feedback: String? = null
    private var selected = 0
    private lateinit var list: LinearLayout
    private val developer get() = runCatching {
        Settings.Global.getInt(a.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    }.getOrDefault(false)

    private fun page(title: String, hint: String) {
        a.page.removeAllViews()
        a.title(title)
        val description = a.subtitle(hint)
        description.layoutParams.width = a.u(610f)
        (description.layoutParams as LinearLayout.LayoutParams).bottomMargin = a.u(15f)
        list = a.scrollableList()
    }
    private fun row(label: String, hint: String? = null, on: Boolean = false, action: () -> Unit) =
        a.option(list, label, hint, on, Runnable { action() })

    private fun active(on: Boolean) = if (on) t("Enabled", "Включено") else t("Off", "Выключено")
    private fun allowed(p: String) = a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun usage() = a.getSystemService(AppOpsManager::class.java)?.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), a.packageName) == AppOpsManager.MODE_ALLOWED

    fun back() {
        if (inInstructions) { inInstructions = false; render(); return }
        if (checking) { exit(); return }
        if (current == ALL || start != ALL) exit() else {
            current = ALL
            feedback = null
            render()
        }
    }

    fun resume() {
        if (!returning) return
        returning = false
        feedback = null
        render()
    }

    private fun launch(vararg intents: Intent) {
        returning = true
        if (intents.any { Perms.tryStart(a, it) }) return
        returning = false
        feedback = t("This shortcut is unavailable. Follow the steps in TV settings.",
            "Прямой переход недоступен. Откройте настройки ТВ и пройдите по подсказке.")
        render()
    }

    private fun system() = launch(Intent(Settings.ACTION_SETTINGS))
    private fun shortcut(i: Intent) = runCatching {
        val info = i.resolveActivityInfo(a.packageManager, 0)
        info != null && info.exported && !info.name.contains("stub", true)
    }.getOrDefault(false)

    private class Topic(val key: String, val title: String, val why: String, val path: String,
        val on: Boolean, val links: List<Intent> = emptyList(), val requests: List<String> = emptyList())

    private fun topics() = buildList<Topic> {
        add(Topic(REMOTE, t("Remote buttons", "Кнопки пульта"),
            t("Remap keys in other apps. This service can read screen content and perform actions.",
                "Для переназначения кнопок в других приложениях. Служба может читать экран и выполнять действия."),
            t("Accessibility → Services → tvOS Home → Enable.", "Спецвозможности → Службы → tvOS Home → Включить."),
            ButtonMapper.isServiceEnabled(a), listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))))
        add(Topic(WATCH, t("Playback and pause", "Воспроизведение и пауза"),
            t("Show player status and continue watching. Android also permits reading notifications.",
                "Для значков плеера и продолжения просмотра. Android также разрешит читать уведомления."),
            t("Apps → Special access → Notification access → tvOS Home.",
                "Приложения → Специальный доступ → Доступ к уведомлениям → tvOS Home."),
            Perms.hasListener(a), buildList {
                if (sdk >= 30) add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, Perms.listener(a).flattenToString()))
                add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }))
        add(Topic("usage", t("App activity dots", "Точки активности"),
            t("Show which apps are running. Android shares app usage information.",
                "Для точек у работающих приложений. Android откроет статистику использования приложений."),
            t("Apps → Special access → Usage access → tvOS Home → Allow.",
                "Приложения → Специальный доступ → Доступ к статистике → tvOS Home → Разрешить."),
            usage(), listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, uri), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))))
        add(Topic("home", t("Home screen", "Главный экран"),
            t("Open tvOS Home with Home. Keep the original home app installed.",
                "Чтобы кнопка «Домой» открывала tvOS Home. Сохраните штатный главный экран."),
            t("Apps → Default apps → Home → tvOS Home. Some TVs lock this choice.",
                "Приложения → По умолчанию → Главный экран → tvOS Home. На некоторых ТВ выбор заблокирован."),
            OptimizerAccess.home(a) == a.packageName, listOf(Intent(Settings.ACTION_HOME_SETTINGS),
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))))
        fun runtime(key: String, title: String, why: String, label: String, vararg names: String) {
            add(Topic(key, title, why, t("tvOS Home → Permissions → $label → Allow.",
                "tvOS Home → Разрешения → $label → Разрешить."), names.all(::allowed),
                listOf(appSettings), names.toList()))
        }
        runtime(WIFI, t("Wi-Fi network name", "Название сети Wi-Fi"),
            t("Show the network name in Control Center. Android requires precise location.",
                "Для названия сети в панели управления Android запрашивает точное местоположение."),
            t("Location", "Местоположение"), permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION)
        runtime("mic", t("Voice search", "Голосовой поиск"),
            t("Allow the microphone for voice search. Typing works without it.",
                "Микрофон нужен для поиска голосом. Можно вводить текст с пульта."),
            t("Microphone", "Микрофон"), permission.RECORD_AUDIO)
        if (sdk >= 31) runtime("bluetooth", t("Bluetooth audio", "Звук по Bluetooth"),
            t("Find and connect nearby headphones and speakers.", "Для поиска и подключения наушников и колонок рядом."),
            t("Nearby devices", "Устройства поблизости"), permission.BLUETOOTH_SCAN, permission.BLUETOOTH_CONNECT)
        if (sdk >= 30) add(Topic("files", t("File manager", "Файловый менеджер"),
            t("Allows browsing and changing shared files. Skip if you only use the Home screen.",
                "Разрешает просматривать и менять общие файлы. Для главного экрана можно пропустить."),
            t("Apps → Special access → All files access → tvOS Home.",
                "Приложения → Специальный доступ → Доступ ко всем файлам → tvOS Home."),
            Environment.isExternalStorageManager(), listOf(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))))
        else runtime("files", t("Files and wallpapers", "Файлы и обои"),
            t("For opening and saving local files.", "Для открытия и сохранения файлов на телевизоре."),
            t("Storage", "Память"), permission.READ_EXTERNAL_STORAGE, permission.WRITE_EXTERNAL_STORAGE)
        if (sdk >= 33) runtime("images", t("Photos for wallpapers", "Фото для обоев"),
            t("Use your own images as wallpapers.", "Чтобы выбрать своё фото для фона."),
            t("Photos and videos", "Фото и видео"), permission.READ_MEDIA_IMAGES)
        if (runCatching { a.packageManager.getPermissionInfo("android.permission.READ_TV_LISTINGS", 0).protectionLevel and
                android.content.pm.PermissionInfo.PROTECTION_MASK_BASE == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false)) {
            runtime("listings", t("TV listings", "Телепрограмма"),
                t("Read programme information on this TV.", "Для чтения программы передач на телевизоре."),
                t("TV listings", "Телепрограмма"), "android.permission.READ_TV_LISTINGS")
        }
        if (sdk >= 26) add(Topic("install", t("Install APK files", "Установка APK"),
            t("Allow Android to open the installer when you select an APK in Files.",
                "Разрешите Android открыть установщик, когда выбираете APK в разделе «Файлы»."),
            t("Apps → Special access → Install unknown apps → tvOS Home.",
                "Приложения → Специальный доступ → Установка неизвестных приложений → tvOS Home."),
            a.packageManager.canRequestPackageInstalls(), listOf(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri),
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))))
    }

    fun render() {
        if (inInstructions) { instructions(); return }
        if (current == ADB) { adb(); return }
        if (current == "advanced") { advanced(); return }
        if (current == "previews") { previews(); return }
        val topics = topics()
        val item = topics.firstOrNull { it.key == current }
        if (item != null) { detail(item); return }
        current = ALL
        page(title(a), t("Choose a feature. All permissions are optional. Press Back to return.",
            "Выберите нужную функцию. Для обычного рабочего стола ничего включать не нужно."))
        fun select(key: String, label: String, hint: String, on: Boolean) {
            val pos = list.childCount
            row(label, hint, on) {
                selected = pos
                feedback = null
                current = key
                render()
            }
        }
        select(ADB, t("Android debugging (ADB)", "Отладка Android (ADB)"),
            t("Set up and test access for cleanup, restart and power off", "Как настроить доступ для очистки, перезагрузки и выключения ТВ"), false)
        for (topic in topics) select(topic.key, topic.title, active(topic.on) + "  ·  " + when (topic.key) {
            REMOTE -> t("Accessibility", "Специальные возможности")
            WATCH -> t("Notification access", "Доступ к уведомлениям")
            "usage" -> t("Usage access", "Статистика использования")
            WIFI -> t("Location", "Местоположение")
            "mic" -> t("Microphone", "Микрофон")
            "bluetooth" -> t("Nearby devices", "Устройства поблизости")
            "install" -> t("Install unknown apps", "Установка APK")
            "home" -> t("Default app", "Приложение по умолчанию")
            "listings" -> t("TV channels", "Телеканалы")
            else -> t("Files and media", "Файлы и медиа")
        }, topic.on)
        row(t("Recent app previews", "Миниатюры недавних приложений"),
            t("Screen capture permission for this session", "Запись экрана на время сеанса"), RecentCapture.enabled()) {
            selected = topics.size + 1
            previews()
        }
        row(t("Advanced permissions", "Расширенные права"),
            t("System settings, diagnostics and volume buttons", "Системные настройки, диагностика и громкость")) {
            selected = topics.size + 2
            advanced()
        }
        row(t("All app permissions", "Все разрешения приложения"), t("Open the tvOS Home app page", "Открыть страницу tvOS Home в Android")) {
            launch(appSettings, Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        }
        row(t("Done", "Готово")) { exit() }
        list.getChildAt(selected)?.requestFocus()
    }

    private fun advanced() {
        current = "advanced"
        page(t("Advanced permissions", "Расширенные права"), t(
            "Android has no separate switches for these permissions. They are optional and part of ADB setup.",
            "Для этих прав нет отдельных переключателей Android. Они не обязательны и входят в общую настройку через ADB."))
        fun status(label: String, on: Boolean) {
            row(label, active(on) + "  ·  " + t("Show setup instructions", "Как настроить"), on) { instructions() }
        }
        status(t("Change system settings", "Изменение системных настроек"), LocalAdb.hasWriteSecureSettings(a))
        status(t("Diagnostics (DUMP)", "Диагностика (DUMP)"), LocalAdb.hasDumpPermission(a))
        status(t("Volume button hold", "Удержание кнопок громкости"), LocalAdb.hasVolumeLongPressPermission(a))
        row(t("Back", "Назад")) { back() }
    }

    private fun instructions() {
        inInstructions = true
        page(t("Setup with ADB", "Настройка через ADB"), t(
            "In tvOS Home settings, open Advanced → Pair / Repair ADB. Read the list before confirming. This requests several permissions at once.",
            "В настройках tvOS Home откройте «Дополнительно» → «Подключить / Исправить ADB». Проверьте список перед подтверждением. Запрашивается сразу несколько прав."))
        row(t("Open Developer options", "Открыть «Для разработчиков»"),
            t("USB debugging or Network debugging", "Отладка по USB или по сети")) {
            launch(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        }
        row(t("Back", "Назад")) { back() }
    }

    private fun previews() {
        current = "previews"
        val on = RecentCapture.enabled()
        page(t("Recent app previews", "Миниатюры приложений"),
            t("Screen capture can include personal data. Android asks again for each session.",
              "На снимки могут попасть личные данные. Android запрашивает согласие для каждого сеанса."))
        if (on) row(t("Capture is active", "Запись включена"),
            t("End it from the Android recording notification.", "Остановить запись можно в системном уведомлении Android."), true) { back() }
        else if (PowerService.instance == null) row(t("First enable remote buttons", "Сначала настройте кнопки пульта"),
            t("Enable tvOS Home in Accessibility, then come back.", "Включите службу tvOS Home в спецвозможностях и вернитесь сюда.")) {
            current = REMOTE
            render()
        } else row(t("Request screen capture", "Запросить запись экрана"),
            t("Confirm only if you need previews.", "Подтвердите, только если нужны миниатюры.")) {
            returning = true
            PreviewPermissionActivity.request(a, true)
        }
        row(t("Back", "Назад")) { back() }
    }

    private fun detail(item: Topic) {
        val links = item.links.filter(::shortcut)
        val runtime = item.requests.isNotEmpty()
        val hint = feedback ?: item.why
        page(item.title, active(item.on) + "  ·  " + hint)
        if (runtime && !item.on) {
            row(t("Ask Android", "Запросить разрешение"), t("Select Allow. If no prompt appears, use the app page below.",
                "Выберите «Разрешить». Если запроса нет, откройте страницу приложения ниже.")) {
                returning = true
                try { a.requestPermissions(item.requests.toTypedArray(), 915) }
                catch (_: RuntimeException) { launch(appSettings, Intent(Settings.ACTION_SETTINGS)) }
            }
        }
        val label = when {
            links.isEmpty() -> t("Open TV settings", "Открыть настройки ТВ")
            runtime -> t("Open app page", "Открыть страницу приложения")
            else -> t("Open in Android", "Открыть в Android")
        }
        // The manual route must stay readable even when the OEM hides a shortcut.
        val path = if (runtime && links.isEmpty()) t("Apps → ", "Приложения → ") + item.path else item.path
        row(label, path) { if (links.isEmpty()) system() else launch(*links.toTypedArray()) }
        if (links.isNotEmpty()) row(t("Can't find it?", "Не нашли пункт?"),
            t("Open TV settings and follow the path above. Some TVs hide it.",
                "Откройте настройки ТВ и пройдите по пути выше. На некоторых ТВ пункт скрыт.")) { system() }
        else row(t("If this option is missing", "Если такого пункта нет"),
            t("This TV may limit access. You can skip this feature.", "Прошивка может ограничивать доступ. Эту функцию можно пропустить.")) { back() }
        if (links.isEmpty() && !item.on && item.key in setOf(REMOTE, WATCH, "usage")) {
            row(t("Alternative via ADB", "Другой способ через ADB"),
                t("See instructions before granting access", "Посмотреть инструкцию без выдачи прав")) { instructions() }
        }
        row(t("Check again", "Проверить ещё раз"), t("Press Back on the remote after changing the setting.",
            "После изменения нажмите «Назад» на пульте. Статус обновится автоматически."), item.on) { feedback = null; render() }
        row(t("Back", "Назад")) { back() }
    }

    private fun adb() {
        val dev = developer
        val enabled = LocalAdb.isAdbSettingEnabled(a)
        val info = when {
            retry -> t("Access failed. If your TV only offers a pairing code, continue without cleanup.",
                "Не удалось получить доступ. Если ТВ предлагает только код сопряжения, продолжите без очистки.")
            enabled -> t("Debugging is on. Keep it on to restart or power off the TV from tvOS Home.",
                "Отладка включена. Оставьте её включённой, чтобы перезагружать и выключать ТВ из tvOS Home.")
            !dev -> t("First unlock Developer options. Return here with Back after each step.",
                "Сначала откройте раздел для разработчиков. После каждого шага возвращайтесь кнопкой «Назад».")
            else -> t("Developer options are available. Turn on debugging, then press Back.",
                "Раздел для разработчиков открыт. Включите отладку и нажмите «Назад».")
        }
        page(t("Android debugging", "Отладка Android (ADB)"), feedback ?: info)
        fun go(action: String) {
            val i = Intent(action)
            if (shortcut(i)) launch(i) else system()
        }
        row(t("1. About this TV", "1. Об устройстве"), t("System → About → Build. Press OK seven times on Build.",
            "Выберите «Номер сборки» или «Сборка». Нажмите OK 7 раз."), dev) {
            go(Settings.ACTION_DEVICE_INFO_SETTINGS)
        }
        row(t("2. Developer options", "2. Для разработчиков"),
            t("System → Developer options → USB debugging. Some TVs call it Network debugging.",
                "Система → Для разработчиков → Отладка по USB. На некоторых ТВ — «Отладка по сети»."), enabled) {
            go(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
        row(t("3. Check connection", "3. Проверить подключение"),
            t("Only allow the prompt you just requested. You can allow it once.",
                "Подтвердите только запрос, который появится сразу после нажатия. Можно разрешить один раз.")) {
            if (connect != null) connect.invoke() else checkConnection()
        }
        if (skip != null) row(t("Continue without cleanup", "Продолжить без очистки")) { skip.invoke() }
        row(t("Open TV settings", "Открыть настройки ТВ"),
            t("On older TVs, look under Device Preferences instead of System.",
                "На старых ТВ вместо «Система» ищите «Настройки устройства».")) { system() }
        row(t("Back", "Назад")) { back() }
        list.getChildAt(if (enabled) 2 else if (dev) 1 else 0)?.requestFocus()
    }

    private fun checkConnection() {
        if (checking) return
        checking = true
        page(t("Checking ADB", "Проверяем ADB"), t("If Android asks about USB debugging now, choose Allow.",
            "Если сейчас появится запрос «Разрешить отладку по USB?», выберите «Разрешить»."))
        row(t("Cancel", "Отмена")) { exit() }
        val app = a.applicationContext
        OptimizerAccess.worker.execute {
            val message = try {
                LocalAdb.openSession(app, true).use { }
                t("Connection verified. No permissions changed.",
                    "Подключение проверено. Разрешения не менялись.")
            } catch (e: Exception) {
                if (e.message == "PORT_CLOSED") t("No local ADB. Check USB or network debugging. Code-only pairing is unsupported.",
                    "Нет доступа к ADB. Проверьте отладку по USB или сети. Подключение только по коду не поддерживается.")
                else t("Android did not confirm access. Retry and allow the new prompt.",
                    "Android не подтвердил доступ. Повторите проверку и разрешите новый запрос.")
            }
            a.runOnUiThread {
                if (a.guide === this && !a.isDestroyed && !a.isFinishing) {
                    checking = false
                    feedback = message
                    render()
                }
            }
        }
    }
}
