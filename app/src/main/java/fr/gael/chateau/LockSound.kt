package fr.gael.chateau

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat

/** La herse tombe quand tu éteins l'écran toi-même, quelle que soit l'appli ouverte. */
object LockSound {
    private var pool: SoundPool? = null
    private var gate = 0

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("bruit_verrou", true)
    fun set(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("bruit_verrou", on).apply()

    /** Dernier appui sur l'écran (heure seulement, donnée par le service du volet), ou 0 si on ne sait pas. */
    @Volatile var touched = 0L

    /** Dernière demande d'extinction par double appui. */
    @Volatile var asked = 0L

    /** Le téléphone a servi depuis la dernière extinction. Une notif qui allume l'écran verrouillé ne compte pas. */
    private var used = true

    /**
     * Android ne dit pas pourquoi l'écran s'éteint. Tout seul, il attend la durée de veille après le dernier appui :
     * plus tôt, c'est donc le bouton. Sans cette heure, on regarde si le téléphone s'est verrouillé aussitôt,
     * ce que le bouton fait et que la mise en veille fait en général avec un délai.
     */
    fun byHand(now: Long, touched: Long, sleep: Long, asked: Long, locked: Boolean): Boolean = when {
        asked > 0 && now - asked < 3_000 -> true
        touched > 0 -> now - touched < sleep - 500
        else -> locked
    }

    private fun locked(ctx: Context) = ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun event(ctx: Context, action: String?) {
        if (action != Intent.ACTION_SCREEN_OFF) {
            if (action == Intent.ACTION_USER_PRESENT || !locked(ctx)) used = true
            return
        }
        val sleep = Settings.System.getLong(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 30_000L)
        val hand = byHand(SystemClock.uptimeMillis(), touched, sleep, asked, locked(ctx))
        if (used && hand && on(ctx)) play(ctx)
        used = false
    }

    /** Appelé par l'accueil et par l'accès aux notifications, qui reste vivant en arrière-plan. */
    fun watch(context: Context) {
        if (pool != null) return
        val ctx = context.applicationContext
        pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        ).build().also { gate = it.load(ctx, R.raw.herse, 1) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                event(ctx, i.action)
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Silence en mode silencieux ou vibreur, pendant un appel et quand de la musique joue. */
    fun play(ctx: Context) {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || audio.mode != AudioManager.MODE_NORMAL || audio.isMusicActive) return
        pool?.play(gate, 0.8f, 0.8f, 1, 0, 1f)
    }
}
