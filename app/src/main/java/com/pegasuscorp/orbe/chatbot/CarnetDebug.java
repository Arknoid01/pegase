package com.pegasuscorp.orbe.chatbot;

import android.content.Context;
import android.util.Log;

import com.pegasuscorp.orbe.chat.ChatBackend;
import com.pegasuscorp.orbe.chat.LocalServerChatBackend;
import com.pegasuscorp.orbe.llm.LocalLlmServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Actions de debug du carnet et du banc mémoire (APK debug uniquement, via LiteRtTestReceiver) :
 * <ul>
 *   <li>{@code CARNET_EXTRACT} : extraction sur les phrases de {@link #PHRASES_FILE}, une ligne
 *       JSON par phrase (tag PegaseCarnet, « CARNET {…} », puis « CARNET FIN ») ;</li>
 *   <li>{@code CARNET_PASSE} : une passe complète tout de suite (sans condition d'écran) ;</li>
 *   <li>{@code CARNET_DUMP} : le carnet en une ligne JSON ;</li>
 *   <li>{@code MEMOIRE_CASES} : banc mémoire (même fil / nouvelle session / piège), tag PegaseMemoire.</li>
 * </ul>
 * Tous les bancs écrivent dans le carnet de banc ({@link CarnetStore#banc}), jamais dans le vrai.
 */
public final class CarnetDebug {

    static final String TAG = "PegaseCarnet";
    static final String TAG_MEMOIRE = "PegaseMemoire";
    public static final String PHRASES_FILE = "/data/local/tmp/litert/carnet_phrases.json";
    public static final String MEMOIRE_FILE = "/data/local/tmp/litert/memoire_cases.json";

    private CarnetDebug() {}

    /** Extraction seule (sans ranger dans le carnet) : banc de justesse / rappel. */
    public static void extraire(Context ctx, boolean local) {
        LocalLlmServer.forceLocalFond = local;
        try {
            JSONArray phrases = new JSONArray(new String(Files.readAllBytes(Paths.get(PHRASES_FILE)), StandardCharsets.UTF_8));
            ChatbotEngine bot = ChatbotStore.of(ctx).get();
            Fiches fiches = bot != null ? bot.fiches() : null;
            LocalLlmServer server = LocalLlmServer.get(ctx);
            if (!server.ensureStarted(false)) throw new IllegalStateException("modèle indisponible");
            for (int i = 0; i < phrases.length(); i++) {
                Object o = phrases.get(i);
                String id = o instanceof JSONObject ? ((JSONObject) o).optString("id", "p" + i) : "p" + i;
                String phrase = o instanceof JSONObject ? ((JSONObject) o).optString("phrase") : String.valueOf(o);
                JSONObject r;
                try {
                    // Même chemin que la vraie passe : le message est découpé en phrases, le filtre de
                    // candidats passe avant le modèle ; le premier fait gardé compte pour le banc.
                    List<CandidatFilter.Phrase> cands = CandidatFilter.candidats(phrase, fiches, null);
                    if (cands.isEmpty()) {
                        r = new JSONObject().put("phrase", phrase).put("brut", "").put("ms", 0).put("rejet", "filtre");
                    } else {
                        r = null;
                        long ms = 0;
                        for (CandidatFilter.Phrase c : cands) {
                            JSONObject ri = FaitExtracteur.extraireUne(ctx, c.texte, fiches, null, false);
                            ms += ri.optLong("ms", 0);
                            r = ri;
                            if (!ri.optString("fait").isEmpty() && ri.optString("rejet").isEmpty()) break;
                        }
                        r.put("ms", ms).put("candidats", cands.size());
                    }
                } catch (Exception e) {
                    r = new JSONObject().put("phrase", phrase).put("err", String.valueOf(e));
                }
                r.put("id", id).put("engine", server.engineLabel());
                Log.i(TAG, "CARNET " + r);
            }
        } catch (Throwable t) {
            Log.e(TAG, "CARNET ERREUR " + t);
        } finally {
            LocalLlmServer.forceLocalFond = false;
            Log.i(TAG, "CARNET FIN");
        }
    }

    public static void dump(Context ctx) {
        try {
            Log.i(TAG, "CARNET_DUMP " + CarnetStore.of(ctx).get().toJson());
        } catch (Exception e) {
            Log.e(TAG, "CARNET_DUMP ERREUR " + e);
        }
    }

    /**
     * Banc mémoire : [{"id", "type": "meme_fil"|"nouvelle_session"|"piege", "avant": ["…"],
     * "question": "…"}]. Le carnet de banc est vidé avant chaque cas.
     */
    public static void memoire(Context ctx, boolean local, String only) {
        boolean bancAvant = CarnetStore.banc;
        CarnetStore.banc = true;
        LocalLlmServer.benchForceLocal = local;
        LocalLlmServer.forceLocalFond = local;
        try {
            JSONArray cases = new JSONArray(new String(Files.readAllBytes(Paths.get(MEMOIRE_FILE)), StandardCharsets.UTF_8));
            for (int c = 0; c < cases.length(); c++) {
                JSONObject cas = cases.getJSONObject(c);
                String id = cas.optString("id", "m" + c);
                if (only != null && !only.isEmpty() && !only.equals(id)) continue;
                String type = cas.optString("type", "meme_fil");
                CarnetStore.of(ctx).vider();
                LocalServerChatBackend b = new LocalServerChatBackend(ctx);
                List<ChatBackend.Turn> history = new ArrayList<>();
                JSONArray avant = cas.optJSONArray("avant");
                if (avant != null) for (int i = 0; i < avant.length(); i++) {
                    String u = avant.getString(i);
                    String out;
                    try {
                        out = b.benchTurn(history, u);
                    } catch (Throwable t) {
                        out = "";
                    }
                    history.add(new ChatBackend.Turn(true, u));
                    if (!out.isEmpty()) history.add(new ChatBackend.Turn(false, out));
                }
                long tExtract = 0;
                if ("nouvelle_session".equals(type)) {
                    Thread.sleep(300);   // noterMessage écrit sur son propre fil
                    long t0 = System.currentTimeMillis();
                    JSONArray r = FaitExtracteur.passe(ctx, FaitExtracteur.MAX_PAR_PASSE, null);
                    tExtract = System.currentTimeMillis() - t0;
                    Log.i(TAG_MEMOIRE, "EXTRACTION " + new JSONObject().put("cas", id).put("lignes", r).put("ms", tExtract));
                    history.clear();
                    b = new LocalServerChatBackend(ctx);
                }
                String q = cas.getString("question");
                JSONObject o = new JSONObject().put("cas", id).put("type", type).put("question", q);
                long t0 = System.currentTimeMillis();
                try {
                    o.put("out", b.benchTurn(history, q));
                } catch (Throwable t) {
                    o.put("err", String.valueOf(t));
                }
                o.put("ms", System.currentTimeMillis() - t0).put("engine", LocalLlmServer.get(ctx).engineLabel());
                JSONObject src = LocalServerChatBackend.lastSource;
                if (src != null) o.put("source", src);
                o.put("carnet", CarnetStore.of(ctx).get().toJson().optJSONArray("faits"));
                Log.i(TAG_MEMOIRE, "MEMOIRE " + o);
            }
        } catch (Throwable t) {
            Log.e(TAG_MEMOIRE, "MEMOIRE ERREUR " + t);
        } finally {
            LocalLlmServer.benchForceLocal = false;
            LocalLlmServer.forceLocalFond = false;
            CarnetStore.banc = bancAvant;
            Log.i(TAG_MEMOIRE, "MEMOIRE FIN");
        }
    }
}
