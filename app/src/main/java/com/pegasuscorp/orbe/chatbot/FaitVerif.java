package com.pegasuscorp.orbe.chatbot;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extraction d'un fait durable par l'E2B, puis vérification STRICTE par le code : rien n'entre
 * dans le carnet sans preuve dans la phrase réellement dite (docs/plan-memoire-nothing.md, 1.3).
 * Classe pure (sans Android) : testée en JVM.
 */
public final class FaitVerif {

    private FaitVerif() {}

    public static final int MAX_MOTS = 20;

    /** Consigne d'extraction : un appel par phrase, température 0. */
    public static String prompt(String prenom, String phrase) {
        String p = prenom == null || prenom.isEmpty() ? "l'utilisateur" : prenom;
        return "Phrase de " + p + " : « " + phrase + " »\n"
                + "Écris le fait durable qu'elle apprend sur " + p + ", ses proches ou ses projets, "
                + "en une phrase à la 3e personne, avec seulement les mots de la phrase "
                + "(remplace « je » par « " + p + " »). Garde les verbes de la phrase : "
                + "n'écris pas « exprime », « apprend » ni « demande ». "
                + "Sont des faits durables : où vit quelqu'un, un goût ou une habitude, le nom ou le métier "
                + "d'un proche, le nom d'un animal, une date d'anniversaire, un achat important, un projet. "
                + "Une question, une demande, un ordre, une recherche, une humeur, un projet du jour "
                + "ou une anecdote n'est pas un fait durable. "
                + "S'il n'y en a pas, écris RIEN.";
    }

    /** Sortie brute du modèle → une phrase propre, ou "" (RIEN). */
    public static String nettoie(String sortie) {
        if (sortie == null) return "";
        String s = sortie.trim();
        int nl = s.indexOf('\n');
        if (nl > 0) s = s.substring(0, nl).trim();
        s = s.replaceFirst("(?i)^(fait( durable)?|r[ée]ponse)\\s*:\\s*", "");
        s = s.replaceAll("^[«\"“'*\\s-]+|[»\"”'*\\s]+$", "").trim();
        if (s.matches("(?i)^rien\\b.*") || s.isEmpty()) return "";
        return s;
    }

    private static final Set<String> MOTS_VIDES = new HashSet<>(ChatbotEngine.MOTS_VIDES);

    static {
        MOTS_VIDES.addAll(Arrays.asList(("il elle ils elles lui leur leurs son sa ses depuis aussi tres "
                + "etait avait sera aura sont etre avoir fait font aime adore deteste possede "
                + "habite vit appelle chez pendant toujours souvent jamais plusieurs beaucoup "
                + "cela celui celle dont avant apres entre autre autres meme memes "
                // verbes d'habillage : ils décrivent la phrase sans rien ajouter (pas « apprend », « demande »)
                + "exprime exprime mentionne mentionnee indique indiquee souhaite souhaitait envisage envisagee "
                + "veut voulait voudrait prefere privilegie hesite pense espere serait seraient considere estime trouve "
                + "prevoit compte croit crois apprend "
                // reformulations sûres d'un nombre de la phrase (« pas dépasser 800 euros » → « budget de 800 euros »)
                + "budget maximum minimum environ "
                // reformulations courantes de Qwen (banc 2026-11-30 : « nommé Hugo », « appelé Rex »,
                // « a pour habitude de boire son café », « fête son anniversaire »)
                + "nomme nommee appele appelee habitude boire fete").split(" ")));
        // « travaille » n'est PAS un mot vide : « mon dernier hiver à l'usine » donnait
        // « Max travaille à l'usine » (faux : il s'en va).
    }

    /** État du moment, pas un fait durable (« à découvert sur son compte », « fatigué »). */
    static final Pattern PASSAGER = Pattern.compile(
            "(^|[^a-z])(a decouvert|fatigue|fatiguee|malade|enerve|enervee|stresse|stressee|de mauvaise humeur"
                    + "|en ce moment|actuellement|aujourd'hui|ce soir|ce matin|cette semaine)([^a-z]|$)");

    private static final Pattern NOMBRE = Pattern.compile("\\d+");
    private static final Pattern MOT = Pattern.compile("[\\p{L}][\\p{L}'’-]*");
    private static final Pattern PERSONNE = Pattern.compile(
            "(^|[^\\p{L}])((je|tu|moi|toi)([^\\p{L}]|$)|[jt]['’])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * @return null si le fait est gardé, sinon la raison du rejet (pour le journal du banc).
     */
    public static String verifie(String fait, String phrase, String prenom, Fiches fiches) {
        if (fait == null || fait.isEmpty()) return "rien";
        String[] mots = fait.trim().split("\\s+");
        if (mots.length > MAX_MOTS) return "trop long";
        if (PERSONNE.matcher(fait).find()) return "je/tu";
        if (fait.contains("[") || fait.contains("]") || fait.contains("?")) return "crochet ou question";
        if (fait.contains("«") || fait.contains("»") || fait.contains("\"")) return "citation";
        if (fold(fait).contains("impression")) return "impression";
        if (PASSAGER.matcher(fold(fait)).find()) return "état passager";
        // Le fait doit garder la personne ou la chose dont parle la phrase (fiche citée) : sinon le
        // modèle a changé de sujet (« Rex a fait des siennes » → « Yannick a fait des siennes »).
        if (fiches != null) {
            java.util.List<Fiches.Entite> citees = fiches.find(Normalizer.normalize(phrase).key);
            if (!citees.isEmpty()) {
                String ff = fold(fait);
                boolean garde = false;
                // La fiche est retrouvée dans le fait par un alias (« Leclerc » → fiche « la F1 »).
                for (Fiches.Entite e : fiches.find(Normalizer.normalize(fait).key)) {
                    for (Fiches.Entite c : citees) if (c.id.equals(e.id)) garde = true;
                }
                for (Fiches.Entite e : citees) {
                    for (String w : fold(e.nom).split("[^a-z0-9]+")) {
                        if (w.length() >= 3 && ff.contains(w)) garde = true;
                    }
                    if (e.role != null && ff.contains(fold(e.role).replaceFirst("^(ta|ton|tes|le|la|les) ", ""))) garde = true;
                }
                if (!garde && !fold(prenom == null ? "" : prenom).isEmpty() && citees.size() > 0
                        && !ff.contains("papa") && !ff.contains("pere")) return "entité perdue";
            }
        }
        String fp = fold(phrase);
        // Nombres : chacun doit être dans la phrase.
        Matcher n = NOMBRE.matcher(fait);
        while (n.find()) {
            if (!Pattern.compile("(?<!\\d)" + n.group() + "(?!\\d)").matcher(fp).find()) return "nombre absent : " + n.group();
        }
        Set<String> connus = nomsConnus(prenom, fiches);
        Set<String> prefixesPhrase = prefixes(fp);
        // Noms propres : dans la phrase, ou prénom, ou nom/alias des fiches.
        Matcher m = MOT.matcher(fait);
        while (m.find()) {
            String w = m.group();
            String fw = fold(w).replaceAll("^(qu|[a-z])'", "");
            if (Character.isUpperCase(w.codePointAt(0)) && fw.length() >= 2 && !MOTS_VIDES.contains(fw)) {
                if (!fp.matches("(?s).*(^|[^a-z])" + Pattern.quote(fw) + "([^a-z]|$).*") && !connus.contains(fw)) {
                    return "nom absent : " + w;
                }
                continue;
            }
            if (fw.length() < 4 || MOTS_VIDES.contains(fw)) continue;
            // Radical : 5 lettres, 4 pour les mots courts (« croit » ↔ « crois », « veut » ↔ « veux »).
            String pre = fw.substring(0, Math.min(fw.length(), fw.length() <= 6 ? 4 : 5));
            if (!prefixesPhrase.contains(pre) && !connus.contains(fw)) return "mot absent : " + w;
        }
        return null;
    }

    /**
     * Le modèle a vu un fait mais l'a reformulé avec des mots absents de la phrase (« Max sait
     * que… », « a le goût de boire… » : Qwen change de tournure d'un passage à l'autre, banc
     * 2026-11-30). Le code garde alors SA phrase, citée : rien d'inventé possible. Seulement pour
     * « mot absent » et « trop long » ; les autres rejets (nombre, nom, entité perdue…) restent.
     *
     * @return le fait de repli, ou null
     */
    public static String repli(String raison, String phrase, String prenom) {
        if (raison == null || phrase == null || phrase.trim().isEmpty()) return null;
        if (!raison.startsWith("mot absent") && !raison.equals("trop long")) return null;
        // Il parle de lui ou d'un proche (« je préfère », « mon voisin ») : pas « Toujours pas de neige ».
        if (!CandidatFilter.PREMIERE_PERSONNE.matcher(fold(phrase)).find()) return null;
        if (SANS_CONTEXTE.matcher(fold(phrase).trim()).find()) return null;
        String p = phrase.trim().replaceAll("[«»\"]", "");
        if (p.split("\\s+").length > 30) return null;
        if (!p.matches("(?s).*[.!…]$")) p = p + ".";
        String qui = prenom == null || prenom.isEmpty() ? "Il" : prenom;
        return qui + " a dit : « " + p + " »";
    }

    private static Set<String> prefixes(String foldedText) {
        Set<String> out = new HashSet<>();
        Matcher m = Pattern.compile("[a-z]+").matcher(foldedText);
        while (m.find()) {
            String w = m.group();
            out.add(w.length() > 5 ? w.substring(0, 5) : w);
            out.add(w.length() > 4 ? w.substring(0, 4) : w);
        }
        return out;
    }

    private static Set<String> nomsConnus(String prenom, Fiches fiches) {
        Set<String> out = new HashSet<>();
        if (prenom != null && !prenom.isEmpty()) out.add(fold(prenom));
        if (fiches != null) {
            for (Fiches.Entite e : fiches.entites) {
                for (String w : fold(e.nom).split("[^a-z0-9]+")) if (!w.isEmpty()) out.add(w);
            }
        }
        return out;
    }

    /**
     * Entité du fait : fiche citée (dans le fait ou la phrase), sinon {@code nouveau:<Nom>} pour un
     * prénom inconnu de la phrase, sinon {@code moi}.
     */
    public static String range(String fait, String phrase, String prenom, Fiches fiches) {
        if (fiches != null) {
            List<Fiches.Entite> e = fiches.find(Normalizer.normalize(fait).key);
            if (e.isEmpty()) e = fiches.find(Normalizer.normalize(phrase).key);
            if (!e.isEmpty()) return e.get(0).id;
        }
        String pf = prenom == null ? "" : fold(prenom);
        Matcher m = MOT.matcher(phrase);
        boolean debut = true;
        while (m.find()) {
            String w = m.group();
            boolean maj = Character.isUpperCase(w.codePointAt(0));
            String fw = fold(w);
            if (maj && !debut && fw.length() >= 3 && !fw.equals(pf) && !MOTS_VIDES.contains(fw)
                    && !PAS_UN_PRENOM.contains(fw)) {
                return "nouveau:" + w;
            }
            debut = false;
        }
        return "moi";
    }

    /** Mots à majuscule qui ne sont pas des personnes (carnet réel 2026-12-01 : « nouveau:Noël »). */
    static final Set<String> PAS_UN_PRENOM = new HashSet<>(Arrays.asList(("noel paques toussaint halloween "
            + "pentecote ascension nouvel saint sainte reveillon lundi mardi mercredi jeudi vendredi samedi "
            + "dimanche janvier fevrier mars avril mai juin juillet aout septembre octobre novembre decembre "
            + "dieu internet").split(" ")));

    /**
     * Phrase qui ne tient pas seule (réponse à Orbe, sujet pronom) : « Oui 🤣 il va faire tourner
     * un modèle » — le « il » (le PC) est perdu une fois citée dans le carnet (carnet réel 2026-12-01).
     */
    static final Pattern SANS_CONTEXTE = Pattern.compile(
            "^\\W*(oui|non|ouais|ouep|nan|ok|okay|ah|oh|bah|ben|bof|exact|exactement|carrement|grave|pareil"
                    + "|d'accord|moi aussi|moi non plus|il|elle|ils|elles|ca|cela|ce|c'est|celui|celle|lui)(?![a-z])");

    /** Verbes à valeur unique : un nouveau fait du même verbe remplace l'ancien. */
    static final Pattern VERBE_UNIQUE = Pattern.compile(
            "(^|[^a-z])(habite|vit|travaille|bosse|s'appelle|conduit|roule en|a \\d+ ans|est ne|est nee|"
                    + "est marie|est mariee|est celibataire|est en couple)([^a-z]|$)");

    /** Le nouveau fait contredit l'ancien (même entité, même verbe à valeur unique, autre texte). */
    public static boolean contredit(Carnet.Fait nouveau, Carnet.Fait ancien) {
        if (!nouveau.entite.equals(ancien.entite)) return false;
        String a = fold(nouveau.texte), b = fold(ancien.texte);
        if (a.equals(b)) return false;
        Matcher ma = VERBE_UNIQUE.matcher(a), mb = VERBE_UNIQUE.matcher(b);
        if (!ma.find() || !mb.find()) return false;
        String va = ma.group(2).replaceAll("\\d+", "N"), vb = mb.group(2).replaceAll("\\d+", "N");
        if (va.startsWith("est ") && vb.startsWith("est ")) return true;   // état civil
        return va.equals(vb);
    }

    /** Ressemblance sans empreinte (mots pleins communs) : repli si mpnet n'est pas là. */
    public static float ressemblance(String a, String b) {
        Set<String> x = ChatbotEngine.contentWords(Normalizer.normalize(a).key);
        Set<String> y = ChatbotEngine.contentWords(Normalizer.normalize(b).key);
        if (x.isEmpty() || y.isEmpty()) return 0f;
        Set<String> inter = new HashSet<>(x);
        inter.retainAll(y);
        Set<String> uni = new HashSet<>(x);
        uni.addAll(y);
        return inter.size() / (float) uni.size();
    }

    static String fold(String s) {
        return Normalizer.stripAccents((s == null ? "" : s).toLowerCase(Locale.FRENCH).replace('’', '\'')
                .replace("œ", "oe").replace("æ", "ae"));
    }
}
