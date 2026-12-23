package com.dmamontov.tvoshome

object HomePlanTest {
    @JvmStatic fun main(args: Array<String>) {
        check(NativeCore.READY == (args.firstOrNull() != "fallback"))
        val recents = "own,app.a,app.a,missing,com.google.android.tvlauncher,app.b"
        val attempts = mutableListOf<String>()
        check(RecentOrder.previous(recents, "app.a", "own") { attempts.add(it); it == "app.b" })
        check(attempts == listOf("missing", "app.b"))
        check(RecentOrder.previous("app.b,app.a", "app.b", "own") { it == "app.a" })
        check(RecentOrder.previous(recents, null, "own") { it == "app.a" })
        check(!RecentOrder.previous("own,app.a,app.a", "app.a", "own") { error("foreground") })
        check(!RecentOrder.previous(null, null, "own") { true })
        check(listOf(-1, 0, 1, 2, 3).map { HomePlan.hdmi(it) } == listOf(
            HomePlan.OFF, HomePlan.PLAYING, HomePlan.PAUSED, HomePlan.DISCONNECTED, HomePlan.OFF))
        for (previous in 0..3) for (next in 0..3) {
            val apps = next and HomePlan.APPS != 0
            val hdmi = next and HomePlan.HDMI != 0
            val plan = HomePlan.signals(previous, apps, hdmi)
            check(plan and 3 == next)
            check((plan and HomePlan.REFRESH_APPS != 0) == (apps != (previous and HomePlan.APPS != 0)))
            check((plan and HomePlan.REFRESH_HDMI != 0) == (hdmi != (previous and HomePlan.HDMI != 0)))
            check(HomePlan.signals(plan, apps, hdmi) == next)
        }
        println("Tile indicators: 16 visibility transitions and repeat resumes OK, native=${NativeCore.READY}")
        if (NativeCore.READY) {
            val surface = IntArray(2048) { 0xff5599bb.toInt() }
            check(GlassLens.render0(surface, 32, 32, 32, 32, 1080, 1080, 0, 0, 1080, 1080, 64f, 10f))
            check(surface[1024+16*32+16] == surface[0])
            check(surface[1024] != surface[0])
            check(!GlassLens.render0(surface, 33, 32, 32, 32, 1080, 1080, 0, 0, 1080, 1080, 64f, 10f))
        }
        println("Quick switch and HDMI states OK, native=${NativeCore.READY}")
        val oldPs = "USER PID PPID VSIZE RSS WCHAN PC NAME\r\nu0_a10 21 1 332 74 wait 0 S org.test.player:service\r\n"
        val oldNames = checkNotNull(HomePlan.processNames(oldPs,true))
        check(HomePlan.running(oldNames,arrayOf("org.test.player","org.test.other")).contentEquals(booleanArrayOf(true,false)))
        check(HomePlan.processNames("bad pid '-A'",true)==null)
        check(HomePlan.processNames("permission denied",false)==null)
        check(HomePlan.processNames("NAME\r\norg.test.player",false)!=null)
        var edits = 0
        for (n in 2..16) for (at in 0 until n) for (item in 0 until n) {
            val joined = HomePlan.layout(HomePlan.JOIN, n, at, item, 0)
            if (at == item) { check(joined == null); continue }
            val expected = (0 until n).filter { it != item }.map { if (it == at) -1 else it }
            check(joined!!.toList() == expected)
            check(HomePlan.layout(HomePlan.JOIN, n, at, item, 7)!!.toList() == expected)
            edits += 2
        }
        for (n in 2..32) for (child in 0 until n) {
            val split = HomePlan.layout(HomePlan.EXTRACT, 5, 2, child, n)!!
            check(split.toList() == listOf(0, 1, if (n == 2) child - 3 else -1, -2-child, 3, 4))
            val unpack = HomePlan.layout(HomePlan.DISSOLVE, 5, 2, -1, n)!!
            check(unpack.toList() == listOf(0,1) + (0 until n).map { -it-2 } + listOf(3,4))
            edits += 2
        }
        check(HomePlan.layout(1, 3, 2, 2, 2) == null)
        check(HomePlan.layout(0, 3, -1, 2, 0) == null)
        check(HomePlan.layout(0, 3, 0, -1, 0) == null)
        check(HomePlan.layout(2, 3, 0, -1, 1) == null)
        check(HomePlan.layout(0, 3, 0, 2, 512) == null)
        val keys = arrayOf("a/.TV", "b/.TV", "", "a/.Game", "c/.TV")
        check(CatalogOrder.order(keys, "a/.Game,a/.TV,missing,b/.TV,a/.TV", 0, null, 0)!!.toList() == listOf(3,0,1))
        check(CatalogOrder.order(arrayOf("group:1", "c/.TV", "special:airplay"),
            "special:airplay,group:1,c/.TV", 3, null, 0)!!.toList() == listOf(2,0,1))
        for (n in 2..120) for (idx in 0 until n) for (key in 19..22) {
            val target = HomePlan.next(idx, n, key)
            check(target in 0 until n)
            if (key == 22) check(target == minOf(n-1, idx+1))
            if (key == 21) check(target == maxOf(0, idx-1))
        }
        check(HomePlan.next(7, 9, 20) == 8)
        check(HomePlan.next(8, 9, 19) == 4)
        val ps = "NAME\r\n  pkg.one:audio\r\napp.test.extra\n app.test2 \n приложение.тв\n"
        check(HomePlan.running(ps, arrayOf("pkg.one", "app.test", null, "app.test2", "", "приложение.тв", "app"))
            .toList() == listOf(true, false, false, true, false, true, false))
        check(HomePlan.running("", arrayOf("none")).none { it })
        // Process status can be absent or stale while a live media session changes.
        val importance = intArrayOf(-1, 0, 100, 125, 200, 300, 325, 350, 399, 400, 500, 999, 1000, 1001)
        val processes = intArrayOf(0, 0, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 0, 0)
        // No session, then every Android PlaybackState from NONE to SKIPPING_TO_QUEUE_ITEM.
        val media = intArrayOf(0, 1, 1, 3, 4, 4, 4, 2, 1, 2, 2, 2, 2)
        for (i in importance.indices) {
            check(HomePlan.indicator(importance[i]) == processes[i])
            for (j in media.indices) {
                val expected = maxOf(processes[i], media[j])
                check(HomePlan.indicator(importance[i], j - 1) == expected)
                check(maxOf(HomePlan.indicator(importance[i]), HomePlan.indicator(0, j - 1)) == expected)
            }
        }
        val resume = listOf(3, 2, 6, 3, 1, -1).map { HomePlan.indicator(0, it) }
        check(resume == listOf(HomePlan.PLAYING, HomePlan.PAUSED, HomePlan.WORKING,
            HomePlan.PLAYING, HomePlan.RESIDENT, HomePlan.OFF))
        println("Home indicators: ${importance.size * media.size} process/session combinations and transitions OK")
        val dump = """
            Proc # 3: cch   B/ /CAC  trm: 0 2567:pkg.one/u0a73 (cch-act)
            Proc # 4: cch   B/ /CACC trm: 0 2659:pkg.one:configService/u0a73 (cch-client-act)
                pkg.one/org.example.Service<=Proc{2567:pkg.two/u0a73}
            Proc #13: cch+2 B/ /CEM  trm: 0 13740:pkg.two:background/u10a36 (cch-empty)
            Proc #20: cch   B/ /CAC  trm: 0 2567:another.app/u0a21 (cch-act)
        """.trimIndent().toByteArray()
        val extracted = HomePlan.processes(dump.clone(), dump.size, 0)!!
        check(extracted.trim() == "pkg.one\npkg.one:configService\nanother.app")
        check(HomePlan.processes(dump.clone(), dump.size, 10)!!.trim() == "pkg.two:background")
        check(HomePlan.processes(dump.clone(), dump.size, 1) == null)
        check(HomePlan.processes(dump, dump.size+1, 0) == null)
        val original = arrayOf("youtube/.Watch", "movie/.App", "video/.Player", "special:playstation", "special:airplay")
        val group = "group:demo"
        val record = group + "," + CatalogOrder.save(original.take(2))
        val grouped = HomePlan.layout(HomePlan.JOIN, original.size, 0, 1, 0)!!.map { if (it == -1) group else original[it] }
        val order = CatalogOrder.save(grouped)!!
        val available = arrayOf(original[2], original[1], original[0], "", "")
        val children = ArrayList<String>()
        check(HomeFolders.restore(available, setOf(record), order) { id, indices ->
            check(id == group)
            children.addAll(indices.map { available[it] })
        } == order)
        check(children == original.take(2))
        check(available.toList() == listOf(original[2], "", "", "", ""))
        val unpacked = HomePlan.layout(HomePlan.DISSOLVE, grouped.size, 0, -1, 2)!!.map {
            if (it < 0) children[-it-2] else grouped[it]
        }
        check(unpacked == original.toList())
        check(HomeFolders.restore(arrayOf(original[1]), setOf(record), order) { _,_ -> error("singleton") }
            == CatalogOrder.save(original.drop(1)))
        check(HomeFolders.restore(original.clone(), emptySet(), order) { _,_ -> error("other profile") } == order)
        // With no resume items, Up should go directly to the status row.
        val nav = HomeNavigation()
        for (column in 0 until 8) {
            check(nav.next(HomeNavigation.DOCK, HomeNavigation.UP, column, 13, 8, -1, 0, false, true) == HomeNavigation.CLOCK)
            check(nav.next(HomeNavigation.DOCK, HomeNavigation.UP, column, 13, 8, -1, 1, false, true) == HomeNavigation.SHELF)
        }
        val buf = FloatArray(6)
        var last = 1920f
        for (i in 0..100) {
            HomePlan.frame(buf, i/100f, 230f, 620f, 200f, 120f, 1920f, 1080f)
            check(buf[2] in 200f..last && buf[4] in 0f..1f)
            if (i == 0) check(buf[0] == 0f && buf[3] == 1080f)
            if (i == 100) check(buf[0] == 230f && buf[1] == 620f && buf[2] == 200f && buf[4] == 0f)
            last = buf[2]
        }
        println("Home tiles: $edits edits, pagination, process matches, dock navigation, 101 frames OK")
    }
}
