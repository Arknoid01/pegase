package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.List;

/** Variantes de banque : pas de fait de fiche hors sujet (prénoms neutres : dépôt public). */
@RunWith(RobolectricTestRunner.class)
public class BanqueDosageTest {

    private static List<Fiches.Entite> pixel() throws Exception {
        Fiches f = new Fiches(new JSONObject("{\"moi\":{\"prenom\":\"Max\"},\"entites\":["
                + "{\"id\":\"pixel\",\"type\":\"animal\",\"nom\":\"Pixel\",\"alias\":[\"pixel\",\"mon chien\"],"
                + "\"role\":\"ton chien\",\"faits\":[\"Pixel déteste qu'on lui mette des gouttes dans les yeux\"]}]}"));
        return f.entites;
    }

    private static final List<String> VARIANTES = Arrays.asList(
            "Pixel ! Ton chien, celui qui déteste qu'on lui mette des gouttes dans les yeux x) Il va bien ?",
            "Raconte, qu'est-ce qu'il a encore fait ?");

    private static String key(String s) {
        return Normalizer.normalize(s).key;
    }

    @Test
    public void ecarteLeFaitHorsSujet() throws Exception {
        assertEquals(Arrays.asList(VARIANTES.get(1)),
                ChatbotEngine.sansFaitHorsSujet(VARIANTES, key("pixel a encore fait des siennes"), pixel()));
    }

    @Test
    public void gardeLeFaitSiLeMessageEnParleOuDemande() throws Exception {
        assertEquals(VARIANTES, ChatbotEngine.sansFaitHorsSujet(VARIANTES, key("je dois lui mettre des gouttes ce soir"), pixel()));
        assertEquals(VARIANTES, ChatbotEngine.sansFaitHorsSujet(VARIANTES, key("que peux tu me dire sur mon chien"), pixel()));
    }

    @Test
    public void neVideJamaisLaListe() throws Exception {
        List<String> seule = Arrays.asList(VARIANTES.get(0));
        assertEquals(seule, ChatbotEngine.sansFaitHorsSujet(seule, key("pixel a encore fait des siennes"), pixel()));
    }
}
