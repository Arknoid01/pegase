package com.pegasuscorp.orbe.chatbot;

import com.pegasuscorp.orbe.memory.EphemeralMemoryFilter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Choix, par le code et pendant la discussion (≈ 0 ms, aucun appel au modèle), des phrases de
 * l'utilisateur qui méritent une extraction de fait plus tard (écran éteint, en charge).
 * Voir docs/plan-memoire-nothing.md, étape 1.2.
 */
public final class CandidatFilter {

    private CandidatFilter() {}

    public static final int MIN_MOTS = 5;
    public static final int MAX_MOTS = 40;

    /** Phrase candidate et entités des fiches qu'elle cite. */
    public static final class Phrase {
        public final String texte;
        public final List<String> entites;

        Phrase(String texte, List<String> entites) {
            this.texte = texte;
            this.entites = entites;
        }
    }

    /** Il parle de lui avec un verbe d'état ou de vie (liste fermée, texte replié). */
    static final Pattern PREMIERE_PERSONNE = Pattern.compile(
            "(^|[^a-z])(j'ai|je suis|j'etais|j'aime|j'adore|je deteste|je hais|j'habite|je vis|je travaille|je bosse"
                    + "|j'achete|je commence|j'arrete|je finis|je sors avec|je prevois|je compte|je demenage"
                    + "|je me suis (mis|remis|lance|inscrit|marie|pacse|fait)|je joue|je fais du|je fais de la"
                    + "|j'hesite|je veux|je voudrais|je souhaite|je reve|je pense (arreter|changer|quitter|acheter|racheter)"
                    + "|je reflechis a|je ne veux|je suis fan|mon (anniversaire|telephone|metier|travail|projet|reve|boulot"
                    + "|appartement|maison|ordi|ordinateur|dernier|prochain)|c'est mon (dernier|reve|projet)"
                    + "|je prefere|je suis allergique|je ne mange|je mange pas|je ne bois|je possede"
                    + "|mon (frere|pere|fils|chien|chat|cheval|meilleur|pote|ami|copain|patron|associe|voisin)"
                    + "|ma (soeur|mere|fille|chienne|chatte|meilleure|copine|amie|cherie|femme|patronne|associee|voisine)"
                    + "|mes (parents|enfants|freres|soeurs|potes|amis|grands-parents))([^a-z]|$)");

    /** Ancres de moment : anecdote du jour, pas un fait durable (le résumé du jour les prendra). */
    static final Pattern EPHEMERE = Pattern.compile(
            "(^|[^a-z])(ce soir|cette nuit|ce matin|cet apres-midi|aujourd'hui|aujourd hui|tout a l'heure|demain"
                    + "|tout de suite|en ce moment|la je|la tout|maintenant je)([^a-z]|$)");

    private static final Pattern PHRASES = Pattern.compile("(?<=[.!?…])\\s+|\\n+");

    /** Phrases candidates du message (dans l'ordre). */
    public static List<Phrase> candidats(String message, Fiches fiches, Carnet carnet) {
        List<Phrase> out = new ArrayList<>();
        if (message == null || message.trim().isEmpty() || message.trim().startsWith("[")) return out;
        for (String raw : PHRASES.split(message.trim())) {
            String p = raw.trim();
            if (p.isEmpty()) continue;
            Phrase c = evalue(p, fiches, carnet);
            if (c != null) out.add(c);
        }
        return out;
    }

    /** La phrase seule : candidate ou null. */
    public static Phrase evalue(String phrase, Fiches fiches, Carnet carnet) {
        String p = phrase.trim();
        int mots = p.split("\\s+").length;
        if (mots < MIN_MOTS || mots > MAX_MOTS) return null;
        if (EphemeralMemoryFilter.isRequestOrQuestion(p)) return null;
        if (EphemeralMemoryFilter.isSensitiveMemory(p)) return null;
        if (EphemeralMemoryFilter.isNoise(p)) return null;
        String f = fold(p);
        if (EPHEMERE.matcher(f).find()) return null;
        List<String> ents = new ArrayList<>();
        if (fiches != null) {
            String key = Normalizer.normalize(p).key;
            for (Fiches.Entite e : fiches.findInOrder(key)) ents.add(e.id);
        }
        if (ents.isEmpty() && !PREMIERE_PERSONNE.matcher(f).find()) return null;
        if (carnet != null && carnet.connait(p)) return null;
        return new Phrase(p, ents);
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\'')
                .replace("œ", "oe").replace("æ", "ae"));
    }
}
