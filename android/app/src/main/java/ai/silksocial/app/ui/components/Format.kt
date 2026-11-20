package ai.silksocial.app.ui.components

import ai.silksocial.app.R
import android.content.Context
import java.util.Locale
import kotlin.math.abs

/** Compact numbers (1.2K / 1,2 тыс.) and relative times (5m / 5 мин). */
object Format {
    fun compact(context: Context, n: Int): String {
        val ru = context.resources.configuration.locales[0].language == "ru"
        val v = abs(n)
        fun fmt(x: Double): String {
            val s = if (x >= 100) String.format(Locale.US, "%.0f", x) else String.format(Locale.US, "%.1f", x).removeSuffix(".0")
            return if (ru) s.replace('.', ',') else s
        }
        val sign = if (n < 0) "-" else ""
        return sign + when {
            v < 10_000 -> if (v >= 1000 && !ru) fmt(v / 1000.0) + "K" else if (v >= 1000) fmt(v / 1000.0) + "\u00a0тыс" else v.toString()
            v < 1_000_000 -> fmt(v / 1000.0) + if (ru) "\u00a0тыс" else "K"
            else -> fmt(v / 1_000_000.0) + if (ru) "\u00a0млн" else "M"
        }
    }

    fun relative(context: Context, time: Long, now: Long = System.currentTimeMillis()): String {
        val d = (now - time).coerceAtLeast(0) / 1000
        val r = context.resources
        return when {
            d < 45 -> r.getString(R.string.time_now)
            d < 3600 -> r.getString(R.string.time_minutes, (d / 60).coerceAtLeast(1))
            d < 86_400 -> r.getString(R.string.time_hours, d / 3600)
            d < 7 * 86_400 -> r.getString(R.string.time_days, d / 86_400)
            else -> java.text.SimpleDateFormat("d MMM", context.resources.configuration.locales[0]).format(java.util.Date(time))
        }
    }

    fun duration(context: Context, ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val r = context.resources
        return when {
            s < 3600 -> r.getString(R.string.time_minutes, (s / 60).coerceAtLeast(1))
            s < 86_400 -> r.getString(R.string.time_hours, s / 3600)
            else -> r.getString(R.string.time_days, s / 86_400)
        }
    }

    fun joined(context: Context, time: Long): String =
        java.text.SimpleDateFormat("LLLL yyyy", context.resources.configuration.locales[0]).format(java.util.Date(time))
}
