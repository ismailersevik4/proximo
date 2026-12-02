package fr.proximo.app.game

import fr.proximo.app.msg.Messenger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lecture du texte d'un sondage. */
class PollTest {
    @Test fun sondage() {
        val k = Messenger.POLL_KEYS
        val p = Messenger.parsePoll("📊 On se retrouve où ?\n${k[0]} La place\n${k[1]} Chez Ahmet\n${k[2]} Le parc")
        assertEquals("On se retrouve où ?", p!!.first); assertEquals(listOf("La place", "Chez Ahmet", "Le parc"), p.second)
        assertNull(Messenger.parsePoll("Bonjour")); assertNull(Messenger.parsePoll("📊 Seul\n${k[0]} A"))
        assertNull(Messenger.parsePoll("📊 Q\n${k[1]} A\n${k[0]} B")) // chiffres dans le désordre
        assertEquals(6, k.size); assertEquals(6, k.toSet().size)
    }
}
