package com.pegasuscorp.orbe.chatbot;

import android.content.Context;
import android.util.Log;

import com.pegasuscorp.orbe.llm.LocalLlmServer;
import com.pegasuscorp.orbe.memory.UserProfileStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Passe d'extraction du carnet (écran éteint, en charge — voir {@link CarnetWorker}) :
 * un appel au modèle par phrase candidate, vérification par {@link FaitVerif}, rangement,
 * doublons, contradictions, empreintes, puis résumé du jour. docs/plan-memoire-nothing.md, 1.3–1.4.
 */
public final class FaitExtracteur {

    private static final String TAG = "PegaseCarnet";
    /** Au-delà : doublon d'un fait existant (même entité), on met seulement sa date à jour. */
    static final float SEUIL_DOUBLON = 0.85f;
    static final float SEUIL_DOUBLON_MOTS = 0.8f;
    public static final int MAX_PAR_PASSE = 20;

    private FaitExtracteur() {}

    /** Résultat d'une phrase (une ligne JSON dans logcat, tag PegaseCarnet). */
    public static JSONObject extraireUne(Context ctx, String phrase, Fiches fiches, Carnet carnet,
            boolean ranger) throws Exception {
        String prenom = prenom(ctx, fiches);
        long t0 = System.currentTimeMillis();
        String brut = appel(ctx, FaitVerif.prompt(prenom, phrase), 60);
        String fait = FaitVerif.nettoie(brut);
        String raison = FaitVerif.verifie(fait, phrase, prenom, fiches);
        JSONObject r = new JSONObject().put("phrase", phrase).put("brut", brut)
                .put("ms", System.currentTimeMillis() - t0);
        String repli = FaitVerif.repli(raison, phrase, prenom);
        if (repli != null) {
            r.put("repli", raison);
            fait = repli;
            raison = null;
        }
        if (raison != null) return r.put("rejet", raison);
        String entite = FaitVerif.range(fait, phrase, prenom, fiches);
        r.put("fait", fait).put("entite", entite);
        if (!ranger || carnet == null) return r;
        for (Carnet.Fait old : carnet.faitsPour(entite)) {
            if (FaitVerif.ressemblance(old.texte, fait) >= SEUIL_DOUBLON_MOTS) {
                old.vu = Carnet.jour(System.currentTimeMillis());
                return r.put("doublon", old.id);
            }
        }
        Carnet.Fait f = carnet.ajouterFait(entite, fait, phrase, System.currentTimeMillis());
        for (Carnet.Fait old : carnet.faitsPour(entite)) {
            if (old != f && FaitVerif.contredit(f, old)) {
                f.remplace = old.id;
                r.put("remplace", old.id);
                break;
            }
        }
        return r.put("id", f.id);
    }

    /**
     * Une passe : jusqu'à {@code max} candidats, arrêt immédiat si {@code stop} devient vrai
     * (écran rallumé) — les candidats non traités sont remis en file.
     *
     * @return les lignes de résultat
     */
    public static JSONArray passe(Context ctx, int max, BooleanSupplier stop) {
        JSONArray out = new JSONArray();
        CarnetStore store = CarnetStore.of(ctx);
        Carnet carnet = store.get();
        ChatbotEngine bot = ChatbotStore.of(ctx).get();
        Fiches fiches = bot != null ? bot.fiches() : null;
        List<Carnet.Candidat> lot = carnet.prendreCandidats(Math.min(max, MAX_PAR_PASSE));
        if (!lot.isEmpty()) {
            LocalLlmServer server = LocalLlmServer.get(ctx);
            if (!server.isAvailable() || !server.ensureStarted(false)) {
                carnet.remettre(lot);
                Log.i(TAG, "modèle indisponible, passe reportée");
                return out;
            }
            for (int i = 0; i < lot.size(); i++) {
                if (stop != null && stop.getAsBoolean()) {
                    carnet.remettre(lot.subList(i, lot.size()));
                    Log.i(TAG, "passe interrompue (écran rallumé), " + (lot.size() - i) + " remis");
                    break;
                }
                Carnet.Candidat c = lot.get(i);
                try {
                    JSONObject r = extraireUne(ctx, c.phrase, fiches, carnet, true);
                    Log.i(TAG, "CARNET " + r);
                    out.put(r);
                } catch (Exception e) {
                    Log.w(TAG, "extraction : " + e.getMessage());
                    carnet.remettre(lot.subList(i, lot.size()));
                    break;
                }
            }
            store.save();
        }
        if (stop == null || !stop.getAsBoolean()) resumerJours(ctx, carnet, fiches, stop);
        store.save();
        if (stop == null || !stop.getAsBoolean()) calculerEmpreintes(ctx, store);
        return out;
    }

    /**
     * Empreintes des nouveaux faits (mpnet), après les appels au modèle. Doublons par le sens
     * (≥ {@link #SEUIL_DOUBLON}, même entité) : le plus récent est retiré, l'ancien rafraîchi.
     */
    static void calculerEmpreintes(Context ctx, CarnetStore store) {
        List<Carnet.Fait> todo = store.sansVecteur();
        if (todo.isEmpty()) return;
        try {
            // Le modèle de discussion peut rester en mémoire : on le coupe d'abord (RAM du téléphone).
            LocalLlmServer server = LocalLlmServer.get(ctx);
            if (!server.isRemoteActive()) server.stop();
            List<String> textes = new ArrayList<>();
            // Empreinte de SA phrase quand elle existe : l'habillage « Max a dit : « … » » des faits
            // de repli rapprochait toutes les phrases entre elles (banc réel 2026-11-30).
            for (Carnet.Fait f : todo) {
                textes.add(f.phraseSource != null && !f.phraseSource.trim().isEmpty() ? f.phraseSource : f.texte);
            }
            float[][] v = ChatbotStore.of(ctx).embedTexts(textes);
            Map<String, float[]> known = store.vecteurs();
            Carnet carnet = store.get();
            for (int i = 0; i < todo.size(); i++) {
                Carnet.Fait f = todo.get(i);
                Carnet.Fait dup = null;
                for (Carnet.Fait old : carnet.faitsPour(f.entite)) {
                    if (old == f) continue;
                    float[] ov = known.get(old.id);
                    if (ov != null && Rappel.dot(ov, v[i]) >= SEUIL_DOUBLON) { dup = old; break; }
                }
                if (dup != null) {
                    dup.vu = f.vu;
                    carnet.faits.remove(f);
                    Log.i(TAG, "doublon par le sens : « " + f.texte + " » ≈ « " + dup.texte + " »");
                    continue;
                }
                store.putVecteur(f.id, v[i]);
            }
            store.save();
            store.saveVecteurs();
        } catch (Exception e) {
            Log.w(TAG, "empreintes : " + e.getMessage());
        }
    }

    /** Résumé d'une phrase pour chaque jour passé qui n'en a pas (sujets construits par le code). */
    static void resumerJours(Context ctx, Carnet carnet, Fiches fiches, BooleanSupplier stop) {
        String today = Carnet.jour(System.currentTimeMillis());
        for (Carnet.Jour j : new ArrayList<>(carnet.jours)) {
            if (stop != null && stop.getAsBoolean()) return;
            if (!j.resume.isEmpty() || j.sujets.isEmpty() && j.phrases.isEmpty()) continue;
            // Aujourd'hui : seulement la nuit (après 22 h), la journée n'est pas finie.
            if (j.date.equals(today) && java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) < 22) continue;
            try {
                String prenom = prenom(ctx, fiches);
                String brut = appel(ctx, promptResume(prenom, j), 80);
                String res = FaitVerif.nettoie(brut);
                String raison = verifieNomsNombres(res, String.join(" ", j.sujets) + " " + String.join(" ", j.phrases), prenom, fiches);
                if (raison != null) {
                    // Repli sûr : la liste des sujets, écrite par le code.
                    res = resumeParLeCode(j);
                    Log.i(TAG, "résumé du " + j.date + " rejeté (" + raison + "), repli sur les sujets");
                }
                j.resume = res;
                Log.i(TAG, "JOUR " + new JSONObject().put("date", j.date).put("resume", res).put("brut", brut));
            } catch (Exception e) {
                Log.w(TAG, "résumé du jour : " + e.getMessage());
                return;
            }
        }
    }

    static String promptResume(String prenom, Carnet.Jour j) {
        StringBuilder sb = new StringBuilder("Sujets de la discussion du ").append(j.date).append(" avec ")
                .append(prenom).append(" : ").append(String.join(", ", j.sujets)).append(".\n");
        if (!j.phrases.isEmpty()) {
            sb.append("Quelques phrases de ").append(prenom).append(" ce jour-là :\n");
            for (String p : j.phrases) sb.append("- ").append(p).append('\n');
        }
        sb.append("Écris UNE phrase de résumé de cette journée, à la 3e personne, sans rien ajouter ")
                .append("qui ne soit pas écrit ci-dessus.");
        return sb.toString();
    }

    static String resumeParLeCode(Carnet.Jour j) {
        if (j.sujets.isEmpty()) return "";
        return "On a parlé de " + String.join(", ", j.sujets) + ".";
    }

    private static final Pattern NOMBRE = Pattern.compile("\\d+");
    private static final Pattern MOT = Pattern.compile("[\\p{L}][\\p{L}-]*|[.!?]");

    /** Résumé : seulement les noms propres et nombres (pas les mots pleins, il reformule). */
    static String verifieNomsNombres(String texte, String source, String prenom, Fiches fiches) {
        if (texte == null || texte.isEmpty()) return "vide";
        if (texte.split("\\s+").length > 40) return "trop long";
        String fs = FaitVerif.fold(source + " " + (prenom == null ? "" : prenom));
        if (fiches != null) for (Fiches.Entite e : fiches.entites) fs += " " + FaitVerif.fold(e.nom);
        Matcher n = NOMBRE.matcher(texte);
        while (n.find()) if (!fs.contains(n.group())) return "nombre absent : " + n.group();
        // Nom propre = mot à majuscule qui n'ouvre pas une phrase.
        Matcher m = MOT.matcher(texte);
        boolean debut = true;
        while (m.find()) {
            String g = m.group();
            if (g.matches("[.!?]")) { debut = true; continue; }
            boolean maj = Character.isUpperCase(g.codePointAt(0));
            if (maj && !debut) {
                String w = FaitVerif.fold(g);
                if (!fs.matches("(?s).*(^|[^a-z])" + Pattern.quote(w) + "([^a-z]|$).*")) return "nom absent : " + g;
            }
            debut = false;
        }
        return null;
    }

    private static String prenom(Context ctx, Fiches fiches) {
        String p = fiches != null ? fiches.prenom() : "";
        if (p.isEmpty()) p = UserProfileStore.getInstance(ctx).getUserName();
        return p;
    }

    /** Appel bloquant au modèle (slot des tâches de fond), température 0. */
    static String appel(Context ctx, String prompt, int maxTokens) throws Exception {
        LocalLlmServer server = LocalLlmServer.get(ctx);
        JSONObject body = new JSONObject()
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", prompt)))
                // Pas de température 0 : le mode glouton de LiteRT échoue (send_message code 12).
                // top_k = 1 donne déjà une sortie déterministe.
                .put("temperature", 0.1)
                .put("top_k", 1)
                .put("max_tokens", maxTokens)
                .put("id_slot", LocalLlmServer.BACKGROUND_SLOT)
                .put("cache_prompt", true)
                .put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));
        JSONObject r = server.chat(body, 90_000);
        return r.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "").trim();
    }
}
