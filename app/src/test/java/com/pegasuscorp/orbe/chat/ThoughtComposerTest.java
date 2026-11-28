package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Random;
import org.junit.Test;

public class ThoughtComposerTest {

    private final ThoughtComposer c = new ThoughtComposer(new Random(1));

    @Test public void etapeDuChatbot_devientPensee() {
        String t = c.fromChatbotStep("Je reconnais : commandes de Noël (accueillir une émotion)");
        assertNotNull(t);
        assertTrue(t, t.contains("commandes de Noël"));
        assertTrue(t, t.contains("écout"));
        String f = c.fromChatbotStep("Je retrouve ma fiche « Ranch »");
        assertTrue(f, f.contains("Ranch"));
        assertNull(c.fromChatbotStep("Je prépare ma réponse…"));
    }

    @Test public void rechercheTrouvee_citeLeVraiExtraitEtLeSite() {
        String web = "Réponse extraite : Charles Leclerc, né le 16 octobre 1997 à Monaco, est un pilote "
                + "automobile monégasque engagé en Formule 1. Source 1 — fr.wikipedia.org : Charles "
                + "Leclerc, né le 16 octobre 1997 à Monaco… Source 2 — elle.fr : Quand il retire son casque…";
        String t = c.searchFound(web);
        assertTrue(t, t.contains("Wikipédia"));
        assertTrue(t, t.contains("né le 16 octobre 1997"));
        assertTrue(t, !t.contains("casque"));
    }

    @Test public void rechercheVide_ditQuIlResteraPrudent() {
        assertTrue(c.searchFound(null).toLowerCase().contains("prudent"));
    }

    @Test public void histoireEtTache_reconnues() {
        assertTrue(c.free(false, "raconte moi une histoire").toLowerCase().contains("histoire"));
        String t = c.free(true, "propose-moi trois idées de dîner");
        assertTrue(t, t.contains("demande") || t.contains("travail"));
    }
}
