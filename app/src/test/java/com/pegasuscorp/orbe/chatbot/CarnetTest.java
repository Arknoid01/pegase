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
                + "{\"id\":\"nova\",\"type\":\"projet\",\"nom\":\"Nova\",\"alias\":[\"nova\"],\"role\":\"ton jeu de cartes\"}]}"));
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
}
