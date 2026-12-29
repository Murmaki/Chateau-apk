package fr.gael.chateau

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherTest {
    @Test
    fun codes() {
        assertEquals(Sky.Clear, Sky.of(0))
        assertEquals(Sky.Overcast, Sky.of(3))
        assertEquals(Sky.Rain, Sky.of(61))
        assertEquals(Sky.Rain, Sky.of(80))
        assertEquals(Sky.Snow, Sky.of(73))
        assertEquals(Sky.Storm, Sky.of(95))
    }

    @Test
    fun jourEtNuit() {
        val rise = 1_798_530_000L
        val set = rise + 30_000
        assertTrue(WeatherStore.isDay(rise + 100, rise, set))
        assertFalse(WeatherStore.isDay(set + 100, rise, set))
        assertFalse(WeatherStore.isDay(rise - 100, rise, set))
        // Le lendemain, avec les heures de la veille.
        assertTrue(WeatherStore.isDay(rise + 86_400 + 5_000, rise, set))
        assertFalse(WeatherStore.isDay(5_000, 0, 0))
    }
}
