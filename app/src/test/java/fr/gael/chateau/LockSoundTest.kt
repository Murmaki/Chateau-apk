package fr.gael.chateau

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** La herse ne sonne que si on éteint soi-même. Veille réglée sur 30 secondes. */
class LockSoundTest {
    private fun hand(touchAgo: Long, askedAgo: Long = -1, locked: Boolean = true) =
        LockSound.byHand(1_000_000, if (touchAgo < 0) 0 else 1_000_000 - touchAgo, 30_000, if (askedAgo < 0) 0 else 1_000_000 - askedAgo, locked)

    @Test
    fun bouton() {
        assertTrue(hand(2_000))
        assertTrue(hand(25_000))
        assertTrue("double appui", hand(200, askedAgo = 300))
    }

    @Test
    fun toutSeul() {
        assertFalse(hand(30_000))
        assertFalse(hand(33_000))
    }

    @Test
    fun sansService() {
        assertTrue(hand(-1, locked = true))
        assertFalse(hand(-1, locked = false))
    }
}
