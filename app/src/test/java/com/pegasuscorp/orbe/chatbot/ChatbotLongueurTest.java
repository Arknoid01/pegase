package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Longueur des réponses selon le moteur et le message (réponses plus bavardes, 2026-11-29). */
public class ChatbotLongueurTest {

    private static final String RECIT = "Aujourd'hui j'ai emmené mon chien au lac, il a sauté dans "
            + "l'eau et il est ressorti couvert de boue";

    @Test
    public void courtPourOkEtMerci() {
        assertEquals("court", ChatbotVoice.longueur(true, "Ok", false).nom);
        assertEquals("court", ChatbotVoice.longueur(false, "merci beaucoup", false).nom);
    }

    @Test
    public void longPourUnRecit_plusLongSurLePc() {
        ChatbotVoice.Longueur pc = ChatbotVoice.longueur(true, RECIT, false);
        ChatbotVoice.Longueur e2b = ChatbotVoice.longueur(false, RECIT, false);
        assertEquals("long", pc.nom);
        assertEquals("long", e2b.nom);
        assertTrue(pc.tokens > e2b.tokens);
        assertTrue(pc.consigne.contains("3 à 6"));
    }

    @Test
    public void normalSinon_eTe2bGardeLAncien() {
        assertEquals("normal", ChatbotVoice.longueur(true, "Je vais au resto ce soir", false).nom);
        ChatbotVoice.Longueur e2b = ChatbotVoice.longueur(false, "Je vais au resto ce soir", false);
        assertEquals(ChatbotVoice.MAX_TOKENS_LIBRE, e2b.tokens);
    }

    @Test
    public void interrupteurDuBanc() {
        ChatbotVoice.bavard = false;
        try {
            assertEquals("ancien", ChatbotVoice.longueur(true, RECIT, true).nom);
        } finally {
            ChatbotVoice.bavard = true;
        }
    }
}
