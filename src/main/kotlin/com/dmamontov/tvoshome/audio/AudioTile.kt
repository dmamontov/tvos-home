package com.dmamontov.tvoshome

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.TextView

/** Reflect the media output while Control Center is on screen, including when
 * its parent is temporarily hidden behind the device list. No discovery here. */
class AudioTile(private val tile: View, private val icon: ImageView, private val subtitle: TextView?, private val title: String?, private val size: Int, unit: Float) : AudioDeviceCallback(), View.OnAttachStateChangeListener {
    private val inset: Int
    private val padding: Int
    private val manager: AudioManager?
    private var registered: Boolean = false
    private var route: String? = null
    private var headphones: Boolean = false

    init {
        this.inset = Math.round(unit * 4)
        this.padding = tile.getPaddingLeft()
        manager = tile.getContext().getSystemService<AudioManager>(AudioManager::class.java)
    }

    public override fun onViewAttachedToWindow(v: View) {
        if (manager == null) return
        try {
            manager.registerAudioDeviceCallback(this, null)
            registered = true
        } catch (ignored: RuntimeException) {}

        refresh()
    }

    public override fun onViewDetachedFromWindow(v: View) {
        if (!registered) return
        registered = false
        try {
            manager!!.unregisterAudioDeviceCallback(this)
        } catch (ignored: RuntimeException) {}
    }

    public override fun onAudioDevicesAdded(devices: Array<AudioDeviceInfo>) {
        refresh()
    }
    public override fun onAudioDevicesRemoved(devices: Array<AudioDeviceInfo>) {
        refresh()
    }

    private fun refresh() {
        if (!tile.isAttachedToWindow()) return
        try {
            for (d in manager!!.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                val type = d.getType()
                if ((
                    type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        type == AudioDeviceInfo.TYPE_BLE_SPEAKER || type == AudioDeviceInfo.TYPE_HEARING_AID
                    )
                ) {
                    showOutput(d)
                    return
                }
            }
        } catch (unavailable: RuntimeException) {
            return
        }

        if (route == null) return
        route = null
        icon.setBackground(null)
        icon.setPadding(0, 0, 0, 0)
        icon.setImageBitmap(Glyphs.get("audio", size, Color.WHITE))
        if (tile.isFocused())
            icon.setColorFilter(Ui.INK)
        else
            icon.clearColorFilter()
        subtitle!!.setVisibility(View.GONE)
        tile.setPadding(padding, 0, tile.getPaddingRight(), 0)
        tile.setContentDescription(title + ", " + ControlPanelOverlay.audioState(tile.getContext()))
    }

    private fun showOutput(d: AudioDeviceInfo) {
        val context = tile.getContext()
        val product = d.getProductName()
        var name: String? = if (product == null) "" else product.toString()
        var headset = (d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET || d.getType() == AudioDeviceInfo.TYPE_HEARING_AID)
        if (Build.VERSION.SDK_INT >= 28 && AudioAccessActivity.canConnect(context)) {
            // Some TV firmware gives every media port the same generic name.
            val address = d.getAddress()
            if (BluetoothAdapter.checkBluetoothAddress(address)) {
                try {
                    val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address)
                    val label = device.getName()
                    if (label != null && !label.trim({ it <= ' ' }).isEmpty()) name = label
                    val cls = device.getBluetoothClass()
                    if (cls != null)
                        headset = headset or (AudioDevices.kind(cls.getDeviceClass(), true, false, true) == AudioDevices.Kind.HEADPHONES)
                } catch (unavailable: RuntimeException) { /* Keep the audio port's public name. */ }
            }
        }
        if (name!!.isEmpty() || BluetoothAdapter.checkBluetoothAddress(name)) name = "Bluetooth"
        if (headset == headphones && name == route) return
        headphones = headset
        route = name
        val glyph = if (headset) "headphones" else "speaker"
        val disk = GradientDrawable()
        disk.setShape(GradientDrawable.OVAL)
        disk.setColor(-0xf57b01)
        icon.setBackground(disk)
        icon.setPadding(inset, inset, inset, inset)
        icon.setImageBitmap(Glyphs.get(glyph, size - 2 * inset, Color.WHITE))
        icon.clearColorFilter()
        tile.setPadding(padding - inset, 0, tile.getPaddingRight(), 0)
        val label = AudioDevices.shortName(name)
        subtitle!!.setTextScaleX(1f)
        val available = tile.getLayoutParams().width.toFloat() - tile.getPaddingRight().toFloat() - size * 1.56f
        val measured = subtitle.getPaint().measureText(label)
        if (measured > available * .91f)
            subtitle.setTextScaleX(Math.max(.82f, available * .91f / measured))
        subtitle.setText(label)
        subtitle.setVisibility(View.VISIBLE)
        tile.setContentDescription(title + ", " + name + ", " + I18n.s(context, "Connected", "Bağlı"))
    }
}
