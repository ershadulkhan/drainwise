package app.drainwise

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import app.drainwise.domain.hoursToGo
import app.drainwise.ui.Green
import app.drainwise.ui.friendly
import app.drainwise.ui.levelColor
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/**
 * Home-screen widget: the app's glowing ring with the %, and the screen-on, screen-off and total time since unplug.
 * Wide enough, it also shows state, time left and live watts. Plain RemoteViews, so no extra library;
 * the monitor calls [update] on every % or plug change, and about once a minute while the screen is on.
 */
class BatteryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        context.graph.appScope.launch { try { push(context) } finally { pending.finish() } }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        onUpdate(context, manager, intArrayOf(id))

    companion object {
        private const val WIDE_DP = 260

        fun update(ctx: Context) {
            ctx.graph.appScope.launch { runCatching { push(ctx) } }
        }

        private suspend fun push(ctx: Context) {
            val manager = AppWidgetManager.getInstance(ctx)
            val ids = manager.getAppWidgetIds(ComponentName(ctx, BatteryWidget::class.java))
            if (ids.isEmpty()) return
            val g = ctx.graph
            val snap = g.battery.snapshot() ?: return
            val open = g.dao.openSession()
            val charging = snap.plugged
            val level = snap.level
            val color = (if (charging) Green else levelColor(level)).toArgb()

            val left = open?.let { hoursToGo(it.startLevel, it.startMillis, level, System.currentTimeMillis(), charging) }
            val leftText = when {
                left != null && charging -> "Full in ${friendly((left * 3_600_000).toLong())}"
                left != null -> "${friendly((left * 3_600_000).toLong())} left"
                charging -> "Plugged in"
                else -> "Estimating"
            }
            val w = g.settings.calibration?.let { c -> snap.currentRaw?.let { r -> snap.voltageMv?.let { v -> c.watts(r, v) } } }
            val powerText = w?.let { "%.1f W".format(Locale.ROOT, abs(it)) }
            val state = if (charging) "Charging" else "On battery"

            // Since unplug; while charging, the run that just ended.
            val run = g.dao.lastRun()
            val end = run?.endMillis ?: System.currentTimeMillis()
            val total = run?.let { end - it.startMillis } ?: 0
            val on = run?.let { it.screenOnMs ?: g.usage.screenOnMs(it.startMillis, end) } ?: 0
            val times = listOf(R.id.widget_on to on, R.id.widget_off to (total - on).coerceAtLeast(0), R.id.widget_total to total)
            val ringBmp = ring(ctx, level, color)

            for (id in ids) {
                val wide = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) >= WIDE_DP
                val views = RemoteViews(ctx.packageName, if (wide) R.layout.widget_battery_wide else R.layout.widget_battery).apply {
                    setImageViewBitmap(R.id.widget_ring, ringBmp)
                    setTextViewText(R.id.widget_level, "$level%")
                    times.forEach { (view, ms) -> setTextViewText(view, friendly(ms)) }
                    if (wide) {
                        setTextViewText(R.id.widget_state, state)
                        setTextColor(R.id.widget_state, color)
                        setTextViewText(R.id.widget_left, listOfNotNull(leftText, powerText).joinToString(" · "))
                    }
                    setContentDescription(
                        R.id.widget_root,
                        listOfNotNull("Battery $level%", state, "screen on ${friendly(on)}", "screen off ${friendly(total - on)}", "total ${friendly(total)}", leftText, powerText).joinToString(", "),
                    )
                    setOnClickPendingIntent(R.id.widget_root, Notifications.openApp(ctx))
                }
                manager.updateAppWidget(id, views)
            }
        }

        /** The app's ring (270° arc, blurred glow under a solid stroke), drawn to a bitmap since RemoteViews has no Canvas. */
        private fun ring(ctx: Context, level: Int, color: Int): Bitmap {
            val px = (68 * ctx.resources.displayMetrics.density).toInt()
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val stroke = px * 0.1f
            val box = RectF(stroke, stroke, px - stroke, px - stroke) // a stroke of room around for the glow
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
            p.color = 0xFF1C1F26.toInt()
            c.drawArc(box, 135f, 270f, false, p)
            val sweep = 270f * level.coerceIn(0, 100) / 100f
            if (sweep > 0) {
                p.color = color; p.alpha = 160; p.maskFilter = BlurMaskFilter(stroke, BlurMaskFilter.Blur.NORMAL)
                c.drawArc(box, 135f, sweep, false, p)
                p.maskFilter = null; p.alpha = 255
                c.drawArc(box, 135f, sweep, false, p)
            }
            return bmp
        }
    }
}
