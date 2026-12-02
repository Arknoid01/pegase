package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/** Problèmes chiffrés de l'audit du 2026-11-26 : le code calcule. */
public class CalculsTest {

    static final String BUDGET = "J'ai 150 € de budget. Je dois acheter trois articles coûtant respectivement "
            + "39,90 €, 24,50 € et 58,80 €.\n\nCalcule le total, indique combien il me restera et dis-moi si je "
            + "peux acheter un quatrième article à 30 € sans dépasser mon budget.\n\nUtilise ta calculatrice si nécessaire.";
    static final String TRESO = "Une entreprise possède 12 000 € de trésorerie. Elle dépense 2 000 € par mois et "
            + "génère 1 500 € de revenus mensuels. Elle envisage un investissement de 3 000 € qui devrait augmenter "
            + "ses revenus de 500 € par mois à partir du mois suivant. Calcule sa situation financière sur les six "
            + "prochains mois avec et sans investissement.";
    static final String INVEST = "Deux investissements sont disponibles. Investissement A : mise initiale 1 000 €, "
            + "gain mensuel 200 €, durée prévue 12 mois, risque de perdre la totalité : 30 %. Investissement B : mise "
            + "initiale 3 000 €, gain mensuel 450 €, durée prévue 12 mois, risque de perdre la totalité : 5 %. Tu "
            + "disposes de 3 000 €, mais tu dois conserver au moins 1 000 € de réserve. Compare les deux investissements.";
    static final String PROJETS = "Tu dois choisir entre trois projets pour une petite entreprise. Projet A : coût "
            + "2 000 €, revenus espérés 500 €/mois, risque d'échec 40 %. Projet B : coût 4 000 €, revenus espérés "
            + "900 €/mois, risque d'échec 20 %. Projet C : coût 1 000 €, revenus espérés 250 €/mois, risque d'échec 10 %.";

    @Test
    public void montants() {
        assertEquals(12000, Calculs.nombre("12 000"), 0.001);
        assertEquals(39.9, Calculs.nombre("39,90"), 0.001);
        assertEquals("123,20 €", Calculs.eur(123.2));
        assertEquals("12 000 €", Calculs.eur(12000));
    }

    @Test
    public void budget() {
        Calculs.Budget b = Calculs.budget(BUDGET);
        assertNotNull(b);
        assertEquals(3, b.prix.size());
        assertEquals(123.2, b.total(), 0.001);
        assertEquals(26.8, b.reste(), 0.001);
        assertFalse(b.extraPasse());
        String l = Calculs.ligne(BUDGET);
        assertTrue(l, l.contains("= 123,20 €") && l.contains("26,80 €") && l.contains("NON") && l.contains("3,20 €"));
        assertNull(Calculs.budget("Je voudrais acheter un ordinateur portable pour jouer, mais je ne veux pas dépasser 800 euros."));
    }

    @Test
    public void corrigeContradiction() {
        String r = "Le total fait 123,20 €. Il te reste donc 26,80 €. Avec 26,80 €, tu peux acheter le quatrième "
                + "article à 30 €, mais non, tu dépasserais ton budget.";
        String c = Calculs.corrige(r, BUDGET);
        assertTrue(c, c.contains("ne passe pas : il te manquerait 3,20 €"));
        assertFalse(c, c.contains("tu peux acheter"));
        assertTrue(c, c.startsWith("Le total fait 123,20 €."));
        String bon = "Total 123,20 €, il reste 26,80 €. Le quatrième article à 30 € ne passe pas, il manquerait 3,20 €.";
        assertEquals(bon, Calculs.corrige(bon, BUDGET));
    }

    @Test
    public void tresorerie() {
        Calculs.Treso t = Calculs.treso(TRESO);
        assertNotNull(t);
        assertEquals(6, t.mois);
        assertEquals(9000, t.solde(6, false), 0.001);
        assertEquals(8500, t.solde(1, true), 0.001);
        assertEquals(8500, t.solde(6, true), 0.001);
        assertEquals(7, t.moisEgal());
        String l = Calculs.ligne(TRESO);
        assertTrue(l, l.contains("mois 6 : 9 000 € → 8 500 €") && l.contains("à partir du mois 8"));
    }

    @Test
    public void investissementsAvecReserve() {
        List<Calculs.Option> o = Calculs.options(INVEST);
        assertEquals(2, o.size());
        String l = Calculs.ligne(INVEST);
        assertTrue(l, l.contains("= 2 000 €"));
        assertTrue(l, l.contains("Investissement A accessible"));
        assertTrue(l, l.contains("Investissement B PAS accessible"));
        assertTrue(l, l.contains("net 1 400 €"));       // 200 × 12 − 1 000
        assertTrue(l, l.contains("≈ 680 €"));                 // 0,7 × 2 400 − 1 000
    }

    @Test
    public void projets() {
        List<Calculs.Option> o = Calculs.options(PROJETS);
        assertEquals(3, o.size());
        String l = Calculs.ligne(PROJETS);
        assertTrue(l, l.contains("Projet A : remboursé en 4 mois"));
        assertTrue(l, l.contains("Projet C : remboursé en 4 mois"));
    }

    @Test
    public void completeTreso() {
        String r = "Le solde mensuel est de −500 €. Avec l'investissement, les revenus passent à 2 000 €, puis 2 500 €, "
                + "et ainsi de suite. Les deux scénarios se rejoignent au mois 7.";
        String c = Calculs.corrige(r, TRESO);
        assertFalse(c, c.contains("ainsi de suite"));
        assertTrue(c, c.startsWith("Sans investissement, la trésorerie perd 500 € par mois. Avec, elle paie 3\u202F000 € le 1er mois"));
        assertTrue(c, c.contains("- mois 6 : 9\u202F000 € → 8\u202F500 €"));
        assertTrue(c, c.contains("à partir du mois 8, donc après les 6 mois regardés."));
        String deja = "Au bout de 6 mois : 9 000 € sans, 8 500 € avec.";
        assertEquals(deja, Calculs.corrige(deja, TRESO));
    }

    @Test
    public void completeAccessibilite() {
        String r = "B est plus intéressant financièrement. Pour l'accessibilité, A est plus simple à gérer.";
        String c = Calculs.corrige(r, INVEST);
        assertTrue(c, c.contains("tu peux mettre au plus 2\u202F000 €. Investissement B n'est donc pas accessible, seul Investissement A l'est."));
        String deja = "B n'est pas accessible : il entamerait ta réserve.";
        assertEquals(deja, Calculs.corrige(deja, INVEST));
    }

    @Test
    public void rien() {
        assertEquals("", Calculs.ligne("coucou"));
        assertEquals("", Calculs.ligne("J'ai acheté un pull à 30 € hier, il est trop bien franchement"));
    }
}
