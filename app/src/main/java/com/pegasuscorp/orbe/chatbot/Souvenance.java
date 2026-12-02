package com.pegasuscorp.orbe.chatbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Réponse de mémoire écrite par le code : quand il demande ce qu'il a dit (« Où habite ma sœur
 * déjà ? »), le code cherche la phrase dans la conversation, puis le carnet, puis les fiches, et
 * la donne au modèle comme UNE idée à reformuler (chemin de la banque, que l'E2B tient bien).
 * Banc mémoire 2026-11-29 : avec la phrase dans l'historique ou le fait dans le bloc de rappel,
 * l'E2B répondait « je ne connais pas où elle loge » (3/8 même fil, 1/8 le lendemain) ; Qwen
 * partait sur le web (« une policière narcissiste »). Classe pure, testée en JVM.
 */
public final class Souvenance {

    private Souvenance() {}

    /** Ce que le code a retrouvé. */
    public static final class Trouve {
        /** fil | carnet | fiche */
        public final String source;
        /** Phrase ou fait d'origine. */
        public final String origine;
        /** Idée à reformuler (tournée vers lui : « Tu m'as dit que ta sœur… »). */
        public final String idee;
        public final float score;
        /**
         * Phrase servie si la reformulation du modèle est rejetée : ses mots exacts entre guillemets
         * (« Tu m'as dit tout à l'heure : « Prune elle s'appelle… » »). Une citation garde ses fautes
         * sans gêner ; « Tu m'as dit que aujourd'hui on n'ai allez voir… » se lisait mal (banc 30/11).
         */
        public final String repli;

        Trouve(String source, String origine, String idee, float score) {
            this(source, origine, idee, score, idee);
        }

        Trouve(String source, String origine, String idee, float score, String repli) {
            this.source = source;
            this.origine = origine;
            this.idee = idee;
            this.score = score;
            this.repli = repli != null ? repli : idee;
        }

        /** Décision « moyenne » à une idée : passe par la reformulation de la banque. */
        public ChatbotEngine.Decision decision() {
            ChatbotEngine.Decision d = new ChatbotEngine.Decision("moyenne", "memoire:" + source);
            d.ideas.add(idee);
            d.score = score;
            return d;
        }
    }

    /** Il demande explicitement de se rappeler (marqueur fort). */
    static final Pattern RAPPEL = Pattern.compile(
            "(^|[^a-z])(deja|souviens|rappelles?|tu sais (ou|qui|quand|comment|ce que|si)|je t'ai dit"
                    + "|je t'avais (dit|parle)|s'appelle|il s'appelle|elle s'appelle|comment s'appelle"
                    + "|quel est mon|quelle est ma|quels sont mes|c'est quoi mon|c'est quoi ma|c'est qui mon|c'est qui ma"
                    + "|c'est quand mon|c'est quand ma|tu te rappelles|tu te souviens)([^a-z]|$)");

    /** Question à la première personne (« j'ai acheté quoi », « mon dentiste »). */
    static final Pattern PREMIERE = Pattern.compile("(^|[^a-z])(j'ai|j'avais|je|mon|ma|mes|moi)([^a-z]|$)");

    static final Pattern QUESTION = Pattern.compile(
            "\\?|^(qui|que|quoi|quel|quelle|quels|quelles|quand|ou|comment|pourquoi|combien|est-ce|c'est quoi|c'est qui|tu sais|tu te)\\b");

    /** Mots de la question qui ne disent rien du sujet. */
    private static final Set<String> MOTS_RAPPEL = new HashSet<>(Arrays.asList(
            "souvi", "rappe", "sais", "conna", "memoi", "retenu", "avais", "parle", "bient", "exact", "prena",
            "chose", "quelq", "truc", "trucs"));

    /** Proches, animaux : un mot qui à lui seul désigne le sujet (poids 2). */
    private static final Set<String> PROCHES = new HashSet<>(Arrays.asList(
            "soeur", "frere", "pere", "mere", "papa", "maman", "cousi", "oncle", "tante", "voisi", "ami", "amie",
            "copai", "copin", "cheri", "femme", "mari", "fils", "fille", "neveu", "niece", "patro", "colle",
            "chien", "chat", "cheva", "meill", "parra", "marra", "grand", "beau", "belle"));

    private static final Pattern MOT = Pattern.compile("[a-z0-9]+");

    /** Racines (5 lettres) des mots pleins d'un texte replié. */
    static Set<String> racines(String texteReplie) {
        Set<String> out = new HashSet<>();
        Matcher m = MOT.matcher(texteReplie);
        while (m.find()) {
            String w = m.group();
            if (w.length() < 3 || ChatbotEngine.MOTS_VIDES.contains(w)) continue;
            if (w.length() == 3 && !PROCHES.contains(w)) continue;
            out.add(w.length() > 5 ? w.substring(0, 5) : w);
        }
        return out;
    }

    /** Prénoms écrits avec une majuscule ailleurs qu'en tête (« Théo ») → racines repliées. */
    static Set<String> noms(String texte) {
        Set<String> out = new HashSet<>();
        Matcher m = Pattern.compile("[\\p{L}]+").matcher(texte);
        boolean debut = true;
        while (m.find()) {
            String w = m.group();
            if (!debut && Character.isUpperCase(w.codePointAt(0)) && w.length() >= 3) {
                String f = fold(w);
                out.add(f.length() > 5 ? f.substring(0, 5) : f);
            }
            debut = false;
        }
        return out;
    }

    /** La question demande un nom (« son prénom », « il s'appelle comment »). */
    static final Pattern DEMANDE_NOM = Pattern.compile("(^|[^a-z])(prenom|nom|s'appelle|appelle)([^a-z]|$)");

    /** Score d'une source pour la question ; 0 si elle ne convient pas. */
    static float score(Set<String> q, Set<String> nomsQ, boolean marqueur, String source) {
        return score(q, nomsQ, marqueur, source, false);
    }

    static float score(Set<String> q, Set<String> nomsQ, boolean marqueur, String source, boolean veutNom) {
        if (q.isEmpty()) return 0f;
        // Il demande un prénom : la source doit en contenir un (« Je vais voir ma tante » ne dit pas son nom).
        if (veutNom && noms(source).isEmpty() && !fold(source).contains("s'appelle")) return 0f;
        Set<String> s = racines(fold(source));
        // Il nomme un proche (« mon frère ») : la source doit parler de ce proche (banc 2026-11-30 :
        // « Comment s'appelle mon frère ? » → fiche Skyrim « sa compagne s'appelle Saphir »).
        boolean procheDemande = false, procheTrouve = false;
        for (String w : q) {
            if (!PROCHES.contains(w)) continue;
            procheDemande = true;
            if (s.contains(w)) procheTrouve = true;
        }
        if (procheDemande && !procheTrouve) return 0f;
        int trouves = 0;
        float poids = 0f;
        for (String w : q) {
            if (!s.contains(w)) continue;
            trouves++;
            poids += PROCHES.contains(w) || nomsQ.contains(w) ? 2f : 1f;
        }
        if (trouves == 0) return 0f;
        boolean fort = poids >= 2f && trouves * 2 >= q.size();
        boolean court = q.size() <= 2 && marqueur;
        if (!fort && !court) return 0f;
        return poids + trouves / (float) q.size();
    }

    /** C'est une question de rappel (marqueur fort ou question à la 1re personne). */
    public static boolean estQuestion(String message) {
        if (message == null) return false;
        String f = fold(message.trim());
        return QUESTION.matcher(f).find();
    }

    /**
     * @param messagesAvant ses messages de cette conversation, du plus ancien au plus récent
     *                      (sans le message en cours)
     * @param carnet        peut être null
     * @param fiches        peut être null
     * @param jourCourant   « AAAA-MM-JJ » du jour (pour « tout à l'heure » / « le 29/11 »)
     */
    public static Trouve cherche(String message, List<String> messagesAvant, Carnet carnet, Fiches fiches,
            String prenom, String jourCourant) {
        if (message == null || !estQuestion(message)) return null;
        String f = fold(message.trim());
        boolean marqueur = RAPPEL.matcher(f).find() || PREMIERE.matcher(f).find();
        Set<String> q = racines(f);
        q.removeAll(MOTS_RAPPEL);
        Set<String> nomsQ = noms(message);
        boolean veutNom = DEMANDE_NOM.matcher(f).find();
        q.remove("preno");
        Trouve best = null;
        // 1. Ce qu'il a dit dans cette conversation (le plus récent d'abord, à score égal).
        if (messagesAvant != null) {
            for (int i = messagesAvant.size() - 1; i >= 0; i--) {
                String p = messagesAvant.get(i);
                if (p == null || p.trim().isEmpty() || estQuestion(p)) continue;
                for (String phrase : p.trim().split("(?<=[.!…])\\s+")) {
                    float sc = score(q, nomsQ, marqueur, phrase, veutNom);
                    if (sc > 0 && (best == null || sc > best.score)) {
                        String utile = depuisClauseUtile(phrase, q, nomsQ);
                        best = new Trouve("fil", utile, "Tu m'as dit tout à l'heure " + queDe(deuxieme(utile)), sc,
                                "Tu m'as dit tout à l'heure : " + citation(utile));
                    }
                }
            }
        }
        if (best != null) return best;
        // 2. Carnet (phrase d'origine si elle existe, sinon le fait).
        if (carnet != null) {
            for (Carnet.Fait fa : carnet.faitsActifs()) {
                String src = fa.phraseSource != null && !fa.phraseSource.trim().isEmpty() ? fa.phraseSource : null;
                String txt = src != null ? src : fa.texte;
                float sc = Math.max(score(q, nomsQ, marqueur, txt, veutNom), score(q, nomsQ, marqueur, fa.texte, veutNom));
                if (sc > 0 && (best == null || sc > best.score)) {
                    String quand = fa.date == null || fa.date.isEmpty() || fa.date.equals(jourCourant)
                            ? "tout à l'heure" : "le " + dateCourte(fa.date);
                    String corps = src != null ? deuxieme(src) : troisiemeVersDeuxieme(fa.texte, prenom);
                    best = new Trouve("carnet", txt, "Tu m'as dit " + quand + " " + queDe(corps), sc,
                            src != null ? "Tu m'as dit " + quand + " : " + citation(src) : null);
                }
            }
        }
        if (best != null) return best;
        // 3. Fiches (déjà écrites à la 2e personne : « Léa, ta chérie », « il est médecin »).
        if (fiches != null) {
            for (Fiches.Entite e : fiches.entites) {
                String qui = e.role.isEmpty() ? e.nom : e.nom + ", " + e.role;
                List<String> cands = new ArrayList<>();
                cands.add(qui);
                for (String fait : e.faits) cands.add(qui + " : " + fait);
                for (String c : cands) {
                    String avecAlias = c + " " + String.join(" ", aliasDe(e));
                    float sc = score(q, nomsQ, marqueur, avecAlias, veutNom);
                    if (sc > 0 && (best == null || sc > best.score)) {
                        best = new Trouve("fiche", c, ideeFiche(e, c.equals(qui) ? null : c.substring(qui.length() + 3)), sc);
                    }
                }
            }
        }
        return best;
    }

    /**
     * Idée tirée d'une fiche, dite naturellement : « Eva a une fille, Jade. » plutôt que
     * « Eva, ton amie d'enfance : Eva a une fille, Jade (la fille d'Eva, pas la tienne). »
     * Les parenthèses des fiches sont des notes pour les modèles : retirées.
     */
    static String ideeFiche(Fiches.Entite e, String fait) {
        String role = e.role == null ? "" : e.role.trim();
        if (fait == null) {
            return "D'après ce que je sais, " + e.nom + (role.isEmpty() ? "" : ", c'est " + role) + ".";
        }
        String f = fait.replaceAll("\\s*\\([^)]*\\)", "").trim().replaceAll("[.!…]+$", "");
        if (!f.isEmpty() && !fold(f).startsWith(fold(e.nom))) {
            f = e.nom + (role.isEmpty() ? "" : " (" + role + ")") + " : " + f;
        }
        return "D'après ce que je sais, " + (f.isEmpty() ? e.nom : f) + ".";
    }

    private static List<String> aliasDe(Fiches.Entite e) {
        List<String> out = new ArrayList<>();
        out.add(e.nom);
        if (!e.role.isEmpty()) out.add(e.role);
        return out;
    }

    /**
     * Il demande de se rappeler quelque chose de lui (« comment s'appelle mon frère ? »), rien n'a
     * été trouvé et aucune fiche n'est citée : le code avoue ne pas savoir (sans modèle).
     */
    public static boolean sansTrace(String message, boolean ficheCitee) {
        if (message == null || ficheCitee || !estQuestion(message)) return false;
        String f = fold(message.trim());
        return RAPPEL.matcher(f).find() && Pattern.compile("(^|[^a-z])(mon|ma|mes|j'ai|je)([^a-z]|$)").matcher(f).find();
    }

    public static final String[] SANS_TRACE = {
            "Ça, tu ne m'as pas encore dit, je crois. Tu me racontes ?",
            "Je ne sais pas : tu ne m'en as jamais parlé, il me semble.",
            "Aucun souvenir de ça, tu ne m'as pas dit. Tu me le dis ?",
    };

    /** « « Prune elle s'appelle, on la récupère la semaine prochaine ». » (majuscule, sans point final). */
    static String citation(String phrase) {
        String p = phrase.trim().replaceAll("[.!…\\s]+$", "").replaceAll("\\s*,\\s*", ", ");
        if (p.isEmpty()) return "« »";
        p = Character.toUpperCase(p.charAt(0)) + p.substring(1);
        return "« " + p + " ».";
    }

    /**
     * Sans les propositions de tête qui ne parlent pas du sujet (« Bas pas grand-chose, aujourd'hui on
     * est allés voir le chat… » → « aujourd'hui on est allés voir le chat… », journal 2026-11-30).
     */
    static String depuisClauseUtile(String phrase, Set<String> q, Set<String> nomsQ) {
        String[] parts = phrase.trim().split("\\s*,\\s*");
        if (parts.length < 2) return phrase.trim();
        for (int i = 0; i < parts.length; i++) {
            Set<String> r = racines(fold(parts[i]));
            boolean utile = false;
            for (String w : q) if (r.contains(w)) utile = true;
            if (!utile && !noms(parts[i]).isEmpty()) utile = true;
            if (utile) {
                if (i == 0) return phrase.trim();
                String reste = String.join(", ", java.util.Arrays.copyOfRange(parts, i, parts.length));
                return reste.isEmpty() ? phrase.trim() : reste;
            }
        }
        return phrase.trim();
    }

    /** La reformulation nie le souvenir qu'on vient de lui donner. */
    static final Pattern DENI = Pattern.compile(
            "(^|[^a-z])(jamais parle|n'en a jamais|aucune idee|aucune trace|pas de trace|je ne sais pas"
                    + "|pas d'autre info|pas d'info|je ne me souviens|je n'ai pas d'info|je ne connais pas"
                    + "|tu ne m'as (pas|jamais))([^a-z]|$)");

    /** Mots de l'habillage de l'idée (« Tu m'as dit tout à l'heure que… », « D'après ce que je sais »). */
    private static final Set<String> HABILLAGE = new HashSet<>(Arrays.asList(
            "heure", "tout", "dit", "apres", "sais", "comme", "prefe", "aimes", "adore"));

    /** Négations du fait (« sans sucre ») : mots vides pour {@link #racines}, mais ils changent le sens. */
    private static final Pattern NEGATION = Pattern.compile("(^|[^a-z])(sans|jamais|plus|pas)([^a-z]|$)");

    /**
     * La reformulation du modèle garde-t-elle le souvenir ? Non si elle le nie, ou si elle perd plus
     * de la moitié des mots de la réponse (ceux de l'idée absents de la question). Banc 2026-11-30 :
     * Qwen « on n'en a jamais parlé » (café sans sucre), « un petit doute sur Zoé » ; E2B « je n'ai
     * pas d'autre info » (Théo à Lyon). Non → l'idée du code est servie telle quelle.
     */
    public static boolean reformulationFidele(String sortie, String idee, String question) {
        if (sortie == null || sortie.trim().isEmpty()) return false;
        String fo = fold(sortie);
        if (DENI.matcher(fo).find()) return false;
        Matcher neg = NEGATION.matcher(fold(idee));
        while (neg.find()) {
            String n = neg.group(2);
            Pattern pn = Pattern.compile("(^|[^a-z])" + n + "([^a-z]|$)");
            if (!pn.matcher(fold(question == null ? "" : question)).find() && !pn.matcher(fo).find()) return false;
        }
        Set<String> utiles = racines(fold(idee));
        utiles.removeAll(racines(fold(question == null ? "" : question)));
        utiles.removeAll(HABILLAGE);
        if (utiles.isEmpty()) return true;
        Set<String> dits = racines(fo);
        int gardes = 0;
        for (String w : utiles) if (dits.contains(w)) gardes++;
        if (gardes * 2 >= utiles.size()) return true;
        // Longue phrase d'origine (> 6 mots utiles) : tous ses prénoms + un tiers des mots suffisent
        // (« on vient d'adopter Prune, on la récupère la semaine prochaine » était refusé).
        if (utiles.size() > 6 && gardes * 3 >= utiles.size()) {
            for (String n : noms(idee)) if (!dits.contains(n)) return false;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ personnes

    private static final String[][] PREMIERE_VERS_DEUXIEME = {
            {"j'ai", "tu as"}, {"je suis", "tu es"}, {"j'étais", "tu étais"}, {"j'avais", "tu avais"},
            {"je vais", "tu vas"}, {"je peux", "tu peux"}, {"je veux", "tu veux"}, {"je fais", "tu fais"},
            {"je dois", "tu dois"}, {"je sais", "tu sais"}, {"je vis", "tu vis"}, {"je prends", "tu prends"},
            {"je pars", "tu pars"}, {"je sors", "tu sors"}, {"je me", "tu te"}, {"je m'", "tu t'"},
    };

    /** « Ma sœur Clara habite à Nantes » → « ta sœur Clara habite à Nantes » (au mieux). */
    public static String deuxieme(String phrase) {
        String s = phrase.trim().replace('’', '\'');
        for (String[] r : PREMIERE_VERS_DEUXIEME) {
            s = Pattern.compile("(?<![\\p{L}'])" + Pattern.quote(r[0]) + "(?![\\p{L}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                    .matcher(s).replaceAll(Matcher.quoteReplacement(r[1]));
        }
        // je + verbe en -e : « je préfère » → « tu préfères » ; « j'aime » → « tu aimes ».
        s = Pattern.compile("(?<![\\p{L}'])(?:je |j')([\\p{L}]+e)(?![\\p{L}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(s).replaceAll("tu $1s");
        s = Pattern.compile("(?<![\\p{L}'])(?:je |j')(?=[\\p{L}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(s).replaceAll("tu ");
        String[][] mots = {{"mon", "ton"}, {"ma", "ta"}, {"mes", "tes"}, {"moi", "toi"}, {"me", "te"}};
        for (String[] r : mots) {
            s = Pattern.compile("(?<![\\p{L}'])" + r[0] + "(?![\\p{L}'])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                    .matcher(s).replaceAll(r[1]);
        }
        s = Pattern.compile("(?<![\\p{L}'])m'(?=[\\p{L}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(s).replaceAll("t'");
        if (!s.isEmpty() && Character.isUpperCase(phrase.trim().charAt(0))) s = Character.toUpperCase(s.charAt(0)) + s.substring(1);
        return s;
    }

    private static final String[][] VERBES_3E = {
            {"a", "as"}, {"est", "es"}, {"va", "vas"}, {"fait", "fais"}, {"peut", "peux"}, {"veut", "veux"},
            {"doit", "dois"}, {"sait", "sais"}, {"vit", "vis"}, {"dit", "dis"}, {"prend", "prends"}, {"avait", "avais"},
            {"était", "étais"}, {"s'est", "t'es"},
    };

    /** « Max préfère le café sans sucre » → « tu préfères le café sans sucre » (repli sans phrase d'origine). */
    static String troisiemeVersDeuxieme(String fait, String prenom) {
        String s = fait.trim();
        if (prenom == null || prenom.isEmpty() || !s.startsWith(prenom + " ")) return s;
        String reste = s.substring(prenom.length() + 1);
        int sp = reste.indexOf(' ');
        String verbe = sp > 0 ? reste.substring(0, sp) : reste;
        String suite = sp > 0 ? reste.substring(sp) : "";
        String v2 = null;
        for (String[] r : VERBES_3E) if (r[0].equals(verbe)) v2 = r[1];
        if (v2 == null) v2 = verbe.endsWith("e") ? verbe + "s" : verbe;
        suite = suite.replaceAll("(?<![\\p{L}])son(?![\\p{L}])", "ton").replaceAll("(?<![\\p{L}])sa(?![\\p{L}])", "ta")
                .replaceAll("(?<![\\p{L}])ses(?![\\p{L}])", "tes");
        return "tu " + v2 + suite;
    }

    /** « que » + corps (élision « qu'il », « qu'elle », « qu'un »), sans point final, puis « . ». */
    static String queDe(String corps) {
        String s = corps.trim().replaceAll("[.!…]+$", "");
        String premier = s.split("\\s+")[0].toLowerCase(Locale.FRENCH);
        if (Arrays.asList("tu", "ton", "ta", "tes", "le", "la", "les", "un", "une", "des", "il", "elle", "on").contains(premier)) {
            s = Character.toLowerCase(s.charAt(0)) + s.substring(1);
        }
        boolean elision = s.matches("(?i)^(il|elle|ils|elles|on|un|une)\\b.*")
                || s.matches("(?iu)^[aeiouâàéèêîïôû].*");   // « qu'aujourd'hui », « qu'avec »
        return (elision ? "qu'" : "que ") + s + ".";
    }

    static String dateCourte(String iso) {
        // « 2026-11-29 » → « 29/11 »
        if (iso == null || iso.length() < 10) return iso == null ? "" : iso;
        return iso.substring(8, 10) + "/" + iso.substring(5, 7);
    }

    static String fold(String s) {
        return Normalizer.stripAccents((s == null ? "" : s).toLowerCase(Locale.FRENCH).replace('’', '\'')
                .replace("œ", "oe").replace("æ", "ae"));
    }
}
