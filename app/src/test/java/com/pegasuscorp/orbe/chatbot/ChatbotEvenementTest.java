package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Random;

/**
 * Événement raconté sur une entité (banc 2026-11-29 : « Rex a encore volé une chaussette » →
 * « Rex ! Ton chien… il va bien ? »). Noms neutres : dépôt public.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
public class ChatbotEvenementTest {

    private static ChatbotEngine moteur() throws Exception {
        JSONObject rules = new JSONObject("{\"intents\":[]}");
        JSONObject bank = new JSONObject("{\"entries\":[{\"id\":\"rex\",\"theme\":\"proches\",\"geste\":\"rappeler\","
                + "\"direct\":false,\"entites\":[\"rex\"],"
                + "\"questions\":[\"Rex a fait une bêtise\",\"j'ai promené Rex\",\"Rex a encore fait des bêtises\"],"
                + "\"responses\":[\"Rex ! Ton chien. Il va bien ?\"]}]}");
        Fiches f = new Fiches(new JSONObject("{\"moi\":{\"prenom\":\"Ana\"},\"entites\":[{\"id\":\"rex\","
                + "\"type\":\"animal\",\"nom\":\"Rex\",\"genre\":\"m\",\"role\":\"ton chien\",\"faits\":[]}]}"));
        // Encodeur factice : tout ce qui parle de Rex ressemble à l'entrée.
        ChatbotEngine e = new ChatbotEngine(rules, bank, f, texts -> {
            float[][] v = new float[texts.size()][];
            for (int i = 0; i < v.length; i++) {
                v[i] = texts.get(i).toLowerCase().contains("rex") ? new float[]{1f, 0f} : new float[]{0f, 1f};
            }
            return v;
        }, true, new Random(1));
        e.loadVectors(null);
        return e;
    }

    @Test
    public void evenementNeuf_reponseLibre() throws Exception {
        ChatbotEngine.Decision d = moteur().decide("Rex a encore volé une chaussette 😂");
        assertEquals("faible", d.zone);
        assertTrue(d.evenement);
        assertFalse(d.facts.isEmpty());          // les faits de la fiche restent fournis
    }

    @Test
    public void formulationConnue_banqueGardee() throws Exception {
        ChatbotEngine.Decision d = moteur().decide("Rex a encore fait des bêtises");
        assertEquals("moyenne", d.zone);
        assertFalse(d.evenement);
    }
}
