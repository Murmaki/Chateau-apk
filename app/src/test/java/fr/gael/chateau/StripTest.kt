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
}
