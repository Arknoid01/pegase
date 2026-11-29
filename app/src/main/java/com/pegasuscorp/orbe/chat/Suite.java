package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.Locale;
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

    public enum Genre { AUCUNE, ENCHAINE, RENVOI }

    /** Comment {@code user} se rattache au message précédent de l'utilisateur. */
    public static Genre genre(String user, String precedent) {
        if (user == null || precedent == null) return Genre.AUCUNE;
        String f = fold(user).trim();
        if (f.isEmpty() || f.split("\\s+").length > MAX_MOTS) return Genre.AUCUNE;
        if (fold(precedent).trim().split("\\s+").length < MIN_MOTS_PRECEDENT) return Genre.AUCUNE;
        String sansFige = FIGE.matcher(f).replaceAll(" ");
        if (RENVOI.matcher(sansFige).find()) return Genre.RENVOI;
        if (ENCHAINE.matcher(f).find()) return Genre.ENCHAINE;
        return Genre.AUCUNE;
    }

    /** Ligne ajoutée au message pour le modèle, ou null. */
    public static String ligne(String user, String precedent) {
        Genre g = genre(user, precedent);
        if (g == Genre.AUCUNE) return null;
        String p = precedent.trim();
        if (p.length() > 160) p = p.substring(0, 157).trim() + "…";
        return g == Genre.RENVOI
                ? "[Il parle encore de ce qu'il disait juste avant : « " + p + " ». « ça » renvoie à ça : "
                        + "réponds précisément sur ce sujet, en le nommant.]\n"
                : "[Il continue ce qu'il racontait juste avant : « " + p + " ». Réagis à ce nouveau détail "
                        + "en gardant le fil.]\n";
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
