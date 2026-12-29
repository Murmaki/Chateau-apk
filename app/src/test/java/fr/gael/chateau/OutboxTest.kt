package fr.gael.chateau

import org.junit.Assert.assertEquals
import org.junit.Test

class OutboxTest {
    private fun entry(id: Long, text: String) = Outbox.Entry(id, 1, "+33600000000", text, id, Status.Done)
    private fun row(date: Long, text: String, mine: Boolean = true) = Sms(date, false, text, date, mine, Status.Done)

    @Test
    fun resteVisibleTantQueNonRange() {
        val (found, left) = Outbox.match(listOf(entry(100_000, "Salut")), listOf(row(100_500, "Salut", mine = false), row(1_000, "Salut")))
        assertEquals(emptySet<Long>(), found)
        assertEquals(1, left.size)
    }

    @Test
    fun deuxMessagesIdentiques() {
        val sent = listOf(entry(100_000, "ok"), entry(105_000, "ok"))
        assertEquals(1, Outbox.match(sent, listOf(row(100_200, "ok"))).second.size)
        assertEquals(0, Outbox.match(sent, listOf(row(100_200, "ok"), row(105_300, "ok "))).second.size)
    }
}
