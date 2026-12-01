package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Random;

/**
 * Entrée de banque qui parle d'Orbe lui-même (« je veux t'améliorer ») : seulement si le
 * message s'adresse à lui (journal 2026-11-30 : « c'est une tour, mon but c'est de
 * l'améliorer » → « Merci de prendre soin de moi »).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
public class ChatbotAdresseOrbeTest {

    private static ChatbotEngine moteur() throws Exception {
        JSONObject rules = new JSONObject("{\"intents\":[]}");
        JSONObject bank = new JSONObject("{\"entries\":[{\"id\":\"pegase_ameliorer\",\"theme\":\"orbe\","
                + "\"geste\":\"relancer\",\"direct\":false,\"entites\":[\"orbe\"],"
                + "\"questions\":[\"je veux t'améliorer\",\"je travaille sur toi\"],"
                + "\"responses\":[\"Merci de prendre soin de moi. On commence par quoi ?\"]}]}");
        Fiches f = new Fiches(new JSONObject("{\"moi\":{\"prenom\":\"Ana\"},\"entites\":[{\"id\":\"orbe\","
                + "\"type\":\"projet\",\"nom\":\"Orbe\",\"alias\":[\"orbe\"],\"role\":\"l'assistant, donc moi\","
                + "\"faits\":[]}]}"));
        // Encodeur factice : tout se ressemble (le pire cas, comme le 0,70 du journal).
        ChatbotEngine e = new ChatbotEngine(rules, bank, f, texts -> {
            float[][] v = new float[texts.size()][];
            for (int i = 0; i < v.length; i++) v[i] = new float[]{1f, 0f};
            return v;
        }, true, new Random(1));
        e.loadVectors(null);
        return e;
    }

    @Test
    public void saTour_pasLaBanqueDOrbe() throws Exception {
        ChatbotEngine.Decision d = moteur().decide("c'est une tour du coup mon but c'est de l'améliorer au fur et à mesure");
        assertNotEquals("banque:pegase_ameliorer", d.source);
    }

    @Test
    public void sAdresseAOrbe_banqueGardee() throws Exception {
        ChatbotEngine e = moteur();
        assertEquals("banque:pegase_ameliorer", e.decide("je veux t'améliorer").source);
        assertEquals("banque:pegase_ameliorer", e.decide("je travaille sur toi ce soir").source);
        assertEquals("banque:pegase_ameliorer", e.decide("Orbe, on va améliorer ça").source);
    }

    @Test
    public void adresse_motifs() {
        assertEquals(true, ChatbotEngine.S_ADRESSE_A_ORBE.matcher("faut que t'progresses").find());
        assertEquals(true, ChatbotEngine.S_ADRESSE_A_ORBE.matcher("je veux te booster").find());
        assertEquals(false, ChatbotEngine.S_ADRESSE_A_ORBE.matcher("a t il fini sa tour").find());
        assertEquals(false, ChatbotEngine.S_ADRESSE_A_ORBE.matcher("c'est une tour toute neuve").find());
    }
}
