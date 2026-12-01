package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** Suite du message précédent (banc multi-tours 2026-11-29). Noms neutres : dépôt public. */
public class SuiteTest {

    private static final String RDV = "Demain j'ai rendez-vous avec le comptable pour la boutique";

    @Test
    public void renvoiCa() {
        assertEquals(Suite.Genre.RENVOI, Suite.genre("Tu peux m'aider à préparer ça ?", RDV));
        String l = Suite.ligne("Tu peux m'aider à préparer ça ?", RDV);
        assertNotNull(l);
        assertTrue(l, l.contains("comptable"));
    }

    @Test
    public void enchainement() {
        assertEquals(Suite.Genre.ENCHAINE, Suite.genre("Et Léa a ri pendant dix minutes en me voyant trempé",
                "Aujourd'hui j'ai emmené Rex au bord du lac"));
    }

    @Test
    public void figesEtCasLimites() {
        assertNull(Suite.ligne("Ça va et toi ?", RDV));                 // « ça va » figé
        assertNull(Suite.ligne("Oui c'est ça", RDV));
        assertNull(Suite.ligne("Tu peux m'aider à préparer ça ?", "Salut"));   // précédent trop court
        assertNull(Suite.ligne("Tu peux m'aider à préparer ça ?", null));
        assertNull(Suite.ligne("Je vais au resto ce soir", RDV));        // nouveau sujet
        assertNull(Suite.ligne("Et ça, c'est une très longue phrase qui raconte tout autre chose "
                + "depuis le début jusqu'à la fin", RDV));                // trop long
    }

    @Test
    public void messagePrecedentSansLeCourant() {
        java.util.List<ChatBackend.Turn> h = Arrays.asList(
                new ChatBackend.Turn(true, RDV),
                new ChatBackend.Turn(false, "Tu y vas serein ?"),
                new ChatBackend.Turn(true, "Tu peux m'aider à préparer ça ?"));
        assertEquals(RDV, LocalServerChatBackend.previousUserText(h, "Tu peux m'aider à préparer ça ?"));
        assertEquals(RDV, LocalServerChatBackend.previousUserText(h.subList(0, 2), "Tu peux m'aider à préparer ça ?"));
        assertNull(LocalServerChatBackend.previousUserText(null, "x"));
    }

    @Test
    public void changementDeSujet() {
        assertTrue(Suite.changeDeSujet("Au fait, il y a quoi en F1 ce week-end ?"));
        assertTrue(Suite.changeDeSujet("Sinon, tu as vu la météo ?"));
        assertTrue(Suite.changeDeSujet("Rien à voir mais j'ai faim"));
        org.junit.Assert.assertFalse(Suite.changeDeSujet("Je fais du ski au fait"));
        org.junit.Assert.assertFalse(Suite.changeDeSujet("Sinon pour le site, je fais quoi ?"));   // même sujet
        assertEquals(Suite.Genre.AUCUNE, Suite.genre("Au fait, et ça ?", RDV));
    }

    @Test
    public void sansSujetPrecedent() {
        String out = "Ce week-end c'est le Grand Prix du Qatar ! Entre Rex qui vole des chaussettes et les pilotes, "
                + "c'est la folie. Tu suis la course ?";
        assertEquals("Ce week-end c'est le Grand Prix du Qatar ! Tu suis la course ?",
                Suite.sansSujetPrecedent(out, Arrays.asList("Rex"), "Au fait, il y a quoi en F1 ?"));
        // Le nouveau message cite l'entité : on garde.
        assertEquals(out, Suite.sansSujetPrecedent(out, Arrays.asList("Rex"), "Au fait, Rex a vu la F1 ?"));
        assertEquals("Rex !", Suite.sansSujetPrecedent("Rex !", Arrays.asList("Rex"), "Au fait"));   // tout retiré → intact
    }

    @Test
    public void demandeDAide_exigeDuConcret() {
        String l = Suite.ligne("Tu as des idées pour ça ?", "Ce week-end je dois avancer le site vitrine du studio");
        assertTrue(l, l.contains("propositions concrètes"));
        String l2 = Suite.ligne("Tu en penses quoi de ça ?", "Ce week-end je dois avancer le site vitrine du studio");
        org.junit.Assert.assertFalse(l2, l2.contains("propositions concrètes"));
    }

    @Test
    public void demandeDAideCourteSurLeSujetPrecedent() {
        String prec = "J'ai mis 4gb de ram en plus j'espère cela marche";
        assertEquals(Suite.Genre.RENVOI, Suite.genre("Si tu as des astuces je prends 😅", prec));
        org.junit.Assert.assertTrue(Suite.ligne("Si tu as des astuces je prends 😅", prec).contains("propositions concrètes"));
    }

    /** Banc PC 2026-12-01 : « papa est passé m'aider » pris pour une demande d'aide. */
    @Test
    public void aideRacontee_pasUneDemande() {
        String avant = "je suis vraiment crevé ce soir x)";
        assertNull(Suite.ligne("papa est passé m'aider ce matin heureusement", avant));
        assertNull(Suite.ligne("mon frère m'a aidé à tout ranger", avant));
        assertEquals(Suite.Genre.RENVOI, Suite.genre("tu peux m'aider ?", RDV));
        assertEquals(Suite.Genre.RENVOI, Suite.genre("j'ai besoin d'aide", RDV));
        assertEquals(Suite.Genre.RENVOI, Suite.genre("si tu as des astuces je prends", RDV));
    }

    /** Banc PC 2026-12-01 : « Ou un navigateur… » → réponse sur l'agenda d'avant. */
    @Test
    public void autrePiste() {
        String avant = "J'avais pensé à commencer simple avec l'agenda";
        assertEquals(Suite.Genre.ALTERNATIVE, Suite.genre("Ou un navigateur qui n'envoie pas les cookie", avant));
        String l = Suite.ligne("Ou un navigateur qui n'envoie pas les cookie", avant);
        assertTrue(l, l.contains("AUTRE piste"));
        assertEquals(Suite.Genre.ALTERNATIVE, Suite.genre("ou alors une messagerie chiffrée", avant));
        assertEquals(Suite.Genre.AUCUNE, Suite.genre("Où je peux le trouver", avant));       // « où »
        assertEquals(Suite.Genre.AUCUNE, Suite.genre("ou tu préfères Firefox ?", avant));    // question
        assertEquals(Suite.Genre.AUCUNE, Suite.genre("Ouais c'est clair", avant));
    }
}
