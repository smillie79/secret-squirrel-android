package au.com.whiterabbit.secretsquirrels.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import au.com.whiterabbit.secretsquirrels.R

/** Peaks only. No microphone samples, files or extra recording sessions. */
internal class VoiceMeter(context: Context) : View(context) {
    private val bars = FloatArray(36)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.color(context, R.color.ss_outgoing)
        strokeCap = Paint.Cap.ROUND
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun sample(peak: Int) {
        bars.copyInto(bars, 0, 1)
        bars[bars.lastIndex] = kotlin.math.sqrt(peak.coerceIn(0, 32767) / 32767f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width.toFloat() / bars.size
        val middle = height / 2f
        pen.strokeWidth = minOf(step * 0.52f, Ui.dp(context, 5).toFloat())
        bars.forEachIndexed { index, peak ->
            val x = (index + 0.5f) * step
            val half = 1f + peak * middle * 0.85f
            canvas.drawLine(x, middle - half, x, middle + half, pen)
        }
    }
}
