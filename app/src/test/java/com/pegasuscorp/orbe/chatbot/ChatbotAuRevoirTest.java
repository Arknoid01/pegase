package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Random;

/** « Bon je vais me coucher » → une formule de nuit, jamais « Bonne soirée » (banc 2026-11-29). */
@RunWith(RobolectricTestRunner.class)
public class ChatbotAuRevoirTest {

    private static ChatbotEngine engine(int seed) throws Exception {
        String rules = new String(Files.readAllBytes(new File("src/main/assets/chatbot/rules.json").toPath()),
                StandardCharsets.UTF_8);
        Fiches f = new Fiches(new JSONObject("{\"moi\":{\"prenom\":\"Max\"},\"entites\":[]}"));
        return new ChatbotEngine(new JSONObject(rules), new JSONObject("{\"entries\":[]}"), f,
                texts -> new float[texts.size()][4], true, new Random(seed));
    }

    @Test
    public void coucherDonneBonneNuit() throws Exception {
        for (int seed = 0; seed < 12; seed++) {
            for (String msg : new String[]{"Bon je vais me coucher", "bonne nuit", "allez je vais dormir"}) {
                ChatbotEngine.Decision d = engine(seed).decide(msg);
                assertEquals(msg, "regle:au_revoir_nuit", d.source);
                String r = d.reply.toLowerCase();
                assertTrue(r, r.contains("nuit") || r.contains("dors"));
            }
        }
    }

    @Test
    public void aPlusResteAuRevoir() throws Exception {
        ChatbotEngine.Decision d = engine(1).decide("à plus");
        assertEquals("regle:au_revoir", d.source);
    }
}
