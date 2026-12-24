package dev.welles.weighttracker.notify

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Icon
import dev.welles.weighttracker.ui.CalorieLevel
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The app icon's gauge, standing at the day's calories: the bow filled up to the share of the goal, the needle pointing
 * there. Drawn in the launcher icon's geometry (ic_notification.xml: a 64 × 64 box, the bow's centre at 32,40).
 */
object CaloriesGauge {
    private const val BOX = 64f
    private const val CX = 32f
    private const val CY = 40f
    private const val RADIUS = 22f
    private const val STROKE = 6f
    private const val NEEDLE = 15f
    private const val HUB = 5f

    /** The colour of [level]: the launcher icon's green, a dark amber, red; each with white readable on it. */
    fun color(level: GaugeLevel): Int = when (level.level) {
        CalorieLevel.Green -> Color.parseColor("#2E7D5B") // ic_launcher_background
        CalorieLevel.Yellow -> Color.parseColor("#B26A00")
        CalorieLevel.Red -> Color.parseColor("#C0392B")
    }

    /** White on transparent with a faint track: the system draws the small icon in one colour by its alpha. */
    fun smallIcon(context: Context, level: GaugeLevel): Icon =
        Icon.createWithBitmap(draw(px(context, 24f), level, background = null))

    /** In colour, on the colour of the level ([color]). */
    fun largeIcon(context: Context, level: GaugeLevel): Icon =
        Icon.createWithBitmap(draw(px(context, 64f), level, background = color(level)))

    private fun px(context: Context, dp: Float) = (dp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    private fun draw(size: Int, level: GaugeLevel, background: Int?): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (background != null) {
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background })
            // The gauge a little smaller, clear of the round edge.
            canvas.translate(size * 0.1f, size * 0.1f)
            canvas.scale(size * 0.8f / BOX, size * 0.8f / BOX)
        } else {
            canvas.scale(size / BOX, size / BOX)
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        val bow = RectF(CX - RADIUS, CY - RADIUS, CX + RADIUS, CY + RADIUS)
        // The track: from the left over the top to the right (clockwise from 180°).
        canvas.drawArc(bow, 180f, 180f, false, Paint(stroke).apply { alpha = 90 })
        if (level.fraction > 0f) canvas.drawArc(bow, 180f, 180f * level.fraction, false, stroke)
        val angle = Math.toRadians(180.0 + 180.0 * level.fraction)
        canvas.drawLine(CX, CY, CX + NEEDLE * cos(angle).toFloat(), CY + NEEDLE * sin(angle).toFloat(), stroke)
        canvas.drawCircle(CX, CY, HUB, Paint(stroke).apply { style = Paint.Style.FILL })
        return bitmap
    }
}
