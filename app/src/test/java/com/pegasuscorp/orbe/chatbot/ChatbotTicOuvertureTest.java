package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/** Formule d'ouverture recopiée d'un tour à l'autre (« Pas mal, », journal 2026-11-28). */
public class ChatbotTicOuvertureTest {

    @Test
    public void retireLOuvertureDejaUtilisee() {
        assertEquals("Je te souhaite une soirée sympa avec les potes.",
                ChatbotVoice.stripRepeatedOpener(
                        "Pas mal, je te souhaite une soirée sympa avec les potes.",
                        Arrays.asList("Pas mal, je gère. Tu vas pouvoir décompresser bientôt ?")));
        assertEquals("Repose-toi bien.",
                ChatbotVoice.stripRepeatedOpener("Grosse journée ? Repose-toi bien.",
                        Arrays.asList("Salut !", "Grosse journée ? Tu as besoin de souffler.")));
    }

    @Test
    public void garde_siNouvelleOuvertureOuPasDeFormule() {
        String a = "Pas mal, je gère.";
        assertEquals(a, ChatbotVoice.stripRepeatedOpener(a, Collections.emptyList()));
        assertEquals(a, ChatbotVoice.stripRepeatedOpener(a,
                Arrays.asList("Ah, quel plaisir de retrouver le crew ce soir !")));
        String longue = "Je te souhaite une soirée sympa avec les potes.";
        assertEquals(longue, ChatbotVoice.stripRepeatedOpener(longue, Arrays.asList(longue)));
    }

    @Test
    public void garde_siIlNeResteRien() {
        assertEquals("Pas mal !", ChatbotVoice.stripRepeatedOpener("Pas mal !",
                Arrays.asList("Pas mal, je gère.")));
    }
}
