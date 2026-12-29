package fr.gael.chateau

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class Notif(
    val key: String,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val time: Long,
    val isMessage: Boolean,
    val clearable: Boolean,
    val open: PendingIntent?,
    val reply: Notification.Action?,
)

/** Les notifications en cours, lues par l'interface. */
object Notifs {
    var items by mutableStateOf<List<Notif>>(emptyList())
    internal var service: NotifService? = null

    fun allowed(ctx: Context): Boolean {
        val me = ComponentName(ctx, NotifService::class.java)
        val list = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return list.split(":").any { ComponentName.unflattenFromString(it) == me }
    }

    fun dismiss(n: Notif) {
        runCatching { service?.cancelNotification(n.key) }
    }

    fun dismissAll() {
        items.filter { it.clearable }.forEach { dismiss(it) }
    }

    fun open(ctx: Context, n: Notif) {
        val sent = n.open?.let { sendPending(ctx, it) } ?: false
        if (!sent) {
            ctx.packageManager.getLaunchIntentForPackage(n.pkg)?.let { startSafely(ctx, it) }
        }
        if (n.clearable) dismiss(n)
    }

    /** Répond directement depuis la notification. Renvoie false si l'appli a refusé. */
    fun reply(ctx: Context, n: Notif, text: String): Boolean {
        val action = n.reply ?: return false
        val inputs = action.remoteInputs ?: return false
        val results = Bundle()
        inputs.forEach { results.putCharSequence(it.resultKey, text) }
        val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, intent, results)
        return runCatching { action.actionIntent.send(ctx, 0, intent) }.isSuccess
    }

    private fun sendPending(ctx: Context, pi: PendingIntent): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 34) {
            val options = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
            Portal.open(ctx)?.let { options.putAll(it) }
            pi.send(ctx, 0, null, null, null, null, options)
        } else {
            Portal.open(ctx)
            pi.send()
        }
    }.isSuccess
}

class NotifService : NotificationListenerService() {

    override fun onListenerConnected() {
        Notifs.service = this
        LockSound.watch(this)
        refresh()
    }

    override fun onListenerDisconnected() {
        Notifs.service = null
        Notifs.items = emptyList()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val before = Notifs.items.firstOrNull { it.key == sbn?.key }
        refresh()
        if (sbn != null) banner(sbn, before)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refresh()
        sbn?.let { Banner.gone(it.key) }
    }

    /** Affiche la bannière du château pour les SMS et les applis choisies, si la notification a vraiment du nouveau. */
    private fun banner(sbn: StatusBarNotification, before: Notif?) {
        val mine = sbn.packageName == packageName
        if (mine && sbn.notification.channelId == SmsNotifs.QUIET) return
        if (!mine && sbn.packageName !in Banner.apps(this)) return
        val n = Notifs.items.firstOrNull { it.key == sbn.key } ?: return
        if (before != null && before.title == n.title && before.text == n.text) return
        if (before != null && sbn.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) return
        if (sbn.notification.category in setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_TRANSPORT)) return
        // « Ne pas déranger » et les notifications silencieuses restent silencieux.
        val rank = Ranking()
        if (currentRanking?.getRanking(sbn.key, rank) == true &&
            (!rank.matchesInterruptionFilter() || rank.importance < NotificationManager.IMPORTANCE_DEFAULT)
        ) return
        Banner.show(this, n)
    }

    private fun refresh() {
        val active = try {
            activeNotifications ?: return
        } catch (e: RuntimeException) {
            Log.w("Chateau", "Notifications illisibles", e)
            return
        }
        Notifs.items = active.mapNotNull { convert(it) }.sortedByDescending { it.time }
    }

    private fun convert(sbn: StatusBarNotification): Notif? {
        val n = sbn.notification ?: return null
        // Nos propres notifications : seulement les SMS.
        if (sbn.packageName == packageName && sbn.tag != SmsNotifs.TAG) return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return null
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return null
        val app = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        return Notif(
            key = sbn.key,
            pkg = sbn.packageName,
            app = app,
            title = title.ifEmpty { app },
            text = text,
            time = sbn.postTime,
            isMessage = n.category == Notification.CATEGORY_MESSAGE || reply != null,
            clearable = sbn.isClearable,
            open = n.contentIntent,
            reply = reply,
        )
    }
}
