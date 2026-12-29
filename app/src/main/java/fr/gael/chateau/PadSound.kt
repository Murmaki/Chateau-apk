package fr.gael.chateau

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool

/** Un bruitage par touche du pavé : les notes montent de 1 à 9, puis *, 0 et # ont leur propre son. */
class PadSound(private val ctx: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()

    private val notes = mapOf(
        "1" to R.raw.num_1, "2" to R.raw.num_2, "3" to R.raw.num_3, "4" to R.raw.num_4, "5" to R.raw.num_5, "6" to R.raw.num_6,
        "7" to R.raw.num_7, "8" to R.raw.num_8, "9" to R.raw.num_9, "0" to R.raw.num_0, "*" to R.raw.num_etoile, "#" to R.raw.num_diese,
    ).mapValues { pool.load(ctx, it.value, 1) }

    fun play(key: String) {
        if (ctx.getSystemService(AudioManager::class.java)?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        notes[key]?.let { pool.play(it, 0.9f, 0.9f, 1, 0, 1f) }
    }

    fun release() = pool.release()
}
