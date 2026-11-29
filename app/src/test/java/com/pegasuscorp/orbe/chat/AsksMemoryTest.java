package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Questions sur ce qu'Orbe a retenu → souvenirs joints (banc multi-tours 2026-11-29). */
public class AsksMemoryTest {

    private static boolean asks(String s) {
        return LocalServerChatBackend.ASKS_MEMORY.matcher(s.replace('’', '\'')).find();
    }

    @Test
    public void reconnaitLesQuestionsSurLaMemoire() {
        for (String s : new String[]{"Tu as quoi dans ta mémoire concernant fableris ?",
                "Je crois je t'avais parlé d'elle", "je t’ai parlé de mon projet hier",
                "Qu'est-ce que tu as en mémoire sur moi ?", "tu te souviens de Léa ?",
                "Tu as quoi sur mon chien ?", "Que sais-tu de mon travail ?"}) {
            assertTrue(s, asks(s));
        }
    }

    @Test
    public void laisseLesMessagesOrdinaires() {
        for (String s : new String[]{"Ce soir on mange avec les copains",
                "Je vais au resto", "Tu me proposes une palette de couleurs ?"}) {
            assertFalse(s, asks(s));
        }
    }
}
