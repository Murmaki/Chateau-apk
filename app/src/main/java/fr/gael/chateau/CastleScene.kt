package fr.gael.chateau

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.floor
import kotlin.math.sin

/**
 * Le paysage animé, partagé par l'accueil et le fond d'écran.
 * Tout est calé sur une grille de 130 pixels de large ; [t] est en millisecondes.
 */
class CastleScene private constructor(ctx: Context) {
    private val ctxRes = ctx.applicationContext.resources

    private fun load(id: Int): Bitmap =
        BitmapFactory.decodeResource(ctxRes, id, BitmapFactory.Options().apply { inScaled = false })

    private val sky = load(R.drawable.sky)
    private val castle = load(R.drawable.castle)
    private val moon = load(R.drawable.moon)
    private val image = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val fill = Paint().apply { isAntiAlias = false }
    private val dst = RectF()

    private fun Canvas.box(x: Float, y: Float, w: Float, h: Float, color: Long) {
        fill.color = color.toInt()
        drawRect(x, y, x + w, y + h, fill)
    }

    fun draw(c: Canvas, w: Int, h: Int, t: Long, lit: Int, withMoon: Boolean) {
        val u = w / 130f
        val rows = h / u
        val s = t / 1000.0
        dst.set(0f, 0f, w.toFloat(), h.toFloat())
        c.drawBitmap(sky, null, dst, image)

        // Étoiles : chacune scintille à son rythme.
        stars.forEachIndexed { i, (sx, sy) ->
            val x = sx * u
            val y = floor(sy * rows) * u
            val shine = sin(s * (0.7 + i % 5 * 0.23) + i * 1.7)
            c.box(x, y, u, u, if (shine < -0.6) 0xFF7F8CC0 else 0xFFF2F5F8)
            if (shine > 0.55 && i % 2 == 0) {
                c.box(x - u, y, u, u, 0xFF7F8CC0)
                c.box(x + u, y, u, u, 0xFF7F8CC0)
                c.box(x, y - u, u, u, 0xFF7F8CC0)
                c.box(x, y + u, u, u, 0xFF7F8CC0)
            }
        }

        // Étoile filante, toutes les 21 secondes.
        val fall = t % 21_000L
        if (fall in 4_000L..4_700L) {
            val k = (fall - 4_000L) / 25
            for (i in 0 until 7) {
                c.box((104 - k + i * 1.0f) * u, (floor(rows * 0.05f) + k / 2 - i / 2) * u, u, u, if (i == 0) 0xFFF2F5F8 else if (i < 4) 0xFFB9C3DA else 0xFF5868A8)
            }
        }

        if (withMoon) {
            val top = floor(rows * 0.40f) * u
            dst.set(35 * u, top, 96 * u, top + 61 * u)
            c.drawBitmap(moon, null, dst, image)
        }

        clouds.forEachIndexed { i, cloud ->
            val span = 130 + 44
            val x = floor((s * cloud.speed + cloud.start) % span).toFloat() - 44
            val y = floor(rows * cloud.y)
            CLOUD.forEach { (cx, cy, cw) ->
                c.box((x + cx) * u, (y + cy) * u, cw * u, u, if (cy >= 5) 0x70262C5E else if (i % 2 == 0) 0x90465088 else 0x80384177)
            }
        }

        // Chauves-souris, un passage toutes les 17 secondes.
        val flight = t % 17_000L
        if (flight < 9_000L) {
            for (i in 0 until 3) {
                val x = 134 - floor(flight / 62.0) + i * 9
                val y = floor(rows - 104 + i % 2 * 6 + 5 * sin(flight / 420.0 + i))
                bat(c, x.toFloat(), y.toFloat(), u, (t / 140 + i) % 2 == 0L)
            }
        }

        drawCastle(c, 0f, h - 96 * u, u, t, lit)
    }

    private fun bat(c: Canvas, x: Float, y: Float, u: Float, up: Boolean) {
        val k = 0xFF070A18
        c.box((x + 3) * u, (y + 1) * u, 2 * u, 2 * u, k)
        c.box((x + 2) * u, (y + 1) * u, 4 * u, u, k)
        val tip = if (up) y else y + 2
        c.box(x * u, tip * u, 2 * u, u, k)
        c.box((x + 6) * u, tip * u, 2 * u, u, k)
        c.box((x + 1) * u, (y + 1) * u, u, u, k)
        c.box((x + 6) * u, (y + 1) * u, u, u, k)
    }

    /** Le château seul : une fenêtre allumée par notification, cinq au maximum. */
    fun drawCastle(c: Canvas, left: Float, top: Float, u: Float, t: Long, lit: Int) {
        dst.set(left, top, left + 130 * u, top + 96 * u)
        c.drawBitmap(castle, null, dst, image)
        fun px(x: Int, y: Int, w: Int, h: Int, color: Long) = c.box(left + x * u, top + y * u, w * u, h * u, color)

        for (i in 0 until 9) {
            val wave = if (i < 2) 0 else floor(sin(t / 260.0 - i * 0.8) + 0.5).toInt()
            px(80 + i, 4 + wave, 1, 4, if (wave < 0) 0xFFE8536C else 0xFFD9415B)
        }
        windows.forEachIndexed { i, (x, y) ->
            val on = i < lit
            if (on) px(x - 2, y - 2, 7, 9, 0x30FFAE52)
            px(x - 1, y - 1, 5, 7, 0xFF20274A)
            // La bougie vacille de temps en temps.
            val flicker = (t / 170 + i * 37) * 7919 % 11
            px(x, y, 3, 5, if (!on) 0xFF10162F else if (flicker == 0L) 0xFFF09A3E else 0xFFFFAE52)
            if (on) px(x + 1, if (flicker < 4) y + 2 else y + 1, 1, 2, 0xFFFFE3A8)
        }
        for ((i, x) in intArrayOf(53, 70).withIndex()) {
            val tall = (t / 150 + i) % 2 == 0L
            px(x - 1, 70, 3, 5, 0x38FFAE52)
            px(x, 75, 1, 4, 0xFF8A5A3A)
            px(x, if (tall) 71 else 72, 1, if (tall) 4 else 3, 0xFFFFAE52)
            px(if (tall) x - 1 else x + 1, 73, 1, 2, 0xFFD9415B)
        }
    }

    private class Cloud(val start: Int, val y: Float, val speed: Double)

    companion object {
        private var shared: CastleScene? = null
        fun get(ctx: Context): CastleScene = shared ?: CastleScene(ctx).also { shared = it }

        private val windows = listOf(23 to 42, 49 to 35, 78 to 28, 78 to 42, 102 to 44)
        private val stars = listOf(
            9 to .08f, 30 to .12f, 118 to .11f, 60 to .06f, 88 to .09f, 8 to .23f, 121 to .23f, 6 to .40f,
            125 to .46f, 12 to .53f, 44 to .55f, 74 to .57f, 120 to .60f, 98 to .54f, 24 to .33f, 108 to .35f, 16 to .63f, 66 to .16f,
        )
        private val clouds = listOf(Cloud(20, .17f, 1.6), Cloud(110, .36f, 1.1), Cloud(70, .56f, 2.1))

        /** x, y, largeur de chaque ligne du nuage. */
        private val CLOUD = listOf(
            Triple(12, 0, 8), Triple(9, 1, 15), Triple(7, 2, 22), Triple(3, 3, 31), Triple(1, 4, 37), Triple(0, 5, 40), Triple(4, 6, 30),
        )
    }
}
