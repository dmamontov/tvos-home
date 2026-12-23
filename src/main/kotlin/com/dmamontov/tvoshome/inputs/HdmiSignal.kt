package com.dmamontov.tvoshome

import android.media.tv.TvInputManager
import android.view.View
import android.widget.TextView

/** The dock and both input pickers share one event subscription while attached. */
internal class HdmiSignal(val port: Inputs.Input) :
    ControlPanelOverlay.Status, View.OnAttachStateChangeListener {
    private var target: View? = null

    override fun get(): String = when (HomePlan.hdmi(port.state)) {
        HomePlan.PLAYING -> I18n.s(target?.context, "HDMI connected", "Bağlı")
        HomePlan.PAUSED -> I18n.s(target?.context, "HDMI standby", "Beklemede")
        HomePlan.DISCONNECTED -> I18n.s(target?.context, "HDMI disconnected", "Bağlı değil")
        else -> ""
    }

    fun attach(view: View) {
        target = view
        render(port.state)
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    fun detach() {
        val view = target ?: return
        view.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(view)
        target = null
    }

    private fun render(state: Int) {
        port.state = state
        when (val view = target) {
            is MainActivity.AppTile -> {
                view.indicator = HomePlan.hdmi(state)
                val name = view.entry?.label.orEmpty()
                view.contentDescription = if (view.indicator == HomePlan.OFF) name else "$name, " + get()
            }
            is TextView -> {
                view.text = get()
                view.visibility = if (view.text.isEmpty()) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onViewAttachedToWindow(v: View) {
        val id = port.id ?: return
        if (!Watch.live.add(this)) return
        try {
            if (Watch.manager == null) {
                val service = v.context.applicationContext.getSystemService(TvInputManager::class.java) ?: return
                service.registerCallback(Watch, v.handler)
                Watch.manager = service
            }
            render(Watch.manager!!.getInputState(id))
        } catch (_: RuntimeException) { render(-1) }
    }

    override fun onViewDetachedFromWindow(v: View) {
        if (!Watch.live.remove(this) || Watch.live.isNotEmpty()) return
        try { Watch.manager?.unregisterCallback(Watch) } catch (_: RuntimeException) {}
        Watch.manager = null
    }

    private object Watch : TvInputManager.TvInputCallback() {
        val live = android.util.ArraySet<HdmiSignal>()
        var manager: TvInputManager? = null
        override fun onInputStateChanged(inputId: String, state: Int) {
            for (i in 0 until live.size) {
                val signal = live.valueAt(i)
                if (inputId == signal.port.id) signal.render(state)
            }
        }
        override fun onInputRemoved(inputId: String) {
            onInputStateChanged(inputId, TvInputManager.INPUT_STATE_DISCONNECTED)
        }
        override fun onInputAdded(inputId: String) {
            val state = try { manager?.getInputState(inputId) } catch (_: RuntimeException) { null }
            onInputStateChanged(inputId, state ?: -1)
        }
    }
}
