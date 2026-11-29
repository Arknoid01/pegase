package com.pegasuscorp.orbe.chatbot;

import android.content.Context;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Accès au carnet du téléphone ({@link Carnet}) et au cache de ses empreintes mpnet
 * ({@code files/chatbot-vectors-carnet.bin}, calculées pendant la passe d'extraction, jamais
 * pendant la discussion).
 */
public final class CarnetStore {

    private static final String TAG = "Carnet";
    private static CarnetStore instance;

    /** Banc (debug) : carnet séparé, pour ne pas mêler les essais aux vrais faits. */
    public static volatile boolean banc = false;

    private final Context app;
    private Carnet carnet;
    private File loadedFrom;
    private final Map<String, float[]> vecteurs = new HashMap<>();
    private boolean vecteursLus;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private CarnetStore(Context ctx) {
        app = ctx.getApplicationContext();
    }

    public static synchronized CarnetStore of(Context ctx) {
        if (instance == null) instance = new CarnetStore(ctx);
        return instance;
    }

    public File fichier() {
        return new File(ChatbotStore.dataDir(app), banc ? "carnet-banc.json" : "carnet.json");
    }

    private File fichierVecteurs() {
        return new File(app.getFilesDir(), banc ? "chatbot-vectors-carnet-banc.bin" : "chatbot-vectors-carnet.bin");
    }

    public synchronized Carnet get() {
        File f = fichier();
        if (carnet == null || !f.equals(loadedFrom)) {
            carnet = Carnet.load(f);
            loadedFrom = f;
            vecteurs.clear();
            vecteursLus = false;
        }
        return carnet;
    }

    public synchronized void save() {
        try {
            get().save(fichier());
        } catch (Exception e) {
            Log.w(TAG, "écriture du carnet impossible", e);
        }
    }

    /** Banc : carnet vidé (nouvelle session). */
    public synchronized void vider() {
        carnet = new Carnet();
        loadedFrom = fichier();
        vecteurs.clear();
        vecteursLus = true;
        save();
        fichierVecteurs().delete();
    }

    /**
     * Fin d'un tour de discussion : les phrases candidates du message vont en file d'attente
     * (sur un fil à part, ≈ 1 ms de calcul + une écriture).
     */
    public void noterMessage(String message, Fiches fiches, List<String> sujets) {
        if (message == null || message.trim().isEmpty() || message.trim().startsWith("[")) return;
        io.execute(() -> {
            try {
                Carnet c = get();
                long now = System.currentTimeMillis();
                int n = 0;
                for (CandidatFilter.Phrase p : CandidatFilter.candidats(message, fiches, c)) {
                    if (c.ajouterCandidat(p.texte, now, p.entites) != null) n++;
                }
                c.noterJour(now, sujets, phraseDuJour(message));
                save();
                if (n > 0) Log.i(TAG, n + " phrase(s) candidate(s) en attente (" + c.candidats.size() + ")");
            } catch (Exception e) {
                Log.w(TAG, "candidats : " + e.getMessage());
            }
        });
    }

    /** Une phrase qui raconte quelque chose (pas une question, pas un secret), pour le résumé du jour. */
    static String phraseDuJour(String message) {
        for (String raw : message.trim().split("(?<=[.!?…])\\s+|\\n+")) {
            String p = raw.trim();
            int mots = p.isEmpty() ? 0 : p.split("\\s+").length;
            if (mots < 5 || mots > 40) continue;
            if (com.pegasuscorp.orbe.memory.EphemeralMemoryFilter.isRequestOrQuestion(p)) continue;
            if (com.pegasuscorp.orbe.memory.EphemeralMemoryFilter.isSensitiveMemory(p)) continue;
            return p;
        }
        return null;
    }

    // ------------------------------------------------------------ empreintes

    public synchronized Map<String, float[]> vecteurs() {
        if (!vecteursLus) {
            vecteursLus = true;
            File f = fichierVecteurs();
            if (f.isFile()) {
                try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(f)))) {
                    int n = in.readInt();
                    for (int i = 0; i < n; i++) {
                        String id = in.readUTF();
                        int d = in.readInt();
                        float[] v = new float[d];
                        for (int k = 0; k < d; k++) v[k] = in.readFloat();
                        vecteurs.put(id, v);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "cache d'empreintes illisible, ignoré");
                    vecteurs.clear();
                }
            }
        }
        return vecteurs;
    }

    public synchronized void putVecteur(String id, float[] v) {
        vecteurs();
        vecteurs.put(id, v);
    }

    public synchronized void saveVecteurs() {
        Map<String, float[]> v = vecteurs();
        // Seulement les faits encore présents.
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Carnet.Fait f : get().faits) ids.add(f.id);
        v.keySet().retainAll(ids);
        File f = fichierVecteurs();
        File tmp = new File(f.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(v.size());
            for (Map.Entry<String, float[]> e : v.entrySet()) {
                out.writeUTF(e.getKey());
                out.writeInt(e.getValue().length);
                for (float x : e.getValue()) out.writeFloat(x);
            }
        } catch (Exception e) {
            Log.w(TAG, "écriture des empreintes impossible", e);
            return;
        }
        if (!tmp.renameTo(f)) Log.w(TAG, "renommage des empreintes impossible");
    }

    /** Empreintes à calculer : faits actifs sans vecteur. */
    public synchronized List<Carnet.Fait> sansVecteur() {
        List<Carnet.Fait> out = new java.util.ArrayList<>();
        Map<String, float[]> v = vecteurs();
        for (Carnet.Fait f : get().faitsActifs()) if (!v.containsKey(f.id)) out.add(f);
        return out;
    }
}
