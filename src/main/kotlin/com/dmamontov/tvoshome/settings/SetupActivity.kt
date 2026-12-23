// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.ArrayList

/**
 * First-time setup, in the style of Apple TV's own setup: one question per page, a large title
 * and a short line of help at the top, choices as a centred list (white when focused), OK moves
 * on and Back goes back. Pages: Welcome (in many languages), your profile, look, top shelf, weather, presentation,
 * home screen & permissions, done. Shown once; Settings \u2192 Home \u2192 Run Setup Again repeats it.
 */
class SetupActivity : Activity() {

    lateinit var root: FrameLayout
    lateinit var backdrop: ImageView
    lateinit var page: LinearLayout
    var skipBtn: TextView? = null
    var index: Int = 0
    var lookSubStep: Int = 0 // 0 = choose appearance, 1 = choose scenes, 2 = choose classic background
    val handler: Handler = Handler(Looper.getMainLooper())

    val steps: MutableList<Step> = ArrayList<Step>()

    internal var guide: PermissionGuide? = null

    internal fun showGuide(topic: String = PermissionGuide.ALL, done: () -> Unit) {
        skipBtn?.visibility = View.GONE
        guide = PermissionGuide(this, topic, { guide = null; done() })
        guide!!.render()
    }

    internal var optimizer: OptimizerFlow? = null

    var permMode: Int = 0 // 0 = Choose Usage Mode (3 modes), 1 = Easy ADB Directions, 2 = Manual Setup

    fun interface Step {
        fun build()
    }

    protected override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Clicks.init(this)
        root = FrameLayout(this)
        root.setBackgroundColor(-0x1000000)
        backdrop = ImageView(this)
        backdrop.setScaleType(ImageView.ScaleType.CENTER_CROP)
        backdrop.setAlpha(0f)
        root.addView(backdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val dim = View(this)
        dim.setBackground(GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(-0x66f7f4eb, -0x7af7f3ea, -0x34f9f7ed)))
        root.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        page = LinearLayout(this)
        page.setOrientation(LinearLayout.VERTICAL)
        page.setGravity(Gravity.CENTER_HORIZONTAL)
        page.setClipChildren(true)
        page.setClipToPadding(true)
        val plp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        page.setPadding(0, u(36f), 0, u(22f))
        root.addView(page, plp)

        // Top-right "Skip Setup" pill button on the first setup screen (language selection)
        skipBtn = TextView(this)
        skipBtn!!.setId(View.generateViewId())
        skipBtn!!.setText(tr("Skip Setup", "Kurulumu Atla") + "  \u203a")
        skipBtn!!.setTextColor(Color.WHITE)
        skipBtn!!.setTypeface(Ui.font(this, "medium"))
        Ui.textSize(skipBtn, 14f)
        skipBtn!!.setGravity(Gravity.CENTER)
        skipBtn!!.setFocusable(true)
        skipBtn!!.setClickable(true)
        skipBtn!!.setPadding(u(18f), u(9f), u(18f), u(9f))
        val skipBg = GradientDrawable()
        skipBg.setCornerRadius(u(999f).toFloat())
        skipBg.setColor(0x2EFFFFFF)
        skipBg.setStroke(Math.max(1, u(1f)), 0x40FFFFFF)
        skipBtn!!.setBackground(skipBg)
        skipBtn!!.setOnFocusChangeListener({ v, has ->
            skipBg.setColor(if (has) Ui.FOCUS else 0x2EFFFFFF)
            skipBg.setStroke(Math.max(1, u(1f)), if (has) Color.WHITE else 0x40FFFFFF)
            skipBtn!!.setTextColor(if (has) Ui.INK else Color.WHITE)
            v.animate().scaleX(if (has) 1.06f else 1f).scaleY(if (has) 1.06f else 1f).setDuration(180).start()
        })
        skipBtn!!.setOnClickListener({ v ->
            Scenes.setClock24h(this, I18n.isDefault24hForLang(I18n.getLang(this)))
            getSharedPreferences("setup", android.content.Context.MODE_PRIVATE).edit().putBoolean(K_DONE, true).putInt("cur_step", 0).apply()
            startActivity(MainActivity.homeIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        })
        val skipLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        )
        skipLp.topMargin = u(ControlPanelOverlay.PANEL_TOP.toFloat())
        skipLp.rightMargin = u(ControlPanelOverlay.PANEL_END.toFloat())
        root.addView(skipBtn, skipLp)

        setContentView(root)

        steps.add(Step({ this.hello() }))
        steps.add(Step({ this.profile() }))
        steps.add(Step({ this.look() }))
        steps.add(Step({ this.weather() }))
        steps.add(Step({ this.presentation() }))
        steps.add(Step({ this.homeAndPermissions() }))
        steps.add(Step({ this.defaultHomeSetup() }))
        steps.add(Step({ this.buttonMapperSetup() }))
        steps.add(Step({ this.finish_() }))
        if (getIntent().getBooleanExtra("skip", false)) { // adb: --ez skip true marks setup as done
            getSharedPreferences("setup", android.content.Context.MODE_PRIVATE).edit().putBoolean(K_DONE, true).putInt("cur_step", 0).apply()
            finish()
            return
        }
        val initLang = getIntent().getStringExtra("lang")
        if (initLang != null && !initLang.isEmpty()) {
            I18n.setLang(this, initLang)
        }
        val prefs = getSharedPreferences("setup", MODE_PRIVATE)
        intent.getStringExtra(PermissionGuide.EXTRA)?.let { topic ->
            setBackdrop("scenes")
            showGuide(topic) { finish() }
            return
        }
        val savedStep = prefs.getInt("cur_step", 0)
        val explicit = intent.hasExtra("step")
        val tool = intent.getBooleanExtra("optimize",false)
        val resumeDetailed = prefs.getString("setup_route",null) == "detailed" || savedStep > 0
        if (tool || (!explicit && !done(this) && !resumeDetailed)) {
            optimizer = OptimizerFlow(this,tool)
            optimizer!!.start(intent.getBooleanExtra("history",false))
            return
        }
        show(intent.getIntExtra("step", names.indexOf(prefs.getString("step_name",null)).takeIf { it >= 0 } ?: savedStep), 0) // adb: --ei step N opens a page directly
    }

    protected override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (optimizer != null || guide != null) return
        val lang = intent.getStringExtra("lang")
        if (lang != null && !lang.isEmpty()) {
            I18n.setLang(this, lang)
        }
        val savedStep = getSharedPreferences("setup", android.content.Context.MODE_PRIVATE).getInt("cur_step", index)
        val target = intent.getIntExtra("step", savedStep)
        if (target != index || (lang != null && !lang.isEmpty())) {
            show(target, 0)
        } else if (index == 5 || index == 6 || index == 7) {
            show(index, 0)
        }
    }

    fun u(v: Float): Int {
        return Ui.px(this, v)
    }

    // ---------------------------------------------------------------- navigation

    fun show(i: Int, dir: Int) {
        handler.removeCallbacksAndMessages(null)
        if (i != 2) lookSubStep = 0
        index = Math.max(0, Math.min(i, steps.size - 1))
        getSharedPreferences("setup", MODE_PRIVATE).edit().putInt("cur_step", index)
            .putString("setup_route","detailed").putString("step_name",names[index]).apply()
        if (skipBtn != null) {
            skipBtn!!.setText(tr("Skip Setup", "Kurulumu Atla") + "  \u203a")
            skipBtn!!.setVisibility(if (index == 0) View.VISIBLE else View.GONE)
        }
        page.animate().cancel()
        page.removeAllViews()
        steps.get(index).build()
        // New page: slide and fade. Same page re-drawn after a switch: a quick fade only.
        page.setAlpha(if (dir == 0) 0.6f else 0f)
        page.setTranslationX((u(30f) * dir).toFloat())
        page.animate().alpha(1f).translationX(0f).setDuration((if (dir == 0) 120 else 320).toLong()).start()
    }

    fun next() {
        show(index + 1, 1)
    }

    public override fun onBackPressed() {
        guide?.let { it.back(); return }
        if (optimizer?.back() == true) return
        if (index == 2 && lookSubStep != 0) {
            lookSubStep = 0
            show(2, -1)
            return
        }
        if (index == 5 && permMode != 0) {
            permMode = 0
            show(5, -1)
            return
        }
        if (index > 0) show(index - 1, -1)
        // The first page has nowhere to go back to: setup stays until it is finished.
    }

    public override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        guide?.let { it.resume(); return }
        if (index == 5 || index == 6) show(index, 0) // refresh the ticks
    }

    protected override fun onResume() {
        super.onResume()
        guide?.let { it.resume(); return }
        optimizer?.let { it.resume(); return }
        if (index == 5 || index == 6 || index == 7) show(index, 0)
    }

    // ---------------------------------------------------------------- building blocks

    fun title(s: String): TextView {
        val t = TextView(this)
        t.setText(s)
        t.setTextColor(Color.WHITE)
        t.setTypeface(Ui.font(this, "display"))
        t.setLetterSpacing(-0.02f)
        Ui.textSize(t, 34f)
        t.setGravity(Gravity.CENTER)
        page.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return t
    }

    fun subtitle(s: String): TextView {
        val t = TextView(this)
        t.setText(s)
        t.setTextColor(Ui.SECONDARY)
        t.setTypeface(Ui.font(this, "regular"))
        Ui.textSize(t, 15f)
        t.setGravity(Gravity.CENTER)
        t.setLineSpacing(0f, 1.15f)
        val lp = LinearLayout.LayoutParams(u(520f), ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = u(10f)
        lp.bottomMargin = u(26f)
        page.addView(t, lp)
        return t
    }

    fun list(): LinearLayout {
        val l = LinearLayout(this)
        l.setOrientation(LinearLayout.VERTICAL)
        l.setClipChildren(false)
        l.setClipToPadding(false)
        l.setPadding(u(22f), u(6f), u(22f), u(6f))
        if (page.findViewWithTag<View>("list") == null) l.setTag("list")
        page.addView(l, LinearLayout.LayoutParams(u(484f), ViewGroup.LayoutParams.WRAP_CONTENT))
        return l
    }

    fun scrollableList(): LinearLayout {
        val sv = android.widget.ScrollView(this)
        sv.setVerticalScrollBarEnabled(false)
        sv.setClipChildren(true)
        sv.setClipToPadding(true)
        sv.setTag("scroll_container")
        val l = LinearLayout(this)
        l.setOrientation(LinearLayout.VERTICAL)
        l.setClipChildren(false)
        l.setClipToPadding(false)
        l.setPadding(u(22f), u(6f), u(22f), u(6f))
        if (page.findViewWithTag<View>("list") == null) l.setTag("list")
        sv.addView(l, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val svLp = LinearLayout.LayoutParams(u(484f), 0, 1f)
        page.addView(sv, svLp)
        return l
    }

    /** A choice row: title, optional detail and a tick; white with dark text when focused. */
    fun option(list: LinearLayout, label: String, detail: String?, checked: Boolean, action: Runnable): View {
        val r = LinearLayout(this)
        r.setOrientation(LinearLayout.HORIZONTAL)
        r.setGravity(Gravity.CENTER_VERTICAL)
        r.setFocusable(true)
        r.setClickable(true)
        r.setPadding(u(16f), u(8f), u(16f), u(8f))
        val bg = GradientDrawable()
        bg.setCornerRadius(u(26f).toFloat())
        bg.setColor(Ui.ROW)
        r.setBackground(bg)
        val texts = LinearLayout(this)
        texts.setOrientation(LinearLayout.VERTICAL)
        val l = TextView(this)
        l.setText(label)
        l.setTextColor(Color.WHITE)
        Ui.type(l, "medium", 16f)
        l.setIncludeFontPadding(false)
        l.setMaxLines(2)
        l.setEllipsize(TextUtils.TruncateAt.END)
        texts.addView(l)
        var d: TextView? = null
        if (detail != null && !detail.isEmpty()) {
            d = TextView(this)
            d.setText(detail)
            d.setTextColor(Ui.SECONDARY)
            Ui.type(d, "regular", 12.5f)
            d.setIncludeFontPadding(false)
            d.setMaxLines(2)
            d.setEllipsize(TextUtils.TruncateAt.END)
            val dlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dlp.topMargin = u(2f)
            texts.addView(d, dlp)
        }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val tick = TextView(this)
        tick.setText(if (checked) "\u2713" else "")
        tick.setTextColor(-0xcf2ea8)
        tick.setTypeface(Ui.font(this, "semibold"))
        Ui.textSize(tick, 17f)
        val tickLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        tickLp.leftMargin = u(10f)
        r.addView(tick, tickLp)
        val dRef = d
        r.setOnFocusChangeListener({ v, has ->
            bg.setColor(if (has) Ui.FOCUS else Ui.ROW)
            l.setTextColor(if (has) Ui.INK else Color.WHITE)
            if (dRef != null) dRef.setTextColor(if (has) -0x66eeeeec else Ui.SECONDARY)
            tick.setTextColor(if (has) -0xe161b8 else -0xcf2ea8)
            v.animate().scaleX(if (has) 1.04f else 1f).scaleY(if (has) 1.04f else 1f).setDuration(180).start()
        })
        r.setOnClickListener({ v -> action.run() })
        r.setMinimumHeight(if (d == null) u(46f) else u(56f))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = u(8f)
        list.addView(r, lp)
        if (list.getChildCount() == 1 && "list" == list.getTag()) r.requestFocus()
        return r
    }

    fun dots() {
        val d = LinearLayout(this)
        d.setOrientation(LinearLayout.HORIZONTAL)
        for (i in 1 until steps.size - 1) {
            val dot = View(this)
            val g = GradientDrawable()
            g.setShape(GradientDrawable.OVAL)
            g.setColor(if (i == index) Color.WHITE else 0x59FFFFFF)
            dot.setBackground(g)
            val lp = LinearLayout.LayoutParams(u(6f), u(6f))
            lp.rightMargin = u(4f)
            lp.leftMargin = lp.rightMargin
            d.addView(dot, lp)
        }
        if (page.findViewWithTag<View>("scroll_container") == null) {
            val spacer = View(this)
            page.addView(spacer, LinearLayout.LayoutParams(1, 0, 1f))
        }
        val dlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dlp.topMargin = u(12f)
        page.addView(d, dlp)
    }

    fun setBackdrop(style: String?) {
        var b: Bitmap? = null
        val width = if (Scenes.compactBitmaps) 960 else 1280
        val height = if (Scenes.compactBitmaps) 540 else 720
        if ("scenes" == style) {
            b = Scenes.loadAssetBitmap(this, "backgrounds/scene-night.jpg", width, height)
        } else if (style != null && style.startsWith("scene_asset:")) {
            b = Scenes.loadAssetBitmap(this, style.substring(12), width, height)
        } else if (style != null && style.startsWith("photo:")) {
            b = Scenes.loadAssetBitmap(this, "backgrounds/" + style.substring(6), width, height)
        }
        if (b == null) {
            b = MainActivity.makeWallpaperBase(if (style != null) style else "aurora")
        }
        backdrop.setImageDrawable(BitmapDrawable(getResources(), b))
        backdrop.animate().alpha(1f).setDuration(300).start()
    }

    // ---------------------------------------------------------------- pages

    fun tr(en: String, trStr: String): String {
        return I18n.s(this, en, trStr)
    }

    /** Welcome, then Get Started. */
    fun hello() {
        backdrop.animate().alpha(0f).setDuration(300).start()
        val hi = title(tr("Welcome", "Ho\u015f Geldiniz"))
        Ui.textSize(hi, 52f)
        hi.setAlpha(0f)
        hi.setTranslationY(u(12f).toFloat())
        hi.animate().alpha(1f).translationY(0f).setDuration(700).start()
        // "Welcome" in Turkish, English, Swedish, Indian and world languages, fading from one to the next.
        val words = arrayOf<String>("Welcome", "Ho\u015f Geldiniz", "V\u00e4lkommen", "\u0938\u094d\u0935\u093e\u0917\u0924 \u0939\u0948", "\u09b8\u09cd\u09ac\u09be\u0997\u09a4\u09ae", "\u0bb5\u0bb0\u0bb5\u0bc7\u0bb1\u0bcd\u0b95\u0bbf\u0bb1\u0bcb\u0bae\u0bcd", "\u0c38\u0c4d\u0c35\u0c3e\u0c17\u0c24\u0c02", "Bienvenue", "Bienvenido", "Willkommen", "\u3088\u3046\u3053\u305d", "Benvenuto", "Bem-vindo", "\u6b22\u8fce")
        val k = intArrayOf(if (I18n.isTr(this)) 1 else 0)
        val cycle = arrayOfNulls<Runnable>(1)
        cycle[0] = {
            k[0] = (k[0] + 1) % words.size
            hi.animate().alpha(0f).setDuration(350).withEndAction({
                hi.setText(words[k[0]])
                hi.animate().alpha(1f).setDuration(450).start()
            }).start()
            handler.postDelayed(cycle[0]!!, 2200)
        }
        handler.postDelayed(cycle[0]!!, 2400)
        val s = subtitle(tr("Let\u2019s set up tvOS Home.", "tvOS Home\u2019\u0131 kural\u0131m."))
        Ui.textSize(s, 16f)
        (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(16f)
        val l = scrollableList()
        val curLang = I18n.getLang(this)
        val startRow = option(l, tr("Get Started", "Ba\u015fla"), null, false, {
            Scenes.setClock24h(this, I18n.isDefault24hForLang(I18n.getLang(this)))
            next()
        })
        if (skipBtn != null) {
            startRow.setId(View.generateViewId())
            startRow.setNextFocusUpId(skipBtn!!.getId())
            startRow.setNextFocusRightId(skipBtn!!.getId())
            skipBtn!!.setNextFocusDownId(startRow.getId())
            skipBtn!!.setNextFocusLeftId(startRow.getId())
        }
        for (i in I18n.LANGUAGES.indices) {
            val rowIdx = i + 1
            val code = I18n.LANGUAGES[i][0]
            val title = I18n.LANGUAGES[i][1]
            val sub = I18n.LANGUAGES[i][2]
            val langRow = option(l, title, sub, code == curLang, {
                I18n.setLang(this, code)
                show(0, 0)
                focusRow(rowIdx)
            })
            if (skipBtn != null) {
                langRow.setNextFocusRightId(skipBtn!!.getId())
            }
        }
        val by = TextView(this)
        by.setText("dmamontov")
        by.setTextColor(-0x7f000001)
        by.setTypeface(Ui.font(this, "regular"))
        Ui.textSize(by, 13f)
        by.setGravity(Gravity.CENTER)
        val byLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        byLp.topMargin = u(12f)
        page.addView(by, byLp)
    }

    fun profile() {
        title(tr("Create Your Profile", "Profilinizi Olu\u015fturun"))
        subtitle(
            tr(
                "Your name and an avatar. Each profile keeps its own apps, background and Home Screen. Up to three people can have one.",
                "Ad\u0131n\u0131z ve bir avatar. Her profil kendi uygulamalar\u0131n\u0131, arka plan\u0131n\u0131 ve Ana Ekran\u0131n\u0131 saklar. En fazla \u00fc\u00e7 ki\u015fi kullanabilir."
            )
        )
        val p = Profiles.current(this)
        val l = list()
        val nameRow = option(l, tr("Name", "Ad"), I18n.profileName(this, p.name), false, {
            val `in` = EditText(this)
            `in`.setSingleLine(true)
            `in`.setText(p.name)
            `in`.setSelection(`in`.getText().length)
            val pad = u(14f)
            val box = FrameLayout(this)
            box.setPadding(pad, pad / 2, pad, 0)
            box.addView(`in`)
            val dlg = TvDialog(this)
                .setTitle(tr("Your name", "Ad\u0131n\u0131z")).setView(box)
                .setPositiveButton(tr("OK", "Tamam"), { d, w ->
                    val n = `in`.getText().toString().trim({ it <= ' ' })
                    if (!n.isEmpty()) {
                        p.name = n
                        Profiles.update(this, p)
                    }
                    show(index, 0)
                }).setNegativeButton(tr("Cancel", "\u0130ptal"), null).show()
            Ui.setupDialogEditText(`in`, dlg)
            `in`.requestFocus()
        })
        val nameId = View.generateViewId()
        nameRow.setId(nameId)

        // Avatar: a row of emoji, the current one ringed.
        val row = LinearLayout(this)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setGravity(Gravity.CENTER)
        row.setClipChildren(false)
        val choices = ArrayList<String>(Profiles.freeEmojis(this, p.id))
        p.emoji?.let { if (!choices.contains(it)) choices.add(0, it) }
        val count = Math.min(8, choices.size)
        val emojiIds = IntArray(count)
        val emojiViews = arrayOfNulls<TextView>(count)
        val emojiBgs = arrayOfNulls<GradientDrawable>(count)
        var activeEmojiId = View.NO_ID
        for (i in 0 until count) {
            val idx = i
            val e = choices.get(i)
            val t = TextView(this)
            val eid = View.generateViewId()
            t.setId(eid)
            emojiIds[i] = eid
            emojiViews[i] = t
            if (e == p.emoji || activeEmojiId == View.NO_ID) activeEmojiId = eid
            t.setText(e)
            Ui.textSize(t, 26f)
            t.setGravity(Gravity.CENTER)
            t.setFocusable(true)
            t.setClickable(true)
            val g = GradientDrawable()
            g.setShape(GradientDrawable.OVAL)
            g.setColor(if (e == p.emoji) 0x59FFFFFF else 0x1FFFFFFF)
            emojiBgs[i] = g
            t.setBackground(g)
            t.setOnFocusChangeListener({ v, has ->
                g.setStroke(if (has) u(2f) else 0, Color.WHITE)
                v.animate().scaleX(if (has) 1.2f else 1f).scaleY(if (has) 1.2f else 1f).setDuration(160).start()
            })
            t.setOnClickListener({ v ->
                p.emoji = e
                Profiles.update(this, p)
                for (j in 0 until count) {
                    val sel = choices.get(j) == p.emoji
                    emojiBgs[j]!!.setColor(if (sel) 0x59FFFFFF else 0x1FFFFFFF)
                }
                nameRow.setNextFocusDownId(emojiIds[idx])
            })
            val lp = LinearLayout.LayoutParams(u(46f), u(46f))
            lp.rightMargin = u(5f)
            lp.leftMargin = lp.rightMargin
            row.addView(t, lp)
        }
        val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rlp.topMargin = u(6f)
        rlp.bottomMargin = u(14f)
        page.addView(row, rlp)
        val l2 = list()
        val contRow = option(l2, tr("Continue", "Devam Et"), null, false, Runnable({ this.next() }))
        val contId = View.generateViewId()
        contRow.setId(contId)

        if (activeEmojiId != View.NO_ID) {
            nameRow.setNextFocusDownId(activeEmojiId)
            contRow.setNextFocusUpId(activeEmojiId)
            for (i in 0 until count) {
                emojiViews[i]!!.setNextFocusUpId(nameId)
                emojiViews[i]!!.setNextFocusDownId(contId)
                if (i > 0) emojiViews[i]!!.setNextFocusLeftId(emojiIds[i - 1])
                if (i + 1 < count) emojiViews[i]!!.setNextFocusRightId(emojiIds[i + 1])
            }
        }
        nameRow.requestFocus()
        dots()
    }

    /** Step 1: Choose Appearance (Night scenes vs Classic). Step 2: Choose Scenes or Classic Background. */
    fun look() {
        val scenesMode = Scenes.isScenesLook(this)
        val curWall = Profiles.homePrefs(this).getString("wallpaper", "photo:tessellated-pavement.jpg")
        if (lookSubStep == 0) {
            title(tr("Appearance", "G\u00f6r\u00fcn\u00fcm"))
            val s = subtitle(
                tr(
                    "Choose how you want your Home Screen to look.",
                    "Ana Ekran\u0131n\u0131z\u0131n nas\u0131l g\u00f6r\u00fcnmesini istedi\u011finizi se\u00e7in."
                )
            )
            (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(16f)
            setBackdrop(if (scenesMode) "scenes" else curWall)
            val l = list()
            val scenesRow = option(
                l,
                tr("Night scenes", "Gece sahneleri"),
                tr("Rotating nature scenes with a glass clock and bottom dock", "Cam saat ve alt dock ile d\u00f6n\u00fc\u015f\u00fcml\u00fc do\u011fa sahneleri"),
                scenesMode,
                {
                    Scenes.setLook(this, Scenes.LOOK_SCENES)
                    lookSubStep = 1
                    show(index, 1)
                }
            )
            val scenesBase = scenesRow.getOnFocusChangeListener()
            scenesRow.setOnFocusChangeListener({ v, has ->
                scenesBase.onFocusChange(v, has)
                if (has) setBackdrop("scenes")
            })

            val classicRow = option(
                l,
                tr("Classic", "Klasik"),
                tr("Top shelf, 6-column app grid and custom wallpapers", "\u00dcst raf, 6 s\u00fctunlu uygulama \u0131zgaras\u0131 ve \u00f6zel duvar ka\u011f\u0131tlar\u0131"),
                !scenesMode,
                {
                    Scenes.setLook(this, Scenes.LOOK_CLASSIC)
                    lookSubStep = 2
                    show(index, 1)
                }
            )
            val classicBase = classicRow.getOnFocusChangeListener()
            classicRow.setOnFocusChangeListener({ v, has ->
                classicBase.onFocusChange(v, has)
                if (has) setBackdrop(curWall)
            })
            if (scenesMode)
                scenesRow.requestFocus()
            else
                classicRow.requestFocus()
            dots()
            return
        }

        if (lookSubStep == 1) {
            title(tr("Choose Your Scenes", "Sahnelerinizi Se\u00e7in"))
            val s = subtitle(
                tr(
                    "Choose which scenes take turns behind the glass clock.",
                    "Cam saatin arkas\u0131nda hangi sahnelerin s\u0131rayla g\u00f6r\u00fcnece\u011fini se\u00e7in."
                )
            )
            (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(16f)
            setBackdrop("scene_asset:" + Scenes.ALL[0].bgAsset)
            val l = scrollableList()
            for (i in Scenes.ALL.indices) {
                val spec = Scenes.ALL[i]
                val on = Scenes.isSceneEnabled(this, spec.id)
                val rowRef = arrayOfNulls<View>(1)
                val r = option(
                    l,
                    spec.title(this),
                    if (on) tr("Included in rotation", "D\u00f6ng\u00fcye dahil") else tr("Off", "Kapal\u0131"),
                    on,
                    {
                        if (Scenes.toggleScene(this, spec.id)) {
                            val nowOn = Scenes.isSceneEnabled(this, spec.id)
                            if (rowRef[0] is ViewGroup) {
                                val vg = rowRef[0] as ViewGroup
                                if (vg.getChildCount() >= 2) {
                                    val texts = vg.getChildAt(0)
                                    if (texts is ViewGroup && (texts as ViewGroup).getChildCount() >= 2) {
                                        val d = (texts as ViewGroup).getChildAt(1) as TextView
                                        d.setText(if (nowOn) tr("Included in rotation", "D\u00f6ng\u00fcye dahil") else tr("Off", "Kapal\u0131"))
                                    }
                                    val tick = vg.getChildAt(1)
                                    if (tick is TextView) {
                                        (tick as TextView).setText(if (nowOn) "\u2713" else "")
                                    }
                                }
                            }
                        }
                    }
                )
                rowRef[0] = r
                val base = r.getOnFocusChangeListener()
                r.setOnFocusChangeListener({ v, has ->
                    base.onFocusChange(v, has)
                    if (has) setBackdrop("scene_asset:" + spec.bgAsset)
                })
                if (i == 0) r.requestFocus()
            }
            option(l, tr("Continue", "Devam Et"), null, false, {
                lookSubStep = 0
                next()
            })
            dots()
            return
        }

        // lookSubStep == 2: Classic Backgrounds
        title(tr("Choose a Background", "Bir Arka Plan Se\u00e7in"))
        val s = subtitle(
            tr(
                "Choose a photo or ambient colour theme behind your apps.",
                "Uygulamalar\u0131n\u0131z\u0131n arkas\u0131nda bir foto\u011fraf veya ortam renk temas\u0131 se\u00e7in."
            )
        )
        (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(16f)
        setBackdrop(curWall)
        val l = scrollableList()
        for (i in MainActivity.WALL_KEYS.indices) {
            val key = MainActivity.WALL_KEYS[i]
            val name = MainActivity.wallName(this, i)
            val checked = key == curWall
            val r = option(
                l,
                name,
                if (key.startsWith("photo:")) tr("Classic photo", "Klasik foto\u011fraf") else tr("Classic look", "Klasik g\u00f6r\u00fcn\u00fcm"),
                checked,
                {
                    Scenes.setLook(this, Scenes.LOOK_CLASSIC)
                    Profiles.homePrefs(this).edit().putString("wallpaper", key).apply()
                    lookSubStep = 0
                    next()
                }
            )
            val base = r.getOnFocusChangeListener()
            r.setOnFocusChangeListener({ v, has ->
                base.onFocusChange(v, has)
                if (has) setBackdrop(key)
            })
            if (checked) r.requestFocus()
        }
        dots()
    }

    /** This profile's Home Screen: recommendations and/or news on the top shelf, as two switches. */
    fun homeContent() {
        backdrop.animate().alpha(0.5f).setDuration(300).start()
        title(tr("Your Home Screen", "Ana Ekran\u0131n\u0131z"))
        subtitle(
            tr(
                "What appears at the top of Home, behind your apps. Choose any, all or none.",
                "Uygulamalar\u0131n\u0131z\u0131n arkas\u0131nda, Ana Ekran\u0131n \u00fcst k\u0131sm\u0131nda ne g\u00f6r\u00fcnece\u011fini se\u00e7in."
            )
        )
        val recs = Suggestions.showRecs(this)
        val news = Suggestions.showNews(this)
        val l = list()
        option(
            l,
            tr("Recommendations", "\u00d6neriler"),
            tr("Popular movies and series on your streaming services", "Yay\u0131n servislerinizdeki pop\u00fcler filmler ve diziler"),
            recs,
            {
                Suggestions.setShelf(this, !recs, news)
                show(index, 0)
                focusRow(0)
            }
        )
        option(
            l,
            tr("News", "Haberler"),
            tr("Headlines from your city and the world", "\u015eehrinizden ve d\u00fcnyadan man\u015fetler"),
            news,
            {
                Suggestions.setShelf(this, recs, !news)
                show(index, 0)
                focusRow(1)
            }
        )
        val cw = Profiles.homePrefs(this).getBoolean("cw_enabled", true)
        option(
            l,
            tr("Continue Watching", "\u0130zlemeye Devam Et"),
            tr("What you were watching, mixed into the carousel", "\u0130zledi\u011finiz i\u00e7erikler ana ekranda g\u00f6sterilir"),
            cw,
            {
                Profiles.homePrefs(this).edit().putBoolean("cw_enabled", !cw).apply()
                show(index, 0)
                focusRow(2)
            }
        )
        option(l, tr("Continue", "Devam Et"), if (recs || news || cw) null else tr("Just your background for now", "\u015eimdilik yaln\u0131zca arka plan\u0131n\u0131z"), false, Runnable({ this.next() }))
        dots()
    }

    /** After re-building a page, put focus back on the row that was pressed. */
    fun focusRow(i: Int) {
        val v = page.findViewWithTag<View>("list")
        if (v is LinearLayout && i < (v as LinearLayout).getChildCount()) (v as LinearLayout).getChildAt(i).requestFocus()
    }

    fun weather() {
        title(tr("Weather", "Hava Durumu"))
        subtitle(
            tr(
                "A small weather display on Home, with a 5-day forecast.",
                "Ana Ekranda 5 g\u00fcnl\u00fck tahminle birlikte hava durumu g\u00f6r\u00fcn\u00fcm\u00fc."
            )
        )
        val l = list()
        val city = Weather.place(this)
        option(
            l,
            tr("Use My Location", "Konumumu Kullan"),
            if (city.isEmpty()) tr("Found from your internet connection", "\u0130nternet ba\u011flant\u0131n\u0131zdan bulunur") else tr("Looks like ", "Tahmini konum: ") + city,
            Weather.enabled(this) && !Weather.manual(this),
            {
                Weather.prefs(this).edit().putBoolean(Weather.K_ENABLED, true).apply()
                Weather.setPlace(this, null)
                next()
            }
        )
        option(
            l,
            tr("Choose a City\u2026", "\u015eehir Se\u00e7in\u2026"),
            if (Weather.manual(this)) Weather.place(this) else tr("Search by name", "\u0130sme g\u00f6re ara"),
            Weather.manual(this),
            Runnable({ this.searchCityDialog() })
        )
        option(l, tr("Next", "\u0130leri"), null, false, Runnable({ this.next() }))
        option(l, tr("Don't Show Weather", "Hava Durumunu G\u00f6sterme"), null, !Weather.enabled(this), {
            Weather.prefs(this).edit().putBoolean(Weather.K_ENABLED, false).apply()
            Weather.changed(this)
            next()
        })
        if (city.isEmpty())
            Weather.refresh(this, true, {
                if (index == 3) show(3, 0) // show the detected city
            })
        dots()
    }

    private fun searchCityDialog() {
        val `in` = EditText(this)
        `in`.setSingleLine(true)
        `in`.setHint(tr("City name, e.g. Istanbul", "\u015eehir ad\u0131, \u00f6rn. \u0130stanbul"))
        `in`.setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val pad = u(14f)
        val box = FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(`in`)
        val dlg = TvDialog(this)
            .setTitle(tr("Choose City", "\u015eehir Se\u00e7in"))
            .setView(box)
            .setPositiveButton(tr("Search", "Ara"), { d, w ->
                val q = `in`.getText().toString().trim({ it <= ' ' })
                if (q.isEmpty()) return@setPositiveButton
                Thread({
                    var found: List<Weather.Place>?
                    try {
                        found = Weather.search(q)
                    } catch (e: Exception) {
                        found = null
                    }

                    val res = found
                    runOnUiThread({ showCityMatches(q, res) })
                }).start()
            })
            .setNegativeButton(tr("Cancel", "\u0130ptal"), null)
            .show()
        Ui.setupDialogEditText(`in`, dlg)
        `in`.requestFocus()
    }

    private fun showCityMatches(q: String, res: List<Weather.Place>?) {
        if (isFinishing()) return
        if (res == null || res.isEmpty()) {
            android.widget.Toast.makeText(
                this,
                if (res == null)
                    tr("Couldn't search. Check the internet connection.", "Arama yap\u0131lamad\u0131. \u0130nternet ba\u011flant\u0131s\u0131n\u0131 kontrol edin.")
                else if (I18n.LANG_RU == I18n.getLang(this))
                    "По запросу «" + q + "» ничего не найдено."
                else
                    tr("No place found for \u201c" + q + "\u201d.", "\u201c" + q + "\u201d i\u00e7in konum bulunamad\u0131."),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        val names = arrayOfNulls<String>(res.size)
        for (i in names.indices) {
            val pl = res.get(i)
            names[i] = if (pl.detail!!.isEmpty()) pl.name else pl.name + "  \u00b7  " + pl.detail
        }
        TvDialog(this)
            .setTitle(tr("Matching places", "E\u015fle\u015fen konumlar"))
            .setItems(names.requireNoNulls(), { d, w ->
                val picked = res.get(w)
                Weather.prefs(this).edit().putBoolean(Weather.K_ENABLED, true).apply()
                Weather.setPlace(this, picked)
                Weather.refresh(this, true, null)
                show(index, 0)
                focusRow(2)
            })
            .setNegativeButton(tr("Cancel", "\u0130ptal"), null)
            .show()
    }

    /** Presentation is for the whole TV: switch it on and choose its options here, once. */
    fun presentation() {
        val icon = ImageView(this)
        icon.setImageBitmap(com.dmamontov.tvoshome.present.PresentIcon.banner(u(90f) * 2, u(54f) * 2))
        icon.setClipToOutline(true)
        val shape = GradientDrawable()
        shape.setCornerRadius(u(9f).toFloat())
        icon.setBackground(shape)
        val ilp = LinearLayout.LayoutParams(u(90f), u(54f))
        ilp.bottomMargin = u(10f)
        page.addView(icon, ilp)
        title(tr("Presentation", "Sunum"))
        subtitle(
            tr(
                "Images, videos and webpages sent from any phone or computer on the same Wi-Fi. For everyone on this TV.",
                "Ayn\u0131 Wi-Fi a\u011f\u0131ndaki herhangi bir telefon veya bilgisayardan g\u00f6nderilen g\u00f6rseller, videolar ve web sayfalar\u0131."
            )
        )
        val on = com.dmamontov.tvoshome.present.Presenter.enabled(this)
        val l = list()
        option(
            l,
            tr("Use Presentation", "Sunumu Kullan"),
            if (on) tr("Adds a Presentation card to Home", "Ana Ekrana bir Sunum kart\u0131 ekler") else tr("Off", "Kapal\u0131"),
            on,
            {
                com.dmamontov.tvoshome.present.Presenter.set(this, com.dmamontov.tvoshome.present.Presenter.KEY_ENABLED, !on)
                show(index, 0)
                focusRow(0)
            }
        )
        if (on) {
            val boot = com.dmamontov.tvoshome.present.Presenter.startOnBoot(this)
            val awake = com.dmamontov.tvoshome.present.Presenter.keepAwake(this)
            option(
                l,
                tr("Start with the TV", "TV ile Ba\u015flat"),
                tr("Play as soon as the TV turns on (signage)", "TV a\u00e7\u0131l\u0131r a\u00e7\u0131lmaz oynatmaya ba\u015fla (tabela modu)"),
                boot,
                {
                    com.dmamontov.tvoshome.present.Presenter.set(this, com.dmamontov.tvoshome.present.Presenter.KEY_BOOT, !boot)
                    show(index, 0)
                    focusRow(1)
                }
            )
            option(
                l,
                tr("Keep Screen Awake", "Ekran\u0131 A\u00e7\u0131k Tut"),
                tr("No screensaver or sleep while presenting", "Sunum s\u0131ras\u0131nda ekran koruyucu veya uyku yok"),
                awake,
                {
                    com.dmamontov.tvoshome.present.Presenter.set(this, com.dmamontov.tvoshome.present.Presenter.KEY_AWAKE, !awake)
                    show(index, 0)
                    focusRow(2)
                }
            )
        }
        option(l, tr("Continue", "Devam Et"), null, false, Runnable({ this.next() }))
        dots()
    }

    fun openDefaultHomeSubMenu() {
        show(6, 1)
    }

    fun homeAndPermissions() {
        if (permMode == 0) {
            title(tr("Finish Setting Up", "Kurulumu Tamamla"))
            val s = subtitle(
                tr(
                    "Select a usage mode for permissions (Button Mapper Accessibility, Continue Watching, and Wi-Fi). Pick ONE usage mode below:",
                    "İzinler için bir kullanım modu seçin (Düğme Eşleyici Erişilebilirliği, İzlemeye Devam Et ve Wi-Fi). Aşağıdan BİR kullanım modu seçin:"
                )
            )
            (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(14f)
            val l = scrollableList()
            option(l, PermissionGuide.title(this),
                if (I18n.getLang(this)==I18n.LANG_RU) "Пошагово для каждой функции" else "Step-by-step help for each feature",
                false) { showGuide { show(5, 0) } }
            option(
                l,
                tr("Mode: Secure Auto Setup & Close ADB (Recommended)", "Mod: Güvenli Otomatik Kurulum ve ADB'yi Kapat (Önerilen)"),
                tr("Grants WRITE_SECURE_SETTINGS once to self-repair Accessibility, then closes port 5555", "Erişilebilirliği korumak için bir kez WRITE_SECURE_SETTINGS verir, ardından port 5555'i kapatır"),
                false,
                {
                    LocalAdb.setAdbMode(this, LocalAdb.ADB_MODE_SECURE_CLOSE)
                    proceedToEasyAdbOrDirections()
                }
            )
            option(
                l,
                tr("Mode: Persistent ADB Setup (Keep ADB Open)", "Mod: Kalıcı ADB Kurulumu (ADB'yi Açık Tut)"),
                tr("Keeps network ADB enabled for CleanYourTV debloating (Note: leaves port 5555 open on LAN)", "CleanYourTV debloat özellikleri için ağ ADB'sini açık tutar (Not: yerel ağda port 5555 açık kalır)"),
                false,
                {
                    LocalAdb.setAdbMode(this, LocalAdb.ADB_MODE_PERSISTENT)
                    proceedToEasyAdbOrDirections()
                }
            )
            option(
                l,
                tr("Mode: Manual Setup (Without ADB)", "Mod: Manuel Kurulum (ADB Olmadan)"),
                tr("Grant permissions one by one manually through Android TV Settings", "İzinleri Android TV Ayarları üzerinden tek tek elle verin"),
                false,
                {
                    permMode = 2
                    show(5, 1)
                }
            )
            option(l, tr("Continue", "Devam Et"), null, false, Runnable({ this.next() }))
            dots()
            return
        }

        if (permMode == 1) {
            val secureClose = LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_SECURE_CLOSE
            title(tr("Enable ADB Debugging", "ADB Hata Ayıklamayı Etkinleştirin"))
            val s = subtitle(
                if (I18n.LANG_RU == I18n.getLang(this))
                    (
                    "1. В настройках откройте «Система» → «Об устройстве» и нажмите на номер сборки семь раз.\n" +
                        "2. В параметрах разработчика включите отладку по USB или по сети.\n" +
                        "3. Вернитесь сюда и выдайте разрешения. " +
                        (if (secureClose) "После запроса на отключение проверьте состояние ADB." else "ADB останется включённым.")
                    )
                else
                    tr(
                        (
                            "1. Open TV Settings \u2192 System \u2192 About and click Build 7 times to unlock Developer Options.\n" +
                                "2. Open Settings \u2192 System \u2192 Developer Options and enable USB Debugging / Network Debugging.\n" +
                                "3. Return here and select Grant Permissions Now" +
                                (if (secureClose) " (verify ADB after the request to turn it off)." else " (ADB will remain enabled for CleanYourTV).")
                            ),
                        (
                            "1. TV Ayarları \u2192 Sistem \u2192 Hakkında menüsüne gidin ve Geliştirici Seçeneklerini açmak için Yapı Numarası'na 7 kez basın.\n" +
                                "2. Ayarlar \u2192 Sistem \u2192 Geliştirici Seçenekleri'nden USB / Ağ Hata Ayıklamayı açın.\n" +
                                "3. Buraya dönüp İzinleri Şimdi Ver'i seçin" +
                                (if (secureClose) " (Kurulumdan hemen sonra ADB port 5555 otomatik olarak kapatılacaktır)." else " (CleanYourTV için ADB açık kalacaktır).")
                            )
                    )
            )
            (s.getLayoutParams() as LinearLayout.LayoutParams).width = u(620f)
            (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(14f)
            val l = scrollableList()
            option(
                l,
                tr("Open Developer Options / TV Settings\u2026", "Geliştirici Seçeneklerini / TV Ayarlarını Aç\u2026"),
                tr("Enable USB / Network Debugging in Developer Options", "Geliştirici Seçeneklerinde USB / Ağ Hata Ayıklamayı açın"),
                LocalAdb.isAdbSettingEnabled(this),
                { showGuide(PermissionGuide.ADB) { show(5, 0) } }
            )
            option(
                l,
                if (secureClose)
                    tr("Grant Permissions & Close ADB Now", "İzinleri Ver ve ADB'yi Şimdi Kapat")
                else
                    tr("Grant Permissions Now (Keep ADB Open)", "İzinleri Şimdi Ver (ADB'yi Açık Tut)"),
                if (secureClose)
                    tr("Grants WRITE_SECURE_SETTINGS & closes port 5555 when done", "WRITE_SECURE_SETTINGS verir ve bittiğinde port 5555'i kapatır")
                else
                    tr("Uses local ADB to grant permissions and keeps ADB open", "İzinleri vermek için yerel ADB'yi kullanır ve ADB'yi açık tutar"),
                false,
                Runnable({ this.runEasyAdbGrant() })
            )
            option(
                l,
                tr("Back to Usage Mode Selection", "Kullanım Modu Seçimine Dön"),
                tr("Switch between Secure Auto Setup, Persistent ADB, or Manual Setup", "Güvenli Otomatik, Kalıcı ADB veya Manuel Kurulum arasında geçiş yapın"),
                false,
                {
                    permMode = 0
                    show(5, -1)
                }
            )
            dots()
            return
        }

        // permMode == 2: Manual Setup
        title(tr("Finish Setting Up", "Kurulumu Tamamla"))
        val s = subtitle(
            tr(
                "tvOS Home works best as the home screen. Allow these once; anything this TV doesn't support is skipped.",
                "tvOS Home en iyi ana ekran olarak \u00e7al\u0131\u015f\u0131r. Bunlara bir kez izin verin; bu TV'nin desteklemedi\u011fi \u00f6zellikler atlan\u0131r."
            )
        )
        (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(16f)
        val l = scrollableList()
        val home = Perms.isDefaultHome(this)
        option(
            l,
            tr("Make tvOS Home the Home Screen", "tvOS Home'\u0131 Ana Ekran Yap"),
            if (home) tr("The Home button opens tvOS Home", "Ana Ekran d\u00fc\u011fmesi tvOS Home'\u0131 a\u00e7ar") else tr("Choose tvOS Home when asked", "Soruldu\u011funda tvOS Home'\u0131 se\u00e7in"),
            home,
            { Perms.requestDefaultHome(this) }
        )
        if (!Perms.hasLocation(this)) {
            option(
                l,
                tr("Show the Wi-Fi Name", "Wi-Fi Ad\u0131n\u0131 G\u00f6ster"),
                tr("In Control Center (needs location access)", "Denetim Merkezi'nde (konum izni gerekir)"),
                false,
                { showGuide(PermissionGuide.WIFI) { show(5, 0) } }
            )
        }
        if (Perms.listenerSupported(this) && !Perms.hasListener(this)) {
            option(
                l,
                tr("Continue Watching", "\u0130zlemeye Devam Et"),
                tr("Remember what you play in each app", "Her uygulamada ne oynatt\u0131\u011f\u0131n\u0131z\u0131 hat\u0131rla"),
                false,
                { showGuide(PermissionGuide.WATCH) { show(5, 0) } }
            )
        }
        val accOn = ButtonMapper.isServiceEnabled(this)
        option(
            l,
            tr("Button Mapper & Control Panel", "D\u00fc\u011fme E\u015fleyici ve Denetim Paneli"),
            if (accOn)
                tr("Active in Accessibility", "Eri\u015filebilirlik'te etkin")
            else
                tr("Enable in Accessibility so remapped buttons work in all apps", "E\u015flenen d\u00fc\u011fmelerin t\u00fcm uygulamalarda \u00e7al\u0131\u015fmas\u0131 i\u00e7in Eri\u015filebilirlik'te etkinle\u015ftirin"),
            accOn,
            {
                showGuide(PermissionGuide.REMOTE) { show(5, 0) }
            }
        )
        option(l, tr("Back to Usage Mode Selection", "Kullanım Modu Seçimine Dön"), null, false, {
            permMode = 0
            show(5, -1)
        })
        option(l, tr("Continue", "Devam Et"), null, false, Runnable({ this.next() }))
        dots()
    }

    /** Dedicated page right after permissions: Make tvOS Home Default Home (with sequential troubleshooting steps). */
    fun defaultHomeSetup() {
        title(tr("Make tvOS Home Default Home", "tvOS Home'ı Varsayılan Ana Ekran Yap"))
        val s = subtitle(
            tr(
                "On TCL, Philips, and Google TVs, OEM firmware often forces the stock home app when pressing Home. Follow the steps below so pressing Home always opens tvOS Home, then click Continue.",
                "TCL, Philips ve Google TV'lerde üretici yazılımı genellikle Home tuşuna basıldığında stok başlatıcıyı zorlar. Home tuşunun her zaman tvOS Home'ı açması için aşağıdaki adımları uygulayın ve ardından Devam Et'e basın."
            )
        )
        (s.getLayoutParams() as LinearLayout.LayoutParams).width = u(620f)
        (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(14f)
        val l = scrollableList()

        val isDef = Perms.isDefaultHome(this)
        option(
            l,
            tr("Step 1: Set tvOS Home as Default via Local ADB", "1. Adım: Yerel ADB ile tvOS Home'ı Varsayılan Yap"),
            if (isDef)
                tr("Active — Set as default home app", "Etkin — Varsayılan ana ekran olarak ayarlandı")
            else
                tr("Run ROLE_HOME & set-home-activity over Local ADB ›", "Yerel ADB üzerinden ROLE_HOME ve set-home-activity çalıştır ›"),
            isDef,
            { runAdbTroubleshootStep(Runnable({ this.executeStep1SetDefaultHomeViaAdb() })) }
        )

        option(
            l,
            tr("Step 2: Disable System Home Apps (Google TV / Android TV / OEM)", "2. Adım: Sistem Başlatıcılarını Devre Dışı Bırak (Google TV / Android TV / OEM)"),
            CleanYourTv.getSystemHomeAppsSummary(this),
            !Perms.hasEnabledStockHome(this),
            { runAdbTroubleshootStep({ CleanYourTv.showDisableSystemHomeAppsDialog(this, { show(index, 0) }) }) }
        )

        val homeFixOn = ButtonMapper.isHomeFixEnabled(this)
        option(
            l,
            tr("Step 3: Fix Home Button via Accessibility (Button Mapper)", "3. Adım: Erişilebilirlik ile Ana Ekran Tuşu Düzeltmesi"),
            if (homeFixOn)
                tr("On — Pressing Home launches tvOS Home", "Açık — Ana Ekran tuşu tvOS Home'ı açar")
            else
                tr("Off — Tap to enable Home button remap", "Kapalı — Ana Ekran tuşu yönlendirmesini açmak için dokunun"),
            homeFixOn,
            {
                val next = !ButtonMapper.isHomeFixEnabled(this)
                ButtonMapper.setHomeFixEnabled(this, next)
                if (next && !ButtonMapper.isServiceEnabled(this)) {
                    if (!LocalAdb.hasWriteSecureSettings(this) || !LocalAdb.repairPermissionsViaSecureSettings(this)) {
                        val acc = Perms.accessibilityScreen(this)
                        if (acc != null) {
                            Suggestions.start(this, acc)
                        }
                    }
                }
                show(index, 0)
            }
        )

        option(
            l,
            tr("Step 4: Open Android System Home Settings", "4. Adım: Android Sistem Ana Ekran Ayarlarını Aç"),
            tr("Open system selector (if supported by TV) ›", "Sistem seçicisini aç (TV destekliyorsa) ›"),
            false,
            { Perms.openSystemHomeSettingsUi(this) }
        )

        option(
            l,
            tr("Continue", "Devam Et"),
            tr("Proceed to the next setup step when you are done here", "Buradaki adımlarla işiniz bittiğinde sonraki kurulum adımına geçin"),
            false,
            Runnable({ this.next() })
        )
        dots()
    }

    private fun executeStep1SetDefaultHomeViaAdb() {
        val progress = TvDialog(this)
            .setTitle(tr("Setting Default Home…", "Varsayılan Başlatıcı Ayarlanıyor…"))
            .setMessage(
                tr(
                    "Setting ROLE_HOME and default home activity over Local ADB…",
                    "Yerel ADB üzerinden ROLE_HOME ve varsayılan ana ekran etkinliği ayarlanıyor…"
                )
            )
            .setCancelable(false)
            .create()
        progress.show()
        LocalAdb.setDefaultHomeViaAdb(this, { success, msg ->
            runOnUiThread({
                if (isFinishing()) return@runOnUiThread
                try {
                    progress.dismiss()
                } catch (ignored: Throwable) {}

                // Refresh current page without skipping so the user can proceed to the next step on this page
                show(index, 0)
                android.widget.Toast.makeText(
                    this,
                    if (success)
                        tr("Step 1 complete: Default home app set via ADB!", "1. Adım tamamlandı: Varsayılan ana ekran ADB ile ayarlandı!")
                    else
                        tr("Could not connect to ADB — enable USB/Network Debugging or use Step 3 / Step 4.", "ADB'ye bağlanılamadı — USB/Ağ Hata Ayıklamayı açın veya 3. / 4. Adımı kullanın."),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            })
        })
    }

    /**
     * If the user selected Secure ADB Mode on the previous page (or ADB is currently off),
     * prompts them that ADB mode is required for this troubleshooting step and lets them
     * either Enable ADB Now or Skip This Step.
     */
    private fun runAdbTroubleshootStep(stepAction: Runnable) {
        val secureModeSelected = LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_SECURE_CLOSE
        val adbOff = !LocalAdb.isAdbSettingEnabled(this) && !LocalAdb.portReachable
        if (secureModeSelected || adbOff) {
            TvDialog(this)
                .setTitle(tr("ADB Mode Required", "ADB Modu Gerekli"))
                .setMessage(
                    tr(
                        "You need the ADB mode enabled for this troubleshooting step. You can always change the ADB mode from Settings later.\n\nWould you like to enable ADB now or skip this step?",
                        "Bu sorun giderme adımı için ADB moduna ihtiyacınız vardır. ADB modunu daha sonra istediğiniz zaman Ayarlar'dan değiştirebilirsiniz.\n\nADB'yi şimdi etkinleştirmek mi yoksa bu adımı atlamak mı istersiniz?"
                    )
                )
                .setPositiveButton(tr("Enable ADB Now", "ADB'yi Şimdi Etkinleştir"), { d, w ->
                    LocalAdb.setAdbMode(this, LocalAdb.ADB_MODE_PERSISTENT)
                    val progress = TvDialog(this)
                        .setTitle(tr("Enabling ADB…", "ADB Etkinleştiriliyor…"))
                        .setMessage(
                            tr(
                                "Turning on ADB debugging for this troubleshooting step…",
                                "Bu sorun giderme adımı için ADB hata ayıklama açılıyor…"
                            )
                        )
                        .setCancelable(false)
                        .create()
                    progress.show()
                    LocalAdb.enableAdbPort(this, { success, msg ->
                        runOnUiThread({
                            if (isFinishing()) return@runOnUiThread
                            try {
                                progress.dismiss()
                            } catch (ignored: Throwable) {}

                            show(index, 0)
                            if (success || LocalAdb.isAdbSettingEnabled(this) || LocalAdb.portReachable) {
                                stepAction.run()
                            } else {
                                TvDialog(this)
                                    .setTitle(tr("Turn On ADB Debugging", "ADB Hata Ayıklamayı Açın"))
                                    .setMessage(
                                        tr(
                                            "Please enable USB Debugging / Network Debugging in Developer Options, then return here to run this step.",
                                            "Lütfen Geliştirici Seçenekleri'nde USB / Ağ Hata Ayıklamayı açın ve ardından bu adımı çalıştırmak için buraya dönün."
                                        )
                                    )
                                    .setPositiveButton(tr("Open Developer Options…", "Geliştirici Seçeneklerini Aç…"), { d2, w2 ->
                                        val dev = Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                        if (!Suggestions.start(this, dev)) {
                                            val about = Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS)
                                            if (!Suggestions.start(this, about)) {
                                                Suggestions.start(this, Intent(android.provider.Settings.ACTION_SETTINGS))
                                            }
                                        }
                                    })
                                    .setNegativeButton(tr("Skip This Step", "Bu Adımı Atla"), null)
                                    .show()
                            }
                        })
                    })
                })
                .setNegativeButton(tr("Skip This Step", "Bu Adımı Atla"), null)
                .show()
            return
        }
        stepAction.run()
    }

    private fun proceedToEasyAdbOrDirections() {
        if (!LocalAdb.isAdbSettingEnabled(this)) {
            permMode = 1
            show(5, 1)
        } else {
            runEasyAdbGrant()
        }
    }

    private fun runEasyAdbGrant() = PermissionGuide.confirmGrant(this) { grantAfterConsent() }

    private fun grantAfterConsent() {
        val closeAfter = LocalAdb.getAdbMode(this) == LocalAdb.ADB_MODE_SECURE_CLOSE
        val progress = TvDialog(this)
            .setTitle(
                if (closeAfter)
                    tr("Secure Setup (ADB)", "Güvenli Kurulum (ADB)")
                else
                    tr("Persistent ADB Setup", "Kalıcı ADB Kurulumu")
            )
            .setMessage(PermissionGuide.prompt(this))
            .setCancelable(false)
            .create()
        progress.show()

        LocalAdb.grantAllPermissions(this, closeAfter, { success, msg ->
            runOnUiThread({
                if (isFinishing()) return@runOnUiThread
                try {
                    progress.dismiss()
                } catch (ignored: Exception) {}

                if (success) {
                    val status=listOf(
                        "WRITE_SECURE_SETTINGS" to LocalAdb.hasWriteSecureSettings(this),
                        "DUMP" to LocalAdb.hasDumpPermission(this),
                        "Media" to Perms.hasListener(this),
                        "Accessibility" to ButtonMapper.isServiceEnabled(this),
                        "ADB" to LocalAdb.isAdbSettingEnabled(this)
                    ).joinToString("\n") { it.first+"  "+if(it.second) "✓" else "–" }
                    TvDialog(this).setTitle(if(I18n.getLang(this)==I18n.LANG_RU) "Текущие доступы" else "Current access")
                        .setMessage(status)
                        .setPositiveButton(tr("Continue","Devam Et"), { _,_ -> next() })
                        .setOnCancelListener({ next() }).show()
                } else {
                    permMode = 1
                    show(5, 0)
                    TvDialog(this)
                        .setTitle(tr("ADB Debugging Needed", "ADB Hata Ayıklama Gerekli"))
                        .setMessage(
                            tr(
                                "Could not connect to local ADB on port 5555.\n\nPlease make sure USB Debugging / Network Debugging is turned ON in Developer Options, then try again — or choose Manual Setup.",
                                "Port 5555 üzerinden yerel ADB'ye bağlanılamadı.\n\nLütfen Geliştirici Seçenekleri'nde USB / Ağ Hata Ayıklamanın AÇIK olduğundan emin olup tekrar deneyin veya Manuel Kurulum'u seçin."
                            )
                        )
                        .setPositiveButton(tr("OK", "Tamam"), null)
                        .setNeutralButton(tr("Manual Setup", "Manuel Kurulum"), { d, w ->
                            permMode = 2
                            show(5, 1)
                        })
                        .show()
                }
            })
        })
    }

    /** Step right after permissions: let the user add remote buttons and assign 1x, 2x, 3x tap actions. */
    fun buttonMapperSetup() {
        title(tr("Button Mapper", "Düğme Eşleyici"))
        val s = subtitle(
            tr(
                "Map any button on your remote with Single Tap (1x), Double Tap (2x) and Triple Tap (3x) actions — open the Control Panel, Recent Apps Switcher, or any app.",
                "Kumandanızdaki herhangi bir düğmeye Tek Basış (1x), Çift Basış (2x) ve Üçlü Basış (3x) eylemleri atayın — Denetim Paneli'ni, Son Uygulamalar Değiştiricisi'ni veya herhangi bir uygulamayı açın."
            )
        )
        (s.getLayoutParams() as LinearLayout.LayoutParams).width = u(580f)
        (s.getLayoutParams() as LinearLayout.LayoutParams).bottomMargin = u(16f)

        val l = scrollableList()
        if (!ButtonMapper.isServiceEnabled(this)) {
            option(
                l,
                tr("Enable Button Mapper in Accessibility…", "Erişilebilirlik'te Düğme Eşleyiciyi Etkinleştir…"),
                tr("Required so mapped buttons work over every app", "Eşlenen düğmelerin her uygulamanın üzerinde çalışması için gereklidir"),
                false,
                {
                    val acc = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    if (!Suggestions.start(this, acc)) {
                        Suggestions.start(this, Intent(android.provider.Settings.ACTION_SETTINGS))
                    }
                }
            )
        }

        option(
            l,
            tr("+ Add New Button to Remap…", "+ Yeniden Eşlemek İçin Yeni Düğme Ekle…"),
            tr("Assign Single Tap (1x), Double Tap (2x) & Triple Tap (3x) actions", "Tek Basış (1x), Çift Basış (2x) ve Üçlü Basış (3x) eylemleri atayın"),
            false,
            { ButtonMapper.showCaptureAndConfigureDialog(this, { show(index, 0) }) }
        )

        val mappedKeys = ButtonMapper.mappedCodes(this)
        for (keyCode in mappedKeys) {
            option(
                l,
                ButtonMapper.keyLabel(this, keyCode),
                ButtonMapper.keySummaryLabel(this, keyCode),
                true,
                { ButtonMapper.showConfigureKeyDialog(this, keyCode, { show(index, 0) }) }
            )
        }

        option(
            l,
            tr("Continue", "Devam Et"),
            if (mappedKeys.size == 0) tr("You can also configure buttons later in Settings", "Düğmeleri daha sonra Ayarlar'dan da yapılandırabilirsiniz") else null,
            false,
            Runnable({ this.next() })
        )
        dots()
    }

    fun finish_() {
        backdrop.animate().alpha(0f).setDuration(300).start()
        val top = View(this)
        page.addView(top, LinearLayout.LayoutParams(1, 0, 1f))
        val cs = u(64f)
        val cb = Bitmap.createBitmap(cs, cs, Bitmap.Config.ARGB_8888)
        val cc = android.graphics.Canvas(cb)
        val cp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        cp.setColor(-0xcf2ea8)
        cc.drawCircle(cs / 2f, cs / 2f, cs / 2f, cp)
        cp.setColor(Color.WHITE)
        cp.setStyle(android.graphics.Paint.Style.STROKE)
        cp.setStrokeWidth(cs * 0.09f)
        cp.setStrokeCap(android.graphics.Paint.Cap.ROUND)
        cp.setStrokeJoin(android.graphics.Paint.Join.ROUND)
        val tick = android.graphics.Path()
        tick.moveTo(cs * 0.29f, cs * 0.52f)
        tick.lineTo(cs * 0.44f, cs * 0.67f)
        tick.lineTo(cs * 0.72f, cs * 0.37f)
        cc.drawPath(tick, cp)
        val check = ImageView(this)
        check.setImageBitmap(cb)
        val clp = LinearLayout.LayoutParams(u(64f), u(64f))
        clp.bottomMargin = u(18f)
        page.addView(check, clp)
        title(tr("You're All Set", "Her \u015eey Haz\u0131r"))
        subtitle(
            tr(
                "Change any of this later in Settings, from the gear in Control Center.",
                "Bunlar\u0131 daha sonra Ayarlar'dan istedi\u011finiz zaman de\u011fi\u015ftirebilirsiniz."
            )
        )
        val l = list()
        option(l, tr("Go to Home Screen", "Ana Ekrana Git"), null, false, {
            getSharedPreferences("setup", android.content.Context.MODE_PRIVATE).edit().putBoolean(K_DONE, true).putInt("cur_step", 0).apply()
            startActivity(MainActivity.homeIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        })
        val bottom = View(this)
        page.addView(bottom, LinearLayout.LayoutParams(1, 0, 1.4f))
    }

    public override fun dispatchKeyEvent(ev: android.view.KeyEvent): Boolean {
        MainActivity.navSound(this, ev)
        return super.dispatchKeyEvent(ev)
    }

    protected override fun onDestroy() {
        guide = null
        optimizer?.destroy()
        Weather.detach(this)
        ButtonMapper.releaseCapture(this)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    protected override fun onActivityResult(code:Int, result:Int, intent:Intent?) {
        super.onActivityResult(code,result,intent)
        optimizer?.exportResult(code,result,intent)
    }

    companion object {
        private val names=listOf("language","profile","look","weather","presentation","access","home","remote","complete")
        const val K_DONE: String = "setup_done"
        fun done(a: Activity): Boolean {
            return a.getSharedPreferences("setup", android.content.Context.MODE_PRIVATE).getBoolean(K_DONE, false)
        }
    }
}
