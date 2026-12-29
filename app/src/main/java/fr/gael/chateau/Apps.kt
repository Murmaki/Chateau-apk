package fr.gael.chateau

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

enum class Kind(val label: String) { Jeux("Jeux"), Parler("Parler"), Utile("Utile") }

class AppEntry(
    val component: ComponentName,
    val label: String,
    val kind: Kind,
    /** Icône dessinée à la main, ou 0. */
    val sprite: Int,
    /** Icône d'origine pixelisée, si aucune n'est dessinée. */
    val icon: ImageBitmap?,
) {
    val id: String get() = component.flattenToString()
    val pkg: String get() = component.packageName
}

/** Un rôle (téléphone, photo...) : l'appli que le téléphone utilise pour ça. */
enum class Role(val sprite: Int) {
    Appels(R.drawable.ic_appels), Sms(R.drawable.ic_sms), Photo(R.drawable.ic_photo),
    Musique(R.drawable.ic_musique), Cartes(R.drawable.ic_cartes), Web(R.drawable.ic_web),
    Agenda(R.drawable.ic_agenda), Calcul(R.drawable.ic_calcul), Contacts(R.drawable.ic_contacts),
    Fichiers(R.drawable.ic_fichiers), Galerie(R.drawable.ic_galerie), Horloge(R.drawable.ic_horloge),
    Mail(R.drawable.ic_mail), Meteo(R.drawable.ic_meteo), Reglages(R.drawable.ic_reglages),
}

object Apps {
    var all by mutableStateOf<List<AppEntry>>(emptyList())
    var roles by mutableStateOf<Map<Role, String>>(emptyMap())

    /** À appeler hors du fil principal : lit et pixelise toutes les icônes. */
    fun load(ctx: Context): Pair<List<AppEntry>, Map<Role, String>> {
        val pm = ctx.packageManager
        val roles = Role.values().mapNotNull { r -> packageFor(ctx, r)?.let { r to it } }.toMap()
        val spriteOf = HashMap<String, Int>()
        roles.forEach { (role, pkg) -> spriteOf.putIfAbsent(pkg, role.sprite) }
        val talk = setOfNotNull(roles[Role.Appels], roles[Role.Sms], roles[Role.Contacts], roles[Role.Mail])

        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val collator = Collator.getInstance(Locale.FRENCH)
        val list = pm.queryIntentActivities(main, 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map { info ->
                val app = info.activityInfo.applicationInfo
                val pkg = info.activityInfo.packageName
                val sprite = spriteOf[pkg] ?: 0
                AppEntry(
                    component = ComponentName(pkg, info.activityInfo.name),
                    label = info.loadLabel(pm).toString(),
                    kind = kindOf(app, pkg in talk),
                    sprite = sprite,
                    icon = if (sprite != 0) null else pixelate { info.loadIcon(pm).toBitmap(96, 96) },
                )
            }
            .distinctBy { it.id }
            .sortedWith { a, b -> collator.compare(a.label, b.label) }
        return list to roles
    }

    @Suppress("DEPRECATION")
    private fun kindOf(app: ApplicationInfo, talk: Boolean): Kind = when {
        app.category == ApplicationInfo.CATEGORY_GAME || app.flags and ApplicationInfo.FLAG_IS_GAME != 0 -> Kind.Jeux
        talk || app.category == ApplicationInfo.CATEGORY_SOCIAL -> Kind.Parler
        else -> Kind.Utile
    }

    private fun pixelate(load: () -> Bitmap): ImageBitmap? = runCatching {
        val small = Bitmap.createScaledBitmap(load(), 20, 20, true).copy(Bitmap.Config.ARGB_8888, true)
        // Moins de nuances et des bords nets, comme un sprite 16 bits.
        for (y in 0 until 20) for (x in 0 until 20) {
            val c = small.getPixel(x, y)
            val a = if (c ushr 24 >= 110) 0xFF else 0
            fun q(v: Int) = ((v + 12) / 24 * 24).coerceAtMost(255)
            small.setPixel(
                x, y,
                if (a == 0) 0 else (a shl 24) or (q(c shr 16 and 0xFF) shl 16) or (q(c shr 8 and 0xFF) shl 8) or q(c and 0xFF),
            )
        }
        small.asImageBitmap()
    }.getOrNull()

    private fun packageFor(ctx: Context, role: Role): String? {
        fun main(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
        val intent = when (role) {
            Role.Appels -> return ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
            Role.Sms -> return Telephony.Sms.getDefaultSmsPackage(ctx)
            Role.Photo -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            Role.Musique -> main(Intent.CATEGORY_APP_MUSIC)
            Role.Cartes -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
            Role.Web -> Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            Role.Agenda -> main(Intent.CATEGORY_APP_CALENDAR)
            Role.Calcul -> main(Intent.CATEGORY_APP_CALCULATOR)
            Role.Contacts -> main(Intent.CATEGORY_APP_CONTACTS)
            Role.Fichiers -> main("android.intent.category.APP_FILES")
            Role.Galerie -> main(Intent.CATEGORY_APP_GALLERY)
            Role.Horloge -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            Role.Mail -> main(Intent.CATEGORY_APP_EMAIL)
            Role.Meteo -> main("android.intent.category.APP_WEATHER")
            Role.Reglages -> Intent(Settings.ACTION_SETTINGS)
        }
        val pm = ctx.packageManager
        fun ok(pkg: String?) = pkg != null && pkg != "android" && pm.getLaunchIntentForPackage(pkg) != null
        return runCatching {
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.takeIf { ok(it) }
                ?: pm.queryIntentActivities(intent, 0).firstOrNull { ok(it.activityInfo.packageName) }?.activityInfo?.packageName
        }.getOrNull()
    }

    fun byPackage(pkg: String?): AppEntry? = all.firstOrNull { it.pkg == pkg }
    fun byId(id: String?): AppEntry? = all.firstOrNull { it.id == id }

    fun launch(ctx: Context, app: AppEntry) {
        startSafely(
            ctx,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(app.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
            if (Motion.allowed(ctx)) ActivityOptions.makeCustomAnimation(ctx, R.anim.app_in, R.anim.app_out).toBundle() else null,
        )
    }

    fun info(ctx: Context, pkg: String) {
        startSafely(ctx, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
    }
}

fun flat(s: String): String =
    Normalizer.normalize(s.lowercase(Locale.FRENCH), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

fun startSafely(ctx: Context, intent: Intent, options: Bundle? = null) {
    try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(ctx, "Aucune appli pour ouvrir ça", Toast.LENGTH_SHORT).show()
    } catch (e: SecurityException) {
        Toast.makeText(ctx, "Android refuse d'ouvrir cette appli", Toast.LENGTH_SHORT).show()
    }
}
