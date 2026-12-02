package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import com.pegasuscorp.orbe.llm.LocalCommandRouter;

/** Audit 2026-11-26 : organisation de tâches dans un temps donné. */
public class OrganisationTest {

    static final String M1 = "J'ai trois choses à faire aujourd'hui : terminer une fonctionnalité de mon application, "
            + "répondre à quelques mails et ranger mon bureau. Je dispose de trois heures et je voudrais éviter de me "
            + "disperser. Aide-moi à organiser tout ça.";
    static final String M2 = "Finalement, je viens d'apprendre que j'ai seulement deux heures. Réorganise mon planning "
            + "sans oublier les trois tâches.";

    @Test
    public void premiereDemande() {
        Organisation.Demande d = Organisation.demande(M1, Collections.<String>emptyList());
        assertNotNull(d);
        assertEquals(Arrays.asList("terminer une fonctionnalité de mon application", "répondre à quelques mails",
                "ranger mon bureau"), d.taches);
        assertEquals(180, d.minutes);
    }

    @Test
    public void reorganisation() {
        Organisation.Demande d = Organisation.demande(M2, Collections.singletonList(M1));
        assertNotNull(d);
        assertEquals(3, d.taches.size());
        assertEquals(120, d.minutes);
        String l = Organisation.ligne(d);
        assertTrue(l, l.contains("120 min") && l.contains("3) ranger mon bureau"));
    }

    @Test
    public void pasLAgenda() {
        assertTrue(Organisation.estOrganisation(M2));
        assertFalse(LocalCommandRouter.route(M2).contains("agenda"));
        assertTrue(LocalCommandRouter.route("c'est quoi mon planning demain ?").contains("agenda")
                || LocalCommandRouter.route("j'ai quoi dans mon planning demain").contains("agenda"));
        assertFalse(Organisation.estOrganisation("j'ai quoi dans mon planning demain"));
    }

    @Test
    public void durees() {
        assertEquals(90, Organisation.dispoMinutes("il me reste 1 h 30"));
        assertEquals(90, Organisation.dispoMinutes("j'ai une heure et demie"));
        assertEquals(45, Organisation.dispoMinutes("je n'ai que 45 minutes"));
        assertEquals(0, Organisation.dispoMinutes("ranger mon bureau"));
    }

    @Test
    public void verification() {
        Organisation.Demande d = Organisation.demande(M2, Collections.singletonList(M1));
        assertFalse(Organisation.planValide("Priorise la fonctionnalité, puis les mails, et enfin le bureau.", d));
        assertTrue(Organisation.planValide("Avec 2 h : 1. Fonctionnalité : 70 min. 2. Mails : 30 min. "
                + "3. Bureau : 20 min.", d));
        assertFalse(Organisation.planValide("1. Fonctionnalité : 90 min. 2. Mails : 30 min. 3. Bureau : 20 min.", d));
        assertFalse(Organisation.planValide("1. Fonctionnalité : 90 min. 2. Mails : 30 min.", d));
        String plan = Organisation.planDuCode(d);
        assertTrue(plan, plan.startsWith("Avec 2 h"));
        assertTrue(plan, plan.contains("1. Terminer une fonctionnalité de mon application : 60 min"));
        assertTrue(plan, plan.contains("3. Ranger mon bureau : 30 min"));
        assertTrue(Organisation.planValide(plan, d));
    }

    @Test
    public void rien() {
        assertNull(Organisation.demande("coucou", null));
        assertNull(Organisation.demande("tu peux organiser une fête ?", null));
    }
}
