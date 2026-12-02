package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/** Sens lu de travers par l'E2B (banc réel local 2026-12-01). */
public class SensTest {

    @Test
    public void litote() {
        assertTrue(Sens.ligneLitote("Fait pas chaud ce matin").contains("il fait froid"));
        assertTrue(Sens.ligneLitote("il fait pas très froid aujourd'hui").contains("doux"));
        assertTrue(Sens.ligneLitote("Ha c'est pas si mal 😂").contains("compliment"));
        assertEquals("", Sens.ligneLitote("ça fait pas mal du tout la piqûre"));
        assertEquals("", Sens.ligneLitote("j'ai pas mal travaillé aujourd'hui"));
        assertEquals("", Sens.ligneLitote("il fait chaud"));
    }

    @Test
    public void enigme() {
        String l = Sens.ligneEnigme("Un fermier a 17 moutons, tous sauf 9 s'enfuient. Combien en reste-t-il ?");
        assertTrue(l, l.contains("exactement 9"));
        assertTrue(Sens.ligneEnigme("Toutes les poules sauf neuf meurent").contains("neuf"));
        assertEquals("", Sens.ligneEnigme("J'ai 17 moutons et 9 s'enfuient"));
        assertEquals("", Sens.ligneEnigme("tout est prêt sauf la sauce"));
    }

    @Test
    public void blague() {
        String avant = "Ok on va travailler ton humour je crois 😭 faisons un autre essai,raconte moi une histoire hilarante";
        assertTrue(Sens.ligneBlague("Ha c'est pas si mal 😂", avant).contains("blague"));
        assertTrue(Sens.ligneBlague("mdr", "raconte une blague").contains("blague"));
        assertEquals("", Sens.ligneBlague("c'est nul 😂", "raconte une blague"));
        assertEquals("", Sens.ligneBlague("Ha c'est pas si mal 😂", "je teste le nouveau modèle"));
        assertEquals("", Sens.ligneBlague("pas mal", null));
    }

    @Test
    public void renvoiEn() {
        String l = Sens.ligneRenvoiEn("On n'en n'a déjà vu ?",
                Arrays.asList("Que peut tu me dire sur les trous noirs ?", "Ce phénomène me fascine 😂"));
        assertTrue(l, l.contains("les trous noirs"));
        assertTrue(l, l.contains("« On a déjà vu les trous noirs ? »"));
        assertEquals("tu penses quoi la photosynthese ?", Sens.enClair("tu en penses quoi ?", "la photosynthese"));
        assertTrue(Sens.ligneRenvoiEn("tu en penses quoi ?", Collections.singletonList("ma journée"))
                .contains("juste avant"));
        assertEquals("", Sens.ligneRenvoiEn("on en a parlé avec mon frère hier soir au téléphone longtemps",
                Collections.<String>emptyList()));
        assertEquals("", Sens.ligneRenvoiEn("coucou", Collections.<String>emptyList()));
    }

    @Test
    public void sujet() {
        assertEquals("les trous noirs", Sens.sujet(Collections.singletonList("Que peux-tu me dire sur les trous noirs ?")));
        assertEquals("la photosynthese", Sens.sujet(Collections.singletonList("Explique-moi la photosynthèse")));
    }

    @Test
    public void lignes() {
        assertEquals("", Sens.lignes("coucou x)", null, null));
        assertEquals("", Sens.lignes("", "x", null));
    }
}
