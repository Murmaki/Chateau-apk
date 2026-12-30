package fr.gael.chateau

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.wallpaper.WallpaperService
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat

/** Fond d'écran vivant. Il ne montre que le nombre de notifications, jamais leur contenu. */
class CastleWallpaper : WallpaperService() {
    override fun onCreateEngine(): Engine = CastleEngine()

    private inner class CastleEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private val frame = Runnable { render() }
        private var shown = false
        private var width = 0
        private var height = 0

        override fun onVisibilityChanged(visible: Boolean) {
            shown = visible
            handler.removeCallbacks(frame)
            if (visible) {
                WeatherStore.refresh(applicationContext)
                render()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            width = w
            height = h
            render()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) = stop()

        override fun onDestroy() {
            stop()
            super.onDestroy()
        }

        /** Donne à Android les couleurs du château : son propre volet peut s'en servir, selon les réglages du téléphone. */
        override fun onComputeColors(): WallpaperColors? =
            if (Build.VERSION.SDK_INT < 27) null
            else WallpaperColors(Color.valueOf(0xFF24327A.toInt()), Color.valueOf(0xFFFFAE52.toInt()), Color.valueOf(0xFF5868A8.toInt()))

        private fun stop() {
            shown = false
            width = 0
            handler.removeCallbacks(frame)
        }

        private fun render() {
            handler.removeCallbacks(frame)
            if (width <= 0 || height <= 0) return
            val moving = Motion.allowed(applicationContext)
            val holder = surfaceHolder
            val canvas = runCatching { holder.lockHardwareCanvas() }.getOrNull()
            if (canvas != null) {
                try {
                    val t = if (moving) SystemClock.uptimeMillis() else 0L
                    CastleScene.get(applicationContext).draw(canvas, width, height, t, Notifs.items.size, withMoon = true, WeatherStore.now)
                } finally {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
            if (shown) handler.postDelayed(frame, if (moving) 100L else 2_000L)
        }
    }
}

object Wallpapers {
    fun isLive(ctx: Context): Boolean = runCatching {
        val manager = WallpaperManager.getInstance(ctx)
        manager.wallpaperInfo?.packageName == ctx.packageName ||
            (Build.VERSION.SDK_INT >= 34 &&
                manager.getWallpaperInfo(WallpaperManager.FLAG_LOCK)?.packageName == ctx.packageName)
    }.getOrDefault(false)

    fun chooseLive(ctx: Context) {
        startSafely(
            ctx,
            Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(ctx, CastleWallpaper::class.java),
            ),
        )
    }

    /** Image fixe, pour les téléphones qui refusent un fond animé sur l'écran verrouillé. */
    fun setStillLock(ctx: Context): Boolean = runCatching {
        val screen = ctx.resources.displayMetrics
        val bitmap = Bitmap.createBitmap(screen.widthPixels, screen.heightPixels, Bitmap.Config.ARGB_8888)
        CastleScene.get(ctx).draw(Canvas(bitmap), bitmap.width, bitmap.height, 0L, 3, withMoon = true, null)
        WallpaperManager.getInstance(ctx).setBitmap(bitmap, null, false, WallpaperManager.FLAG_LOCK) != 0
    }.getOrDefault(false)
}

/**
 * Éteint l'écran et ouvre le volet du château. Android le prévient seulement quand une fenêtre du système s'ouvre
 * (jamais celles des applis) : il n'en regarde que le titre, pour reconnaître le volet du téléphone, et ne garde rien.
 */
class LockService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var strip: View? = null

    private val events = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // Jamais sur l'écran verrouillé : les messages y seraient lisibles par tout le monde.
            place(i.action == Intent.ACTION_USER_PRESENT || (i.action == Intent.ACTION_SCREEN_ON && !locked()))
            main.removeCallbacks(heal)
            if (i.action != Intent.ACTION_SCREEN_OFF) main.postDelayed(heal, 600)
        }
    }

    /** L'annonce du déverrouillage se perd parfois : tant que l'écran est allumé, on vérifie que la bande est bien là. */
    private val heal = object : Runnable {
        override fun run() {
            if (getSystemService(PowerManager::class.java)?.isInteractive != true) return
            if (missing() && !locked()) {
                Report.healed++
                place(true)
            }
            main.postDelayed(this, if (missing()) 1_000 else 5_000)
        }
    }

    private fun missing() = strip?.isAttachedToWindow != true && shadeWanted(this) &&
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    override fun onServiceConnected() {
        instance = this
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // En plus du système, on est prévenu quand s'ouvre l'écran des applis récentes, qui appartient au launcher du téléphone.
        Recents.system?.let { page -> runCatching { serviceInfo = serviceInfo.apply { packageNames = arrayOf(SYSTEM, page.packageName) } } }
        runCatching { ContextCompat.registerReceiver(this, events, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        ShadeSound.load(this)
        place(!locked())
        main.postDelayed(heal, 1_000)
    }

    private fun locked() = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        place(!locked())
    }

    /** Une bande invisible sur la barre du haut attrape le glissement. En paysage, elle disparaît pour laisser jouer. */
    private fun place(open: Boolean) {
        val wm = getSystemService(WindowManager::class.java) ?: return
        strip?.let { runCatching { wm.removeViewImmediate(it) } }
        strip = null
        if (!open || !shadeWanted(this) || resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) {
            // Plus de bande pour sentir les appuis : l'heure du dernier ne vaut plus rien.
            if (open) LockSound.touched = 0L
            return
        }
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val height = if (id > 0) resources.getDimensionPixelSize(id) else (28 * resources.displayMetrics.density).toInt()
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                // Android signale aussi qu'un appui a eu lieu ailleurs, sans dire où ni sur quoi.
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        )
        p.gravity = Gravity.TOP
        if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) p.fitInsetsTypes = 0
        val v = Strip(this)
        // Pas de détection du plein écran ici : une fenêtre posée au-dessus de la barre d'état la croit toujours absente.
        if (tinted) v.setBackgroundColor(0xB0FFAE52.toInt())
        if (runCatching { wm.addView(v, p) }.isSuccess) {
            strip = v
            LockSound.touched = SystemClock.uptimeMillis()
        }
    }

    private inner class Strip(ctx: Context) : View(ctx) {
        private var from = 0f
        private var done = false

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            LockSound.touched = SystemClock.uptimeMillis()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    from = e.rawY
                    done = false
                    Report.touched++
                }
                // Le téléphone a repris le geste en cours de route : on ouvre quand même.
                MotionEvent.ACTION_CANCEL -> if (!done) {
                    done = true
                    Report.stolen++
                    pull()
                }
                MotionEvent.ACTION_MOVE -> if (!done && e.rawY - from > 6 * resources.displayMetrics.density) {
                    done = true
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    pull()
                }
            }
            return true
        }
    }

    /** Depuis le haut, c'est toujours le volet du château. Celui du téléphone ne s'ouvre que par son bouton. */
    private fun pull() {
        if (ShadeActivity.shown) return
        pulledAt = SystemClock.uptimeMillis()
        letUntil = 0L
        ShadeActivity.open(this)
        main.postDelayed({
            blocked = !ShadeActivity.seen
            if (blocked) Report.refused++ else Report.opened++
            if (instance === this && blocked) letSystem(GLOBAL_ACTION_NOTIFICATIONS)
        }, 1_200)
    }

    /** Titres que le téléphone donne à son propre volet, dans sa langue. */
    private val titles by lazy {
        val res = runCatching { packageManager.getResourcesForApplication(SYSTEM) }.getOrNull()
        val own = listOf("accessibility_desc_notification_shade", "accessibility_desc_quick_settings").mapNotNull { name ->
            runCatching { res!!.getString(res.getIdentifier(name, "string", SYSTEM)) }.getOrNull()
        }
        (own + listOf("volet des notifications", "volet de notification", "notification shade", "réglages rapides", "paramètres rapides", "quick settings"))
            .map { it.lowercase().trim().trimEnd('.') }.filter { it.length > 5 }.distinct()
    }

    /** Le volet du téléphone s'est ouvert malgré la bande : on le referme et on ouvre celui du château. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (Recents.isSystemPage(event.className)) return recents()
        if (event.packageName != SYSTEM) return
        val title = (event.text.map { it?.toString().orEmpty() } + event.contentDescription?.toString().orEmpty()).joinToString(" ").lowercase()
        // Titre d'un panneau du système (jamais le texte d'une notification), pour reconnaître celui de ce téléphone.
        if (Build.VERSION.SDK_INT >= 28 && event.contentChangeTypes and
            (AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED or AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE) != 0
        ) Report.panel = title.trim().take(30)
        Report.windows++
        if (titles.none { it in title }) return
        Report.system++
        val now = SystemClock.uptimeMillis()
        if (now < letUntil || !shadeWanted(this) || locked() || Build.VERSION.SDK_INT < 31) return
        if (resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return
        performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        // Le volet du château est déjà là, ou en train d'arriver : fermer l'autre suffit.
        if (!ShadeActivity.shown && now - pulledAt > 1_500) {
            Report.swapped++
            pull()
        }
    }

    private var letRecentsUntil = 0L

    private val swapRecents = Runnable {
        if (locked() || !Recents.stillOpen(this)) return@Runnable
        Report.recentsSwapped++
        RecentsActivity.open(this)
    }

    /**
     * L'écran des applis récentes s'ouvre. Il apparaît aussi un instant quand on rentre à l'accueil ou qu'on change
     * d'appli : on attend donc un peu, et on ne le remplace que s'il est toujours là.
     */
    private fun recents() {
        Report.recents++
        main.removeCallbacks(swapRecents)
        if (SystemClock.uptimeMillis() < letRecentsUntil || !Recents.wanted(this) || !Recents.allowed(this)) return
        if (resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return
        main.postDelayed(swapRecents, 450)
    }

    private var pulledAt = 0L

    /** Volet du téléphone demandé exprès : on le laisse tranquille un moment. */
    private var letUntil = 0L

    private fun letSystem(action: Int): Boolean {
        letUntil = SystemClock.uptimeMillis() + 20_000
        return performGlobalAction(action)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(events) }
        place(false)
        return super.onUnbind(intent)
    }

    companion object {
        private const val SYSTEM = "com.android.systemui"
        private var instance: LockService? = null

        /** Ce qui se passe quand tu glisses depuis le haut, pour comprendre ce qui bloque. Rien n'est envoyé. */
        fun report(ctx: Context): String {
            val s = instance?.strip
            val band = when {
                instance == null -> "service arrêté"
                s == null -> "bande absente"
                !s.isAttachedToWindow -> "bande refusée"
                else -> "bande ${s.width} x ${s.height}"
            }
            return "Diagnostic : récentes vues ${Report.recents}, remplacées ${Report.recentsSwapped}. $band, Android ${Build.VERSION.RELEASE}. Appuis ${Report.touched}, repris ${Report.stolen}, " +
                "ouverts ${Report.opened}, bloqués ${Report.refused}. Volet du téléphone vu ${Report.system}, remplacé ${Report.swapped}. Bande remise ${Report.healed}. Fenêtres ${Report.windows}, panneau « ${Report.panel} »."
        }

        val supported get() = Build.VERSION.SDK_INT >= 28

        fun enabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, LockService::class.java)
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return list.orEmpty().split(":").any { ComponentName.unflattenFromString(it) == me }
        }

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("chateau", Context.MODE_PRIVATE)
        fun shadeWanted(ctx: Context) = prefs(ctx).getBoolean("volet", true)
        fun setShade(ctx: Context, on: Boolean) {
            prefs(ctx).edit().putBoolean("volet", on).apply()
            instance?.let { it.place(on && !it.locked()) }
        }

        /** Android a bien lancé le service, pas seulement coché la case. */
        val awake get() = instance != null

        /** Le glissement a été senti, mais Android a refusé d'ouvrir le volet. */
        var blocked = false
            private set
        private var tinted = false

        /** Colorie la zone de glissement, pour la voir depuis les Options. */
        fun tint(on: Boolean) {
            tinted = on
            instance?.strip?.setBackgroundColor(if (on) 0xB0FFAE52.toInt() else 0)
        }

        /** Au retour sur l'accueil, on remet la bande si elle manque. */
        fun check() {
            val s = instance ?: return
            s.main.removeCallbacks(s.swapRecents)
            if (s.strip == null) s.place(!s.locked())
        }

        /** Ouvre le volet d'origine du téléphone. */
        fun original(): Boolean = instance?.letSystem(GLOBAL_ACTION_QUICK_SETTINGS) == true

        /** Ouvre l'écran des applis récentes d'origine, sans le remplacer. */
        fun originalRecents(): Boolean {
            val s = instance ?: return false
            s.letRecentsUntil = SystemClock.uptimeMillis() + 20_000
            return s.performGlobalAction(GLOBAL_ACTION_RECENTS)
        }

        fun lock(): Boolean {
            LockSound.asked = SystemClock.uptimeMillis()
            return Build.VERSION.SDK_INT >= 28 && instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true
        }
    }
}

/** Compteurs du volet, remis à zéro à chaque démarrage. */
private object Report {
    var touched = 0
    var stolen = 0
    var opened = 0
    var refused = 0
    var system = 0
    var swapped = 0
    var healed = 0
    var windows = 0
    var panel = ""
    var recents = 0
    var recentsSwapped = 0
}
