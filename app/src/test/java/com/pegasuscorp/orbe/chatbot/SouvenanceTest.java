package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Réponse de mémoire par le code (banc mémoire 2026-11-29 ; prénoms neutres : dépôt public). */
@RunWith(RobolectricTestRunner.class)
public class SouvenanceTest {

    private static Souvenance.Trouve fil(String question, String... avant) throws Exception {
        return Souvenance.cherche(question, Arrays.asList(avant), null, CarnetTest.fiches(), "Max", "2026-11-29");
    }

    @Test
    public void retrouveDansLaConversation() throws Exception {
        Souvenance.Trouve t = fil("Où habite ma soeur déjà ?", "Ma soeur Clara habite à Nantes depuis deux ans.",
                "Je pars en vacances en Bretagne cet été.");
        assertNotNull(t);
        assertEquals("fil", t.source);
        assertEquals("Tu m'as dit tout à l'heure que ta soeur Clara habite à Nantes depuis deux ans.", t.idee);

        t = fil("Comment s'appelle le chien de mon voisin ?", "Mon voisin Hugo a un berger allemand qui s'appelle Rex.",
                "Il pleut beaucoup ces jours-ci.");
        assertNotNull(t);
        assertTrue(t.idee, t.idee.contains("ton voisin Hugo") && t.idee.contains("Rex"));

        assertTrue(fil("C'est quand mon dentiste déjà ?", "Mon rendez-vous chez le dentiste est mardi à 14h.",
                "Bon, je range un peu.").idee.contains("ton rendez-vous chez le dentiste est mardi à 14h"));
        assertTrue(fil("Tu te rappelles comment je prends mon café ?", "Je préfère le café sans sucre.",
                "Je lis un roman policier en ce moment.").idee.contains("tu préfères le café sans sucre"));
        assertTrue(fil("Elle a quel âge bientôt, ma cousine ?", "Ma cousine Zoé fête ses 30 ans en mars.",
                "J'hésite sur le cadeau.").idee.contains("Zoé fête ses 30 ans"));
        assertTrue(fil("Qu'est-ce que j'ai acheté hier ?", "J'ai acheté une guitare folk hier.",
                "Je veux apprendre quelques accords.").idee.contains("tu as acheté une guitare folk"));
        assertTrue(fil("Il déménage où, Théo ?", "Mon meilleur ami Théo déménage à Lyon en janvier.",
                "Ça va me manquer.").idee.contains("Lyon"));
    }

    @Test
    public void rienSansRapport() throws Exception {
        assertNull(fil("Et demain, il fera comment dehors ?", "Ne parle plus de météo ce soir, ça m'agace.",
                "Dis-moi plutôt une anecdote."));
        // Il demande un prénom que la phrase ne donne pas : rien (→ « je ne sais pas »).
        assertNull(fil("Tu te rappelles de son prénom, à ma tante ?", "Je vais voir ma tante ce week-end."));
        assertNotNull(fil("Tu te rappelles du prénom de ma tante ?", "Ma tante Odile vient ce week-end."));
        // Pas une question : jamais.
        assertNull(fil("Ma soeur habite toujours là-bas.", "Ma soeur Clara habite à Nantes depuis deux ans."));
        // Un seul mot commun sur trois, sans marqueur : non.
        assertNull(fil("Tu crois que le chien est malade ?", "Mon voisin Hugo a un berger allemand qui s'appelle Rex."));
    }

    @Test
    public void retrouveDansLeCarnetAvecLaPhraseDOrigine() throws Exception {
        Carnet c = new Carnet();
        c.ajouterFait("moi", "Max préfère le café sans sucre.", "Je préfère le café sans sucre.", 1_795_000_000_000L);
        Souvenance.Trouve t = Souvenance.cherche("Je le prends comment, mon café ?", Collections.emptyList(), c,
                CarnetTest.fiches(), "Max", "2099-01-01");
        assertNotNull(t);
        assertEquals("carnet", t.source);
        assertTrue(t.idee, t.idee.startsWith("Tu m'as dit le ") && t.idee.endsWith("que tu préfères le café sans sucre."));
    }

    @Test
    public void retrouveDansLesFiches() throws Exception {
        Souvenance.Trouve t = Souvenance.cherche("Comment s'appelle ma chérie déjà ?", Collections.emptyList(), null,
                CarnetTest.fiches(), "Max", "2026-11-29");
        assertNotNull(t);
        assertEquals("fiche", t.source);
        assertTrue(t.idee, t.idee.contains("Léa"));
    }

    @Test
    public void sansTraceSeulementSiRienNEstCite() {
        assertTrue(Souvenance.sansTrace("Comment s'appelle mon frère ?", false));
        assertTrue(Souvenance.sansTrace("Tu te souviens de la couleur de ma voiture ?", false));
        assertFalse(Souvenance.sansTrace("Comment s'appelle mon frère ?", true));
        assertFalse(Souvenance.sansTrace("Comment ça va ?", false));
    }

    @Test
    public void personnes() {
        assertEquals("tu préfères le café", Souvenance.deuxieme("je préfère le café"));
        assertEquals("Tu as acheté une guitare", Souvenance.deuxieme("J'ai acheté une guitare"));
        assertEquals("ton voisin s'appelle Hugo", Souvenance.deuxieme("mon voisin s'appelle Hugo"));
        assertEquals("tu aimes ta chienne", Souvenance.deuxieme("j'aime ma chienne"));
        assertEquals("tu préfères le thé", Souvenance.troisiemeVersDeuxieme("Max préfère le thé", "Max"));
        assertEquals("tu as un vélo", Souvenance.troisiemeVersDeuxieme("Max a un vélo", "Max"));
        assertEquals("qu'il est médecin.", Souvenance.queDe("Il est médecin"));
        List<String> vide = Collections.emptyList();
        assertNull(Souvenance.cherche(null, vide, null, null, "Max", "2026-11-29"));
    }

    /** Banc 2026-11-30 : reformulations qui nient ou perdent le souvenir. */
    @Test
    public void reformulationFidele() {
        String cafe = "Tu m'as dit le 29/11 que tu préfères le café sans sucre.";
        String q = "Je le prends comment, mon café ?";
        assertFalse(Souvenance.reformulationFidele("Je n'ai aucune idée de la façon dont tu prends ton café, on n'en a jamais parlé !", cafe, q));
        assertFalse(Souvenance.reformulationFidele("Alors, c'est le classique sucre en poudre ?", cafe, q));
        assertTrue(Souvenance.reformulationFidele("Sans sucre, tu me l'as dit l'autre jour.", cafe, q));
        String theo = "Tu m'as dit tout à l'heure que ton meilleur ami Théo déménage à Lyon en janvier.";
        assertFalse(Souvenance.reformulationFidele("Je n'ai pas d'autre info, mais je vais lui dire que je suis content pour lui.", theo, "Il déménage où, Théo ?"));
        assertTrue(Souvenance.reformulationFidele("Théo s'installe à Lyon en janvier, ton meilleur ami va te manquer.", theo, "Il déménage où, Théo ?"));
        String zoe = "Tu m'as dit tout à l'heure que ta cousine Zoé fête ses 30 ans en mars.";
        assertFalse(Souvenance.reformulationFidele("Tu as l'air d'avoir un petit doute, ou tu cherches à me tester ?", zoe, "Qui fête ses 30 ans en mars ?"));
        assertTrue(Souvenance.reformulationFidele("Ta cousine Zoé, la fête approche !", zoe, "Qui fête ses 30 ans en mars ?"));
    }

    @Test
    public void procheDemandeDoitEtreDansLaSource() {
        List<String> fil = Arrays.asList("Dans Skyrim, ma compagne s'appelle Saphir.");
        assertNull(Souvenance.cherche("Comment s'appelle mon frère ?", fil, null, null, "Max", "2026-11-30"));
        List<String> fil2 = Arrays.asList("Mon frère s'appelle Paul.");
        assertNotNull(Souvenance.cherche("Comment s'appelle mon frère ?", fil2, null, null, "Max", "2026-11-30"));
    }

    @Test
    public void ideeFicheNaturelle() throws Exception {
        Fiches f = new Fiches(new org.json.JSONObject("{\"moi\":{\"prenom\":\"Max\"},\"entites\":["
                + "{\"id\":\"eva\",\"type\":\"personne\",\"nom\":\"Eva\",\"alias\":[\"eva\"],\"role\":\"ton amie d'enfance\","
                + "\"faits\":[\"Eva a une fille, Jade (la fille d'Eva, pas la tienne)\",\"elle vit à Brest\"]}]}"));
        Fiches.Entite e = f.entites.get(0);
        assertEquals("D'après ce que je sais, Eva a une fille, Jade.", Souvenance.ideeFiche(e, e.faits.get(0)));
        assertEquals("D'après ce que je sais, Eva (ton amie d'enfance) : elle vit à Brest.", Souvenance.ideeFiche(e, e.faits.get(1)));
        assertEquals("D'après ce que je sais, Eva, c'est ton amie d'enfance.", Souvenance.ideeFiche(e, null));
    }

    /** Journal 2026-11-30 : message sans point, début sans rapport, bonne reformulation refusée. */
    @Test
    public void messageLongSansPoint() {
        String dit = "Bas pas grands chose, aujourd'hui on est allés voir le chat qu'on vient d'adopter, "
                + "Prune elle s'appelle, normalement on la récupère la semaine prochaine";
        Souvenance.Trouve t = Souvenance.cherche("Tu as quelque chose sur mon chat ?", Arrays.asList(dit),
                null, null, "Max", "2026-11-30");
        assertNotNull(t);
        assertFalse(t.idee, t.idee.contains("Bas pas"));
        assertTrue(t.idee, t.idee.contains("Prune"));
        assertTrue(t.idee, t.idee.startsWith("Tu m'as dit tout à l'heure qu'aujourd'hui"));
        assertTrue(Souvenance.reformulationFidele(
                "Tu as raison, on vient d'adopter Prune et normalement on la récupère la semaine prochaine !",
                t.idee, "Tu as quelque chose sur mon chat ?"));
        assertFalse(Souvenance.reformulationFidele("Un chat, c'est toujours une belle aventure !",
                t.idee, "Tu as quelque chose sur mon chat ?"));
    }

    /** Repli quand la reformulation est rejetée : ses mots exacts, cités (banc local 2026-11-30). */
    @Test
    public void repliCite() {
        String dit = "Bas pas grands chose, aujourd'hui on n'ai allez voir le chat que l'ont vient d'adopter,"
                + "Prune elle s'appelle, normalement on la récupère la semaine prochaine";
        Souvenance.Trouve t = Souvenance.cherche("Tu as quelque chose sur mon chat ?", Arrays.asList(dit),
                null, null, "Max", "2026-11-30");
        assertNotNull(t);
        assertTrue(t.repli, t.repli.startsWith("Tu m'as dit tout à l'heure : « Aujourd'hui on n'ai allez voir"));
        assertTrue(t.repli, t.repli.endsWith("la semaine prochaine »."));
        assertTrue(t.repli, t.repli.contains("d'adopter, Prune"));
        assertEquals("« Salut ».", Souvenance.citation("salut !"));
    }
}
