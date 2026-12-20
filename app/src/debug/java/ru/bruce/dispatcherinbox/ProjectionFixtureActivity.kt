package ru.bruce.dispatcherinbox

import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat

/** Единственный допустимый источник изображения в системном QA; ресурса нет в release. */
class ProjectionFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val paint = Paint()
        setContentView(object : View(this) {
            init { contentDescription = "Контрольный экран Catching"; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                canvas.drawColor(0xFF131C34.toInt())
                // Шесть независимых цветовых меток, включая область под нижней панелью.
                for (i in 0 until 6) {
                    val x = if (i % 2 == 0) 0.24f else 0.76f
                    val y = 0.23f + (i / 2) * 0.26f
                    paint.color = when (i) {
                        0 -> 0xFFE84227.toInt()
                        1 -> 0xFF32AB52.toInt()
                        2 -> 0xFF235EED.toInt()
                        3 -> 0xFFF2C20A.toInt()
                        4 -> 0xFFA936E7.toInt()
                        else -> 0xFF12C4CF.toInt()
                    }
                    canvas.drawRect((x-0.15f)*w,(y-0.075f)*h,(x+0.15f)*w,(y+0.075f)*h,paint)
                }
            }
        })
    }
}
