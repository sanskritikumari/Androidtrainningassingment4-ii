package com.example.threadinglab

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Draws work items as bars on a shared time axis (one or two groups, e.g. serial vs parallel). */
class TimelineView(context: Context) : View(context) {

    private var groups: List<LabResult> = emptyList()
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f; color = Color.DKGRAY }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; color = Color.GRAY }
    private val header = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; color = Color.BLACK; isFakeBoldText = true }
    private val rect = RectF()
    private val rowH = 64f
    private val labelW = 300f
    private val palette = intArrayOf(
        Color.rgb(67, 160, 71), Color.rgb(30, 136, 229), Color.rgb(251, 140, 0),
        Color.rgb(142, 36, 170), Color.rgb(0, 137, 123), Color.rgb(229, 57, 53), Color.rgb(109, 76, 65)
    )

    fun show(vararg results: LabResult) {
        groups = results.toList()
        requestLayout(); invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rows = groups.sumOf { it.chunks.size } + groups.size
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (maxOf(rows, 1) * rowH + 40).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (groups.isEmpty()) return
        val maxMs = groups.maxOf { g -> maxOf(g.totalMs, g.chunks.maxOfOrNull { it.endMs } ?: 1) }.coerceAtLeast(1)
        val chartW = width - labelW - 20f
        var y = 0f
        groups.forEach { g ->
            canvas.drawText("${g.title}: ${g.totalMs} ms", 10f, y + 40f, header)
            y += rowH
            g.chunks.forEachIndexed { i, c ->
                canvas.drawText("${c.id} ${c.label.take(18)}", 10f, y + 28f, text)
                canvas.drawText(c.thread.take(20), 10f, y + 54f, small)
                val l = labelW + chartW * c.startMs / maxMs
                val r = labelW + chartW * maxOf(c.endMs, c.startMs + 1) / maxMs
                bar.color = palette[i % palette.size]
                rect.set(l, y + 8f, maxOf(r, l + 6f), y + rowH - 14f)
                canvas.drawRoundRect(rect, 8f, 8f, bar)
                y += rowH
            }
        }
        canvas.drawText("0", labelW, height - 6f, small)
        canvas.drawText("$maxMs ms", width - 130f, height - 6f, small)
    }
}
