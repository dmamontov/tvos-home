package com.dmamontov.tvoshome

import org.json.JSONArray
import org.json.JSONObject

/** Offline test. No account, device profile, disk cache or server is used. */
object CloudItemsTest {
    private fun check(ok: Boolean) {
        if (!ok) throw AssertionError("library order, selection or metadata changed")
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val meta = JSONArray()
        val lib = JSONArray()
        meta.put("invalid").put(JSONArray())
        lib.put(false).put(JSONObject())
        for (i in 0..339) {
            val id = "tt:" + i
            val timestamp = i / 2
            meta.put(JSONArray().put(id).put(timestamp))
            val state = JSONObject().put("video_id", id + ":2:" + i)
                .put("timeOffset", if (i == 335) 0 else if (i == 334) 1 else 4000)
                .put("duration", 5000).put("lastWatched", if (i == 334) "2000-02-29T12:34:56.007Z" else 0)
            val item = JSONObject().put("_id", if (i == 336) "" else id).put("state", state)
                .put("_mtime", timestamp).put("type", if (i == 338) "tv" else "series")
                .put("removed", i == 337 || i == 333).put("temp", i == 333)
                .put("behaviorHints", JSONObject().put("isLive", i == 339))
            lib.put(item)
        }
        val chosen = StremioCloud.latestIds(meta)
        check(chosen.length() == 60)
        for (i in 0..59)
            check(chosen.getString(i) == "tt:" + (338 - (i / 2) * 2 + (i and 1)))
        val items = StremioCloud.selectItems(lib, 5)
        check(items.size == 5)
        val ids = intArrayOf(334, 332, 333, 330, 331)
        for (i in items.indices) {
            val item = items.get(i)
            check(item.contentId == "tt:" + ids[i] && item.season == 2 && item.episode == ids[i])
            check(item.duration == 5000L && item.upNext == (i == 0) && item.position == (if (i == 0) 0 else 4000).toLong())
            check(item.lastWatched == (if (i == 0) StremioCloud.timeFallback("2000-02-29T12:34:56.007Z") else ids[i].toLong() / 2))
        }
        check(StremioCloud.selectItems(lib, 0).isEmpty())
        check(StremioCloud.selectItems(JSONArray(), 5).isEmpty())
        println("Library 340 items, top 60 and 5 passed native=" + NativeCore.READY)
    }
}
