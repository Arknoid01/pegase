package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Demande d'organisation (« J'ai trois choses à faire : A, B et C. Je dispose de trois heures,
 * aide-moi à organiser » puis « Finalement j'ai seulement deux heures, réorganise mon planning ») :
 * le code retrouve les tâches et le temps disponible, le modèle propose le plan, le code vérifie
 * (toutes les tâches, une durée chacune, total dans le temps). Plan faux → plan du code.
 * Audit 2026-11-26 : la 2e demande partait dans l'outil agenda (« Aujourd'hui : vérifier les mises
 * à jour… »), la 1re donnait un ordre sans aucune durée. Classe pure.
 */
public final class Organisation {

    private Organisation() {}

    static final Pattern VERBE = Pattern.compile(
            "(^|[^a-z])(organiser?|organises?|reorganiser?|reorganises?|planifier?|planifies?|prioriser?|priorises?"
                    + "|repartir|repartis|caser|case[rs]?|optimiser? (mon|ma) (temps|journee|planning|apres-midi|matinee)"
                    + "|refai[st] (mon|le) planning|fais[- ]moi un planning|un plan pour (ma|mon|cet|cette))([^a-z]|$)");

    private static final String N = "(\\d+(?:[,.]\\d+)?|une|un|deux|trois|quatre|cinq|six|sept|huit|neuf|dix|douze)";
    static final Pattern HEURES = Pattern.compile(
            "(^|[^a-z0-9])" + N + " ?(h|heures?)(?: ?(\\d{1,2})(?!\\d)| et (demie|quart))?([^a-z]|$)");
    static final Pattern MINUTES = Pattern.compile("(^|[^a-z0-9])" + N + " ?(min|minutes?|mn)([^a-z]|$)");
    /** « je n'ai que 2 h », « je dispose de 3 heures », « seulement deux heures », « il me reste 1 h 30 ». */
    static final Pattern DISPO = Pattern.compile(
            "(j'ai|je dispose de|je n'ai que|j'ai que|seulement|il me reste|je n'aurai que|j'aurai|en tout|au total|devant moi|de libre|dispo)");

    static final Pattern LISTE = Pattern.compile(
            "(?:choses|taches|trucs|missions|points|activites)(?: a faire)?(?: aujourd'hui| ce soir| cet apres-midi| demain)?\\s*:\\s*([^.\\n]+)");

    static int entier(String s) {
        switch (s) {
            case "un": case "une": return 1;
            case "deux": return 2;
            case "trois": return 3;
            case "quatre": return 4;
            case "cinq": return 5;
            case "six": return 6;
            case "sept": return 7;
            case "huit": return 8;
            case "neuf": return 9;
            case "dix": return 10;
            case "douze": return 12;
            default: return -1;
        }
    }

    static double valeur(String s) {
        int e = entier(s);
        return e >= 0 ? e : Double.parseDouble(s.replace(',', '.'));
    }

    /** Temps disponible en minutes, dit dans ce texte (0 sinon). */
    static int dispoMinutes(String texte) {
        String f = fold(texte);
        if (!DISPO.matcher(f).find()) return 0;
        Matcher h = HEURES.matcher(f);
        if (h.find()) {
            double v = valeur(h.group(2)) * 60;
            if (h.group(4) != null) v += Integer.parseInt(h.group(4));
            if ("demie".equals(h.group(5))) v += 30;
            if ("quart".equals(h.group(5))) v += 15;
            return (int) Math.round(v);
        }
        Matcher m = MINUTES.matcher(f);
        return m.find() ? (int) Math.round(valeur(m.group(2))) : 0;
    }

    /** Tâches listées (« A, B et C ») dans ce texte, telles qu'il les a écrites. */
    static List<String> taches(String texte) {
        List<String> out = new ArrayList<>();
        String f = fold(texte);
        Matcher m = LISTE.matcher(f);
        if (!m.find()) return out;
        // Mêmes positions dans le texte d'origine (fold garde la longueur hors ligatures).
        String brut = f.length() == texte.length() ? texte.substring(m.start(1), m.end(1)) : m.group(1);
        for (String t : brut.split("\\s*(?:,|;| et puis | puis | et )\\s*")) {
            t = t.trim().replaceAll("^(?:d'abord|ensuite|enfin|aussi)\\s+", "");
            if (t.split("\\s+").length >= 1 && t.length() >= 3) out.add(t);
        }
        return out.size() >= 2 ? out : new ArrayList<>();
    }

    /** Ce qu'il faut savoir pour planifier ; null si ce n'est pas une demande d'organisation. */
    public static final class Demande {
        public final List<String> taches;
        public final int minutes;
        Demande(List<String> taches, int minutes) {
            this.taches = taches;
            this.minutes = minutes;
        }
    }

    /**
     * @param messagesAvant ses messages précédents, du plus ancien au plus récent (tâches et temps
     *                      peuvent y avoir été donnés : « Finalement, j'ai seulement deux heures »)
     */
    public static Demande demande(String message, List<String> messagesAvant) {
        if (message == null || !VERBE.matcher(fold(message)).find()) return null;
        List<String> t = taches(message);
        int min = dispoMinutes(message);
        if (messagesAvant != null) {
            for (int i = messagesAvant.size() - 1; i >= 0 && i >= messagesAvant.size() - 4; i--) {
                String p = messagesAvant.get(i);
                if (p == null) continue;
                if (t.isEmpty()) t = taches(p);
                if (min == 0) min = dispoMinutes(p);
            }
        }
        if (t.isEmpty() && min == 0) return null;
        return new Demande(t, min);
    }

    /** Pas l'outil agenda : il organise des tâches qu'il donne, il ne demande pas ce qui est prévu. */
    public static boolean estOrganisation(String message) {
        if (message == null) return false;
        String f = fold(message);
        return VERBE.matcher(f).find() && (dispoMinutes(message) > 0 || !taches(message).isEmpty()
                || f.matches("(?s).*(sans oublier|les (deux|trois|quatre|cinq) taches|mes taches|ces taches).*"));
    }

    public static String ligne(Demande d) {
        if (d == null) return "";
        StringBuilder s = new StringBuilder("[Organisation demandée.");
        if (!d.taches.isEmpty()) {
            s.append(" Tâches à garder TOUTES : ");
            for (int i = 0; i < d.taches.size(); i++) {
                if (i > 0) s.append(" ; ");
                s.append(i + 1).append(") ").append(d.taches.get(i));
            }
            s.append('.');
        }
        if (d.minutes > 0) s.append(" Temps disponible : ").append(duree(d.minutes)).append(" (").append(d.minutes).append(" min).");
        s.append(" Donne le plan dans l'ordre, une ligne par tâche avec sa durée en minutes");
        if (d.minutes > 0) s.append(" ; le total ne dépasse pas ").append(d.minutes).append(" min");
        s.append(" ; si ça ne tient pas, raccourcis plutôt que de supprimer, et dis en une phrase ce que tu as réduit.]\n");
        return s.toString();
    }

    private static final Pattern DUREE_SORTIE = Pattern.compile(
            "(\\d+)\\s*(?:h|heures?)\\s*(\\d{1,2})?(?!\\d)|(\\d+)\\s*(?:min|minutes?|mn)\\b");

    /** Durées écrites dans la réponse, en minutes. */
    static List<Integer> durees(String reponse) {
        Matcher m = DUREE_SORTIE.matcher(fold(reponse));
        List<Integer> out = new ArrayList<>();
        while (m.find()) {
            if (m.group(3) != null) out.add(Integer.parseInt(m.group(3)));
            else out.add(Integer.parseInt(m.group(1)) * 60 + (m.group(2) != null ? Integer.parseInt(m.group(2)) : 0));
        }
        return out;
    }

    /** Mot le plus parlant d'une tâche (« fonctionnalite », « mails », « bureau »). */
    static String motCle(String tache) {
        String best = "";
        for (String w : fold(tache).split("[^a-z]+")) {
            if (w.length() > best.length() && !w.matches("terminer|repondre|quelques|application|faire|ranger|finir")) best = w;
        }
        if (best.isEmpty()) for (String w : fold(tache).split("[^a-z]+")) if (w.length() > best.length()) best = w;
        return best.length() > 6 ? best.substring(0, 6) : best;
    }

    /** La réponse du modèle tient-elle la demande ? (toutes les tâches, des durées, dans le temps) */
    public static boolean planValide(String reponse, Demande d) {
        if (reponse == null || d == null) return true;
        String f = fold(reponse);
        for (String t : d.taches) {
            String k = motCle(t);
            if (!k.isEmpty() && !f.contains(k)) return false;
        }
        List<Integer> du = durees(reponse);
        if (du.size() < Math.max(1, d.taches.size())) return false;     // une durée par tâche
        if (d.minutes <= 0) return true;
        // La réponse peut rappeler le temps disponible (« Avec 2 h : … ») : il ne compte pas.
        if (du.contains(d.minutes) && du.size() > d.taches.size()) du.remove(Integer.valueOf(d.minutes));
        int tot = 0;
        for (int v : du) tot += v;
        return tot <= d.minutes;
    }

    /**
     * Plan du code : la 1re tâche (la plus importante, il l'a dite d'abord) prend la moitié, les autres
     * se partagent le reste ; arrondi à 5 minutes.
     */
    public static String planDuCode(Demande d) {
        if (d == null || d.taches.isEmpty()) return null;
        int total = d.minutes > 0 ? d.minutes : 60 * d.taches.size();
        int n = d.taches.size();
        int[] dur = new int[n];
        if (n == 1) dur[0] = total;
        else {
            dur[0] = arrondi5(total / 2.0);
            int reste = total - dur[0];
            for (int i = 1; i < n; i++) dur[i] = arrondi5((double) reste / (n - 1));
            int somme = 0;
            for (int v : dur) somme += v;
            dur[n - 1] += total - somme;     // l'arrondi ne dépasse jamais le temps donné
        }
        StringBuilder s = new StringBuilder();
        s.append(d.minutes > 0 ? "Avec " + duree(d.minutes) + ", je te propose :" : "Je te propose :");
        for (int i = 0; i < n; i++) {
            String t = d.taches.get(i);
            s.append("\n").append(i + 1).append(". ").append(Character.toUpperCase(t.charAt(0))).append(t.substring(1))
                    .append(" : ").append(dur[i]).append(" min");
        }
        s.append("\nLe plus gros morceau d'abord, les autres en version courte");
        s.append(n > 1 ? " ; s'il te reste du temps, tu reviens sur la dernière." : ".");
        return s.toString();
    }

    static int arrondi5(double v) {
        return (int) (Math.round(v / 5.0) * 5);
    }

    /** « 2 h », « 1 h 30 », « 45 min ». */
    static String duree(int minutes) {
        if (minutes < 60) return minutes + " min";
        int h = minutes / 60, m = minutes % 60;
        return h + " h" + (m == 0 ? "" : " " + String.format(Locale.ROOT, "%02d", m));
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
