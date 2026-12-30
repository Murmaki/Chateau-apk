package fr.gael.chateau

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.os.Process
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Les applis récentes, avec des applis inventées. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h911dp-port-420dpi")
class RecentsTest {
    private val compose = createAndroidComposeRule<RecentsActivity>()
    private val names = listOf("Grimoire" to R.drawable.ic_notes, "Taverne" to R.drawable.ic_sms, "Carte" to R.drawable.ic_cartes, "Tournoi" to R.drawable.ic_manette)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun resumed(pkg: String, name: String, ago: Long) =
        shadowOf(ctx.getSystemService(UsageStatsManager::class.java)).addEvent(pkg, System.currentTimeMillis() - ago, UsageEvents.Event.ACTIVITY_RESUMED)

    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            Apps.all = names.map { (n, s) -> AppEntry(ComponentName("exemple.$n", "A"), n, Kind.Utile, s, null) }
            names.forEachIndexed { i, (n, _) -> resumed("exemple.$n", "A", 5L * (i + 1)) }
        }

        override fun after() {
            Apps.all = emptyList()
        }
    }).around(compose)

    @Test
    fun cartes() {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Grimoire")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        picture(compose.activity, "recentes")
        names.forEach { compose.onNode(hasText(it.first)).assertIsDisplayed() }
        compose.onNode(hasText("Taverne")).performTouchInput { longClick() }
        compose.waitForIdle()
        picture(compose.activity, "recentesmenu")
        compose.onNode(hasText("Éteindre l'appli")).assertIsDisplayed()
    }

    @Test
    fun rangees() {
        val left = Recents.sort(mapOf("a" to 10L, "b" to 20L, "c" to 30L), mapOf("b" to 25L, "c" to 25L))
        assertEquals(listOf("c", "a"), left.map { it.pkg })
    }
}

/** Le geste des applis récentes ouvre la page du château, et seulement quand il faut. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h911dp-port-420dpi")
class RecentsGestureTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun open(service: LockService) {
        @Suppress("DEPRECATION")
        service.onAccessibilityEvent(
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
                packageName = "exemple.launcher"
                className = "com.android.quickstep.RecentsActivity"
            },
        )
    }

    @Test
    fun geste() {
        val service = Robolectric.setupService(LockService::class.java)
        LockService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        val main = shadowOf(Looper.getMainLooper())
        val ops = shadowOf(ctx.getSystemService(AppOpsManager::class.java))
        while (shadowOf(service).nextStartedActivity != null) Unit

        ops.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName, AppOpsManager.MODE_IGNORED)
        open(service)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals("sans autorisation, on ne touche à rien", null, shadowOf(service).nextStartedActivity)

        ops.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName, AppOpsManager.MODE_ALLOWED)
        open(service)
        LockService.check()
        main.idleFor(Duration.ofSeconds(1))
        assertEquals("retour à l'accueil : pas de page", null, shadowOf(service).nextStartedActivity)

        open(service)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(RecentsActivity::class.java.name, shadowOf(service).nextStartedActivity?.component?.className)
    }
}
