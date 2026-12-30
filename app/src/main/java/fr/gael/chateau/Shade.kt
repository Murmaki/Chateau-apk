package fr.gael.chateau

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color as AColor
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Ce que le volet peut lire et changer dans le téléphone. */
object Phone {
    /** État de la lampe, tenu à jour par Android. */
    var torch by mutableStateOf(false)
        private set
    private var lamp: String? = null

    fun watchTorch(ctx: Context) {
        if (lamp != null) return
        val cameras = ctx.getSystemService(CameraManager::class.java) ?: return
        runCatching {
            lamp = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            cameras.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(id: String, on: Boolean) {
                        if (id == lamp) torch = on
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }
    }

    fun toggleTorch(ctx: Context) {
        val id = lamp ?: return tell(ctx, "Je ne trouve pas la lampe")
        runCatching { ctx.getSystemService(CameraManager::class.java)!!.setTorchMode(id, !torch) }
            .onFailure { tell(ctx, "La lampe est occupée par l'appareil photo") }
    }

    private fun tell(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    private fun global(ctx: Context, key: String) = Settings.Global.getInt(ctx.contentResolver, key, 0) != 0

    @Suppress("DEPRECATION")
    fun wifi(ctx: Context) = runCatching { ctx.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled == true }.getOrDefault(false)
    fun bluetooth(ctx: Context) = global(ctx, "bluetooth_on")
    fun data(ctx: Context) = global(ctx, "mobile_data")
    fun plane(ctx: Context) = global(ctx, Settings.Global.AIRPLANE_MODE_ON)

    /** Android réserve ces interrupteurs au système : on ouvre sa petite fenêtre. */
    fun openWifi(ctx: Context) = startSafely(ctx, Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS))
    fun openData(ctx: Context) =
        startSafely(ctx, Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS))

    private fun canWrite(ctx: Context): Boolean {
        if (Settings.System.canWrite(ctx)) return true
        tell(ctx, "Autorise Château à modifier les réglages, puis reviens")
        startSafely(ctx, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
        return false
    }

    fun rotates(ctx: Context) = Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 0
    fun toggleRotation(ctx: Context) {
        if (canWrite(ctx)) Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (rotates(ctx)) 0 else 1)
    }

    /** L'œil voit mieux les petites différences dans le sombre : la course du curseur en tient compte. */
    fun toLevel(at: Float): Int = (at.coerceIn(0f, 1f).pow(2.2f) * 254 + 1).roundToInt()
    fun toSlider(level: Int): Float = ((level - 1).coerceIn(0, 254) / 254f).pow(1 / 2.2f)

    fun light(ctx: Context) = toSlider(Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128))
    fun setLight(ctx: Context, at: Float): Boolean {
        if (!canWrite(ctx)) return false
        val r = ctx.contentResolver
        // La luminosité automatique ignorerait ton réglage.
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, toLevel(at))
        return true
    }

    private fun audio(ctx: Context) = ctx.getSystemService(AudioManager::class.java)
    fun volume(ctx: Context): Float = audio(ctx)?.let { it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / it.getStreamMaxVolume(AudioManager.STREAM_MUSIC) } ?: 0f
    fun setVolume(ctx: Context, at: Float) {
        val a = audio(ctx) ?: return
        runCatching { a.setStreamVolume(AudioManager.STREAM_MUSIC, (at * a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(), 0) }
    }

    fun rings(ctx: Context) = audio(ctx)?.ringerMode == AudioManager.RINGER_MODE_NORMAL
    fun toggleRing(ctx: Context) {
        runCatching { audio(ctx)!!.ringerMode = if (rings(ctx)) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL }
    }

    fun quiet(ctx: Context): Boolean {
        val f = ctx.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter ?: return false
        return f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    fun toggleQuiet(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.isNotificationPolicyAccessGranted) {
            tell(ctx, "Autorise Château à gérer « Ne pas déranger »")
            startSafely(ctx, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return
        }
        runCatching {
            nm.setInterruptionFilter(if (quiet(ctx)) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }
    }

    fun battery(ctx: Context): String {
        val b = ctx.getSystemService(BatteryManager::class.java) ?: return ""
        val level = b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level !in 0..100) return ""
        return "$level %" + if (b.isCharging) ", en charge" else ""
    }

    /** La musique ou la vidéo en cours, si l'accès aux notifications est donné. */
    fun player(ctx: Context): MediaController? = runCatching {
        ctx.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(ComponentName(ctx, NotifService::class.java))
            ?.firstOrNull { !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() }
    }.getOrNull()
}

/** Le volet du château, à la place de celui du téléphone. */
class ShadeActivity : ComponentActivity() {
    companion object {
        @Volatile var shown = false
            private set

        /** Vrai dès que le volet demandé s'est affiché, même s'il a déjà été refermé. */
        @Volatile var seen = false
            private set

        fun open(ctx: Context) {
            seen = false
            runCatching { ctx.startActivity(Intent(ctx, ShadeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }
        }
    }

    private var before: Screen? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(AColor.TRANSPARENT), SystemBarStyle.dark(AColor.TRANSPARENT))
        Phone.watchTorch(applicationContext)
        if (savedInstanceState == null) ShadeSound.play(applicationContext, ShadeSound.Noise.Open)
        WeatherStore.refresh(this)
        setContent {
            val density = LocalDensity.current
            val motion = remember { Motion.allowed(this) }
            CompositionLocalProvider(
                LocalMotion provides motion,
                LocalDensity provides Density(density.density, density.fontScale.coerceIn(0.85f, 1.15f)),
            ) { ShadeScreen { leave() } }
        }
    }

    private fun leave() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onStart() {
        super.onStart()
        shown = true
        seen = true
        before = Banner.front
        // Pas de bannière par-dessus le volet : le message y est déjà.
        Banner.front = Screen.Notifications
        Banner.dropSoon()
    }

    override fun onStop() {
        shown = false
        if (Banner.front == Screen.Notifications) Banner.front = before
        super.onStop()
        // Une autre appli s'est ouverte : le volet ne doit pas réapparaître au retour.
        if (!isChangingConfigurations) leave()
    }
}

@Composable
private fun ShadeScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val down = remember { Animatable(if (motion) 0f else 1f) }
    val tall = remember { intArrayOf(1) }
    val finger = remember { floatArrayOf(1f) }
    var leaving by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { down.animateTo(1f, tween(280, easing = LinearOutSlowInEasing)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick++
        }
    }
    fun leave() {
        if (leaving) return
        leaving = true
        ShadeSound.play(ctx, ShadeSound.Noise.Close)
        scope.launch {
            if (motion) down.animateTo(0f, tween(180, easing = FastOutLinearInEasing))
            close()
        }
    }
    BackHandler { leave() }
    // Le son du bouton qui s'éteint part avant l'action : passer en vibreur le rendrait muet.
    val act: (Boolean, () -> Unit) -> () -> Unit = { was, run ->
        {
            if (was) ShadeSound.play(ctx, ShadeSound.Noise.Off)
            run()
            if (!was) ShadeSound.play(ctx, ShadeSound.Noise.On)
            tick++
        }
    }
    val page: (() -> Unit) -> () -> Unit = { run ->
        {
            ShadeSound.play(ctx, ShadeSound.Noise.Page)
            run()
        }
    }
    val items = Notifs.items
    val count = remember { intArrayOf(items.size) }
    LaunchedEffect(items.size) {
        if (items.size < count[0] && !leaving) ShadeSound.play(ctx, ShadeSound.Noise.Puff)
        count[0] = items.size
    }

    Column(
        Modifier.fillMaxSize()
            .onSizeChanged { tall[0] = it.height }
            .graphicsLayer { translationY = -(1f - down.value) * size.height }
            .wall().block().windowInsetsPadding(WindowInsets.systemBars).imePadding(),
    ) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "heure") { Clock(tick) }
            item(key = "cases") {
                val on = remember(tick) { listOf(Phone.wifi(ctx), Phone.data(ctx), Phone.bluetooth(ctx), Phone.plane(ctx), Phone.rings(ctx), Phone.quiet(ctx), Phone.rotates(ctx)) }
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                        Tile(R.drawable.v_wifi, "Wi-Fi", on[0], Modifier.weight(1f), size = 18, onClick = page { Phone.openWifi(ctx) })
                        Tile(R.drawable.v_data, "Données", on[1], Modifier.weight(1f), size = 18, onClick = page { Phone.openData(ctx) })
                        Tile(R.drawable.tel_bt, "Bluetooth", on[2], Modifier.weight(1f), size = 18, onClick = page { startSafely(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) })
                        Tile(R.drawable.v_avion, "Avion", on[3], Modifier.weight(1f), size = 18, onClick = page { startSafely(ctx, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                        Tile(R.drawable.v_lampe, "Lampe", Phone.torch, Modifier.weight(1f), size = 18, onClick = act(Phone.torch) { Phone.toggleTorch(ctx) })
                        Tile(
                            if (on[4]) R.drawable.v_cloche else R.drawable.v_vibre, if (on[4]) "Sonnerie" else "Vibreur", on[4],
                            Modifier.weight(1f), size = 18, onClick = act(on[4]) { Phone.toggleRing(ctx) },
                        )
                        Tile(R.drawable.v_lune, "Silence", on[5], Modifier.weight(1f), size = 18, onClick = act(on[5]) { Phone.toggleQuiet(ctx) })
                        Tile(R.drawable.v_tourne, "Rotation", on[6], Modifier.weight(1f), size = 18, onClick = act(on[6]) { Phone.toggleRotation(ctx) })
                    }
                }
            }
            item(key = "curseurs") {
                Column(Modifier.fillMaxWidth().window().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Gauge(R.drawable.sun, "Luminosité", remember(tick) { Phone.light(ctx) }) { Phone.setLight(ctx, it) }
                    Gauge(R.drawable.tel_hp, "Volume", remember(tick) { Phone.volume(ctx) }) {
                        Phone.setVolume(ctx, it)
                        true
                    }
                }
            }
            item(key = "musique") { Music(tick) { tick++ } }
            if (items.isEmpty()) item(key = "vide") {
                T(
                    if (Notifs.allowed(ctx)) "Le château dort.\nPlus rien à lire." else "Donne l'accès aux notifications dans Options.",
                    Modifier.fillMaxWidth().window().padding(20.dp), size = 24, align = TextAlign.Center,
                )
            }
            itemsIndexed(items, key = { _, n -> n.key }) { _, n -> NotifCard(n, Modifier.animateItem()) { leave() } }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Btn("Volet Android", Modifier.weight(1f), size = 22) {
                ShadeSound.play(ctx, ShadeSound.Noise.Page)
                close()
                if (!LockService.original()) Toast.makeText(ctx, "Active Château dans l'accessibilité", Toast.LENGTH_SHORT).show()
            }
            Btn("Tout éteindre", Modifier.weight(1f), gold = true, size = 22) { Notifs.dismissAll() }
        }
        // La poignée : on la pousse vers le haut pour refermer.
        Box(
            Modifier.fillMaxWidth().height(34.dp).semantics { contentDescription = "Fermer le volet" }.tap { leave() }
                .pointerInput(Unit) {
                    // Le volet suit le doigt ; lâché assez haut, il se referme, sinon il redescend.
                    detectVerticalDragGestures(
                        onDragStart = { finger[0] = down.value },
                        onDragEnd = { if (finger[0] < 0.88f) leave() else scope.launch { down.animateTo(1f, tween(160)) } },
                        onDragCancel = { scope.launch { down.animateTo(1f, tween(160)) } },
                    ) { change, dy ->
                        change.consume()
                        finger[0] = (finger[0] + dy / tall[0]).coerceIn(0f, 1f)
                        val to = finger[0]
                        if (!leaving) scope.launch { down.snapTo(to) }
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(84.dp, 9.dp).background(Pal.Gold)) }
    }
}

@Composable
private fun Clock(tick: Int) {
    val ctx = LocalContext.current
    val now = remember(tick) { Date() }
    val weather = WeatherStore.now
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            T(SimpleDateFormat("HH:mm", Locale.FRENCH).format(now), size = 60, lines = 1)
            T(SimpleDateFormat("EEEE d MMMM", Locale.FRENCH).format(now).replaceFirstChar { it.uppercase() }, size = 24, color = Pal.GoldHi, lines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            if (weather != null) T(listOfNotNull(weather.temp?.let { "$it°" }, weather.sky.label).joinToString(" "), size = 22, color = Pal.Dim, lines = 1)
            T(remember(tick) { Phone.battery(ctx) }, size = 24, color = Pal.Dim, lines = 1)
        }
    }
}

/** Une jauge de jeu : dix crans dorés, qu'on remplit du doigt. */
@Composable
private fun Gauge(icon: Int, label: String, value: Float, set: (Float) -> Boolean) {
    val ctx = LocalContext.current
    var held by remember { mutableStateOf<Float?>(null) }
    val at = held ?: value
    val notch = remember { intArrayOf(-1) }
    // Un clic par cran franchi, de plus en plus aigu.
    val change by rememberUpdatedState { v: Float ->
        val from = if (notch[0] < 0) ShadeSound.notch(value) else notch[0]
        val ok = set(v)
        val to = ShadeSound.notch(v)
        if (ok && to != from) ShadeSound.play(ctx, ShadeSound.Noise.Notch, ShadeSound.pitch(to))
        notch[0] = to
        ok
    }
    LaunchedEffect(value) {
        held = null
        notch[0] = -1
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Px(icon, Modifier.size(28.dp), label)
        Box(
            Modifier.weight(1f).height(34.dp)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                    setProgress { change(it.coerceIn(0f, 1f)) }
                }
                .pointerInput(Unit) { detectTapGestures { p -> val v = (p.x / size.width).coerceIn(0f, 1f); if (change(v)) held = v } }
                .pointerInput(Unit) {
                    var refused = false
                    detectHorizontalDragGestures(onDragStart = { refused = false }) { c, _ ->
                        c.consume()
                        val v = (c.position.x / size.width).coerceIn(0f, 1f)
                        if (!refused) {
                            if (change(v)) held = v else refused = true
                        }
                    }
                }
                .drawBehind {
                    val gap = 3.dp.toPx()
                    val w = (size.width - gap * 15) / 16
                    for (i in 0 until 16) {
                        val x = i * (w + gap)
                        val full = at * 16 > i + 0.01f
                        drawRect(if (full) Pal.Gold else Pal.SlotLo, Offset(x, 0f), Size(w, size.height))
                        drawRect(if (full) Pal.GoldHi else Pal.Slot, Offset(x, 0f), Size(w, gap))
                        if (full) drawRect(Pal.GoldLo, Offset(x, size.height - gap), Size(w, gap))
                    }
                },
        )
    }
}

@Composable
private fun Music(tick: Int, changed: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember(tick) { Phone.player(ctx) } ?: return
    val data = player.metadata ?: return
    val playing = player.playbackState?.state == PlaybackState.STATE_PLAYING
    Row(
        Modifier.fillMaxWidth().window().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Px(R.drawable.ic_musique, Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            T(data.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(), size = 23, color = Pal.GoldHi, lines = 1)
            T(data.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(), size = 20, color = Pal.Dim, lines = 1)
        }
        val keys = player.transportControls
        IconBtn(Modifier.size(38.dp), onClick = { keys.skipToPrevious(); changed() }) { Px(R.drawable.v_avant, Modifier.size(20.dp), "Précédent") }
        IconBtn(Modifier.size(42.dp), gold = true, onClick = { if (playing) keys.pause() else keys.play(); changed() }) {
            Px(if (playing) R.drawable.tel_pause else R.drawable.v_lire, Modifier.size(22.dp), if (playing) "Pause" else "Lire")
        }
        IconBtn(Modifier.size(38.dp), onClick = { keys.skipToNext(); changed() }) { Px(R.drawable.v_apres, Modifier.size(20.dp), "Suivant") }
    }
}

object ShadeHelpSeen {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)
    fun get(ctx: Context) = prefs(ctx).getBoolean("volet_explique", false)
    fun set(ctx: Context) = prefs(ctx).edit().putBoolean("volet_explique", true).apply()
}

/** Dit exactement quoi activer pour que le volet du château remplace celui du téléphone. */
@Composable
fun ShadeHelp(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val asleep = LockService.enabled(ctx)
    Menu(
        if (asleep) "Le volet est endormi" else "Volet du château",
        listOf(
            Choice(if (asleep) "Ouvrir l'accessibilité" else "1. Ouvrir l'accessibilité") { startSafely(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            Choice(if (asleep) "Ouvrir la fiche" else "2. C'est grisé : ouvrir la fiche") { Apps.info(ctx, ctx.packageName) },
            Choice("Voir le volet") { ShadeActivity.open(ctx) },
            Choice("Plus tard") {},
        ),
        note = if (asleep) "Dans l'accessibilité, touche « Château : volet et double appui », coupe-le, puis remets-le."
        else "Pour qu'il descende depuis le haut de l'écran, touche « Château : volet et double appui » dans l'accessibilité, et active-le. " +
            "Si la ligne est grisée : dans la fiche, touche les trois points, puis « Autoriser les paramètres restreints ».",
        onClose = onClose,
    )
}
