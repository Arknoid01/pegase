package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** Suite du message précédent (banc multi-tours 2026-11-29). Noms neutres : dépôt public. */
public class SuiteTest {

    private static final String RDV = "Demain j'ai rendez-vous avec le comptable pour la boutique";

    @Test
    public void renvoiCa() {
        assertEquals(Suite.Genre.RENVOI, Suite.genre("Tu peux m'aider à préparer ça ?", RDV));
        String l = Suite.ligne("Tu peux m'aider à préparer ça ?", RDV);
        assertNotNull(l);
        assertTrue(l, l.contains("comptable"));
    }

    @Test
    public void enchainement() {
        assertEquals(Suite.Genre.ENCHAINE, Suite.genre("Et Léa a ri pendant dix minutes en me voyant trempé",
                "Aujourd'hui j'ai emmené Rex au bord du lac"));
    }

    @Test
    public void figesEtCasLimites() {
        assertNull(Suite.ligne("Ça va et toi ?", RDV));                 // « ça va » figé
        assertNull(Suite.ligne("Oui c'est ça", RDV));
        assertNull(Suite.ligne("Tu peux m'aider à préparer ça ?", "Salut"));   // précédent trop court
        assertNull(Suite.ligne("Tu peux m'aider à préparer ça ?", null));
        assertNull(Suite.ligne("Je vais au resto ce soir", RDV));        // nouveau sujet
        assertNull(Suite.ligne("Et ça, c'est une très longue phrase qui raconte tout autre chose "
                + "depuis le début jusqu'à la fin", RDV));                // trop long
    }

    @Test
    public void messagePrecedentSansLeCourant() {
        java.util.List<ChatBackend.Turn> h = Arrays.asList(
                new ChatBackend.Turn(true, RDV),
                new ChatBackend.Turn(false, "Tu y vas serein ?"),
                new ChatBackend.Turn(true, "Tu peux m'aider à préparer ça ?"));
        assertEquals(RDV, LocalServerChatBackend.previousUserText(h, "Tu peux m'aider à préparer ça ?"));
        assertEquals(RDV, LocalServerChatBackend.previousUserText(h.subList(0, 2), "Tu peux m'aider à préparer ça ?"));
        assertNull(LocalServerChatBackend.previousUserText(null, "x"));
    }
}
