package fr.gael.chateau

import org.junit.Assert.assertEquals
import org.junit.Test

/** Exemples inventés : ne jamais mettre ici de vrais messages, le dépôt est public. */
class SmsTest {
    @Test
    fun codes() {
        assertEquals("112233", SmsStore.codeIn("Boutique Test : 112233 est votre code de sécurité. Il expire dans 10 minutes."))
        assertEquals("987654", SmsStore.codeIn("Votre code : 987 654"))
        assertEquals("4321", SmsStore.codeIn("Code de validation 4321"))
        assertEquals(null, SmsStore.codeIn("Soldes : -50% jusqu'au 26/12, magasin ouvert"))
        assertEquals(null, SmsStore.codeIn("On se voit à 1830 ?"))
    }

    @Test
    fun stop() {
        assertEquals("30000", SmsStore.stopNumber("Ventes privées ! STOP au 30000"))
        assertEquals("30001", SmsStore.stopNumber("-50% ce week-end STOP SMS 30001"))
        assertEquals(null, SmsStore.stopNumber("Stop, j'arrive"))
    }

    @Test
    fun expediteurs() {
        assertEquals(Sender.Shop, SmsStore.senderOf(listOf("BOUTIQUE"), "Soldes"))
        assertEquals(Sender.Code, SmsStore.senderOf(listOf("30002"), "112233 est votre code"))
        assertEquals(Sender.Person, SmsStore.senderOf(listOf("+33600000000"), "Salut"))
        assertEquals(false, SmsStore.canReply(listOf("BOUTIQUE")))
        assertEquals(true, SmsStore.canReply(listOf("+33600000000")))
    }
}
