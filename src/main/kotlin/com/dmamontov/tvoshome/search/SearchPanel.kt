// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.ArrayList
import java.util.LinkedHashMap

/**
 * Search, as on tvOS: the Home Screen blurred behind, what you typed at the top, a one-row
 * keyboard, and rows of results under it. Apps, settings and inputs match on every key press with
 * no network. Selected catalogues only receive settled text. General posters open a picker
 * of installed search targets. The optional legacy catalogue has its own offer sheet.
 *
 * Geometry in design units (960 x 540, half of Apple's 1920 x 1080 points): 48 side margin as the
 * Home Screen, query field at the top, keys on a 30 pitch, poster lockups 96 x 144 (2:3).
 */
class SearchPanel(val a: MainActivity, initialQuery: String?) {
    val layer: FrameLayout
    private val content: LinearLayout
    val queryView: TextView
    val keys: LinearLayout
    val list: LinearLayout
    private var letterStart: View? = null
    private var lastKey: View? = null
    val keyScroll: HorizontalScrollView
    val results: ScrollView
    val query: StringBuilder = StringBuilder()
    private var work: SearchWork? = null
    internal val catalogs = CatalogShelf(this)
    private var initial = initialQuery
    private var matches: SearchMatches? = null
    private var currentQuery: String = ""
    private var retry: Boolean = false
    private val cache: Results = Results()
    private val stremioCache: Results = Results()
    val fetch: Runnable = Runnable({ this.fetchTitles() })

    /** The TV has voice input (a prompt app); live dictates in place when it also has a speech service. */
    val voice: Boolean
    private val systemRecognizer: ComponentName?
    val live: Boolean
    var mic: ImageView? = null
    lateinit var micBg: GradientDrawable
    var recognizer: SpeechRecognizer? = null
    var listening: Boolean = false
    var voiceStatus = "idle"
        private set
    var heard: Boolean = false
    var mode: Int = 0
    var failed: String? = null
    var sheet: FrameLayout? = null
    private var sheetChoices: LinearLayout? = null
    var sheetReturn: View? = null
    var titleRow: LinearLayout? = null
    internal var posterCount = 0
        private set
    var stremioRow: LinearLayout? = null
    private var stremioHeading: View? = null
    var closed: Boolean = false

    private val typeLetter: View.OnClickListener = View.OnClickListener { v -> type(v.getTag() as String) }
    private val keyFocus: View.OnFocusChangeListener = View.OnFocusChangeListener({ v, has -> this.focusKey(v, has) })

    private val discSize = a.dp(26f)
    private val maxPitch = a.dp(27f)
    private val focusDisc = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Ui.FOCUS)
    }

    private val local: LocalSearch = LocalSearch()
    private var revision: Int = -1
    private var actionsStart: Int = 0
    private var commandCache: List<Array<Any>>? = null
    private var commandLanguage: String? = null

    /** Keep independent access order for the two catalogues. */
    private class Results : LinkedHashMap<String, List<Search.Title>>(24, 0.75f, true) {
        protected override fun removeEldestEntry(entry: MutableMap.MutableEntry<String, List<Search.Title>>): Boolean {
            return size > 20
        }
    }

    init {
        voice = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(a.getPackageManager()) != null
        // Some Android TV builds leave the default service empty after the
        // speech package is re-enabled. Never pick a random third-party service.
        val configured = runCatching { Settings.Secure.getString(a.contentResolver, "voice_recognition_service") }.getOrNull()
        systemRecognizer = if (configured.isNullOrBlank()) try {
            a.packageManager.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { it.serviceInfo }
                .singleOrNull { it.exported && it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
                ?.let { ComponentName(it.packageName, it.name) }
        } catch (_: RuntimeException) { null } else null
        live = systemRecognizer != null || (!configured.isNullOrBlank() && SpeechRecognizer.isRecognitionAvailable(a))

        // The background is already blurred and opaque. A group alpha on
        // Android 9 otherwise renders a second 1080p texture every frame.
        layer = object : FrameLayout(a) {
            public override fun hasOverlappingRendering(): Boolean {
                return false
            }
        }
        layer.setClickable(true)
        layer.setClipChildren(false)
        a.addBlurredBackdrop(layer, -0x54f7f4ed)

        val col = LinearLayout(a)
        content = col
        col.setOrientation(LinearLayout.VERTICAL)
        col.setClipChildren(true)
        layer.addView(col, a.match())

        val trail = a.text(14f, Ui.font(a, "semibold"), 0.94f)
        trail.setText(tr("Search", "Ara"))
        val back = android.graphics.drawable.BitmapDrawable(
            a.getResources(),
            Glyphs.get("back", a.dp(13f), Ui.FOCUS)
        )
        back.setBounds(0, 0, a.dp(13f), a.dp(13f))
        trail.setCompoundDrawablesRelative(back, null, null, null)
        trail.setCompoundDrawablePadding(a.dp(5f))
        trail.setGravity(Gravity.CENTER_VERTICAL)
        trail.setShadowLayer(0f, 0f, 0f, 0)
        trail.setPadding(a.dp(11f), a.dp(4f), a.dp(11f), a.dp(4f))
        trail.setBackground(Ui.surface(a.dp(15f).toFloat(), a.unit, 0x23FFFFFF, 0x0BFFFFFF))
        val crumb = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        crumb.setMargins(a.side, a.dp(ControlPanelOverlay.PANEL_TOP.toFloat()), 0, a.dp(13f))
        col.addView(trail, crumb)

        val head = LinearLayout(a)
        head.setOrientation(LinearLayout.HORIZONTAL)
        head.setGravity(Gravity.CENTER_VERTICAL)
        head.setClipChildren(false)
        val loupe = ImageView(a)
        loupe.setImageBitmap(Glyphs.get("search", a.dp(34f), -0x59000001))
        loupe.setScaleType(ImageView.ScaleType.CENTER)
        head.addView(loupe, LinearLayout.LayoutParams(a.dp(56f), a.dp(38f)))
        queryView = a.text(22f, Ui.font(a, "semibold"), 1f)
        queryView.setShadowLayer(0f, 0f, 0f, 0)
        queryView.setSingleLine(true)
        queryView.setEllipsize(TextUtils.TruncateAt.START)
        head.addView(queryView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (voice || live) {
            mic = ImageView(a)
            mic!!.setId(View.generateViewId())
            mic!!.setScaleType(ImageView.ScaleType.CENTER)
            mic!!.setFocusable(true)
            mic!!.setClickable(true)
            micBg = GradientDrawable()
            micBg.setShape(GradientDrawable.OVAL)
            mic!!.setBackground(micBg)
            mic!!.setOnFocusChangeListener({ v, has ->
                paintMic()
                v.animate().scaleX(if (has) 1.12f else 1f).scaleY(if (has) 1.12f else 1f).setDuration(180).setInterpolator(MainActivity.LIFT).start()
            })
            mic!!.setOnClickListener({ v -> listen() })
            paintMic()
            val mlp = LinearLayout.LayoutParams(a.dp(34f), a.dp(34f))
            head.addView(mic, mlp)
        }
        val field = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(50f))
        field.setMargins(a.side - a.dp(13f), 0, a.side, 0)
        col.addView(head, field)

        keyScroll = HorizontalScrollView(a)
        keyScroll.setHorizontalScrollBarEnabled(false)
        keyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER)
        keyScroll.setClipToPadding(false)
        keyScroll.setClipChildren(false)
        val keyInset = a.side - a.dp(4f)
        keyScroll.setPadding(keyInset, a.dp(8f), keyInset, a.dp(8f))
        keys = LinearLayout(a)
        keys.setOrientation(LinearLayout.HORIZONTAL)
        keys.setClipChildren(false)
        keyScroll.addView(keys)
        val klp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(50f))
        klp.topMargin = a.dp(2f)
        col.addView(keyScroll, klp)
        val rule = View(a)
        rule.setBackgroundColor(0x29FFFFFF)
        val divider = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            Math.max(1, a.dp(0.5f))
        )
        divider.setMargins(a.side, a.dp(12f), a.side, a.dp(4f))
        col.addView(rule, divider)

        results = SearchScroll(a)
        list = LinearLayout(a)
        list.setOrientation(LinearLayout.VERTICAL)
        list.setClipChildren(false)
        list.clipToPadding = false
        list.setPadding(0, 0, 0, a.dp(132f))
        results.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(results, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        buildKeys(null)
        if (initialQuery != null && !initialQuery.isEmpty())
            setQuery(initialQuery)
        else {
            showQuery()
            render()
        }
    }

    // ---------------------------------------------------------------- keyboard

    fun tr(en: String, trStr: String): String {
        return I18n.s(a, en, trStr)
    }

    /** One horizontal keyboard. Start on the first letter, with modes on its left. */
    fun buildKeys(focusLabel: String?) {
        keys.removeAllViews()
        val isTr = I18n.isTr(a)
        val russian = I18n.LANG_RU == I18n.getLang(a)
        val chars = if (mode == 1)
            DIGITS
        else if (mode == 2)
            (if (russian) LATIN else HINDI)
        else if (russian) CYRILLIC else if (isTr) TURKISH else LATIN
        val primary = if (russian) "абв" else "abc"
        val alternate = if (russian) "abc" else "अआ"
        if (!isTr) keys.addView(key(if (mode == 2) primary else alternate, a.dp(42f), { v -> switchMode(if (mode == 2) 0 else 2) }))
        keys.addView(key(if (mode == 1) primary else "123", a.dp(42f), { v -> switchMode(if (mode == 1) 0 else 1) }))
        keys.addView(key(tr("space", "boşluk"), a.dp(64f), { v -> type(" ") }))
        val start = keys.getChildCount()
        // The first and last command keys have their own horizontal margins.
        val commands = (if (isTr) 1 else 2) * a.dp(42f) + 2 * a.dp(64f) + a.dp(36f)
        val space = a.screenW - keyScroll.getPaddingLeft() - keyScroll.getPaddingRight() - commands
        val letters = Math.max(a.dp(18f) * chars.length, Math.min(a.dp(27f) * chars.length, space))
        for (i in 0 until chars.length) {
            val ch = (chars[i]).toString()
            val pitch = (i + 1) * letters / chars.length - i * letters / chars.length
            keys.addView(key(ch, pitch, typeLetter))
        }
        letterStart = keys.getChildAt(start)
        lastKey = letterStart
        keys.addView(key("⌫", a.dp(36f), { v -> backspace() }))
        keys.addView(key(tr("clear", "temizle"), a.dp(64f), { v -> clear() }))
        keyScroll.setFillViewport(true)
        keys.setGravity(Gravity.CENTER)
        keyScroll.scrollTo(0, 0)
        var focus = firstKey()
        for (i in 0 until keys.getChildCount()) {
            val k = keys.getChildAt(i)
            if (focusLabel != null && focusLabel == k.getTag()) focus = k
        }
        val first = keys.getChildAt(0)
        val last = keys.getChildAt(keys.getChildCount() - 1)
        first.setNextFocusLeftId(first.getId())
        last.setNextFocusRightId(last.getId())
        if (focusLabel != null || keys.getTag() == null) focus!!.requestFocus()
        keys.setTag("built")
    }

    // The centered disc may extend beyond the hit box on the Cyrillic row.
    // Only the focused letter needs to draw it.
    private inner class LetterKey : FrameLayout(a) {
        override fun dispatchDraw(canvas: Canvas) {
            if (isFocused) {
                val x = (width - discSize) / 2
                val y = (height - discSize) / 2
                focusDisc.setBounds(x, y, x + discSize, y + discSize)
                focusDisc.draw(canvas)
            }
            super.dispatchDraw(canvas)
        }
    }

    fun key(label: String, w: Int, click: View.OnClickListener): View {
        val erase = label == "⌫"
        val command = label.length > 1 || erase
        val k = if (command) FrameLayout(a) else LetterKey()
        k.id = View.generateViewId()
        k.tag = label
        k.isFocusable = true
        k.isClickable = true
        k.clipChildren = false
        if (command) {
            k.background = GradientDrawable().apply {
                cornerRadius = a.dp(17f).toFloat()
                setColor(0x28FFFFFF)
            }
        }
        if (erase) {
            val delete = ImageView(a)
            delete.setImageBitmap(Glyphs.get("deleteLeft", a.dp(16f), Ui.FOCUS))
            k.setContentDescription(label)
            k.addView(delete, FrameLayout.LayoutParams(a.dp(16f), a.dp(16f), Gravity.CENTER))
        } else {
            val face = a.text(if (command) 11.5f else (if (w < a.dp(21f)) 15.5f else 17f), Ui.font(a, if (command) "medium" else "regular"), 1f)
            face.setTextColor(if (command) Ui.FOCUS else Ui.SECONDARY)
            face.setText(label)
            face.setGravity(Gravity.CENTER)
            face.setShadowLayer(0f, 0f, 0f, 0)
            face.setSingleLine(true)
            face.setEllipsize(TextUtils.TruncateAt.END)
            k.addView(face, a.match())
        }
        k.setOnFocusChangeListener(keyFocus)
        k.setOnClickListener(click)
        val lp = LinearLayout.LayoutParams(if (command) w - 2 * a.dp(4f) else w, a.dp((if (command) 24 else 32).toFloat()))
        if (command) {
            lp.rightMargin = a.dp(4f)
            lp.leftMargin = lp.rightMargin
        }
        lp.gravity = Gravity.CENTER_VERTICAL
        k.setLayoutParams(lp)
        return k
    }

    private fun focusKey(v: View, has: Boolean) {
        val k = v as FrameLayout
        val command = k !is LetterKey
        val face = k.getChildAt(0)
        if (command) (k.background as GradientDrawable).setColor(if (has) Ui.FOCUS else 0x28FFFFFF)
        else k.invalidate()
        if (face is ImageView)
            (face as ImageView).setColorFilter(if (has) Ui.INK else Ui.FOCUS)
        else
            (face as TextView).setTextColor(if (has) Ui.INK else if (command) Ui.FOCUS else Ui.SECONDARY)
        if (!command && v.layoutParams.width < maxPitch) {
            val index = keys.indexOfChild(v)
            if (index > 0 && index + 1 < keys.getChildCount()) {
                val space = if (has) (maxPitch - v.layoutParams.width) / 2f else 0f
                keys.getChildAt(index - 1).animate().translationX(-space).setDuration(115)
                    .setInterpolator(MainActivity.FOCUS_CURVE).start()
                keys.getChildAt(index + 1).animate().translationX(space).setDuration(115)
                    .setInterpolator(MainActivity.FOCUS_CURVE).start()
            }
        }
        val zoom = if (!has) 1f else if (command) 1.07f else 1.09f
        v.setTranslationZ((if (has) a.dp(2f) else 0).toFloat())
        v.animate().scaleX(zoom).scaleY(zoom).setDuration(130).setInterpolator(MainActivity.FOCUS_CURVE).start()
    }

    /** Focus stays on the switch just pressed (its label flips to "abc" and back). */
    fun switchMode(m: Int) {
        val prev = mode
        mode = m
        val russian = I18n.LANG_RU == I18n.getLang(a)
        buildKeys(if (m != 0) (if (russian) "абв" else "abc") else if (prev == 1) "123" else if (russian) "abc" else "\u0905\u0906")
    }

    fun type(s: String) {
        if (s == " " && (query.length == 0 || query[query.length - 1] == ' ')) return
        query.append(s)
        changed()
    }

    fun backspace() {
        if (query.length == 0) return
        query.setLength(query.offsetByCodePoints(query.length, -1))
        changed()
    }

    fun clear() {
        query.setLength(0)
        changed()
    }

    fun setQuery(q: String?) {
        if (!retry && revision == a.searchRevision && q != null && q.contentEquals(query)) {
            showQuery()
            return
        }
        query.setLength(0)
        query.append(q)
        changed()
    }

    // ---------------------------------------------------------------- dictation

    /** Focused white; red while listening; glass otherwise. */
    fun paintMic() {
        if (mic == null) return
        val f = mic!!.isFocused()
        micBg.setColor(if (listening) -0xc4d0 else if (f) Color.WHITE else 0x26FFFFFF)
        mic!!.setImageBitmap(Glyphs.get("mic", a.dp(20f), if (listening || !f) Color.WHITE else -0xeeeeec))
    }

    /**
     * Dictation. With the TV's speech service (Google's on Android TV) and the microphone allowed,
     * the words appear in the search field as you speak and results follow; otherwise the TV's
     * own voice prompt (Google's) listens and hands back what it heard. The microphone is asked
     * for on screen the first time. Pressing the mic again stops listening.
     */
    fun listen() {
        if (closed) return
        if (listening) {
            if (recognizer != null) recognizer!!.stopListening()
            return
        }
        if (!live) {
            prompt()
            return
        }
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceStatus = "permission"
            a.requestPermissions(arrayOf<String>(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        try {
            if (recognizer == null) {
                recognizer = systemRecognizer?.let { SpeechRecognizer.createSpeechRecognizer(a, it) }
                    ?: SpeechRecognizer.createSpeechRecognizer(a)
                recognizer!!.setRecognitionListener(Dictation())
            }
            listening = true
            a.handler.removeCallbacks(fetch)
            catalogs.stop()
            voiceStatus = "starting"
            heard = false
            paintMic()
            showQuery()
            recognizer!!.startListening(speechIntent())
        } catch (e: Exception) {
            stopped()
            prompt()
        }
    }

    /** A denial leaves the keyboard usable without opening a second microphone prompt. */
    fun onMicPermission(granted: Boolean) {
        if (granted && !closed && !listening) listen()
        else if (!granted) {
            voiceStatus = "denied"
            firstKey()?.requestFocus()
        }
    }

    fun cancelDictation() {
        if (!listening) return
        voiceStatus = "cancelled"
        stopped()
        recognizer?.apply {
            setRecognitionListener(null)
            cancel()
            destroy()
        }
        recognizer = null
    }

    fun speechIntent(): Intent {
        val isTr = I18n.isTr(a)
        val langTag = I18n.locale(a).toLanguageTag()
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            .putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf(if (isTr || I18n.LANG_RU == I18n.getLang(a)) "en-US" else "hi-IN"))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.getPackageName())
            .putExtra(RecognizerIntent.EXTRA_PROMPT, tr("Say a movie, show or app", "Bir film, dizi veya uygulama s\u00f6yleyin"))
    }

    /** The TV's own voice prompt (Google's on Android TV); the answer arrives in onVoice. */
    fun prompt() {
        if (TvAssist.active(a)) {
            // The remote shortcut must stay inside Search even if the engine is busy.
            a.toast(tr("Voice unavailable. Press the mic to retry.", "Sesli arama kullanılamıyor. Tekrar denemek için mikrofona basın."))
            return
        }
        voiceStatus = "prompt"
        if (!voice) {
            a.toast(tr("Voice input isn't available on this TV", "Bu TV'de sesli arama kullan\u0131lam\u0131yor"))
            return
        }
        try {
            val i = speechIntent()
            i.removeExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS)
            a.startActivityForResult(i, REQ_VOICE)
        } catch (e: Exception) {
            a.toast(tr("Voice input isn't available on this TV", "Bu TV'de sesli arama kullan\u0131lam\u0131yor"))
        }
    }

    fun stopped() {
        listening = false
        if (mic != null) mic!!.animate().scaleX(if (mic!!.isFocused()) 1.12f else 1f).scaleY(if (mic!!.isFocused()) 1.12f else 1f).setDuration(150).start()
        paintMic()
        showQuery()
    }

    /** Live words go straight into the query, so results follow the voice like typing. */
    inner class Dictation : RecognitionListener {
        public override fun onReadyForSpeech(b: Bundle?) { if (listening) voiceStatus = "ready" }
        public override fun onBeginningOfSpeech() {}
        public override fun onBufferReceived(buf: ByteArray?) {}
        public override fun onEndOfSpeech() {}
        public override fun onEvent(type: Int, b: Bundle?) {}

        /** The mic swells gently with the voice level, only while listening. */
        public override fun onRmsChanged(db: Float) {
            if (mic == null || !listening) return
            val s = 1f + Math.max(0f, Math.min(1f, (db + 2f) / 12f)) * 0.18f
            mic!!.setScaleX(s)
            mic!!.setScaleY(s)
        }

        public override fun onPartialResults(b: Bundle?) {
            val t = first(b)
            if (listening && !t.isEmpty() && !closed) {
                heard = true
                setQuery(t.lowercase())
            }
        }

        public override fun onResults(b: Bundle?) {
            val t = first(b)
            if (closed || !listening) return
            voiceStatus = if (t.isEmpty()) "empty" else "result"
            stopped()
            if (t.isNotEmpty()) {
                submitVoice(t.lowercase())
            }
        }

        public override fun onError(error: Int) {
            if (closed || !listening) return
            voiceStatus = "error-$error"
            val wasHeard = heard
            stopped()
            if ((
                error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || (
                    (
                        !wasHeard && (
                            (
                                error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_SERVER ||
                                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                                )
                            )
                        )
                    )
                )
            ) {
                prompt() // the service won't dictate for us: use the TV's voice prompt
            } else if (!wasHeard) {
                queryView.setText(
                    if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT)
                        tr("Voice needs the internet", "Sesli arama i\u00e7in internet gerekli")
                    else
                        tr("Didn\u2019t catch that \u2014 press the mic to try again", "Anla\u015f\u0131lamad\u0131 \u2014 tekrar denemek i\u00e7in mikrofona bas\u0131n")
                )
                queryView.setAlpha(0.6f)
            }
        }

        fun first(b: Bundle?): String {
            val r = if (b == null) null else b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            return if (r == null || r.isEmpty() || r.get(0) == null) "" else r.get(0).trim({ it <= ' ' })
        }
    }

    fun onVoice(data: Intent?) {
        if (data == null) return
        val r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        if (!r.isNullOrEmpty() && r[0].isNotBlank()) submitVoice(r[0])
    }

    private fun submitVoice(text: String) {
        // The final transcript often exactly matches the last local-only partial.
        initial = null
        retry = true
        setQuery(text)
        catalogs.schedule(immediate = true)
    }

    fun showQuery() {
        val empty = query.length == 0
        queryView.setText(if (empty) (if (listening) tr("Listening\u2026", "Dinleniyor\u2026") else tr("Search apps, movies and shows", "Uygulama, film ve dizi ara")) else query)
        queryView.setAlpha(if (empty) 0.54f else 1f)
    }

    /** Every key press: the local rows at once; titles from the cache, or fetched once typing pauses. */
    fun changed() {
        if (closed) return
        showQuery()
        val next = query.toString().trim({ it <= ' ' })
        if (!retry && revision == a.searchRevision && !next.isEmpty() && next == currentQuery) return
        currentQuery = next
        if (next != initial?.trim()) initial = null
        retry = false
        a.handler.removeCallbacks(fetch)
        if (work != null) work!!.advance()
        if (render()) a.handler.postDelayed(fetch, DEBOUNCE_MS)
    }

    // ---------------------------------------------------------------- results

    /** Returns true when the rendered query needs a delayed title lookup. */
    fun render(): Boolean {
        var fetchNeeded = false
        val focus = a.getCurrentFocus()
        val inResults = focus != null && isInside(focus, list)
        list.removeAllViews()
        results.scrollTo(0, 0)
        stremioRow = null
        posterCount = 0
        titleRow = stremioRow
        stremioHeading = null
        val q = currentQuery
        if (q.isEmpty()) {
            catalogs.display("", false)
            renderSuggestions()
        } else {
            val local = localResults(q)
            if (!local.isEmpty()) addApps(tr("Apps & Settings", "Uygulamalar ve Ayarlar"), local)
            // An external intent may prefill the field, never submit it to other apps.
            val submit = initial == null && !listening
            catalogs.display(q, submit)
            if (q.length >= 2 && Search.titlesEnabled(a) && AppCatalogs.legacy(a) && submit) {
                titleRow = addPosters(tr("Movies & TV", "Filmler ve Diziler"), emptyList())
                val key = q.lowercase()
                val hit = cache.get(key)
                fetchNeeded = hit == null
                if (hit != null)
                    fillTitles(hit)
                else
                    titleStatus(if (q == failed) tr("Can\u2019t reach the internet", "\u0130nternete ula\u015f\u0131lam\u0131yor") else tr("Searching\u2026", "Aran\u0131yor\u2026"))
                val sh = stremioCache.get(key)
                if ((sh != null || hit != null) && Search.hasStremioApp(a)) {
                    if (sh != null)
                        fillStremio(sh, hit)
                    else
                        fetchNeeded = true // Only the second catalogue was interrupted.
                }
            } else if (local.isEmpty() && !Search.titlesEnabled(a)) {
                addNote(if (q.length < 2) tr("Keep typing to search movies and shows", "Film ve dizileri aramak i\u00e7in yazmaya devam edin") else tr("No results", "Sonu\u00e7 bulunamad\u0131"))
            }
        }
        if (inResults) firstKey()!!.requestFocus()
        return fetchNeeded
    }

    fun firstKey(): View? {
        return letterStart
    }

    /** Before typing: recent searches and what is trending in the carousel. */
    fun renderSuggestions() {
        val recent = Search.recent(a)
        if (!recent.isEmpty()) {
            val chips = ArrayList<View>()
            for (r in recent) chips.add(chip(r, { setQuery(r) }))
            chips.add(
                chip(tr("Clear", "Temizle"), {
                    Search.clearRecent(a)
                    render()
                    firstKey()!!.requestFocus()
                })
            )
            addChips(tr("Recent Searches", "Son Aramalar"), chips)
        }
        val titles = a.searchTrends()
        if (titles!!.size > 0) {
            val trend = ArrayList<View>(titles.size)
            for (title in titles) trend.add(chip(title, { setQuery(title) }))
            addChips(tr("Trending", "Trendler"), trend)
        } else {
            val tiles = ArrayList<View>()
            for (entry in a.apps) {
                if ((
                    MainActivity.FOLDER_KEY == entry.key || MainActivity.INPUTS_KEY == entry.key ||
                        MainActivity.SETTINGS_KEY == entry.key || entry.launch == null
                    )
                )
                    continue
                tiles.add(appCard(entry))
            }
            var start = 0
            while (start < tiles.size) {
                addApps(
                    if (start == 0) tr("Apps", "Uygulamalar") else null,
                    tiles.subList(start, Math.min(start + MainActivity.COLS, tiles.size))
                )
                start += MainActivity.COLS
            }
        }
    }

    /** Apps (including hidden ones), inputs and actions in their original tie order. */
    private fun prepareLocal(commands: List<Array<Any>>?) {
        local.reset(a.all.size + a.inputs.size + commands!!.size)
        for (e in a.all.values) {
            if (e.key == MainActivity.FOLDER_KEY || e.key == MainActivity.INPUTS_KEY) continue
            val port = e.inputTile?.port
            val terms = if (port == null) null else
                ("input hdmi av tv source giriş kaynak вход " + Inputs.portTitle(port) + " " + e.defaultLabel).lowercase(java.util.Locale.ROOT)
            local.add(e.label, terms, e)
        }
        for (`in` in a.inputs)
            local.add(`in`.label, "input hdmi av tv source giri\u015f kaynak", `in`)
        actionsStart = local.size
        for (act in commands) local.add(act[0] as String, act[1] as String, act)
        revision = a.searchRevision
    }

    fun localResults(q: String): List<View> {
        val previous = commandCache
        val commands = actions()
        if (revision != a.searchRevision || previous !== commands) prepareLocal(commands)
        val count = local.find(q, actionsStart)
        val out = ArrayList<View>(count)
        for (i in 0 until count) {
            val item = local.result(i)
            if (item is MainActivity.AppEntry) {
                out.add(appCard(item as MainActivity.AppEntry))
            } else if (item is Inputs.Input) {
                val `in` = item as Inputs.Input
                out.add(actionCard(`in`.label, Inputs.glyph(`in`), { Inputs.open(a, `in`) }))
            } else {
                val act = item as Array<Any>
                out.add(actionCard(act[0] as String, act[2] as String, act[3] as Runnable))
            }
        }
        return out
    }

    /** tvOS Home's own screens and the TV settings people look for: name, keywords, glyph, action. */
    fun actions(): List<Array<Any>>? {
        val language = I18n.getLang(a)
        if (commandCache != null && language == commandLanguage) return commandCache
        val l = ArrayList<Array<Any>>(15)
        l.add(
            arrayOf<Any>(
                tr("Control Center", "Denetim Merkezi"),
                "controls power sleep denetim g\u00fc\u00e7 uyku",
                "controls",
                Runnable {
                    close()
                    a.showControlCenter()
                }
            )
        )
        l.add(
            arrayOf<Any>(
                tr("Weather Forecast", "Hava Durumu Tahmini"),
                "weather temperature rain hava s\u0131cakl\u0131k ya\u011fmur",
                "refresh",
                Runnable {
                    close()
                    a.showWeather()
                }
            )
        )
        l.add(
            arrayOf<Any>(
                tr("Switch Profile", "Profil De\u011fi\u015ftir"),
                "profile user who profil kullan\u0131c\u0131 ki\u015fi",
                "controls",
                Runnable {
                    close()
                    a.showProfilePicker(false)
                }
            )
        )
        l.add(
            arrayOf<Any>(
                tr("Home Settings", "tvOS Home Ayarlar\u0131"),
                "settings home preferences ayarlar g\u00f6r\u00fcn\u00fcm sahneler dil",
                "gear",
                Runnable {
                    a.returningFromSettings = true
                    a.startActivity(Intent(a, SettingsActivity::class.java))
                }
            )
        )
        l.add(
            arrayOf<Any>(
                tr("Refresh Carousel", "Vitrin Yenile"),
                "refresh reload news recommendations yenile haberler \u00f6neriler",
                "refresh",
                Runnable {
                    close()
                    a.refreshAll()
                }
            )
        )
        l.add(arrayOf<Any>("Wi-Fi", "wifi network internet a\u011f", "wifi", settings(Settings.ACTION_WIFI_SETTINGS)))
        l.add(arrayOf<Any>("Bluetooth", "bluetooth remote controller headphones speaker pair kumanda kulakl\u0131k hoparl\u00f6r", "gamepad", settings(Settings.ACTION_BLUETOOTH_SETTINGS)))
        l.add(arrayOf<Any>(tr("Sound", "Ses"), "sound audio volume speaker ses hoparl\u00f6r", "audio", settings("android.settings.SOUND_SETTINGS")))
        l.add(arrayOf<Any>(tr("Display", "Ekran"), "display resolution screen picture ekran \u00e7\u00f6z\u00fcn\u00fcrl\u00fck g\u00f6r\u00fcnt\u00fc", "present", settings(Settings.ACTION_DISPLAY_SETTINGS)))
        l.add(arrayOf<Any>(tr("Screen Saver", "Ekran Koruyucu"), "screensaver dream ambient ekran koruyucu", "moon", settings("android.settings.DREAM_SETTINGS")))
        l.add(arrayOf<Any>(tr("Date & Time", "Tarih ve Saat"), "date time clock tarih saat", "timer", settings(Settings.ACTION_DATE_SETTINGS)))
        l.add(arrayOf<Any>(tr("Accessibility", "Eri\u015filebilirlik"), "accessibility captions eri\u015filebilirlik altyaz\u0131", "accessibility", settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
        l.add(arrayOf<Any>(tr("Apps", "Uygulamalar"), "apps applications uninstall storage uygulamalar kald\u0131r depolama", "memory", settings(Settings.ACTION_APPLICATION_SETTINGS)))
        l.add(arrayOf<Any>(tr("Storage", "Depolama"), "storage space memory depolama alan bellek", "memory", settings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)))
        l.add(arrayOf<Any>(tr("TV Settings", "TV Ayarlar\u0131"), "settings system device ayarlar sistem cihaz", "gear", settings(Settings.ACTION_SETTINGS)))
        commandLanguage = language
        commandCache = l
        return l
    }

    fun settings(action: String): Runnable {
        return Runnable { if (!Suggestions.start(a, Intent(action))) Suggestions.start(a, Intent(Settings.ACTION_SETTINGS)) }
    }

    /** A section title and a horizontal row; items keep focus inside the row at its ends. */
    private fun addApps(title: String?, items: List<View>) {
        addRow(title, items, a.tileH + a.dp(25f), true)
    }

    internal fun addPosters(title: String, items: List<View>): LinearLayout =
        addRow(title, items, a.dp(196f), false)

    /** Break on button boundaries using the actual font and TV width. */
    internal fun addChips(title: String, items: List<View>) {
        val available = a.screenW - 2 * a.side
        val gap = a.dp(12f)
        var start = 0
        var used = 0
        for (i in items.indices) {
            val item = items[i]
            item.measure(View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(a.dp(30f), View.MeasureSpec.EXACTLY))
            if (used > 0 && used + gap + item.measuredWidth > available) {
                addRow(if (start == 0) title else null, items.subList(start, i), a.dp(30f), false)
                start = i
                used = 0
            }
            used += item.measuredWidth + if (used == 0) 0 else gap
        }
        if (start < items.size)
            addRow(if (start == 0) title else null, items.subList(start, items.size), a.dp(30f), false)
    }

    private fun addRow(title: String?, items: List<View>, height: Int, appCards: Boolean): LinearLayout {
        if (title != null) {
            val h = a.text(15f, Ui.font(a, "semibold"), 0.92f)
            h.setText(title)
            h.setSingleLine(true)
            h.ellipsize = TextUtils.TruncateAt.END
            h.setShadowLayer(0f, 0f, 0f, 0)
            h.includeFontPadding = false
            h.setPadding(a.side, a.dp(10f), a.side, a.dp(2f))
            list.addView(h)
        }
        val hs = SearchRail(a)
        val chips = items.firstOrNull() is TextView
        val top = a.dp(when {
            appCards -> 12f
            chips -> if (title != null) 8f else 5f
            else -> 18f
        })
        val bottom = a.dp(if (chips) 5f else 9f)
        hs.setPadding(0, top, 0, bottom)
        val row = LinearLayout(a)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setClipChildren(false)
        row.clipToPadding = false
        row.setPadding(a.side, 0, a.side, 0)
        hs.addView(row)
        list.addView(hs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height + top + bottom))
        setItems(row, items, appCards)
        return row
    }

    fun setItems(row: LinearLayout?, items: List<View>) {
        setItems(row, items, false)
    }

    private fun setItems(row: LinearLayout?, items: List<View>, app: Boolean) {
        row!!.removeAllViews()
        for (i in items.indices) {
            val v = items.get(i)
            if (v.getId() == View.NO_ID) v.setId(View.generateViewId())
            val lp = if (v.getLayoutParams() is LinearLayout.LayoutParams)
                v.getLayoutParams() as LinearLayout.LayoutParams
            else
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = if (i + 1 == items.size)
                0
            else if (app) a.homeGrid.gapBefore(i + 1) else a.dp(if (v is TextView) 12f else 20f)
            row.addView(v, lp)
        }
        if (!items.isEmpty()) {
            items.get(0).setNextFocusLeftId(items.get(0).getId())
            val last = items.get(items.size - 1)
            last.setNextFocusRightId(last.getId())
        }
    }

    fun addNote(s: String) {
        val t = a.text(15f, Ui.font(a, "regular"), 0.6f)
        t.setText(s)
        t.setShadowLayer(0f, 0f, 0f, 0)
        t.setPadding(a.side, a.dp(24f), a.side, 0)
        list.addView(t)
    }

    fun titleStatus(s: String) {
        if (titleRow == null) return
        titleRow!!.removeAllViews()
        val titleStatus = a.text(14f, Ui.font(a, "regular"), 0.6f)
        titleStatus.setText(s)
        titleStatus.setShadowLayer(0f, 0f, 0f, 0)
        titleRow!!.addView(titleStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, a.dp(144f)))
        titleStatus.setGravity(Gravity.CENTER_VERTICAL)
    }

    // ---------------------------------------------------------------- titles (network)

    internal fun generalPosters(q: String) {
        if (closed || q != currentQuery || titleRow != null || listening || !AppCatalogs.fallback(a)) return
        titleRow = addPosters(tr("Movies and series · JustWatch", "Filmler ve diziler · JustWatch"), emptyList())
        val key = "posters\u0000" + q.lowercase()
        val cached = cache[key]
        if (cached != null) {
            fillTitles(cached)
            return
        }
        posterCount = -1
        titleStatus(tr("Searching…", "Aranıyor…"))
        if (work == null) work = SearchWork(this)
        work!!.fetch(q, key, true, false, postersOnly = true)
    }

    fun fetchTitles() {
        val q = currentQuery
        if (q.length < 2 || closed) return
        val key = q.lowercase()
        val primary = !cache.containsKey(key)
        val extra = !stremioCache.containsKey(key) && Search.hasStremioApp(a)
        if (!primary && !extra) return
        if (work == null) work = SearchWork(this)
        work!!.fetch(q, key, primary, extra)
    }

    fun received(query: String, key: String, extra: Boolean, rows: List<Search.Title>?) {
        if (closed || query != currentQuery) return
        if (rows == null) {
            retry = true
            if (!extra) {
                failed = query
                posterCount = -2
                titleStatus(tr("Can\u2019t reach the internet", "\u0130nternete ula\u015f\u0131lam\u0131yor"))
            }
        } else if (extra) {
            stremioCache.put(key, rows)
            fillStremio(rows, cache.get(key))
        } else {
            if (query == failed) failed = null
            cache.put(key, rows)
            fillTitles(rows)
            if (stremioRow != null && !rows.isEmpty()) {
                val shown = stremioCache.get(key)
                if (shown != null) reconcileStremio(shown, rows)
            }
        }
    }

    fun fillTitles(ts: List<Search.Title>?) {
        if (titleRow == null) return
        posterCount = ts?.size ?: 0
        if (ts!!.isEmpty()) {
            titleStatus(tr("No movies or shows found", "Film veya dizi bulunamad\u0131"))
            return
        }
        val cards = ArrayList<View>(ts.size)
        for (t in ts) cards.add(titleCard(t))
        setItems(titleRow, cards)
    }

    /** Titles only Stremio's catalogue has (JustWatch lists the rest with their services). */
    fun fillStremio(extra: List<Search.Title>?, primary: List<Search.Title>?) {
        if (extra!!.isEmpty()) return
        if (matches == null) matches = SearchMatches()
        val found = matches!!.compare(primary, extra)
        val cards = ArrayList<View>(extra.size)
        for (i in extra.indices) {
            if (found[i] < 0) cards.add(titleCard(extra.get(i)))
        }
        if (cards.isEmpty()) return
        val heading = list.getChildCount()
        stremioRow = addPosters(tr("On ", "") + Suggestions.stremioApp(a).name + tr("", " \u00fczerinde"), cards)
        stremioHeading = list.getChildAt(heading)
    }

    // Only called when Cinemeta arrived before JustWatch, so the entire
    // Cinemeta list is still displayed. Keep surviving views and their loads.
    private fun reconcileStremio(extra: List<Search.Title>?, primary: List<Search.Title>?) {
        val found = matches!!.compare(primary, extra)
        var removed = 0
        for (i in extra!!.indices.reversed()) {
            if (found[i] < 0) continue
            val card = stremioRow!!.getChildAt(i)
            val replacement = titleRow!!.getChildAt(found[i])
            if (sheetReturn === card) sheetReturn = replacement
            if (card.hasFocus()) replacement.requestFocus()
            stremioRow!!.removeViewAt(i)
            ++removed
        }
        if (removed == 0) return
        val count = stremioRow!!.getChildCount()
        if (count == 0) {
            list.removeView(stremioRow!!.getParent() as View)
            list.removeView(stremioHeading)
            stremioRow = null
            stremioHeading = null
        } else {
            val first = stremioRow!!.getChildAt(0)
            val last = stremioRow!!.getChildAt(count - 1)
            first.setNextFocusLeftId(first.getId())
            last.setNextFocusRightId(last.getId())
            (last.getLayoutParams() as LinearLayout.LayoutParams).rightMargin = 0
        }
    }

    // ---------------------------------------------------------------- cards

    /** An app's own banner in Apple's 5:3 card, name below; focus lifts it as on the Home Screen. */
    fun appCard(e: MainActivity.AppEntry): View {
        val w = a.homeGrid.tile
        val h = a.tileH
        val art = MainActivity.AppTile(a)
        if (e.dockArt != null)
            a.addDockArtwork(art, e, w, h)
        else {
            a.addAppArtwork(art, e, h)
            art.prepareDepth(null)
        }
        val cell = cell(art, w, h, e.label, Math.round(h * Ui.CARD_RADIUS))
        cell.setOnClickListener({ v ->
            Search.remember(a, currentQuery)
            a.launchAnimated(art, e)
        })
        return cell
    }

    fun actionCard(label: String?, glyph: String, run: Runnable): View {
        val w = a.homeGrid.tile
        val h = a.tileH
        val art = ImageView(a)
        art.setScaleType(ImageView.ScaleType.CENTER)
        art.setImageBitmap(Glyphs.get(glyph, a.dp(26f), Color.WHITE))
        art.setBackground(GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(-0xa5a5a0, -0xd3d3d0)))
        val cell = cell(art, w, h, label, Math.round(h * Ui.CARD_RADIUS))
        cell.setOnClickListener({ v ->
            Search.remember(a, currentQuery)
            run.run()
        })
        return cell
    }

    /** A movie or series poster (2:3) with the logos of up to three services that have it. */
    fun titleCard(t: Search.Title): View {
        val w = a.dp(96f)
        val h = a.dp(144f)
        val art = FrameLayout(a)
        art.setBackgroundColor(0x26FFFFFF)
        val poster = ImageView(a)
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP)
        art.addView(poster, a.match())
        var fallback: TextView? = null
        if (t.poster.isEmpty() || !work!!.showCached(poster, t.poster, w)) {
            fallback = a.text(12f, Ui.font(a, "semibold"), 0.85f)
            fallback.setText(t.title)
            fallback.setGravity(Gravity.CENTER)
            fallback.setPadding(a.dp(6f), 0, a.dp(6f), 0)
            art.addView(fallback, a.match())
        }
        var logos: LinearLayout? = null
        var n = 0
        for (o in t.offers) {
            if (n >= 3) break
            if (o.icon.isEmpty()) continue
            if (logos == null) {
                logos = LinearLayout(a)
                logos.setOrientation(LinearLayout.HORIZONTAL)
                logos.setPadding(a.dp(4f), 0, 0, a.dp(4f))
            }
            val li = ImageView(a)
            li.setScaleType(ImageView.ScaleType.FIT_CENTER)
            round(li, a.dp(4f))
            val llp = LinearLayout.LayoutParams(a.dp(20f), a.dp(20f))
            llp.rightMargin = a.dp(3f)
            logos.addView(li, llp)
            work!!.load(li, o.icon, a.dp(20f))
            n++
        }
        if (logos != null)
            art.addView(
                logos,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.START
                )
            )
        if (fallback != null && !t.poster.isEmpty()) work!!.enqueue(poster, t.poster, w, fallback)
        val label = if (t.year.isEmpty()) t.title else t.title.removeSuffix(" (${t.year})").removeSuffix(" · ${t.year}")
        val cell = cell(art, w, h, label, a.dp(8f), t.year)
        cell.setOnClickListener({ v -> showSheet(t, v) })
        return cell
    }

    internal fun catalogCard(hit: AppCatalogs.Hit, click: Runnable): View {
        if (work == null) work = SearchWork(this)
        val title = Search.Title().apply {
            title = hit.title
            year = hit.year
            poster = hit.poster
        }
        return titleCard(title).apply { setOnClickListener { click.run() } }
    }

    /** Keep app cards on the Home grid. Posters keep a shorter lift. */
    fun cell(art: View, w: Int, h: Int, label: String?, radius: Int, year: String = ""): View {
        // Android focuses the whole cell, including the caption. Pass the
        // actual navigation direction to the artwork before its lift starts.
        val cell = object : LinearLayout(a) {
            protected override fun onFocusChanged(gain: Boolean, dir: Int, old: android.graphics.Rect?) {
                if (gain && art is MainActivity.AppTile) {
                    val dx = if (dir == View.FOCUS_LEFT) -1 else if (dir == View.FOCUS_RIGHT) 1 else 0
                    val dy = if (dir == View.FOCUS_UP) -1 else if (dir == View.FOCUS_DOWN) 1 else 0
                    (art as MainActivity.AppTile).leanFrom(dx, dy)
                }
                super.onFocusChanged(gain, dir, old)
            }
        }
        cell.setOrientation(LinearLayout.VERTICAL)
        cell.setFocusable(true)
        cell.setClickable(true)
        cell.setClipChildren(false)
        val app = art is MainActivity.AppTile
        if (!app) round(art, radius)
        cell.addView(art, LinearLayout.LayoutParams(w, h))
        val l = Ui.tileCaption(a, app)
        if (art is FrameLayout && !app) {
            Ui.textSize(l, 12f)
            l.setSingleLine(false)
            l.maxLines = 2
        }
        l.setAlpha(0.68f)
        l.setText(label)
        val llp = LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        llp.topMargin = a.dp(6f)
        cell.addView(l, llp)
        if (year.isNotEmpty() && year != label) {
            val date = a.text(11f, Ui.font(a, "regular"), 0.6f)
            date.text = year
            date.gravity = Gravity.CENTER
            date.includeFontPadding = false
            date.setShadowLayer(0f, 0f, 0f, 0)
            cell.addView(date, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = a.dp(2f)
            })
        }
        val sheen = if (app) a.appHighlight(art, h) else Ui.cardSheen(radius.toFloat(), a.unit)
        cell.setOnFocusChangeListener({ v, has ->
            art.setForeground(if (has) sheen else null)
            if (app)
                MainActivity.animateAppFocus(art, has)
            else
                art.animate().scaleX(if (has) 1.1f else 1f).scaleY(if (has) 1.1f else 1f)
                    .setDuration(200).setInterpolator(MainActivity.FOCUS_CURVE).start()
            l.animate().alpha(if (has) 1f else 0.68f).translationY(if (has && app) TvGrid.focusExtra(h) else 0f)
                .setDuration(MainActivity.APP_FOCUS_MS.toLong()).setInterpolator(MainActivity.FOCUS_CURVE).start()
        })
        art.setPivotY(if (app) h / 2f else h.toFloat())
        art.setPivotX(w / 2f)
        return cell
    }

    fun chip(label: String, click: Runnable): View {
        val t = a.text(13f, Ui.font(a, "medium"), 1f)
        t.setText(label)
        t.setSingleLine(true)
        t.maxWidth = a.screenW - 2 * a.side
        t.ellipsize = TextUtils.TruncateAt.END
        t.setGravity(Gravity.CENTER)
        t.setShadowLayer(0f, 0f, 0f, 0)
        t.setPadding(a.dp(13f), 0, a.dp(13f), 0)
        t.setFocusable(true)
        t.setClickable(true)
        val bg = GradientDrawable()
        bg.setCornerRadius(a.dp(15f).toFloat())
        bg.setColor(0x26FFFFFF)
        t.setBackground(bg)
        t.setOnFocusChangeListener({ v, has ->
            bg.setColor(if (has) Color.WHITE else 0x26FFFFFF)
            t.setTextColor(if (has) Ui.INK else Color.WHITE)
            val scale = if (has) 1f + minOf(0.08f, a.dp(9f).toFloat() / v.width.coerceAtLeast(1)) else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(180).start()
        })
        t.setOnClickListener({ v -> click.run() })
        t.setLayoutParams(LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, a.dp(30f)))
        return t
    }

    fun round(v: View, r: Int) {
        v.setOutlineProvider(object : ViewOutlineProvider() {
            public override fun getOutline(view: View, o: Outline) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r.toFloat())
            }
        })
        v.setClipToOutline(true)
    }

    // ---------------------------------------------------------------- How to Watch sheet

    /**
     * The title's page, like the Apple TV app's: artwork behind, title, details and summary on
     * the left, and "How to Watch" with one button per app (Open when installed, Get otherwise).
     */
    fun showSheet(t: Search.Title, from: View) {
        if (closed) return
        if (!t.catalogOnly) Search.remember(a, currentQuery)
        sheetReturn = from
        val s = FrameLayout(a)
        s.setClickable(true)
        s.setBackgroundColor(-0xf4f4f1)
        val back = ImageView(a)
        back.setScaleType(ImageView.ScaleType.CENTER_CROP)
        s.addView(back, a.match())
        val scrim = View(a)
        scrim.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(-0xdf4f4f1, -0x33f4f4f1, 0x330B0B0F)
            )
        )
        s.addView(scrim, a.match())
        val art = if (!t.backdrop.isEmpty()) t.backdrop else t.poster
        if (!art.isEmpty()) work!!.load(back, art, Math.min(1280, a.screenW))

        val col = LinearLayout(a)
        col.setOrientation(LinearLayout.VERTICAL)
        col.setClipChildren(false)
        col.clipToPadding = false
        col.setPadding(a.side, a.dp(42f), a.side, a.dp(30f))
        val title = a.text(28f, Ui.font(a, "display"), 1f)
        title.setText(t.title)
        title.setMaxLines(2)
        title.setEllipsize(TextUtils.TruncateAt.END)
        col.addView(title, LinearLayout.LayoutParams(a.dp(520f), ViewGroup.LayoutParams.WRAP_CONTENT))
        val m = a.text(13f, Ui.font(a, "medium"), 0.75f)
        m.setText(
            Captions.movie(
                t.year,
                if (t.type == "tv") tr("Series", "Dizi") else tr("Movie", "Film"),
                t.genres,
                t.rating,
                true
            )
        )
        m.maxLines = 2
        m.ellipsize = TextUtils.TruncateAt.END
        val mlp = LinearLayout.LayoutParams(a.dp(540f), ViewGroup.LayoutParams.WRAP_CONTENT)
        mlp.topMargin = a.dp(6f)
        col.addView(m, mlp)
        if (!t.overview!!.isEmpty()) {
            val o = a.text(14f, Ui.font(a, "regular"), 0.85f)
            o.setText(t.overview)
            o.setMaxLines(if (t.offers.size > 3) 3 else 4)
            o.setEllipsize(TextUtils.TruncateAt.END)
            o.setLineSpacing(0f, 1.15f)
            val olp = LinearLayout.LayoutParams(a.dp(440f), ViewGroup.LayoutParams.WRAP_CONTENT)
            olp.topMargin = a.dp(12f)
            col.addView(o, olp)
        }
        val how = a.text(16f, Ui.font(a, "semibold"), 0.92f)
        how.setText(if (t.catalogOnly) tr("Search in an app", "Uygulamada ara")
            else tr("HOW TO WATCH", "NASIL \u0130ZLEN\u0130R"))
        how.setLetterSpacing(0.06f)
        val hlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        hlp.topMargin = a.dp(18f)
        hlp.bottomMargin = a.dp(if (t.catalogOnly) 4f else 10f)
        col.addView(how, hlp)
        var firstButton: View? = null
        if (t.catalogOnly) {
            val options = catalogs.choices(t.title)
            val row = LinearLayout(a)
            row.clipChildren = false
            row.clipToPadding = false
            row.setPadding(a.side, 0, a.side, 0)
            setItems(row, options)
            sheetChoices = row
            val scroll = SearchRail(a)
            scroll.setPadding(0, a.dp(8f), 0, a.dp(8f))
            scroll.addView(row)
            col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(48f)).apply {
                leftMargin = -a.side
                rightMargin = -a.side
            })
            firstButton = options.firstOrNull()
        }
        var i = 0
        while (i < t.offers.size && i < 5) {
            val b = offerButton(t, t.offers.get(i))
            if (i == 0) firstButton = b
            val blp = LinearLayout.LayoutParams(a.dp(440f), a.dp(40f))
            blp.bottomMargin = a.dp(8f)
            col.addView(b, blp)
            ++i
        }
        if (firstButton == null) {
            val none = a.text(14f, Ui.font(a, "regular"), 0.7f)
            none.setText(tr("Not streaming right now.", "\u015eu anda yay\u0131nda de\u011fil."))
            col.addView(none)
        }
        val details = ScrollView(a).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        s.addView(details, a.match())
        // A directional key must never enter the keyboard behind the sheet.
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        content.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        layer.addView(s, a.match())
        sheet = s
        s.setAlpha(0f)
        s.animate().alpha(1f).setDuration(220).start()
        if (firstButton != null)
            firstButton.requestFocus()
        else {
            s.setFocusable(true)
            s.requestFocus()
        }
    }

    /** [logo] Open in Prime Video ... Subscription, or Get JioHotstar for apps that aren't installed. */
    fun offerButton(t: Search.Title, o: Search.Offer): View {
        val b = LinearLayout(a)
        b.setOrientation(LinearLayout.HORIZONTAL)
        b.setGravity(Gravity.CENTER_VERTICAL)
        b.setFocusable(true)
        b.setClickable(true)
        b.setPadding(a.dp(8f), 0, a.dp(16f), 0)
        val bg = GradientDrawable()
        bg.setCornerRadius(a.dp(20f).toFloat())
        bg.setColor(0x33FFFFFF)
        b.setBackground(bg)
        val logo = ImageView(a)
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER)
        round(logo, a.dp(6f))
        val llp = LinearLayout.LayoutParams(a.dp(26f), a.dp(26f))
        llp.rightMargin = a.dp(10f)
        b.addView(logo, llp)
        if (!o.icon.isEmpty())
            work!!.load(logo, o.icon, a.dp(26f))
        else
            logo.setImageBitmap(Glyphs.get("present", a.dp(26f), Color.WHITE))
        val name = a.text(15f, Ui.font(a, "semibold"), 1f)
        name.setShadowLayer(0f, 0f, 0f, 0)
        name.setSingleLine(true)
        name.setEllipsize(TextUtils.TruncateAt.END)
        val have = o.installed()
        name.setText(if (have) tr("\u25b6  Open in " + o.service, "\u25b6  " + o.service + " ile A\u00e7") else tr("Get " + o.service, o.service + " \u0130ndir"))
        b.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val kind = a.text(12f, Ui.font(a, "medium"), 0.7f)
        kind.setSingleLine(true)
        kind.maxWidth = a.dp(202f)
        kind.ellipsize = TextUtils.TruncateAt.END
        kind.setShadowLayer(0f, 0f, 0f, 0)
        val notInstalled = tr("Not installed", "Y\u00fckl\u00fc de\u011fil")
        kind.setText(if (have) o.label() else if (o.label().isEmpty()) notInstalled else o.label() + "  \u00b7  " + notInstalled)
        b.addView(kind)
        b.setOnFocusChangeListener({ v, has ->
            bg.setColor(if (has) Color.WHITE else 0x33FFFFFF)
            name.setTextColor(if (has) Ui.INK else Color.WHITE)
            kind.setTextColor(if (has) Ui.INK else Color.WHITE)
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(180).setInterpolator(MainActivity.LIFT).start()
        })
        b.setPivotX(0f)
        b.setOnClickListener({ v ->
            if (o.installed()) {
                a.noteLaunched(o.pkg)
                Search.open(a, t, o)
            } else {
                Search.get(a, o)
            }
        })
        return b
    }

    fun closeSheet() {
        val s = sheet
        sheet = null
        if (s == null) return
        sheetChoices = null
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        content.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        s.animate().alpha(0f).setDuration(180).withEndAction({ layer.removeView(s) }).start()
        if (sheetReturn != null && sheetReturn!!.isAttachedToWindow())
            sheetReturn!!.requestFocus()
        else
            firstKey()!!.requestFocus()
        sheetReturn = null
    }

    // ---------------------------------------------------------------- keys and lifecycle

    /** Keys while search is open; false lets the framework move focus. */
    fun dispatch(ev: KeyEvent?): Boolean {
        val k = ev!!.getKeyCode()
        val down = ev.getAction() == KeyEvent.ACTION_DOWN
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
            if (!down) {
                if (sheet != null)
                    closeSheet()
                else
                    a.closeSearch()
            }
            return true
        }
        if (sheet != null) {
            if (sheetChoices != null) {
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) return true
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (down) moveAlong(sheetChoices!!, k)
                    return true
                }
                return false
            }
            return k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
        }
        if (k == KeyEvent.KEYCODE_DEL) {
            if (down) backspace()
            return true
        }
        if (k == KeyEvent.KEYCODE_SEARCH || k == KeyEvent.KEYCODE_VOICE_ASSIST) {
            if (!down && ev.getRepeatCount() == 0) {
                if (mic != null) mic!!.requestFocus()
                listen()
            }
            return true
        }
        if (down && k != KeyEvent.KEYCODE_DPAD_CENTER && k != KeyEvent.KEYCODE_ENTER) {
            val ch = ev.getUnicodeChar()
            if (ch > 0 && !Character.isISOControl(ch)) { // a hardware keyboard, or the remote's digits
                type((ch.toChar()).toString().lowercase())
                return true
            }
        }
        val f = a.getCurrentFocus()
        if (f != null && f.getParent() === keys) lastKey = f
        if (mic != null && k == KeyEvent.KEYCODE_DPAD_UP && f != null && f.getParent() === keys) {
            if (down) mic!!.requestFocus()
            return true
        }
        if (f === mic && mic != null) {
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) lastKey!!.requestFocus()
                return true
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) return true
        }
        // Down from any keyboard key enters the first result.
        if (k == KeyEvent.KEYCODE_DPAD_DOWN && f != null && f.getParent() === keys) {
            if (down) {
                val first = firstResult()
                if (first != null) first.requestFocus()
            }
            return true
        }
        if (f != null && isInside(f, list)) {
            val row = f.parent as? LinearLayout ?: return false
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) moveAlong(row, k)
                return true
            }
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) moveBetween(row, f, k == KeyEvent.KEYCODE_DPAD_DOWN)
                return true
            }
        }
        return false
    }

    private fun moveAlong(row: LinearLayout, key: Int) {
        val next = row.indexOfChild(row.focusedChild) + if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
        if (next in 0 until row.childCount) row.getChildAt(next).requestFocus()
    }

    private fun moveBetween(row: LinearLayout, from: View, forward: Boolean) {
        val rail = row.parent as? SearchRail ?: return
        val step = if (forward) 1 else -1
        val x = from.left + from.width / 2 - rail.scrollX
        var i = list.indexOfChild(rail) + step
        while (i in 0 until list.childCount) {
            val next = (list.getChildAt(i) as? SearchRail)?.getChildAt(0) as? LinearLayout
            if (next != null) {
                var best: View? = null
                var distance = Int.MAX_VALUE
                val origin = (next.parent as View).scrollX
                for (j in 0 until next.childCount) {
                    val item = next.getChildAt(j)
                    if (!item.isFocusable) continue
                    val dx = kotlin.math.abs(item.left + item.width / 2 - origin - x)
                    if (dx < distance) {
                        distance = dx
                        best = item
                    }
                }
                if (best?.requestFocus() == true) return
            }
            i += step
        }
        if (!forward) {
            results.scrollTo(0, 0)
            lastKey?.requestFocus()
        }
    }

    fun firstRow(): LinearLayout? {
        for (i in 0 until list.getChildCount()) {
            val c = list.getChildAt(i)
            if (c is HorizontalScrollView) {
                val row = (c as HorizontalScrollView).getChildAt(0) as LinearLayout
                if (row.getChildCount() > 0 && row.getChildAt(0).isFocusable()) return row
            }
        }
        return null
    }

    fun firstResult(): View? {
        val r = firstRow()
        return if (r == null) null else r.getChildAt(0)
    }

    fun close() {
        a.closeSearch()
    }

    fun trimPosters() {
        if (work != null) work!!.trimPosters()
    }

    /** Stops work and frees images; the layer itself is removed by MainActivity. */
    fun release() {
        closed = true
        catalogs.stop()
        if (recognizer != null) {
            recognizer!!.destroy()
            recognizer = null
        }
        a.handler.removeCallbacks(fetch)
        if (work != null) work!!.close()
        work = null
        matches = null
        cache.clear()
        stremioCache.clear()
        local.reset(0)
        commandCache = null
        commandLanguage = null
    }

    companion object {

        const val REQ_VOICE: Int = 7301
        const val REQ_MIC: Int = 7302
        const val DEBOUNCE_MS: Long = 350
        const val LATIN: String = "abcdefghijklmnopqrstuvwxyz"
        const val CYRILLIC: String = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
        const val TURKISH: String = "abc\u00e7defg\u011fh\u0131ijklmno\u00f6prs\u015ftu\u00fcvyzqwx"
        const val DIGITS: String = "1234567890.-'&:!?"
        val HINDI: String = (
            "\u0905\u0906\u0907\u0908\u0909\u090a\u090f\u0910\u0913\u0914" +
                "\u0915\u0916\u0917\u0918\u091a\u091b\u091c\u091d\u091f\u0920\u0921\u0922\u0923" +
                "\u0924\u0925\u0926\u0927\u0928\u092a\u092b\u092c\u092d\u092e\u092f\u0930\u0932\u0935" +
                "\u0936\u0937\u0938\u0939\u093e\u093f\u0940\u0941\u0942\u0947\u0948\u094b\u094c\u0902\u094d"
            )

        fun isInside(v: View?, parent: View): Boolean {
            var p: Any? = v
            while (p is View) {
                if (p === parent) return true
                p = (p as View).getParent()
            }
            return false
        }
    }
}
