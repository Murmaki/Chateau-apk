package fr.gael.chateau

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Une appli et la dernière fois qu'elle a été à l'écran. */
class Used(val pkg: String, val time: Long)

object Recents {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("recents", Context.MODE_PRIVATE)
    fun wanted(ctx: Context) = prefs(ctx).getBoolean("oui", true)
    fun setWanted(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("oui", on).apply()

    @Suppress("DEPRECATION")
    fun allowed(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(AppOpsManager::class.java)!!
            .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun ask(ctx: Context) {
        Toast.makeText(ctx, "Active Château dans la liste, puis reviens", Toast.LENGTH_LONG).show()
        val page = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        val direct = Intent(page).setData(Uri.fromParts("package", ctx.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(direct) }.isFailure) startSafely(ctx, page)
    }

    /** L'écran des applis récentes du téléphone, tel qu'Android le déclare. */
    val system: ComponentName? by lazy {
        runCatching {
            val res = Resources.getSystem()
            ComponentName.unflattenFromString(res.getString(res.getIdentifier("config_recentsComponentName", "string", "android")))
        }.getOrNull()
    }

    fun isSystemPage(name: CharSequence?) = name != null && name.contains("recents", ignoreCase = true)

    private fun resumed(ctx: Context, from: Long, each: (UsageEvents.Event) -> Unit) {
        runCatching {
            val events = ctx.getSystemService(UsageStatsManager::class.java)!!.queryEvents(from, System.currentTimeMillis() + 1_000)
            while (events.hasNextEvent()) {
                val e = UsageEvents.Event()
                events.getNextEvent(e)
                @Suppress("DEPRECATION")
                if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) each(e)
            }
        }
    }

    /** Faux si une autre appli est déjà passée devant : le geste ne faisait que traverser les récentes. */
    fun stillOpen(ctx: Context): Boolean {
        var last: String? = null
        resumed(ctx, System.currentTimeMillis() - 10_000) { last = it.className ?: "" }
        return last == null || isSystemPage(last)
    }

    /** Les applis vues depuis le démarrage du téléphone (24 h au plus), la dernière d'abord. */
    fun list(ctx: Context): List<Used> {
        val now = System.currentTimeMillis()
        val times = HashMap<String, Long>()
        resumed(ctx, maxOf(now - 24 * 3_600_000L, now - SystemClock.elapsedRealtime())) { times[it.packageName] = it.timeStamp }
        return sort(times, prefs(ctx).all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap())
    }

    /** Une appli rangée ne revient que si on l'a rouverte depuis. */
    fun sort(times: Map<String, Long>, put: Map<String, Long>): List<Used> =
        times.filter { (pkg, t) -> t > (put[pkg] ?: 0L) }.map { Used(it.key, it.value) }.sortedByDescending { it.time }

    fun putAway(ctx: Context, apps: List<Used>) {
        val e = prefs(ctx).edit()
        apps.forEach { e.putLong(it.pkg, System.currentTimeMillis()) }
        e.apply()
    }
}

/** Les applis récentes, à la place de l'écran du téléphone. */
class RecentsActivity : ComponentActivity() {
    companion object {
        @Volatile var shown = false
            private set

        fun open(ctx: Context) {
            runCatching {
                ctx.startActivity(Intent(ctx, RecentsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(AColor.TRANSPARENT), SystemBarStyle.dark(AColor.TRANSPARENT))
        setContent {
            val density = LocalDensity.current
            val motion = remember { Motion.allowed(this) }
            val opened = remember { SystemClock.uptimeMillis() }
            CompositionLocalProvider(
                LocalMotion provides motion,
                LocalOpened provides opened,
                LocalDensity provides Density(density.density, density.fontScale.coerceIn(0.85f, 1.15f)),
            ) { RecentsScreen(::home) }
        }
    }

    /** Derrière se cache l'écran du téléphone : on repart donc toujours vers l'accueil. */
    private fun home() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onStart() {
        super.onStart()
        shown = true
    }

    override fun onStop() {
        shown = false
        super.onStop()
        if (!isChangingConfigurations) finish()
    }
}

@Composable
private fun RecentsScreen(home: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    var version by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<Pair<Used, AppEntry>?>(null) }
    LaunchedEffect(Unit) {
        if (Apps.all.isEmpty()) {
            val (all, roles) = withContext(Dispatchers.IO) { Apps.load(app) }
            Apps.all = all
            Apps.roles = roles
        }
    }
    val used by produceState<List<Used>?>(null, version) { value = withContext(Dispatchers.IO) { Recents.list(app) } }
    val cards = used?.mapNotNull { u -> Apps.byPackage(u.pkg)?.let { u to it } }?.take(30)
    fun put(list: List<Used>) {
        Recents.putAway(app, list)
        version++
    }
    BackHandler(onBack = home)

    Column(
        Modifier.fillMaxSize().wall().block().windowInsetsPadding(WindowInsets.systemBars)
            .padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        T("Applis récentes", size = 42, lines = 1)
        if (cards != null && cards.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            T("La cour est vide.", Modifier.window().padding(20.dp), size = 26, align = TextAlign.Center)
        } else LazyVerticalGrid(
            GridCells.Fixed(2), Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(5.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            itemsIndexed(cards.orEmpty(), key = { _, c -> c.first.pkg }) { i, (u, a) ->
                Card(u, a, Modifier.animateItem().enter(i / 2), { Apps.launch(ctx, a) }, { picked = u to a }) { put(listOf(u)) }
            }
        }
        T("Glisse une carte sur le côté pour la ranger. Appui long pour éteindre l'appli.", size = 20, color = Pal.Dim)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Btn("Accueil", Modifier.weight(1f), size = 23, onClick = home)
            Btn("Tout ranger", Modifier.weight(1f), gold = true, size = 23) { put(used.orEmpty()) }
        }
    }
    picked?.let { (u, a) ->
        Menu(
            a.label,
            listOf(
                Choice("Ouvrir") { Apps.launch(ctx, a) },
                Choice("Ranger la carte") { put(listOf(u)) },
                Choice("Éteindre l'appli", danger = true) { Apps.info(ctx, a.pkg) },
                Choice("Fermer dans les récentes d'Android") {
                    if (!LockService.originalRecents()) Toast.makeText(ctx, "Active Château dans l'accessibilité", Toast.LENGTH_SHORT).show()
                },
                Choice("Annuler") {},
            ),
            note = "Android ne laisse pas une appli en éteindre une autre. « Éteindre » ouvre sa fiche : touche « Forcer l'arrêt ».",
        ) { picked = null }
    }
}

@Composable
private fun Card(used: Used, app: AppEntry, modifier: Modifier, onOpen: () -> Unit, onLong: () -> Unit, onAway: () -> Unit) {
    val scope = rememberCoroutineScope()
    val x = remember { Animatable(0f) }
    val pulled = remember { floatArrayOf(0f) }
    Box(
        modifier.fillMaxWidth()
            .graphicsLayer {
                translationX = x.value
                alpha = 1f - (abs(x.value) / size.width).coerceIn(0f, 1f)
            }
            .window()
            .pointerInput(used.pkg) {
                detectHorizontalDragGestures(
                    onDragStart = { pulled[0] = 0f },
                    onDragEnd = {
                        val go = abs(pulled[0]) > size.width * 0.4f
                        scope.launch {
                            x.animateTo(if (go) size.width * (if (pulled[0] > 0) 1f else -1f) else 0f, tween(130))
                            if (go) onAway()
                        }
                    },
                    onDragCancel = { scope.launch { x.animateTo(0f, tween(130)) } },
                ) { change, dx ->
                    change.consume()
                    pulled[0] += dx
                    val to = pulled[0]
                    scope.launch { x.snapTo(to) }
                }
            }
            .tap(onLong = onLong, onClick = onOpen),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            AppIcon(app, 68.dp)
            T(app.label, size = 23, lines = 1, align = TextAlign.Center)
            T(whenText(used.time), size = 20, color = Pal.Dim, lines = 1)
        }
        Box(Modifier.align(Alignment.TopEnd).size(44.dp).tap(onClick = onAway), contentAlignment = Alignment.Center) {
            Px(R.drawable.ui_close, Modifier.size(18.dp), "Ranger ${app.label}")
        }
    }
}
