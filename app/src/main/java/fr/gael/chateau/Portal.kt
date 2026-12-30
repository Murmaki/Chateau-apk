package fr.gael.chateau

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.os.Bundle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.hypot
import kotlinx.coroutines.delay

/** Le passage vers une appli : les pierres se referment autour de l'icône touchée, et se rouvrent au retour. */
object Portal {
    /** Dernier endroit touché, dans la fenêtre. */
    var x = 0f
    var y = 0f

    var launches by mutableIntStateOf(0)
        private set

    /** L'appli grandit depuis l'icône. À appeler juste avant de la lancer : rien n'est retardé. */
    fun open(ctx: Context): Bundle? {
        val view = (ctx as? Activity)?.window?.decorView ?: return null
        if (!Motion.allowed(ctx)) return null
        launches++
        val half = (26 * ctx.resources.displayMetrics.density).toInt()
        return ActivityOptions.makeScaleUpAnimation(view, x.toInt() - half, y.toInt() - half, 2 * half, 2 * half).toBundle()
    }
}

@Composable
fun PortalOverlay() {
    val n = Portal.launches
    val shut = remember { Animatable(0f) }
    LaunchedEffect(n) {
        if (n == 0) return@LaunchedEffect
        shut.animateTo(1f, tween(190, easing = LinearEasing))
        delay(450)
        // Android met cette animation en pause tant que l'appli lancée est devant : elle joue donc au retour.
        // Si l'appli ne s'est pas ouverte, l'accueil réapparaît tout seul.
        shut.animateTo(0f, tween(320, easing = LinearEasing))
    }
    val open by remember { derivedStateOf { shut.value <= 0f } }
    if (open) return
    Canvas(Modifier.fillMaxSize()) {
        val c = shut.value
        val cell = size.width / 13
        val rows = ceil(size.height / cell).toInt()
        val far = maxOf(
            hypot(Portal.x, Portal.y), hypot(size.width - Portal.x, Portal.y),
            hypot(Portal.x, size.height - Portal.y), hypot(size.width - Portal.x, size.height - Portal.y),
        )
        val edge = cell * 3
        val radius = (far + edge) * (1 - c) - edge
        for (row in 0 until rows) for (col in 0 until 13) {
            val cx = (col + 0.5f) * cell
            val cy = (row + 0.5f) * cell
            val k = ((hypot(cx - Portal.x, cy - Portal.y) - radius) / edge).coerceIn(0f, 1f)
            if (k <= 0f) continue
            val s = cell * k
            drawRect(Pal.Night, Offset(cx - s / 2, cy - s / 2), Size(s + 1, s + 1))
            if (k < 1f) drawRect(Pal.SlotHi, Offset(cx - s / 2, cy - s / 2), Size(s + 1, 2.dp.toPx()))
        }
    }
}
