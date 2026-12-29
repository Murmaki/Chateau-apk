package fr.gael.chateau

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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

    private fun words() = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes().joinToString("|") { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("").take(26) }

    @Test
    fun essai() {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(1_500)
        val a = words()
        rule.onNode(hasText("Animations")).performClick()
        rule.mainClock.advanceTimeBy(1_000)
        val b = words()
        rule.onNode(hasText("Appli SMS")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        rule.mainClock.advanceTimeBy(1_000)
        val c = words()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val d = words()
        org.junit.Assert.fail("\nA=$a\nB=${b == a}\nC=${c == b} D=${d == c}\nD=$d")
    }

    @Test
    fun appliSms() = touch("Appli SMS", "Château, ton appli SMS ?")

    @Test
    fun ecranAppel() = touch("Écran d'appel", "Château, ton appli Téléphone ?")
}
