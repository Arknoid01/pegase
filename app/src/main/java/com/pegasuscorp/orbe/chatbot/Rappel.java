package com.pegasuscorp.orbe.chatbot;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Ce que le modèle voit de la mémoire à chaque message (docs/plan-memoire-nothing.md, étape 2) :
 * <ol>
 *   <li>faits (fiche + carnet) des entités citées, ou de l'entité du fil ;</li>
 *   <li>faits du carnet proches par le sens (empreinte du message déjà calculée par la banque) ;</li>
 *   <li>résumé du jour concerné (« hier », « l'autre jour », « ce matin »…).</li>
 * </ol>
 * 3 lignes et 260 caractères au plus (6 lignes quand il demande ce qu'Orbe sait). Les faits d'une
 * fiche sans rapport avec le message ne sont PAS joints : avec toute la fiche, les deux modèles
 * glissaient vers un fait hors sujet (« ton site WordPress » au milieu de la selle du cheval,
 * banc 2026-11-29). Classe pure, testée en JVM.
 */
public final class Rappel {

    public static final int MAX_LIGNES = 3;
    public static final int MAX_CAR = 260;
    public static final int MAX_LIGNES_MEMOIRE = 6;
    public static final int MAX_CAR_MEMOIRE = 700;
    public static float seuilSens = 0.55f;
    /** Au-delà, un fait proche par le sens passe sans mot commun avec le message. */
    public static float seuilSensSeul = 0.75f;

    private Rappel() {}

    public static final class Resultat {
        /** « Ce que tu sais d'utile : - … ; - …\n », ou "". */
        public final String bloc;
        /** Ids des faits du carnet joints (journal). */
        public final List<String> ids;
        public final int lignes;

        Resultat(String bloc, List<String> ids, int lignes) {
            this.bloc = bloc;
            this.ids = ids;
            this.lignes = lignes;
        }
    }

    /** Filtre externe (consignes de la conversation) : vrai = la ligne part. */
    public interface Exclure {
        boolean exclut(String texte);
    }

    static final Pattern PASSE = Pattern.compile(
            "(^|[^a-z])(hier|avant-hier|l'autre jour|la derniere fois|ce matin|samedi dernier|dimanche dernier"
                    + "|lundi dernier|mardi dernier|mercredi dernier|jeudi dernier|vendredi dernier|la semaine derniere)([^a-z]|$)");

    /**
     * @param message     message (texte libre)
     * @param citees      entités citées (dans l'ordre), éventuellement complétées par l'entité du fil
     * @param carnet      carnet du téléphone (peut être null)
     * @param vecteurs    empreintes des faits du carnet (peut être vide)
     * @param embMessage  empreinte du message (peut être null)
     * @param memoire     il demande ce qu'Orbe sait / se souvient → plus de lignes
     */
    public static Resultat choisir(String message, List<Fiches.Entite> citees, Carnet carnet,
            Map<String, float[]> vecteurs, float[] embMessage, long now, boolean memoire, Exclure exclure) {
        int maxL = memoire ? MAX_LIGNES_MEMOIRE : MAX_LIGNES;
        int maxC = memoire ? MAX_CAR_MEMOIRE : MAX_CAR;
        String key = Normalizer.normalize(message == null ? "" : message).key;
        Set<String> motsMsg = ChatbotEngine.contentWords(key);
        List<String> lignes = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        Set<String> vus = new HashSet<>();

        // 1. Entités citées : rôle, puis faits de la fiche qui partagent un mot avec le message,
        //    puis faits du carnet (le plus récent, ou ceux qui partagent un mot).
        if (citees != null) {
            for (Fiches.Entite e : citees) {
                List<String> ff = e.facts();
                if (!ff.isEmpty()) ajoute(lignes, vus, ff.get(0), null, exclure);
                for (int i = 1; i < ff.size(); i++) {
                    String f = ff.get(i);
                    if (memoire || partage(motsMsg, f)) ajoute(lignes, vus, f, null, exclure);
                }
                if (carnet != null) {
                    List<Carnet.Fait> cf = carnet.faitsPour(e.id);
                    int n = 0;
                    for (Carnet.Fait f : cf) {
                        if (memoire || n == 0 || partage(motsMsg, f.texte)) {
                            if (ajoute(lignes, vus, f.texte + " (" + age(f.date, now) + ")", f.texte, exclure)) {
                                ids.add(f.id);
                                n++;
                            }
                        }
                    }
                }
            }
        }
        // 2. Carnet par le sens.
        if (carnet != null && embMessage != null && vecteurs != null && !vecteurs.isEmpty()) {
            List<Object[]> scored = new ArrayList<>();
            for (Carnet.Fait f : carnet.faitsActifs()) {
                float[] v = vecteurs.get(f.id);
                if (v == null || ids.contains(f.id)) continue;
                float s = dot(v, embMessage);
                // Sans mot porteur commun, seule une ressemblance très forte suffit : « j'ai bien
                // travaillé sur Pégase ce soir » ramenait « les commandes de Noël sont faites »
                // (0,55-0,75, banc réel 2026-11-30).
                if (s >= seuilSens && (s >= seuilSensSeul || partage(motsMsg, f.phraseSource != null
                        && !f.phraseSource.isEmpty() ? f.phraseSource : f.texte))) scored.add(new Object[]{f, s});
            }
            scored.sort((a, b) -> Float.compare((Float) b[1], (Float) a[1]));
            for (Object[] o : scored) {
                Carnet.Fait f = (Carnet.Fait) o[0];
                if (ajoute(lignes, vus, f.texte + " (" + age(f.date, now) + ")", f.texte, exclure)) ids.add(f.id);
            }
        }
        // 3. Résumé du jour concerné.
        if (carnet != null && PASSE.matcher(foldMin(message)).find()) {
            String d = jourVise(message, now);
            Carnet.Jour j = d == null ? dernierJourResume(carnet, now) : carnet.jour(d);
            if (j != null && !j.resume.isEmpty()) ajoute(lignes, vus, j.resume + " (" + age(j.date, now) + ")", j.resume, exclure);
        }
        // Plafonds : le résumé du jour passe devant si on l'a demandé explicitement.
        List<String> gardees = new ArrayList<>();
        int car = 0;
        for (String l : lignes) {
            if (gardees.size() >= maxL) break;
            if (car + l.length() > maxC && !gardees.isEmpty()) break;
            gardees.add(l);
            car += l.length() + 4;
        }
        // Ids réellement joints.
        List<String> idsGardes = new ArrayList<>();
        if (carnet != null) for (String id : ids) {
            Carnet.Fait f = carnet.fait(id);
            if (f == null) continue;
            for (String g : gardees) if (g.startsWith(f.texte)) { idsGardes.add(id); break; }
        }
        if (gardees.isEmpty()) return new Resultat("", idsGardes, 0);
        return new Resultat("Ce que tu sais d'utile : - " + String.join(" ; - ", gardees) + ".\n", idsGardes, gardees.size());
    }

    private static boolean ajoute(List<String> lignes, Set<String> vus, String ligne, String texte,
            Exclure exclure) {
        String k = Carnet.cle(texte != null ? texte : ligne);
        if (k.isEmpty() || vus.contains(k)) return false;
        if (exclure != null && exclure.exclut(texte != null ? texte : ligne)) return false;
        vus.add(k);
        lignes.add(ligne);
        return true;
    }

    private static boolean partage(Set<String> motsMsg, String texte) {
        if (motsMsg.isEmpty()) return false;
        Set<String> m = ChatbotEngine.contentWords(Normalizer.normalize(texte).key);
        for (String w : m) if (motsMsg.contains(w)) return true;
        return false;
    }

    private static final String[] MOIS = {"janvier", "février", "mars", "avril", "mai", "juin", "juillet",
            "août", "septembre", "octobre", "novembre", "décembre"};

    /** Âge écrit par le code : aujourd'hui, hier, il y a N jours, en août (2025). */
    public static String age(String date, long now) {
        try {
            String[] p = date.split("-");
            Calendar d = Calendar.getInstance();
            d.clear();
            d.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]));
            Calendar n = Calendar.getInstance();
            n.setTimeInMillis(now);
            Calendar n0 = Calendar.getInstance();
            n0.clear();
            n0.set(n.get(Calendar.YEAR), n.get(Calendar.MONTH), n.get(Calendar.DAY_OF_MONTH));
            long jours = Math.round((n0.getTimeInMillis() - d.getTimeInMillis()) / 86_400_000.0);
            if (jours <= 0) return "aujourd'hui";
            if (jours == 1) return "hier";
            if (jours <= 30) return "il y a " + jours + " jours";
            String m = MOIS[d.get(Calendar.MONTH)];
            return d.get(Calendar.YEAR) == n.get(Calendar.YEAR) ? "en " + m : "en " + m + " " + d.get(Calendar.YEAR);
        } catch (Exception e) {
            return date;
        }
    }

    /** Date AAAA-MM-JJ visée par « hier », « avant-hier », « ce matin », « samedi dernier »… */
    static String jourVise(String message, long now) {
        String f = foldMin(message);
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        if (f.contains("avant-hier")) c.add(Calendar.DAY_OF_MONTH, -2);
        else if (f.contains("hier")) c.add(Calendar.DAY_OF_MONTH, -1);
        else if (f.contains("ce matin")) { /* aujourd'hui */ }
        else {
            String[] jours = {"dimanche", "lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi"};
            boolean trouve = false;
            for (int i = 0; i < 7; i++) {
                if (f.contains(jours[i] + " dernier")) {
                    int diff = c.get(Calendar.DAY_OF_WEEK) - (i + 1);
                    if (diff <= 0) diff += 7;
                    c.add(Calendar.DAY_OF_MONTH, -diff);
                    trouve = true;
                    break;
                }
            }
            if (!trouve) return null;   // « l'autre jour » : pas de date précise
        }
        return Carnet.jour(c.getTimeInMillis());
    }

    /** « L'autre jour », « la dernière fois » : le dernier jour passé qui a un résumé. */
    static Carnet.Jour dernierJourResume(Carnet carnet, long now) {
        String today = Carnet.jour(now);
        Carnet.Jour best = null;
        for (Carnet.Jour j : carnet.jours) {
            if (j.resume.isEmpty() || j.date.compareTo(today) >= 0) continue;
            if (best == null || j.date.compareTo(best.date) > 0) best = j;
        }
        return best;
    }

    private static String foldMin(String s) {
        return Normalizer.stripAccents((s == null ? "" : s).toLowerCase(Locale.FRENCH).replace('’', '\''));
    }

    public static float dot(float[] a, float[] b) {
        float s = 0f;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) s += a[i] * b[i];
        return s;
    }
}
