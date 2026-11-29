package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Random;

public class ConversationStateTest {

    private ConversationState st;
    private long now;

    @Before
    public void setUp() {
        st = new ConversationState(new Random(1));
        st.setNomsProjets(Arrays.asList("Nova", "Atelier Bleu", "Carnet"));
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.NOVEMBER, 29, 21, 0, 0);
        now = c.getTimeInMillis();
    }

    @Test
    public void contraintesApresDeuxPoints() {
        ConversationState.Observation o = st.observe(
                "Je veux refaire l'interface de Nova : sombre, simple, sans trop de menus.", now);
        assertEquals(3, o.contraintesAjoutees.size());
        assertEquals("sombre", st.contraintes().get(0).texte);
        assertEquals("sans trop de menus", st.contraintes().get(2).texte);
        assertEquals("refaire l'interface de Nova", st.contraintes().get(0).sujet);
    }

    @Test
    public void questionMetaRepondueParLeCode() {
        st.observe("Je veux refaire l'interface de Nova : sombre, simple, sans trop de menus.", now);
        st.observe("Tu me proposes une palette de couleurs ?", now);
        st.observe("Et pour l'écran d'accueil ?", now);
        ConversationState.Observation o = st.observe("Rappelle-moi les contraintes que je t'ai données.", now);
        assertTrue(o.questionMeta);
        String r = st.reponseMeta(now);
        assertTrue(r, r.contains("sombre"));
        assertTrue(r, r.contains("simple"));
        assertTrue(r, r.contains("sans trop de menus"));
        assertFalse(r, r.toLowerCase().contains("tutoie"));
    }

    @Test
    public void autresFormesDeQuestionMeta() {
        for (String q : new String[]{"c'était quoi mes contraintes ?", "quelles contraintes as-tu oubliées ?",
                "qu'est-ce que je t'ai demandé ?", "rappelle moi mes consignes stp"}) {
            assertTrue(q, st.observe(q, now).questionMeta);
        }
        String r = st.reponseMeta(now);
        assertTrue(r, r.contains("aucune contrainte") || r.contains("Rien"));
    }

    @Test
    public void consigneSansProjetsCoupeLesNomsDeProjets() {
        ConversationState.Observation o = st.observe(
                "Ce soir ne me parle d'aucun de mes projets, j'ai besoin de souffler.", now);
        assertEquals(1, o.consignesAjoutees.size());
        assertEquals("mes projets", o.consignesAjoutees.get(0).sujet);
        assertTrue(st.violeSujet("Tu avances sur Nova ?", now));
        assertTrue(st.violeSujet("Et l'Atelier Bleu, ça donne quoi ?", now));
        assertTrue(st.violeSujet("Un nouveau projet en tête ?", now));
        assertFalse(st.violeSujet("Un bon film, ça te dirait ?", now));
        String out = st.applique("Repose-toi bien. Au fait, Nova avance ? Un film ce soir ?", now);
        assertEquals("Repose-toi bien. Un film ce soir ?", out);
        assertTrue(st.lignePrompt("Max", now).contains("ne pas parler de mes projets"));
    }

    @Test
    public void ceSoirExpireLeLendemainMatin() {
        st.observe("Ce soir ne me parle pas de mes projets.", now);
        assertTrue(st.violeSujet("Nova", now));
        long demain = now + 10 * 3600_000L;   // 7 h le lendemain
        assertFalse(st.violeSujet("Nova", demain));
    }

    @Test
    public void leveeExplicite() {
        st.observe("ne me parle plus de mes projets", now);
        ConversationState.Observation o = st.observe("bon, tu peux reparler de mes projets maintenant", now);
        assertEquals(1, o.consignesLevees.size());
        assertFalse(st.violeSujet("Nova", now));
        assertEquals("Ok, je peux de nouveau reparler de tes projets.", ConversationState.accuseLevee(o.consignesLevees));
    }

    @Test
    public void oublieCaLeveLaDerniere() {
        st.observe("ne me pose plus de questions", now);
        assertTrue(st.has(ConversationState.Type.SANS_QUESTION, now));
        st.observe("oublie ça", now);
        assertFalse(st.has(ConversationState.Type.SANS_QUESTION, now));
    }

    @Test
    public void sansQuestionEtCourt() {
        st.observe("Fais court et sans question stp", now);
        String out = st.applique("Une balade. Un bain chaud. Un film. Tu préfères quoi ?", now);
        assertEquals("Une balade. Un bain chaud.", out);
    }

    @Test
    public void pourCetteFoisNeDureQuUnTour() {
        st.observe("en une phrase pour cette fois : c'est quoi un trou noir ?", now);
        assertTrue(st.has(ConversationState.Type.COURT, now));
        st.finDeTour();
        assertFalse(st.has(ConversationState.Type.COURT, now));
    }

    @Test
    public void consigneEtChangementDeSujet() {
        st.observe("Ne me parle pas de la boutique ce soir", now);
        st.observe("Tu connais un bon film ?", now);
        assertTrue(st.violeSujet("Et la boutique, ça a été ?", now));
        String r = st.reponseMeta(now);
        assertTrue(r, r.contains("ne pas parler de la boutique"));
    }

    @Test
    public void rienAtrespecterRienDansLePrompt() {
        st.observe("Salut ça va ?", now);
        st.observe("Je suis crevé ce soir", now);
        assertEquals("", st.lignePrompt("Max", now));
        assertEquals("tout va bien.", st.applique("tout va bien.", now));
    }

    @Test
    public void phraseOrdinaireAvecPasDeNestPasUneContrainte() {
        st.observe("J'ai pas de nouvelles de mon frère", now);
        st.observe("Il n'y a pas de pain", now);
        assertTrue(st.contraintes().isEmpty());
    }

    @Test
    public void ilFautQueCeSoit() {
        st.observe("Pour le logo il faut que ce soit rond et lisible de loin", now);
        assertEquals(2, st.contraintes().size());
        assertEquals("rond", st.contraintes().get(0).texte);
    }

    @Test
    public void resetVideTout() {
        st.observe("Je veux refaire l'interface de Nova : sombre, simple.", now);
        st.observe("sans emoji", now);
        st.reset();
        assertEquals("", st.lignePrompt("Max", now));
    }
}
