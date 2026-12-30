package fr.gael.chateau

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

typealias Go = (Screen) -> Unit

@Composable
fun ChateauApp(screen: Screen, resumes: Int, visible: Boolean, gate: GateState, onGateOpen: () -> Unit, go: Go) {
    val density = LocalDensity.current
    // Pas de bannière par-dessus l'accueil ou la page Notifications : le message y est déjà.
    LaunchedEffect(screen, visible) { Banner.front = if (visible) screen else null }
    // Une très grande taille de texte casserait les cases : on la limite.
    val ctx = LocalContext.current
    val motion = remember(resumes, screen) { Motion.allowed(ctx) }
    val opened = remember(screen) { SystemClock.uptimeMillis() }
    val trail = remember { arrayOf<Screen>(Screen.Home) }
    val back = remember(screen) { (depth(screen) < depth(trail[0])).also { trail[0] = screen } }
    CompositionLocalProvider(
        LocalMotion provides motion,
        LocalOpened provides opened,
        LocalBack provides back,
        LocalDensity provides Density(density.density, density.fontScale.coerceIn(0.85f, 1.15f)),
    ) {
        BackHandler {
            when (screen) {
                Screen.Home -> Unit
                is Screen.Thread, is Screen.Compose -> go(Screen.Messages)
                else -> go(Screen.Home)
            }
        }
        Box(Modifier.fillMaxSize().background(Pal.Night)) {
            when (screen) {
                Screen.Home -> HomeScreen(resumes, visible, gate, go)
                Screen.Notifications -> NotificationsScreen(resumes, go)
                Screen.Messages -> MessagesScreen(resumes, go)
                is Screen.Thread -> ThreadScreen(screen, resumes, visible, go)
                is Screen.Compose -> ComposeScreen(screen, go)
                Screen.Phone -> PhoneScreen(resumes, visible, go)
                is Screen.Inventory -> InventoryScreen(screen.kind, go)
                Screen.Setup -> SetupScreen(resumes, go)
            }
            Dissolve(screen, back)
            if (screen == Screen.Home || screen == Screen.Setup) UpdateDialog()
            // Une seule fois : sans cette autorisation, le geste du haut ouvre toujours le volet du téléphone.
            var tell by remember { mutableStateOf(LockService.supported && !LockService.enabled(ctx) && LockService.shadeWanted(ctx) && !ShadeHelpSeen.get(ctx)) }
            if (tell && screen == Screen.Home && gate == GateState.Open && Updates.offer == null) ShadeHelp {
                ShadeHelpSeen.set(ctx)
                tell = false
            }
            if (Calls.any()) T(
                "Appel en cours : touche pour revenir",
                Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.systemBars).padding(top = 8.dp).window()
                    .tap { CallActivity.open(ctx) }.padding(horizontal = 16.dp, vertical = 9.dp),
                size = 23, color = Pal.GoldHi, lines = 1,
            )
            PortalOverlay()
            Gate(gate, onGateOpen)
        }
    }
}

fun whenText(time: Long): String {
    if (DateUtils.isToday(time)) return SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date(time))
    if (DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS)) return "hier"
    return SimpleDateFormat("d MMM", Locale.FRENCH).format(Date(time))
}

// ---------------------------------------------------------------- Château

/** Le château seul, immobile : une fenêtre allumée par notification (cinq au maximum). */
@Composable
fun Castle(lit: Int, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scene = remember { CastleScene.get(ctx) }
    Canvas(modifier.fillMaxWidth().aspectRatio(130f / 96f)) {
        drawIntoCanvas { scene.drawCastle(it.nativeCanvas, 0f, 0f, size.width / 130f, 0L, lit) }
    }
}

// ---------------------------------------------------------------- Accueil

private const val CLAUDE = "com.anthropic.claude"

private class Slot(val name: String, val sprite: Int, val x: Int, val y: Int, val role: Role?, val pkg: String? = null)

private val HOPS = floatArrayOf(10f, 5f)

/** Neuf cases à égale distance, en rond autour de la lune. */
private val slots = listOf(
    Slot("Appels", R.drawable.ic_appels, 195, 28, Role.Appels),
    Slot("SMS", R.drawable.ic_sms, 290, 63, Role.Sms),
    Slot("Photo", R.drawable.ic_photo, 341, 150, Role.Photo),
    Slot("Musique", R.drawable.ic_musique, 323, 250, Role.Musique),
    Slot("Claude", R.drawable.ic_boule, 246, 315, null, pkg = CLAUDE),
    Slot("Jeux", R.drawable.ic_jeux, 144, 315, null),
    Slot("Cartes", R.drawable.ic_cartes, 67, 250, Role.Cartes),
    Slot("Web", R.drawable.ic_web, 49, 150, Role.Web),
    Slot("Agenda", R.drawable.ic_agenda, 100, 63, Role.Agenda),
)

@Composable
private fun HomeScreen(resumes: Int, onScreen: Boolean, gate: GateState, go: Go) {
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var battery by remember { mutableIntStateOf(100) }
    var charging by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                now = System.currentTimeMillis()
                if (i.action == Intent.ACTION_BATTERY_CHANGED) {
                    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
                    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    battery = level * 100 / scale
                    charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { ctx.unregisterReceiver(receiver) }
    }
    LaunchedEffect(resumes) { now = System.currentTimeMillis() }

    val prefs = remember { ctx.getSharedPreferences("cases", Context.MODE_PRIVATE) }
    var edits by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Slot?>(null) }
    // Appels manqués pas encore vus, ou -1 sans accès au journal.
    val missed by produceState(-1, resumes, PhoneStore.version) {
        value = withContext(Dispatchers.IO) { if (PhoneStore.canRead(ctx)) PhoneStore.missed(ctx) else -1 }
    }
    val smsPkg = remember(resumes) { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx) }
    val notifs = Notifs.items
    val allowed = remember(resumes) { Notifs.allowed(ctx) }

    val moving = remember(resumes) { Motion.allowed(ctx) }

    // Au déverrouillage, les cases sortent de derrière la lune.
    val spread = remember { Animatable(1f) }
    LaunchedEffect(gate) {
        when (gate) {
            GateState.Closed -> spread.snapTo(0f)
            GateState.Rising -> {
                delay(350)
                spread.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
            }
            GateState.Open -> spread.snapTo(1f)
        }
    }

    LivingScene(notifs.size, onScreen && moving)

    // Une case qui a du nouveau sautille de temps en temps.
    val hop = remember { Animatable(0f) }
    val hopping = onScreen && moving && notifs.isNotEmpty()
    LaunchedEffect(hopping) {
        hop.snapTo(0f)
        while (hopping) {
            delay(2_600)
            for (high in HOPS) {
                hop.animateTo(high, tween(150, easing = LinearOutSlowInEasing))
                hop.animateTo(0f, tween(150, easing = FastOutLinearInEasing))
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (!LockService.lock() && LockService.supported) {
                        Toast.makeText(ctx, "Pour verrouiller d'un double appui, active-le dans Options", Toast.LENGTH_SHORT).show()
                    }
                })
            }
            .pointerInput(Unit) {
                // Glisser vers le bas : le volet du château. Vers le haut : inventaire.
                var pulled = 0f
                detectVerticalDragGestures(
                    onDragStart = { pulled = 0f },
                    onDragEnd = {
                        if (pulled > 70.dp.toPx()) ShadeActivity.open(ctx) else if (pulled < -70.dp.toPx()) go(Screen.Inventory(null))
                    },
                ) { change, d ->
                    change.consume()
                    pulled += d
                }
            }
            .windowInsetsPadding(WindowInsets.systemBars),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val full = (battery + 10) / 20
            // En charge, le prochain cœur se remplit ; presque vide, les cœurs battent.
            val alive = moving && onScreen && (charging || battery <= 20)
            var beat by remember { mutableStateOf(false) }
            LaunchedEffect(alive) {
                beat = false
                while (alive) {
                    delay(450)
                    beat = !beat
                }
            }
            repeat(5) {
                val on = it < full || (charging && beat && it == full.coerceAtMost(4))
                Px(
                    if (on) R.drawable.heart_on else R.drawable.heart_off,
                    Modifier.size(21.dp, 18.dp).graphicsLayer {
                        val s = if (beat && !charging && on) 1.25f else 1f
                        scaleX = s
                        scaleY = s
                    },
                )
            }
            T("$battery %", Modifier.padding(start = 6.dp), lines = 1, shadow = true)
            val weather = WeatherStore.now
            T(
                weather?.let { listOfNotNull(it.temp?.let { d -> "$d°" }, it.sky.label).joinToString(" ") }.orEmpty(),
                Modifier.weight(1f).tap { Apps.byPackage(Apps.roles[Role.Meteo])?.let { Apps.launch(ctx, it) } },
                lines = 1, align = TextAlign.Center, shadow = true,
            )
            T("Options", Modifier.tap { go(Screen.Setup) }.padding(horizontal = 8.dp, vertical = 10.dp), color = Pal.GoldHi, lines = 1, shadow = true)
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val u = maxWidth / 390f
            Box(Modifier.fillMaxWidth().height(u * 378f)) {
                slots.forEach { slot ->
                    val custom = remember(edits, Apps.all) { Apps.byId(prefs.getString(slot.name, null)) }
                    val pkg = custom?.pkg ?: slot.pkg ?: if (slot.role == Role.Sms) smsPkg else slot.role?.let { Apps.roles[it] }
                    // Claude garde son propre logo, pixelisé, s'il est installé.
                    val shown = custom ?: slot.pkg?.let { Apps.byPackage(it) }
                    val badge = if (custom == null && slot.role == Role.Appels && missed >= 0) missed else if (pkg == null) 0 else notifs.count { it.pkg == pkg }
                    Column(
                        Modifier.offset {
                            IntOffset((u * (153f + (slot.x - 195f) * spread.value)).roundToPx(), (u * (148f + (slot.y - 176f) * spread.value)).roundToPx())
                        }.width(u * 84f)
                            .tap(onLong = { editing = slot }) {
                                val app = custom ?: Apps.byPackage(pkg)
                                when {
                                    custom != null -> Apps.launch(ctx, custom)
                                    slot.pkg != null -> if (app != null) Apps.launch(ctx, app) else startSafely(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai")))
                                    slot.role == null -> go(Screen.Inventory(Kind.Jeux))
                                    slot.role == Role.Sms -> go(Screen.Messages)
                                    slot.role == Role.Appels -> go(Screen.Phone)
                                    app != null -> Apps.launch(ctx, app)
                                    else -> editing = slot
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.padding(3.dp).graphicsLayer { if (badge > 0) translationY = -hop.value.dp.toPx() }.size(52.dp).relief(),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (shown != null) AppIcon(shown, 36.dp) else Px(slot.sprite, Modifier.size(36.dp))
                            if (badge > 0) {
                                Box(
                                    Modifier.align(Alignment.TopEnd).offset(9.dp, (-9).dp).size(22.dp).background(Pal.Red),
                                    contentAlignment = Alignment.Center,
                                ) { T(if (badge > 9) "9+" else "$badge", size = 19, lines = 1) }
                            }
                        }
                        T(custom?.label ?: slot.name, Modifier.padding(top = 3.dp), size = 19, lines = 1, shadow = true)
                    }
                }
                Px(if (WeatherStore.now?.day == true) R.drawable.sun else R.drawable.moon, Modifier.offset(u * 104f, u * 85f).size(u * 182f))
                Column(
                    Modifier.offset(u * 104f, u * 85f).size(u * 182f),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    T(SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date(now)), size = 78, color = Color(0xFF10183A), lines = 1)
                    T(SimpleDateFormat("EEE d MMM", Locale.FRENCH).format(Date(now)), size = 23, color = Color(0xFF10183A), lines = 1)
                }
            }
        }

        val message = notifs.firstOrNull { it.isMessage } ?: notifs.firstOrNull()
        val box = Modifier.padding(horizontal = 22.dp, vertical = 14.dp).fillMaxWidth().unfold(message?.key).window()
        when {
            !allowed -> Dialogue(
                box, R.drawable.ic_mail, "Le garde du château", "",
                "Je ne vois pas tes notifications. Touche ici pour m'y donner accès.",
            ) { go(Screen.Setup) }
            message == null -> Dialogue(box, R.drawable.ic_meteo, "Rien de neuf", "", "Le château dort.") { go(Screen.Notifications) }
            else -> Dialogue(
                box, if (message.isMessage) faceOf(message.title) else 0, message.title, whenText(message.time), message.text,
                Apps.byPackage(message.pkg),
            ) { Notifs.open(ctx, message) }
        }

        Spacer(Modifier.weight(1f))
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val label = when (notifs.size) {
                0 -> "Notifications"
                1 -> "1 notification"
                else -> "${notifs.size} notifications"
            }
            Btn(label, Modifier.weight(1f), gold = notifs.isNotEmpty()) { go(Screen.Notifications) }
            Btn("Inventaire", Modifier.weight(1f)) { go(Screen.Inventory(null)) }
        }
    }

    editing?.let { slot ->
        Picker(
            title = "Case ${slot.name}",
            onClose = { editing = null },
            onReset = { prefs.edit().remove(slot.name).apply(); edits++; editing = null },
            onPick = { prefs.edit().putString(slot.name, it.id).apply(); edits++; editing = null },
        )
    }
}

@Composable
private fun Dialogue(
    modifier: Modifier, portrait: Int, name: String, time: String, text: String, app: AppEntry? = null, onClick: () -> Unit,
) {
    Row(
        modifier.tap(onClick = onClick).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(62.dp).relief(), contentAlignment = Alignment.Center) {
            if (portrait == 0 && app != null) AppIcon(app, 48.dp)
            else Px(if (portrait != 0) portrait else R.drawable.ic_mail, Modifier.size(54.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row {
                T(name, Modifier.weight(1f), color = Pal.GoldHi, lines = 1)
                if (time.isNotEmpty()) T(time, color = Pal.GoldHi, lines = 1)
            }
            Typed(text)
        }
    }
}

/** Le dernier texte déjà écrit : on ne le retape pas à chaque retour sur l'accueil. */
private var lastTyped = ""

/** Le texte s'écrit lettre par lettre, comme un dialogue de RPG. */
@Composable
private fun Typed(text: String) {
    val ctx = LocalContext.current
    var count by remember(text) {
        mutableIntStateOf(if (text == lastTyped || !Motion.allowed(ctx)) text.length else 0)
    }
    LaunchedEffect(text) {
        while (count < text.length) {
            delay(24)
            count++
        }
        lastTyped = text
    }
    Box {
        // Invisible, mais garde la hauteur finale du cadre.
        T(text, size = 24, color = Color.Transparent, lines = 2)
        T(text.take(count), Modifier.clearAndSetSemantics { }, size = 24, lines = 2)
    }
}

/** Choix d'une appli pour une case de l'accueil (appui long). */
@Composable
private fun Picker(title: String, onClose: () -> Unit, onReset: () -> Unit, onPick: (AppEntry) -> Unit) {
    BackHandler(onBack = onClose)
    Page(title, footer = {
        Btn("Annuler", Modifier.weight(1f), onClick = onClose)
        Btn("D'origine", Modifier.weight(1f), gold = true, onClick = onReset)
    }) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().window(), contentPadding = PaddingValues(vertical = 6.dp)) {
            itemsIndexed(Apps.all, key = { _, a -> a.id }) { i, app ->
                Row(
                    Modifier.enter(i).fillMaxWidth().tap { onPick(app) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AppIcon(app, 40.dp)
                    T(app.label, size = 24, lines = 1)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Mise à jour

@Composable
private fun UpdateDialog() {
    val release = Updates.offer ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val current = remember { Updater.currentBuild(ctx) }
    val busy = Updates.step == Updates.Step.Download
    BackHandler { if (!busy) Updates.no(ctx) }
    Box(
        Modifier.fillMaxSize().background(Color(0xB3070A18)).block().padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.fillMaxWidth().unfold(release.build).window().padding(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(62.dp).relief(), contentAlignment = Alignment.Center) {
                    Px(R.drawable.ic_contacts, Modifier.size(48.dp))
                }
                Column(Modifier.weight(1f)) {
                    T("Mettre à jour ?", size = 32, color = Pal.GoldHi, lines = 1)
                    T("Version $current vers ${release.build}", color = Pal.Dim, lines = 1)
                }
            }
            when (Updates.step) {
                Updates.Step.Ask -> if (release.notes.isNotEmpty()) T(release.notes, size = 23, lines = 8)
                Updates.Step.Permission ->
                    T("Autorise Château à installer des applis, reviens ici, puis touche Oui une deuxième fois.", size = 23)
                Updates.Step.Failed ->
                    T("La mise à jour n'a pas marché. Vérifie ta connexion, puis touche Oui pour réessayer.", size = 23)
                Updates.Step.Download -> {
                    T("Téléchargement : ${(Updates.progress * 100).toInt()} %", size = 23, lines = 1)
                    Box(Modifier.fillMaxWidth().height(18.dp).background(Pal.SlotLo)) {
                        Box(Modifier.fillMaxWidth(Updates.progress.coerceIn(0f, 1f)).height(18.dp).background(Pal.Gold))
                    }
                }
            }
            if (!busy) Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Btn("Non", Modifier.weight(1f)) { Updates.no(ctx) }
                Btn("Oui", Modifier.weight(1f), gold = true) { scope.launch { Updates.yes(ctx.applicationContext) } }
            }
        }
    }
}

// ---------------------------------------------------------------- Page sur mur de pierre

@Composable
private fun Page(
    title: String,
    side: String? = null,
    footer: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxSize().wall().block().windowInsetsPadding(WindowInsets.systemBars).imePadding()
            .padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(title, Modifier.weight(1f), size = 46, lines = 1)
            if (side != null) T(side, color = Pal.GoldHi, lines = 1)
        }
        content()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp), content = footer)
    }
}

// ---------------------------------------------------------------- Notifications

@Composable
private fun NotificationsScreen(resumes: Int, go: Go) {
    val ctx = LocalContext.current
    val items = Notifs.items
    val allowed = remember(resumes) { Notifs.allowed(ctx) }

    Column(Modifier.fillMaxSize().wall().windowInsetsPadding(WindowInsets(0, 0, 0, 0))) {
        Box(Modifier.fillMaxWidth()) {
            Px(R.drawable.sky, Modifier.matchParentSize())
            Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.onlyTop())) {
                T("Notifications", Modifier.padding(start = 22.dp, top = 8.dp), size = 46, lines = 1)
                T(
                    when (items.size) {
                        0 -> "Tout est éteint"
                        1 -> "1 fenêtre allumée"
                        else -> "${items.size} notifications"
                    },
                    Modifier.padding(start = 22.dp), color = Pal.GoldHi, lines = 1,
                )
                // On ne garde que le haut du château, le mur prend la suite.
                BoxWithConstraints(Modifier.fillMaxWidth().clipTop(58f / 130f)) { Castle(items.size) }
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (items.isEmpty()) item {
                T(
                    if (allowed) "Le château dort.\nPlus rien à lire." else "Je ne vois pas tes notifications.\nTouche ici pour m'y donner accès.",
                    Modifier.fillMaxWidth().window().tap { if (!allowed) go(Screen.Setup) }.padding(24.dp),
                    size = 26, align = TextAlign.Center,
                )
            }
            itemsIndexed(items, key = { _, n -> n.key }) { i, n ->
                NotifCard(n, Modifier.animateItem().enter(i))
            }
        }
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.systemBars.onlyBottom()).imePadding()
                .padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Btn("Accueil", Modifier.weight(1f)) { go(Screen.Home) }
            Btn("Tout éteindre", Modifier.weight(1f), gold = true) { Notifs.dismissAll() }
        }
    }
}

/** Une notification, avec sa réponse directe. */
@Composable
fun NotifCard(n: Notif, modifier: Modifier = Modifier, onOpen: () -> Unit = {}) {
    val ctx = LocalContext.current
    var replying by remember(n.key) { mutableStateOf(false) }
    var draft by remember(n.key) { mutableStateOf("") }
    Column(modifier.fillMaxWidth().window()) {
        Row(
            Modifier.fillMaxWidth().tap { Notifs.open(ctx, n); onOpen() }.padding(start = 10.dp, top = 7.dp, bottom = 7.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val app = Apps.byPackage(n.pkg)
            if (n.isMessage) Px(faceOf(n.title), Modifier.size(48.dp))
            else if (app != null) AppIcon(app, 46.dp)
            else Px(R.drawable.ic_mail, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    T(n.title, Modifier.weight(1f, fill = false), color = Pal.GoldHi, lines = 1)
                    T(whenText(n.time), color = Pal.Dim, lines = 1)
                }
                if (n.text.isNotEmpty()) T(n.text, size = 23, lines = 2)
            }
            if (n.clearable) Box(
                Modifier.size(44.dp).tap("Effacer") { Notifs.dismiss(n) }, contentAlignment = Alignment.Center,
            ) { Px(R.drawable.ui_close, Modifier.size(21.dp), "Effacer") }
        }
        if (n.reply != null) {
            if (replying) {
                val send: () -> Unit = {
                    val text = draft.trim()
                    if (text.isNotEmpty()) {
                        if (Notifs.reply(ctx, n, text)) { draft = ""; replying = false }
                        else Toast.makeText(ctx, "La réponse n'est pas partie", Toast.LENGTH_LONG).show()
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Field(draft, "Ta réponse", Modifier.weight(1f), action = ImeAction.Send, onAction = send) { draft = it }
                    IconBtn(Modifier.size(48.dp), gold = true, onClick = send) { Px(R.drawable.ui_send, Modifier.size(27.dp), "Envoyer") }
                }
            } else {
                T(
                    "Répondre",
                    Modifier.tap { draft = ""; replying = true }.padding(start = 70.dp, end = 20.dp, top = 4.dp, bottom = 14.dp),
                    color = Pal.Gold, lines = 1,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Inventaire

@Composable
private fun InventoryScreen(start: Kind?, go: Go) {
    val ctx = LocalContext.current
    var kind by remember(start) { mutableStateOf(start) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    val all = Apps.all
    val apps = remember(all, kind, query) {
        val q = flat(query.trim())
        all.filter { (kind == null || it.kind == kind) && flat(it.label).contains(q) }
    }
    val current = apps.firstOrNull { it.id == selected }

    Page("Inventaire", footer = {
        Btn("Accueil", Modifier.weight(1f)) { go(Screen.Home) }
        Btn("Ouvrir", Modifier.weight(1f), gold = current != null) { current?.let { Apps.launch(ctx, it) } }
    }) {
        Field(
            query, "Chercher une appli", Modifier.fillMaxWidth(), action = ImeAction.Go,
            onAction = { apps.firstOrNull()?.let { Apps.launch(ctx, it) } },
        ) { query = it }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Btn("Tout", Modifier.weight(1f), gold = kind == null, size = 23, height = 44.dp) { kind = null }
            Kind.values().forEach { k -> Btn(k.label, Modifier.weight(1f), gold = kind == k, size = 23, height = 44.dp) { kind = k } }
        }
        LazyVerticalGrid(
            GridCells.Fixed(4),
            Modifier.weight(1f).fillMaxWidth().window(),
            contentPadding = PaddingValues(8.dp),
        ) {
            gridItemsIndexed(apps, key = { _, a -> a.id }) { i, app ->
                val on = app.id == selected
                Column(
                    Modifier.animateItem().enter(i / 4).fillMaxWidth().background(if (on) Pal.Pick else Color.Transparent)
                        .tap(onLong = { Apps.info(ctx, app.pkg) }) { if (on) Apps.launch(ctx, app) else selected = app.id }
                        .padding(vertical = 9.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(Modifier.bob(on)) { AppIcon(app, 42.dp) }
                    T(app.label, size = 19, color = if (on) Pal.GoldHi else Pal.Text, lines = 1)
                }
            }
        }
        Column(Modifier.fillMaxWidth().window().padding(horizontal = 14.dp, vertical = 8.dp)) {
            T(current?.label ?: if (apps.isEmpty()) "Rien trouvé" else "Choisis un objet", color = Pal.GoldHi, lines = 1)
            T(
                when {
                    current != null -> "Retouche-le pour l'ouvrir"
                    apps.isEmpty() -> "Aucune appli à ce nom"
                    else -> "Appui long : infos de l'appli"
                },
                lines = 1,
            )
        }
    }
}

// ---------------------------------------------------------------- Options

@Composable
private fun SetupScreen(resumes: Int, go: Go) {
    val ctx = LocalContext.current
    var asked by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val live = remember(resumes) { Wallpapers.isLive(ctx) }
    val lock = remember(resumes) { LockService.enabled(ctx) }
    var animated by remember { mutableStateOf(Motion.wanted(ctx)) }
    var recents by remember { mutableStateOf(Recents.wanted(ctx)) }
    var shadeHelp by remember { mutableStateOf(false) }
    // Dans les Options, la zone de glissement se voit : pratique pour vérifier qu'elle est bien là.
    DisposableEffect(Unit) {
        LockService.tint(true)
        onDispose { LockService.tint(false) }
    }
    var shade by remember { mutableStateOf(LockService.shadeWanted(ctx)) }
    // Le choix du clavier s'ouvre dans une petite fenêtre : on revérifie quand elle se ferme.
    val focused = LocalWindowInfo.current.isWindowFocused
    val keysOn = remember(resumes, focused) { KeyboardPrefs.enabled(ctx) }
    val keysUsed = remember(resumes, focused) { KeyboardPrefs.selected(ctx) }
    var sound by remember { mutableStateOf(KeyboardPrefs.sound(ctx)) }
    var buzz by remember { mutableStateOf(KeyboardPrefs.buzz(ctx)) }
    var trial by remember { mutableStateOf("") }
    var creak by remember { mutableStateOf(ShadeSound.on(ctx)) }
    var clank by remember { mutableStateOf(LockSound.on(ctx)) }
    var fix by remember { mutableStateOf(KeyboardPrefs.fix(ctx)) }
    val (become, becomeDialog) = rememberBecomeSms()
    val phoneAccess = rememberPhoneAccess()
    val phone = remember(resumes, PhoneStore.version) { PhoneStore.canRead(ctx) && SmsStore.has(ctx, Manifest.permission.CALL_PHONE) }
    val (becomePhone, becomePhoneDialog) = rememberBecomePhone()
    val dialer = remember(resumes, PhoneStore.version) { PhoneStore.isDefault(ctx) }
    val smsApp = remember(resumes, SmsStore.version) { SmsStore.isDefault(ctx) }
    val google = remember(resumes) { KeyboardPrefs.systemSpeller(ctx) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked++
        SmsStore.observe(ctx)
        SmsStore.permissionsChanged()
    }
    val isHome = remember(resumes) {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ctx.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName == ctx.packageName
    }
    val notifs = remember(resumes) { Notifs.allowed(ctx) }
    val sms = remember(resumes, asked) { SmsStore.canRead(ctx) && SmsStore.has(ctx, Manifest.permission.SEND_SMS) }
    val contacts = remember(resumes, asked) { SmsStore.has(ctx, Manifest.permission.READ_CONTACTS) }

    Page("Options", footer = { Btn("Accueil", Modifier.weight(1f), gold = true) { go(Screen.Home) } }) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(6.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Quest(R.drawable.ic_donjon, "Écran d'accueil", "Choisir Château comme launcher", isHome) {
                    startSafely(ctx, Intent(Settings.ACTION_HOME_SETTINGS))
                }
            }
            item {
                Quest(R.drawable.ic_notes, "Notifications", "Allumer les fenêtres du château", notifs) {
                    startSafely(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            item {
                Quest(R.drawable.ic_sms, "SMS", "Lire et envoyer tes SMS", sms) {
                    ask.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS))
                }
            }
            item {
                Quest(R.drawable.ic_contacts, "Contacts", "Afficher les noms au lieu des numéros", contacts) {
                    ask.launch(arrayOf(Manifest.permission.READ_CONTACTS))
                }
            }
            item {
                Quest(R.drawable.ic_galerie, "Fond animé", "Choisis « Accueil et verrouillage »", live) { Wallpapers.chooseLive(ctx) }
            }
            if (LockService.supported) item {
                Quest(R.drawable.ic_meteo, "Double appui", "Éteindre l'écran depuis l'accueil", lock) {
                    startSafely(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            if (LockService.supported) item {
                Quest(
                    R.drawable.ic_cloud, "Volet du château",
                    if (!lock) "Il manque une autorisation : touche ici" else if (!LockService.awake) "Android l'a endormi : touche ici" else if (LockService.blocked) "Ton geste est senti, mais Android bloque le volet" else "Glisse depuis la bande dorée, tout en haut",
                    lock && shade && LockService.awake, if (lock && LockService.awake) (if (shade) "Oui" else "Non") else null,
                ) {
                    if (!lock || !LockService.awake) shadeHelp = true
                    else {
                        shade = !shade
                        LockService.setShade(ctx, shade)
                    }
                }
            }
            if (LockService.supported) item {
                val usage = remember(resumes) { Recents.allowed(ctx) }
                val ready = lock && LockService.awake
                Quest(
                    R.drawable.ic_donjon, "Applis récentes",
                    if (!ready) "Active d'abord Château dans l'accessibilité" else if (!usage) "Autorise Château à voir tes dernières applis" else "Le geste habituel ouvre la page du château",
                    ready && usage && recents, if (ready && usage) (if (recents) "Oui" else "Non") else null,
                ) {
                    if (!ready) shadeHelp = true
                    else if (!usage) Recents.ask(ctx)
                    else {
                        recents = !recents
                        Recents.setWanted(ctx, recents)
                    }
                }
            }
            if (lock) item {
                val report by produceState(LockService.report(ctx)) {
                    while (true) {
                        delay(500)
                        value = LockService.report(ctx)
                    }
                }
                T(report, Modifier.fillMaxWidth().window().padding(14.dp), size = 20, color = Pal.Dim)
            }
            item { BannerOptions(resumes) }
            item {
                Quest(R.drawable.ic_appels, "Téléphone", "Voir ton journal et appeler depuis Château", phone, onClick = phoneAccess)
            }
            item {
                Quest(R.drawable.ic_appels, "Écran d'appel", if (dialer) "Touche pour choisir une autre appli" else "Lever la herse pour décrocher", dialer) {
                    if (dialer) startSafely(ctx, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) else becomePhone()
                }
            }
            item {
                Quest(R.drawable.ic_mail, "Appli SMS", "Recevoir et gérer tes SMS dans Château", smsApp, onClick = become)
            }
            item { WeatherOptions(go) }
            item {
                Quest(
                    R.drawable.ic_calcul, "Clavier",
                    if (keysOn) "Choisir le clavier Château" else "D'abord, l'activer dans la liste", keysUsed,
                ) {
                    if (keysOn) ctx.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
                    else startSafely(ctx, Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
            }
            if (keysOn) item {
                Column(Modifier.fillMaxWidth().window().padding(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Field(trial, "Essaie le clavier ici", Modifier.fillMaxWidth(), single = false) { trial = it }
                    T(
                        if (google != null) "Correcteur : $google + dictionnaire libre de HeliBoard"
                        else "Correcteur : dictionnaire libre de HeliBoard, et celui du téléphone s'il est activé",
                        color = Pal.Dim,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Btn(if (fix) "Correction : oui" else "Correction : non", Modifier.weight(1f), size = 21, height = 44.dp) {
                            fix = !fix
                            KeyboardPrefs.setFix(ctx, fix)
                        }
                        Btn("Oublier mes mots", Modifier.weight(1f), size = 21, height = 44.dp) {
                            KeyboardPrefs.forget(ctx)
                            Toast.makeText(ctx, "Mots appris effacés", Toast.LENGTH_SHORT).show()
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Btn(if (buzz) "Vibration : oui" else "Vibration : non", Modifier.weight(1f), size = 21, height = 44.dp) {
                            buzz = !buzz
                            KeyboardPrefs.setBuzz(ctx, buzz)
                        }
                        Btn("Bruit : ${sound?.label ?: "non"}", Modifier.weight(1f), size = 21, height = 44.dp) {
                            sound = KeyboardPrefs.nextSound(ctx)
                        }
                    }
                }
            }
            item {
                Quest(R.drawable.ic_horloge, "Animations", "Coupées aussi en économie d'énergie", animated, if (animated) "Oui" else "Non") {
                    animated = !animated
                    Motion.set(ctx, animated)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().window().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    T("Le fond animé ne marche pas sur l'écran verrouillé ? Mets une image fixe du château à la place.")
                    Btn("Image fixe", Modifier.fillMaxWidth()) {
                        scope.launch {
                            val ok = withContext(Dispatchers.Default) { Wallpapers.setStillLock(ctx.applicationContext) }
                            Toast.makeText(ctx, if (ok) "C'est fait" else "Le téléphone a refusé l'image", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            item {
                Quest(
                    R.drawable.ic_donjon, "Bruit de la herse", "Quand tu éteins l'écran avec le bouton", clank, if (clank) "Oui" else "Non",
                ) {
                    clank = !clank
                    LockSound.set(ctx, clank)
                    if (clank) LockSound.play(ctx)
                }
            }
            item {
                Quest(R.drawable.ic_musique, "Bruits du volet", "Pont-levis, boutons, jauges et notifications", creak, if (creak) "Oui" else "Non") {
                    creak = !creak
                    ShadeSound.set(ctx, creak)
                    ShadeSound.play(ctx, ShadeSound.Noise.Open)
                }
            }
            item {
                val build = remember { Updater.currentBuild(ctx) }
                Quest(R.drawable.ic_contacts, "Mises à jour", "Tu as la version $build", true, "Vérifier") {
                    scope.launch {
                        Updates.checkNow(ctx.applicationContext)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
                    }
                }
            }
            if (!notifs || !sms || !lock || !smsApp || !dialer) item {
                Column(Modifier.fillMaxWidth().window().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    T("Android bloque une ligne ?", color = Pal.GoldHi, size = 24)
                    T("C'est normal pour un APK installé à la main. Ouvre la fiche de l'appli, touche les trois points en haut à droite, puis « Autoriser les paramètres restreints ».")
                    Btn("Ouvrir la fiche", Modifier.fillMaxWidth()) { Apps.info(ctx, ctx.packageName) }
                }
            }
            item {
                T("Sur l'accueil, un appui long sur une case permet d'y mettre l'appli de ton choix.", Modifier.fillMaxWidth().window().padding(16.dp))
            }
        }
    }
    becomeDialog()
    becomePhoneDialog()
    if (shadeHelp) ShadeHelp { shadeHelp = false }
}

/** Les bannières 16 bits : l'autorisation, puis les applis qui les utilisent. */
@Composable
private fun BannerOptions(resumes: Int) {
    val ctx = LocalContext.current
    val allowed = remember(resumes) { Banner.allowed(ctx) }
    var on by remember { mutableStateOf(Banner.wanted(ctx)) }
    var chosen by remember { mutableStateOf(Banner.apps(ctx)) }
    // Les applis déjà choisies, puis celles qui ont une notification en ce moment.
    val apps = (chosen + Notifs.items.map { it.pkg }).filter { it != ctx.packageName }.distinct().mapNotNull { Apps.byPackage(it) }
    Column(Modifier.fillMaxWidth().window().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        T("Bannières du château", size = 25, color = Pal.GoldHi, lines = 1)
        if (!allowed) {
            T("Pour remplacer la bannière de ton téléphone, Château doit pouvoir s'afficher par-dessus les autres applis.")
            Btn("Autoriser", Modifier.fillMaxWidth(), gold = true) { Banner.askPermission(ctx) }
        } else {
            Btn(if (on) "Bannières : oui" else "Bannières : non", Modifier.fillMaxWidth(), size = 22, height = 44.dp) {
                on = !on
                Banner.setWanted(ctx, on)
            }
            if (on) {
                T("Les SMS les utilisent déjà. Pour une autre appli, touche-la : sa page Android s'ouvre. Coupe-y l'affichage à l'écran (« pop-up »), en gardant le son.")
                if (apps.isEmpty()) T("Les applis apparaissent ici quand elles ont une notification.", color = Pal.Dim)
                apps.forEach { app ->
                    Row(
                        Modifier.fillMaxWidth().tap {
                            if (Banner.toggle(ctx, app.pkg)) startSafely(
                                ctx, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.pkg),
                            )
                            chosen = Banner.apps(ctx)
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppIcon(app, 34.dp)
                        T(app.label, Modifier.weight(1f), size = 23, lines = 1)
                        T(if (app.pkg in chosen) "Château" else "Android", color = if (app.pkg in chosen) Pal.Gold else Pal.Dim, lines = 1)
                    }
                }
            }
        }
    }
}

/** La météo du château : on tape sa ville, sans donner sa position. */
@Composable
private fun WeatherOptions(go: Go) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val city = WeatherStore.city
    val now = WeatherStore.now
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<City>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf(WeatherStore.dayAllowed(ctx)) }
    val search: () -> Unit = {
        if (query.isNotBlank() && !busy) {
            busy = true
            scope.launch {
                val list = WeatherStore.search(query)
                busy = false
                found = list.orEmpty()
                val problem = if (list == null) "La météo ne répond pas" else if (list.isEmpty()) "Ville introuvable" else null
                if (problem != null) Toast.makeText(ctx, problem, Toast.LENGTH_SHORT).show()
            }
        }
    }
    Column(Modifier.fillMaxWidth().window().padding(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        T("Météo du château", size = 25, color = Pal.GoldHi, lines = 1)
        T(
            when {
                city == null -> "Tape ta ville : il pleuvra sur le château quand il pleut chez toi."
                now?.temp == null -> "$city : météo en attente"
                else -> "$city : ${now.temp}°, ${now.sky.label.lowercase(Locale.FRENCH)}"
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(query, if (city == null) "Ta ville" else "Changer de ville", Modifier.weight(1f), action = ImeAction.Search, onAction = search) { query = it }
            Btn(if (busy) "..." else "Chercher", Modifier.width(104.dp), gold = true, size = 22, height = 48.dp, onClick = search)
        }
        found.forEach { c ->
            Column(
                Modifier.fillMaxWidth().relief().tap {
                    WeatherStore.choose(ctx, c)
                    found = emptyList()
                    query = ""
                }.padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                T(c.name, size = 24, lines = 1)
                if (c.region.isNotEmpty()) T(c.region, size = 19, color = Pal.Dim, lines = 1)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Btn("Voir les effets", Modifier.weight(1f), size = 21, height = 44.dp) {
                WeatherStore.demo()
                go(Screen.Home)
            }
            Btn(if (day) "Jour : oui" else "Toujours nuit", Modifier.weight(1f), size = 21, height = 44.dp) {
                day = !day
                WeatherStore.setDay(ctx, day)
            }
        }
        if (city != null) Btn("Oublier ma ville", Modifier.fillMaxWidth(), size = 21, height = 44.dp) { WeatherStore.forget(ctx) }
        T("Données : Open-Meteo.com", size = 18, color = Pal.Dim, lines = 1)
    }
}

@Composable
private fun Quest(sprite: Int, title: String, text: String, done: Boolean, state: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.enter(0).fillMaxWidth().window().tap(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(52.dp).relief(), contentAlignment = Alignment.Center) { Px(sprite, Modifier.size(36.dp)) }
        Column(Modifier.weight(1f)) {
            T(title, size = 25, color = Pal.GoldHi, lines = 1)
            T(text, lines = 2)
        }
        T(state ?: if (done) "Fait" else "À faire", color = if (done) Pal.Dim else Pal.Gold, lines = 1)
    }
}
