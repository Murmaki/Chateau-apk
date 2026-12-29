package fr.gael.chateau

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.core.content.ContextCompat

/** La herse tombe quand l'écran s'éteint, quelle que soit l'appli ouverte. */
object LockSound {
    private var pool: SoundPool? = null
    private var gate = 0

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("bruit_verrou", true)
    fun set(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("bruit_verrou", on).apply()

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
                if (on(ctx)) play(ctx)
            }
        }
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Silence en mode silencieux ou vibreur, pendant un appel et quand de la musique joue. */
    fun play(ctx: Context) {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || audio.mode != AudioManager.MODE_NORMAL || audio.isMusicActive) return
        pool?.play(gate, 0.8f, 0.8f, 1, 0, 1f)
    }
}
