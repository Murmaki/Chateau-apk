package fr.gael.chateau

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Appuie vraiment sur les lignes des Options, dans un faux téléphone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h4000dp-mdpi")
class OptionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun touch(line: String, window: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(1_500)
        rule.onNode(hasText(line)).performClick()
        rule.mainClock.advanceTimeBy(1_000)
        val at = listOf(line, window, "Oui").map { t -> t to rule.onAllNodes(hasText(t)).fetchSemanticsNodes().map { "${it.boundsInRoot} pos=${it.positionInRoot} size=${it.size}" } }
        val shown = runCatching { rule.onNode(hasText(line)).assertIsDisplayed() }.isSuccess
        val win = runCatching { rule.onNode(hasText(window)).assertIsDisplayed() }.isSuccess
        val root = rule.onRoot().fetchSemanticsNode().size
        org.junit.Assert.assertTrue("root=$root ligne=$shown $at", win)
    }

    @Test
    fun appliSms() = touch("Appli SMS", "Château, ton appli SMS ?")

    @Test
    fun ecranAppel() = touch("Écran d'appel", "Château, ton appli Téléphone ?")
}
