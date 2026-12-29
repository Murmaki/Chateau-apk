package fr.gael.chateau

import android.Manifest
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.BlockedNumberContract
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

enum class Sender { Person, Shop, Code }

class Contact(val name: String, val photo: Uri?, val lookup: Uri?)

class Conversation(
    val thread: Long,
    val addresses: List<String>,
    val name: String,
    val last: String,
    val date: Long,
    val mine: Boolean,
    val unread: Boolean,
    val pinned: Boolean,
    val muted: Boolean,
    val sender: Sender,
) {
    val address: String get() = addresses.joinToString(";")
}

enum class Status { Done, Sending, Failed, ToDownload }

class Sms(
    val id: Long,
    val mms: Boolean,
    val body: String,
    val date: Long,
    val mine: Boolean,
    val status: Status,
    val photos: List<Uri> = emptyList(),
    /** Autres pièces jointes (son, vidéo, carte de visite) : on indique au moins qu'elles existent. */
    val other: String? = null,
    val from: String? = null,
) {
    val key: String get() = (if (mms) "m" else "s") + id
    val uri: Uri get() = ContentUris.withAppendedId(if (mms) Telephony.Mms.CONTENT_URI else Telephony.Sms.CONTENT_URI, id)
}

class Found(val thread: Long, val address: String, val name: String, val body: String, val date: Long)

/** Réglages par conversation, gardés sur le téléphone. */
object SmsPrefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("sms_reglages", Context.MODE_PRIVATE)
    private fun ids(ctx: Context, key: String) = p(ctx).getStringSet(key, null).orEmpty().toSet()
    private fun toggle(ctx: Context, key: String, thread: Long) {
        val now = ids(ctx, key)
        val id = thread.toString()
        p(ctx).edit().putStringSet(key, if (id in now) now - id else now + id).apply()
        SmsStore.changed()
    }

    fun pinned(ctx: Context) = ids(ctx, "epingles")
    fun muted(ctx: Context) = ids(ctx, "muets")
    fun togglePin(ctx: Context, thread: Long) = toggle(ctx, "epingles", thread)
    fun toggleMute(ctx: Context, thread: Long) = toggle(ctx, "muets", thread)

    fun draft(ctx: Context, thread: Long) = p(ctx).getString("brouillon_$thread", "").orEmpty()
    fun setDraft(ctx: Context, thread: Long, text: String) {
        val e = p(ctx).edit()
        if (text.isBlank()) e.remove("brouillon_$thread") else e.putString("brouillon_$thread", text)
        e.apply()
    }

    /** Portrait choisi à la main (0 à 7), ou -1. */
    fun face(ctx: Context, name: String) = p(ctx).getInt("portrait_$name", -1)
    fun nextFace(ctx: Context, name: String) {
        val next = face(ctx, name) + 1
        p(ctx).edit().putInt("portrait_$name", if (next > 7) -1 else next).apply()
        SmsStore.changed()
    }

    fun forget(ctx: Context, thread: Long) {
        val id = thread.toString()
        p(ctx).edit().putStringSet("epingles", pinned(ctx) - id).putStringSet("muets", muted(ctx) - id).remove("brouillon_$id").apply()
    }
}

object SmsStore {
    private const val TAG = "ChateauSms"

    /** Change à chaque nouveau message : l'interface relit alors la liste. */
    var version by mutableIntStateOf(0)
        private set

    /** Conversation affichée à l'écran : elle ne déclenche pas de notification. */
    @Volatile var openThread = 0L

    private val people = ConcurrentHashMap<String, Contact>()
    private var observing = false
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun changed() {
        main.post { version++ }
    }

    fun has(ctx: Context, permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    fun canRead(ctx: Context) = has(ctx, Manifest.permission.READ_SMS)

    /** Château est-il l'appli SMS du téléphone ? Sinon, Android interdit de supprimer ou de marquer lu. */
    fun isDefault(ctx: Context) = Telephony.Sms.getDefaultSmsPackage(ctx) == ctx.packageName

    fun askDefault(ctx: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.getSystemService(RoleManager::class.java)
                ?.takeIf { it.isRoleAvailable(RoleManager.ROLE_SMS) }
                ?.createRequestRoleIntent(RoleManager.ROLE_SMS)
        } else {
            @Suppress("DEPRECATION")
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, ctx.packageName)
        }

    fun permissionsChanged() {
        people.clear()
        changed()
    }

    fun observe(ctx: Context) {
        if (observing || !canRead(ctx)) return
        observing = true
        val observer = object : ContentObserver(main) {
            private val tell = Runnable { version++ }
            override fun onChange(selfChange: Boolean) {
                // Android signale souvent plusieurs changements d'un coup.
                main.removeCallbacks(tell)
                main.postDelayed(tell, 120)
            }
        }
        for (uri in listOf("content://sms", "content://mms", "content://mms-sms")) {
            runCatching { ctx.applicationContext.contentResolver.registerContentObserver(Uri.parse(uri), true, observer) }
        }
    }

    // ------------------------------------------------------------ Contacts

    fun contact(ctx: Context, address: String): Contact {
        if (!has(ctx, Manifest.permission.READ_CONTACTS) || address.any { it.isLetter() }) return Contact(address, null, null)
        return people.getOrPut(address) {
            runCatching {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
                val cols = arrayOf(
                    ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
                    ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.LOOKUP_KEY,
                )
                ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) null
                    else Contact(
                        c.getString(0) ?: address, c.getString(1)?.let { Uri.parse(it) },
                        ContactsContract.Contacts.getLookupUri(c.getLong(2), c.getString(3)),
                    )
                }
            }.getOrNull() ?: Contact(address, null, null)
        }
    }

    fun nameOf(ctx: Context, addresses: List<String>): String =
        addresses.joinToString(", ") { a ->
            val name = contact(ctx, a).name
            if (addresses.size > 1) name.substringBefore(' ') else name
        }.ifEmpty { "Inconnu" }

    /** Contacts dont le nom ou le numéro correspond : nom et numéro. */
    fun searchContacts(ctx: Context, query: String): List<Pair<String, String>> {
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return emptyList()
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val uri = if (query.isBlank()) phone
        else Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(query.trim()))
        val out = LinkedHashMap<String, Pair<String, String>>()
        runCatching {
            ctx.contentResolver.query(
                uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 200) {
                    val number = c.getString(1) ?: continue
                    val name = c.getString(0) ?: number
                    out.putIfAbsent(name + PhoneNumberUtils.normalizeNumber(number).takeLast(9), name to number)
                }
            }
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------ Lecture

    private val CODE_WORDS = Regex("code|v[ée]rification|validation|authentification|mot de passe|otp|pin", RegexOption.IGNORE_CASE)
    private val CODE = Regex("(?<![\\d.,/:-])(\\d{3}[ -]\\d{3}|\\d{4,8})(?![\\d,/:%€-]|\\.\\d)")

    /** Le code de vérification contenu dans un message, s'il y en a un. */
    fun codeIn(body: String): String? {
        if (!CODE_WORDS.containsMatchIn(body)) return null
        return CODE.find(body)?.value?.filter { it.isDigit() }
    }

    private val STOP = Regex("STOP\\s*(?:SMS)?\\s*(?:au|:)?\\s*(\\d{5})(?!\\d)", RegexOption.IGNORE_CASE)

    /** Le numéro court auquel répondre STOP pour ne plus recevoir une pub. */
    fun stopNumber(body: String): String? = STOP.find(body)?.groupValues?.get(1)

    /** Pas de réponse possible à un nom (une marque, par exemple). */
    fun canReply(addresses: List<String>) = addresses.isNotEmpty() && addresses.all { a -> a.none { it.isLetter() } || '@' in a }

    fun senderOf(addresses: List<String>, last: String): Sender {
        val a = addresses.singleOrNull() ?: return Sender.Person
        val shop = a.any { it.isLetter() } || a.count { it.isDigit() } <= 6
        return if (!shop) Sender.Person else if (codeIn(last) != null) Sender.Code else Sender.Shop
    }

    private fun seen(ctx: Context) = ctx.getSharedPreferences("sms_lus", Context.MODE_PRIVATE)

    private class LastSms(val address: String?, val body: String, val date: Long, val mine: Boolean)

    fun conversations(ctx: Context): List<Conversation> {
        if (!canRead(ctx)) return emptyList()
        val seen = seen(ctx)
        val pinned = SmsPrefs.pinned(ctx)
        val muted = SmsPrefs.muted(ctx)

        val lasts = HashMap<Long, LastSms>()
        val unread = HashSet<Long>()
        runCatching {
            val cols = arrayOf(
                Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ,
            )
            ctx.contentResolver.query(Telephony.Sms.CONTENT_URI, cols, null, null, "${Telephony.Sms.DATE} DESC")?.use { c ->
                var rows = 0
                while (c.moveToNext() && rows++ < 8000) {
                    val thread = c.getLong(0)
                    val inbox = c.getInt(4) == Telephony.Sms.MESSAGE_TYPE_INBOX
                    if (c.getInt(4) == Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                    if (inbox && c.getInt(5) == 0) unread += thread
                    if (thread !in lasts) lasts[thread] = LastSms(c.getString(1), c.getString(2).orEmpty(), c.getLong(3), !inbox)
                }
            }
        }

        val out = ArrayList<Conversation>()
        fun add(thread: Long, addresses: List<String>, date: Long, text: String, mine: Boolean, isUnread: Boolean) {
            out += Conversation(
                thread, addresses, nameOf(ctx, addresses), text.replace('\n', ' ').trim(), date, mine,
                isUnread && date > seen.getLong(thread.toString(), 0L),
                thread.toString() in pinned, thread.toString() in muted, senderOf(addresses, text),
            )
        }
        val listed = HashSet<Long>()
        runCatching {
            val known = HashMap<String, String>()
            ctx.contentResolver.query(Uri.parse("content://mms-sms/canonical-addresses"), arrayOf("_id", "address"), null, null, null)
                ?.use { c -> while (c.moveToNext()) known[c.getString(0)] = c.getString(1).orEmpty() }
            ctx.contentResolver.query(
                Uri.parse("content://mms-sms/conversations?simple=true"),
                arrayOf("_id", "date", "recipient_ids", "read", "message_count"), "message_count > 0", null, "date DESC",
            )?.use { c ->
                while (c.moveToNext() && listed.size < 500) {
                    val thread = c.getLong(0)
                    val sms = lasts[thread]
                    val addresses = c.getString(2).orEmpty().split(' ').mapNotNull { known[it] }.filter { it.isNotEmpty() }
                        .ifEmpty { listOfNotNull(sms?.address) }
                    if (addresses.isEmpty()) continue
                    // Plus récent que le dernier SMS : c'est un MMS.
                    val isMms = sms == null || c.getLong(1) > sms.date + 60_000
                    listed += thread
                    add(
                        thread, addresses, maxOf(c.getLong(1), sms?.date ?: 0L), if (isMms) "Photo ou MMS" else sms!!.body,
                        !isMms && sms!!.mine, c.getInt(3) == 0 || thread in unread,
                    )
                }
            }
        }.onFailure { Log.w(TAG, "Liste des conversations illisible, on se sert des SMS", it) }
        lasts.forEach { (thread, sms) ->
            if (thread !in listed && sms.address != null) add(thread, listOf(sms.address), sms.date, sms.body, sms.mine, thread in unread)
        }
        return out.sortedWith(compareByDescending<Conversation> { it.pinned }.thenByDescending { it.date })
    }

    /** Les derniers messages, du plus récent au plus ancien, SMS et MMS mélangés. */
    fun messages(ctx: Context, thread: Long, address: String? = null): List<Sms> {
        val out = ArrayList<Sms>()
        if (canRead(ctx) && thread > 0) runCatching {
            ctx.contentResolver.query(
                Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                "${Telephony.Sms.THREAD_ID} = ?", arrayOf(thread.toString()), "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 400) {
                    val type = c.getInt(3)
                    if (type == Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                    out += Sms(
                        c.getLong(0), false, c.getString(1).orEmpty(), c.getLong(2), type != Telephony.Sms.MESSAGE_TYPE_INBOX,
                        when (type) {
                            Telephony.Sms.MESSAGE_TYPE_FAILED -> Status.Failed
                            Telephony.Sms.MESSAGE_TYPE_OUTBOX, Telephony.Sms.MESSAGE_TYPE_QUEUED -> Status.Sending
                            else -> Status.Done
                        },
                    )
                }
            }
        }
        if (canRead(ctx) && thread > 0) runCatching { out += Mms.messages(ctx, thread) }
        out += Outbox.missing(ctx, thread, address, out)
        return out.sortedByDescending { it.date }
    }

    fun search(ctx: Context, text: String): List<Found> {
        if (!canRead(ctx) || text.trim().length < 2) return emptyList()
        val like = "%" + text.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val out = ArrayList<Found>()
        runCatching {
            ctx.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.BODY} LIKE ? ESCAPE '\\'", arrayOf(like), "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 60) {
                    val a = c.getString(1) ?: continue
                    out += Found(c.getLong(0), a, nameOf(ctx, listOf(a)), c.getString(2).orEmpty().replace('\n', ' '), c.getLong(3))
                }
            }
        }
        return out
    }

    fun threadFor(ctx: Context, addresses: List<String>): Long =
        runCatching { Telephony.Threads.getOrCreateThreadId(ctx, addresses.toSet()) }.getOrDefault(0L)

    // ------------------------------------------------------------ Écriture

    fun markSeen(ctx: Context, thread: Long) {
        if (thread <= 0) return
        seen(ctx).edit().putLong(thread.toString(), System.currentTimeMillis()).apply()
        SmsNotifs.cancel(ctx, thread)
        if (!isDefault(ctx)) return
        val v = ContentValues().apply {
            put("read", 1)
            put("seen", 1)
        }
        for (uri in listOf(Telephony.Sms.CONTENT_URI, Telephony.Mms.CONTENT_URI)) {
            runCatching { ctx.contentResolver.update(uri, v, "thread_id = ? AND read = 0", arrayOf(thread.toString())) }
        }
    }

    fun markAllSeen(ctx: Context) {
        val now = System.currentTimeMillis()
        val e = seen(ctx).edit()
        conversations(ctx).filter { it.unread }.forEach {
            e.putLong(it.thread.toString(), now)
            SmsNotifs.cancel(ctx, it.thread)
        }
        e.apply()
        if (isDefault(ctx)) {
            val v = ContentValues().apply {
                put("read", 1)
                put("seen", 1)
            }
            for (uri in listOf(Telephony.Sms.CONTENT_URI, Telephony.Mms.CONTENT_URI)) {
                runCatching { ctx.contentResolver.update(uri, v, "read = 0", null) }
            }
        }
        changed()
    }

    fun delete(ctx: Context, m: Sms): Boolean {
        if (m.id < 0) {
            Outbox.remove(ctx, setOf(-m.id))
            changed()
            return true
        }
        return deleteRow(ctx, m)
    }

    private fun deleteRow(ctx: Context, m: Sms): Boolean =
        isDefault(ctx) && runCatching { ctx.contentResolver.delete(m.uri, null, null) > 0 }.getOrDefault(false).also { changed() }

    fun deleteThread(ctx: Context, thread: Long): Boolean {
        if (!isDefault(ctx) || thread <= 0) return false
        return runCatching {
            ctx.contentResolver.delete(ContentUris.withAppendedId(Uri.parse("content://mms-sms/conversations"), thread), null, null)
            SmsPrefs.forget(ctx, thread)
            Outbox.forgetThread(ctx, thread)
            SmsNotifs.cancel(ctx, thread)
        }.isSuccess.also { changed() }
    }

    fun block(ctx: Context, address: String): Boolean = isDefault(ctx) && runCatching {
        val v = ContentValues().apply { put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, address) }
        ctx.contentResolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, v) != null
    }.getOrDefault(false)

    /** Range un SMS reçu. Renvoie son adresse, ou null si Android a refusé. */
    fun insertIncoming(ctx: Context, address: String, body: String, sentAt: Long, sub: Int): Uri? = runCatching {
        val v = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.DATE_SENT, sentAt)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(ctx, address))
            if (sub >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, sub)
        }
        ctx.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, v)
    }.onFailure { Log.e(TAG, "SMS reçu mais non enregistré", it) }.getOrNull()

    fun manager(ctx: Context, sub: Int = -1): SmsManager {
        @Suppress("DEPRECATION")
        val base = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        if (sub < 0) return base
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 31) base.createForSubscriptionId(sub) else SmsManager.getSmsManagerForSubscriptionId(sub)
    }

    /** Envoie un SMS avec la carte SIM par défaut. Renvoie false si l'envoi n'a pas pu partir. */
    fun send(context: Context, address: String, text: String, outbox: Long = 0L): Boolean {
        val ctx = context.applicationContext
        if (!has(ctx, Manifest.permission.SEND_SMS)) return false
        // L'appli SMS par défaut range elle-même ses messages envoyés ; sinon Android s'en charge.
        val row = if (!isDefault(ctx)) null else runCatching {
            ctx.contentResolver.insert(
                Telephony.Sms.Outbox.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, address)
                    put(Telephony.Sms.BODY, text)
                    put(Telephony.Sms.DATE, System.currentTimeMillis())
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
                    put(Telephony.Sms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(ctx, address))
                },
            )
        }.onFailure { Log.e(TAG, "Envoi non rangé dans le téléphone", it) }.getOrNull()
        val ok = runCatching {
            val manager = manager(ctx)
            val parts = manager.divideMessage(text)
            val base = (System.nanoTime() and 0xFFFFFFF).toInt()
            val sent = ArrayList<PendingIntent>()
            for (i in parts.indices) {
                val intent = Intent(ctx, SmsSent::class.java).setAction("envoi_${base}_$i")
                    .putExtra("ligne", row?.toString()).putExtra("fin", i == parts.size - 1).putExtra("envoi", outbox)
                sent += PendingIntent.getBroadcast(ctx, base + i, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            }
            manager.sendMultipartTextMessage(address, null, parts, sent, null)
        }.onFailure { Log.e(TAG, "SMS non envoyé", it) }.isSuccess
        if (!ok && row != null) setType(ctx, row, Telephony.Sms.MESSAGE_TYPE_FAILED)
        changed()
        return ok
    }

    fun setType(ctx: Context, row: Uri, type: Int) {
        runCatching { ctx.contentResolver.update(row, ContentValues().apply { put(Telephony.Sms.TYPE, type) }, null, null) }
        changed()
    }

    fun copy(ctx: Context, text: String, secret: Boolean = false) {
        val clip = ClipData.newPlainText("SMS", text)
        if (secret && Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }
}
