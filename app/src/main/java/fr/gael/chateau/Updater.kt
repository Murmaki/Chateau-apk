package fr.gael.chateau

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import android.widget.Toast
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Mises à jour depuis les "Releases" du dépôt GitHub (tag build-N, fichier Chateau.apk). */
object Updater {
    const val REPO = "Murmaki/Chateau-apk"

    data class Release(val build: Int, val notes: String, val apkUrl: String)

    @Suppress("DEPRECATION")
    fun currentBuild(context: Context): Int {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt() else info.versionCode
    }

    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val c = (URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 10_000
            readTimeout = 15_000
        }
        try {
            if (c.responseCode !in 200..299) return@withContext null
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")
            val build = tag.substringAfterLast('-').toIntOrNull() ?: return@withContext null
            val assets = json.getJSONArray("assets")
            var url: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
            }
            if (url == null) null else Release(build, json.optString("body").trim(), url)
        } finally {
            c.disconnect()
        }
    }

    suspend fun download(context: Context, url: String, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "update.apk")
        var c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        // GitHub redirige vers un autre domaine : on suit la redirection à la main si besoin.
        var hops = 0
        while (c.responseCode in 300..399 && hops < 5) {
            val next = c.getHeaderField("Location") ?: break
            c.disconnect()
            check(next.startsWith("https://")) { "adresse non sécurisée" }
            c = URL(next).openConnection() as HttpURLConnection
            hops++
        }
        try {
            if (c.responseCode !in 200..299) error("HTTP " + c.responseCode)
            val total = c.contentLengthLong
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) withContext(Dispatchers.Main) { onProgress(done.toFloat() / total) }
                    }
                }
            }
            file
        } finally {
            c.disconnect()
        }
    }

    /** Installe l'APK téléchargé via l'installeur d'Android (une confirmation s'affiche). */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        // Android 12+ : pas de confirmation si l'appli s'est déjà mise à jour elle-même une fois.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("chateau.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, id, intent, flags)
            session.commit(pending.intentSender)
        }
    }
}

/** Reçoit le résultat de l'installation et affiche la confirmation d'Android. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "erreur inconnue"
                Toast.makeText(context, "Mise à jour impossible : $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/**
 * Android ferme Château pour le remplacer, et certains téléphones ne le relancent pas : il ne reste qu'un écran vide.
 * La nouvelle version rouvre donc l'accueil elle-même, ou le propose par une notification si Android refuse.
 */
class AfterUpdate : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val ctx = context.applicationContext
        val asked = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE).getLong("maj_lancee", 0L)
        // Seulement après un « Oui » récent (0 : version d'avant, qui ne notait pas l'heure).
        if (asked != 0L && System.currentTimeMillis() - asked > 15 * 60_000L) return
        opened = false
        val home = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(home) }
        val pending = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { if (!opened) remind(ctx, home) }
            pending.finish()
        }, 2_500)
    }

    private fun remind(ctx: Context, home: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Mise à jour terminée", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(
            TAG, 1,
            NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_stat_sms).setContentTitle("Château est à jour")
                .setContentText("Touche ici pour revenir à l'accueil").setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, 1, home, PendingIntent.FLAG_IMMUTABLE)).build(),
        )
    }

    companion object {
        private const val CHANNEL = "maj_finie"
        private const val TAG = "maj"
        private var opened = false

        fun back(ctx: Context) {
            opened = true
            ctx.getSystemService(NotificationManager::class.java)?.cancel(TAG, 1)
        }
    }
}

/** La fenêtre « Mettre à jour ? Oui / Non ». Rien n'est téléchargé avant un « Oui ». */
object Updates {
    enum class Step { Ask, Permission, Download, Failed }

    var offer by mutableStateOf<Updater.Release?>(null)
        private set
    var step by mutableStateOf(Step.Ask)
        private set
    var progress by mutableFloatStateOf(0f)
        private set

    private var lastCheck = 0L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)

    /** Vérifie au plus toutes les 6 heures. Un « Non » vaut pour cette version-là. */
    suspend fun check(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (offer != null || (lastCheck != 0L && now - lastCheck < 6 * 3_600_000L)) return
        lastCheck = now
        val release = find() ?: return
        if (release.build > Updater.currentBuild(ctx) && release.build != prefs(ctx).getInt("maj_refusee", 0)) propose(release)
    }

    /** Vérification demandée dans Options : repropose aussi une version refusée. Renvoie le message à afficher. */
    suspend fun checkNow(ctx: Context): String? {
        val release = find() ?: return "Impossible de vérifier. Tu es connecté à Internet ?"
        if (release.build <= Updater.currentBuild(ctx)) return "Tu as déjà la dernière version"
        propose(release)
        return null
    }

    private suspend fun find(): Updater.Release? = try {
        Updater.latest()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun propose(release: Updater.Release) {
        step = Step.Ask
        progress = 0f
        offer = release
    }

    fun no(ctx: Context) {
        offer?.let { prefs(ctx).edit().putInt("maj_refusee", it.build).apply() }
        offer = null
    }

    suspend fun yes(ctx: Context) {
        val release = offer ?: return
        if (step == Step.Download) return
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            // Premier « Oui » : Android demande d'autoriser Château à installer des applis.
            step = Step.Permission
            startSafely(ctx, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", ctx.packageName, null)))
            return
        }
        step = Step.Download
        progress = 0f
        try {
            val file = Updater.download(ctx, release.apkUrl) { progress = it }
            prefs(ctx).edit().putLong("maj_lancee", System.currentTimeMillis()).commit()
            withContext(Dispatchers.IO) { Updater.install(ctx, file) }
            offer = null
        } catch (e: CancellationException) {
            step = Step.Ask
            throw e
        } catch (e: Exception) {
            step = Step.Failed
        }
    }
}
