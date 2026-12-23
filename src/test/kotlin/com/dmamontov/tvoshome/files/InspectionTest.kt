package com.dmamontov.tvoshome

import java.io.File
import java.nio.file.Files

/** Read-only scans use a disposable volume and never touch the user's files. */
object InspectionTest {
    @JvmStatic fun main(args: Array<String>) {
        if (!NativeCore.READY) return
        val now = 1_800_000_000L
        val tmp = Files.createTempDirectory("storage-test").toFile().canonicalFile
        val root = File(tmp, "TV 🎞").apply { mkdir() }
        fun create(name: String, data: String, days: Int = 0) = File(root, name).apply {
            requireNotNull(parentFile).mkdirs()
            writeText(data)
            check(setLastModified((now - days * 86400L) * 1000))
        }
        try {
            create("Кино/🎬.mKv", "hello")
            create("video.mp4", "hello")
            create("same-size.mov", "world")
            create("Download/old.APK", "apk", 30)
            create("Download/new.apk", "new", 29)
            create("Download/old.crdownload", "partial", 7)
            create("Download/current.tmp", "p", 6)
            create("future.tmp", "never", -4)
            create("debug.LOG", "oldlog", 8)
            create(".private/old.log", "secret", 60)
            create("Android/data/com.active.app/cache/test.log", "data", 30)
            create("Android/obb/com.removed.app/backup/file", "keep")
            create("Android/media/no-package/backup", "media")
            File(tmp, "outside").apply { mkdir(); File(this, "more.apk").writeText("secret") }
            Files.createSymbolicLink(File(root,"leak").toPath(), File(tmp,"outside").toPath())
            Files.createSymbolicLink(File(root,"loop").toPath(),root.toPath())
            val installed = setOf("com.active.app")
            val report = StorageReport(root,false)
            report.read(null,now)
            check(report.count(0)==3L && report.bytes(0)==15L && report.count(3)==2L)
            check(report.rows[0].any { it.relative=="Кино/🎬.mKv" })
            check(report.count(6)==3L && report.count(7)==12L)
            check(report.rows[7].first().size==7L)
            check(!report.partial && !report.limited)
            report.complete(longArrayOf(300, 200))
            check(report.bytes(13)==500L && report.count(13)==2L)
            check(report.arcs[6]==0f && report.arcs[7]==0f && report.arcs[13]>0f)
            check(report.displayed==report.total-report.free)
            val scan = StorageReport(root,true)
            scan.read(installed,now)
            scan.complete(longArrayOf())
            check(scan.displayed==25L && scan.arcs.last()==360f)
            val mb = 1024L*1024
            val sizes = LongArray(3)
            fun review(pkg: String, update: Boolean, apk: Long, data: Long, cache: Long,
                       expectedCache: Long, speech: Long, updateSize: Long) {
                scan.review(pkg, update, apk, data, cache, sizes)
                check(sizes.contentEquals(longArrayOf(expectedCache, speech, updateSize))) { pkg }
            }
            review("com.google.android.tts", true, 90*mb, 384*mb, 2*mb, 2*mb, 382*mb, 0)
            review("com.google.android.tts", false, 0, 17*mb, mb, mb, 16*mb, 0)
            review("com.google.android.tts", false, 0, 17*mb-1, mb, mb, 0, 0)
            review("com.google.android.tts", false, 0, 100*mb, -1, 0, 0, 0)
            review("com.google.android.tts", false, 0, 0, mb, mb, 0, 0)
            review("org.example.video", false, 90*mb, 384*mb, mb-1, 0, 0, 0)
            review("com.google.android.videos", true, 90*mb, -1, -1, 0, 0, 90*mb)
            for (pkg in listOf("com.google.android.katniss", "com.android.vending", "com.mitv.tvhome.atv",
                    "com.google.android.tvlauncher", "com.google.android.gms", "com.android.systemui", "broken/name"))
                review(pkg, true, 90*mb, 384*mb, 0, 0, 0, 0)
            scan.appTotals(StorageReport.APP_CACHE, longArrayOf(2*mb, mb))
            scan.appTotals(StorageReport.SPEECH_DATA, longArrayOf(382*mb))
            scan.appTotals(StorageReport.UPDATES, longArrayOf(90*mb))
            scan.complete(longArrayOf(90*mb))
            check(scan.displayed == 25L+475*mb && scan.arcs[13]==0f && scan.arcs[16]>0f)
            check(scan.count(StorageReport.APP_CACHE)==2L && scan.arcs.last()==360f)
            check(CleanupApps.matches(StorageReport.APP_CACHE, "Очистить кеш"))
            check(CleanupApps.matches(StorageReport.SPEECH_DATA, " Удалить данные "))
            check(CleanupApps.matches(StorageReport.UPDATES, "Удалить обновления"))
            for (group in StorageReport.APP_CACHE..StorageReport.UPDATES)
                for (name in listOf("Удалить", "Подтвердить", "ОК", "Удалить все обновления", "Да", "Clear data?"))
                    check(!CleanupApps.matches(group, name))
            check(scan.rows[8].single().relative=="Download/old.APK")
            check(scan.rows[9].single().relative=="Download/old.crdownload")
            check(scan.rows[10].single().relative=="debug.LOG")
            check(scan.rows[11].single().relative=="Android/obb/com.removed.app" && scan.bytes(11)==4L)
            val dup = scan.rows[12].single()
            check(setOf(dup.relative,dup.other)==setOf("Кино/🎬.mKv","video.mp4"))
            scan.read(null,now)
            check(scan.rows[11].isEmpty() && scan.partial)
            scan.complete(longArrayOf())
            check(scan.bytes(StorageReport.APP_CACHE)==0L && scan.count(StorageReport.SPEECH_DATA)==0L &&
                scan.bytes(StorageReport.UPDATES)==0L)
            repeat(55) { create("music/$it.MP3","x".repeat(it+1)) }
            report.read(null,now)
            check(report.count(2)==55L && report.rows[2].map { it.size }==(55L downTo 16L).toList())
            check(report.bytes(2)==1540L)
            Thread.currentThread().interrupt()
            try { report.read(null,now); error("missed cancellation") }
            catch (_: InterruptedException) { Thread.interrupted() }
            check(File(root,"Android/obb/com.removed.app/backup/file").readText()=="keep")
        } finally {
            Files.deleteIfExists(File(root,"loop").toPath())
            Files.deleteIfExists(File(root,"leak").toPath())
            tmp.deleteRecursively()
        }

        val dump = ("CPU usage\n  4.5% 987/tv.app: 4% user\n  18% 512/test:service: 10% user\n"+
            "  2% 17/background: 2% user\n  3% 34/audio: 2% user\n23% TOTAL: 8% user\n").toByteArray()
        val names = arrayOfNulls<String>(3)
        val percent = IntArray(3)
        check(ResourceReader.tasks(dump,dump.size,names,percent)==23)
        check(names.contentEquals(arrayOf("test:service","tv.app","audio")))
        check(percent.contentEquals(intArrayOf(18,5,3)))
        check(ResourceReader.tasks(dump,dump.size+1,names,percent)==-1)
        val state = LongArray(14)
        ResourceReader.sample(state,10,20,200,1000,10,100)
        check(state[8]==-1L && state[11]==80L && state[12]==90L)
        state[0] -= 1000L
        ResourceReader.sample(state,1010,5,100,1000,0,0)
        check(state[8] in 100..1000 && state[9]==-1L && state[12]==-1L)
        println("Inspection: native storage, duplicates, stale data, process order and counters OK")
    }
}
