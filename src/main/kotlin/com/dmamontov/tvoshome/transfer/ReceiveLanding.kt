package com.dmamontov.tvoshome

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.dmamontov.tvoshome.present.Qr

/** File-specific content for the receiver, independent of the listening socket. */
class ReceiveLanding(context: Context) : ReceiverLanding(context, "receive", I18n.s(context, "Receive files", "Dosya al")) {
    private val caption: TextView
    private val address: TextView
    private val detail: TextView
    private val qr: ImageView
    private val progress: ProgressBar
    private var pin: String? = null
    private var formattedTotal: String? = null
    private var percent: Int = 0

    init {
        detail = label("medium", 12f, -0x15000001)
        detail.setGravity(Gravity.RIGHT or Gravity.CENTER_VERTICAL)
        detail.setSingleLine()
        detail.setHorizontallyScrolling(false)
        detail.setEllipsize(TextUtils.TruncateAt.MIDDLE)
        place(detail, px(400f), px(22f), Gravity.RIGHT or Gravity.TOP, 46, 69)

        caption = label("medium", 15f, -0x14000001)
        caption.setSingleLine()
        caption.setEllipsize(TextUtils.TruncateAt.MIDDLE)
        place(caption, px(600f), px(25f), Gravity.LEFT or Gravity.BOTTOM, 46, 160)
        address = label("semibold", 17f, Color.WHITE)
        address.setTextDirection(android.view.View.TEXT_DIRECTION_LTR)
        place(address, px(600f), px(24f), Gravity.LEFT or Gravity.BOTTOM, 46, 68)

        qr = ImageView(context)
        qr.setScaleType(ImageView.ScaleType.CENTER)
        val paper = GradientDrawable()
        paper.setColor(Color.WHITE)
        paper.setCornerRadius(px(15f).toFloat())
        qr.setBackground(paper)
        // Keep the same centerline when Close changes to Open Downloads.
        controls.setMinimumWidth(px(180f))
        val tile = LinearLayout.LayoutParams(px(QR_SIZE.toFloat()), px(QR_SIZE.toFloat()))
        tile.bottomMargin = px(18f)
        controls.addView(qr, 0, tile)

        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
        progress.setMax(1000)
        progress.setProgressTintList(ColorStateList.valueOf(Color.WHITE))
        progress.setIndeterminateTintList(ColorStateList.valueOf(Color.WHITE))
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x48FFFFFF))
        place(progress, px(460f), px(14f), Gravity.LEFT or Gravity.BOTTOM, 46, 72)
        reset()
    }

    private fun tr(en: String, turkish: String): String {
        return I18n.s(getContext(), en, turkish)
    }

    fun reset() {
        pin = null
        formattedTotal = null
        qr.setImageDrawable(null)
        qr.setVisibility(android.view.View.GONE)
        progress.setVisibility(android.view.View.GONE)
        detail.setText(null)
        address.setText(null)
        caption.setText(null)
        title.setContentDescription(null)
        title.setLetterSpacing(-0.02f)
        title.setText(tr("Files", "Dosyalar"))
        hint.setText(null)
        action.setText(tr("Close", "Kapat"))
        badge(tr("Loading…", "Yükleniyor…"), ReceiverLanding.STARTING)
    }

    fun error(message: String) {
        unavailable()
        hint.setGravity(Gravity.LEFT or Gravity.CENTER_VERTICAL)
        hint.setText(message)
        action.requestFocus()
    }

    fun ready(url: String, code: String) {
        pin = code
        address.setText(url)
        // The paper adds a white margin around the bitmap's own quiet zone.
        qr.setImageBitmap(Qr.bitmap(url + "#" + code, px((QR_SIZE - 10).toFloat()), 1))
        showConnection()
        badge(tr("Waiting for files", "Dosya bekleniyor"), ReceiverLanding.READY)
        detail.setText(tr("Downloads · Closes after 10 min idle", "İndirilenler · 10 dk sonra kapanır"))
    }

    private fun showConnection() {
        formattedTotal = null
        progress.setVisibility(android.view.View.GONE)
        qr.setVisibility(android.view.View.VISIBLE)
        address.setVisibility(android.view.View.VISIBLE)
        caption.setText(tr("Connection code", "Bağlantı kodu"))
        title.setLetterSpacing(ReceiverLanding.CODE_SPACING)
        title.setText(pin!!.substring(0, 3) + " " + pin!!.substring(3))
        title.setContentDescription(pin)
        hint.setGravity(Gravity.LEFT or Gravity.BOTTOM)
        hint.setText(
            tr(
                "Scan the QR code or open this address in Safari on the same network.",
                "Aynı ağda QR kodunu tarayın veya bu adresi Safari’de açın."
            )
        )
    }

    fun transferring(name: String, count: Long, total: Long) {
        if (progress.getVisibility() != android.view.View.VISIBLE) {
            qr.setVisibility(android.view.View.GONE)
            address.setVisibility(android.view.View.GONE)
            detail.setText(null)
            caption.setText(name)
            title.setContentDescription(null)
            title.setLetterSpacing(-0.02f)
            badge(tr("Downloads", "İndirilenler"), ReceiverLanding.BUSY)
            action.setText(tr("Cancel transfer", "Aktarımı iptal et"))
            progress.setIndeterminate(total <= 0)
            formattedTotal = if (total > 0) Formatter.formatFileSize(getContext(), total) else null
            percent = -1
            if (total <= 0) hint.setText(null)
            progress.setVisibility(android.view.View.VISIBLE)
        }
        val size = Formatter.formatFileSize(getContext(), count)
        if (total > 0) {
            val fraction = (1000.0 * count / total).toInt()
            progress.setProgress(fraction)
            if (percent != fraction / 10) {
                percent = fraction / 10
                title.setText(percent.toString() + "%")
            }
            hint.setText(size + " / " + formattedTotal)
        } else {
            title.setText(size)
        }
    }

    fun finished(name: String, saved: Boolean, result: Int, canOpen: Boolean) {
        showConnection()
        detail.setText(name)
        if (saved)
            badge(tr("Saved to Downloads", "İndirilenler’e kaydedildi"), ReceiverLanding.READY)
        else if (result == 403)
            badge(tr("Declined", "Reddedildi"), ReceiverLanding.STARTING)
        else if (result == 507)
            badge(tr("Not enough space", "Yeterli alan yok"), ReceiverLanding.ERROR)
        else
            badge(tr("Transfer interrupted", "Aktarım kesildi"), ReceiverLanding.ERROR)
        action.setText(if (canOpen) tr("Open Downloads", "İndirilenler’i aç") else tr("Close", "Kapat"))
    }

    companion object {
        private const val QR_SIZE: Int = 154
    }
}
