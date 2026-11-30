package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.List;

/** Réponse d'avant recopiée (banc réel 2026-11-30, trous noirs). */
@RunWith(RobolectricTestRunner.class)
public class RepetitionTest {

    private static final String AVANT = "Un trou noir, c'est comme un aspirateur cosmique, tellement massif que rien ne peut "
            + "s'en échapper. Imagine un point où la gravité est au maximum, un véritable piège à particules.";

    @Test
    public void reponseRecopiee() {
        List<String> avant = Arrays.asList("Salut !", AVANT);
        assertNotNull(ChatbotVoice.repete("C'est comme un aspirateur cosmique, tellement massif que rien ne peut s'en "
                + "échapper. Imagine un point où la gravité est au maximum, un véritable piège à particules.", avant));
        assertNull(ChatbotVoice.repete("Ça fascine tout le monde : le temps ralentit près de l'horizon, "
                + "et on a même photographié celui de notre galaxie en 2022.", avant));
        assertNull(ChatbotVoice.repete("Oui, merci.", avant));
    }

    @Test
    public void phraseDejaDiteRetiree() {
        List<String> avant = Arrays.asList(AVANT);
        assertEquals("Et le temps y ralentit, c'est fou.",
                ChatbotVoice.sansPhrasesRepetees("Imagine un point où la gravité est au maximum, un véritable piège "
                        + "à particules. Et le temps y ralentit, c'est fou.", avant));
        // Tout serait retiré : on garde la réponse (la 2e tentative s'en occupe).
        String tout = "Imagine un point où la gravité est au maximum, un véritable piège à particules.";
        assertEquals(tout, ChatbotVoice.sansPhrasesRepetees(tout, avant));
    }
}
