package com.dmamontov.tvoshome

/** Design units for the expanded forecast. All five days share one thermometer. */
class ForecastLayout(data: Weather.Data) {

    val hours: Int
    val days: Int
    val upperHeight: Int
    val lowerHeight: Int
    val min: Int
    val max: Int

    // First four slots carry the scale and current position. Four per day
    // carry both range positions and colours, followed by six hour centres.
    private val graph: IntArray = IntArray(4 + 4 * DAYS + HOURS)

    init {
        hours = Math.min(HOURS, data.hours.size)
        days = Math.min(DAYS, data.days.size)
        upperHeight = CURRENT + (if (hours > 0) HOURLY else 0) + (if (days == 0) FOOTER else 0)
        lowerHeight = if (days == 0) 0 else HEADING + days * ROW + FOOTER
        val fahrenheit = "mph" == data.windUnit
        graph[0] = data.temp
        graph[1] = data.min
        graph[2] = data.max
        for (i in 0 until days) {
            val day = data.days.get(i)
            graph[4 + 4 * i] = day.min
            graph[5 + 4 * i] = day.max
        }
        if (NativeCore.READY && graph0(graph, hours, days, fahrenheit)) {
            min = graph[0]
            max = graph[1]
        } else {
            var lo = data.temp
            var hi = data.temp
            for (i in 0 until days) {
                lo = Math.min(lo, graph[4 + 4 * i])
                hi = Math.max(hi, graph[5 + 4 * i])
            }
            min = lo
            max = hi
            graph[2] = java.lang.Float.floatToRawIntBits(position(data.temp))
            for (i in 0 until days) {
                val p = 4 + 4 * i
                val a = if (i == 0) data.min else graph[p]
                val b = if (i == 0) data.max else graph[p + 1]
                graph[p] = java.lang.Float.floatToRawIntBits(position(a))
                graph[p + 1] = java.lang.Float.floatToRawIntBits(position(b))
                graph[p + 2] = colorFallback(a, fahrenheit)
                graph[p + 3] = colorFallback(b, fahrenheit)
            }
            for (i in 0 until hours)
                graph[24 + i] = java.lang.Float.floatToRawIntBits(PAD + (WIDTH - 2f * PAD) * (i + .5f) / hours)
        }
    }
    fun current(): Float {
        return java.lang.Float.intBitsToFloat(graph[2])
    }
    fun left(day: Int): Float {
        return java.lang.Float.intBitsToFloat(graph[4 + 4 * day])
    }
    fun right(day: Int): Float {
        return java.lang.Float.intBitsToFloat(graph[5 + 4 * day])
    }
    fun lowColor(day: Int): Int {
        return graph[6 + 4 * day]
    }
    fun highColor(day: Int): Int {
        return graph[7 + 4 * day]
    }

    fun hourCenter(index: Int): Float {
        return java.lang.Float.intBitsToFloat(graph[24 + index])
    }

    fun position(temperature: Int): Float {
        if (min == max) return (TRACK_LEFT + TRACK_RIGHT) * .5f
        // Keep the rounded caps inside the dim track, even for a single value.
        val fraction = (temperature - min) / (max - min).toFloat()
        return TRACK_LEFT + THICKNESS * .5f + fraction * (TRACK_RIGHT - TRACK_LEFT - THICKNESS)
    }

    companion object {
        // Both entry points use the compact size. Rasterize directly at the target scale.
        const val SCALE: Float = .82f
        const val WIDTH: Int = 400
        const val PAD: Int = 20
        const val GAP: Int = 9
        const val HOURS: Int = 6
        const val DAYS: Int = 5
        const val CURRENT: Int = 126
        const val HOURLY: Int = 74
        const val HEADING: Int = 35
        const val ROW: Int = 38
        const val FOOTER: Int = 32
        val HEIGHT: Int = CURRENT + HOURLY + GAP + HEADING + DAYS * ROW + FOOTER
        const val TRACK_LEFT: Float = 196f
        val TRACK_RIGHT: Float = (WIDTH - 69).toFloat()
        const val THICKNESS: Float = 5f

        @JvmStatic private external fun graph0(graph: IntArray, hours: Int, days: Int, fahrenheit: Boolean): Boolean

        // Distinguish freezing days, too. Use the same colours for equivalent °C and °F.
        private val STOPS: IntArray = intArrayOf(-24, -12, 0, 9, 16, 22, 28, 35)
        private val COLORS: IntArray = intArrayOf(-0x6e7501, -0xad7101, -0xa83401, -0xaf2333, -0x691b89, -0x625aa, -0x5cc9, -0x9cb4)

        fun color(temp: Int, fahrenheit: Boolean): Int {
            return if (NativeCore.READY) NativeCore.temperatureColor(temp, fahrenheit) else colorFallback(temp, fahrenheit)
        }

        fun colorFallback(temp: Int, fahrenheit: Boolean): Int {
            val c = if (fahrenheit) (temp - 32) * 5f / 9f else temp.toFloat()
            if (c <= STOPS[0]) return COLORS[0]
            for (i in 1 until STOPS.size) {
                if (c > STOPS[i]) continue
                val t = (c - STOPS[i - 1]) / (STOPS[i] - STOPS[i - 1])
                val a = COLORS[i - 1]
                val b = COLORS[i]
                var rgb = -0x1000000
                var shift = 0
                while (shift <= 16) {
                    val start = (a shr shift) and 255
                    val end = (b shr shift) and 255
                    rgb = rgb or (Math.round(start + t * (end - start)) shl shift)
                    shift += 8
                }
                return rgb
            }
            return COLORS[COLORS.size - 1]
        }
    }
}
