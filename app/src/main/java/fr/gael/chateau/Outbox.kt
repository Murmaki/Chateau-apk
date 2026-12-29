package fr.gael.chateau

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.telephony.PhoneNumberUtils
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tes envois, notés par Château dès l'appui sur la flèche. Ils s'affichent aussitôt, et restent visibles
 * tant qu'Android ne les a pas rangés lui-même parmi les SMS du téléphone.
 */
object Outbox {
    class Entry(val id: Long, val thread: Long, val address: String, val text: String, val date: Long, val status: Status)

    private var cache: List<Entry>? = null
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("envois", Context.MODE_PRIVATE)

    @Synchronized
    fun all(ctx: Context): List<Entry> = cache ?: runCatching {
        val a = JSONArray(prefs(ctx).getString("liste", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val status = Status.valueOf(o.getString("e"))
            // L'appli a été fermée pendant l'envoi : on ne prétend pas savoir s'il est encore en cours.
            Entry(o.getLong("i"), o.getLong("f"), o.getString("a"), o.getString("t"), o.getLong("d"), if (status == Status.Sending) Status.Done else status)
        }
    }.getOrDefault(emptyList()).also { cache = it }

    @Synchronized
    private fun save(ctx: Context, list: List<Entry>) {
        val kept = list.takeLast(500)
        cache = kept
        val a = JSONArray()
        kept.forEach { a.put(JSONObject().put("i", it.id).put("f", it.thread).put("a", it.address).put("t", it.text).put("d", it.date).put("e", it.status.name)) }
        prefs(ctx).edit().putString("liste", a.toString()).apply()
    }

    @Synchronized
    fun settle(ctx: Context, id: Long, ok: Boolean) {
        val list = all(ctx)
        if (list.none { it.id == id }) return
        save(ctx, list.map {
            // Un morceau raté suffit à marquer tout le message comme raté.
            if (it.id != id || it.status == Status.Failed) it
            else Entry(it.id, it.thread, it.address, it.text, it.date, if (ok) Status.Done else Status.Failed)
        })
        SmsStore.changed()
    }

    @Synchronized
    fun remove(ctx: Context, ids: Set<Long>) {
        if (ids.isNotEmpty()) save(ctx, all(ctx).filter { it.id !in ids })
    }

    fun forgetThread(ctx: Context, thread: Long) = remove(ctx, all(ctx).filter { it.thread == thread }.map { it.id }.toSet())

    /** Affiche le message tout de suite, puis l'envoie en arrière-plan. */
    fun send(context: Context, thread: Long, address: String, text: String) {
        val ctx = context.applicationContext
        val now = System.currentTimeMillis()
        synchronized(this) { save(ctx, all(ctx) + Entry(now, thread, address, text, now, Status.Sending)) }
        SmsStore.changed()
        thread(name = "envoi") {
            if (!SmsStore.send(ctx, address, text, now)) settle(ctx, now, ok = false)
        }
    }

    /** Les envois de cette conversation qu'Android n'a pas encore rangés. */
    fun missing(ctx: Context, thread: Long, address: String?, stored: List<Sms>): List<Sms> {
        val mine = all(ctx).filter {
            (thread > 0 && it.thread == thread) || (address != null && PhoneNumberUtils.compare(it.address, address))
        }
        val (found, left) = match(mine, stored)
        remove(ctx, found)
        return left.map { Sms(-it.id, false, it.text, it.date, true, it.status) }
    }

    /** Associe chaque envoi à une seule ligne du téléphone : même texte, à peu près à la même heure. */
    fun match(entries: List<Entry>, stored: List<Sms>): Pair<Set<Long>, List<Entry>> {
        val rows = stored.filter { it.mine && !it.mms }.toMutableList()
        val found = HashSet<Long>()
        val left = ArrayList<Entry>()
        entries.sortedBy { it.date }.forEach { e ->
            val row = rows.filter { it.body.trim() == e.text.trim() && it.date - e.date in -3_000L..600_000L }.minByOrNull { it.date }
            if (row == null) left += e else {
                rows.remove(row)
                found += e.id
            }
        }
        return found to left
    }

    // ------------------------------------------------------------ La flèche qui part

    private var pool: SoundPool? = null
    private var arrow = 0

    fun prepareSound(ctx: Context) {
        if (pool != null) return
        pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        ).build().also { arrow = it.load(ctx.applicationContext, R.raw.fleche, 1) }
    }

    fun playSound(ctx: Context) {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL && audio.mode == AudioManager.MODE_NORMAL) pool?.play(arrow, 0.7f, 0.7f, 1, 0, 1f)
    }
}
