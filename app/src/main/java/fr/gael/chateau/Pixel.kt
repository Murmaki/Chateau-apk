package fr.gael.chateau

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role as SemRole
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val Jersey = FontFamily(Font(R.font.jersey15))

object Pal {
    val Night = Color(0xFF0C1226)
    val Ink = Color(0xFF0A0F24)
    val Win = Color(0xFF16204A)
    val Frame = Color(0xFFE4EAF2)
    val Slot = Color(0xFF222E63)
    val SlotHi = Color(0xFF5868A8)
    val SlotLo = Color(0xFF0F1738)
    val Pick = Color(0xFF3A4A94)
    val Text = Color(0xFFF2F5F8)
    val Dim = Color(0xFFB4C0DC)
    val Gold = Color(0xFFFFAE52)
    val GoldHi = Color(0xFFFFD98A)
    val GoldLo = Color(0xFFA85A1C)
    val OnGold = Color(0xFF1F1204)
    val Red = Color(0xFFD42F4D)
}

@Composable
fun T(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 22,
    color: Color = Pal.Text,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Start,
    shadow: Boolean = false,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(color = color, fontFamily = Jersey, fontSize = size.sp, lineHeight = 1.1.em, textAlign = align,
            // Ombre nette d'un pixel, pour rester lisible sur un ciel clair.
            shadow = if (shadow) Shadow(Color(0xFF0A0F24), Offset(4f, 4f), 0.1f) else null,
        ),
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Chaque dessin n'est lu qu'une fois : les relire à chaque ligne faisait accrocher le défilement. */
private val sprites = HashMap<Int, ImageBitmap>()
private val walls = HashMap<Int, ShaderBrush>()

@Composable
fun Px(id: Int, modifier: Modifier = Modifier, label: String? = null) {
    val res = LocalContext.current.resources
    val bitmap = remember(id) {
        sprites.getOrPut(id) { BitmapFactory.decodeResource(res, id, BitmapFactory.Options().apply { inScaled = false }).asImageBitmap() }
    }
    PxBitmap(bitmap, modifier, label)
}

@Composable
fun PxBitmap(bitmap: ImageBitmap, modifier: Modifier = Modifier, label: String? = null) {
    Image(
        bitmap = bitmap,
        contentDescription = label,
        modifier = modifier,
        contentScale = ContentScale.FillBounds,
        filterQuality = FilterQuality.None,
    )
}

@Composable
fun AppIcon(app: AppEntry, size: Dp) {
    if (app.icon != null) PxBitmap(app.icon, Modifier.size(size))
    else Px(if (app.sprite != 0) app.sprite else R.drawable.ic_donjon, Modifier.size(size))
}

val FACES = intArrayOf(
    R.drawable.face_0, R.drawable.face_1, R.drawable.face_2, R.drawable.face_3,
    R.drawable.face_4, R.drawable.face_5, R.drawable.face_6, R.drawable.face_7,
)

/** Portrait toujours identique pour un même nom. */
fun faceOf(name: String): Int = FACES[Math.floorMod(name.hashCode(), FACES.size)]

/** Fenêtre de dialogue : cadre clair aux coins en escalier. */
fun Modifier.window(fill: Color = Pal.Win): Modifier = drawBehind {
    val p = 3.dp.toPx()
    val w = size.width
    val h = size.height
    drawRect(Pal.Ink, Offset(-2 * p, 0f), Size(w + 4 * p, h))
    drawRect(Pal.Ink, Offset(0f, -2 * p), Size(w, h + 4 * p))
    drawRect(Pal.Ink, Offset(-p, -p), Size(w + 2 * p, h + 2 * p))
    drawRect(Pal.Frame, Offset(-p, 0f), Size(w + 2 * p, h))
    drawRect(Pal.Frame, Offset(0f, -p), Size(w, h + 2 * p))
    drawRect(fill)
}

/** Case ou bouton en relief. */
fun Modifier.relief(gold: Boolean = false, down: Boolean = false): Modifier = drawBehind {
    val p = 3.dp.toPx()
    val w = size.width
    val h = size.height
    val hi = if (gold) Pal.GoldHi else Pal.SlotHi
    val lo = if (gold) Pal.GoldLo else Pal.SlotLo
    drawRect(hi, Offset(-p, 0f), Size(p, h))
    drawRect(hi, Offset(0f, -p), Size(w, p))
    if (!down) {
        drawRect(lo, Offset(w, 0f), Size(p, h))
        drawRect(lo, Offset(0f, h), Size(w, p))
    }
    drawRect(if (gold) Pal.Gold else if (down) Pal.Pick else Pal.Slot)
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tap(label: String? = null, onLong: (() -> Unit)? = null, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    graphicsLayer { translationY = if (down) 2.dp.toPx() else 0f }.combinedClickable(
        interactionSource = source,
        indication = null,
        onClickLabel = label,
        role = SemRole.Button,
        onLongClick = onLong,
        onClick = onClick,
    )
}

@Composable
fun Btn(text: String, modifier: Modifier = Modifier, gold: Boolean = false, size: Int = 24, height: Dp = 50.dp, onClick: () -> Unit) {
    Box(modifier.height(height).button(gold, onClick), contentAlignment = Alignment.Center) {
        T(text, size = size, color = if (gold) Pal.OnGold else Pal.Text, lines = 1)
    }
}

@Composable
fun IconBtn(modifier: Modifier = Modifier, gold: Boolean = false, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.button(gold, onClick), contentAlignment = Alignment.Center, content = content)
}

@Composable
fun Field(
    value: String,
    hint: String,
    modifier: Modifier = Modifier,
    single: Boolean = true,
    action: ImeAction = ImeAction.Default,
    onAction: () -> Unit = {},
    onChange: (String) -> Unit,
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.window(),
        singleLine = single,
        maxLines = if (single) 1 else 5,
        textStyle = TextStyle(color = Pal.Text, fontFamily = Jersey, fontSize = 24.sp),
        cursorBrush = SolidColor(Pal.Gold),
        keyboardOptions = KeyboardOptions(imeAction = action),
        keyboardActions = KeyboardActions(
            onSearch = { onAction() }, onSend = { onAction() }, onDone = { onAction() }, onGo = { onAction() },
        ),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) T(hint, size = 24, color = Pal.Dim, lines = 1)
                inner()
            }
        },
    )
}

/** Mur de pierre en fond, avec de gros pixels. */
fun Modifier.wall(): Modifier = composed {
    val res = LocalContext.current.resources
    val cell = with(LocalDensity.current) { 3.dp.roundToPx() }.coerceAtLeast(1)
    val brush = remember(cell) { walls.getOrPut(cell) {
        val options = BitmapFactory.Options().apply { inScaled = false }
        val tile = BitmapFactory.decodeResource(res, R.drawable.wall, options)
        val big = Bitmap.createScaledBitmap(tile, 16 * cell, 16 * cell, false)
        ShaderBrush(ImageShader(big.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    } }
    drawBehind { drawRect(brush) }
}
