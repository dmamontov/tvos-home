package com.dmamontov.tvoshome

import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** One visual treatment for home prompts, retaining the platform's IME and dialog lifecycle. */
class TvDialog(context: Context) : AlertDialog.Builder(context, R.style.TelevisionDialog) {
    private val unit: Float
    private var hasChoices: Boolean = false
    private var hasCustomView: Boolean = false
    private var stackedActions: Boolean = false
    private val backdrop: MainActivity.LiquidGlass.Backdrop?

    init {
        unit = Ui.unit(context)
        backdrop = if (context is MainActivity) (context as MainActivity).glassSource else MainActivity.LiquidGlass.Backdrop({ Ui.systemField() })
    }

    private fun dp(size: Float): Int {
        return Math.round(unit * size)
    }

    fun stackActions(): TvDialog {
        stackedActions = true
        return this
    }

    private fun layoutActionColumn(window: Window?, primary: Button?, close: Button?) {
        // Keep the native buttons and their callbacks. A single column prevents
        // the platform button bar from reordering the rows when the label changes.
        val bar = close!!.getParent() as ViewGroup
        val rows = LinearLayout(getContext())
        rows.setOrientation(LinearLayout.VERTICAL)
        bar.removeView(primary)
        bar.removeView(close)
        for (i in 0 until bar.getChildCount()) bar.getChildAt(i).setVisibility(View.GONE)
        bar.setPadding(dp(13f), dp(6f), dp(13f), dp(13f))
        bar.addView(rows, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        primary!!.setGravity(Gravity.CENTER)
        close.setGravity(Gravity.CENTER)
        val top = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        top.bottomMargin = dp(7f)
        rows.addView(primary, top)
        rows.addView(close, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        window!!.setLayout(dp(296f), ViewGroup.LayoutParams.WRAP_CONTENT)
        close.requestFocus()
    }

    private fun styleButtonBar(bar: ViewGroup, compact: Boolean) {
        // On Mi TV the bottom-aligned Material bar applies a baseline offset
        // on top of the margins, pushing even idle buttons above its padding.
        if (bar is LinearLayout) (bar as LinearLayout).setBaselineAligned(false)
        bar.setClipToPadding(false)
        bar.setClipChildren(false)
        val side = dp((if (compact) 9 else 12).toFloat())
        bar.setPaddingRelative(side, dp(6f), side, dp((if (compact) 11 else 10).toFloat()))
    }

    public override fun setTitle(title: CharSequence?): TvDialog {
        val heading = TextView(getContext())
        heading.setText(title)
        heading.setTextColor(Ui.FOCUS)
        Ui.type(heading, "semibold", 15f)
        heading.setIncludeFontPadding(false)
        heading.setPadding(dp(23f), dp(21f), dp(23f), dp(8f))
        setCustomTitle(heading)
        return this
    }

    public override fun setView(view: View?): TvDialog {
        hasCustomView = view != null
        super.setView(view)
        return this
    }

    public override fun setItems(values: Array<out CharSequence>, click: DialogInterface.OnClickListener): AlertDialog.Builder {
        return setRows(java.util.Arrays.asList<CharSequence>(*values), click)
    }

    fun setRows(values: List<CharSequence>, click: DialogInterface.OnClickListener): AlertDialog.Builder {
        hasChoices = true
        return setAdapter(
            object : ArrayAdapter<CharSequence>(getContext(), 0, values) {
                public override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                    var label: TextView? = recycled as TextView?
                    if (label == null) {
                        label = TextView(getContext())
                        label.setGravity(Gravity.CENTER_VERTICAL)
                        label.setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
                        label.setMinHeight(dp(36f))
                        label.setTypeface(Ui.font(getContext(), "medium"))
                        Ui.textSize(label, 13.5f)
                        val states = arrayOf<IntArray>(intArrayOf(android.R.attr.state_pressed), intArrayOf(android.R.attr.state_selected), intArrayOf())
                        label.setTextColor(ColorStateList(states, intArrayOf(Ui.INK, Ui.INK, Ui.FOCUS)))
                        val bg = StateListDrawable()
                        for (state in states) {
                            val row = GradientDrawable()
                            row.setCornerRadius(dp(18f).toFloat())
                            row.setColor(if (state.size == 0) Ui.ROW else Ui.FOCUS)
                            bg.addState(state, row)
                        }
                        label.setBackground(bg)
                    }
                    label.setText(getItem(position))
                    return label
                }
            },
            click
        )
    }

    public override fun create(): AlertDialog {
        val dialog = super.create()
        val window = dialog.getWindow()
        if (window != null) {
            val size = Ui.screen(getContext())
            val glass = MainActivity.LiquidGlass(
                dp(31f).toFloat(),
                -0x26deddd9,
                if (backdrop != null) backdrop else MainActivity.LiquidGlass.Backdrop({ Ui.systemField() }),
                size.x,
                size.y,
                unit
            )
            glass.lens = dp(2f).toFloat()
            glass.rimStrength = 0.46f
            glass.rim.setStrokeWidth(Math.max(1, dp(0.7f)).toFloat())
            window.setBackgroundDrawable(glass)
        }
        dialog.setOnShowListener({ ignored ->
            val message = dialog.findViewById<TextView>(android.R.id.message)
            val hasMessage = message != null && message.length() > 0
            if (hasMessage) {
                Ui.type(message, "regular", 12.5f)
                message!!.setTextColor(-0x21000001)
                message.setIncludeFontPadding(false)
                message.setLineSpacing(0f, 1.06f)
                message.setPadding(dp(23f), 0, dp(23f), dp(12f))
            }
            val list = dialog.getListView()
            if (list != null && hasChoices) {
                list.setSelector(ColorDrawable(Color.TRANSPARENT))
                list.setDivider(ColorDrawable(Color.TRANSPARENT))
                list.setDividerHeight(dp(5f))
                list.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                list.setVerticalScrollBarEnabled(false)
                if (list.getCount() >= 8 && dialog.getWindow() != null) {
                    dialog.getWindow()!!.setLayout(dp(430f), dp(416f))
                }
            }
            var action: Button? = null
            var count = 0
            for (id in intArrayOf(DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_POSITIVE)) {
                val b = dialog.getButton(id)
                // INVISIBLE actions still occupy a row while their state is loading.
                if ((
                    b == null || b.getVisibility() == View.GONE ||
                        (!stackedActions && b.getVisibility() != View.VISIBLE)
                    )
                )
                    continue
                count++
                action = b
                Ui.type(b, "medium", 13.5f)
                b.setAllCaps(false)
                b.setIncludeFontPadding(false)
                b.setStateListAnimator(null)
                b.setMinimumHeight(dp(36f))
                b.setMinHeight(dp(36f))
                b.setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
                if (stackedActions) continue // Highlight with colour, keeping both edges aligned.
                val initialScale = if (b.isFocused()) BUTTON_FOCUS_SCALE else 1f
                b.setScaleX(initialScale)
                b.setScaleY(initialScale)
                b.setOnFocusChangeListener({ v, focused ->
                    val scale = if (focused) BUTTON_FOCUS_SCALE else 1f
                    v.animate().scaleX(scale).scaleY(scale).setDuration(150)
                        .setInterpolator(MainActivity.FOCUS_CURVE).start()
                })
                if (b.getLayoutParams() is ViewGroup.MarginLayoutParams) {
                    val lp = b.getLayoutParams() as ViewGroup.MarginLayoutParams
                    lp.setMargins(dp(4f), dp(2f), dp(4f), dp(2f))
                    b.setLayoutParams(lp)
                }
            }
            if (action == null) return@setOnShowListener
            if (stackedActions && window != null) {
                val primary = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                val close = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
                val neutral = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
                if ((
                    primary != null && close != null && (neutral == null || neutral.getVisibility() == View.GONE) &&
                        primary.getParent() is ViewGroup &&
                        primary.getParent() === close.getParent()
                    )
                ) {
                    layoutActionColumn(window, primary, close)
                    return@setOnShowListener
                }
            }
            val compact = (
                window != null && !hasCustomView && list == null && hasMessage &&
                    message!!.length() <= 240 && count == 1 && action.length() <= 24
                )
            if (action.getParent() is ViewGroup)
                styleButtonBar(action.getParent() as ViewGroup, compact)
            if (compact) {
                window!!.setLayout(dp(252f), ViewGroup.LayoutParams.WRAP_CONTENT)
                // On TV the message ScrollView can take the initial focus.
                // Reserve it for the only action on short, read-only notices.
                val only = action
                only.setFocusable(true)
                only.post({ if (dialog.isShowing() && only.isEnabled()) only.requestFocus() })
                val lp = action.getLayoutParams()
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                action.setLayoutParams(lp)
            }
        })
        return dialog
    }

    companion object {
        private const val BUTTON_FOCUS_SCALE: Float = 1.045f
    }
}
