package fr.gael.chateau

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LightingColorFilter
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
    private val sun = load(R.drawable.sun)
    private val skies = HashMap<List<Int>, Bitmap>()

    /** Le plus haut pixel du décor, colonne par colonne : c'est là que la neige se pose. */
    private val tops = IntArray(130) { x -> (0 until 96).firstOrNull { y -> castle.getPixel(x, y) ushr 24 != 0 } ?: 96 }

    private val byDay = LightingColorFilter(0xFFFFFF, 0x34383A)
    private val byGreyDay = LightingColorFilter(0xFFFFFF, 0x1C2024)

    /** Un ciel en six bandes tramées, comme celui de la nuit. */
    private fun sky(colors: List<Int>): Bitmap = skies.getOrPut(colors) {
        val px = IntArray(130 * 300)
        for (y in 0 until 300) for (x in 0 until 130) {
            val at = y / 50.0
            val i = at.toInt()
            val f = at - i
            val next = i < 5 && ((f > 0.72 && (x + y) % 2 == 0) || (f > 0.9 && (x % 2 != 0 || y % 2 != 0)))
            px[y * 130 + x] = colors[if (next) i + 1 else i]
        }
        Bitmap.createBitmap(px, 130, 300, Bitmap.Config.ARGB_8888)
    }

    private fun hash(i: Int, salt: Int): Int {
        var h = i * 374_761_393 + salt * 668_265_263
        h = (h xor (h ushr 13)) * 1_274_126_177
        return (h xor (h ushr 16)) and 0xFFFF
    }
    private val image = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val fill = Paint().apply { isAntiAlias = false }
    private val dst = RectF()

    private fun Canvas.box(x: Float, y: Float, w: Float, h: Float, color: Long) {
        fill.color = color.toInt()
        drawRect(x, y, x + w, y + h, fill)
    }

    fun draw(c: Canvas, w: Int, h: Int, t: Long, lit: Int, withMoon: Boolean, weather: Weather? = null) {
        val kind = weather?.sky ?: Sky.Clear
        val day = weather?.day == true
        val fair = kind == Sky.Clear || kind == Sky.Cloudy
        val u = w / 130f
        val rows = h / u
        val s = t / 1000.0
        dst.set(0f, 0f, w.toFloat(), h.toFloat())
        val back = when {
            fair && day -> sky(DAY)
            fair -> sky
            kind == Sky.Storm && day -> sky(DARK_DAY)
            day -> sky(GREY_DAY)
            else -> sky(GREY_NIGHT)
        }
        c.drawBitmap(back, null, dst, image)

        // Étoiles : chacune scintille à son rythme.
        if (fair && !day) stars.forEachIndexed { i, (sx, sy) ->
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
        if (fair && !day && fall in 4_000L..4_700L) {
            val k = (fall - 4_000L) / 25
            for (i in 0 until 7) {
                c.box((104 - k + i * 1.0f) * u, (floor(rows * 0.05f) + k / 2 - i / 2) * u, u, u, if (i == 0) 0xFFF2F5F8 else if (i < 4) 0xFFB9C3DA else 0xFF5868A8)
            }
        }

        if (withMoon && (fair || !day)) {
            val top = floor(rows * 0.40f) * u
            dst.set(35 * u, top, 96 * u, top + 61 * u)
            c.drawBitmap(if (day) sun else moon, null, dst, image)
        }

        val many = when (kind) {
            Sky.Clear -> if (day) 2 else 3
            Sky.Cloudy, Sky.Snow, Sky.Fog -> 5
            else -> clouds.size
        }
        clouds.take(many).forEachIndexed { i, cloud ->
            val span = 130 + 44
            val x = floor((s * cloud.speed + cloud.start) % span).toFloat() - 44
            val y = floor(rows * cloud.y)
            CLOUD.forEach { (cx, cy, cw) ->
                c.box((x + cx) * u, (y + cy) * u, cw * u, u, when {
                    day && fair -> if (cy >= 5) 0x90C3DCF0 else 0xD0F2F8FD
                    day -> if (cy >= 5) 0xB0505C70 else if (i % 2 == 0) 0xC0A3AFBE else 0xC08F9CAD
                    fair -> if (cy >= 5) 0x70262C5E else if (i % 2 == 0) 0x90465088 else 0x80384177
                    else -> if (cy >= 5) 0xB0161C34 else if (i % 2 == 0) 0xC03A4468 else 0xC02E3757
                })
            }
        }

        // Chauves-souris, un passage toutes les 17 secondes.
        val flight = t % 17_000L
        if (fair && flight < 9_000L) {
            for (i in 0 until 3) {
                val x = 134 - floor(flight / 62.0) + i * 9
                val y = floor(rows - 104 + i % 2 * 6 + 5 * sin(flight / 420.0 + i))
                bat(c, x.toFloat(), y.toFloat(), u, (t / 140 + i) % 2 == 0L)
            }
        }

        // L'éclair tombe derrière le château. Deux lueurs douces toutes les onze secondes, jamais de flash violent.
        if (kind == Sky.Storm) {
            val strike = t % 11_000L - 5_000L
            if (strike in 0L..90L || strike in 240L..330L) c.box(0f, 0f, w.toFloat(), h.toFloat(), 0x38DDE6FF)
            if (strike in 0L..420L) {
                val turn = (t / 11_000L).toInt()
                var x = 20 + hash(turn, 5) % 90
                var y = 14
                var k = 0
                while (y < rows - 70) {
                    val step = 5 + hash(turn * 31 + k, 6) % 6
                    c.box(x * u, y * u, 2 * u, step * u, 0xFFFFF3C4)
                    val side = if (hash(turn * 17 + k, 7) % 2 == 0) 3 else -3
                    c.box((if (side > 0) x else x - 3) * u, (y + step - 1) * u, 5 * u, u, 0xFFFFF3C4)
                    x += side
                    y += step
                    k++
                }
            }
        }

        image.colorFilter = if (!day) null else if (fair) byDay else byGreyDay
        drawCastle(c, 0f, h - 96 * u, u, t, lit)
        image.colorFilter = null

        when (kind) {
            Sky.Rain, Sky.Storm -> rain(c, u, rows, t, if (weather?.heavy == true || kind == Sky.Storm) 95 else 50, day)
            Sky.Snow -> snow(c, h, u, rows, t, if (weather?.heavy == true) 95 else 60)
            Sky.Fog -> fog(c, u, rows, s, day)
            else -> Unit
        }
    }

    private fun rain(c: Canvas, u: Float, rows: Float, t: Long, drops: Int, day: Boolean) {
        val span = rows + 12
        for (i in 0 until drops) {
            val speed = 95 + hash(i, 1) % 45
            val y = floor((t * speed / 1000.0 + hash(i, 2)) % span).toFloat() - 6
            // La pluie penche un peu avec le vent.
            val x = floor(Math.floorMod((hash(i, 3) - y * 0.18f).toInt(), 130).toFloat())
            c.box(x * u, y * u, u, (3 + i % 3) * u, if (day) 0xA0D6E4F4 else 0x909FB8E0)
        }
        for (i in 0 until drops / 6) {
            val beat = (t / 160 + i * 5) % 7
            if (beat < 2) {
                val x = hash(i + (t / 1_120).toInt() * 13, 4) % 128
                val y = rows - 2 - i % 5 * 3
                if (beat == 0L) c.box((x + 1) * u, y * u, u, u, 0xB0C8D8EE)
                else {
                    c.box(x * u, (y - 1) * u, u, u, 0x90C8D8EE)
                    c.box((x + 2) * u, (y - 1) * u, u, u, 0x90C8D8EE)
                }
            }
        }
    }

    private fun snow(c: Canvas, h: Int, u: Float, rows: Float, t: Long, flakes: Int) {
        val top = h - 96 * u
        for (x in 0 until 130) {
            if (tops[x] < 96) c.box(x * u, top + tops[x] * u, u, (1 + (x * 5 % 7) / 5) * u, 0xFFEFF5FB)
        }
        for (i in 0 until flakes) {
            val speed = 9 + hash(i, 1) % 12
            val y = floor((t * speed / 1000.0 + hash(i, 2)) % (rows + 4)).toFloat() - 2
            val drift = 3 * sin(t / 900.0 + i)
            val x = Math.floorMod((hash(i, 3) + drift).toInt(), 130)
            val big = if (i % 5 == 0) 2 else 1
            c.box(x * u, y * u, big * u, big * u, if (i % 3 == 0) 0xB0DCE6F4 else 0xF0FFFFFF)
        }
    }

    private fun fog(c: Canvas, u: Float, rows: Float, s: Double, day: Boolean) {
        // Quatre nappes ondulées, de plus en plus denses vers le bas.
        val color: Long = if (day) 0x44E2E8EE else 0x3AA9B6CF
        for (i in 0 until 4) {
            val base = rows - 98 + i * 23
            for (x in 0 until 130) {
                val top = floor(base + 5 * sin(x * 0.055 + s * (0.25 + i * 0.08) * (if (i % 2 == 0) 1 else -1) + i * 2.1) + 2 * sin(x * 0.17 + i)).toFloat()
                c.box(x * u, top * u, u, (rows - top) * u, color)
            }
        }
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
        // Un garde fait sa ronde sur les remparts ; les tours le cachent au passage.
        if (t > 0L) {
            val walk = (t / 260L % 150L).toInt()
            val gx = if (walk < 75) 28 + walk else 28 + 150 - walk
            if (gx in 33..40 || gx in 60..65 || gx in 93..95) {
                px(gx, 46, 2, 2, 0xFFF2C6A0)
                px(gx, 45, 2, 1, 0xFF9AA9BD)
                px(gx, 48, 2, 3, 0xFFB84A66)
                px(gx + walk % 2, 51, 1, 1, 0xFF1A1420)
                px(if (walk < 75) gx + 2 else gx - 1, 43, 1, 8, 0xFFB9C3DA)
            }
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
        private val clouds = listOf(Cloud(20, .17f, 1.6), Cloud(110, .36f, 1.1), Cloud(70, .56f, 2.1), Cloud(150, .06f, 1.4), Cloud(50, .27f, 1.9), Cloud(130, .46f, 1.3), Cloud(90, .12f, 2.3), Cloud(5, .62f, 1.7))

        private fun shades(vararg c: Long) = c.map { it.toInt() }
        private val DAY = shades(0xFF2B62B0, 0xFF3470BC, 0xFF3F80C8, 0xFF5093D2, 0xFF6BA8DA, 0xFF93C4E4)
        private val GREY_DAY = shades(0xFF46546E, 0xFF4E5D78, 0xFF586882, 0xFF64748C, 0xFF728296, 0xFF8391A2)
        private val DARK_DAY = shades(0xFF2A3146, 0xFF323A52, 0xFF3B445D, 0xFF465069, 0xFF525C75, 0xFF606A81)
        private val GREY_NIGHT = shades(0xFF0B0F1C, 0xFF10162A, 0xFF161D36, 0xFF1D2542, 0xFF262E4E, 0xFF30385A)

        /** x, y, largeur de chaque ligne du nuage. */
        private val CLOUD = listOf(
            Triple(12, 0, 8), Triple(9, 1, 15), Triple(7, 2, 22), Triple(3, 3, 31), Triple(1, 4, 37), Triple(0, 5, 40), Triple(4, 6, 30),
        )
    }
}
