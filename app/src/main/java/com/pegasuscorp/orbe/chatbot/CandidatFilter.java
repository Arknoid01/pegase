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
                    + "|j'hesite|je veux|je voudrais|j'aimerais|je souhaite|je reve|je pense (arreter|changer|quitter|acheter|racheter)"
                    + "|je reflechis a|je ne veux|je suis fan|mon (anniversaire|telephone|metier|travail|projet|reve|boulot"
                    + "|appartement|maison|ordi|ordinateur|dernier|prochain)|c'est mon (dernier|reve|projet)"
                    + "|je prefere|je suis allergique|je ne mange|je mange pas|je ne bois|je possede"
                    + "|mon (frere|pere|fils|chien|chat|cheval|meilleur|pote|ami|copain|patron|associe|voisin|cousin|oncle|neveu|parrain|collegue|beau-frere|grand-pere|papi|tonton)"
                    + "|ma (soeur|mere|fille|chienne|chatte|meilleure|copine|amie|cherie|femme|patronne|associee|voisine|cousine|tante|niece|marraine|collegue|belle-soeur|grand-mere|mamie|tata)"
                    + "|mes (parents|enfants|freres|soeurs|potes|amis|grands-parents))([^a-z]|$)");

    /**
     * Dans un message qui contient aussi une demande (« Aide-moi… », « Propose-moi… », une question),
     * seules ces tournures font un fait durable : goût, rêve, projet, fait de vie. Le reste est le
     * cadrage de la demande (« J'ai 45 minutes devant moi », « Je voudrais une réponse honnête »).
     * Banc d'extraction 2026-11-29 : 8 faux faits sur 8 venaient de ces cadrages.
     */
    static final Pattern FORT = Pattern.compile(
            "(^|[^a-z])(j'aime|j'adore|je deteste|je hais|je suis fan|je prefere|je reve|mon reve|de mes reves"
                    + "|c'est mon reve|je suis allergique|je ne mange|je mange pas|je ne bois|mon anniversaire"
                    + "|je reflechis a|j'hesite entre|j'habite|je vis a|je travaille|je bosse|c'est mon dernier"
                    + "|je pense (arreter|changer|quitter)"
                    + "|j'aimerais (creer|developper|faire|apprendre|monter|lancer|ecrire|ouvrir|devenir|partir|vivre))([^a-z]|$)");

    /** Demande de travail (impératif en tête, « tu peux / peux-tu ») — pas « tu en penses quoi ? ». */
    static final Pattern DEMANDE = Pattern.compile(
            "^(explique|donne|propose|reponds|calcule|aide|dis|resume|consulte|analyse|liste|montre|cherche"
                    + "|verifie|corrige|organise|reorganise|prepare|imagine|ecris|utilise|indique|trouve|fais)\\b"
                    + "|(^|[^a-z])(peux-tu|tu peux|pourrais-tu|tu pourrais|tu peux me)([^a-z]|$)");

    /** Ancres de moment : anecdote du jour, pas un fait durable (le résumé du jour les prendra). */
    static final Pattern EPHEMERE = Pattern.compile(
            "(^|[^a-z])(ce soir|cette nuit|ce matin|cet apres-midi|aujourd'hui|aujourd hui|tout a l'heure|demain"
                    + "|tout de suite|en ce moment|la je|la tout|maintenant je)([^a-z]|$)");

    /**
     * Demande d'action à l'assistant dite à la 1re personne (« Je veux programmer un rappel… ») :
     * pas un fait sur lui (banc 2026-11-30 : « Max veut programmer un rappel »).
     */
    static final Pattern ACTION = Pattern.compile(
            "(^|[^a-z])(rappel|alarme|minuteur|programmer|planifier|agenda|noter|note que|ajoute|supprime"
                    + "|envoie|envoyer|appeler|telephoner a)([^a-z]|$)");

    /** État du moment (argent, humeur) : pas un fait durable. */
    static final Pattern PASSAGER = Pattern.compile(
            "(^|[^a-z])(a decouvert|mince|j'ai pas assez|je suis creve|je suis fatigue|je suis malade)([^a-z]|$)");

    private static final Pattern PHRASES = Pattern.compile("(?<=[.!?…])\\s+|\\n+");

    /** Phrases candidates du message (dans l'ordre). */
    public static List<Phrase> candidats(String message, Fiches fiches, Carnet carnet) {
        List<Phrase> out = new ArrayList<>();
        if (message == null || message.trim().isEmpty() || message.trim().startsWith("[")) return out;
        String[] phrases = PHRASES.split(message.trim());
        boolean demande = false;
        for (String raw : phrases) if (DEMANDE.matcher(fold(raw.trim())).find()) demande = true;
        for (String raw : phrases) {
            String p = raw.trim();
            if (p.isEmpty()) continue;
            Phrase c = evalue(p, fiches, carnet);
            // « Je suis fan de Ferrari depuis des années, tu sais combien coûte l'écurie ? » :
            // la question finale part, le début (affirmation) reste candidat.
            if (c == null && p.endsWith("?") && p.lastIndexOf(", ") > 0) {
                String debut = p.substring(0, p.lastIndexOf(", ")).trim();
                if (debut.indexOf('?') < 0 && PREMIERE_PERSONNE.matcher(fold(debut)).find()) c = evalue(debut, fiches, carnet);
            }
            if (c != null && demande && !FORT.matcher(fold(c.texte)).find()) c = null;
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
        if (PASSAGER.matcher(f).find()) return null;
        if (ACTION.matcher(f).find() && !FORT.matcher(f).find()) return null;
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
