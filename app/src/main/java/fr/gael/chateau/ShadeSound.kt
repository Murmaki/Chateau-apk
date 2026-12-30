package fr.gael.chateau

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import kotlin.math.ceil

/** Les bruitages du volet : pont-levis, boutons, crans des jauges, notifications soufflées. */
object ShadeSound {
    enum class Noise(val file: Int) {
        Open(R.raw.volet_ouvre), Close(R.raw.volet_ferme), On(R.raw.volet_oui), Off(R.raw.volet_non),
        Page(R.raw.volet_page), Notch(R.raw.volet_cran), Puff(R.raw.volet_souffle),
    }

    private var pool: SoundPool? = null
    private val ids = HashMap<Noise, Int>()
    private val ready = HashSet<Int>()
    private var waiting: Pair<Noise, Long>? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)
    fun on(ctx: Context) = prefs(ctx).getBoolean("bruit_volet", true)
    fun set(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("bruit_volet", on).apply()

    /** À charger d'avance, pour que la chaîne se fasse entendre dès la descente. */
    fun load(context: Context) {
        if (pool != null) return
        val ctx = context.applicationContext
        val p = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        ).build()
        pool = p
        p.setOnLoadCompleteListener { _, id, status ->
            if (status != 0) return@setOnLoadCompleteListener
            ready += id
            // Premier volet après un démarrage : le son demandé trop tôt part dès qu'il est prêt.
            waiting?.takeIf { ids[it.first] == id }?.let { (noise, at) ->
                waiting = null
                if (SystemClock.uptimeMillis() - at < 250) play(ctx, noise)
            }
        }
        Noise.values().forEach { ids[it] = p.load(ctx, it.file, 1) }
    }

    /** Muet en vibreur, en silencieux et pendant un appel ; plus discret si de la musique joue. */
    fun play(ctx: Context, noise: Noise, rate: Float = 1f) {
        if (!on(ctx)) return
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || audio.mode != AudioManager.MODE_NORMAL) return
        load(ctx)
        val id = ids[noise] ?: return
        if (id !in ready) {
            waiting = noise to SystemClock.uptimeMillis()
            return
        }
        val v = if (audio.isMusicActive) 0.35f else 0.8f
        pool?.play(id, v, v, 1, 0, rate)
    }

    /** Cran allumé d'une jauge, de 0 à 16. */
    fun notch(at: Float): Int = ceil(at.coerceIn(0f, 1f) * 16 - 0.01f).toInt().coerceIn(0, 16)

    /** Plus la jauge est pleine, plus le cran est aigu. */
    fun pitch(notch: Int): Float = 0.6f + 0.9f * notch / 16
}
