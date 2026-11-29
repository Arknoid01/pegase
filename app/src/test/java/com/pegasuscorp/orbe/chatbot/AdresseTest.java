package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Garde-fous d'adresse (banc multi-tours 2026-11-29). Prénoms neutres : dépôt public. */
public class AdresseTest {

    @Test
    public void troisiemePersonneRetiree() {
        String out = Adresse.sansTroisiemePersonne("Ha ben t'en fais pas, c'est le signe que tu as raison ! "
                + "Tu es vraiment dans la zone et Max semble ravi de te suivre sur ce coup.", "Max");
        assertEquals("Ha ben t'en fais pas, c'est le signe que tu as raison !", out);
        assertEquals("Ok. Bonne soirée.", Adresse.sansTroisiemePersonne("Ok. Max a l'air content. Bonne soirée.", "Max"));
    }

    @Test
    public void apostropheGardee() {
        String s = "Bonne nuit Max, dors bien !";
        assertEquals(s, Adresse.sansTroisiemePersonne(s, "Max"));
        String t = "Salut Max ! Tu vas bien ?";
        assertEquals(t, Adresse.sansTroisiemePersonne(t, "Max"));
        assertEquals("Maxime est là.", Adresse.sansTroisiemePersonne("Maxime est là.", "Max"));   // autre prénom
    }

    @Test
    public void toutRetireRendLOriginal() {
        String s = "Max semble ravi.";
        assertEquals(s, Adresse.sansTroisiemePersonne(s, "Max"));
    }

    @Test
    public void vouvoiementCorrige() {
        String out = Adresse.tutoie("Oups, désolé, j'ai répondu à côté ! On se concentre sur l'essentiel : "
                + "allez-y bon appétit et profitez-en bien pour vous détendre !");
        assertTrue(out, out.contains("vas-y bon appétit et profites-en bien pour te détendre"));
        assertFalse(out.contains("vous"));
        assertEquals("Amuse-toi bien !", Adresse.tutoie("Amusez-vous bien !"));
        assertEquals("Dis-moi tout.", Adresse.tutoie("Dites-moi tout."));
        // Formules non listées : on ne touche à rien.
        assertEquals("Vous allez bien manger.", Adresse.tutoie("Vous allez bien manger."));
    }

    @Test
    public void pointFinal() {
        assertEquals("Je serai là pour t'aider à choisir le plat du jour.",
                Adresse.pointFinal("Je serai là pour t'aider à choisir le plat du jour"));
        assertEquals("Bravo !", Adresse.pointFinal("Bravo !"));
        assertEquals("Trop drôle 😂", Adresse.pointFinal("Trop drôle 😂"));
        assertEquals("", Adresse.pointFinal(""));
    }
}
