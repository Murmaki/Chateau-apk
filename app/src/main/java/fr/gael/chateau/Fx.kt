package fr.gael.chateau

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role as SemRole
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlinx.coroutines.delay

/** Animations autorisées (option, économie d'énergie, réglage d'Android). */
val LocalMotion = compositionLocalOf { true }

/** Heure d'ouverture de l'écran affiché : seules ses premières lignes arrivent en glissant. */
val LocalOpened = compositionLocalOf { 0L }

/** Vrai quand l'écran affiché vient d'un retour en arrière : tout arrive de l'autre côté. */
val LocalBack = compositionLocalOf { false }

/** Protège ce qui est derrière. Rien n'est consommé : ça annulerait les appuis sur les boutons du dessus. */
fun Modifier.block(): Modifier = pointerInput(Unit) { }

/** Un vrai bouton de jeu : il s'enfonce sous le doigt. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.button(gold: Boolean = false, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    this
        .graphicsLayer { translationY = if (down) 3.dp.toPx() else 0f }
        .relief(gold, down)
        .combinedClickable(interactionSource = source, indication = null, role = SemRole.Button, onClick = onClick)
}

/** Les lignes arrivent l'une après l'autre, en glissant. */
fun Modifier.enter(index: Int): Modifier = composed {
    val opened = LocalOpened.current
    val play = LocalMotion.current
    val a = remember { Animatable(if (play && SystemClock.uptimeMillis() - opened < 900) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (a.value < 1f) {
            delay(index.coerceAtMost(9) * 28L)
            a.animateTo(1f, tween(260, easing = LinearOutSlowInEasing))
        }
    }
    val side = if (LocalBack.current) -1 else 1
    graphicsLayer {
        alpha = (a.value * 1.6f).coerceAtMost(1f)
        translationX = side * (1 - a.value) * 48.dp.toPx()
    }
}

/** Une fenêtre qui se déplie depuis son milieu, comme dans un RPG. */
fun Modifier.unfold(key: Any?): Modifier = composed {
    val play = LocalMotion.current
    val a = remember(key) { Animatable(if (play) 0.06f else 1f) }
    LaunchedEffect(key) { a.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
    graphicsLayer { scaleY = a.value.coerceIn(0.05f, 1f) }
}

/** Le message qu'on vient d'envoyer monte depuis le champ, comme une flèche. */
fun Modifier.shoot(on: Boolean): Modifier = composed {
    val play = LocalMotion.current
    val a = remember { Animatable(if (on && play) 0f else 1f) }
    LaunchedEffect(Unit) { a.animateTo(1f, tween(280, easing = LinearOutSlowInEasing)) }
    graphicsLayer {
        translationY = (1 - a.value) * 90.dp.toPx()
        translationX = (1 - a.value) * 26.dp.toPx()
        alpha = (0.35f + a.value).coerceAtMost(1f)
    }
}

/** L'objet choisi flotte doucement. */
fun Modifier.bob(on: Boolean): Modifier = composed {
    if (!on || !LocalMotion.current) return@composed Modifier
    val k = rememberInfiniteTransition(label = "flotte")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(480, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "flotte")
    graphicsLayer { translationY = -k.value * 4.dp.toPx() }
}

/** Profondeur d'un écran : revenir vers un écran moins profond, c'est un retour. */
fun depth(s: Screen) = when (s) {
    Screen.Home -> 0
    is Screen.Thread, is Screen.Compose -> 2
    else -> 1
}

/** Passage d'un écran à l'autre : des blocs de pierre qui s'effacent. */
@Composable
fun Dissolve(screen: Screen, back: Boolean) {
    if (!LocalMotion.current) return
    val a = remember(screen) { Animatable(0f) }
    LaunchedEffect(screen) { a.animateTo(1f, tween(300, easing = LinearEasing)) }
    // Seul le dessin suit l'animation : l'écran dessous n'est pas recalculé à chaque image.
    val done by remember(screen) { derivedStateOf { a.value >= 1f } }
    if (done) return
    Canvas(Modifier.fillMaxSize()) {
        val cell = size.width / 9
        val rows = ceil(size.height / cell).toInt()
        val p = a.value * 1.3f
        for (y in 0 until rows) for (x in 0 until 9) {
            // En avant, de haut en bas ; en arrière, de bas en haut.
            val along = if (back) rows - 1 - y else y
            val order = (along.toFloat() / rows) * 0.6f + ((x * 37 + y * 61) % 17) / 17f * 0.4f
            // Chaque bloc rétrécit, puis disparaît.
            val left = ((order + 0.3f - p) / 0.3f).coerceIn(0f, 1f)
            if (left <= 0f) continue
            val s = cell * left
            val at = Offset(x * cell + (cell - s) / 2, y * cell + (cell - s) / 2)
            drawRect(Pal.Night, at, Size(s + 1, s + 1))
            drawRect(Pal.Slot, at, Size(s + 1, 3.dp.toPx() * left))
        }
    }
}
