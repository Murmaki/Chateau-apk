package fr.gael.chateau

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import kotlin.math.ceil
import kotlinx.coroutines.delay

object Motion {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)

    fun wanted(ctx: Context) = prefs(ctx).getBoolean("animations", true)
    fun set(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("animations", on).apply()

    /** Coupé aussi en économie d'énergie, ou si les animations d'Android sont désactivées. */
    fun allowed(ctx: Context): Boolean =
        wanted(ctx) &&
            ctx.getSystemService(PowerManager::class.java)?.isPowerSaveMode != true &&
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}

enum class GateState { Open, Closed, Rising }

/** Le paysage derrière l'accueil, 30 images par seconde tant qu'il est à l'écran. */
@Composable
fun LivingScene(lit: Int, moving: Boolean) {
    val ctx = LocalContext.current
    val scene = remember { CastleScene.get(ctx) }
    val weather = WeatherStore.now
    var t by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(moving) {
        while (moving) {
            t = SystemClock.uptimeMillis()
            delay(33)
        }
    }
    // Dans sa propre couche : l'animer ne redessine pas les cases et les textes par-dessus.
    Canvas(Modifier.fillMaxSize().graphicsLayer { }) {
        drawIntoCanvas { scene.draw(it.nativeCanvas, size.width.toInt(), size.height.toInt(), t, lit, withMoon = false, weather) }
    }
}

/** La herse : fermée au verrouillage, elle se lève au déverrouillage. */
@Composable
fun Gate(state: GateState, onOpen: () -> Unit) {
    val up = remember { Animatable(0f) }
    LaunchedEffect(state) {
        when (state) {
            GateState.Closed -> up.snapTo(0f)
            GateState.Rising -> {
                up.snapTo(0f)
                up.animateTo(1f, tween(420, easing = FastOutLinearInEasing))
                onOpen()
            }
            GateState.Open -> Unit
        }
    }
    if (state != GateState.Open) Herse { up.value }
}

/** Le dessin de la herse : 0 fermée, 1 tout en haut. */
@Composable
fun Herse(up: () -> Float) {
    Canvas(Modifier.fillMaxSize()) {
        val lift = up()
        val u = size.width / 130f
        val rows = ceil(size.height / u)
        drawRect(Color(0xFF070A18), alpha = 0.6f * (1f - lift))
        val shift = (rows + 10) * lift
        fun px(x: Float, y: Float, w: Float, h: Float, c: Long) =
            drawRect(Color(c), Offset(x * u, (y - shift) * u), Size(w * u, h * u))
        val bottom = rows + 2
        var y = 6f
        while (y < rows - 4) {
            px(0f, y, 130f, 4f, 0xFF3B446D)
            px(0f, y, 130f, 1f, 0xFF66729F)
            px(0f, y + 3, 130f, 1f, 0xFF20274A)
            y += 20f
        }
        for (i in 0 until 9) {
            val x = 3f + i * 15
            px(x, 0f, 5f, bottom, 0xFF46507C)
            px(x, 0f, 1f, bottom, 0xFF7C88B5)
            px(x + 4, 0f, 1f, bottom, 0xFF262D50)
            px(x + 1, bottom, 3f, 3f, 0xFF46507C)
            px(x + 2, bottom + 3, 1f, 3f, 0xFF7C88B5)
            var r = 6f
            while (r < rows - 4) {
                px(x + 1, r + 1, 3f, 2f, 0xFFB9C3DA)
                px(x + 1, r + 2, 3f, 1f, 0xFF66729F)
                r += 20f
            }
        }
    }
}
