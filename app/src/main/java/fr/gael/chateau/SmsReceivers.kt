package fr.gael.chateau

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput as CompatInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import java.io.File
import kotlin.concurrent.thread

private fun BroadcastReceiver.work(block: () -> Unit) {
    val pending = goAsync()
    thread {
        try {
            block()
        } catch (e: Exception) {
            android.util.Log.e("ChateauSms", "Erreur en arrière-plan", e)
        } finally {
            pending.finish()
        }
    }
}

private fun subOf(i: Intent) = i.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", i.getIntExtra("subscription", -1))

/** Un SMS arrive. Android ne l'envoie ici que si Château est l'appli SMS par défaut. */
class SmsDeliver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val ctx = context.applicationContext
        work {
            val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
            val first = parts.firstOrNull() ?: return@work
            val from = first.displayOriginatingAddress ?: first.originatingAddress ?: "Inconnu"
            val body = parts.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
            SmsStore.insertIncoming(ctx, from, body, first.timestampMillis, subOf(intent))
            SmsStore.changed()
            // On prévient dans tous les cas, même si le message n'a pas pu être rangé.
            SmsNotifs.show(ctx, SmsStore.threadFor(ctx, listOf(from)), listOf(from), from, body)
        }
    }
}

class MmsDeliver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val data = intent.getByteArrayExtra("data") ?: return
        val ctx = context.applicationContext
        work {
            Mms.announced(ctx, data, subOf(intent))
            SmsStore.changed()
        }
    }
}

class MmsDownloaded : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val name = intent.getStringExtra("fichier") ?: return
        val announce = Uri.parse(intent.getStringExtra("annonce") ?: return)
        val ok = resultCode == Activity.RESULT_OK
        work {
            val row = Mms.downloaded(ctx, name, announce, intent.getIntExtra("sub", -1), ok)
            SmsStore.changed()
            val thread = Mms.threadOf(ctx, row ?: announce)
            val talk = SmsStore.conversations(ctx).firstOrNull { it.thread == thread } ?: return@work
            val last = if (row == null) null else SmsStore.messages(ctx, thread).firstOrNull { it.mms && it.uri == row }
            val text = when {
                row == null -> "Photo à télécharger"
                last?.body.isNullOrBlank() -> "Photo"
                else -> last!!.body
            }
            SmsNotifs.show(ctx, thread, talk.addresses, last?.from ?: talk.addresses.first(), text, last?.photos?.firstOrNull())
        }
    }
}

class SmsSent : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val row = intent.getStringExtra("ligne")?.let { Uri.parse(it) }
        val last = intent.getBooleanExtra("fin", true)
        if (resultCode != Activity.RESULT_OK || last) Outbox.settle(ctx, intent.getLongExtra("envoi", 0L), resultCode == Activity.RESULT_OK)
        if (resultCode != Activity.RESULT_OK) {
            row?.let { SmsStore.setType(ctx, it, Telephony.Sms.MESSAGE_TYPE_FAILED) }
            Toast.makeText(ctx, "SMS non envoyé", Toast.LENGTH_LONG).show()
        } else if (row != null && last) {
            work {
                // Si un morceau a échoué, le message reste marqué comme raté.
                val type = ctx.contentResolver.query(row, arrayOf(Telephony.Sms.TYPE), null, null, null)?.use { if (it.moveToFirst()) it.getInt(0) else -1 }
                if (type == Telephony.Sms.MESSAGE_TYPE_OUTBOX) SmsStore.setType(ctx, row, Telephony.Sms.MESSAGE_TYPE_SENT)
            }
        }
        SmsStore.changed()
    }
}

class MmsSent : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        intent.getStringExtra("fichier")?.let { File(ctx.cacheDir, File(it).name).delete() }
        val row = Uri.parse(intent.getStringExtra("ligne") ?: return)
        val ok = resultCode == Activity.RESULT_OK
        val offline = resultCode == SmsManager.MMS_ERROR_NO_DATA_NETWORK
        if (!ok) Toast.makeText(ctx, if (offline) "Photo non envoyée : active les données mobiles" else "Photo non envoyée", Toast.LENGTH_LONG).show()
        work { Mms.box(ctx, row, if (ok) Telephony.Mms.MESSAGE_BOX_SENT else Telephony.Mms.MESSAGE_BOX_FAILED) }
    }
}

/** Boutons de la notification : répondre, marquer lu, copier le code. */
class SmsAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val thread = intent.getLongExtra("fil", 0L)
        val to = intent.getStringArrayListExtra("a").orEmpty()
        when (intent.getStringExtra("quoi")) {
            "lu" -> work { SmsStore.markSeen(ctx, thread) }
            "code" -> {
                SmsStore.copy(ctx, intent.getStringExtra("code").orEmpty(), secret = true)
                Toast.makeText(ctx, "Code copié", Toast.LENGTH_SHORT).show()
                work { SmsStore.markSeen(ctx, thread) }
            }
            "repondre" -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("texte")?.toString()?.trim().orEmpty()
                if (text.isEmpty() || to.isEmpty()) return
                work {
                    val ok = if (to.size > 1) Mms.send(ctx, to, text, null) == null else SmsStore.send(ctx, to[0], text)
                    SmsStore.markSeen(ctx, thread)
                    if (!ok) Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, "Réponse non envoyée", Toast.LENGTH_LONG).show() }
                }
            }
        }
    }
}

/** « Répondre par SMS » quand on refuse un appel. */
class RespondService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val to = intent?.data?.schemeSpecificPart?.substringBefore('?')
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (!to.isNullOrBlank() && !text.isNullOrBlank()) SmsStore.send(this, to, text)
        stopSelf(startId)
        return START_NOT_STICKY
    }
}

/** Liens « envoyer un SMS » venus des autres applis. */
class SmsLinkActivity : Activity() {
    override fun onCreate(state: android.os.Bundle?) {
        super.onCreate(state)
        val raw = intent.data?.schemeSpecificPart.orEmpty()
        val query = raw.substringAfter('?', "").split('&').firstOrNull { it.startsWith("body=") }?.removePrefix("body=")
        val body = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: query?.let { Uri.decode(it) }
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("sms_a", Uri.decode(raw.substringBefore('?'))).putExtra("sms_texte", body.orEmpty()),
        )
        finish()
    }
}

object SmsNotifs {
    private const val LOUD = "sms_chateau"
    const val QUIET = "sms_muet"

    /** Avec le son, mais sans la bannière d'Android : celle du château la remplace. */
    private const val CASTLE = "sms_banniere"
    const val TAG = "sms"

    fun prepare(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CASTLE) == null) {
            val sound = Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${ctx.packageName}/raw/chateau_message")
            nm.createNotificationChannel(
                NotificationChannel(LOUD, "SMS", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
                    enableVibration(true)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
            nm.createNotificationChannel(
                NotificationChannel(CASTLE, "SMS avec la bannière du château", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
                    enableVibration(true)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
            nm.createNotificationChannel(NotificationChannel(QUIET, "Conversations muettes", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun face(ctx: Context, name: String, sender: Sender): Bitmap {
        val id = when (sender) {
            Sender.Code -> R.drawable.ic_cle
            Sender.Shop -> R.drawable.ic_boutique
            Sender.Person -> SmsPrefs.face(ctx, name).let { if (it >= 0) FACES[it] else faceOf(name) }
        }
        val small = BitmapFactory.decodeResource(ctx.resources, id, BitmapFactory.Options().apply { inScaled = false })
        return Bitmap.createScaledBitmap(small, 144, 144, false)
    }

    fun show(ctx: Context, thread: Long, addresses: List<String>, from: String, text: String, photo: Uri? = null) {
        if (SmsStore.openThread == thread && thread > 0) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, "android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        prepare(ctx)
        val sender = SmsStore.senderOf(addresses, text)
        val name = SmsStore.nameOf(ctx, listOf(from))
        val who = Person.Builder().setName(name).setIcon(IconCompat.createWithBitmap(face(ctx, name, sender))).build()
        val id = id(thread)

        val nm = NotificationManagerCompat.from(ctx)
        // Les messages non lus de la même conversation s'empilent dans une seule notification.
        val old = ctx.getSystemService(NotificationManager::class.java)?.activeNotifications?.firstOrNull { it.tag == TAG && it.id == id }?.notification
        val style = old?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            ?: NotificationCompat.MessagingStyle(Person.Builder().setName("Moi").build())
        if (addresses.size > 1) {
            style.isGroupConversation = true
            style.conversationTitle = SmsStore.nameOf(ctx, addresses)
        }
        style.addMessage(text, System.currentTimeMillis(), who)

        fun intent(what: String) = Intent(ctx, SmsAction::class.java).setAction("$what$thread").putExtra("quoi", what)
            .putExtra("fil", thread).putStringArrayListExtra("a", ArrayList(addresses))

        val open = PendingIntent.getActivity(
            ctx, id,
            Intent(ctx, MainActivity::class.java).setAction("fil$thread").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("fil", thread).putExtra("fil_a", addresses.joinToString(";")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(ctx, if (thread.toString() in SmsPrefs.muted(ctx)) QUIET else if (Banner.ready(ctx)) CASTLE else LOUD)
            .setSmallIcon(R.drawable.ic_stat_sms).setStyle(style).setContentIntent(open).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setColor(0xFFFFAE52.toInt())
        photo?.let { Mms.thumbnail(ctx, it, 256) }?.let { b.setLargeIcon(it) }

        val code = SmsStore.codeIn(text)
        if (code != null) {
            val copy = PendingIntent.getBroadcast(
                ctx, id, intent("code").putExtra("code", code), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "Copier $code", copy)
        } else if (SmsStore.canReply(addresses)) {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            b.addAction(
                NotificationCompat.Action.Builder(0, "Répondre", PendingIntent.getBroadcast(ctx, id, intent("repondre"), flags))
                    .addRemoteInput(CompatInput.Builder("texte").setLabel("Ta réponse").build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).build(),
            )
        }
        b.addAction(0, "Lu", PendingIntent.getBroadcast(ctx, id, intent("lu"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        try {
            nm.notify(TAG, id, b.build())
        } catch (e: SecurityException) {
            android.util.Log.w("ChateauSms", "Notification refusée", e)
        }
    }

    private fun id(thread: Long) = (thread % 1_000_000).toInt()

    fun cancel(ctx: Context, thread: Long) = NotificationManagerCompat.from(ctx).cancel(TAG, id(thread))
}
