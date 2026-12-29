package fr.gael.chateau

import android.accessibilityservice.AccessibilityService
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.view.accessibility.AccessibilityEvent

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

/** Ne sert qu'à éteindre l'écran : ce service n'écoute rien et ne lit rien. */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    companion object {
        private var instance: LockService? = null

        val supported get() = Build.VERSION.SDK_INT >= 28

        fun enabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, LockService::class.java)
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return list.orEmpty().split(":").any { ComponentName.unflattenFromString(it) == me }
        }

        fun lock(): Boolean =
            Build.VERSION.SDK_INT >= 28 && instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true
    }
}
