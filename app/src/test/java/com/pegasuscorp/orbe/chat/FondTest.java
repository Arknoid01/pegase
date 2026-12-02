package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Comparaisons et alternatives : réponse sur le fond (banc réel 2026-11-30). */
public class FondTest {

    @Test
    public void compare() {
        assertEquals(Fond.Genre.COMPARE, Fond.genre("j'hesite entre godot et unity pour le prochain projet"));
        assertEquals(Fond.Genre.COMPARE, Fond.genre("Plutôt Python ou Kotlin pour ça ?"));
        assertEquals(Fond.Genre.COMPARE, Fond.genre("Lequel tu prendrais ?"));
    }

    @Test
    public void alternative() {
        assertEquals(Fond.Genre.ALTERNATIVE, Fond.genre("Remplacer tout mes app Google par des app perdo respectant ma vie privée"));
        assertEquals(Fond.Genre.ALTERNATIVE, Fond.genre("Tu connais une alternative à WhatsApp ?"));
    }

    @Test
    public void commentFaire() {
        assertEquals(Fond.Genre.COMMENT, Fond.genre("La compréhension d'un petit llm ou comment le rendre meilleur"));
        assertEquals(Fond.Genre.COMMENT, Fond.genre("On n'a des leviers pour réduire ça ?"));
    }

    @Test
    public void apprendre() {
        assertEquals(Fond.Genre.APPRENDRE, Fond.genre("Que peut tu me dire sur les trous noirs ?"));
        assertEquals(Fond.Genre.APPRENDRE, Fond.genre("Parle-moi des volcans"));
        assertEquals(Fond.Genre.APPRENDRE, Fond.genre("c'est quoi un pulsar ?"));
        assertEquals(Fond.Genre.AUCUN, Fond.genre("c'est quoi mon film préféré déjà ?"));
    }

    @Test
    public void rien() {
        assertEquals(Fond.Genre.AUCUN, Fond.genre("rex a encore fait des siennes"));
        assertEquals(Fond.Genre.AUCUN, Fond.genre("je suis vraiment crevé ce soir x)"));
        assertEquals(Fond.Genre.AUCUN, Fond.genre("Entre nous, ça va"));
        assertEquals("", Fond.ligne("coucou"));
    }
}
