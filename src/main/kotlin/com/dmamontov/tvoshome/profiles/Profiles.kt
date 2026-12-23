// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.widget.ImageView
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayList

/**
 * Home profiles (like Apple TV's "Who's watching?"). Each profile keeps its own home layout
 * (order, hidden apps), background, top-shelf tab and Continue Watching list. No lock.
 * The first profile ("p1") uses the original storage, so nothing is lost when profiles are added.
 */
object Profiles {

    /** At most three profiles. */
    const val MAX: Int = 3

    /** Avatar emoji; each profile's must be unique. */
    val EMOJIS: Array<String> = arrayOf<String>("\uD83D\uDE00", "\uD83D\uDE0E", "\uD83E\uDD20", "\uD83E\uDD73", "\uD83E\uDD8A", "\uD83D\uDC3C", "\uD83D\uDC2F", "\uD83E\uDD81", "\uD83D\uDC38", "\uD83D\uDC35", "\uD83D\uDC28", "\uD83E\uDD84", "\uD83D\uDC36", "\uD83D\uDC31", "\uD83D\uDC3B", "\uD83D\uDC30", "\uD83D\uDC7B", "\uD83E\uDD16", "\uD83D\uDC7D", "\uD83C\uDF83")
    private val PALETTE: String? = palette()

    /** Pastel avatar discs (Apple's profile bubbles), with darker initials. {background, text} */
    val COLORS: Array<IntArray> = arrayOf<IntArray>(
        intArrayOf(-0x56270b, -0xe0a57e), // sky
        intArrayOf(-0x74631, -0x75d5af), // pink
        intArrayOf(-0x4b173e, -0xe194c6), // mint
        intArrayOf(-0x91a66, -0x85a5f9), // lemon
        intArrayOf(-0x2c3b09, -0xb4d167), // lavender
        intArrayOf(-0x3058, -0x75baee), // peach
        intArrayOf(-0x26231d, -0xc5c2bb)
    ) // silver
    val COLOR_NAMES: Array<String> = arrayOf<String>("Sky", "Pink", "Mint", "Lemon", "Lavender", "Peach", "Silver")

    @Volatile private var lastSelection: Selection? = null

    class Profile {
        var id: String? = null
        var name: String? = null
        var emoji: String? = ""
        var color: Int = 0
    }

    private fun palette(): String? {
        val symbols = StringBuilder(2 * EMOJIS.size)
        for (emoji in EMOJIS) {
            if (emoji.length != 2) return null
            symbols.append(emoji)
        }
        return symbols.toString()
    }

    /** Emoji not used by any profile other than `exceptId`. */
    fun freeEmojis(c: Context, exceptId: String?): List<String> {
        val people = list(c)
        val out = ArrayList<String>(EMOJIS.size)
        for (e in EMOJIS) if (available(people, exceptId, e)) out.add(e)
        return out
    }

    private fun available(people: List<Profile>, exceptId: String?, symbol: String): Boolean {
        for (i in people.indices) {
            val p = people.get(i)
            if (p.id != exceptId && symbol == p.emoji) return false
        }
        return true
    }

    fun store(c: Context): SharedPreferences {
        return c.getSharedPreferences("profiles", Context.MODE_PRIVATE)
    }

    fun list(c: Context): MutableList<Profile> {
        val prefs = store(c)
        val json = prefs.getString("list", "[]")
        return list(prefs, json, "", null)
    }

    // Each row has id, name and emoji. Metadata holds the selected index,
    // whether repairs need saving, and each profile's original color.
    @JvmStatic private external fun read0(json: String?, current: String, palette: String?, info: IntArray?): Array<String>?

    @JvmStatic private external fun initials0(name: String?): String?

    @JvmStatic external fun write0(fields: Array<out String?>, colors: IntArray?): String?

    fun read(json: String?, current: String, info: IntArray?): Array<String>? {
        return if (NativeCore.READY && PALETTE != null) read0(json, current, PALETTE, info) else null
    }

    fun list(prefs: SharedPreferences?, json: String?, current: String?, info: IntArray?): MutableList<Profile> {
        var info = info
        if (NativeCore.READY) {
            if (info == null) info = IntArray(2 + MAX)
            val data = read(json!!, current!!, info)
            if (data != null) {
                val out = ArrayList<Profile>(MAX)
                var i = 0
                while (i < data.size) {
                    val p = Profile()
                    p.id = data[i]
                    p.name = data[i + 1]
                    p.emoji = data[i + 2]
                    p.color = info[2 + i / 3]
                    out.add(p)
                    i += 3
                }
                if (info[1] != 0) save(prefs, out)
                return out
            }
        }
        val out = listFallback(prefs, json!!)
        if (info != null) {
            info[0] = 0
            for (i in out.indices) {
                if (current == out.get(i).id) {
                    info[0] = i
                    break
                }
            }
        }
        return out
    }

    fun listFallback(prefs: SharedPreferences?, json: String): MutableList<Profile> {
        val out = ArrayList<Profile>(MAX)
        try {
            val a = JSONArray(json)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val p = Profile()
                p.id = o.getString("id")
                p.name = o.getString("name")
                p.color = o.optInt("color", 0)
                p.emoji = o.optString("emoji", "")
                out.add(p)
            }
        } catch (ignored: Exception) {}

        if (out.isEmpty()) {
            val p1 = Profile()
            p1.id = "p1"
            p1.name = "Person 1"
            p1.color = 0
            out.add(p1)
        }
        var fixed = false
        val used = java.util.HashSet<String>()
        for (p in out) {
            if (p.emoji.isNullOrEmpty() || used.contains(p.emoji)) {
                for (e in EMOJIS) {
                    if (!used.contains(e) && !emojiTakenLater(out, p, e)) {
                        p.emoji = e
                        fixed = true
                        break
                    }
                }
            }
            p.emoji?.let { used.add(it) }
        }
        if (fixed || json.isEmpty()) save(prefs, out)
        return out
    }

    private fun emojiTakenLater(ps: List<Profile>, self: Profile, e: String): Boolean {
        var after = false
        for (p in ps) {
            if (p == self) {
                after = true
                continue
            }
            if (after && e == p.emoji) return true
        }
        return false
    }

    fun save(c: Context, ps: List<Profile>) {
        save(store(c), ps)
    }

    private fun save(prefs: SharedPreferences?, ps: List<Profile>) {
        if (prefs == null) return
        prefs.edit().putString("list", encode(ps)).apply()
    }

    fun encode(ps: List<Profile>): String? {
        if (NativeCore.READY && ps.size <= MAX) {
            val fields = arrayOfNulls<String>(ps.size * 3)
            val colors = IntArray(ps.size)
            for (i in colors.indices) {
                val profile = ps.get(i)
                if (profile == null) return encodeFallback(ps)
                fields[3 * i] = profile.id
                fields[3 * i + 1] = profile.name
                fields[3 * i + 2] = profile.emoji
                colors[i] = profile.color
            }
            val result = write0(fields, colors)
            if (result != null) return result
        }
        return encodeFallback(ps)
    }

    fun encodeFallback(ps: List<Profile>): String {
        val a = JSONArray()
        try {
            for (p in ps) {
                a.put(JSONObject().put("id", p.id).put("name", p.name).put("color", p.color).put("emoji", p.emoji))
            }
        } catch (ignored: Exception) {}

        return a.toString()
    }

    fun current(c: Context): Profile {
        return selection(c).copy()
    }

    // Cache immutable values only. Editors receive a detached mutable copy.
    // Both preferences must match after edits, switches and restored backups.
    class Selection(val requested: String?, val json: String?, selected: Profile, val count: Int) {
        val id: String?
        val home: String
        val history: String
        val dismissed: String
        val name: String?
        val emoji: String
        val color: Int

        init {
            id = selected.id
            name = selected.name
            emoji = selected.emoji.orEmpty()
            color = selected.color
            home = prefsName(id)
            history = continueFile(id)
            dismissed = "keys_" + id!!
        }

        fun copy(): Profile {
            val p = Profile()
            p.id = id
            p.name = name
            p.emoji = emoji
            p.color = color
            return p
        }
    }

    fun selection(prefs: SharedPreferences): Selection {
        val id = prefs.getString("current", "p1")
        val json = prefs.getString("list", "[]")
        val last = lastSelection
        if (last != null && id == last.requested && json == last.json) return last
        val info = IntArray(2 + MAX)
        val people = list(prefs, json, id, info)
        val selected = Selection(id, json, people.get(info[0]), people.size)
        lastSelection = selected
        return selected
    }

    fun selection(c: Context): Selection {
        return selection(store(c))
    }

    fun setCurrent(c: Context, id: String?) {
        if (id != store(c).getString("current", "p1")) RecentCapture.stopSession()
        store(c).edit().putString("current", id).apply()
    }

    fun add(c: Context, name: String): Profile? {
        val ps = list(c)
        if (ps.size >= MAX) return null
        var n = 1
        for (p in ps) {
            try {
                n = Math.max(n, Integer.parseInt(p.id!!.substring(1)) + 1)
            } catch (ignored: NumberFormatException) {}
        }
        val p = Profile()
        p.id = "p" + n
        p.name = name
        p.color = ps.size % COLORS.size
        for (e in EMOJIS) {
            if (available(ps, null, e)) {
                p.emoji = e
                break
            }
        }
        ps.add(p)
        save(c, ps)
        return p
    }

    fun update(c: Context, changed: Profile) {
        val ps = list(c)
        for (p in ps) {
            if (p.id == changed.id) {
                p.name = changed.name
                p.color = changed.color
                p.emoji = changed.emoji
            }
        }
        save(c, ps)
    }

    /** Removes a profile and its layout and Continue Watching data (never the last profile). */
    fun delete(c: Context, id: String?) {
        val ps = list(c)
        if (ps.size <= 1) return
        val keep = ArrayList<Profile>()
        for (p in ps) if (p.id != id) keep.add(p)
        save(c, keep)
        c.getSharedPreferences(prefsName(id), Context.MODE_PRIVATE).edit().clear().apply()
        java.io.File(c.getFilesDir(), continueFile(id)).delete()
        if (current(c).id == id || store(c).getString("current", "p1") == id) setCurrent(c, keep.get(0).id)
    }

    fun askOnWake(c: Context): Boolean {
        return store(c).getBoolean("ask_on_wake", false)
    }

    fun setAskOnWake(c: Context, on: Boolean) {
        store(c).edit().putBoolean("ask_on_wake", on).apply()
    }

    fun prefsName(id: String?): String {
        return if (id == "p1") "home" else "home_" + id!!
    }

    fun continueFile(id: String?): String {
        return if (id == "p1") "continue.json" else "continue_" + id + ".json"
    }

    /** Layout/background preferences of the current profile. */
    fun homePrefs(c: Context): SharedPreferences {
        return c.getSharedPreferences(selection(c).home, Context.MODE_PRIVATE)
    }

    fun initials(name: String?): String {
        val letters = if (NativeCore.READY) initials0(name) else null
        if (letters != null) return letters.uppercase()
        return initialsFallback(name)
    }

    fun initialsFallback(name: String?): String {
        val parts = name!!.trim({ it <= ' ' }).split(("\\s+").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
        val sb = StringBuilder()
        for (p in parts) {
            if (!p.isEmpty() && sb.length < 2) sb.appendCodePoint(p.codePointAt(0))
        }
        return if (sb.length == 0) "?" else sb.toString().uppercase()
    }

    // Only the view owns its bitmap. Switching to the controls glyph clears
    // the tag. A restored list or a profile edit creates a new Selection.
    fun showAvatar(view: ImageView, selected: Selection?, size: Int) {
        if ((
            view.getTag() === selected && !selected!!.emoji.isEmpty() && view.getDrawable() != null &&
                view.getDrawable().getIntrinsicWidth() == size
            )
        )
            return
        view.setImageBitmap(avatar(view.getContext(), selected!!.name, selected.emoji, selected.color, size))
        view.setTag(selected)
    }

    /** Profile bubble: pastel disc with the profile's emoji (initials as a fallback). */
    fun avatar(c: Context, p: Profile, size: Int): Bitmap {
        return avatar(c, p.name, p.emoji.orEmpty(), p.color, size)
    }

    private fun avatar(c: Context, name: String?, emoji: String, color: Int, size: Int): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val g = COLORS[Math.max(0, Math.min(COLORS.size - 1, color))]
        val r = size / 2f
        paint.setColor(g[0])
        cv.drawCircle(r, r, r, paint)
        paint.setShader(
            android.graphics.LinearGradient(
                0f,
                0f,
                size * 0.23f,
                size.toFloat(),
                0x40FFFFFF,
                0x22000000,
                android.graphics.Shader.TileMode.CLAMP
            )
        )
        cv.drawCircle(r, r, r, paint)
        paint.setShader(null)
        paint.setColor(g[1])
        paint.setTextAlign(Paint.Align.CENTER)
        val t: String
        if (!emoji.isEmpty()) {
            t = emoji
            paint.setTypeface(android.graphics.Typeface.DEFAULT)
            paint.setTextSize(size * 0.56f)
        } else {
            t = initials(name)
            paint.setTypeface(Ui.font(c, "semibold"))
            paint.setTextSize(size * (if (t.length > 1) 0.45f else 0.51f))
        }
        val fm = paint.getFontMetrics()
        cv.drawText(t, r, r - (fm.ascent + fm.descent) / 2f, paint)
        return b
    }
}
