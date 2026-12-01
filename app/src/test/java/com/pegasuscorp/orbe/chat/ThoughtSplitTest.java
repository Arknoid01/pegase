package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ThoughtSplitTest {

    @Test public void penseePuisReponse() {
        ThoughtSplit s = ThoughtSplit.of("<pensée>Il est crevé, je reste léger.</pensée> Repose-toi bien !", true);
        assertEquals("Il est crevé, je reste léger.", s.thought);
        assertEquals("Repose-toi bien !", s.answer);
    }

    @Test public void enFlux_penseeEnCours_pasDeReponse() {
        ThoughtSplit s = ThoughtSplit.of("<pensée>Il est crev", false);
        assertTrue(s.thinking);
        assertEquals("Il est crev", s.thought);
        assertEquals("", s.answer);
        ThoughtSplit d = ThoughtSplit.of("<pensée>Il est crevé.</pen", false);
        assertEquals("Il est crevé.", d.thought);   // balise fermante en cours : cachée
        ThoughtSplit debut = ThoughtSplit.of("<pen", false);
        assertEquals("", debut.answer);
    }

    @Test public void sansBalise_toutEstReponse() {
        ThoughtSplit s = ThoughtSplit.of("Salut ! Ça va ?", false);
        assertEquals("", s.thought);
        assertEquals("Salut ! Ça va ?", s.answer);
        assertFalse(s.thinking);
    }

    @Test public void baliseJamaisFermee_toutRedevientReponse() {
        ThoughtSplit s = ThoughtSplit.of("<pensée>Bon, je réponds direct : il reste 9 moutons.", true);
        assertEquals("", s.thought);
        assertEquals("Bon, je réponds direct : il reste 9 moutons.", s.answer);
    }

    @Test public void penseeTropLongue_toutRedevientReponse() {
        String longue = "x".repeat(ThoughtSplit.MAX_THOUGHT_CHARS + 5);
        ThoughtSplit s = ThoughtSplit.of("<pensée>" + longue, false);
        assertEquals("", s.thought);
        assertTrue(s.answer.startsWith("xxx"));
    }

    @Test public void baliseMalFermee_puisLigne_penseeSeparee() {
        ThoughtSplit s = ThoughtSplit.of("<pensée>Il taquine Leclerc, je reste dans le ton complice ?>\n"
                + "Leclerc a un talent de dingue, mais la Ferrari lui complique la vie.", true);
        assertEquals("Il taquine Leclerc, je reste dans le ton complice ?", s.thought);
        assertEquals("Leclerc a un talent de dingue, mais la Ferrari lui complique la vie.", s.answer);
        ThoughtSplit p = ThoughtSplit.of("<pensée>Il est crevé.</pens\nRepose-toi.", true);
        assertEquals("Il est crevé.", p.thought);
        assertEquals("Repose-toi.", p.answer);
    }
}
