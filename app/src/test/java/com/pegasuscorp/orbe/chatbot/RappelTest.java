package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.pegasuscorp.orbe.chat.FilEntites;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
public class RappelTest {

    private static long jour(int y, int m, int d, int h) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(y, m - 1, d, h, 0, 0);
        return c.getTimeInMillis();
    }

    private static final long NOW = jour(2026, 11, 29, 21);

    @Test
    public void age() {
        assertEquals("aujourd'hui", Rappel.age("2026-11-29", NOW));
        assertEquals("hier", Rappel.age("2026-11-28", NOW));
        assertEquals("il y a 3 jours", Rappel.age("2026-11-26", NOW));
        assertEquals("en août", Rappel.age("2026-08-09", NOW));
        assertEquals("en août 2025", Rappel.age("2025-08-09", NOW));
    }

    @Test
    public void ficheSansRapportPasJointe() throws Exception {
        Fiches f = CarnetTest.fiches();
        String msg = "Léa a acheté une nouvelle selle pour Brume";
        List<Fiches.Entite> e = f.findInOrder(Normalizer.normalize(msg).key);
        Rappel.Resultat r = Rappel.choisir(msg, e, null, null, null, NOW, false, null);
        assertTrue(r.bloc, r.bloc.contains("ta chérie"));
        assertTrue(r.bloc, r.bloc.contains("le cheval de Léa"));
        assertFalse(r.bloc, r.bloc.contains("site web"));   // la dérive « site WordPress » du banc
        assertTrue(r.lignes <= Rappel.MAX_LIGNES);
        assertTrue(r.bloc.length() <= Rappel.MAX_CAR + 40);
    }

    @Test
    public void carnetDateEtExclusion() throws Exception {
        Fiches f = CarnetTest.fiches();
        Carnet c = new Carnet();
        c.ajouterFait("pixel", "Pixel a peur de l'orage", "Pixel a peur de l'orage", jour(2026, 11, 26, 10));
        String msg = "Pixel tremble encore ce soir";
        List<Fiches.Entite> e = f.findInOrder(Normalizer.normalize(msg).key);
        Rappel.Resultat r = Rappel.choisir(msg, e, c, new HashMap<>(), null, NOW, false, null);
        assertTrue(r.bloc, r.bloc.contains("Pixel a peur de l'orage (il y a 3 jours)"));
        assertEquals(1, r.ids.size());
        Rappel.Resultat r2 = Rappel.choisir(msg, e, c, new HashMap<>(), null, NOW, false, t -> t.contains("orage"));
        assertFalse(r2.bloc.contains("orage"));
    }

    @Test
    public void parLeSens() {
        Carnet c = new Carnet();
        Carnet.Fait a = c.ajouterFait("moi", "Max a commencé le piano", "j'ai commencé le piano", jour(2026, 11, 20, 10));
        Carnet.Fait b = c.ajouterFait("moi", "Max déteste les huîtres", "je déteste les huîtres", jour(2026, 11, 20, 10));
        Map<String, float[]> v = new HashMap<>();
        v.put(a.id, new float[]{1f, 0f});
        v.put(b.id, new float[]{0f, 1f});
        Rappel.Resultat r = Rappel.choisir("tu me conseilles quoi pour progresser en musique ?",
                Collections.emptyList(), c, v, new float[]{0.9f, 0.1f}, NOW, false, null);
        assertTrue(r.bloc, r.bloc.contains("piano"));
        assertFalse(r.bloc, r.bloc.contains("huîtres"));
    }

    /** Banc réel 2026-11-30 : ressemblance moyenne sans mot commun → pas de rappel hors sujet. */
    @Test
    public void parLeSensMoyenExigeUnMotCommun() {
        Carnet c = new Carnet();
        Carnet.Fait a = c.ajouterFait("moi", "Max a dit : « les commandes de l'atelier sont faites. »",
                "les commandes de l'atelier sont faites", jour(2026, 11, 20, 10));
        Map<String, float[]> v = new HashMap<>();
        v.put(a.id, new float[]{1f, 0f});
        float[] moyen = {0.6f, 0.8f};
        Rappel.Resultat r = Rappel.choisir("j'ai bien travaillé sur Nova ce soir",
                Collections.emptyList(), c, v, moyen, NOW, false, null);
        assertFalse(r.bloc, r.bloc.contains("commandes"));
        Rappel.Resultat r2 = Rappel.choisir("les commandes sont arrivées ?",
                Collections.emptyList(), c, v, moyen, NOW, false, null);
        assertTrue(r2.bloc, r2.bloc.contains("commandes"));
    }

    @Test
    public void resumeDuJourSurHier() {
        Carnet c = new Carnet();
        c.noterJour(jour(2026, 11, 28, 15), Collections.singletonList("Pixel"), "On est allés au lac avec Pixel");
        c.jour("2026-11-28").resume = "Balade au lac avec Pixel.";
        Rappel.Resultat r = Rappel.choisir("tu te souviens de ce qu'on a fait hier ?",
                Collections.emptyList(), c, new HashMap<>(), null, NOW, true, null);
        assertTrue(r.bloc, r.bloc.contains("Balade au lac avec Pixel. (hier)"));
        Rappel.Resultat r2 = Rappel.choisir("la dernière fois tu m'as dit quoi ?",
                Collections.emptyList(), c, new HashMap<>(), null, NOW, true, null);
        assertTrue(r2.bloc, r2.bloc.contains("Balade au lac"));
    }

    @Test
    public void rienQuandRienNeColle() {
        Rappel.Resultat r = Rappel.choisir("salut", Collections.emptyList(), new Carnet(), new HashMap<>(), null, NOW, false, null);
        assertEquals("", r.bloc);
    }

    // ------------------------------------------------------------------ fil

    @Test
    public void renvoiParPronomAuBonGenre() throws Exception {
        Fiches f = CarnetTest.fiches();
        FilEntites fil = new FilEntites();
        fil.noter("Léa a acheté une nouvelle selle pour Brume", f);
        assertEquals("brume", fil.renvoi("Il l'a bien acceptée du premier coup", f).id);
        assertEquals("lea", fil.renvoi("Elle était contente ?", f).id);
        assertEquals("Il l'a bien acceptée du premier coup (Brume)", fil.cle("Il l'a bien acceptée du premier coup", f));
        // Message long, ou qui cite déjà une entité : pas de renvoi.
        assertNull(fil.renvoi("Il faut que je pense à racheter du foin pour l'hiver qui arrive bientôt", f));
        assertNull(fil.renvoi("Pixel l'a vue aussi", f));
    }

    @Test
    public void filGardeLesDeuxDernieres() throws Exception {
        Fiches f = CarnetTest.fiches();
        FilEntites fil = new FilEntites();
        fil.noter("Léa est passée", f);
        fil.noter("Brume va bien", f);
        fil.noter("Pixel a volé une chaussette", f);
        assertEquals(2, fil.actives().size());
        assertEquals("pixel", fil.actives().get(1).id);
        assertEquals("pixel", fil.renvoi("elle est terrible", f).id);
    }
}
