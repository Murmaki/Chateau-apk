package fr.gael.chateau

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AColor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call as LiveCall
import android.telecom.CallAudioState
import android.telecom.TelecomManager
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** L'écran d'appel. Il s'affiche aussi par-dessus l'écran verrouillé. */
class CallActivity : ComponentActivity() {
    companion object {
        @Volatile var shown = false
            private set

        fun intent(ctx: Context) = Intent(ctx, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        fun open(ctx: Context) = Calls.tryTo { ctx.startActivity(intent(ctx)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(AColor.TRANSPARENT), SystemBarStyle.dark(AColor.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        setContent {
            val density = LocalDensity.current
            val motion = remember { Motion.allowed(this) }
            CompositionLocalProvider(
                LocalMotion provides motion,
                LocalDensity provides Density(density.density, density.fontScale.coerceIn(0.85f, 1.15f)),
            ) { CallScreen(motion) { finishAndRemoveTask() } }
        }
    }

    override fun onStart() {
        super.onStart()
        shown = true
    }

    override fun onStop() {
        shown = false
        super.onStop()
    }
}

@Suppress("DEPRECATION")
@Composable
private fun CallScreen(motion: Boolean, close: () -> Unit) {
    val ctx = LocalContext.current
    val version = Calls.version
    val calls = remember(version) { Calls.list() }
    val top = calls.firstOrNull()
    // Le retour n'arrête pas l'appel : il ramène à l'accueil, et la notification permet de revenir.
    BackHandler { (ctx as? Activity)?.moveTaskToBack(true) }
    Box(Modifier.fillMaxSize().background(Pal.Night)) {
        LivingScene(0, motion)
        when {
            top == null -> {
                LaunchedEffect(Unit) {
                    delay(1_500)
                    close()
                }
                T(Calls.ending, Modifier.align(Alignment.Center).unfold(Unit).window().padding(horizontal = 24.dp, vertical = 16.dp), size = 28, color = Pal.GoldHi)
            }
            top.state == LiveCall.STATE_RINGING -> Visitor(top, calls.getOrNull(1))
            top.state == LiveCall.STATE_SELECT_PHONE_ACCOUNT -> ChooseSim(top)
            else -> Talking(top, calls.getOrNull(1))
        }
    }
}

@Composable
private fun Who(call: LiveCall, line: String) {
    val ctx = LocalContext.current
    val people = SmsStore.version
    val name = remember(call, Calls.version, people) { Calls.name(ctx, call) }
    val number = remember(call, Calls.version) { Calls.number(call) }
    Column(
        Modifier.fillMaxWidth().window().padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Portrait(name, listOf(number), Sender.Person, 112.dp)
        Spacer(Modifier.height(2.dp))
        T(name, size = 38, color = Pal.GoldHi, lines = 2, align = TextAlign.Center)
        val pretty = remember(number) { PhoneStore.pretty(ctx, number) }
        if (number.isNotEmpty() && pretty != name) T(pretty, size = 24, color = Pal.Dim, lines = 1)
        T(line, size = 25, lines = 2, align = TextAlign.Center)
    }
}

private val QUICK = listOf("Je te rappelle plus tard.", "Je suis occupé, tu peux m'écrire ?", "J'arrive !", "Je ne peux pas parler pour le moment.")

/** Un visiteur est aux portes : lever la herse pour décrocher, la baisser pour refuser. */
@Composable
private fun Visitor(call: LiveCall, other: LiveCall?) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val pull = remember(call) { Animatable(0f) }
    var done by remember(call) { mutableStateOf(false) }
    var texts by remember(call) { mutableStateOf(false) }
    val finger = remember(call) { floatArrayOf(0f) }
    val reach = with(LocalDensity.current) { 96.dp.toPx() }
    val number = remember(call, Calls.version) { Calls.number(call) }

    fun finish(open: Boolean) {
        if (done) return
        done = true
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (open) Calls.answer(call) else Calls.refuse(call)
    }

    // Si Android n'a pas pris la commande, la herse redevient utilisable.
    LaunchedEffect(done) {
        if (done) {
            delay(2_500)
            pull.snapTo(0f)
            done = false
        }
    }

    Herse { (-pull.value / reach).coerceIn(0f, 1f) * 0.45f }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).padding(horizontal = 26.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.6f))
        Who(call, if (other == null) "Un visiteur est aux portes du château" else "Décrocher mettra ${remember(other) { Calls.name(ctx, other) }} en attente")
        Spacer(Modifier.weight(1f))
        T("Lève la herse pour décrocher", size = 24, color = Color(0xFF9BE3A4), lines = 1, shadow = true)
        Spacer(Modifier.height(74.dp))
        Box(
            Modifier.size(150.dp, 76.dp)
                .graphicsLayer { translationY = pull.value }
                .relief(gold = true)
                .semantics {
                    contentDescription = "Herse"
                    customActions = listOf(
                        CustomAccessibilityAction("Décrocher") { finish(true); true },
                        CustomAccessibilityAction("Refuser") { finish(false); true },
                    )
                }
                .pointerInput(call) {
                    detectVerticalDragGestures(
                        onDragStart = { finger[0] = 0f },
                        onDragEnd = {
                            when {
                                finger[0] <= -reach * 0.85f -> finish(true)
                                finger[0] >= reach * 0.85f -> finish(false)
                                else -> scope.launch { pull.animateTo(0f, tween(160)) }
                            }
                        },
                        onDragCancel = { scope.launch { pull.animateTo(0f, tween(160)) } },
                    ) { change, dy ->
                        change.consume()
                        finger[0] = (finger[0] + dy).coerceIn(-reach, reach)
                        val to = finger[0]
                        if (!done) scope.launch { pull.snapTo(to) }
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Px(R.drawable.ic_appels, Modifier.size(52.dp)) }
        Spacer(Modifier.height(74.dp))
        T("Baisse-la pour refuser", size = 24, color = Color(0xFFFF9AA3), lines = 1, shadow = true)
        Spacer(Modifier.weight(0.5f))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (number.isNotEmpty() && SmsStore.has(ctx, Manifest.permission.SEND_SMS)) Btn("Refuser par SMS", Modifier.weight(1f), size = 21) { texts = true }
            Btn("Silence", Modifier.weight(1f), size = 21) { PhoneStore.hush(ctx) }
        }
    }
    if (texts) Menu(
        "Refuser avec un message",
        QUICK.map { text ->
            Choice(text) {
                finish(false)
                val app = ctx.applicationContext
                thread {
                    val ok = SmsStore.send(app, number, text)
                    Handler(Looper.getMainLooper()).post { Toast.makeText(app, if (ok) "Message envoyé" else "Message non envoyé", Toast.LENGTH_LONG).show() }
                }
            }
        },
    ) { texts = false }
}

/** Deux cartes SIM : avec laquelle appeler ? */
@SuppressLint("MissingPermission")
@Composable
private fun ChooseSim(call: LiveCall) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val telecom = remember { ctx.getSystemService(TelecomManager::class.java) }
    val sims = remember(call) { runCatching { telecom?.callCapablePhoneAccounts }.getOrNull().orEmpty() }
    var chosen by remember(call) { mutableStateOf(false) }
    if (chosen) return
    Menu(
        "Appeler avec quelle carte ?",
        sims.mapIndexed { i, handle ->
            val label = runCatching { telecom?.getPhoneAccount(handle)?.label?.toString() }.getOrNull()
            Choice("SIM ${i + 1}" + if (label.isNullOrBlank()) "" else " : $label") {
                chosen = true
                Calls.tryTo { call.phoneAccountSelected(handle, false) }
            }
        } + Choice("Annuler", danger = true) { Calls.refuse(call) },
    ) {
        // Le menu se ferme juste avant de lancer le choix : on attend de savoir si une carte a été prise.
        view.post { if (!chosen) Calls.refuse(call) }
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Suppress("DEPRECATION")
@Composable
private fun Talking(call: LiveCall, other: LiveCall?) {
    val ctx = LocalContext.current
    val version = Calls.version
    val audio = Calls.audio
    var pad by remember { mutableStateOf(false) }
    var typed by remember(call) { mutableStateOf("") }
    val state = remember(version, call) { call.state }
    val now by produceState(System.currentTimeMillis(), call) {
        while (true) {
            value = System.currentTimeMillis()
            delay(500)
        }
    }
    val since = call.details?.connectTimeMillis ?: 0L
    val line = when (state) {
        LiveCall.STATE_ACTIVE -> if (since > 0) clock(now - since) else "En ligne"
        LiveCall.STATE_HOLDING -> "En attente"
        LiveCall.STATE_DIALING -> "Ça sonne chez lui..."
        LiveCall.STATE_DISCONNECTING -> "On raccroche..."
        else -> "Le messager part..."
    }
    val can = call.details?.callCapabilities ?: 0
    val routes = audio?.supportedRouteMask ?: 0
    val route = audio?.route ?: CallAudioState.ROUTE_EARPIECE
    val quiet = if (routes and CallAudioState.ROUTE_WIRED_HEADSET != 0) CallAudioState.ROUTE_WIRED_HEADSET else CallAudioState.ROUTE_EARPIECE

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).padding(horizontal = 26.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (other != null) Row(
            Modifier.fillMaxWidth().window().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T(remember(other, version) { Calls.name(ctx, other) } + ", en attente", Modifier.weight(1f), size = 23, lines = 1)
            Btn("Échanger", Modifier.size(112.dp, 40.dp), size = 21, height = 40.dp) { Calls.tryTo { other.unhold() } }
        }
        if (pad) {
            T(
                typed.ifEmpty { remember(call, version) { Calls.name(ctx, call) } + ", " + line },
                Modifier.fillMaxWidth().window().padding(14.dp), size = 30, lines = 1, align = TextAlign.Center,
            )
            Spacer(Modifier.weight(1f))
            Pad(onHoldOne = {}) { key ->
                val c = key.single()
                if (c != '+') {
                    typed = (typed + c).takeLast(18)
                    Calls.digit(call, c)
                }
            }
        } else {
            Spacer(Modifier.weight(0.35f))
            Who(call, line)
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val muted = audio?.isMuted == true
                Tile(if (muted) R.drawable.tel_muet else R.drawable.tel_micro, if (muted) "Micro coupé" else "Micro", muted, Modifier.weight(1f)) { Calls.mute(!muted) }
                val loud = route == CallAudioState.ROUTE_SPEAKER
                Tile(R.drawable.tel_hp, "Haut-parleur", loud, Modifier.weight(1f)) {
                    Calls.route(if (loud) quiet else CallAudioState.ROUTE_SPEAKER)
                }
                val blue = route == CallAudioState.ROUTE_BLUETOOTH
                Tile(R.drawable.tel_bt, "Bluetooth", blue, Modifier.weight(1f), routes and CallAudioState.ROUTE_BLUETOOTH != 0) {
                    Calls.route(if (blue) quiet else CallAudioState.ROUTE_BLUETOOTH)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Tile(R.drawable.tel_clavier, "Clavier", false, Modifier.weight(1f)) { pad = true }
                val held = state == LiveCall.STATE_HOLDING
                Tile(R.drawable.tel_pause, if (held) "Reprendre" else "Attente", held, Modifier.weight(1f), can and LiveCall.Details.CAPABILITY_HOLD != 0) {
                    Calls.tryTo { if (held) call.unhold() else call.hold() }
                }
                val merge = other != null && (can and LiveCall.Details.CAPABILITY_MERGE_CONFERENCE != 0 || other in call.conferenceableCalls)
                if (merge) Tile(R.drawable.tel_plus, "Réunir", false, Modifier.weight(1f)) {
                    Calls.tryTo { if (other!! in call.conferenceableCalls) call.conference(other) else call.mergeConference() }
                } else Tile(R.drawable.tel_plus, "Ajouter", false, Modifier.weight(1f), other == null && state == LiveCall.STATE_ACTIVE) {
                    startSafely(ctx, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("composer", ""))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (pad) Btn("Fermer", Modifier.weight(1f), height = 58.dp) { pad = false }
            Box(
                Modifier.weight(1.6f).height(58.dp).tap { Calls.refuse(call) }.relief().background(Pal.Red),
                contentAlignment = Alignment.Center,
            ) { T("Raccrocher", size = 28, lines = 1) }
        }
    }
    Calls.waiting?.let { rest ->
        Ask(Question("Envoyer la suite ?", "Ce numéro demande d'envoyer : $rest", "Envoyer") { Calls.tryTo { call.postDialContinue(true) } }) {
            Calls.waiting = null
        }
    }
}

@Composable
fun Tile(icon: Int, label: String, on: Boolean, modifier: Modifier, enabled: Boolean = true, size: Int = 19, onClick: () -> Unit) {
    Column(
        modifier.height(84.dp).graphicsLayer { alpha = if (enabled) 1f else 0.45f }.button(on) { if (enabled) onClick() },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Px(icon, Modifier.size(33.dp))
        T(label, size = size, color = if (on) Pal.OnGold else Pal.Text, lines = 1)
    }
}

/** « Appeler ce numéro » ou « journal d'appels », demandé par une autre appli. Rien n'est appelé sans ton appui. */
class DialActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val data = intent.data
        when {
            data?.scheme == "tel" -> open.putExtra("composer", data.schemeSpecificPart.orEmpty())
            intent.action == Intent.ACTION_DIAL -> open.putExtra("composer", "")
            else -> open.putExtra("journal", true)
        }
        startActivity(open)
        finish()
    }
}
