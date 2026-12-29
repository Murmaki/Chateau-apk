package fr.gael.chateau

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt

fun WindowInsets.onlyTop() = only(WindowInsetsSides.Top)
fun WindowInsets.onlyBottom() = only(WindowInsetsSides.Bottom)

/** Coupe le contenu à une hauteur donnée (en part de sa largeur), en gardant le haut. */
fun Modifier.clipTop(ratio: Float): Modifier = clipToBounds().layout { measurable, constraints ->
    val p = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    layout(p.width, (p.width * ratio).roundToInt().coerceAtMost(p.height)) { p.place(0, 0) }
}
