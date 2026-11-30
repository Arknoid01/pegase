package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Promesses de rappel et consignes récitées (banc réel 2026-11-30). */
@RunWith(RobolectricTestRunner.class)
public class PromesseTest {

    @Test
    public void reponseSansContenu() {
        assertTrue(ChatbotVoice.toutFaux("Pas de souci, je te rappelle ça dans trois semaines, on se reparle alors."));
        assertTrue(ChatbotVoice.toutFaux("Pas de souci, je vais m’assurer de suivre cette mise en forme. Ça te va comme plan ?"));
        assertFalse(ChatbotVoice.toutFaux("Le maté hydrate mieux, mais il contient aussi de la caféine."));
        // Souvenir dit par le code : « je te rappelle que… » n'est pas une promesse.
        assertFalse(ChatbotVoice.toutFaux("Je te rappelle que ta sœur Clara habite à Nantes."));
    }

    @Test
    public void promesseRetireeSiIlResteDuContenu() {
        assertEquals("Essaie le gradient checkpointing, ça réduit la mémoire.",
                ChatbotVoice.stripFakeActions("Essaie le gradient checkpointing, ça réduit la mémoire. Je te ferai signe si je trouve mieux."));
    }
}
