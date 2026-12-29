package fr.gael.chateau

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import java.io.ByteArrayOutputStream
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

    /** Dessine l'écran dans le journal de compilation, pour pouvoir le regarder. */
    private fun picture(name: String) {
        if (System.getenv("CHATEAU_IMAGES") == null) return
        val view = rule.activity.window.decorView
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(b)) }
        val out = ByteArrayOutputStream()
        Bitmap.createScaledBitmap(b, 360, 360 * b.height / b.width, true).compress(Bitmap.CompressFormat.JPEG, 70, out)
        println("IMAGE $name " + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    private fun touch(line: String, window: String) {
        rule.waitForIdle()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(line))
        rule.onNode(hasText(line)).performClick()
        rule.waitForIdle()
        picture(window.filter { it.isLetter() })
        rule.onNode(hasText(window)).assertIsDisplayed()
        // Le faux téléphone refuse toujours : la fenêtre d'aide doit s'ouvrir, jamais « rien ».
        rule.onAllNodes(hasText("Oui")).onLast().performClick()
        rule.waitForIdle()
        picture("refus" + window.filter { it.isLetter() })
        rule.onNode(hasText("Android n'a pas accepté")).assertIsDisplayed()
    }

    @Test
    fun appliSms() = touch("Appli SMS", "Château, ton appli SMS ?")

    @Test
    fun ecranAppel() = touch("Écran d'appel", "Château, ton appli Téléphone ?")
}
