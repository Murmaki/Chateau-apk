package fr.gael.chateau

import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import com.google.android.mms.pdu_alt.CharacterSets
import com.google.android.mms.pdu_alt.EncodedStringValue
import com.google.android.mms.pdu_alt.GenericPdu
import com.google.android.mms.pdu_alt.NotificationInd
import com.google.android.mms.pdu_alt.PduBody
import com.google.android.mms.pdu_alt.PduComposer
import com.google.android.mms.pdu_alt.PduHeaders
import com.google.android.mms.pdu_alt.PduParser
import com.google.android.mms.pdu_alt.PduPart
import com.google.android.mms.pdu_alt.PduPersister
import com.google.android.mms.pdu_alt.RetrieveConf
import com.google.android.mms.pdu_alt.SendReq
import com.klinker.android.send_message.Settings as MmsSettings
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Photos et messages de groupe. La lecture des MMS vient d'Android (AOSP), le transport est celui du système. */
object Mms {
    private const val TAG = "ChateauMms"
    private val INBOX: Uri get() = Telephony.Mms.Inbox.CONTENT_URI

    private fun fileUri(ctx: Context, file: File): Uri =
        Uri.Builder().scheme("content").authority(ctx.packageName + ".MmsFileProvider").path(file.name).build()

    /** Le lien direct d'un message (content://mms/12), quelle que soit sa boîte. */
    private fun direct(row: Uri): Uri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, ContentUris.parseId(row))

    private fun newFile(ctx: Context) = File(ctx.cacheDir, "mms_${System.nanoTime()}.dat")

    // ------------------------------------------------------------ Lecture

    fun messages(ctx: Context, thread: Long): List<Sms> {
        val out = ArrayList<Sms>()
        ctx.contentResolver.query(
            Telephony.Mms.CONTENT_URI, arrayOf("_id", "date", "msg_box", "m_type"), "thread_id = ?", arrayOf(thread.toString()), "date DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < 80) {
                val id = c.getLong(0)
                val box = c.getInt(2)
                val type = c.getInt(3)
                if (box == Telephony.Mms.MESSAGE_BOX_DRAFTS) continue
                val waiting = type == PduHeaders.MESSAGE_TYPE_NOTIFICATION_IND
                if (!waiting && type != PduHeaders.MESSAGE_TYPE_RETRIEVE_CONF && type != PduHeaders.MESSAGE_TYPE_SEND_REQ) continue
                val text = StringBuilder()
                val photos = ArrayList<Uri>()
                var other: String? = null
                if (!waiting) parts(ctx, id) { part, mime, value ->
                    when {
                        mime == "text/plain" -> text.append(if (text.isEmpty()) "" else "\n").append(value.orEmpty())
                        mime.startsWith("image/") -> photos += ContentUris.withAppendedId(Uri.parse("content://mms/part"), part)
                        mime == "application/smil" -> Unit
                        mime.startsWith("video/") -> other = "Vidéo jointe"
                        mime.startsWith("audio/") -> other = "Son joint"
                        else -> other = "Pièce jointe"
                    }
                }
                val mine = box != Telephony.Mms.MESSAGE_BOX_INBOX
                out += Sms(
                    id, true, text.toString(), c.getLong(1) * 1000, mine,
                    when {
                        waiting -> Status.ToDownload
                        box == Telephony.Mms.MESSAGE_BOX_OUTBOX -> Status.Sending
                        box == Telephony.Mms.MESSAGE_BOX_FAILED -> Status.Failed
                        else -> Status.Done
                    },
                    photos, other, if (mine) null else sender(ctx, id),
                )
            }
        }
        return out
    }

    private inline fun parts(ctx: Context, id: Long, each: (Long, String, String?) -> Unit) {
        ctx.contentResolver.query(Uri.parse("content://mms/part"), arrayOf("_id", "ct", "text"), "mid = ?", arrayOf(id.toString()), "seq")?.use { p ->
            while (p.moveToNext()) each(p.getLong(0), p.getString(1).orEmpty(), p.getString(2))
        }
    }

    fun sender(ctx: Context, id: Long): String? = runCatching {
        ctx.contentResolver.query(
            Uri.parse("content://mms/$id/addr"), arrayOf("address"), "type = ${PduHeaders.FROM}", null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    fun thumbnail(ctx: Context, uri: Uri, side: Int): Bitmap? = runCatching {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, size) }
        var sample = 1
        while (max(size.outWidth, size.outHeight) / (sample * 2) >= side) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }.getOrNull()

    /** Copie une photo reçue dans la galerie. */
    fun save(ctx: Context, uri: Uri): Boolean = runCatching {
        val mime = ctx.contentResolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Chateau_${System.currentTimeMillis()}")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Chateau")
        }
        val target = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: error("refusé")
        ctx.contentResolver.openOutputStream(target)!!.use { o -> ctx.contentResolver.openInputStream(uri)!!.use { it.copyTo(o) } }
    }.isSuccess

    // ------------------------------------------------------------ Réception

    /** Android annonce un MMS : on range l'annonce, puis on demande le contenu à l'opérateur. */
    fun announced(ctx: Context, data: ByteArray, sub: Int) {
        val pdu = PduParser(data).parse() as? NotificationInd ?: return
        val location = pdu.contentLocation ?: return
        if (location.isNotEmpty() && location.last() == '='.code.toByte()) {
            val needsId = runCatching {
                SmsStore.manager(ctx, sub).carrierConfigValues?.getBoolean(SmsManager.MMS_CONFIG_APPEND_TRANSACTION_ID) == true
            }.getOrDefault(false)
            if (needsId) pdu.contentLocation = location + pdu.transactionId
        }
        val url = String(pdu.contentLocation)
        val already = ctx.contentResolver.query(
            Telephony.Mms.CONTENT_URI, arrayOf("_id"), "m_type = ${PduHeaders.MESSAGE_TYPE_NOTIFICATION_IND} AND ct_l = ?", arrayOf(url), null,
        )?.use { it.count > 0 } ?: false
        if (already) return
        val row = direct(PduPersister.getPduPersister(ctx).persist(pdu, INBOX, true, true, null, subOf(sub)))
        val now = ContentValues().apply {
            put("date", System.currentTimeMillis() / 1000)
            put("read", 0)
            put("seen", 0)
        }
        ctx.contentResolver.update(row, now, null, null)
        download(ctx, row, url, sub)
    }

    private fun subOf(sub: Int) = if (sub >= 0) sub else MmsSettings.DEFAULT_SUBSCRIPTION_ID

    private fun download(ctx: Context, row: Uri, url: String, sub: Int) {
        val file = newFile(ctx).apply { createNewFile() }
        val intent = Intent(ctx, MmsDownloaded::class.java).setAction("mms_${file.name}")
            .putExtra("fichier", file.name).putExtra("annonce", row.toString()).putExtra("sub", sub)
        SmsStore.manager(ctx, sub).downloadMultimediaMessage(ctx, url, fileUri(ctx, file), null, pending(ctx, intent))
    }

    // Android y ajoute le résultat : ce PendingIntent doit rester modifiable. Il vise une classe précise de l'appli.
    private fun pending(ctx: Context, intent: Intent) = PendingIntent.getBroadcast(
        ctx, 0, intent, PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
    )

    /** Relance le téléchargement d'un MMS resté en attente. */
    fun retryDownload(ctx: Context, m: Sms): Boolean = runCatching {
        val url = ctx.contentResolver.query(m.uri, arrayOf("ct_l"), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        download(ctx, m.uri, url ?: error("adresse perdue"), -1)
    }.isSuccess

    /** Le contenu est arrivé (ou pas). Renvoie l'adresse du message à annoncer. */
    fun downloaded(ctx: Context, name: String, announce: Uri, sub: Int, ok: Boolean): Uri? {
        val file = File(ctx.cacheDir, File(name).name)
        try {
            val conf = if (!ok) null else runCatching { PduParser(file.readBytes()).parse() as? RetrieveConf }.getOrNull()
            // En cas d'échec, l'annonce reste dans la conversation, avec un bouton pour réessayer.
            if (conf == null || conf.body == null) return null
            val row = direct(PduPersister.getPduPersister(ctx).persist(conf, INBOX, true, true, null, subOf(sub)))
            val v = ContentValues().apply {
                put("date", System.currentTimeMillis() / 1000)
                put("read", 0)
                put("seen", 0)
            }
            ctx.contentResolver.update(row, v, null, null)
            ctx.contentResolver.delete(announce, null, null)
            return row
        } catch (e: Exception) {
            Log.e(TAG, "MMS reçu mais non enregistré", e)
            return null
        } finally {
            file.delete()
        }
    }

    fun threadOf(ctx: Context, row: Uri): Long = runCatching {
        ctx.contentResolver.query(row, arrayOf("thread_id"), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L }
    }.getOrNull() ?: 0L

    // ------------------------------------------------------------ Envoi

    private fun jpeg(ctx: Context, uri: Uri, limit: Int): ByteArray? {
        var bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val k = min(1f, 1600f / max(info.size.width, info.size.height))
                d.setTargetSize(max(1, (info.size.width * k).toInt()), max(1, (info.size.height * k).toInt()))
            }
        } else thumbnail(ctx, uri, 1200) ?: return null
        // On réduit la qualité, puis la taille, jusqu'à passer chez l'opérateur.
        repeat(5) {
            for (quality in intArrayOf(88, 76, 64, 52)) {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= limit) return out.toByteArray()
            }
            bitmap = Bitmap.createScaledBitmap(bitmap, max(1, bitmap.width * 7 / 10), max(1, bitmap.height * 7 / 10), true)
        }
        return null
    }

    private fun part(name: String, mime: String, data: ByteArray) = PduPart().apply {
        setName(name.toByteArray())
        contentType = mime.toByteArray()
        if (mime.startsWith("text")) charset = CharacterSets.UTF_8
        contentLocation = name.toByteArray()
        contentId = name.substringBeforeLast('.').toByteArray()
        setData(data)
    }

    /** Envoie une photo, ou un message à un groupe. À appeler hors du fil principal. Renvoie un message d'erreur, ou null. */
    fun send(ctx: Context, addresses: List<String>, text: String, photo: Uri?): String? {
        if (!SmsStore.isDefault(ctx)) return "Pour envoyer une photo, Château doit être ton appli SMS"
        var row: Uri? = null
        try {
            val manager = SmsStore.manager(ctx)
            val max = runCatching { manager.carrierConfigValues?.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 0) ?: 0 }.getOrDefault(0)
            val limit = (if (max in 100_000..1_200_000) max else 300_000) - 20_000 - text.toByteArray().size
            val image = photo?.let { jpeg(ctx, it, limit) ?: return "Cette photo est illisible ou trop lourde" }

            val body = PduBody()
            val smil = "<smil><head><layout><root-layout/><region id=\"Image\" fit=\"meet\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\"/>" +
                "<region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\"/></layout></head><body><par dur=\"8000ms\">" +
                (if (image != null) "<img src=\"photo.jpg\" region=\"Image\"/>" else "") +
                (if (text.isNotEmpty()) "<text src=\"texte.txt\" region=\"Text\"/>" else "") + "</par></body></smil>"
            body.addPart(part("smil.xml", "application/smil", smil.toByteArray()))
            image?.let { body.addPart(part("photo.jpg", "image/jpeg", it)) }
            if (text.isNotEmpty()) body.addPart(part("texte.txt", "text/plain", text.toByteArray()))

            val req = SendReq()
            req.from = EncodedStringValue(PduHeaders.FROM_INSERT_ADDRESS_TOKEN_STR)
            addresses.forEach { req.addTo(EncodedStringValue(it)) }
            req.date = System.currentTimeMillis() / 1000
            req.body = body
            req.messageSize = ((image?.size ?: 0) + text.length + smil.length).toLong()
            req.messageClass = PduHeaders.MESSAGE_CLASS_PERSONAL_STR.toByteArray()
            req.expiry = 7 * 24 * 3600L
            req.priority = PduHeaders.PRIORITY_NORMAL
            req.deliveryReport = PduHeaders.VALUE_NO
            req.readReport = PduHeaders.VALUE_NO

            row = direct(
                PduPersister.getPduPersister(ctx)
                    .persist(req as GenericPdu, Telephony.Mms.Outbox.CONTENT_URI, true, true, null, MmsSettings.DEFAULT_SUBSCRIPTION_ID),
            )
            val bytes = PduComposer(ctx, req).make() ?: error("MMS impossible à préparer")
            val file = newFile(ctx).apply { writeBytes(bytes) }
            val intent = Intent(ctx, MmsSent::class.java).setAction("mms_${file.name}")
                .putExtra("fichier", file.name).putExtra("ligne", row.toString())
            manager.sendMultimediaMessage(ctx, fileUri(ctx, file), null, null, pending(ctx, intent))
            SmsStore.changed()
            return null
        } catch (e: Exception) {
            Log.e(TAG, "MMS non envoyé", e)
            row?.let { box(ctx, it, Telephony.Mms.MESSAGE_BOX_FAILED) }
            return "Le message n'est pas parti"
        }
    }

    fun box(ctx: Context, row: Uri, box: Int) {
        runCatching { ctx.contentResolver.update(row, ContentValues().apply { put("msg_box", box) }, null, null) }
        SmsStore.changed()
    }
}
