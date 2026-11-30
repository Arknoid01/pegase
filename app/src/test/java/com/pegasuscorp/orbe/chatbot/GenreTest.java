package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.List;

/** Genre des entités des fiches (prénoms neutres : dépôt public). */
@RunWith(RobolectricTestRunner.class)
public class GenreTest {

    private static List<Fiches.Entite> ents() throws Exception {
        return new Fiches(new JSONObject("{\"moi\":{\"prenom\":\"Max\"},\"entites\":["
                + "{\"id\":\"pixel\",\"type\":\"animal\",\"nom\":\"Pixel\",\"alias\":[\"pixel\"],\"role\":\"ton chien\",\"genre\":\"m\"},"
                + "{\"id\":\"eva\",\"type\":\"personne\",\"nom\":\"Eva\",\"alias\":[\"eva\"],\"role\":\"ton amie\",\"genre\":\"f\"},"
                + "{\"id\":\"nova\",\"type\":\"projet\",\"nom\":\"Nova\",\"alias\":[\"nova\"]}]}")).entites;
    }

    @Test
    public void ligneDeGenre() throws Exception {
        assertEquals("[Pixel : un mâle (dis « il »). Eva : une femme (dis « elle »).]\n", Adresse.ligneGenre(ents()));
    }

    @Test
    public void phraseAuMauvaisGenreRetiree() throws Exception {
        assertEquals("Il a tenu bon ?", Adresse.sansMauvaisGenre("Ah non, Pixel est une vraie petite folle aujourd'hui ! Il a tenu bon ?", ents()));
        assertEquals("Raconte !", Adresse.sansMauvaisGenre("Eva est un vrai rayon de soleil. Raconte !", ents()));
        // Bon genre, ou entité non nommée dans la phrase : intact.
        String ok = "Pixel est un sacré coquin. Elle est passée hier ?";
        assertEquals(ok, Adresse.sansMauvaisGenre(ok, ents()));
        // Seule phrase : on garde (rien d'autre à dire).
        String seule = "Pixel est une vraie petite folle !";
        assertEquals(seule, Adresse.sansMauvaisGenre(seule, ents()));
    }
}
