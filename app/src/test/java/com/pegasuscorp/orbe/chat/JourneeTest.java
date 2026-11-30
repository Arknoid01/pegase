package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Journée inventée (banc réel 2026-11-30). */
public class JourneeTest {

    private static final List<String> RIEN = Collections.emptyList();

    @Test
    public void inventionRetiree() {
        assertEquals("On va y aller vite : quelques trucs simples.",
                Journee.sansJourneeInventee("Tu as l'air pressé aujourd'hui ! On va y aller vite : quelques trucs simples.",
                        "On n'a des leviers pour réduire ça ?", RIEN));
        assertEquals("T'es sûr que tu as oublié tes gants ?",
                Journee.sansJourneeInventee("T'es sûr que tu as oublié tes gants ? Ou alors le chauffage fait la sieste comme toi ce matin ?",
                        "Il fait froid ici", RIEN));
    }

    @Test
    public void ilEnParle() {
        String r = "Grosse journée, hein ? Tu as besoin de souffler. On garde la suite pour demain.";
        assertEquals(r, Journee.sansJourneeInventee(r, "je suis vraiment crevé ce soir x)", RIEN));
        String s = "Profite bien ce soir avec les copains.";
        assertEquals(s, Journee.sansJourneeInventee(s, "Je mange avec Eva et sa fille",
                Arrays.asList("Oui ce soir on mange avec les copains")));
    }

    @Test
    public void vraieQuestionGardee() {
        String q = "Hey ! Content de te voir. Tu as une journée chargée ?";
        assertEquals(q, Journee.sansJourneeInventee(q, "coucou", RIEN));
    }
}
