package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.WatchCloud.Profile
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayList

/** An account's profile buttons and the text for Nuvio's existing profiles_cache preference. */
class CloudProfiles {
    val rows: MutableList<Profile> = ArrayList<Profile>(WatchCloud.MAX_CACHED_PROFILES)
    var encoded: String? = null

    external fun read0(text: String, saved: Boolean): String?

    private fun append(index: Int, label: String?) {
        val row = Profile()
        row.index = index
        row.name = if (label == null) "" else label
        rows.add(row)
    }

    companion object {

        @Throws(Exception::class)
        fun response(text: String): CloudProfiles {
            val profiles = CloudProfiles()
            if (NativeCore.READY) {
                profiles.encoded = profiles.read0(text, false)
                if (profiles.encoded != null) return profiles
                profiles.rows.clear()
            }
            val a = JSONArray(text)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i)
                if (o == null) continue
                val index = o.optInt("profile_index", -1)
                if (index < 1 || index > WatchCloud.MAX_CACHED_PROFILES) continue
                profiles.append(index, if (o.isNull("name")) "" else o.optString("name", "").trim({ it <= ' ' }))
            }
            profiles.rows.sortWith({ a1, a2 -> Integer.compare(a1.index, a2.index) })
            val cache = JSONArray()
            for (row in profiles.rows) cache.put(JSONObject().put("i", row.index).put("n", row.name))
            profiles.encoded = cache.toString()
            return profiles
        }

        fun cached(text: String): List<Profile> {
            val profiles = CloudProfiles()
            if (NativeCore.READY) {
                if (profiles.read0(text, true) != null) return profiles.rows
                profiles.rows.clear()
            }
            // Retain the valid prefix on older, partially populated cache entries.
            try {
                val a = JSONArray(text)
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    profiles.append(o.getInt("i"), o.optString("n", ""))
                }
            } catch (ignored: Exception) {}

            return profiles.rows
        }
    }
}
