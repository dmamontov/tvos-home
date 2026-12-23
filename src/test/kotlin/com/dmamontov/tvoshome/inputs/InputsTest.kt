package com.dmamontov.tvoshome

import android.media.tv.TvInputInfo
import java.util.Arrays

/** JVM test with android.jar on the classpath. No device or HDMI switch needed. */
object InputsTest {
    private fun port(id: String, label: String, type: Int): Inputs.Input {
        val input = Inputs.Input()
        input.id = id
        input.type = type
        input.label = label
        input.passthrough = true
        return input
    }

    private fun check(ok: Boolean, message: String) {
        if (!ok) throw AssertionError(message)
    }

    private fun inputNames() {
        // android.jar stubs cannot run Uri.encode/decode on the host JVM.
        fun change(raw: String, old: String?, name: String?) =
            InputLabels.rewrite(raw, "tv/HW4", old, name,
                { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") },
                { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") })
        val first = "other%2fHW4,Hidden%20device"
        val last = "tv%2FHW40,PS5:tv%2FHW2,Yandex%20Station"
        val original = "$first:tv%2FHW4,Beelink:$last"
        val edited = change(original, "Beelink", "ПК: 1, 2 + 50%")
        check(edited == "$first:tv%2FHW4,%D0%9F%D0%9A%3A%201%2C%202%20%2B%2050%25:$last", "escape and preserve other inputs")
        check(change(edited!!, "ПК: 1, 2 + 50%", "Beelink") == original, "restore original bytes")
        check(change(original, "Beelink", null) == "$first:$last", "reset selected port only")
        check(change("", null, "TV") == "tv%2FHW4,TV", "first input")
        check(change("tv%2fHW4,TV", "TV", null) == "", "remove last input")
        check(change(first, null, "TV") == "$first:tv%2FHW4,TV", "add label")
        check(change(original, "Beelink", "Beelink") == original && change(last, null, null) == last, "no-op")
        check(change(original, "Old", "TV") == null && change(last, "Old", "TV") == null &&
            change(original, null, "TV") == null, "reject stale edits")
        check(change("$original:tv%2fHW4,Beelink", "Beelink", null) == null, "duplicate id")
        check(change("$original:broken", "Beelink", "TV") == null, "unknown format")
        val source = port("tv/HW4", "Кабель", TvInputInfo.TYPE_COMPOSITE).apply {
            portLabel = "AV 1"
            classifyPort()
        }
        check(InputTile.eligible(source) && Inputs.glyph(source) == "av", "custom label cannot hide a port")
        val picker = PanelPicker.inputChoices(null, "Inputs", listOf(source), null)
        check(picker!!.labels.single() == "Кабель", "picker uses the system name")
        println("Input names, reset, stale edits and physical identity OK (native=${NativeCore.READY})")
    }

    private fun dockOrder() {
        val keys = arrayOf("a", "b", "c", "d", "x", "y")
        val flags = intArrayOf(0, 0, 0, 0, CatalogOrder.INPUT_TILE, CatalogOrder.INPUT_TILE)
        fun expect(saved: String, slots: Int, vararg expected: Int) {
            val result = CatalogOrder.order(keys, saved, keys.size, flags, slots)
            check(expected.contentEquals(result), "dock $saved, $slots -> ${result?.toList()}")
        }
        expect("a,b,c,d", 4, 0, 1, 4, 5, 2, 3)
        expect("", 1, 4, 5, 0, 1, 2, 3)
        expect("b,x,d,a,c", 4, 1, 4, 3, 5, 0, 2)
        expect("a,b,c,x,d", 4, 0, 1, 2, 4, 5, 3)
        expect("a,b,c,d,x", 4, 0, 1, 2, 5, 3, 4)
        expect("a,b,c,d,x,y", 4, 0, 1, 2, 3, 4, 5)
        flags[1] = CatalogOrder.SKIP_SLOT
        expect("a,b,c,d", 4, 0, 1, 2, 4, 5, 3)
        flags[4] = CatalogOrder.GRID_TILE
        flags[5] = CatalogOrder.GRID_TILE
        expect("a,b,c,d", 2, 0, 1, 2, 4, 5, 3)
        expect("a,b,c,d,x", 2, 0, 1, 2, 5, 3, 4)
        expect("y,a,b,c,d,x", 2, 5, 0, 1, 2, 3, 4)
        expect("", 5, 0, 1, 2, 3, 4, 5)

        val mi = arrayOf("yt","kp","ani","filmix","premier","vk","ivi","ps","mx","play","station","bee",InputTile.AIRPLAY_KEY)
        val miFlags = IntArray(mi.size)
        miFlags[7] = CatalogOrder.INPUT_TILE
        for (i in 10..12) miFlags[i] = CatalogOrder.GRID_TILE
        val expected = intArrayOf(0,1,2,3,4,5,6,7,10,11,12,8,9)
        for (saved in arrayOf("", mi.take(10).joinToString(","), expected.take(10).joinToString(",") { mi[it] })) {
            check(expected.contentEquals(CatalogOrder.order(mi, saved, mi.size, miFlags, 8)), "protect eight favourites")
        }
        val moved = intArrayOf(0,1,2,3,4,5,12,6,7,10,11,8,9)
        check(moved.contentEquals(CatalogOrder.order(mi, moved.joinToString(",") { mi[it] }, mi.size, miFlags, 8)), "manual AirPlay move")
        val random = kotlin.random.Random(154)
        repeat(400) {
            val count = if (it == 0) 512 else random.nextInt(1, 75)
            val names = Array(count) { "port$it" }
            val kinds = IntArray(count) {
                when (random.nextInt(7)) {
                    0 -> CatalogOrder.SKIP_SLOT
                    1, 2 -> CatalogOrder.INPUT_TILE
                    3 -> CatalogOrder.GRID_TILE
                    4 -> CatalogOrder.GRID_TILE or CatalogOrder.INPUT_TILE
                    else -> random.nextInt(16) shl 3
                }
            }
            val assigned = names.indices.shuffled(random).take(random.nextInt(count + 1))
            val saved = assigned.joinToString(",") { names[it] }
            val cols = random.nextInt(1, 13)
            val result = CatalogOrder.order(names, saved, count, kinds, cols)!!
            check(result.sorted() == names.indices.toList(), "missing or duplicate tile")
            check(result.filter { it in assigned } == assigned, "saved order")
            check(result.contentEquals(CatalogOrder.orderFallback(names, saved, count, kinds, cols)), "dock JNI")
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        for (name in arrayOf<String>("HDMI1", "HDMI 1", "PS5", "AV01", "TV", "usb", "TV3A", "HDMI٤", "123", "HDMI1\n", "AV2.0", "", "DP2", "цвет1", "AV９", "HDMI12α")) {
            check(Inputs.tidy(name, TvInputInfo.TYPE_HDMI) == name.replace(("^([A-Za-z]+)(\\d+)$").toRegex(), "$1 $2"), "port " + name)
        }
        check("TV" == Inputs.tidy("dtv2", TvInputInfo.TYPE_TUNER), "tuner")
        val first = port("tv/HW2", "PS5", TvInputInfo.TYPE_HDMI)
        val chosen = port("tv/HW3", "PS5", TvInputInfo.TYPE_HDMI)
        val av = port("tv/HW4", "PS5", TvInputInfo.TYPE_COMPOSITE)
        chosen.portLabel = "HDMI 2"
        first.portLabel = "HDMI 1"
        chosen.disconnected = true
        val sources = Arrays.asList<Inputs.Input>(av, first, chosen)
        check(sources.reversed().sortedWith(InputTile.portOrder) == listOf(first, chosen, av), "physical order")
        check(sources.none { InputTile.resolve(it, null, null) != null }, "no selection")
        check(sources.none { InputTile.resolve(it, "tv/HW0", null) != null }, "unknown port")
        check(InputTile.resolve(av, av.id, null) == null, "no legacy selection on AV")
        check(InputTile.resolve(av, null, "retro")?.port === av, "explicit AV")
        val legacy = sources.mapNotNull { InputTile.resolve(it, chosen.id, null) }.single()
        check(legacy.port === chosen && legacy.preset == InputPreset.PLAYSTATION, "duplicate labels and standby")
        check(legacy.key == "special:playstation" && legacy.editKey == legacy.key, "keep PS name, art and order")
        check(InputTile.resolve(chosen, chosen.id, "off") == null, "off overrides legacy")
        check(InputTile.resolve(chosen, chosen.id, "ps")?.editKey == legacy.editKey, "restore PS")
        check(InputTile.resolve(first, null, "off", true)?.preset == InputPreset.PORT, "custom from disabled")
        check(InputTile.resolve(first, null, "invalid") == null, "unknown preset")
        val duplicate = InputTile.resolve(first, chosen.id, "ps")!!
        check(duplicate.key != legacy.key && duplicate.editKey != legacy.editKey, "same device, different ports")
        check(InputPreset.options.map { it.mark }.toSet().size == InputPreset.options.size, "distinct icons")
        val edits = InputPreset.options.map {
            val next = InputTile.resolve(chosen, chosen.id, it.id)!!
            check(next.key == legacy.key && next.preset == it, "changing device preserves position")
            check(legacy.withPreset(it).editKey == next.editKey, "preview matches save")
            next.editKey
        }
        check(edits.distinct().size == edits.size, "separate custom art per preset")
        val odd = port("tv/вход,剪", "HDMI 3", TvInputInfo.TYPE_HDMI)
        val oddKey = InputTile.resolve(odd, null, "pc")!!.key
        check(',' !in oddKey && '/' !in oddKey && oddKey != duplicate.key, "safe order key")
        odd.usb = true
        check(!InputTile.eligible(odd), "USB")
        check(!InputTile.eligible(port("tv/tuner", "TV", TvInputInfo.TYPE_TUNER)), "tuner")
        check(!InputTile.eligible(port("", "HDMI", TvInputInfo.TYPE_HDMI)), "no id")
        check("HDMI 2 · PS5" == Inputs.portTitle(chosen), "port and custom name")
        chosen.label = "HDMI 2"
        check(InputTile.resolve(chosen, chosen.id, null)?.key == legacy.key, "renamed input")
        check("HDMI 2" == Inputs.portTitle(chosen), "no repeated label")
        val arc = port("tv/HW9", "PS5", TvInputInfo.TYPE_HDMI).apply { portLabel = "HDMI 2(ARC)" }
        check(Inputs.connectorLabel(arc) == "HDMI 2 (ARC)" && Inputs.portTitle(arc) == "HDMI 2 (ARC) · PS5", "ARC spacing")
        arc.label = arc.portLabel
        check(Inputs.portTitle(arc) == "HDMI 2 (ARC)", "avoid repeating raw ARC label")
        val station = port("tv/HW1", "Yandex Station", TvInputInfo.TYPE_HDMI).apply { portLabel = "HDMI 1" }
        check(Inputs.connectorLabel(station) == "HDMI 1" && Inputs.portTitle(station) == "HDMI 1 · Yandex Station", "localized preset beside connector")
        chosen.passthrough = false
        check(InputTile.resolve(chosen, chosen.id, "ps") == null, "non-passthrough source")
        inputNames()
        dockOrder()
        println("HDMI presets, legacy shortcuts, labels and multi-input order OK (native=${NativeCore.READY})")

        val empty = emptyList<Inputs.Input>()
        check(PanelPicker.inputChoices(null, "Inputs", empty, null) == null, "no sources")
        val ports = PanelPicker.inputChoices(null, "Inputs", sources, null)
        check(ports!!.labels.size == 3 && ports.columns == 2, "receiver missing")
        val starts = intArrayOf(0)
        val receiver = MainActivity.AppEntry().apply { key = InputTile.AIRPLAY_KEY }
        for (dock in listOf(false, true)) {
            check(MenuPlan.apps(receiver, dock, false, false, true)!!.contentEquals(
                intArrayOf(2, MenuPlan.OPEN, MenuPlan.MOVE)), "AirPlay can move but not be edited")
            check(MenuPlan.apps(receiver, dock, false, false, false)!!.contentEquals(
                intArrayOf(1, MenuPlan.OPEN)), "fixed AirPlay")
        }
        val start = Runnable { starts[0]++ }
        val wireless = PanelPicker.inputChoices(null, "Inputs", empty, start)
        check(wireless!!.columns == 1 && wireless.labels.size == 1 && wireless.focus == 0, "AirPlay only")
        val all = PanelPicker.inputChoices(null, "Inputs", sources, start)
        check(all!!.columns == 2 && all.labels.size == 4 && all.focus == 0, "combined sources")
        check(all.visibleColumns == 1, "full-width HDMI status rows")
        check(PanelPicker.inputChoices(null, "Inputs", List(9) { chosen }, null)!!.visibleColumns == 2, "many sources fit")
        check("HDMI 2" == all.labels[2] && all.statuses[2] != null, "physical input status")
        check(
            (
                "AirPlay" == all.labels[3] && "airplay" == all.glyphs[3] &&
                    all.statuses[3] == null && starts[0] == 0
                ),
            "idle AirPlay tile"
        )
        all.actions[3]!!.run()
        check(starts[0] == 1 && sources.size == 3, "launch only on selection")
        println("AirPlay input OK")
    }
}
