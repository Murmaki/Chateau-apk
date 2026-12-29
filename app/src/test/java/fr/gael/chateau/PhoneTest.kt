package fr.gael.chateau

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Numéros fictifs réservés par l'Arcep (06 39 98 ...). */
class PhoneTest {
    private fun call(id: Long, number: String, kind: CallKind) = Call(id, number, number, kind, id, 0, false)

    @Test
    fun clavierLettres() {
        val f = Friend("Léo Martin", "06 39 98 00 01", false)
        assertTrue(PhoneStore.matches(f, "536"))
        assertTrue(PhoneStore.matches(f, "627"))
        assertTrue(PhoneStore.matches(f, "63998"))
        assertFalse(PhoneStore.matches(f, "999"))
    }

    @Test
    fun regroupe() {
        val a = "0639980001"
        val b = "0639980002"
        val g = PhoneStore.group(
            listOf(
                call(5, a, CallKind.In), call(4, a, CallKind.Out), call(3, a, CallKind.Missed), call(2, b, CallKind.In), call(1, "", CallKind.In),
                call(0, "", CallKind.In),
            ),
        )
        assertEquals(listOf(2, 1, 1, 1, 1), g.map { it.calls.size })
    }

    @Test
    fun durees() {
        assertEquals("", PhoneStore.duration(0))
        assertEquals("42 s", PhoneStore.duration(42))
        assertEquals("2 min 5 s", PhoneStore.duration(125))
        assertEquals("1 h 2 min", PhoneStore.duration(3720))
    }
}
