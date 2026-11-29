package com.pegasuscorp.orbe.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class PremissesTest {

    private static JSONObject moi() throws Exception {
        return new JSONObject().put("prenom", "Max").put("telephone", "un Nothing Phone (1)");
    }

    @Test
    public void reproche() {
        assertTrue(Premisses.reproche("Super, encore une réponse à côté de la plaque 🙄"));
        assertTrue(Premisses.reproche("t'as rien compris"));
        assertTrue(Premisses.reproche("c'est pas ce que je t'ai demandé"));
        assertFalse(Premisses.reproche("Je vais au resto ce soir"));
        assertFalse(Premisses.reproche("la plaque de cuisson est cassée"));
    }

    @Test
    public void faussePremisseTelephone() throws Exception {
        String l = Premisses.faussePremisse(
                "Mon téléphone c'est un iPhone 15 Pro et il chauffe beaucoup en ce moment", moi());
        assertNotNull(l);
        assertTrue(l, l.contains("Nothing Phone (1)"));
        assertTrue(l, l.contains("iphone 15 pro"));
    }

    @Test
    public void pasDeFaussePremisse() throws Exception {
        assertNull(Premisses.faussePremisse("Mon téléphone est un Nothing, il chauffe", moi()));
        assertNull(Premisses.faussePremisse("Mon tel est en charge", moi()));
        assertNull(Premisses.faussePremisse("Mon téléphone chauffe beaucoup", moi()));
        assertNull(Premisses.faussePremisse("Ma voiture c'est une Clio", moi()));   // pas dans la fiche
        assertNull(Premisses.faussePremisse("mon téléphone c'est un iPhone", new JSONObject()));
    }

    /** Fiche du tél sans « telephone » (banc 2026-11-29) : la marque de l'appareil suffit. */
    @Test
    public void ficheSansTelephoneUtiliseLAppareil() throws Exception {
        JSONObject sans = new JSONObject().put("prenom", "Max");
        JSONObject m = Premisses.avecAppareil(sans, "Nothing", "A063");
        assertTrue(m.optString("telephone"), m.optString("telephone").equals("un Nothing (A063)"));
        assertFalse(sans.has("telephone"));                       // copie, fiche intacte
        assertNotNull(Premisses.faussePremisse(
                "Mon téléphone c'est un iPhone 15 Pro et il chauffe beaucoup en ce moment", m));
        assertNull(Premisses.faussePremisse("Mon téléphone c'est un Nothing et il chauffe", m));
        // La fiche fait foi quand elle a la clé.
        assertTrue(Premisses.avecAppareil(moi(), "Google", "Pixel 9").optString("telephone").contains("Nothing"));
        assertTrue(Premisses.avecAppareil(sans, "Google", "Google Pixel 9").optString("telephone").equals("un Google Pixel 9"));
        assertFalse(Premisses.avecAppareil(sans, null, null).has("telephone"));
    }

    /** Banc 2026-11-29 : excuses de l'E2B et du PC, remplacées par celle du code. */
    @Test
    public void excuseDuCode() {
        java.util.Random r = new java.util.Random(1);
        String e2b = Premisses.avecExcuse("Je vois que ma réponse a manqué de finesse, je vais rectifier ça.", r);
        assertTrue(e2b, e2b.endsWith("Tu me redis ce que tu voulais ?"));
        assertFalse(e2b.contains("finesse"));
        String pc = Premisses.avecExcuse("Oups, désolé, j'ai répondu à côté ! Bon appétit et profite bien du resto !", r);
        assertTrue(pc, pc.endsWith("Bon appétit et profite bien du resto !"));
        assertFalse(pc.toLowerCase().indexOf("désolé") != pc.toLowerCase().lastIndexOf("désolé"));
        boolean connue = false;
        for (String x : Premisses.EXCUSES) if (pc.startsWith(x)) connue = true;
        assertTrue(connue);
        // Contenu qui ressemble à une excuse sans en être une : gardé.
        assertTrue(Premisses.sansExcuse("Le resto juste à côté est top. Le karaté aussi.").contains("à côté est top"));
        assertTrue(Premisses.sansExcuse("Le karaté aussi.").contains("karaté"));
    }

    @Test
    public void ligneReprocheCiteLeMessageDAvant() {
        String l = Premisses.ligneReproche("Je vais au resto ce soir");
        assertTrue(l, l.contains("Je vais au resto ce soir") && l.contains("DÉJÀ excusé"));
        assertTrue(Premisses.ligneReproche(null).contains("maintenant"));
    }

    /** Banc 2026-11-29 : l'E2B ignorait la consigne ; la remarque est écrite par le code. */
    @Test
    public void remarqueDuCode() throws Exception {
        Premisses.Premisse p = Premisses.detecte(
                "Mon téléphone c'est un iPhone 15 Pro et il chauffe beaucoup en ce moment", moi());
        assertNotNull(p);
        assertTrue(p.remarque(), p.remarque().equals(
                "Tiens, je croyais que ton téléphone était un Nothing Phone (1), pas un iPhone 15 Pro ?"));
        String e2b = Premisses.avecRemarque("Un iPhone 15 Pro qui chauffe, c'est classique. Tu as essayé de le laisser refroidir ?", p);
        assertTrue(e2b, e2b.equals(p.remarque() + " Tu as essayé de le laisser refroidir ?"));
        String qwen = Premisses.avecRemarque("Oh, tu as encore oublié qu'on t'a signalé que tu as un Nothing Phone (1) et non un "
                + "i Phone 15 Pro ? Une chauffe peut venir d'une appli en fond.", p);
        assertTrue(qwen, qwen.equals(p.remarque() + " Une chauffe peut venir d'une appli en fond."));
        String pc = Premisses.avecRemarque("Tiens, je te croyais sur ton Nothing Phone (1) ! Ferme les applis en fond.", p);
        assertTrue(pc, pc.equals(p.remarque() + " Ferme les applis en fond."));
        assertNull(Premisses.avecRemarque(null, null));
    }
}
