package com.dmamontov.tvoshome

import android.content.Context
import android.os.Build
import java.util.Locale

/** The searchable data and the on-device approval rules intentionally have different lifetimes. */
internal class TVCompatibility(
    val catalog: List<CleanYourTv.ModelEntry>,
    val metadata: Map<String, Pair<String,String>>,
    private val hardware: Hardware
) {
    data class Hardware(val brand:String, val manufacturer:String, val model:String, val board:String,
        val product:String, val sdk:Int, val release:String, val display:String)
    enum class Capability { VERIFIED, NEEDS_ACCESS, PARTIAL, UNKNOWN, BLOCKED }
    private fun String.hasId(s:String):Boolean {
        if(s.length<3) return false
        return Regex("(?<![a-z0-9])"+Regex.escape(s.lowercase(Locale.ROOT))+"(?![a-z0-9])")
            .containsMatchIn(lowercase(Locale.ROOT))
    }
    private val exact = catalog.filter { m ->
        val info=metadata[m.slug] ?: return@filter false
        val brand=listOf(hardware.brand,hardware.manufacturer).any { it.equals(info.first,true) }
        brand && m.headerMeta.hasId(hardware.model) &&
            Regex("(?<![0-9])"+Regex.escape(hardware.release.substringBefore('.'))+"(?![0-9])").containsMatchIn(info.second)
    }
    val candidate = exact.singleOrNull()
    fun sameBrand(m:CleanYourTv.ModelEntry):Boolean =
        metadata[m.slug]?.first?.let { it.equals(hardware.brand,true) || it.equals(hardware.manufacturer,true) }==true

    fun supported(m:CleanYourTv.ModelEntry?, present:Map<String,Boolean>):Boolean {
        if (!NativeCore.READY || m==null || candidate?.slug!=m.slug) return false
        val h=hardware
        // Explicit tuple from the audited PI.5925 profile. Catalog entries alone never approve a device.
        val approved=m.slug=="xiaomi-mitv-mssp1" && h.brand.equals("Xiaomi",true) &&
            h.manufacturer.equals("Xiaomi",true) && h.model.equals("MiTV-MSSP1",true)
        val fw=h.display.substringBefore(' ')
        return OptimizerPolicy.confidence(m.headerMeta.hasId(h.model),sameBrand(m),
            h.board=="nino" && m.headerMeta.hasId(h.board),h.product=="nino",
            fw=="PI.5925" && m.headerMeta.hasId(fw),h.sdk==28,exact.size!=1,
            m.packages.count { it in present },m.packages.size,approved)==2
    }

    companion object {
        fun load(c:Context):TVCompatibility {
            val metadata=c.assets.open("cleanyourtv/devices.tsv").bufferedReader().useLines { lines ->
                lines.associate { line ->
                    val cols=line.split('\t')
                    cols[0] to (cols[1] to cols[2])
                }
            }
            return TVCompatibility(CleanYourTv.loadIndex(c).orEmpty(),metadata,
                Hardware(Build.BRAND,Build.MANUFACTURER,Build.MODEL,Build.DEVICE,Build.PRODUCT,
                    Build.VERSION.SDK_INT,Build.VERSION.RELEASE,Build.DISPLAY))
        }
    }
}
