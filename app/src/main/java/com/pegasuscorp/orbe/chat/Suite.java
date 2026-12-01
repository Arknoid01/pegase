package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Message qui continue le précédent (« Tu peux m'aider à préparer ça ? » après « Demain j'ai
 * rendez-vous avec le comptable », « Et Léa a ri… » au milieu d'un récit). Le code le repère
 * et le dit aux deux modèles ; la banque, qui ne voit que le message seul, ne reformule pas.
 * (Banc multi-tours 2026-11-29 : réponses génériques ou hors sujet sur ces tours.)
 */
public final class Suite {

    private Suite() {}

    public static final int MAX_MOTS = 12;
    public static final int MIN_MOTS_PRECEDENT = 4;

    /** Ouverture qui enchaîne (texte replié). */
    static final Pattern ENCHAINE = Pattern.compile(
            "^(et|du coup|en plus|d'ailleurs|bref|sinon pour|par contre|mais du coup)\\b");

    /** Renvoi à ce qui précède (texte replié). */
    static final Pattern RENVOI = Pattern.compile(
            "(?<![a-z])(ca|cela|ce truc|ce point|ce rdv|ce rendez-vous|ce projet|ce sujet|la-dessus"
                    + "|le preparer|la preparer|les preparer|le faire|m'en occuper|y penser|y aller)(?![a-z])");

    /** « ça » figés qui ne renvoient à rien. */
    static final Pattern FIGE = Pattern.compile(
            "(?<![a-z])(ca va|ca vas|ca marche|ca roule|c'est ca|comme ca|ca y est|ca me va|ca te va"
                    + "|ca fait plaisir|ca depend|ca arrive|ca passe|ca suffit)(?![a-z])");

    /** Changement de sujet annoncé (texte replié) : « au fait », « sinon », « rien à voir »… */
    static final Pattern CHANGE = Pattern.compile(
            "^(au fait|tiens au fait|sinon|bon sinon|autre chose|rien a voir|changement de sujet|"
                    + "change(ons|ment)? de sujet|parlons d'autre chose|autre sujet)\\b(?! pour)");

    /** Le renvoi est une demande (idées, aide, conseil…) : il faut du concret. */
    static final Pattern DEMANDE = Pattern.compile(
            "(?<![a-z])(idees?|conseils?|aide|aider|propose|proposer|propositions?|suggestions?|astuces?"
                    + "|comment (je )?fai(s|re)|tu ferais quoi|on fait quoi|des pistes|par quoi commencer)(?![a-z])");

    /**
     * « aide / aider » n'est une demande que s'il s'adresse à Orbe ou dit son besoin : « papa est
     * passé m'aider » est un récit (banc PC 2026-12-01 : conseils canapé-thé hors sujet).
     */
    static final Pattern AIDE_SEULE = Pattern.compile("(?<![a-z])aider?(?![a-z])");
    static final Pattern AIDE_DEMANDEE = Pattern.compile(
            "(?<![a-z])(tu|te|t'|toi|moi|besoin|svp|stp|s'il te plait)(?![a-z])");

    /**
     * Autre piste pour le même but (« Ou un navigateur qui… » après « commencer par l'agenda ») :
     * sur le texte brut en minuscules, « où » accentué exclu ; pas une question.
     */
    static final Pattern ALTERNATIVE = Pattern.compile("^(ou alors|ou bien|ou plutôt|ou plutot|ou sinon|ou)\\s+\\S");

    static boolean demande(String folded) {
        Matcher m = DEMANDE.matcher(folded);
        while (m.find()) {
            if (!AIDE_SEULE.matcher(m.group()).matches()) return true;
            if (AIDE_DEMANDEE.matcher(folded).find()) return true;
        }
        return false;
    }

    static boolean alternative(String user) {
        String t = user.trim().toLowerCase(java.util.Locale.FRENCH);
        return !t.endsWith("?") && ALTERNATIVE.matcher(t).find();
    }

    /** Il annonce un changement de sujet : on ne reparle pas de ce qui précède. */
    public static boolean changeDeSujet(String user) {
        return user != null && CHANGE.matcher(fold(user).trim()).find();
    }

    public static String ligneChangement() {
        return "[Il change de sujet : ne reparle PAS de ce qui a été dit avant, réponds seulement à "
                + "son nouveau message.]\n";
    }

    private static final Pattern PHRASE = Pattern.compile("[^.!?…\\n]*(?:[.!?…]+\\s*|\\n|$)");

    /**
     * Après un changement de sujet : retire les phrases qui citent une entité du sujet d'avant
     * (absente du nouveau message). Banc 2026-11-29 : « Entre Rex qui vole des chaussettes et
     * les pilotes… » en réponse à « Au fait, il y a quoi en F1 ? ». Tout retiré → texte d'origine.
     */
    public static String sansSujetPrecedent(String out, java.util.List<String> nomsAvant, String user) {
        if (out == null || nomsAvant == null || nomsAvant.isEmpty()) return out;
        String fu = fold(user == null ? "" : user);
        java.util.List<Pattern> pats = new java.util.ArrayList<>();
        for (String n : nomsAvant) {
            String fn = fold(n).trim();
            if (fn.length() < 2 || fu.contains(fn)) continue;
            pats.add(Pattern.compile("(?<![a-z])" + Pattern.quote(fn) + "(?![a-z])"));
        }
        if (pats.isEmpty()) return out;
        StringBuilder kept = new StringBuilder();
        Matcher m = PHRASE.matcher(out);
        boolean retire = false;
        while (m.find()) {
            String ph = m.group();
            if (!ph.trim().isEmpty()) {
                String f = fold(ph);
                boolean cite = false;
                for (Pattern p : pats) if (p.matcher(f).find()) { cite = true; break; }
                if (cite) retire = true;
                else kept.append(ph.trim()).append(' ');
            }
            if (m.end() >= out.length()) break;
        }
        String r = kept.toString().trim();
        return !retire || r.isEmpty() ? out : r;
    }

    public enum Genre { AUCUNE, ENCHAINE, RENVOI, ALTERNATIVE }

    /** Comment {@code user} se rattache au message précédent de l'utilisateur. */
    public static Genre genre(String user, String precedent) {
        if (user == null || precedent == null || changeDeSujet(user)) return Genre.AUCUNE;
        String f = fold(user).trim();
        if (f.isEmpty() || f.split("\\s+").length > MAX_MOTS) return Genre.AUCUNE;
        if (fold(precedent).trim().split("\\s+").length < MIN_MOTS_PRECEDENT) return Genre.AUCUNE;
        String sansFige = FIGE.matcher(f).replaceAll(" ");
        if (RENVOI.matcher(sansFige).find()) return Genre.RENVOI;
        // Demande d'aide courte sans sujet à elle (« si tu as des astuces je prends ») : sur ce qui
        // précède (banc réel 2026-11-30 : banque « petit projet » → « on en reparle dans trois semaines »).
        if (demande(sansFige) && f.split("\\s+").length <= 8) return Genre.RENVOI;
        if (alternative(user)) return Genre.ALTERNATIVE;
        if (ENCHAINE.matcher(f).find()) return Genre.ENCHAINE;
        return Genre.AUCUNE;
    }

    /** Ligne ajoutée au message pour le modèle, ou null. */
    public static String ligne(String user, String precedent) {
        Genre g = genre(user, precedent);
        if (g == Genre.AUCUNE) return null;
        String p = precedent.trim();
        if (p.length() > 160) p = p.substring(0, 157).trim() + "…";
        if (g == Genre.ALTERNATIVE) {
            return "[Juste avant il disait : « " + p + " ». Maintenant il propose une AUTRE piste pour le "
                    + "même but : réponds sur cette nouvelle piste (son message), concrètement ; ne reparle "
                    + "pas de la précédente.]\n";
        }
        return g == Genre.RENVOI
                ? "[Il parle encore de ce qu'il disait juste avant : « " + p + " ». « ça » renvoie à ça : "
                        + "réponds précisément sur ce sujet, en le nommant."
                        + (demande(fold(user))
                                ? " Il te demande de l'aide : donne directement 2 ou 3 propositions concrètes, "
                                        + "ne réponds pas seulement par une question."
                                : "")
                        + "]\n"
                : "[Il continue ce qu'il racontait juste avant : « " + p + " ». Réagis à ce nouveau détail "
                        + "en gardant le fil.]\n";
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
