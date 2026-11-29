package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** « J'ai bien noté… » sans outil : la phrase part (journal Orbe du 2026-11-28). */
public class ChatbotFausseActionTest {

    @Test
    public void retireLaPhraseQuiPretendNoter() {
        assertEquals("Je te souhaite une soirée sympa avec les potes.",
                ChatbotVoice.stripFakeActions("Pas mal, j'ai bien noté le nom et le contexte. "
                        + "Je te souhaite une soirée sympa avec les potes."));
        assertEquals("Bonne soirée avec Léa et Zoé !",
                ChatbotVoice.stripFakeActions("C'est noté ! Bonne soirée avec Léa et Zoé !"));
        assertEquals("Profite bien.",
                ChatbotVoice.stripFakeActions("Je retiens ça. Profite bien."));
        assertEquals("Super idée.",
                ChatbotVoice.stripFakeActions("Super idée. Je vais le noter pour plus tard."));
        assertEquals("Ça marche.",
                ChatbotVoice.stripFakeActions("Ça marche. Je m’en souviendrai."));
    }

    @Test
    public void laisseLeResteIntact() {
        String ok = "Super ! Ça fait plaisir. Zoé vient aussi ?";
        assertEquals(ok, ChatbotVoice.stripFakeActions(ok));
        String note = "Tu as eu une bonne note à ton contrôle ?";
        assertEquals(note, ChatbotVoice.stripFakeActions(note));
        String notepad = "Le bloc-notes est vide pour aujourd'hui.";
        assertEquals(notepad, ChatbotVoice.stripFakeActions(notepad));
    }

    @Test
    public void toutRetirerDonneraitRien_onGardeLOriginal() {
        String seul = "C'est noté !";
        assertEquals(seul, ChatbotVoice.stripFakeActions(seul));
    }
}
