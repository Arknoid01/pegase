package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Le sens d'un message que le petit modèle lit de travers, dit en clair par le code (une ligne
 * entre crochets ajoutée au message). Banc réel local 2026-12-01 :
 * « Fait pas chaud ce matin » → « Pas de panique, ça va aller » ; « tous sauf 9 s'enfuient » → 8 ;
 * « Ha c'est pas si mal 😂 » après une blague → « j'adore le format » ; « On n'en n'a déjà vu ? »
 * (des trous noirs) → « pas encore, donne-moi un exemple ». Classe pure.
 */
public final class Sens {

    private Sens() {}

    // --- Litotes : « pas chaud » = froid ---------------------------------------------------

    private static final String[][] LITOTES = {
            {"(il )?(fait|faisait) pas (tres |super |trop |bien |si )?chaud", "il fait froid"},
            {"(il )?(fait|faisait) pas (tres |super |trop |bien |si )?froid", "il fait doux"},
            {"(c'est|c'etait|ca fait) pas (tres |super |trop )?(terrible|top|ouf|fou|genial)", "ce n'est pas terrible : il est déçu"},
            {"(c'est|c'etait) pas (si |trop |super )?mal", "c'est plutôt bien : un compliment"},
            {"pas faux|pas bete", "il est d'accord, ça lui parle"},
            {"(c'est|c'etait) pas (tres |super |trop )?(drole|marrant)", "ça ne l'a pas fait rire"},
            {"(j'ai|j'avais) pas (tres |super |trop )?(chaud)", "il a froid"},
            {"(j'ai|j'avais) pas (tres |super |trop )?(faim)", "il n'a pas faim"},
    };
    private static final Pattern[] LITOTES_P = new Pattern[LITOTES.length];

    static {
        for (int i = 0; i < LITOTES.length; i++) {
            LITOTES_P[i] = Pattern.compile("(^|[^a-z])(" + LITOTES[i][0] + ")([^a-z]|$)");
        }
    }

    /** « [Sens : « fait pas chaud » = il fait froid.] » ou "". */
    static String ligneLitote(String message) {
        String f = fold(message);
        for (int i = 0; i < LITOTES.length; i++) {
            Matcher m = LITOTES_P[i].matcher(f);
            if (m.find()) {
                return "[Sens : « " + m.group(2) + " » veut dire " + LITOTES[i][1] + ". Réagis à ça, simplement.]\n";
            }
        }
        return "";
    }

    // --- Énigme « tous sauf N » -----------------------------------------------------------

    private static final String NOMBRE = "(\\d+|un|une|deux|trois|quatre|cinq|six|sept|huit|neuf|dix|onze|douze)";
    static final Pattern TOUS_SAUF = Pattern.compile(
            "(^|[^a-z])(tous|toutes|tout le monde)( [a-z']+){0,3} sauf " + NOMBRE + "([^a-z0-9]|$)");

    static String ligneEnigme(String message) {
        Matcher m = TOUS_SAUF.matcher(fold(message));
        if (!m.find()) return "";
        String n = m.group(4);
        return "[Énigme piège : « tous sauf " + n + " » veut dire qu'il en reste exactement " + n
                + ". La bonne réponse est " + n + ". Donne-la sans calcul, et dis où est le piège.]\n";
    }

    // --- Réaction à une blague d'Orbe ----------------------------------------------------

    static final Pattern DEMANDE_RIRE = Pattern.compile(
            "(^|[^a-z])(blagues?|hilarante?s?|droles?|fais[- ]moi rire|humour|devinette|calembour|jeu de mots)([^a-z]|$)");
    static final Pattern APPRECIE = Pattern.compile(
            "(^|[^a-z])(pas (si |trop |super )?mal|trop drole|excellente?|elle est bonne|j'adore|mdr|ptdr|lol|haha+|hihi"
                    + "|bien vu|pas mauvaise?|pas nulle?|tu progresses|c'est mieux)([^a-z]|$)|😂|🤣");

    /** Il réagit (court) à une blague qu'il venait de demander. */
    static String ligneBlague(String message, String precedentUser) {
        if (precedentUser == null || message == null) return "";
        String f = fold(message);
        if (f.split("\\s+").length > 8) return "";
        if (!DEMANDE_RIRE.matcher(fold(precedentUser)).find() || !APPRECIE.matcher(f).find()) return "";
        if (f.contains("nul") && !f.contains("pas nul")) return "";
        return "[Il réagit à la blague que tu viens de raconter : il l'a trouvée plutôt bonne. Réponds en "
                + "une phrase courte, content et un peu fier, sans commentaire sur la forme.]\n";
    }

    // --- « en » qui renvoie au sujet en cours ------------------------------------------------

    static final Pattern EN_PRONOM = Pattern.compile(
            "(^|[^a-z])(n'en|j'en|t'en|m'en|s'en|(on|il|elle|ils|elles|nous|vous|tu) en)"
                    + " (n')?(a|ai|as|avons|avez|ont|avait|avais|aura|connais|connait|sais|sait|vois|voit|veux|veut|pense|penses|parle|parles|trouve|trouves)"
                    + "([^a-z]|$)");
    static final Pattern SUJET = Pattern.compile(
            "(?:sur|parle[- ]moi d[eu']s?|parler d[eu']s?|explique[- ]moi|c'est quoi) ?(les |la |le |l'|des |du |un |une )?"
                    + "([a-z][a-z-]{2,}(?: [a-z][a-z-]{2,})?)");

    /**
     * Sujet de la conversation : le dernier « que peux-tu me dire sur les trous noirs ? » de lui.
     * Les messages sont du plus ancien au plus récent.
     */
    static String sujet(List<String> messagesAvant) {
        if (messagesAvant == null) return null;
        for (int i = messagesAvant.size() - 1; i >= 0 && i >= messagesAvant.size() - 4; i--) {
            String p = fold(messagesAvant.get(i) == null ? "" : messagesAvant.get(i));
            Matcher m = SUJET.matcher(p);
            if (m.find()) {
                String art = m.group(1) == null ? "" : m.group(1);
                String nom = m.group(2).replaceAll(" (est|sont|ca|il|elle|en|et|ou|qui|que|me|te)$", "");
                return art + nom;
            }
        }
        return null;
    }

    static String ligneRenvoiEn(String message, List<String> messagesAvant) {
        String f = fold(message);
        if (f.split("\\s+").length > 7 || !EN_PRONOM.matcher(f).find()) return "";
        String s = sujet(messagesAvant);
        if (s == null) return "[« en » renvoie à ce dont vous parliez juste avant : réponds sur ce sujet.]\n";
        // L'E2B ignorait « en = les trous noirs » (banc 2026-12-02) : la question réécrite, il la suit.
        return "[Sa question, en clair : « " + enClair(message, s.trim()) + " » Réponds-y avec des faits "
                + "réels (dates, noms, découvertes) si tu les connais.]\n";
    }

    private static final Pattern EN_SEUL = Pattern.compile(
            "(?i)\\b(n['’]en|en)\\s+(n['’])?(?=(a|ai|as|avons|avez|ont|avait|avais|aura|connais|connait|connaît|sais|sait|vois|voit|veux|veut|pense|penses|parle|parles|trouve|trouves)\\b)");

    /** « On n'en n'a déjà vu ? » + « les trous noirs » → « On a déjà vu les trous noirs ? ». */
    static String enClair(String message, String sujet) {
        String m = message.trim();
        String sansEn = EN_SEUL.matcher(m).replaceFirst("");
        sansEn = sansEn.replaceAll("(?i)\\b([jtms])['’]en\\s+", "$1e ").replaceAll("\\s{2,}", " ").trim();
        String fin = sansEn.endsWith("?") ? "?" : "";
        String corps = sansEn.replaceAll("[\\s?!.]+$", "");
        return corps + " " + sujet + (fin.isEmpty() ? "" : " ?");
    }

    /** Toutes les lignes utiles pour ce message (souvent ""). */
    public static String lignes(String message, String precedentUser, List<String> messagesAvant) {
        if (message == null || message.trim().isEmpty()) return "";
        return ligneEnigme(message) + ligneLitote(message) + ligneBlague(message, precedentUser)
                + ligneRenvoiEn(message, messagesAvant);
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
