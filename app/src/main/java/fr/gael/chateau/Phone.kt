package fr.gael.chateau

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

enum class CallKind { In, Out, Missed }

class Call(val id: Long, val number: String, val name: String, val kind: CallKind, val date: Long, val seconds: Long, val fresh: Boolean)

/** Appels qui se suivent avec la même personne, regroupés sur une ligne. */
class CallGroup(val calls: List<Call>) {
    val first: Call get() = calls.first()
}

class Friend(val name: String, val number: String, val starred: Boolean)

/** Journal d'appels, contacts et lancement des appels. L'appel lui-même reste géré par le téléphone. */
object PhoneStore {
    var version by mutableIntStateOf(0)
        private set

    private var observing = false

    fun canRead(ctx: Context) = SmsStore.has(ctx, Manifest.permission.READ_CALL_LOG)

    fun changed() {
        Handler(Looper.getMainLooper()).post { version++ }
    }

    fun observe(ctx: Context) {
        if (observing || !canRead(ctx)) return
        observing = true
        runCatching {
            ctx.applicationContext.contentResolver.registerContentObserver(
                CallLog.Calls.CONTENT_URI, true,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        version++
                    }
                },
            )
        }
    }

    fun calls(ctx: Context): List<Call> {
        if (!canRead(ctx)) return emptyList()
        val out = ArrayList<Call>()
        runCatching {
            val cols = arrayOf(
                CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE,
                CallLog.Calls.DURATION, CallLog.Calls.NEW, CallLog.Calls.NUMBER_PRESENTATION,
            )
            ctx.contentResolver.query(CallLog.Calls.CONTENT_URI, cols, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
                while (c.moveToNext() && out.size < 600) {
                    val shown = c.getInt(7) == CallLog.Calls.PRESENTATION_ALLOWED
                    val number = if (shown) c.getString(1).orEmpty() else ""
                    val type = c.getInt(3)
                    val kind = when (type) {
                        CallLog.Calls.OUTGOING_TYPE -> CallKind.Out
                        CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> CallKind.In
                        CallLog.Calls.VOICEMAIL_TYPE -> continue
                        else -> CallKind.Missed
                    }
                    val name = when {
                        number.isEmpty() -> "Numéro masqué"
                        else -> SmsStore.contact(ctx, number).name.takeIf { it != number }
                            ?: c.getString(2)?.takeIf { it.isNotBlank() } ?: pretty(ctx, number)
                    }
                    out += Call(
                        c.getLong(0), number, name, kind, c.getLong(4), c.getLong(5),
                        type == CallLog.Calls.MISSED_TYPE && c.getInt(6) == 1,
                    )
                }
            }
        }
        return out
    }

    fun group(calls: List<Call>): List<CallGroup> {
        val out = ArrayList<MutableList<Call>>()
        calls.forEach { c ->
            val last = out.lastOrNull()
            val same = last != null && c.number.isNotEmpty() && last[0].number == c.number &&
                (last[0].kind == CallKind.Missed) == (c.kind == CallKind.Missed)
            if (same) last!!.add(c) else out.add(mutableListOf(c))
        }
        return out.map { CallGroup(it) }
    }

    fun missed(ctx: Context): Int {
        if (!canRead(ctx)) return 0
        return runCatching {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID),
                "${CallLog.Calls.TYPE} = ${CallLog.Calls.MISSED_TYPE} AND ${CallLog.Calls.NEW} = 1", null, null,
            )?.use { it.count }
        }.getOrNull() ?: 0
    }

    /** Les appels manqués ont été vus. */
    fun markSeen(ctx: Context) {
        if (!SmsStore.has(ctx, Manifest.permission.WRITE_CALL_LOG)) return
        val v = ContentValues().apply {
            put(CallLog.Calls.NEW, 0)
            put(CallLog.Calls.IS_READ, 1)
        }
        runCatching { ctx.contentResolver.update(CallLog.Calls.CONTENT_URI, v, "${CallLog.Calls.NEW} = 1", null) }
    }

    fun delete(ctx: Context, calls: List<Call>): Boolean {
        if (!SmsStore.has(ctx, Manifest.permission.WRITE_CALL_LOG)) return false
        return runCatching {
            ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls._ID} IN (${calls.joinToString(",") { it.id.toString() }})", null)
        }.isSuccess.also { changed() }
    }

    fun friends(ctx: Context): List<Friend> {
        if (!SmsStore.has(ctx, Manifest.permission.READ_CONTACTS)) return emptyList()
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val out = LinkedHashMap<String, Friend>()
        runCatching {
            ctx.contentResolver.query(
                phone,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED,
                ),
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 3000) {
                    val number = c.getString(1) ?: continue
                    val name = c.getString(0) ?: number
                    out.putIfAbsent(name + number.filter { it.isDigit() }.takeLast(9), Friend(name, number, c.getInt(2) == 1))
                }
            }
        }
        return out.values.toList()
    }

    private const val T9 = "22233344455566677778889999"

    /** « 536 » trouve « Léo » : chaque chiffre vaut les lettres de sa touche. */
    fun matches(f: Friend, digits: String): Boolean {
        if (digits.isEmpty()) return true
        if (f.number.filter { it.isDigit() }.contains(digits)) return true
        return flat(f.name).split(' ', '-').any { word ->
            word.map { c -> if (c in 'a'..'z') T9[c - 'a'] else c }.joinToString("").startsWith(digits)
        }
    }

    fun pretty(ctx: Context, number: String): String {
        if (number.any { it.isLetter() } || number.length < 6) return number
        val country = ctx.getSystemService(TelephonyManager::class.java)?.simCountryIso?.takeIf { it.isNotEmpty() } ?: Locale.getDefault().country
        return runCatching { PhoneNumberUtils.formatNumber(number, country.uppercase(Locale.US)) }.getOrNull() ?: number
    }

    fun duration(seconds: Long): String = when {
        seconds <= 0 -> ""
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min" + if (seconds % 60 > 0) " ${seconds % 60} s" else ""
        else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
    }

    private fun isEmergency(ctx: Context, number: String): Boolean {
        val digits = number.filter { it.isDigit() }
        if (digits in setOf("15", "17", "18", "112", "114", "115", "116117", "119", "191", "196", "911")) return true
        return Build.VERSION.SDK_INT >= 29 &&
            runCatching { ctx.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true }.getOrDefault(false)
    }

    /**
     * Lance l'appel. Android interdit aux applis d'appeler directement les urgences : dans ce cas, ou sans
     * autorisation, le numéro s'ouvre dans l'appli Téléphone d'origine, prêt à être appelé.
     */
    fun place(ctx: Context, number: String) {
        if (number.isBlank()) return
        val direct = SmsStore.has(ctx, Manifest.permission.CALL_PHONE) && !isEmergency(ctx, number)
        startSafely(ctx, Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    }

    fun voicemail(ctx: Context) {
        if (SmsStore.has(ctx, Manifest.permission.CALL_PHONE)) startSafely(ctx, Intent(Intent.ACTION_CALL, Uri.fromParts("voicemail", "", null)))
    }
}
