package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Calendar;
import java.util.Random;

import org.junit.Test;

/** L'heure n'entre dans la pensée que si le message parle du temps (banc 2026-11-29). */
public class ThoughtPromptHeureTest {

    private static Calendar uneHeure() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 1);
        return c;
    }

    @Test
    public void pasDHeureSansRaison() {
        String p = ThoughtPrompt.forPc(new Random(1), uneHeure(), null, null,
                "Demain j'ai rendez-vous avec le comptable, tu peux m'aider à préparer ?");
        assertFalse(p.contains("il est 1 h"));
        assertFalse(p.contains("en pleine nuit"));
    }

    @Test
    public void heureSiLeMessageEnParle() {
        assertTrue(ThoughtPrompt.forPc(new Random(1), uneHeure(), null, null,
                "Il est tard, je devrais aller dormir").contains("il est 1 h"));
        assertFalse(ThoughtPrompt.mentionsTime("Ce soir on mange avec les copains"));
    }

    @Test
    public void exempleE2bSansReponseARecopier() {
        assertFalse(LocalServerChatBackend.THOUGHT_PROMPT.contains("Repose-toi"));
        assertFalse(LocalServerChatBackend.THOUGHT_PROMPT.contains("Grosse journée"));
    }
}
