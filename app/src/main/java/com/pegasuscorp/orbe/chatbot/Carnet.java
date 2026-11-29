package com.pegasuscorp.orbe.chatbot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Carnet : ce qu'Orbe apprend tout seul, séparé des fiches (que le PC pousse et écrase).
 * Fichier {@code files/chatbot/carnet.json} (données perso, hors dépôt). Voir
 * docs/plan-memoire-nothing.md, étape 1.
 *
 * <pre>
 * { "candidats": [{id, date, phrase, entites[]}],
 *   "faits":     [{id, entite, texte, date, phrase_source, etat: propose|valide|refuse, remplace, vu}],
 *   "jours":     [{date, resume, sujets[]}],
 *   "refus":     ["texte normalisé"] }
 * </pre>
 */
public final class Carnet {

    public static final int MAX_CANDIDATS = 40;
    public static final int MAX_FAITS = 400;
    public static final int MAX_JOURS = 60;

    public static final class Candidat {
        public final String id, date, phrase;
        public final List<String> entites;

        Candidat(String id, String date, String phrase, List<String> entites) {
            this.id = id;
            this.date = date;
            this.phrase = phrase;
            this.entites = entites;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("date", date).put("phrase", phrase)
                    .put("entites", new JSONArray(entites));
        }
    }

    public static final class Fait {
        public final String id;
        public String entite, texte, date, phraseSource, etat, remplace;
        /** Dernière fois que le fait a été redit (date AAAA-MM-JJ). */
        public String vu;

        public Fait(String id, String entite, String texte, String date, String phraseSource) {
            this.id = id;
            this.entite = entite;
            this.texte = texte;
            this.date = date;
            this.phraseSource = phraseSource;
            this.etat = "propose";
            this.remplace = "";
            this.vu = date;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("entite", entite).put("texte", texte)
                    .put("date", date).put("phrase_source", phraseSource).put("etat", etat)
                    .put("remplace", remplace).put("vu", vu);
        }

        static Fait from(JSONObject o) {
            Fait f = new Fait(o.optString("id"), o.optString("entite"), o.optString("texte"),
                    o.optString("date"), o.optString("phrase_source"));
            f.etat = o.optString("etat", "propose");
            f.remplace = o.optString("remplace", "");
            f.vu = o.optString("vu", f.date);
            return f;
        }
    }

    public static final class Jour {
        public final String date;
        public String resume;
        /** Sujets du jour, construits par le code (entités citées, thèmes de banque servis). */
        public final List<String> sujets;
        /** Quelques phrases dites ce jour-là (6 au plus), matière du résumé. */
        public final List<String> phrases;

        public Jour(String date, String resume, List<String> sujets) {
            this(date, resume, sujets, new ArrayList<>());
        }

        public Jour(String date, String resume, List<String> sujets, List<String> phrases) {
            this.date = date;
            this.resume = resume == null ? "" : resume;
            this.sujets = sujets == null ? new ArrayList<>() : new ArrayList<>(sujets);
            this.phrases = phrases == null ? new ArrayList<>() : new ArrayList<>(phrases);
        }
    }

    public static final int MAX_PHRASES_JOUR = 6;
    public static final int MAX_SUJETS_JOUR = 12;

    /** Note les sujets et une phrase du jour (pour le résumé de la nuit). */
    public synchronized Jour noterJour(long now, List<String> sujets, String phrase) {
        String d = jour(now);
        Jour j = jour(d);
        if (j == null) {
            j = new Jour(d, "", new ArrayList<>());
            jours.add(j);
            while (jours.size() > MAX_JOURS) jours.remove(0);
        }
        if (sujets != null) for (String s : sujets) {
            if (s != null && !s.isEmpty() && !j.sujets.contains(s)) j.sujets.add(s);
        }
        while (j.sujets.size() > MAX_SUJETS_JOUR) j.sujets.remove(0);
        if (phrase != null && !phrase.trim().isEmpty() && !j.phrases.contains(phrase.trim())) {
            j.phrases.add(phrase.trim());
            while (j.phrases.size() > MAX_PHRASES_JOUR) j.phrases.remove(0);
        }
        return j;
    }

    public final List<Candidat> candidats = new ArrayList<>();
    public final List<Fait> faits = new ArrayList<>();
    public final List<Jour> jours = new ArrayList<>();
    public final Set<String> refus = new HashSet<>();

    public Carnet() {}

    public static Carnet fromJson(JSONObject o) {
        Carnet c = new Carnet();
        if (o == null) return c;
        JSONArray a = o.optJSONArray("candidats");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            c.candidats.add(new Candidat(x.optString("id"), x.optString("date"), x.optString("phrase"),
                    Fiches.strings(x.optJSONArray("entites"))));
        }
        a = o.optJSONArray("faits");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x != null) c.faits.add(Fait.from(x));
        }
        a = o.optJSONArray("jours");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x != null) c.jours.add(new Jour(x.optString("date"), x.optString("resume"),
                    Fiches.strings(x.optJSONArray("sujets")), Fiches.strings(x.optJSONArray("phrases"))));
        }
        c.refus.addAll(Fiches.strings(o.optJSONArray("refus")));
        return c;
    }

    public JSONObject toJson() throws Exception {
        JSONArray ca = new JSONArray();
        for (Candidat x : candidats) ca.put(x.json());
        JSONArray fa = new JSONArray();
        for (Fait x : faits) fa.put(x.json());
        JSONArray ja = new JSONArray();
        for (Jour j : jours) ja.put(new JSONObject().put("date", j.date).put("resume", j.resume)
                .put("sujets", new JSONArray(j.sujets)).put("phrases", new JSONArray(j.phrases)));
        return new JSONObject().put("candidats", ca).put("faits", fa).put("jours", ja)
                .put("refus", new JSONArray(new ArrayList<>(refus)));
    }

    // ------------------------------------------------------------------ fichier

    public static Carnet load(File f) {
        try {
            if (f == null || !f.isFile()) return new Carnet();
            return fromJson(new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // Fichier abîmé : on repart de la copie du jour plutôt que d'écraser.
            File bak = new File(f.getPath() + ".bak");
            try {
                if (bak.isFile()) return fromJson(new JSONObject(
                        new String(Files.readAllBytes(bak.toPath()), StandardCharsets.UTF_8)));
            } catch (Exception ignored) {
            }
            return new Carnet();
        }
    }

    /** Écriture atomique (temporaire puis renommage) ; copie {@code .bak} une fois par jour. */
    public synchronized void save(File f) throws Exception {
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        File bak = new File(f.getPath() + ".bak");
        if (f.isFile() && (!bak.isFile() || !jour(bak.lastModified()).equals(jour(System.currentTimeMillis())))) {
            Files.copy(f.toPath(), bak.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(toJson().toString(1).getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static String jour(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(ms));
    }

    // ------------------------------------------------------------------ opérations

    /** Clé de comparaison : minuscules, sans accents ni ponctuation. */
    public static String cle(String s) {
        if (s == null) return "";
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''))
                .replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** Déjà vu (candidat en attente, fait, refus) ? */
    public synchronized boolean connait(String phraseOuFait) {
        String k = cle(phraseOuFait);
        if (k.isEmpty()) return true;
        if (refus.contains(k)) return true;
        for (Candidat c : candidats) if (cle(c.phrase).equals(k)) return true;
        for (Fait f : faits) if (cle(f.texte).equals(k) || cle(f.phraseSource).equals(k)) return true;
        return false;
    }

    public synchronized Candidat ajouterCandidat(String phrase, long now, List<String> entites) {
        if (phrase == null || phrase.trim().isEmpty() || connait(phrase)) return null;
        Candidat c = new Candidat(UUID.randomUUID().toString().substring(0, 8), jour(now), phrase.trim(),
                entites == null ? new ArrayList<>() : new ArrayList<>(entites));
        candidats.add(c);
        while (candidats.size() > MAX_CANDIDATS) candidats.remove(0);   // les plus anciens partent
        return c;
    }

    /** Retire et rend jusqu'à {@code n} candidats (les plus anciens d'abord). */
    public synchronized List<Candidat> prendreCandidats(int n) {
        List<Candidat> out = new ArrayList<>();
        while (!candidats.isEmpty() && out.size() < n) out.add(candidats.remove(0));
        return out;
    }

    /** Remet des candidats non traités (passe interrompue) en tête de file. */
    public synchronized void remettre(List<Candidat> pas) {
        for (int i = pas.size() - 1; i >= 0; i--) candidats.add(0, pas.get(i));
        while (candidats.size() > MAX_CANDIDATS) candidats.remove(candidats.size() - 1);
    }

    public synchronized Fait ajouterFait(String entite, String texte, String phraseSource, long now) {
        Fait f = new Fait(UUID.randomUUID().toString().substring(0, 8), entite, texte.trim(), jour(now),
                phraseSource);
        faits.add(f);
        while (faits.size() > MAX_FAITS) faits.remove(0);
        return f;
    }

    public synchronized Fait fait(String id) {
        for (Fait f : faits) if (f.id.equals(id)) return f;
        return null;
    }

    public synchronized boolean valider(String id) {
        Fait f = fait(id);
        if (f == null) return false;
        f.etat = "valide";
        return true;
    }

    /** Refusé : ne revient jamais (texte ajouté à {@link #refus}). */
    public synchronized boolean refuser(String id) {
        Fait f = fait(id);
        if (f == null) return false;
        f.etat = "refuse";
        refus.add(cle(f.texte));
        return true;
    }

    public synchronized boolean corriger(String id, String texte) {
        Fait f = fait(id);
        if (f == null || texte == null || texte.trim().isEmpty()) return false;
        f.texte = texte.trim();
        f.etat = "valide";
        return true;
    }

    /** Ids des faits remplacés par un plus récent (plus lus, mais gardés). */
    private Set<String> remplaces() {
        Set<String> out = new HashSet<>();
        for (Fait f : faits) if (f.remplace != null && !f.remplace.isEmpty() && !"refuse".equals(f.etat)) out.add(f.remplace);
        return out;
    }

    /** Faits utilisables (proposés ou validés, non remplacés), les plus récents d'abord. */
    public synchronized List<Fait> faitsActifs() {
        Set<String> rem = remplaces();
        List<Fait> out = new ArrayList<>();
        for (int i = faits.size() - 1; i >= 0; i--) {
            Fait f = faits.get(i);
            if ("refuse".equals(f.etat) || rem.contains(f.id)) continue;
            out.add(f);
        }
        out.sort((a, b) -> b.vu.compareTo(a.vu));
        return out;
    }

    public synchronized List<Fait> faitsPour(String entite) {
        List<Fait> out = new ArrayList<>();
        for (Fait f : faitsActifs()) if (f.entite.equals(entite)) out.add(f);
        return out;
    }

    public synchronized List<Fait> aValider(int max) {
        List<Fait> out = new ArrayList<>();
        for (Fait f : faitsActifs()) {
            if ("propose".equals(f.etat)) out.add(f);
            if (out.size() >= max) break;
        }
        return out;
    }

    public synchronized void ajouterJour(Jour j) {
        for (int i = jours.size() - 1; i >= 0; i--) if (jours.get(i).date.equals(j.date)) jours.remove(i);
        jours.add(j);
        while (jours.size() > MAX_JOURS) jours.remove(0);
    }

    public synchronized Jour jour(String date) {
        for (Jour j : jours) if (j.date.equals(date)) return j;
        return null;
    }
}
