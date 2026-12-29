package fr.gael.chateau

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Appuie vraiment sur les lignes des Options, dans un faux téléphone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h911dp-420dpi")
class OptionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun touch(line: String, window: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(1_500)
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(line))
        rule.mainClock.advanceTimeBy(500)
        rule.onNode(hasText(line)).performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNode(hasText(window)).assertIsDisplayed()
    }

    @Test
    fun appliSms() = touch("Appli SMS", "Château, ton appli SMS ?")

    @Test
    fun ecranAppel() = touch("Écran d'appel", "Château, ton appli Téléphone ?")
}
