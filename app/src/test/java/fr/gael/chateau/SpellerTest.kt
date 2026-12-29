package fr.gael.chateau

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpellerTest {
    private val assets = File("src/main/assets")
    private val speller = Speller(
        assets.resolve("mots.txt").readLines().filter { it.isNotEmpty() },
        Book(assets.resolve("connus.txt").readBytes()), Book(assets.resolve("suites.txt").readBytes()),
    )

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
    fun retrouveTousLesMots() {
        for (name in listOf("connus.txt", "suites.txt")) {
            val book = Book(assets.resolve(name).readBytes())
            assets.resolve(name).readLines().filter { it.isNotEmpty() }.forEach { line ->
                assertEquals(line.substringAfter('\t', ""), book.find(line.substringBefore('\t')))
            }
            assertEquals(null, book.find("zzzzz"))
            assertEquals(null, book.find("aaaaa"))
        }
        // Une conjugaison rare ne doit pas être « corrigée ».
        assertEquals(null, speller.fix("mangeassions"))
    }

    @Test
    fun devineLaSuite() {
        assertTrue("suis" in speller.next("Je"))
        assertTrue("nuit" in speller.next("bonne"))
        assertTrue(speller.next("j'ai").isNotEmpty())
        assertTrue(speller.next("qu'il").isNotEmpty())
        assertEquals(emptyList<String>(), speller.next("xqzt"))
    }

    @Test
    fun completeEtReste() {
        assertTrue(speller.guesses("bonj").take(3).any { it.word == "bonjour" })
        val start = System.nanoTime()
        repeat(200) { speller.guesses("bonjourtes") }
        assertTrue("trop lent", (System.nanoTime() - start) / 200 < 20_000_000)
    }
}
