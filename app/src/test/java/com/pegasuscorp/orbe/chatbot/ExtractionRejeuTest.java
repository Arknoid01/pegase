package com.pegasuscorp.orbe.chatbot;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/**
 * Rejoue des sorties déjà capturées par tools/banc_extraction.py (champ « brut ») dans le filtre et
 * la vérification actuels, sans téléphone. Ne tourne que si REJEU_JSON, REJEU_OUT et REJEU_FICHES
 * sont donnés (données perso hors dépôt). Puis : banc_extraction.py --relire $REJEU_OUT.
 */
@RunWith(RobolectricTestRunner.class)
public class ExtractionRejeuTest {

    @Test
    public void rejoue() throws Exception {
        String in = System.getenv("REJEU_JSON"), out = System.getenv("REJEU_OUT"), fi = System.getenv("REJEU_FICHES");
        Assume.assumeTrue(in != null && out != null && fi != null);
        Fiches fiches = new Fiches(new JSONObject(new String(Files.readAllBytes(Paths.get(fi)), StandardCharsets.UTF_8)));
        String prenom = fiches.prenom();
        JSONArray rows = new JSONArray(new String(Files.readAllBytes(Paths.get(in)), StandardCharsets.UTF_8));
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            String phrase = r.optString("phrase");
            String brut = r.optString("brut");
            r.remove("fait");
            r.remove("rejet");
            r.remove("entite");
            List<CandidatFilter.Phrase> cands = CandidatFilter.candidats(phrase, fiches, null);
            if (cands.isEmpty()) {
                r.put("rejet", "filtre");
                continue;
            }
            String verifiee = cands.get(0).texte;
            String fait = FaitVerif.nettoie(brut);
            String raison = brut.isEmpty() ? "pas de sortie capturée" : FaitVerif.verifie(fait, verifiee, prenom, fiches);
            String repli = FaitVerif.repli(raison, verifiee, prenom);
            if (repli != null) { fait = repli; raison = null; }
            if (raison != null) r.put("rejet", raison);
            else r.put("fait", fait).put("entite", FaitVerif.range(fait, verifiee, prenom, fiches));
        }
        Files.write(Paths.get(out), rows.toString(1).getBytes(StandardCharsets.UTF_8));
    }
}
