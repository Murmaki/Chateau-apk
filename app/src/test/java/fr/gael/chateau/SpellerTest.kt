package fr.gael.chateau

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpellerTest {
    private val speller = Speller(File("src/main/assets/mots.txt").readLines().filter { it.isNotEmpty() })

    @Test
    fun corrige() {
        val wrong = mapOf(
            "etait" to "était", "ca" to "ça", "tres" to "très", "meme" to "même", "jai" to "j'ai", "cest" to "c'est",
            "bonjoru" to "bonjour", "bonjpur" to "bonjour", "demian" to "demain", "Desole" to "Désolé", "mercii" to "merci",
            "aujourdhui" to "aujourd'hui", "lheure" to "l'heure", "telephone" to "téléphone", "manettte" to "manette",
        )
        val got = wrong.mapValues { speller.fix(it.key) }
        assertEquals(wrong, got)
    }

    @Test
    fun laisseTranquille() {
        val fine = listOf("bonjour", "ou", "où", "la", "là", "lune", "Karim", "SMS", "mdr", "ok", "PS5", "on", "et", "xq")
        assertEquals(emptyMap<String, String?>(), fine.associateWith { speller.fix(it) }.filterValues { it != null })
    }

    @Test
    fun completeEtReste() {
        assertTrue(speller.guesses("bonj").take(3).any { it.word == "bonjour" })
        val start = System.nanoTime()
        repeat(200) { speller.guesses("bonjourtes") }
        assertTrue("trop lent", (System.nanoTime() - start) / 200 < 20_000_000)
    }
}
