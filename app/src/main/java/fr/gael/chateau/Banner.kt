package fr.gael.chateau

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlin.math.abs
import kotlin.math.ceil

/** La bannière 16 bits, posée par-dessus les autres applis quand un message arrive. */
object Banner {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var view: BannerView? = null
    private val hide = Runnable { view?.leave() }

    /** Écran de Château affiché en ce moment, ou null si une autre appli est devant. */
    @Volatile var front: Screen? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bannieres", Context.MODE_PRIVATE)
    fun wanted(ctx: Context) = prefs(ctx).getBoolean("oui", true)
    fun setWanted(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("oui", on).apply()

    /** Applis dont on affiche la bannière, en plus des SMS. */
    fun apps(ctx: Context): Set<String> = prefs(ctx).getStringSet("applis", null).orEmpty().toSet()
    fun toggle(ctx: Context, pkg: String): Boolean {
        val now = apps(ctx)
        val on = pkg !in now
        prefs(ctx).edit().putStringSet("applis", if (on) now + pkg else now - pkg).apply()
        return on
    }

    fun allowed(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun askPermission(ctx: Context) =
        startSafely(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", ctx.packageName, null)))

    /** Vrai si une bannière peut s'afficher là, maintenant. Sinon, on laisse faire Android. */
    fun ready(ctx: Context): Boolean =
        wanted(ctx) && allowed(ctx) && Notifs.service != null &&
            // Jamais sur l'écran verrouillé : le texte serait visible par tout le monde.
            ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
            ctx.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            // En paysage, on est souvent en plein jeu ou devant une vidéo.
            ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    fun show(ctx: Context, n: Notif) {
        if (!ready(ctx) || front == Screen.Home || front == Screen.Notifications) return
        main.post {
            drop()
            val v = BannerView(ctx, n)
            val dp = ctx.resources.displayMetrics.density
            val params = WindowManager.LayoutParams(
                ctx.resources.displayMetrics.widthPixels - (12 * dp).toInt(), v.wantedHeight,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.y = statusBar(ctx)
            runCatching { ctx.getSystemService(WindowManager::class.java)!!.addView(v, params) }.onSuccess {
                view = v
                main.postDelayed(hide, 6_000)
            }
        }
    }

    private fun statusBar(ctx: Context): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else 0
    }

    fun keep() = main.removeCallbacks(hide)
    fun resume() {
        main.removeCallbacks(hide)
        main.postDelayed(hide, 3_000)
    }

    /** La notification a disparu ailleurs : la bannière aussi. */
    fun gone(key: String) {
        main.post { if (view?.notif?.key == key) view?.leave() }
    }

    fun dropSoon() = main.post { drop() }

    fun drop() {
        main.removeCallbacks(hide)
        val v = view ?: return
        view = null
        runCatching { v.context.getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
    }
}

private class BannerView(ctx: Context, val notif: Notif) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val fill = Paint().apply { isAntiAlias = false }
    private val image = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val font = runCatching { resources.getFont(R.font.jersey15) }.getOrDefault(Typeface.MONOSPACE)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font }
    private val code = if (notif.isMessage) SmsStore.codeIn(notif.text) else null
    private val picture: Bitmap = picture()

    private class Button(val label: String, val gold: Boolean, val run: () -> Unit) { val box = RectF() }

    private val buttons = listOfNotNull(
        code?.let { c ->
            Button("Copier $c", true) {
                SmsStore.copy(context, c, secret = true)
                Toast.makeText(context, "Code copié", Toast.LENGTH_SHORT).show()
            }
        },
        if (code == null) Button(if (notif.reply != null) "Répondre" else "Ouvrir", true) { Notifs.open(context, notif) } else null,
        if (notif.clearable) Button("Effacer", false) { Notifs.dismiss(notif) } else null,
    )

    val wantedHeight = (134 * dp).toInt()

    private var open = 0f
    private var leaving = false
    private var pressed: Button? = null
    private var downX = 0f
    private var downY = 0f
    private var pull = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = if (Motion.allowed(ctx)) 200 else 0
        interpolator = LinearInterpolator()
        addUpdateListener {
            open = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        contentDescription = "${notif.title}. ${notif.text}"
        anim.start()
    }

    private fun picture(): Bitmap {
        val app = Apps.byPackage(notif.pkg)
        val id = when {
            code != null -> R.drawable.ic_cle
            notif.isMessage -> SmsPrefs.face(context, notif.title).let { if (it >= 0) FACES[it] else faceOf(notif.title) }
            app?.icon != null -> return app.icon.asAndroidBitmap()
            app != null && app.sprite != 0 -> app.sprite
            else -> R.drawable.ic_mail
        }
        return BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false })
    }

    fun leave() {
        if (leaving) return
        leaving = true
        anim.cancel()
        ValueAnimator.ofFloat(open, 0f).apply {
            duration = 150
            addUpdateListener {
                open = it.animatedValue as Float
                invalidate()
                if (open <= 0f) post { Banner.drop() }
            }
        }.start()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                Banner.keep()
                downX = e.x
                downY = e.rawY
                pressed = buttons.firstOrNull { it.box.contains(e.x, e.y) }
            }
            MotionEvent.ACTION_MOVE -> {
                pull = (e.rawY - downY).coerceAtMost(0f)
                if (abs(e.rawY - downY) > 12 * dp || abs(e.x - downX) > 20 * dp) pressed = null
            }
            MotionEvent.ACTION_UP -> {
                val still = abs(e.rawY - downY) < 12 * dp && abs(e.x - downX) < 20 * dp
                val b = pressed
                pressed = null
                when {
                    pull < -24 * dp -> leave()
                    still -> {
                        performClick()
                        if (b != null) b.run() else Notifs.open(context, notif)
                        leave()
                    }
                    else -> Banner.resume()
                }
                pull = 0f
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = null
                pull = 0f
                Banner.resume()
            }
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Long) {
        fill.color = color.toInt()
        c.drawRect(l, t, r, b, fill)
    }

    private fun line(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Long, max: Float): Float {
        text.textSize = size * dp
        text.color = color.toInt()
        val cut = TextUtils.ellipsize(s, text, max, TextUtils.TruncateAt.END).toString()
        c.drawText(cut, x, y - text.ascent(), text)
        return text.measureText(cut)
    }

    override fun onDraw(c: Canvas) {
        val p = 3 * dp
        val w = width - 2 * p
        val h = height - 2 * p
        // Elle se déplie par crans depuis son milieu, comme un dialogue de RPG.
        val k = (ceil(open * 7) / 7).coerceIn(0f, 1f)
        if (k <= 0f) return
        c.save()
        c.translate(p, p + pull)
        c.scale(1f, k, w / 2, h / 2)
        box(c, 0f, p, w, h - p, 0xFF0A0F24)
        box(c, p, 0f, w - p, h, 0xFF0A0F24)
        box(c, p, 2 * p, w - p, h - 2 * p, 0xFFE4EAF2)
        box(c, 2 * p, p, w - 2 * p, h - p, 0xFFE4EAF2)
        box(c, 2 * p, 2 * p, w - 2 * p, h - 2 * p, 0xFF16204A)
        if (k >= 1f) content(c, p, w, h)
        c.restore()
    }

    private fun content(c: Canvas, p: Float, w: Float, h: Float) {
        val side = 48 * dp
        val x = 5 * p
        val y = 5 * p
        box(c, x - p, y, x, y + side, 0xFF5868A8)
        box(c, x, y - p, x + side, y, 0xFF5868A8)
        box(c, x, y, x + side, y + side, 0xFF222E63)
        c.drawBitmap(picture, null as Rect?, RectF(x + 3 * dp, y + 3 * dp, x + side - 3 * dp, y + side - 3 * dp), image)

        val left = x + side + 14 * dp
        val right = w - 5 * p
        text.textSize = 18 * dp
        val app = if (notif.isMessage && notif.app != notif.title) notif.app else ""
        val appWidth = if (app.isEmpty()) 0f else text.measureText(app).coerceAtMost((right - left) * 0.4f)
        line(c, notif.title, left, y - 5 * dp, 23f, 0xFFFFD98A, right - left - appWidth - 8 * dp)
        if (app.isNotEmpty()) line(c, app, right - appWidth, y - 1 * dp, 18f, 0xFFB4C0DC, appWidth + 1)

        text.textSize = 21 * dp
        text.color = 0xFFF2F5F8.toInt()
        val body = StaticLayout.Builder.obtain(notif.text, 0, notif.text.length, text, (right - left).toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false).setLineSpacing(0f, 0.95f).build()
        c.save()
        c.translate(left, y + 21 * dp)
        body.draw(c)
        c.restore()

        val top = h - 5 * p - 32 * dp
        val gap = 14 * dp
        val each = (w - 10 * p - gap * (buttons.size - 1)) / buttons.size.coerceAtLeast(1)
        buttons.forEachIndexed { i, b ->
            val bl = 5 * p + i * (each + gap)
            val sink = if (b === pressed) p / 2 else 0f
            val t = top + sink
            val bottom = t + 32 * dp
            box(c, bl, t - p * 0.8f, bl + each, t, if (b.gold) 0xFFFFD98A else 0xFF5868A8)
            box(c, bl - p * 0.8f, t, bl, bottom, if (b.gold) 0xFFFFD98A else 0xFF5868A8)
            if (b !== pressed) {
                box(c, bl + each, t, bl + each + p * 0.8f, bottom, if (b.gold) 0xFFA85A1C else 0xFF0A0F24)
                box(c, bl, bottom, bl + each, bottom + p * 0.8f, if (b.gold) 0xFFA85A1C else 0xFF0A0F24)
            }
            box(c, bl, t, bl + each, bottom, if (b.gold) 0xFFFFAE52 else 0xFF222E63)
            text.textSize = 21 * dp
            val tw = text.measureText(b.label)
            line(c, b.label, bl + (each - tw) / 2, t + 5 * dp, 21f, if (b.gold) 0xFF1F1204 else 0xFFF2F5F8, each)
            // Zone de toucher plus grande que le dessin, dans les coordonnées de la vue.
            b.box.set(bl + p - 6 * dp, top + p - 8 * dp, bl + each + p + 6 * dp, height.toFloat())
        }
    }
}
