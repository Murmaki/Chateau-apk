package fr.gael.chateau

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

class Conversation(
    val thread: Long,
    val address: String,
    val name: String,
    val last: String,
    val date: Long,
    val mine: Boolean,
    val unread: Boolean,
)

class Sms(val id: Long, val body: String, val date: Long, val mine: Boolean, val failed: Boolean)

object SmsStore {
    /** Change à chaque nouveau SMS : l'interface relit alors la liste. */
    var version by mutableIntStateOf(0)
        private set

    private val names = ConcurrentHashMap<String, String>()
    private var observing = false

    fun has(ctx: Context, permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    fun canRead(ctx: Context) = has(ctx, Manifest.permission.READ_SMS)

    fun permissionsChanged() {
        names.clear()
        version++
    }

    fun observe(ctx: Context) {
        if (observing || !canRead(ctx)) return
        observing = true
        ctx.applicationContext.contentResolver.registerContentObserver(
            Uri.parse("content://sms"), true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    version++
                }
            },
        )
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("sms_lus", Context.MODE_PRIVATE)

    /** Seule l'appli SMS par défaut peut marquer un SMS lu : on le note donc de notre côté. */
    fun markSeen(ctx: Context, thread: Long) {
        prefs(ctx).edit().putLong(thread.toString(), System.currentTimeMillis()).apply()
    }

    fun conversations(ctx: Context): List<Conversation> {
        if (!canRead(ctx)) return emptyList()
        val seen = prefs(ctx)
        val out = LinkedHashMap<Long, Conversation>()
        val cols = arrayOf(
            Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
            Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ,
        )
        runCatching {
            ctx.contentResolver.query(
                Telephony.Sms.CONTENT_URI, cols, null, null, "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                var rows = 0
                while (c.moveToNext() && out.size < 100 && rows++ < 5000) {
                    val thread = c.getLong(0)
                    if (thread in out) continue
                    val address = c.getString(1) ?: continue
                    val date = c.getLong(3)
                    val mine = c.getInt(4) != Telephony.Sms.MESSAGE_TYPE_INBOX
                    out[thread] = Conversation(
                        thread = thread,
                        address = address,
                        name = nameOf(ctx, address),
                        last = c.getString(2).orEmpty().replace('\n', ' '),
                        date = date,
                        mine = mine,
                        unread = !mine && c.getInt(5) == 0 && date > seen.getLong(thread.toString(), 0L),
                    )
                }
            }
        }
        return out.values.toList()
    }

    /** Les 200 derniers SMS, du plus récent au plus ancien. */
    fun messages(ctx: Context, thread: Long): List<Sms> {
        if (!canRead(ctx)) return emptyList()
        val out = ArrayList<Sms>()
        val cols = arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE)
        runCatching {
            ctx.contentResolver.query(
                Telephony.Sms.CONTENT_URI, cols, "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(thread.toString()), "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 200) {
                    val type = c.getInt(3)
                    if (type == Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                    out += Sms(
                        id = c.getLong(0),
                        body = c.getString(1).orEmpty(),
                        date = c.getLong(2),
                        mine = type != Telephony.Sms.MESSAGE_TYPE_INBOX,
                        failed = type == Telephony.Sms.MESSAGE_TYPE_FAILED,
                    )
                }
            }
        }
        return out
    }

    private fun nameOf(ctx: Context, address: String): String {
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return address
        return names.getOrPut(address) {
            runCatching {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
                ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: address
        }
    }

    /** Envoie un SMS avec la carte SIM par défaut. Renvoie false si l'envoi n'a pas pu partir. */
    fun send(ctx: Context, address: String, text: String): Boolean {
        val app = ctx.applicationContext
        if (!has(app, Manifest.permission.SEND_SMS)) return false
        return runCatching {
            @Suppress("DEPRECATION")
            val manager: SmsManager =
                if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java)
                else SmsManager.getDefault()
            val parts = manager.divideMessage(text)
            val action = "fr.gael.chateau.SMS_ENVOYE.${System.nanoTime()}"
            var left = parts.size
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    left--
                    if (resultCode != Activity.RESULT_OK) {
                        left = 0
                        Toast.makeText(app, "SMS non envoyé", Toast.LENGTH_LONG).show()
                    }
                    if (left <= 0) {
                        runCatching { app.unregisterReceiver(this) }
                        version++
                    }
                }
            }
            ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            val sent = ArrayList<PendingIntent>()
            for (i in parts.indices) {
                sent += PendingIntent.getBroadcast(
                    app, i, Intent(action).setPackage(app.packageName), PendingIntent.FLAG_IMMUTABLE,
                )
            }
            manager.sendMultipartTextMessage(address, null, parts, sent, null)
        }.isSuccess
    }
}
