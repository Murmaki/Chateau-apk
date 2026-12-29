package fr.gael.chateau

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Appuie vraiment sur les lignes des Options, dans un faux téléphone de la taille du vrai. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h911dp-420dpi")
class OptionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun touch(line: String, window: String) {
        rule.waitForIdle()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(line))
        rule.onNode(hasText(line)).performClick()
        rule.waitForIdle()
        picture(rule.activity, window.filter { it.isLetter() })
        rule.onNode(hasText(window)).assertIsDisplayed()
        // Le faux téléphone refuse toujours : la fenêtre d'aide doit s'ouvrir, jamais « rien ».
        rule.onAllNodes(hasText("Oui")).onLast().performClick()
        rule.waitForIdle()
        picture(rule.activity, "refus" + window.filter { it.isLetter() })
        rule.onNode(hasText("Android n'a pas accepté")).assertIsDisplayed()
    }

    @Test
    fun appliSms() = touch("Appli SMS", "Château, ton appli SMS ?")

    @Test
    fun ecranAppel() = touch("Écran d'appel", "Château, ton appli Téléphone ?")

    @Test
    fun volet() {
        rule.waitForIdle()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Volet du château"))
        rule.onNode(hasText("Volet du château")).performClick()
        rule.waitForIdle()
        picture(rule.activity, "aide")
        rule.onNode(hasText("1. Ouvrir l'accessibilité")).assertIsDisplayed()
        rule.onNode(hasText("Voir le volet")).performClick()
        rule.waitForIdle()
        val next = org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity
        org.junit.Assert.assertEquals(ShadeActivity::class.java.name, next?.component?.className)
    }
}
