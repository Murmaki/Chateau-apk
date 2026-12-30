package fr.gael.chateau

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le volet, avec des notifications inventées. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h911dp-420dpi")
class ShadeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ShadeActivity>()

    private fun notif(k: String, title: String, text: String, message: Boolean) =
        Notif(k, "exemple.$k", "Exemple", title, text, System.currentTimeMillis(), message, true, null, null)

    @Test
    fun volet() {
        rule.runOnUiThread {
            Notifs.items = listOf(
                notif("a", "Léo", "On se retrouve au donjon ce soir ?", true),
                notif("b", "Boutique", "Ton colis arrive demain matin.", false),
            )
        }
        rule.waitForIdle()
        picture(rule.activity, "volet")
        listOf("Wi-Fi", "Lampe", "Silence", "Rotation", "Léo", "Boutique").forEach { rule.onNode(hasText(it)).assertIsDisplayed() }
        rule.onNode(hasText("Vibreur").or(hasText("Sonnerie"))).performClick()
        rule.waitForIdle()
        rule.runOnUiThread { Notifs.items = emptyList() }
    }

    @Test
    fun luminosite() {
        assertEquals(1, Phone.toLevel(0f))
        assertEquals(255, Phone.toLevel(1f))
        for (i in 0..10) assertTrue(kotlin.math.abs(Phone.toSlider(Phone.toLevel(i / 10f)) - i / 10f) < 0.03f)
    }

    @Test
    fun crans() {
        assertEquals(0, ShadeSound.notch(0f))
        assertEquals(1, ShadeSound.notch(0.02f))
        assertEquals(8, ShadeSound.notch(0.5f))
        assertEquals(16, ShadeSound.notch(1f))
        assertTrue(ShadeSound.pitch(0) >= 0.5f && ShadeSound.pitch(16) <= 2f)
    }
}
