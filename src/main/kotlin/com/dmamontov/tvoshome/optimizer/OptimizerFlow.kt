package com.dmamontov.tvoshome

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import com.dmamontov.tvoshome.ChangeSet.State
import java.text.DateFormat
import java.util.Date

/** The same remote-friendly pages are used during setup and later from Settings. */
internal class OptimizerFlow(private val a: SetupActivity, private val tool: Boolean) {
    private val app=a.applicationContext
    private val prefs=a.getSharedPreferences("setup",0)
    private val ru=I18n.getLang(a)==I18n.LANG_RU
    private fun t(en:String, russian:String)=if (ru) russian else en
    private val name=Build.MODEL+"  ·  Android "+Build.VERSION.RELEASE
    private var page=""
    private var catalogRevision=""
    private val ownedByUser = android.os.Process.myUserHandle().hashCode()==0
    private fun saveDraft() {
        if(tool || !::compatibility.isInitialized) return
        prefs.edit().putString("draft_device",OptimizerAccess.device()).putString("draft_rev",catalogRevision)
            .putString("draft_profile",profile?.slug).putStringSet("draft_items",picked.toSet())
            .putBoolean("draft_scale",faster).putBoolean("draft_dns",dns)
            .putBoolean("draft_home",homeRequested).apply()
    }
    private fun restoreDraft() {
        if(tool || prefs.getString("draft_device","")!=OptimizerAccess.device() ||
            prefs.getString("draft_rev","")!=catalogRevision) return
        val slug=prefs.getString("draft_profile","")
        profile=compatibility.catalog.firstOrNull { it.slug==slug } ?: profile
        if(reviewed(present)) {
            adDefault=false
            val selected=prefs.getStringSet("draft_items",emptySet()).orEmpty()
            picked.addAll((1..3).flatMap { available(it) }.filter { it in selected })
        }
        faster=NativeCore.READY && ownedByUser && prefs.getBoolean("draft_scale",false)
        dns=NativeCore.READY && ownedByUser && Build.VERSION.SDK_INT>=28 && prefs.getBoolean("draft_dns",false)
        homeRequested=prefs.getBoolean("draft_home",homeRequested)
    }
    private lateinit var list:LinearLayout
    private var backAction:(()->Unit)?=null
    private var afterSystem:(()->Unit)?=null
    private var session:OptimizerDevice?=null
    private lateinit var compatibility:TVCompatibility
    private var profile:CleanYourTv.ModelEntry?=null
    private var candidates=listOf<CleanYourTv.ModelMatch>()
    private var googleApps=emptyList<String>()
    private var present=emptyMap<String,Boolean>()
        set(value) {
            field=value
            googleApps=OptimizerPolicy.googleChoices(value)
        }
    private var history=listOf<ChangeSet>()
    private val picked=linkedSetOf<String>()
    private var adDefault=true
    private var faster=false
    private var dns=false
    private var homeRequested=!tool && OptimizerAccess.home(a)!=a.packageName
    private var originalHome=OptimizerAccess.home(a)
    private var initialDebug=LocalAdb.isAdbSettingEnabled(a)
    private var unavailable=false
    private var debugVerifiedOff=false
    private var skipped=mapOf<String,String>()
    private var loading=false
    private var exportText=""
    private fun reviewed(map:Map<String,Boolean>)=compatibility.supported(profile,map)

    fun start(openHistory:Boolean) {
        a.skipBtn?.visibility=View.GONE
        a.setBackdrop("scenes")
        if (tool) scan(openHistory)
        else if (prefs.getString("setup_route","")=="quick") {
            initialDebug=prefs.getBoolean("debug_before",initialDebug)
            originalHome=prefs.getString("home_before",originalHome) ?: originalHome
            scan(prefs.getString("quick_page","") in setOf("writing","history"))
        } else welcome()
    }

    private fun screen(id:String,title:String,detail:String,back:(()->Unit)?=null) {
        page=id
        backAction=back
        if (!tool && id !in setOf("welcome","scan")) prefs.edit().putString("quick_page",id).apply()
        a.page.removeAllViews()
        a.title(title)
        a.subtitle(detail)
        list=a.scrollableList()
    }
    private fun row(title:String, hint:String?=null, checked:Boolean=false, action:()->Unit):View =
        a.option(list,title,hint,checked,Runnable { if(!loading || page=="connection") action() })
    private fun toast(text:String)=Toast.makeText(a,text,Toast.LENGTH_LONG).show()
    private fun leave() {
        if (!tool) {
            prefs.edit().putBoolean(SetupActivity.K_DONE,true).putInt("cur_step",0)
                .remove("setup_route").remove("step_name").remove("quick_page")
                .remove("quick_result").remove("draft_device").remove("draft_items").remove("draft_profile")
                .putBoolean("quick_permissions",true).apply()
            a.startActivity(MainActivity.homeIntent(a).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
        a.finish()
    }
    private fun finishRow()=row(if(tool) t("Done","Готово") else t("Go to Home","На главный экран")) { leave() }
    fun back():Boolean {
        if (!loading || page=="connection") backAction?.invoke() ?: a.finish()
        return true
    }
    fun resume() {
        val action=afterSystem ?: return
        afterSystem=null
        action()
    }

    private fun <T> work(id:String, label:String, failed:()->Unit, task:()->T, done:(T)->Unit) {
        if (loading) return
        val attempt=++ticket
        screen(id,label,name)
        if (id=="connection") {
            row(t("Cancel","Отмена")) { ticket++; loading=false; dashboard() }
            backAction={ ticket++; loading=false; dashboard() }
        }
        loading=true
        OptimizerAccess.worker.execute {
            val result=runCatching(task)
            a.runOnUiThread {
                if (attempt!=ticket || a.isFinishing || a.isDestroyed) {
                    (result.getOrNull() as? OptimizerDevice)?.close()
                } else {
                    loading=false
                    result.fold(done) { e ->
                        android.util.Log.w("TVOptimizer",id+" "+e.javaClass.simpleName+" "+e.message.orEmpty().takeIf { it.matches(Regex("[A-Z_]{1,32}")) }.orEmpty())
                        failed()
                    }
                }
            }
        }
    }
    private var ticket=0
    private fun disconnect() {
        val target=session
        session=null
        if (target!=null) OptimizerAccess.worker.execute { target.close() }
    }
    fun destroy() {
        ticket++
        disconnect()
    }
    private fun welcome() {
        screen("welcome",t("Welcome","Добро пожаловать"),name)
        row(t("Quick setup","Быстрая настройка"),t("Review suggested settings for your TV.","Проверим телевизор и предложим подходящие настройки.")) {
            prefs.edit().putString("setup_route","quick").putBoolean("quick_permissions",true)
                .putBoolean("debug_before",initialDebug).putString("home_before",originalHome).apply()
            scan(false)
        }
        row(t("Detailed setup","Подробная настройка"),t("Language, profile, appearance and more","Язык, профиль, оформление и другие параметры")) {
            destroy()
            a.optimizer=null
            a.show(0,1)
        }
        row(t("Skip setup","Пропустить настройку")) { leave() }
    }
    private fun scan(openHistory:Boolean) {
        val previous=if(tool) "" else prefs.getString("quick_page","")
        work("scan",t("Checking TV","Проверяем телевизор"),{
            screen("error",t("Could not read TV data","Не удалось прочитать данные"),name)
            row(t("Retry","Повторить")) { scan(openHistory) }
            finishRow()
        },{
            val matches=CleanYourTv.findHardwareMatches(app)
            compatibility=TVCompatibility.load(app)
            catalogRevision=OptimizerAccess.revision(app)
            val best=compatibility.candidate ?: matches.exactSingleMatch?.entry ?: matches.candidates.firstOrNull {
                compatibility.sameBrand(it.entry)
            }?.entry
            val status=app.packageManager.getInstalledApplications(android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS)
                .associate { it.packageName to it.enabled }
            val records=OptimizerAccess.history(app)
            Triple(matches.candidates,best,status to records)
        }) { (matches,best,info) ->
            candidates=matches
            profile=best
            present=info.first
            history=info.second
            if (openHistory) {
                adDefault=false
                records()
            } else if(previous=="home_choice" || previous=="result") {
                homeRequested=false
                adDefault=false
                val id=prefs.getLong("quick_result",0)
                val op=history.firstOrNull { it.created==id }
                if(id!=0L && op==null) records() else result(op)
            } else {
                restoreDraft()
                dashboard()
                if(previous=="extras") extras()
            }
        }
    }
    private fun status()=when {
        !NativeCore.READY -> t("Read only · native module unavailable","Только просмотр · модуль недоступен")
        reviewed(present) -> t("Reviewed profile","Проверенный профиль")
        profile!=null -> t("Similar TV · profile preview only","Похожая модель · профиль только для просмотра")
        else -> t("No matching profile","Нет подходящего профиля")
    }
    private fun dashboard(focus:Int=0) {
        screen("choices",t("TV optimization","Оптимизация телевизора"),"$name  ·  "+status(),
            if (tool) null else ({ welcome() }))
        row(t("Continue","Продолжить"),t("Review before applying","Сначала покажем список изменений")) { proceed() }
        row(t("TV profile","Профиль телевизора"),profile?.let { it.title+" · "+totals(it) } ?: Build.DISPLAY) { profiles() }
        if (OptimizerAccess.home(a)==a.packageName) row(t("Home screen","Главный экран"),"tvOS Home",true) { home() }
        else row(t("Set as Home","Сделать главным экраном"),t("Android will ask you to choose Home","Выбор в системном меню Android"),homeRequested) {
            homeRequested=!homeRequested
            dashboard(2)
        }
        if (reviewed(present)) {
            val ads=available(OptimizerPolicy.ADS)
            if (adDefault) { picked.addAll(ads); adDefault=false }
            for (group in 1..3) {
                val items=available(group)
                val count=picked.intersect(items.toSet()).size
                val label=when(group) {
                    1 -> t("Ads and recommendations","Реклама и рекомендации")
                    2 -> t("Device analytics","Телеметрия")
                    else -> t("Preinstalled apps","Предустановленные приложения")
                }
                val pos=list.childCount
                row(label,if (items.isEmpty()) t("No active candidates","Нет активных пакетов") else
                    t("Selected $count of ","Выбрано $count из ")+items.size,count>0) { packages(label,items,pos) }
            }
        }
        if (googleApps.isNotEmpty()) {
            val pos=list.childCount
            val active=googleApps.count { present[it]==true }
            val count=googleApps.count { it in picked && present[it]==true }
            val hint=when {
                active==0 -> t("Already disabled","Уже отключено")
                count>0 -> t("Selected for disabling · $count","Выбрано для отключения · $count")
                else -> t("Choose which apps to disable","Выберите, что отключить")
            }
            row(t("Google apps","Приложения Google"),hint,count>0) { googleOptions(pos) }
        }
        row(t("Other features","Другие функции"),t("Remote, watch history, animation and DNS","Пульт, история просмотра, анимации и DNS")) { extras() }
        val guideIndex = list.childCount
        row(PermissionGuide.title(a), t("Step-by-step instructions for each feature", "Пошаговая настройка каждой функции")) {
            a.showGuide { dashboard(guideIndex) }
        }
        row(t("Compatibility report","Отчёт о совместимости"),Build.DISPLAY) { report() }
        row(t("History and undo","История и отмена"),t("Saved operations","Сохранённые операции")+" · "+history.size) { records() }
        if (!tool) row(t("Skip setup","Пропустить настройку")) { leave() }
        saveDraft()
        list.getChildAt(focus)?.requestFocus()
    }
    private fun available(group:Int)=profile?.packages.orEmpty().filter { present[it]==true && OptimizerPolicy.group(it)==group }
    private fun googleTitle(pkg:String):String? = when (if (NativeCore.READY) OptimizerPolicy.group(pkg) else 0) {
        OptimizerPolicy.PLAY_STORE -> t("Google Play Store","Google Play Маркет")
        OptimizerPolicy.SEARCH_ASSISTANT -> t("Google Search and Assistant","Google Поиск и Ассистент")
        OptimizerPolicy.ASSISTANT -> t("Google Assistant","Google Ассистент")
        OptimizerPolicy.ASSISTANT_HELPER -> t("Google Assistant helper","Служба Google Ассистента")
        else -> null
    }
    private fun googleOptions(pos:Int) {
        val selected=googleApps.filterTo(linkedSetOf()) { it in picked && present[it]==true }
        fun render(index:Int) {
            screen("google",t("Google apps","Приложения Google"),
                t("Select apps to disable. Google Play services and app data will stay on the TV.",
                  "Отметьте, что отключить. Сервисы Google Play и данные приложений останутся на ТВ.")) { dashboard(pos) }
            row(t("Done","Готово"),t("Review changes before applying","Перед применением вы увидите список изменений")) {
                picked.removeAll(googleApps.toSet())
                picked.addAll(selected)
                dashboard(pos)
            }
            for ((i,pkg) in googleApps.withIndex()) {
                val enabled=present[pkg]==true
                val hint=if (!enabled) t("Already disabled","Уже отключено") else when (OptimizerPolicy.group(pkg)) {
                    OptimizerPolicy.PLAY_STORE -> t("You won't be able to install or update apps through the store.",
                        "Установка и обновление приложений через магазин станут недоступны.")
                    OptimizerPolicy.SEARCH_ASSISTANT -> t("One app for both. Voice search on the remote may stop working.",
                        "Обе функции в одном приложении. Голосовой поиск с пульта может перестать работать.")
                    OptimizerPolicy.ASSISTANT_HELPER -> t("May affect the microphone light and voice controls.",
                        "Может перестать работать индикатор микрофона или голосовое управление.")
                    else -> t("The Assistant shortcut will stop working.","Запуск Ассистента из этого приложения станет недоступен.")
                }
                val label=googleTitle(pkg)!!
                val duplicate=googleApps.count { googleTitle(it)==label }>1
                row(if (duplicate) "$label · $pkg" else label,hint,pkg in selected) {
                    if (!enabled) toast(hint) else {
                        if (!selected.add(pkg)) selected.remove(pkg)
                        render(i+1)
                    }
                }
            }
            list.getChildAt(index)?.requestFocus()
        }
        render(0)
    }
    private fun packages(title:String,items:List<String>,pos:Int) {
        val previous=picked.toSet()
        fun render(index:Int) {
            screen("packages",title,t("Only selected apps will be disabled. Data stays on the TV.",
                "Отключим только выбранные приложения. Их данные останутся на ТВ.")) {
                picked.clear(); picked.addAll(previous); dashboard(pos)
            }
            row(t("Done","Готово"),t("Does not block video ads inside streaming apps.","Не блокирует рекламу внутри видеосервисов.")) { dashboard(pos) }
            for ((i,pkg) in items.withIndex()) {
                val item=row(CleanYourTv.resolvePackageLabel(a,pkg) ?: pkg,pkg,pkg in picked) {
                    if (!picked.add(pkg)) picked.remove(pkg)
                    render(i+1)
                }
                runCatching { a.packageManager.getApplicationIcon(pkg) }.getOrNull()?.let { icon ->
                    val image=android.widget.ImageView(a)
                    image.setImageDrawable(icon)
                    val size=a.u(28f)
                    (item as LinearLayout).addView(image,0,LinearLayout.LayoutParams(size,size).apply { rightMargin=a.u(12f) })
                }
            }
            list.getChildAt(index)?.requestFocus()
        }
        render(0)
    }
    private fun totals(m:CleanYourTv.ModelEntry):String {
        val off=m.packages.count { present[it]==false }
        val missing=m.packages.count { it !in present }
        return t("$off disabled · $missing not found","Отключено $off · не найдено $missing")
    }
    private fun profiles() {
        screen("profiles",t("TV profile","Профиль телевизора"),"$name · "+Build.DEVICE+" · "+Build.DISPLAY) { dashboard(1) }
        row(t("Back","Назад")) { dashboard(1) }
        profile?.let { p ->
            row(p.title,t("View package status","Состояние пакетов")+" · "+p.packages.size,true) { inspect(p) }
        }
        for (candidate in candidates.take(8)) {
            val m=candidate.entry
            if(m.slug!=profile?.slug) row(m.title,candidate.reason) { inspect(m) }
        }
        row(t("Other model","Другая модель"),t("Choose a brand","Выбрать производителя")) { brands() }
    }
    private fun brands() {
        val groups=compatibility.catalog.groupBy { compatibility.metadata[it.slug]?.first ?: "Other" }
            .entries.sortedWith(compareByDescending<Map.Entry<String,List<CleanYourTv.ModelEntry>>> { compatibility.sameBrand(it.value.first()) }.thenBy { it.key })
        screen("brands",t("Brands","Производители"),name) { profiles() }
        for ((brand,models) in groups) row(brand.replaceFirstChar { it.uppercase() },models.size.toString()) {
            screen("models",brand.uppercase(),name) { brands() }
            for (m in models) row(m.title,m.slug) { inspect(m) }
        }
    }
    private fun inspect(m:CleanYourTv.ModelEntry) {
        screen("inspect",t("Profile details","Состав профиля"),m.title.take(120)) { profiles() }
        row(t("Choose this profile","Выбрать этот профиль"),t("A different device can only preview it.","Для другой модели доступен только просмотр.")) {
            picked.clear(); profile=m; adDefault=false; dashboard(1)
        }
        if (NativeCore.READY && compatibility.candidate?.slug==m.slug) row(t("Manual review","Проверить вручную"),t("Nothing selected by default. Requires ADB.","Без предварительного выбора. Требуется ADB.")) {
            CleanYourTv.setSelectedModel(a,m)
            a.startActivity(Intent(a,SettingsActivity::class.java).putExtra("page","advanced").putExtra("submenu","cyt_debloat"))
        }
        for (pkg in m.packages) {
            val state=when (present[pkg]) {
                true -> t("Enabled","Включено")
                false -> t("Disabled","Отключено")
                null -> t("Not found","Не найдено")
            }
            row(CleanYourTv.resolvePackageLabel(a,pkg) ?: pkg,"$state · $pkg") { toast(pkg) }
        }
    }
    private fun open(intent:Intent,returnTo:()->Unit) {
        try { afterSystem=returnTo; a.startActivity(intent) }
        catch (_:Exception) { afterSystem=null; toast(t("Unavailable on this TV","На этом ТВ недоступно")) }
    }
    private fun home() {
        afterSystem={ dashboard(2) }
        Perms.openSystemHomeSettingsUi(a)
    }
    private fun extras(focus:Int=0) {
        screen("extras",t("Other features","Другие функции"),t("Permissions are optional","Доступы можно предоставить по отдельности")) { dashboard() }
        row(t("Done","Готово")) { dashboard() }
        row(t("Remote buttons","Кнопки пульта"),t("Accessibility settings","Специальные возможности Android"),ButtonMapper.isServiceEnabled(a)) {
            a.showGuide(PermissionGuide.REMOTE) { extras(1) }
        }
        row(t("Continue watching","Продолжить просмотр"),t("Notification access for media sessions","Доступ к уведомлениям для медиасессий"),Perms.hasListener(a)) {
            a.showGuide(PermissionGuide.WATCH) { extras(2) }
        }
        if(NativeCore.READY && ownedByUser) {
            row(t("Faster animations","Быстрые анимации"),t("Set all three Android animation scales to 0.5×","Установить 0,5× для трёх системных анимаций"),faster) {
                faster=!faster; extras(3)
            }
            if(Build.VERSION.SDK_INT>=28) row("AdGuard DNS",t("All TV DNS requests will use AdGuard. Does not remove all video ads.",
                "DNS всего ТВ через AdGuard. Не убирает всю рекламу в видео."),dns || CleanYourTv.isAdguardDnsActive(a)) {
                if (CleanYourTv.isAdguardDnsActive(a)) records() else { dns=!dns; extras(4) }
            }
        }
        saveDraft()
        list.getChildAt(focus)?.requestFocus()
    }
    private fun selectHome(op:ChangeSet?) {
        // An OEM can leave us on another Home or kill this process during role selection.
        homeRequested=false
        saveDraft()
        if(!tool) prefs.edit().putString("quick_page","home_choice").putLong("quick_result",op?.created ?: 0L).apply()
        afterSystem={ result(op) }
        Perms.openSystemHomeSettingsUi(a)
    }
    private fun proceed() {
        if (!tool) prefs.edit().putString("home_before",originalHome).apply()
        if (picked.isEmpty() && !dns && !faster) {
            skipped=emptyMap()
            if (homeRequested && OptimizerAccess.home(a)!=a.packageName) {
                selectHome(null)
            } else result(null)
        } else access { target -> preflight(target) }
    }
    private fun access(retry:Boolean=false, next:(OptimizerDevice)->Unit) {
        if(session!=null && !retry) { next(session!!); return }
        page = "access"
        a.guide = PermissionGuide(a, PermissionGuide.ADB, exit = {
            a.guide = null
            dashboard()
        }, connect = {
            a.guide = null
            work("connection",t("Waiting for Android","Ожидаем подтверждения Android"),{
                session=null; unavailable=true; access(true,next)
            },{ OptimizerDevice(app,true,allowGoogleOptions=true) }) { connected ->
                session=connected; unavailable=false; next(connected)
            }
        }, skip = {
            a.guide = null
            picked.clear()
            adDefault=false
            dns=false
            faster=false
            skipped=emptyMap()
            saveDraft()
            proceed()
        }, retry = retry)
        a.guide!!.render()
    }
    private fun preflight(target:OptimizerDevice) {
        work("preflight",t("Checking packages","Сверяем приложения"),{
            disconnect(); access(true) { preflight(it) }
        },{
            val live=target.inventory()
            val settings=linkedMapOf<String,String>()
            if(faster) for(key in OptimizerAccess.scales) settings[key]="0.5"
            if(dns) {
                settings["private_dns_specifier"]=OptimizerAccess.HOST
                settings["private_dns_mode"]="hostname"
            }
            val approved=if (reviewed(live)) profile!!.packages else emptyList()
            val safe=picked.filter { OptimizerPolicy.eligible(it,approved,picked,live) }
            target.plan(safe,settings,profile=profile?.slug.orEmpty(),home=originalHome,debug=initialDebug) to live
        }) { (op,live) ->
            present=live
            review(op)
        }
    }
    private fun review(op:ChangeSet) {
        val count=op.entries.size
        val requests=picked.toMutableSet()
        if(faster) requests.addAll(OptimizerAccess.scales)
        if(dns) requests.addAll(OptimizerAccess.dns)
        requests.removeAll(op.entries.map { it.key }.toSet())
        skipped=requests.associateWith { key -> when {
            key in OptimizerAccess.scales || key in OptimizerAccess.dns -> t("Already configured","Уже настроено")
            key !in present -> t("Not installed","Отсутствует")
            present[key]==false -> t("Already disabled","Уже отключено")
            else -> t("Protected or not verified","Защищено или не проверено")
        } }
        val excluded=skipped.size
        screen("review",t("Review changes","Проверьте изменения"),
            t("Changes · $count    Skipped or already set · $excluded",
              "Изменений · $count    Пропущено или уже настроено · $excluded")) { dashboard() }
        row(t("Return to selection","Изменить выбор")) { dashboard() }
        for(item in op.entries) {
            val label=if(item.after=="3") t("Disable","Отключить") else value(item.before)+" → "+value(item.after)
            row(title(item.key),label+" · "+item.key) { toast(item.key) }
        }
        for ((key,reason) in skipped) row(title(key),"$reason · $key") { toast(reason) }
        if(count>0) row(t("Apply selected","Применить выбранное"),t("Save original values and verify each change","Сохраним исходное состояние и проверим каждое изменение")) {
            run(op,false)
        } else row(t("Continue","Продолжить")) { result(null) }
        row(t("Skip changes","Пропустить изменения")) { result(null) }
    }
    private fun value(raw:String)=if(raw=="null") t("System default","По умолчанию") else raw
    private fun title(key:String)=when(key) {
        "private_dns_mode" -> t("Private DNS mode","Режим частного DNS")
        "private_dns_specifier" -> t("DNS server","Сервер DNS")
        "window_animation_scale" -> t("Window animations","Анимация окон")
        "transition_animation_scale" -> t("Transitions","Переходы")
        "animator_duration_scale" -> t("Animation duration","Длительность анимации")
        else -> googleTitle(key) ?: CleanYourTv.resolvePackageLabel(a,key) ?: key
    }
    private fun run(op:ChangeSet,undo:Boolean,keys:Set<String> = op.entries.map { it.key }.toSet(),
                    selected:Set<String> = picked.toSet()) {
        access { target ->
            work("writing",if(undo) t("Restoring","Восстановление") else t("Applying changes","Применяем изменения"),{
                disconnect()
                result(op,true)
            },{
                val disabling=op.entries.filter { it.after=="3" && it.key in keys }
                if (!undo && disabling.isNotEmpty()) {
                    val live=target.inventory()
                    val approved=if (op.profile==profile?.slug && reviewed(live)) profile!!.packages else emptyList()
                    check(disabling.all { OptimizerPolicy.eligible(it.key,approved,selected,live) })
                }
                target.execute(op,undo,keys)
                OptimizerAccess.history(app)
            }) {
                history=it
                if(!tool) prefs.edit().remove("draft_device").apply()
                picked.clear()
                dns=false
                faster=false
                present=present.toMutableMap().apply {
                    for(item in op.entries) if(item.key in this) when(item.state) {
                        State.APPLIED -> put(item.key,item.after!="3")
                        State.UNDONE -> put(item.key,item.before!="3")
                        else -> Unit
                    }
                }
                if (!undo && homeRequested && OptimizerAccess.home(a)!=a.packageName) {
                    selectHome(op)
                } else result(op)
            }
        }
    }
    private fun state(s:State)=when(s) {
        State.APPLIED -> t("Applied","Применено")
        State.UNDONE -> t("Restored","Восстановлено")
        State.CONFLICT -> t("Changed separately","Изменено отдельно")
        State.SKIPPED -> t("Skipped","Пропущено")
        State.FAILED,State.RESTORE_FAILED -> t("Failed","Ошибка")
        State.PLANNED -> t("Not started","Не начато")
        else -> t("Unverified","Не проверено")
    }
    private fun count(op:ChangeSet)=op.entries.groupingBy { state(it.state) }.eachCount().entries.joinToString("  ·  ") { it.key+" "+it.value }
    private fun result(op:ChangeSet?,failure:Boolean=false) {
        if(!tool) prefs.edit().putLong("quick_result",op?.created ?: 0L).apply()
        val warning=failure || op?.entries?.any { it.state !in setOf(State.APPLIED,State.UNDONE,State.SKIPPED) }==true
        screen("result",if(warning) t("Check the result","Проверьте результат") else t("Setup complete","Настройка завершена"),
            op?.let { count(it) } ?: t("No packages changed","Пакеты не менялись")) { if(tool) dashboard() else leave() }
        if(failure) row(t("Operation interrupted","Операция прервана"),t("Check ADB, network and saved history.","Проверьте ADB, сеть и историю операций.")) { records() }
        finishRow()
        if(op!=null) {
            row(t("Details and undo","Подробности и отмена")) { details(op) }
            val retry=op.entries.filter { it.state==State.FAILED || it.state==State.PLANNED }.map { it.key }.toSet()
            if(retry.isNotEmpty()) {
                row(t("Retry pending changes","Повторить незавершённые"),retry.joinToString()) {
                    run(op,false,retry)
                }
            }
        }
        for((key,reason) in skipped) row(title(key),reason) { toast(key) }
        val actualHome=OptimizerAccess.home(a)
        val own=actualHome==a.packageName
        row(t("Home screen","Главный экран"),if (own) "tvOS Home" else
            t("Android kept another Home. Choose again or open as an app.","Android не назначил tvOS Home. Выберите снова или запускайте как приложение."),own) {
            afterSystem={ result(op,failure) }
            Perms.openSystemHomeSettingsUi(a)
        }
        val debug=LocalAdb.isAdbSettingEnabled(a)
        row(t("Android debugging","Отладка Android"),when {
            !debug && debugVerifiedOff -> t("Off · port closed","Выключена · порт закрыт")
            !debug -> t("System switch off · port not verified","Выключена в системе · закрытие порта не проверено")
            else -> t("On · Required to restart or power off the TV from tvOS Home","Включена · Нужна для перезагрузки и выключения ТВ из tvOS Home")
        }) {
            disconnect()
            open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) {
                work("port",t("Checking ADB","Проверка ADB"),{ result(op,failure) },{
                    !LocalAdb.isAdbSettingEnabled(app) && !LocalAdb.localPortOpen()
                }) { closed -> debugVerifiedOff=closed; result(op,failure) }
            }
        }
        row(t("Check network, sound, remote and inputs","Проверьте сеть, звук, пульт и входы"),if(OptimizerAccess.network(a)) t("Internet available","Есть интернет") else t("Network not verified","Сеть не проверена")) { report() }
    }
    private fun records() {
        work("history",t("Loading history","Читаем историю"),{ toast(t("Cannot read history","Не удалось прочитать историю")); dashboard() },
            { OptimizerAccess.history(app) }) { saved ->
            history=saved
            screen("history",t("History and undo","История и отмена"),if (saved.isEmpty())
                t("No operations recorded","Сохранённых операций нет") else t("Only verified changes can be restored","Вернём только изменения tvOS Home")) { dashboard() }
            row(t("Back","Назад")) { dashboard() }
            for (op in saved) row(DateFormat.getDateTimeInstance().format(Date(op.created)),count(op)) { details(op) }
            if(saved.isNotEmpty()) row(t("Export backup","Экспорт резервной копии")) { export(true) }
        }
    }
    private fun details(op:ChangeSet) {
        val owned=op.entries.filter { it.state in setOf(State.APPLIED,State.UNDOING,State.RESTORE_FAILED,State.WRITING,State.UNKNOWN) }
        screen("history",t("Operation","Операция"),count(op)) { records() }
        row(t("Back","Назад")) { records() }
        val pending=op.entries.filter { it.state==State.FAILED || it.state==State.PLANNED }.map { it.key }.toSet()
        if (pending.isNotEmpty() && op.revision==catalogRevision && op.version==OptimizerAccess.version(a) && op.entries.none { it.state==State.UNDONE } &&
            op.entries.all { it.key in OptimizerAccess.scales || it.key in OptimizerAccess.dns ||
                (it.after=="3" && NativeCore.READY && (OptimizerPolicy.google(OptimizerPolicy.group(it.key)) ||
                    (it.key in profile?.packages.orEmpty() && OptimizerPolicy.group(it.key) in 1..3))) }) {
            row(t("Retry pending changes","Повторить незавершённые"),pending.joinToString { title(it) }) { run(op,false,pending,pending) }
        }
        if (owned.isNotEmpty()) row(t("Undo changes","Отменить изменения"),t("Keep later manual changes","Сохраним последующие ручные изменения")) {
            confirmUndo(op,owned.map { it.key }.toSet())
        }
        if(op.home.isNotEmpty() && op.home!=OptimizerAccess.home(a)) {
            row(t("Choose previous Home","Выбрать прежний главный экран"),op.home) {
                afterSystem={ details(op) }
                Perms.openSystemHomeSettingsUi(a)
            }
        }
        for (item in op.entries) row(title(item.key),state(item.state)+" · "+value(item.before)+" → "+value(item.after),item in owned) {
            if (item in owned) {
                val group=if (item.key in OptimizerAccess.dns) OptimizerAccess.dns.toSet() else setOf(item.key)
                confirmUndo(op,owned.map { it.key }.toSet().intersect(group))
            } else toast(item.key)
        }
    }
    private fun confirmUndo(op:ChangeSet,keys:Set<String>) {
        screen("history",t("Restore previous values?","Вернуть прежние значения?"),name) { details(op) }
        row(t("Cancel","Отмена")) { details(op) }
        row(t("Restore","Восстановить"),keys.joinToString()) { run(op,true,keys) }
    }
    private fun report() {
        fun capability(supported:Boolean,access:Boolean,partial:Boolean=false,blocked:Boolean=false):String {
            if(!NativeCore.READY) return status()
            return when(TVCompatibility.Capability.values()[OptimizerPolicy.capability(supported,access,partial,blocked)]) {
                TVCompatibility.Capability.VERIFIED -> t("Available","Доступно")
                TVCompatibility.Capability.NEEDS_ACCESS -> t("Needs access","Требуется доступ")
                TVCompatibility.Capability.PARTIAL -> t("Partial · use Android settings","Частично · через настройки Android")
                TVCompatibility.Capability.UNKNOWN -> t("Unverified","Не проверено")
                TVCompatibility.Capability.BLOCKED -> t("Unavailable","Недоступно")
            }
        }
        val lines=mutableListOf(
            "tvOS Home" to (OptimizerAccess.version(app)+" · "+DateFormat.getDateTimeInstance().format(Date())),
            t("Catalog","Каталог") to (compatibility.catalog.size.toString()+" · "+catalogRevision.take(12)),
            t("TV","Телевизор") to OptimizerAccess.device().replace('|',' '),
            t("Profile","Профиль") to status(),
            "Home" to OptimizerAccess.home(a),
            "ADB" to when { session!=null -> t("Authorized","Авторизован"); unavailable -> t("Unavailable","Нет связи"); else -> t("Not checked","Не проверено") },
            t("Remote controls","Кнопки пульта") to if(ButtonMapper.isServiceEnabled(a)) t("Available","Доступно") else t("Needs access","Требуется доступ"),
            "MJC" to if(OptimizerAccess.motionSupported()) t("Device-specific","Для этой модели") else t("Not verified","Не проверено"),
            "Android" to Build.DISPLAY,
            t("Quick cleanup","Быстрая очистка") to capability(reviewed(present),session!=null,unavailable),
            t("Animation scales","Скорость анимаций") to capability(true,session!=null,unavailable,!ownedByUser),
            "DNS" to capability(true,session!=null,unavailable,!ownedByUser || Build.VERSION.SDK_INT<28),
            t("Media sessions","Медиасессии") to capability(true,Perms.hasListener(a)),
            "DUMP" to capability(true,LocalAdb.hasDumpPermission(a)),
            "WRITE_SECURE_SETTINGS" to capability(true,LocalAdb.hasWriteSecureSettings(a))
        )
        profile?.let { lines.add(it.slug to totals(it)) }
        val returned=history.flatMap { it.entries }.filter {
            it.after=="3" && it.state==State.APPLIED && present[it.key]==true
        }.map { it.key }.distinct()
        for(pkg in returned) lines.add(t("Enabled again","Снова включено") to pkg)
        screen("report",t("Compatibility","Совместимость"),name) { dashboard() }
        row(t("Export report","Экспорт отчёта"),t("Local file, no account or network identifiers","Локальный файл без данных сети и аккаунтов")) {
            exportText=lines.joinToString("\n") { it.first+" · "+it.second }
            export(false)
        }
        for ((title,detail) in lines) row(title,detail) { toast(detail) }
        row(t("Back","Назад")) { dashboard() }
    }
    private fun export(backup:Boolean) {
        if (backup) {
            exportText=history.joinToString(prefix="[",postfix="]",separator=",\n") {
                android.util.AtomicFile(java.io.File(OptimizerAccess.directory(app),it.created.toString()+".json")).readFully().toString(Charsets.UTF_8)
            }
        }
        try {
            val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(if(backup) "application/json" else "text/plain")
                .putExtra(Intent.EXTRA_TITLE,if(backup) "tv-optimization.json" else "tv-report.txt")
            a.startActivityForResult(intent,EXPORT)
        } catch (_:Exception) { toast(t("File picker unavailable","Выбор файла недоступен")) }
    }
    fun exportResult(code:Int,result:Int,intent:Intent?) {
        if(code!=EXPORT || result!=Activity.RESULT_OK || exportText.isEmpty()) return
        val uri=intent?.data ?: return
        val output=exportText
        OptimizerAccess.worker.execute {
            val ok=runCatching { checkNotNull(app.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(output) } }.isSuccess
            a.runOnUiThread { toast(if(ok)t("Saved","Сохранено") else t("Could not save","Не удалось сохранить")) }
        }
    }
    companion object {
        const val EXPORT=4950
        fun openSettings(c:Activity) = c.startActivity(Intent(c,SetupActivity::class.java).putExtra("optimize",true))
        fun openHistory(c:Activity) = c.startActivity(Intent(c,SetupActivity::class.java).putExtra("optimize",true).putExtra("history",true))
    }
}
