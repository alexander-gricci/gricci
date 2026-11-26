package com.example.gnssmonitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Круглий циферблат-картка: обертається разом з поворотом телефона.
 * Червона стрілка компаса завжди вказує на північ.
 * Блакитна стрілка - курс руху за даними GNSS (показується лише під час руху).
 * Жовтий маркер угорі - напрямок, куди дивиться верх телефона.
 */
class CompassView(context: Context) : View(context) {

    var heading: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    var course: Float? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density

    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF0E1216.toInt()
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = 0xFF5A6672.toInt()
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF8A97A3.toInt()
    }
    private val cardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 22f * density
        isFakeBoldText = true
        color = 0xFFFFFFFF.toInt()
    }
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        color = 0xFF8A97A3.toInt()
    }
    private val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFF4D4D.toInt()
    }
    private val southPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFB0BAC4.toInt()
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFB300.toInt()
    }
    private val coursePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF29B6F6.toInt()
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxSize = (340 * density).toInt()
        val s = min(MeasureSpec.getSize(widthMeasureSpec), maxSize)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 4f * density

        canvas.drawCircle(cx, cy, r, facePaint)
        canvas.drawCircle(cx, cy, r, ringPaint)

        // Диск обертається проти курсу телефона, тому "Пн" завжди вказує на північ,
        // а верх екрана відповідає напрямку, куди дивиться телефон.
        canvas.save()
        canvas.rotate(-heading, cx, cy)

        // Поділки кожні 10 градусів
        for (d in 0 until 360 step 10) {
            val major = d % 30 == 0
            tickPaint.strokeWidth = (if (major) 2.5f else 1.2f) * density
            val len = r * (if (major) 0.10f else 0.05f)
            val rad = Math.toRadians(d.toDouble())
            val sx = cx + (sin(rad) * (r - 3f * density)).toFloat()
            val sy = cy - (cos(rad) * (r - 3f * density)).toFloat()
            val ex = cx + (sin(rad) * (r - 3f * density - len)).toFloat()
            val ey = cy - (cos(rad) * (r - 3f * density - len)).toFloat()
            canvas.drawLine(sx, sy, ex, ey, tickPaint)
        }

        // Підписи: сторони світу та градуси через 30
        val labelR = r * 0.76f
        for (d in 0 until 360 step 30) {
            val rad = Math.toRadians(d.toDouble())
            val x = cx + (sin(rad) * labelR).toFloat()
            val y = cy - (cos(rad) * labelR).toFloat()
            val cardinal = when (d) {
                0 -> "Пн"
                90 -> "Сх"
                180 -> "Пд"
                270 -> "Зх"
                else -> null
            }
            if (cardinal != null) {
                cardinalPaint.color = if (d == 0) 0xFFFF4D4D.toInt() else 0xFFFFFFFF.toInt()
                drawCentered(canvas, cardinal, x, y, cardinalPaint)
            } else {
                drawCentered(canvas, d.toString(), x, y, numberPaint)
            }
        }

        // Курс руху (абсолютний, відносно півночі на диску)
        course?.let { c ->
            drawArrow(canvas, cx, cy, c, r * 0.90f, r * 0.055f, r * 0.12f, coursePaint)
        }
        // Стрілка компаса: завжди на північ (червона половина), південь - сіра
        drawArrow(canvas, cx, cy, 180f, r * 0.62f, r * 0.09f, 0f, southPaint)
        drawArrow(canvas, cx, cy, 0f, r * 0.62f, r * 0.09f, 0f, headingPaint)

        canvas.restore()

        // Нерухомий маркер угорі: напрямок, куди дивиться верх телефона
        path.reset()
        path.moveTo(cx, cy - r + 20f * density)
        path.lineTo(cx - 8f * density, cy - r + 4f * density)
        path.lineTo(cx + 8f * density, cy - r + 4f * density)
        path.close()
        canvas.drawPath(path, markerPaint)

        canvas.drawCircle(cx, cy, 5f * density, hubPaint)
    }

    private fun drawCentered(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        val offset = -(paint.ascent() + paint.descent()) / 2f
        // підписи розвертаємо назад, щоб вони завжди були прямо
        canvas.save()
        canvas.rotate(heading, x, y)
        canvas.drawText(text, x, y + offset, paint)
        canvas.restore()
    }

    private fun drawArrow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        angleDeg: Float,
        length: Float,
        halfWidth: Float,
        tail: Float,
        paint: Paint
    ) {
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        path.reset()
        path.moveTo(cx, cy - length)
        path.lineTo(cx + halfWidth, cy)
        path.lineTo(cx, cy + tail)
        path.lineTo(cx - halfWidth, cy)
        path.close()
        canvas.drawPath(path, paint)
        canvas.restore()
    }
}
