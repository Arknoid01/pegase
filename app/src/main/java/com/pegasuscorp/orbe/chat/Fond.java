package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Il compare deux choses ou cherche des alternatives : la réponse doit porter sur le fond.
 * Banc réel 2026-11-30 (après le rationnement des questions) : « j'hésite entre Godot et Unity »
 * → « C'est toujours dur de trancher ! » ; « remplacer mes apps Google par des apps respectant ma
 * vie privée » → ni appli ni navigateur proposés. Classe pure.
 */
public final class Fond {

    private Fond() {}

    static final Pattern COMPARE = Pattern.compile(
            "(^|[^a-z])(j'hesite|on hesite|hesite entre|entre [a-z0-9' -]{2,30} et|plutot [a-z0-9' -]{2,30} ou"
                    + "|c'est mieux|lequel|laquelle|lesquels|vs|versus|ou bien|que choisir|quoi choisir|tu prendrais quoi)([^a-z]|$)");

    static final Pattern ALTERNATIVE = Pattern.compile(
            "(^|[^a-z])(remplacer|alternatives?|a la place de|equivalents?|autre chose que|sans google|libre[s]? et"
                    + "|open source|respectant ma vie privee|respectueu(x|ses?) de la vie privee)([^a-z]|$)");

    /** « comment le rendre meilleur », « comment améliorer… », « des pistes pour… ». */
    static final Pattern COMMENT = Pattern.compile(
            "(^|[^a-z])(comment (le |la |les |l')?(rendre|ameliorer|optimiser|reduire|augmenter|accelerer|alleger|corriger|regler)"
                    + "|des pistes|quelles pistes|des leviers|quels leviers)([^a-z]|$)");

    public enum Genre { AUCUN, COMPARE, ALTERNATIVE, COMMENT }

    public static Genre genre(String message) {
        if (message == null) return Genre.AUCUN;
        String f = Normalizer.stripAccents(message.toLowerCase(Locale.FRENCH).replace('’', '\''));
        if (ALTERNATIVE.matcher(f).find()) return Genre.ALTERNATIVE;
        if (COMPARE.matcher(f).find()) return Genre.COMPARE;
        if (COMMENT.matcher(f).find()) return Genre.COMMENT;
        return Genre.AUCUN;
    }

    /** Ligne ajoutée au message pour le modèle, ou "". */
    public static String ligne(String message) {
        switch (genre(message)) {
            case COMPARE:
                return "[Il compare : réponds sur le fond. Donne 2 ou 3 différences concrètes (points forts et "
                        + "faibles de chacun, par leur nom), puis ton avis en une phrase. Pas de généralité du "
                        + "genre « c'est dur de trancher ».]\n";
            case ALTERNATIVE:
                return "[Il cherche des alternatives : nomme 2 ou 3 solutions concrètes et réelles (applis, "
                        + "logiciels, services), une demi-phrase sur chacune, puis par quoi commencer. Si tu "
                        + "n'es pas sûr d'un nom, ne l'invente pas.]\n";
            case COMMENT:
                return "[Il demande comment faire : donne 2 ou 3 pistes concrètes et justes (des techniques ou "
                        + "des réglages par leur nom), une phrase sur chacune. Pas de généralité du genre « ça "
                        + "demande de la patience ».]\n";
            default:
                return "";
        }
    }
}
