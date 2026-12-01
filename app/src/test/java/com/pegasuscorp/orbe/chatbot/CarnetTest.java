package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Carnet, filtre des candidats, vérification des faits (prénoms neutres : dépôt public). */
@RunWith(RobolectricTestRunner.class)
public class CarnetTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static Fiches fiches() throws Exception {
        return new Fiches(new JSONObject("{\"moi\":{\"prenom\":\"Max\"},\"entites\":["
                + "{\"id\":\"lea\",\"type\":\"personne\",\"nom\":\"Léa\",\"alias\":[\"lea\",\"ma cherie\"],\"role\":\"ta chérie\",\"genre\":\"f\","
                + "\"faits\":[\"elle a un cheval, Brume\",\"tu refais son site web\"]},"
                + "{\"id\":\"brume\",\"type\":\"animal\",\"nom\":\"Brume\",\"alias\":[\"brume\",\"le cheval\"],\"role\":\"le cheval de Léa\",\"genre\":\"m\"},"
                + "{\"id\":\"pixel\",\"type\":\"animal\",\"nom\":\"Pixel\",\"alias\":[\"pixel\",\"ma chienne\"],\"role\":\"ta chienne\",\"genre\":\"f\"},"
                + "{\"id\":\"nova\",\"type\":\"projet\",\"nom\":\"Nova\",\"alias\":[\"nova\"],\"role\":\"ton jeu de cartes\"},"
                + "{\"id\":\"voile\",\"type\":\"sujet\",\"nom\":\"la voile\",\"alias\":[\"voile\",\"catamaran\",\"vendee globe\"]}]}"));
    }

    // ------------------------------------------------------------------ carnet

    @Test
    public void ecritEtRelitAtomiquement() throws Exception {
        File f = new File(tmp.getRoot(), "carnet.json");
        Carnet c = new Carnet();
        c.ajouterCandidat("Léa a acheté une selle neuve pour Brume", 0, Collections.singletonList("lea"));
        Carnet.Fait fait = c.ajouterFait("lea", "Léa a acheté une selle neuve", "Léa a acheté une selle neuve pour Brume", 0);
        c.noterJour(0, Arrays.asList("Léa", "Brume"), "On est allés au lac avec Pixel");
        c.save(f);
        Carnet r = Carnet.load(f);
        assertEquals(1, r.candidats.size());
        assertEquals(1, r.faits.size());
        assertEquals(fait.id, r.faits.get(0).id);
        assertEquals("propose", r.faits.get(0).etat);
        assertEquals(1, r.jours.size());
        assertEquals("On est allés au lac avec Pixel", r.jours.get(0).phrases.get(0));
        assertFalse(new File(tmp.getRoot(), "carnet.json.tmp").exists());
    }

    @Test
    public void fichierAbimeRepartDeLaCopie() throws Exception {
        File f = new File(tmp.getRoot(), "carnet.json");
        Carnet c = new Carnet();
        c.ajouterFait("moi", "Max aime le bleu", "j'aime le bleu", 0);
        c.save(f);
        c.save(f);   // crée la copie .bak
        java.nio.file.Files.write(f.toPath(), "{abîmé".getBytes());
        assertEquals(1, Carnet.load(f).faits.size());
    }

    @Test
    public void candidatsPlafonnesEtSansDoublon() {
        Carnet c = new Carnet();
        for (int i = 0; i < Carnet.MAX_CANDIDATS + 5; i++) c.ajouterCandidat("phrase numéro " + i + " assez longue", 0, null);
        assertEquals(Carnet.MAX_CANDIDATS, c.candidats.size());
        assertTrue(c.candidats.get(0).phrase.contains(" 5 "));   // les plus anciens partent
        assertNull(c.ajouterCandidat("phrase numéro 10 assez longue", 0, null));
    }

    @Test
    public void refusNeRevientJamais() {
        Carnet c = new Carnet();
        Carnet.Fait f = c.ajouterFait("moi", "Max habite à Lyon", "j'habite à Lyon", 0);
        c.refuser(f.id);
        assertTrue(c.faitsActifs().isEmpty());
        assertTrue(c.connait("Max habite à Lyon"));
        assertNull(c.ajouterCandidat("Max habite à Lyon", 0, null));
    }

    @Test
    public void faitRemplaceNestPlusLu() {
        Carnet c = new Carnet();
        Carnet.Fait a = c.ajouterFait("moi", "Max habite à Lyon", "j'habite à Lyon", 0);
        Carnet.Fait b = c.ajouterFait("moi", "Max habite à Nantes", "j'habite à Nantes", 86_400_000L);
        assertTrue(FaitVerif.contredit(b, a));
        b.remplace = a.id;
        List<Carnet.Fait> actifs = c.faitsActifs();
        assertEquals(1, actifs.size());
        assertEquals(b.id, actifs.get(0).id);
        assertEquals(2, c.faits.size());   // l'ancien reste dans le fichier
    }

    @Test
    public void pasDeContradictionPourLesGouts() {
        Carnet c = new Carnet();
        Carnet.Fait a = c.ajouterFait("moi", "Max aime le bleu", "j'aime le bleu", 0);
        Carnet.Fait b = c.ajouterFait("moi", "Max aime les films de science-fiction", "j'aime la SF", 0);
        assertFalse(FaitVerif.contredit(b, a));
    }

    // ------------------------------------------------------------------ candidats

    @Test
    public void candidats() throws Exception {
        Fiches f = fiches();
        Carnet c = new Carnet();
        assertNotNull(CandidatFilter.evalue("Léa a acheté une nouvelle selle pour Brume", f, c));
        assertNotNull(CandidatFilter.evalue("Je travaille à la boutique depuis douze ans", f, c));
        assertNotNull(CandidatFilter.evalue("Mon frère s'appelle Hugo et il vit à Lille", f, c));
        // Question, ordre, trop court, anecdote du jour, secret : non.
        assertNull(CandidatFilter.evalue("Tu peux me rappeler d'appeler Léa ?", f, c));
        assertNull(CandidatFilter.evalue("Léa est là", f, c));
        assertNull(CandidatFilter.evalue("Ce soir on mange avec Léa et les copains", f, c));
        assertNull(CandidatFilter.evalue("Mon code de carte bleue c'est 1234 5678", f, c));
        assertNull(CandidatFilter.evalue("Il fait vraiment très beau dehors cet après", f, c));
        List<CandidatFilter.Phrase> l = CandidatFilter.candidats(
                "Super nouvelle ! Léa a acheté une nouvelle selle pour Brume. Tu en penses quoi ?", f, c);
        assertEquals(1, l.size());
        assertEquals(Arrays.asList("lea", "brume"), l.get(0).entites);
    }

    // ------------------------------------------------------------------ vérification

    @Test
    public void verificationGardeUnFaitProuve() throws Exception {
        Fiches f = fiches();
        String phrase = "Léa a acheté une nouvelle selle pour Brume";
        assertNull(FaitVerif.verifie("Léa a acheté une nouvelle selle pour Brume.", phrase, "Max", f));
        assertNull(FaitVerif.verifie("Max travaille à la boutique depuis 12 ans.",
                "Je travaille à la boutique depuis 12 ans", "Max", f));
        assertNull(FaitVerif.verifie("Sa sœur habite à Lille.", "Ma sœur habite à Lille maintenant", "Max", f));
    }

    @Test
    public void verificationRejetteLesInventions() throws Exception {
        Fiches f = fiches();
        String phrase = "Léa a acheté une nouvelle selle pour Brume";
        assertTrue(FaitVerif.verifie("Léa a acheté une selle à 300 euros.", phrase, "Max", f).startsWith("nombre"));
        assertTrue(FaitVerif.verifie("Léa a acheté une selle chez Decathlon.", phrase, "Max", f).startsWith("nom"));
        assertTrue(FaitVerif.verifie("Léa adore l'équitation.", phrase, "Max", f).startsWith("mot"));
        assertEquals("je/tu", FaitVerif.verifie("J'ai acheté une selle.", phrase, "Max", f));
        assertEquals("crochet ou question", FaitVerif.verifie("Léa a acheté [objet].", phrase, "Max", f));
        assertEquals("rien", FaitVerif.verifie(FaitVerif.nettoie("RIEN"), phrase, "Max", f));
    }

    @Test
    public void nettoie() {
        assertEquals("Max aime le bleu.", FaitVerif.nettoie("Fait : « Max aime le bleu. »\nautre"));
        assertEquals("", FaitVerif.nettoie("Rien."));
    }

    @Test
    public void rangement() throws Exception {
        Fiches f = fiches();
        assertEquals("lea", FaitVerif.range("Léa a une selle neuve.", "Léa a acheté une selle", "Max", f));
        assertEquals("nouveau:Hugo", FaitVerif.range("Le frère de Max s'appelle Hugo.", "Mon frère s'appelle Hugo", "Max", f));
        assertEquals("moi", FaitVerif.range("Max travaille à la boutique.", "Je travaille à la boutique", "Max", f));
    }

    // ------------------------------------------------------------------ banc extraction 2026-11-29

    @Test
    public void aimeraisEtQuestionFinaleRestentCandidats() throws Exception {
        Fiches f = fiches();
        assertEquals(1, CandidatFilter.candidats("J'aimerais créer une petite application qui range mes fichiers.", f, null).size());
        List<CandidatFilter.Phrase> c = CandidatFilter.candidats(
                "Je suis fan de catamaran depuis des années et toujours pareil, tu sais combien ça coûte ?", f, null);
        assertEquals(1, c.size());
        assertFalse(c.get(0).texte.contains("?"));
        assertTrue(CandidatFilter.candidats("Je suis fatigué, tu peux m'aider ?", f, null).isEmpty());
        // Message de plusieurs phrases : la phrase porteuse est candidate, pas les autres.
        assertEquals(1, CandidatFilter.candidats("Je réfléchis à développer un petit jeu de gestion spatial. "
                + "Le joueur commencerait avec un vaisseau modeste.", f, null).size());
    }

    @Test
    public void prochesElargis() throws Exception {
        assertNotNull(CandidatFilter.evalue("Ma cousine Inès fête ses 30 ans en mars.", fiches(), null));
        assertNotNull(CandidatFilter.evalue("Mon oncle Paul habite près de Nantes.", fiches(), null));
    }

    @Test
    public void cadrageDUneDemandeNestPasUnFait() throws Exception {
        Fiches f = fiches();
        assertTrue(CandidatFilter.candidats("J'ai 45 minutes devant moi. Je voudrais améliorer mon application sans toucher au code. "
                + "Propose-moi trois choses concrètes.", f, null).isEmpty());
        assertTrue(CandidatFilter.candidats("J'ai 150 € de budget pour trois articles. Calcule le total.", f, null).isEmpty());
        assertTrue(CandidatFilter.candidats("Le catamaran de Léa a chaviré hier soir, tu as des nouvelles ?", f, null).isEmpty());
        assertTrue(CandidatFilter.candidats("On reprend notre projet dont on avait parlé. J'aimerais continuer là où on s'était arrêtés. "
                + "Tu peux me rappeler où on en était ?", f, null).isEmpty());
        // Un vrai projet dans un message qui finit par une demande reste candidat.
        assertEquals(1, CandidatFilter.candidats("J'aimerais créer une petite application Android qui range mes fichiers. "
                + "Propose-moi une première version.", f, null).size());
    }

    @Test
    public void verifieAliasConjugaisonEtBudget() throws Exception {
        Fiches f = fiches();
        assertNull(FaitVerif.verifie("Max aime le catamaran.", "J'aime le catamaran mais il faut arrêter", "Max", f));
        assertNull(FaitVerif.verifie("Max croit que c'est son dernier Noël au magasin.",
                "je crois c'est vraiment mon dernier noel au magasin", "Max", f));
        assertNull(FaitVerif.verifie("Max veut un ordinateur portable, budget maximum de 800 euros.",
                "Je voudrais un ordinateur portable, mais je ne veux pas dépasser 800 euros.", "Max", f));
        // Toujours rejetés : mot inventé, nombre absent.
        assertNotNull(FaitVerif.verifie("Max collectionne les catamarans.", "J'aime le catamaran", "Max", f));
        assertNotNull(FaitVerif.verifie("Max a un budget de 900 euros.", "je ne veux pas dépasser 800 euros", "Max", f));
    }

    /** Banc 2026-11-30 : reformulations de Qwen gardées, faux faits rejetés. */
    @Test
    public void reformulationsQwenEtFauxFaits() throws Exception {
        Fiches f = fiches();
        assertNull(FaitVerif.verifie("Max a un voisin nommé Hugo qui possède un berger allemand appelé Rex.",
                "Mon voisin Hugo a un berger allemand qui s'appelle Rex.", "Max", f));
        assertNull(FaitVerif.verifie("Max a pour habitude de boire son café sans sucre.",
                "Je préfère le café sans sucre.", "Max", f));
        assertNull(FaitVerif.verifie("Max fête son anniversaire le 2 août.",
                "Mon anniversaire si jamais c'est le 2 août", "Max", f));
        assertNull(FaitVerif.verifie("Zoé fête ses 30 ans en mars.", "Ma cousine Zoé fête ses 30 ans en mars.", "Max", f));
        // « dernier hiver à l'usine » ne dit pas qu'il y travaille (il s'en va).
        assertNotNull(FaitVerif.verifie("Max travaille à l'usine.",
                "ca y est je crois c'est vraiment mon dernier hiver a l'usine", "Max", f));
        assertNull(FaitVerif.verifie("Max travaille à l'usine.", "Je travaille à l'usine depuis dix ans", "Max", f));
        // État du moment.
        assertNotNull(FaitVerif.verifie("Max se trouve à découvert sur son compte en banque.",
                "Mince je suis à découvert sur mon compte en banque", "Max", f));
    }

    @Test
    public void demandesEtEtatsDuMomentPasCandidats() throws Exception {
        Fiches f = fiches();
        assertNull(CandidatFilter.evalue("Je veux programmer un rappel intitulé « Vérifier les sauvegardes ».", f, null));
        assertNull(CandidatFilter.evalue("Mince j'ai pas assez je suis à découvert sur mon compte en banque", f, null));
        assertNotNull(CandidatFilter.evalue("Mon voisin Hugo a un berger allemand qui s'appelle Rex.", f, null));
        assertNotNull(CandidatFilter.evalue("Je veux acheter un ordinateur portable pour jouer", f, null));
    }

    @Test
    public void repliSurLaPhraseCitee() {
        assertEquals("Max a dit : « Je préfère le café sans sucre. »",
                FaitVerif.repli("mot absent : goût", "Je préfère le café sans sucre.", "Max"));
        assertEquals("Max a dit : « mon anniversaire c'est le 2 août. »",
                FaitVerif.repli("trop long", "mon anniversaire c'est le 2 août", "Max"));
        assertNull(FaitVerif.repli("nombre absent : 900", "je ne veux pas dépasser 800 euros", "Max"));
        assertNull(FaitVerif.repli("entité perdue", "Pixel a encore fait des siennes", "Max"));
        assertNull(FaitVerif.repli("état passager", "je suis à découvert", "Max"));
        assertNull(FaitVerif.repli(null, "Je préfère le café sans sucre.", "Max"));
        assertNull(FaitVerif.repli("mot absent : persistance", "Toujours pas de neige c'est fous ça", "Max"));
    }

    /** Carnet réel 2026-12-01 : « nouveau:Noël », citation « Oui 🤣 il va… » sans contexte. */
    @Test
    public void feteNonPrenom_etCitationSansContexte() throws Exception {
        Fiches f = new Fiches(new org.json.JSONObject("{\"moi\":{\"prenom\":\"Max\"},\"entites\":[]}"));
        assertEquals("moi", FaitVerif.range("Max pense arrêter après son dernier Noël.",
                "Normalement c'est mon dernier Noël à la boutique, je pense arrêter après", "Max", f));
        assertNull(FaitVerif.repli("mot absent : modèle", "Oui 🤣 il va faire tourner un modèle, un 9b j'aimerais bien", "Max"));
        assertNull(FaitVerif.repli("mot absent : x", "Elle va avoir 5 mois, ce qui est bien pour moi", "Max"));
        assertNotNull(FaitVerif.repli("mot absent : goût", "Je préfère le café sans sucre.", "Max"));
    }

    @Test
    public void resumeDuJour_parLeCode() {
        Carnet.Jour j = new Carnet.Jour("2026-11-30", "", java.util.Arrays.asList("Rex", "la F1"));
        assertEquals("On a parlé de Rex, la F1.", FaitExtracteur.resumeParLeCode(j));
        assertFalse(FaitExtracteur.resumeParLeCode(new Carnet.Jour("2026-11-30", "", null)).isEmpty());
    }
}
