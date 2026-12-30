package fr.gael.chateau

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Le glissement depuis le haut ouvre bien le volet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h911dp-port-420dpi")
class StripTest {
    @Test
    fun glisser() {
        val service = Robolectric.setupService(LockService::class.java)
        LockService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        val strip = LockService::class.java.getDeclaredField("strip").apply { isAccessible = true }.get(service) as View?
        assertNotNull("la bande n'est pas posée", strip)
        val p = strip!!.layoutParams as WindowManager.LayoutParams
        assertEquals("la bande ne prend pas les appuis", 0, p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val t = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN to 5f, MotionEvent.ACTION_MOVE to 200f, MotionEvent.ACTION_UP to 200f).forEach { (a, y) ->
            strip.dispatchTouchEvent(MotionEvent.obtain(t, t, a, 300f, y, 0))
        }
        assertEquals(ShadeActivity::class.java.name, shadowOf(service).nextStartedActivity?.component?.className)
    }

    private fun event(from: String, title: String) = android.view.accessibility.AccessibilityEvent.obtain(
        android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
    ).apply {
        packageName = from
        text.add(title)
    }

    @Test
    fun remplace() {
        val service = Robolectric.setupService(LockService::class.java)
        LockService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 60_000)
        service.onAccessibilityEvent(event("com.android.systemui", "Volume"))
        service.onAccessibilityEvent(event("exemple.appli", "Volet des notifications."))
        assertEquals(null, shadowOf(service).nextStartedActivity)
        service.onAccessibilityEvent(event("com.android.systemui", "Volet des notifications."))
        assertEquals(ShadeActivity::class.java.name, shadowOf(service).nextStartedActivity?.component?.className)
        // Demandé exprès : on n'y touche plus.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        LockService.original()
        service.onAccessibilityEvent(event("com.android.systemui", "Volet des notifications."))
        assertEquals(null, shadowOf(service).nextStartedActivity)
    }

    @Test
    fun revient() {
        val service = Robolectric.setupService(LockService::class.java)
        LockService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        val field = LockService::class.java.getDeclaredField("strip").apply { isAccessible = true }
        (service.getSystemService(WindowManager::class.java)).removeViewImmediate(field.get(service) as View)
        field.set(service, null)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(12))
        assertNotNull("la bande n'est pas revenue", field.get(service))
    }
}
