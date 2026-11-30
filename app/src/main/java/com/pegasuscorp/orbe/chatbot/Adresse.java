package com.pegasuscorp.orbe.chatbot;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Orbe parle À l'utilisateur : tutoiement, deuxième personne. Garde-fous après génération,
 * valables pour les deux modèles (banc multi-tours 2026-11-29) :
 * <ul>
 *   <li>Qwen : « Yannick semble ravi de te suivre » (il parle de lui à la 3e personne) ;</li>
 *   <li>Qwen : « allez-y bon appétit et profitez-en bien pour vous détendre » (vouvoiement) ;</li>
 *   <li>réponse qui finit sans ponctuation alors qu'elle n'est pas coupée.</li>
 * </ul>
 */
public final class Adresse {

    private Adresse() {}

    /** Verbes qui suivent le prénom quand le modèle parle de lui à la 3e personne. */
    private static final String VERBES_3E = "(?:a\\s+l'air|semble|sembl(?:ait|e)|para[iî]t|est|[ée]tait|a|avait|aura|doit|va|"
            + "peut|veut|aime|adore|sait|fait|trouve|pense|croit|risque|m[ée]rite|n'est|n'a|ne\\s+\\S+|se\\s+\\S+|l'a|y\\s+\\S+|"
            + "essa[iy]e|cherche|travaille|vient|prend|dit|voit|regarde|pr[ée]pare|\\p{L}+(?:-t)?-(?:il|elle))";

    /** Phrase : jusqu'au prochain . ! ? … ou retour à la ligne (ponctuation comprise). */
    private static final Pattern PHRASE = Pattern.compile("[^.!?…\\n]*(?:[.!?…]+\\s*|\\n|$)");

    /**
     * Retire les phrases où le modèle parle de {@code prenom} à la 3e personne (« Yannick
     * semble ravi »). L'apostrophe (« Bonne nuit Yannick, dors bien ») n'est pas touchée.
     * Si tout le texte y passerait, il est rendu tel quel.
     */
    public static String sansTroisiemePersonne(String out, String prenom) {
        if (out == null || prenom == null || prenom.trim().length() < 2) return out;
        Pattern p = Pattern.compile("(?<![\\p{L}'])" + Pattern.quote(prenom.trim()) + "\\s+" + VERBES_3E + "(?![\\p{L}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        String norm = out.replace('’', '\'');
        if (!p.matcher(norm).find()) return out;
        StringBuilder kept = new StringBuilder();
        Matcher m = PHRASE.matcher(norm);
        int gardees = 0;
        while (m.find()) {
            String ph = m.group();
            if (ph.trim().isEmpty()) {
                if (m.end() >= norm.length()) break;
                continue;
            }
            if (p.matcher(ph).find()) continue;
            kept.append(ph.trim()).append(ph.contains("\n") ? "\n" : " ");
            gardees++;
            if (m.end() >= norm.length()) break;
        }
        String s = kept.toString().trim();
        if (gardees == 0 || s.isEmpty()) return out;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Vouvoiement → tutoiement : formules courantes seulement (sûres hors contexte). */
    private static final String[][] TUTOIEMENT = {
            {"prenez soin de vous", "prends soin de toi"},
            {"bon app[ée]tit [àa] vous", "bon appétit"},
            {"allez-y", "vas-y"},
            {"dites-moi", "dis-moi"},
            {"racontez-moi", "raconte-moi"},
            {"profitez-en", "profites-en"},
            {"profitez", "profite"},
            {"amusez-vous", "amuse-toi"},
            {"reposez-vous", "repose-toi"},
            {"d[ée]tendez-vous", "détends-toi"},
            {"r[ée]galez-vous", "régale-toi"},
            {"faites-vous plaisir", "fais-toi plaisir"},
            {"vous d[ée]tendre", "te détendre"},
            {"vous reposer", "te reposer"},
            {"vous amuser", "t'amuser"},
            {"vous r[ée]galer", "te régaler"},
    };
    private static final Pattern[] TUTOIEMENT_P = new Pattern[TUTOIEMENT.length];
    static {
        for (int i = 0; i < TUTOIEMENT.length; i++) {
            TUTOIEMENT_P[i] = Pattern.compile("(?<![\\p{L}-])" + TUTOIEMENT[i][0] + "(?![\\p{L}-])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }
    }

    public static String tutoie(String out) {
        if (out == null || out.isEmpty()) return out;
        String s = out;
        for (int i = 0; i < TUTOIEMENT_P.length; i++) {
            Matcher m = TUTOIEMENT_P[i].matcher(s);
            StringBuffer sb = new StringBuffer();
            boolean any = false;
            while (m.find()) {
                any = true;
                String rep = TUTOIEMENT[i][1];
                if (Character.isUpperCase(m.group().charAt(0))) {
                    rep = rep.substring(0, 1).toUpperCase(Locale.FRENCH) + rep.substring(1);
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            if (any) {
                m.appendTail(sb);
                s = sb.toString();
            }
        }
        return s;
    }

    /** Début de phrase collé au mot d'avant (« …d'appli Tu bloques… », émoji perdu entre les deux). */
    private static final Pattern PHRASE_COLLEE = Pattern.compile(
            "(\\p{Ll})\\s+(Tu|On|Je|Et|Mais|Il|Elle|Ça|C'est)(?=\\s)", Pattern.UNICODE_CASE);

    /**
     * Ajoute le point final à une réponse complète qui finit par une lettre ou un chiffre, et
     * le point manquant devant un début de phrase collé au mot d'avant.
     */
    public static String pointFinal(String out) {
        if (out == null) return null;
        String t = PHRASE_COLLEE.matcher(out.trim()).replaceAll("$1. $2");
        if (t.isEmpty()) return t;
        char c = t.charAt(t.length() - 1);
        return Character.isLetterOrDigit(c) ? t + "." : t;
    }

    /** Les trois garde-fous dans l'ordre (réponse NON coupée par la limite de jetons). */
    public static String applique(String out, String prenom) {
        return pointFinal(tutoie(sansTroisiemePersonne(out, prenom)));
    }

    // ------------------------------------------------------------------ genre des entités

    /** « [Rex : un mâle (dis « il »).] » pour les entités citées dont la fiche donne le genre. */
    public static String ligneGenre(List<Fiches.Entite> citees) {
        if (citees == null || citees.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Fiches.Entite e : citees) {
            if (!"personne".equals(e.type) && !"animal".equals(e.type)) continue;
            boolean animal = "animal".equals(e.type);
            if ("m".equals(e.genre)) sb.append(e.nom).append(animal ? " : un mâle" : " : un homme").append(" (dis « il »). ");
            else if ("f".equals(e.genre)) sb.append(e.nom).append(animal ? " : une femelle" : " : une femme").append(" (dis « elle »). ");
        }
        return sb.length() == 0 ? "" : "[" + sb.toString().trim() + "]\n";
    }

    private static final Pattern FEMININ = Pattern.compile(
            "(^|[^\\p{L}])(elle|une vraie|une petite|une sacr[ée]e|est une|la petite|contente|heureuse|folle|"
                    + "coquine|gourmande|mignonne|fatigu[ée]e|rentr[ée]e)([^\\p{L}]|$)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern MASCULIN = Pattern.compile(
            "(^|[^\\p{L}])(un vrai|un petit|un sacr[ée]|est un|le petit|content|heureux|fou|coquin|gourmand|mignon)([^\\p{L}]|$)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * Phrases qui accordent une entité citée au mauvais genre (« Rex est une vraie petite folle »
     * alors que Rex est un mâle, banc 2026-11-30) : retirées s'il reste autre chose.
     * Seules les phrases qui nomment l'entité sont regardées (« sage » seul ne dit rien du genre).
     */
    public static String sansMauvaisGenre(String out, List<Fiches.Entite> citees) {
        if (out == null || citees == null || citees.isEmpty()) return out;
        StringBuilder sb = new StringBuilder();
        boolean retire = false;
        Matcher m = PHRASE.matcher(out);
        while (m.find()) {
            String ph = m.group();
            if (ph.isEmpty()) continue;
            boolean faux = false;
            for (Fiches.Entite e : citees) {
                if (!"personne".equals(e.type) && !"animal".equals(e.type)) continue;
                if (!Pattern.compile("(?<!\\p{L})" + Pattern.quote(e.nom) + "(?!\\p{L})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                        .matcher(ph).find()) continue;
                // Autre personne de genre opposé nommée dans la même phrase : on ne juge pas.
                boolean autre = false;
                for (Fiches.Entite o : citees) if (o != e && !o.genre.equals(e.genre) && ph.contains(o.nom)) autre = true;
                if (autre) continue;
                if ("m".equals(e.genre) && FEMININ.matcher(ph).find()) faux = true;
                if ("f".equals(e.genre) && MASCULIN.matcher(ph).find()) faux = true;
            }
            if (faux) { retire = true; continue; }
            sb.append(ph);
        }
        String r = sb.toString().trim();
        if (!retire || r.isEmpty()) return out;
        return Character.toUpperCase(r.charAt(0)) + r.substring(1);
    }
}
