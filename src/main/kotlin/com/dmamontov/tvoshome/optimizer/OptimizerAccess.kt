package com.dmamontov.tvoshome

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import com.dmamontov.tvoshome.ChangeSet.Change
import com.dmamontov.tvoshome.ChangeSet.State

internal object OptimizerAccess {
    val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tv-optimizer") }
    val scales = listOf("window_animation_scale","transition_animation_scale","animator_duration_scale")
    val dns = listOf("private_dns_specifier","private_dns_mode")
    const val HOST = "dns.adguard-dns.com"
    fun managed(c: Context) = c.getSharedPreferences("setup",0).getBoolean("quick_permissions",false)
    fun nino() = Build.MODEL.equals("MiTV-MSSP1",true) && Build.DEVICE == "nino" &&
        Build.PRODUCT == "nino" && Build.MANUFACTURER.equals("Xiaomi",true) &&
        Build.BRAND.equals("Xiaomi",true) && Build.VERSION.SDK_INT == 28 &&
        Build.DISPLAY.substringBefore(' ') == "PI.5925"
    fun motionSupported() = nino()
    fun network(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }
    fun home(c: Context) = c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName.orEmpty()
    fun device() = listOf(Build.MANUFACTURER,Build.MODEL,Build.DEVICE,Build.PRODUCT,Build.VERSION.SDK_INT,Build.DISPLAY).joinToString("|")
    fun version(c:Context) = c.packageManager.getPackageInfo(c.packageName,0).versionName.orEmpty()
    fun revision(c:Context) = c.assets.open("cleanyourtv/catalog.json").bufferedReader().use {
        JSONObject(it.readText()).getString("revision")
    }
    fun directory(c: Context) = File(c.noBackupFilesDir,"optimization")
    fun save(c: Context, op: ChangeSet) {
        val folder=directory(c)
        check(folder.isDirectory || folder.mkdirs())
        val changes=JSONArray()
        for (item in op.entries) changes.put(JSONObject().put("key",item.key).put("before",item.before)
            .put("after",item.after).put("state",item.state.name))
        val data=JSONObject().put("device",op.device).put("user",op.user).put("time",op.created)
            .put("changes",changes).put("version",1)
            .put("profile",op.profile).put("revision",op.revision).put("apk",op.version)
            .put("home",op.home).put("debug",op.debug)
        val file=AtomicFile(File(folder,op.created.toString()+".json"))
        val stream=file.startWrite()
        try {
            stream.write(data.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e:Exception) { file.failWrite(stream); throw e }
    }
    fun history(c: Context): List<ChangeSet> {
        val dir = directory(c)
        return dir.listFiles().orEmpty().mapNotNull { it.name.substringBefore(".json").toLongOrNull() }
            .distinct().sortedDescending().map { id ->
                val data=JSONObject(String(AtomicFile(File(dir,"$id.json")).readFully(), Charsets.UTF_8))
                require(data.getInt("version")==1 && data.getLong("time")==id)
                val items=data.getJSONArray("changes")
                ChangeSet(data.getString("device"),data.getInt("user"),id,List(items.length()) {
                    val o=items.getJSONObject(it)
                    Change(o.getString("key"),o.getString("before"),o.getString("after"),State.valueOf(o.getString("state")))
                },data.optString("profile"),data.optString("revision"),data.optString("apk"),data.optString("home"),
                    if(data.has("debug")) data.getBoolean("debug") else null)
            }
    }
}

/** One session per explicit action. Only fixed operations and validated identifiers reach the shell. */
internal class OptimizerDevice(private val c: Context, prompt: Boolean,
    private val allowGoogleOptions:Boolean=false): ChangeSet.Device, java.io.Closeable {
    private val pm = c.packageManager
    private val adb = LocalAdb.openSession(c,prompt)
    val user: Int
    private val localUser = android.os.Process.myUserHandle().hashCode()
    init {
        try {
            user=adb.run("am get-current-user").toIntOrNull() ?: error("NO_USER")
            check(user >= 0 && user == localUser)
        } catch (e:Exception) { adb.close(); throw e }
    }
    override fun close() = adb.close()
    override fun matches(device: String, user: Int) = device == OptimizerAccess.device() &&
        user == this.user && adb.run("am get-current-user").toIntOrNull() == user
    fun requestHome():Boolean {
        val pkg=c.packageName
        require(AppStartup.validPackage(pkg))
        adb.run("test \"\$(am get-current-user)\" = $user && cmd package set-home-activity --user $user $pkg/$pkg.MainActivity")
        return OptimizerAccess.home(c)==pkg
    }
    fun inventory(): Map<String,Boolean> {
        val packagePattern=Regex("[a-zA-Z0-9_.]+")
        fun packages(flag:String):Set<String> {
            val output=adb.run("pm list packages $flag --user $user && echo __end__")
            check(output.endsWith("__end__")) { "INCOMPLETE_LIST" }
            val rows=linkedSetOf<String>()
            for (line in output.removeSuffix("__end__").lineSequence().map(String::trim)) {
                if(line.isBlank()) continue
                val pkg=line.removePrefix("package:")
                // Some system overlays have single-segment names. Never use these for commands.
                check(line.startsWith("package:") && pkg.matches(packagePattern)) { "INVALID_ROW" }
                check(rows.add(pkg)) { "DUPLICATE_ROW" }
            }
            return rows
        }
        val enabled=packages("-e")
        val disabled=packages("-d")
        check("android" in enabled && c.packageName in enabled && enabled.intersect(disabled).isEmpty()) { "INCONSISTENT_LIST" }
        return enabled.associateWith { true } + disabled.associateWith { false }
    }
    fun canDisable(pkg:String):Boolean = try {
        val kind=OptimizerPolicy.group(pkg)
        val google=OptimizerPolicy.google(kind)
        val voiceOption=allowGoogleOptions && google && kind!=OptimizerPolicy.PLAY_STORE
        val ai=pm.getApplicationInfo(pkg,PackageManager.MATCH_DISABLED_COMPONENTS)
        val home=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(pkg)
        val services=pm.getPackageInfo(pkg,PackageManager.GET_SERVICES or PackageManager.MATCH_DISABLED_COMPONENTS).services.orEmpty()
        val roles=listOf("default_input_method","enabled_accessibility_services","enabled_notification_listeners",
            "screensaver_components")
        val active=(if (voiceOption) roles else roles+listOf("voice_interaction_service","assistant")).any {
            Settings.Secure.getString(c.contentResolver,it).orEmpty().split(':').any { name -> name.startsWith("$pkg/") }
        }
        val protected=services.any { it.permission in setOf("android.permission.BIND_TV_INPUT",
            "android.permission.BIND_ACCESSIBILITY_SERVICE","android.permission.BIND_INPUT_METHOD",
            "android.permission.BIND_VPN_SERVICE","android.permission.BIND_NOTIFICATION_LISTENER_SERVICE") }
        val admin=c.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        val inUse=admin?.activeAdmins?.any { it.packageName==pkg }==true ||
            c.getSystemService(android.app.ActivityManager::class.java)?.runningAppProcesses?.any {
                it.importance<=android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE && pkg in it.pkgList.orEmpty()
            }==true
        !inUse && !active && !protected && pm.checkPermission("android.permission.TV_INPUT_HARDWARE",pkg)!=PackageManager.PERMISSION_GRANTED && ai.uid % 100000 >= 10000 && pm.getPackagesForUid(ai.uid)?.size == 1 &&
            pm.queryIntentActivities(home,PackageManager.MATCH_DISABLED_COMPONENTS).isEmpty() &&
            pkg!=c.packageName && pkg!=OptimizerAccess.home(c) && kind!=OptimizerPolicy.PROTECTED &&
            (!google || allowGoogleOptions) &&
            ((kind==OptimizerPolicy.PLAY_STORE && allowGoogleOptions) || CleanYourTv.isSafeToDisable(c,pkg))
    } catch (_:Exception) { false }

    override fun read(key:String):String? {
        if (key in OptimizerAccess.scales || key in OptimizerAccess.dns) {
            val raw=adb.run("settings get global $key")
            return raw.takeIf { valid(key,it) }
        }
        require(AppStartup.validPackage(key))
        val ai=pm.getApplicationInfo(key,PackageManager.MATCH_DISABLED_COMPONENTS)
        val state=pm.getApplicationEnabledSetting(key)
        return when {
            state==0 && !ai.enabled -> "manifest-off"
            state in 0..4 -> state.toString()
            else -> null
        }
    }
    private fun valid(key:String, value:String) = when {
        value=="null" -> true
        key in OptimizerAccess.scales -> value.matches(Regex("[0-9]{1,3}(?:[.][0-9]{1,8})?"))
        key=="private_dns_mode" -> value in setOf("hostname","off","opportunistic")
        key=="private_dns_specifier" -> value.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9.-]{0,252}"))
        else -> false
    }
    override fun allowed(entry:Change,undo:Boolean):Boolean {
        val key=entry.key
        if (key in OptimizerAccess.scales || key in OptimizerAccess.dns)
            return user==0 && valid(key,entry.before) && valid(key,entry.after) &&
                (key !in OptimizerAccess.dns || Build.VERSION.SDK_INT>=28)
        if (!AppStartup.validPackage(key) || key==c.packageName) return false
        return when (if (undo) entry.before else entry.after) {
            "0","1" -> true
            "3" -> canDisable(key)
            else -> false
        }
    }
    override fun write(key:String,value:String) {
        val cmd=if (key in OptimizerAccess.scales || key in OptimizerAccess.dns) {
            require(user==0 && valid(key,value))
            if (value=="null") "settings delete global $key" else "settings put global $key $value"
        } else {
            require(AppStartup.validPackage(key) && key!=c.packageName)
            val action=when(value) {
                "0" -> "default-state"
                "1" -> "enable"
                "3" -> { require(canDisable(key)); "disable-user" }
                else -> error("STATE")
            }
            "pm $action --user $user $key"
        }
        adb.run("test \"\$(am get-current-user)\" = $user && $cmd")
    }

    fun plan(packages:Collection<String>,settings:Map<String,String> = emptyMap(),enable:Boolean=false,
        profile:String="", home:String=OptimizerAccess.home(c), debug:Boolean=LocalAdb.isAdbSettingEnabled(c)):ChangeSet {
        val entries=mutableListOf<Change>()
        for (pkg in packages.distinct()) {
            if (!AppStartup.validPackage(pkg)) continue
            val before=try { read(pkg) } catch (_:PackageManager.NameNotFoundException) { null } ?: continue
            if (enable && before=="3") entries.add(Change(pkg,before,"1"))
            if (!enable && before in setOf("0","1") && canDisable(pkg)) entries.add(Change(pkg,before,"3"))
        }
        for ((key,value) in settings) {
            val before=read(key) ?: error("UNKNOWN_SETTING")
            if (before!=value) entries.add(Change(key,before,value))
        }
        return ChangeSet(OptimizerAccess.device(),user,System.currentTimeMillis(),entries,profile,
            OptimizerAccess.revision(c),OptimizerAccess.version(c),home,debug)
    }
    fun execute(op: ChangeSet, undo:Boolean=false, keys:Set<String> = op.entries.map { it.key }.toSet()) {
        require(NativeCore.READY && matches(op.device,op.user))
        if (!undo) check(op.revision==OptimizerAccess.revision(c) && op.version==OptimizerAccess.version(c)) { "REVIEW_REQUIRED" }
        val dnsKeys = keys.intersect(OptimizerAccess.dns.toSet())
        if (!undo && dnsKeys.isNotEmpty()) check(OptimizerAccess.network(c)) { "OFFLINE" }
        if(dnsKeys.isNotEmpty()) {
            // Never overwrite a later manual edit to the other half of a DNS pair.
            check(op.entries.filter { it.key in OptimizerAccess.dns }.all { item ->
                val current=read(item.key)
                current==item.before || (current==item.after && item.state !in setOf(State.PLANNED,State.FAILED))
            }) { "DNS_CHANGED" }
        }
        val persist = { OptimizerAccess.save(c,op) }
        persist()
        try {
            op.run(this,undo,keys,persist)
            if (!undo && dnsKeys.isNotEmpty()) {
                check(op.entries.filter { it.key in dnsKeys }.all { it.state == State.APPLIED })
                Thread.sleep(1500)
                val net=c.getSystemService(ConnectivityManager::class.java)!!
                val valid=(1..8).any {
                    val link=net.getLinkProperties(net.activeNetwork)
                    val ok=Build.VERSION.SDK_INT>=28 && OptimizerAccess.network(c) &&
                        link?.isPrivateDnsActive==true && link.privateDnsServerName==OptimizerAccess.HOST
                    if (!ok) Thread.sleep(750)
                    ok
                }
                check(valid) { "DNS" }
            }
        } catch (e:Exception) {
            if (!undo && dnsKeys.isNotEmpty()) op.run(this,true,dnsKeys,persist)
            throw e
        }
    }
}
