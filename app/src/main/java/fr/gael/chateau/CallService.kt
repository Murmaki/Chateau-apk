package fr.gael.chateau

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telecom.Call as LiveCall
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Les appels en cours. Android nous les confie quand Château est l'appli Téléphone. */
@Suppress("DEPRECATION")
object Calls {
    internal var service: CallService? = null
    private val live = ArrayList<LiveCall>()

    /** Augmente à chaque changement, pour redessiner l'écran. */
    var version by mutableIntStateOf(0)
        internal set
    var audio by mutableStateOf<CallAudioState?>(null)
        internal set

    /** Pourquoi le dernier appel s'est terminé. */
    var ending by mutableStateOf("Appel terminé")
        private set

    /** Suite de chiffres en attente d'un accord (numéros du type 01...;1234). */
    var waiting by mutableStateOf<String?>(null)

    private fun rank(c: LiveCall) = when (c.state) {
        LiveCall.STATE_RINGING -> 0
        LiveCall.STATE_SELECT_PHONE_ACCOUNT -> 1
        LiveCall.STATE_NEW, LiveCall.STATE_CONNECTING, LiveCall.STATE_DIALING, LiveCall.STATE_PULLING_CALL -> 2
        LiveCall.STATE_ACTIVE -> 3
        LiveCall.STATE_HOLDING -> 4
        else -> 5
    }

    /** Les appels à montrer, le plus urgent d'abord. Les membres d'une réunion sont regroupés. */
    fun list(): List<LiveCall> = live.filter { it.parent == null && it.state != LiveCall.STATE_DISCONNECTED }.sortedBy { rank(it) }

    fun any() = version >= 0 && list().isNotEmpty()

    internal fun add(c: LiveCall) {
        live += c
        version++
    }

    internal fun remove(c: LiveCall) {
        live -= c
        val cause = c.details?.disconnectCause
        ending = when (cause?.code) {
            DisconnectCause.BUSY -> "La ligne est occupée"
            DisconnectCause.ERROR -> cause.description?.toString()?.ifBlank { null } ?: "L'appel n'a pas pu passer"
            DisconnectCause.MISSED -> "Appel manqué"
            DisconnectCause.REJECTED -> "Appel refusé"
            else -> "Appel terminé"
        }
        waiting = null
        version++
    }

    internal fun clear() {
        live.clear()
        version++
    }

    fun number(c: LiveCall): String {
        val d = c.details ?: return ""
        if (d.handlePresentation != TelecomManager.PRESENTATION_ALLOWED || d.handle?.scheme == "voicemail") return ""
        return d.handle?.schemeSpecificPart.orEmpty()
    }

    fun name(ctx: Context, c: LiveCall): String {
        val d = c.details ?: return "Inconnu"
        if (d.hasProperty(LiveCall.Details.PROPERTY_CONFERENCE)) return "Réunion à ${c.children.size + 1}"
        if (d.handle?.scheme == "voicemail") return "Messagerie"
        val n = number(c)
        if (n.isEmpty()) return "Numéro masqué"
        return SmsStore.contact(ctx, n).name.takeIf { it != n } ?: d.callerDisplayName?.ifBlank { null } ?: PhoneStore.pretty(ctx, n)
    }

    fun answer(c: LiveCall) = tryTo { c.answer(VideoProfile.STATE_AUDIO_ONLY) }
    fun refuse(c: LiveCall) = tryTo { if (c.state == LiveCall.STATE_RINGING) c.reject(false, null) else c.disconnect() }

    fun mute(on: Boolean) = tryTo { service?.setMuted(on) }
    fun route(r: Int) = tryTo { service?.setAudioRoute(r) }

    fun digit(c: LiveCall, key: Char) = tryTo {
        c.playDtmfTone(key)
        Handler(Looper.getMainLooper()).postDelayed({ tryTo { c.stopDtmfTone() } }, 160)
    }

    fun tryTo(block: () -> Unit) {
        runCatching(block).onFailure { Log.e("ChateauAppel", "Commande refusée", it) }
    }
}

/** Reçoit les appels d'Android. La sonnerie et les urgences restent gérées par le téléphone. */
@Suppress("DEPRECATION")
class CallService : InCallService() {
    private val main = Handler(Looper.getMainLooper())
    private var near: PowerManager.WakeLock? = null

    private val watcher = object : LiveCall.Callback() {
        override fun onStateChanged(call: LiveCall, state: Int) = update()
        override fun onDetailsChanged(call: LiveCall, details: LiveCall.Details) = update()
        override fun onChildrenChanged(call: LiveCall, children: MutableList<LiveCall>) = update()
        override fun onParentChanged(call: LiveCall, parent: LiveCall?) = update()
        override fun onConferenceableCallsChanged(call: LiveCall, others: MutableList<LiveCall>) = update()
        override fun onPostDialWait(call: LiveCall, remaining: String) {
            Calls.waiting = remaining
        }
    }

    override fun onCallAdded(call: LiveCall) {
        Calls.service = this
        Calls.audio = callAudioState
        call.registerCallback(watcher)
        Calls.add(call)
        update()
        Banner.dropSoon()
        if (call.state == LiveCall.STATE_RINGING) ring(call) else CallActivity.open(this)
    }

    override fun onCallRemoved(call: LiveCall) {
        call.unregisterCallback(watcher)
        Calls.remove(call)
        update()
    }

    override fun onCallAudioStateChanged(state: CallAudioState?) {
        Calls.audio = state
        update()
    }

    override fun onBringToForeground(showDialpad: Boolean) = CallActivity.open(this)

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        release()
        Calls.clear()
        Calls.service = null
        CallNotif.cancel(this)
        super.onDestroy()
    }

    /** Téléphone en main : l'écran du château s'ouvre. Écran éteint ou verrouillé : Android l'allume. */
    private fun ring(call: LiveCall) {
        val awake = getSystemService(PowerManager::class.java)?.isInteractive == true &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        CallNotif.show(this, loud = !awake)
        if (awake) CallActivity.open(this)
        main.postDelayed({
            if (call.state != LiveCall.STATE_RINGING || CallActivity.shown) return@postDelayed
            // L'écran ne s'est pas ouvert : on prévient de l'autre façon, pour ne jamais sonner sans rien montrer.
            if (awake) {
                CallNotif.cancel(this)
                CallNotif.show(this, loud = true)
            } else if (getSystemService(NotificationManager::class.java)?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                CallActivity.open(this)
            }
        }, 1_000)
    }

    private fun update() {
        Calls.version++
        val calls = Calls.list()
        val top = calls.firstOrNull()
        if (top == null) CallNotif.cancel(this)
        else if (top.state != LiveCall.STATE_RINGING) CallNotif.show(this, loud = false)
        // Contre l'oreille, l'écran s'éteint pour éviter les appuis de la joue.
        val talking = calls.any { it.state == LiveCall.STATE_ACTIVE || it.state == LiveCall.STATE_DIALING } &&
            top?.state != LiveCall.STATE_RINGING
        if (talking && Calls.audio?.route == CallAudioState.ROUTE_EARPIECE) hold() else release()
    }

    @SuppressLint("WakelockTimeout")
    private fun hold() {
        if (near?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
        Calls.tryTo {
            val lock = near ?: power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "chateau:oreille").also {
                it.setReferenceCounted(false)
                near = it
            }
            lock.acquire()
        }
    }

    private fun release() {
        val lock = near ?: return
        if (lock.isHeld) Calls.tryTo { lock.release() }
    }
}

object CallNotif {
    private const val RING = "appel_entrant"
    private const val TALK = "appel_en_cours"
    private const val TAG = "appel"
    private const val ID = 77

    fun prepare(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(RING, "Appel entrant", NotificationManager.IMPORTANCE_HIGH).apply {
                // La sonnerie est jouée par le téléphone.
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(NotificationChannel(TALK, "Appel en cours", NotificationManager.IMPORTANCE_LOW))
    }

    @Suppress("DEPRECATION")
    fun show(ctx: Context, loud: Boolean) {
        val call = Calls.list().firstOrNull() ?: return
        prepare(ctx)
        val ringing = call.state == LiveCall.STATE_RINGING
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(ctx, ID, CallActivity.intent(ctx), flags)
        fun act(what: String, code: Int) =
            PendingIntent.getBroadcast(ctx, code, Intent(ctx, CallAction::class.java).setAction(what), flags)
        val b = NotificationCompat.Builder(ctx, if (loud) RING else TALK)
            .setSmallIcon(R.drawable.ic_stat_sms).setContentTitle(Calls.name(ctx, call))
            .setContentText(if (ringing) "Aux portes du château" else if (call.state == LiveCall.STATE_HOLDING) "En attente" else "Appel en cours")
            .setContentIntent(open).setOngoing(true).setCategory(NotificationCompat.CATEGORY_CALL).setColor(0xFFFFAE52.toInt())
            .setPriority(if (loud) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (loud) b.setFullScreenIntent(open, true)
        if (ringing) b.addAction(0, "Décrocher", act("decrocher", 1)).addAction(0, "Refuser", act("raccrocher", 2))
        else b.addAction(0, "Raccrocher", act("raccrocher", 2))
        val since = call.details?.connectTimeMillis ?: 0L
        if (!ringing && since > 0 && call.state == LiveCall.STATE_ACTIVE) b.setWhen(since).setUsesChronometer(true).setShowWhen(true)
        Calls.tryTo { NotificationManagerCompat.from(ctx).notify(TAG, ID, b.build()) }
    }

    fun cancel(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(TAG, ID)
}

/** Boutons de la notification d'appel. */
class CallAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val call = Calls.list().firstOrNull() ?: return
        if (intent.action == "decrocher") Calls.answer(call) else Calls.refuse(call)
    }
}
