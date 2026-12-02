package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Problèmes chiffrés en phrases : le code fait les calculs, le modèle les explique.
 * Audit 2026-11-26 : « 150 € de budget, trois articles… » → total juste puis « tu peux acheter le
 * quatrième article à 30 €, mais non, tu dépasserais » ; trésorerie sur 6 mois → « Je n'ai pas
 * réussi » ; investissement B (3 000 €) jugé accessible malgré 1 000 € de réserve obligatoire.
 * Trois formes reconnues : budget + liste de prix, trésorerie mensuelle, options (A, B, C) avec
 * coût, gain mensuel, risque et éventuelle réserve. Classe pure.
 */
public final class Calculs {

    private Calculs() {}

    /** Montant en euros : « 12 000 € », « 39,90 € », « 1 000 euros ». */
    static final String MONTANT = "(\\d{1,3}(?:[ \\u00A0\\u202F.]\\d{3})+(?:,\\d+)?|\\d+(?:,\\d+)?)";
    static final Pattern EUROS = Pattern.compile(MONTANT + "\\s*(?:€|euros?)");

    static double nombre(String s) {
        return Double.parseDouble(s.replaceAll("[ \\u00A0\\u202F.]", "").replace(',', '.'));
    }

    /** « 123,20 € », « 12 000 € », « 26,80 € » (espace fine insécable pour les milliers). */
    static String eur(double v) {
        long cents = Math.round(v * 100);
        boolean neg = cents < 0;
        cents = Math.abs(cents);
        long ent = cents / 100;
        String s = String.valueOf(ent);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append(' ');
            b.append(s.charAt(i));
        }
        if (cents % 100 != 0) b.append(',').append(String.format(Locale.ROOT, "%02d", cents % 100));
        return (neg ? "−" : "") + b + " €";
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }

    // =====================================================================================
    // 1. Budget + articles
    // =====================================================================================

    static final Pattern BUDGET = Pattern.compile(
            MONTANT + "\\s*(?:€|euros?) de budget|budget (?:de |d'environ |total de )?" + MONTANT + "\\s*(?:€|euros?)"
                    + "|(?:pas|sans) depasser (?:les |mes )?" + MONTANT + "\\s*(?:€|euros?)");
    static final Pattern RESPECTIVEMENT = Pattern.compile("respectivement([^.\\n]*)");
    static final Pattern EXTRA = Pattern.compile(
            "(?:quatrieme|cinquieme|sixieme|autre|nouvel|dernier|supplementaire|un de plus)[a-z ]{0,20}? a "
                    + MONTANT + "\\s*(?:€|euros?)");

    public static final class Budget {
        public final double budget;
        public final List<Double> prix = new ArrayList<>();
        public final Double extra;
        Budget(double budget, Double extra) {
            this.budget = budget;
            this.extra = extra;
        }
        public double total() {
            double t = 0;
            for (double p : prix) t += p;
            return t;
        }
        public double reste() {
            return budget - total();
        }
        public boolean extraPasse() {
            return extra != null && extra <= reste() + 1e-9;
        }
    }

    static Budget budget(String message) {
        String f = fold(message);
        Matcher mb = BUDGET.matcher(f);
        if (!mb.find()) return null;
        String b = mb.group(1) != null ? mb.group(1) : mb.group(2) != null ? mb.group(2) : mb.group(3);
        Double extra = null;
        Matcher me = EXTRA.matcher(f);
        int extraAt = -1;
        if (me.find()) {
            extra = nombre(me.group(1));
            extraAt = me.start(1);
        }
        Budget out = new Budget(nombre(b), extra);
        Matcher mr = RESPECTIVEMENT.matcher(f);
        if (mr.find()) {
            Matcher m = EUROS.matcher(mr.group(1));
            while (m.find()) out.prix.add(nombre(m.group(1)));
        } else {
            // Montants hors budget et hors article en plus, dans une phrase qui parle d'articles.
            for (String phrase : f.split("(?<=[.!?\\n])")) {
                if (!phrase.matches("(?s).*(article|objet|produit|coutant|coute|acheter).*")) continue;
                Matcher m = EUROS.matcher(phrase);
                int base = f.indexOf(phrase);
                while (m.find()) {
                    int at = base + m.start(1);
                    if (at == mb.start(1) || at == mb.start(2) || at == mb.start(3) || at == extraAt) continue;
                    out.prix.add(nombre(m.group(1)));
                }
            }
        }
        return out.prix.isEmpty() ? null : out;
    }

    static String ligneBudget(Budget b) {
        StringBuilder s = new StringBuilder("[Calculs exacts faits par le code : total = ");
        for (int i = 0; i < b.prix.size(); i++) {
            if (i > 0) s.append(" + ");
            s.append(eur(b.prix.get(i)));
        }
        s.append(" = ").append(eur(b.total())).append(" ; ");
        if (b.reste() >= 0) {
            s.append("il reste ").append(eur(b.budget)).append(" − ").append(eur(b.total())).append(" = ").append(eur(b.reste()));
        } else {
            s.append("budget dépassé de ").append(eur(-b.reste()));
        }
        if (b.extra != null) {
            s.append(" ; article à ").append(eur(b.extra)).append(" : ");
            if (b.extraPasse()) {
                s.append("OUI, il passe (il resterait ").append(eur(b.reste() - b.extra)).append(")");
            } else {
                s.append("NON, il ne passe pas (il manquerait ").append(eur(b.extra - Math.max(0, b.reste()))).append(")");
            }
        }
        return s.append(". Reprends ces chiffres tels quels et conclus clairement, sans te contredire.]\n").toString();
    }

    // =====================================================================================
    // 2. Trésorerie mois par mois
    // =====================================================================================

    static final Pattern TRESO = Pattern.compile(MONTANT + "\\s*(?:€|euros?) de tresorerie|tresorerie de " + MONTANT);
    static final Pattern DEPENSE = Pattern.compile("depense[a-z]* " + MONTANT + "\\s*(?:€|euros?) (?:par mois|mensuel)");
    static final Pattern REVENU = Pattern.compile(
            "(?:genere|gagne|encaisse)[a-z]* " + MONTANT + "\\s*(?:€|euros?) (?:de revenus? |de chiffre d'affaires )?(?:par mois|mensuels?)");
    static final Pattern INVEST = Pattern.compile("investissement de " + MONTANT + "\\s*(?:€|euros?)");
    static final Pattern GAIN_INVEST = Pattern.compile("(?:augmenter|augmente|ajouter|rapporter)[a-z ]{0,20}? de " + MONTANT
            + "\\s*(?:€|euros?) par mois");
    static final Pattern HORIZON = Pattern.compile(
            "(?:sur|pendant) les (\\d+|deux|trois|quatre|cinq|six|sept|huit|neuf|dix|douze) (?:prochains |premiers )?mois");

    public static final class Treso {
        public final double depart, depense, revenu, invest, gain;
        public final int mois;
        Treso(double depart, double depense, double revenu, double invest, double gain, int mois) {
            this.depart = depart;
            this.depense = depense;
            this.revenu = revenu;
            this.invest = invest;
            this.gain = gain;
            this.mois = mois;
        }
        /** Solde à la fin du mois {@code m} (1…), avec ou sans investissement. */
        public double solde(int m, boolean avec) {
            double t = depart;
            for (int i = 1; i <= m; i++) {
                t += revenu - depense;
                if (avec) {
                    if (i == 1) t -= invest;          // hypothèse : payé le 1er mois
                    else t += gain;                   // gain à partir du mois suivant
                }
            }
            return t;
        }
        /** Premier mois où le scénario avec investissement fait au moins aussi bien, et mieux. */
        public int moisEgal() {
            for (int m = 1; m <= 240; m++) if (solde(m, true) >= solde(m, false) - 1e-9) return m;
            return -1;
        }
    }

    static int entier(String s) {
        String[] mots = {"zero", "un", "deux", "trois", "quatre", "cinq", "six", "sept", "huit", "neuf", "dix", "onze", "douze"};
        for (int i = 0; i < mots.length; i++) if (mots[i].equals(s)) return i;
        return Integer.parseInt(s);
    }

    static Treso treso(String message) {
        String f = fold(message);
        Matcher mt = TRESO.matcher(f), md = DEPENSE.matcher(f), mr = REVENU.matcher(f);
        if (!mt.find() || !md.find() || !mr.find()) return null;
        double inv = 0, gain = 0;
        Matcher mi = INVEST.matcher(f), mg = GAIN_INVEST.matcher(f), mh = HORIZON.matcher(f);
        if (mi.find()) inv = nombre(mi.group(1));
        if (mg.find()) gain = nombre(mg.group(1));
        int mois = mh.find() ? entier(mh.group(1)) : 6;
        return new Treso(nombre(mt.group(1) != null ? mt.group(1) : mt.group(2)), nombre(md.group(1)),
                nombre(mr.group(1)), inv, gain, Math.max(1, Math.min(24, mois)));
    }

    static String ligneTreso(Treso t) {
        StringBuilder s = new StringBuilder("[Calculs exacts faits par le code (hypothèses : investissement payé le 1er mois, "
                + "gain à partir du 2e) : solde mensuel sans investissement = ")
                .append(eur(t.revenu - t.depense)).append(". Fin de mois, sans → avec : ");
        for (int m = 1; m <= t.mois; m++) {
            if (m > 1) s.append(" ; ");
            s.append("mois ").append(m).append(" : ").append(eur(t.solde(m, false))).append(" → ").append(eur(t.solde(m, true)));
        }
        if (t.invest > 0 && t.gain > 0) {
            int eg = t.moisEgal();
            s.append(". Les deux scénarios se rejoignent au mois ").append(eg)
                    .append(", l'investissement devient intéressant à partir du mois ").append(eg + 1)
                    .append(eg > t.mois ? " (après la période demandée)" : "");
        }
        return s.append(". Reprends ces chiffres tels quels et dis les hypothèses.]\n").toString();
    }

    // =====================================================================================
    // 3. Options A / B / C (coût, gain mensuel, durée, risque) et réserve
    // =====================================================================================

    static final Pattern OPTION = Pattern.compile(
            "(investissement|projet|option|offre|fournisseur) ([a-e])\\s*:\\s*([^.]*?)(?=(?:investissement|projet|option|offre|fournisseur) [a-e]\\s*:|\\.|$)");
    static final Pattern COUT = Pattern.compile("(?:cout|mise(?: initiale)?|prix|investissement)\\s*:?\\s*(?:de )?" + MONTANT);
    static final Pattern GAIN = Pattern.compile("(?:gain|revenus?)(?: mensuels?| esperes?)?\\s*:?\\s*" + MONTANT
            + "\\s*(?:€|euros?)\\s*(?:/ ?mois|par mois)?");
    static final Pattern DUREE = Pattern.compile("duree(?: prevue)?\\s*:?\\s*(\\d+) mois");
    static final Pattern RISQUE = Pattern.compile("risque[^,;]*?(\\d+(?:,\\d+)?)\\s*%");
    static final Pattern DISPO = Pattern.compile("(?:tu disposes de|je dispose de|dispose de|j'ai|tu as|possede) " + MONTANT + "\\s*(?:€|euros?)");
    static final Pattern RESERVE = Pattern.compile("(?:au moins |minimum )?" + MONTANT + "\\s*(?:€|euros?) de reserve|reserve (?:de |d'au moins )" + MONTANT);

    public static final class Option {
        public final String nom;
        public final double cout, gain, risque;
        public final int duree;
        Option(String nom, double cout, double gain, int duree, double risque) {
            this.nom = nom;
            this.cout = cout;
            this.gain = gain;
            this.duree = duree;
            this.risque = risque;
        }
    }

    static List<Option> options(String message) {
        String f = fold(message);
        List<Option> out = new ArrayList<>();
        Matcher m = OPTION.matcher(f);
        while (m.find()) {
            String corps = m.group(3);
            Matcher mc = COUT.matcher(corps), mg = GAIN.matcher(corps), md = DUREE.matcher(corps), mr = RISQUE.matcher(corps);
            if (!mc.find() || !mg.find()) continue;
            out.add(new Option(Character.toUpperCase(m.group(1).charAt(0)) + m.group(1).substring(1) + " "
                    + m.group(2).toUpperCase(Locale.ROOT), nombre(mc.group(1)), nombre(mg.group(1)),
                    md.find() ? Integer.parseInt(md.group(1)) : 0, mr.find() ? nombre(mr.group(1)) / 100.0 : 0));
        }
        return out.size() >= 2 ? out : new ArrayList<>();
    }

    static String ligneOptions(List<Option> opts, String message) {
        String f = fold(message);
        Matcher md = DISPO.matcher(f), mr = RESERVE.matcher(f);
        Double dispo = md.find() ? nombre(md.group(1)) : null;
        Double reserve = mr.find() ? nombre(mr.group(1) != null ? mr.group(1) : mr.group(2)) : null;
        StringBuilder s = new StringBuilder("[Calculs exacts faits par le code : ");
        if (dispo != null) {
            double max = dispo - (reserve == null ? 0 : reserve);
            s.append("mise possible au plus ").append(eur(dispo));
            if (reserve != null) s.append(" − ").append(eur(reserve)).append(" de réserve = ").append(eur(max));
            s.append(" ; ");
            for (Option o : opts) {
                s.append(o.nom).append(o.cout <= max + 1e-9 ? " accessible" : " PAS accessible (" + eur(o.cout) + " > " + eur(max) + ")")
                        .append(" ; ");
            }
        }
        for (Option o : opts) {
            s.append(o.nom).append(" : remboursé en ").append(fmt(o.cout / o.gain)).append(" mois");
            if (o.duree > 0) {
                double brut = o.gain * o.duree;
                s.append(", sur ").append(o.duree).append(" mois ").append(eur(brut)).append(" de gains, net ")
                        .append(eur(brut - o.cout));
                if (o.risque > 0) {
                    s.append(", net espéré avec ").append(fmt(o.risque * 100)).append(" % de risque de tout perdre ≈ ")
                            .append(eur((1 - o.risque) * brut - o.cout));
                }
            } else if (o.risque > 0) {
                s.append(", revenu mensuel espéré avec ").append(fmt(o.risque * 100)).append(" % de risque ≈ ")
                        .append(eur((1 - o.risque) * o.gain));
            }
            s.append(" ; ");
        }
        s.setLength(s.length() - 3);
        return s.append(". Hypothèse pour le risque : en cas d'échec, mise et gains perdus. Ne dis pas qu'une option "
                + "PAS accessible est possible. Reprends ces chiffres tels quels.]\n").toString();
    }

    static String fmt(double v) {
        double r = Math.round(v * 10) / 10.0;
        return r == Math.floor(r) ? String.valueOf((long) r) : String.valueOf(r).replace('.', ',');
    }

    // =====================================================================================

    /** Ligne pour le modèle (résultats exacts), ou "". */
    public static String ligne(String message) {
        if (message == null || message.length() < 30) return "";
        try {
            Budget b = budget(message);
            if (b != null) return ligneBudget(b);
            Treso t = treso(message);
            if (t != null) return ligneTreso(t);
            List<Option> o = options(message);
            if (!o.isEmpty()) return ligneOptions(o, message);
        } catch (RuntimeException ignored) {
            // nombre mal formé : pas de ligne plutôt qu'une fausse
        }
        return "";
    }

    /** « 9 000 € » écrit « 9 000 », « 9000 », « 9.000 » : forme comparable. */
    static String chiffres(String s) {
        return fold(s).replaceAll("(?<=\\d)[ \\u00A0\\u202F.](?=\\d{3}\\b)", "");
    }

    /**
     * Trésorerie : le solde final manque → les soldes exacts ajoutés. Options : une option PAS
     * accessible jamais dite comme telle → la phrase du code ajoutée. (Banc local 2026-12-02 :
     * l'E2B ignorait la ligne de calculs, « revenus 2 000 €, puis 2 500 €, et ainsi de suite ».)
     */
    static String completeTresoOuOptions(String reponse, String message) {
        Treso t = treso(message);
        if (t != null) {
            String fin = chiffres(eur(t.solde(t.mois, false))).replace(" €", "");
            if (chiffres(reponse).contains(fin)) return sansPhrases(reponse, "ainsi de suite|et cetera|etc\\b");
            return reponseTreso(t);     // tableau du modèle faux ou absent : la réponse du code
        }
        List<Option> opts = options(message);
        if (opts.isEmpty()) return reponse;
        String f = fold(message);
        Matcher md = DISPO.matcher(f), mr = RESERVE.matcher(f);
        if (!md.find()) return reponse;
        double dispo = nombre(md.group(1));
        double reserve = mr.find() ? nombre(mr.group(1) != null ? mr.group(1) : mr.group(2)) : 0;
        double max = dispo - reserve;
        List<String> non = new ArrayList<>(), oui = new ArrayList<>();
        for (Option o : opts) (o.cout <= max + 1e-9 ? oui : non).add(o.nom);
        if (non.isEmpty()) return reponse;
        String fr = fold(reponse);
        boolean dit = Pattern.compile("(pas|n'est pas|non|in)accessible|hors de portee|ne peux pas (le |la )?(prendre|choisir|faire)"
                + "|depasse(rait)? ta reserve|entame(rait)? (ta|la) reserve").matcher(fr).find()
                || fr.contains(chiffres(eur(max)).replace(" €", "")) && fr.contains("reserve");
        if (dit) return reponse;
        StringBuilder s = new StringBuilder(reponse.trim()).append("\n\nCôté accessibilité : avec ").append(eur(dispo));
        if (reserve > 0) s.append(" et ").append(eur(reserve)).append(" de réserve à garder");
        s.append(", tu peux mettre au plus ").append(eur(max)).append(". ")
                .append(String.join(" et ", non)).append(non.size() > 1 ? " ne sont donc pas accessibles" : " n'est donc pas accessible");
        if (!oui.isEmpty()) s.append(", seul").append(oui.size() > 1 ? "s " : " ").append(String.join(" et ", oui))
                .append(oui.size() > 1 ? " le sont" : " l'est");
        return s.append('.').toString();
    }

    /** Réponse entière écrite par le code (le modèle se trompait dans son propre tableau). */
    static String reponseTreso(Treso t) {
        double net = t.revenu - t.depense;
        StringBuilder s = new StringBuilder("Sans investissement, la trésorerie ")
                .append(net < 0 ? "perd " + eur(-net) : "gagne " + eur(net)).append(" par mois.");
        if (t.invest > 0) {
            double netAvec = net + t.gain;
            s.append(" Avec, elle paie ").append(eur(t.invest)).append(" le 1er mois, puis ");
            s.append(Math.abs(netAvec) < 1e-9 ? "le gain de " + eur(t.gain) + " compense exactement la perte : elle reste stable."
                    : "son solde mensuel passe à " + eur(netAvec) + ".");
        }
        s.append("\n\nFin de mois, sans → avec l'investissement :");
        for (int m = 1; m <= t.mois; m++) {
            s.append("\n- mois ").append(m).append(" : ").append(eur(t.solde(m, false))).append(" → ").append(eur(t.solde(m, true)));
        }
        if (t.invest > 0 && t.gain > 0) {
            int eg = t.moisEgal();
            s.append("\n\nLes deux scénarios se rejoignent au mois ").append(eg)
                    .append(" : l'investissement devient intéressant à partir du mois ").append(eg + 1)
                    .append(eg >= t.mois ? ", donc après les " + t.mois + " mois regardés." : ".");
        }
        return s.append("\nHypothèses : investissement payé le 1er mois, gain à partir du 2e, rien d'autre ne change.").toString();
    }

    /** Retire les phrases qui contiennent le motif (texte replié). */
    static String sansPhrases(String texte, String motif) {
        Pattern p = Pattern.compile(motif);
        StringBuilder out = new StringBuilder();
        Matcher m = PHRASE.matcher(texte);
        while (m.find()) if (!p.matcher(fold(m.group())).find()) out.append(m.group());
        String r = out.toString().trim();
        return r.isEmpty() ? texte : r;
    }

    private static final Pattern PHRASE = Pattern.compile("[^.!?\\n]+[.!?]*\\s*");
    private static final Pattern NEGATIF = Pattern.compile(
            "(^|[^a-z])(ne (peux|pourras|pourrais)|peux pas|pourras pas|pourrais pas|mais non|depasser(ait|ais|as)|manquer(ait|a)|trop juste|ne passe pas|pas assez)([^a-z]|$)");
    private static final Pattern POSITIF = Pattern.compile("(^|[^a-z])(tu peux|tu pourras|tu pourrais|ca passe|il passe|c'est bon)([^a-z]|$)");

    /**
     * La conclusion du modèle sur l'article en plus contredit le calcul (ou se contredit, « tu peux…
     * mais non ») : la phrase est remplacée par celle du code.
     */
    public static String corrige(String reponse, String message) {
        if (reponse == null || message == null) return reponse;
        Budget b;
        try {
            b = budget(message);
        } catch (RuntimeException e) {
            return reponse;
        }
        if (b == null) return completeTresoOuOptions(reponse, message);
        if (b.extra == null) return reponse;
        String prixExtra = fold(eur(b.extra)).replace(" ", " ").replaceAll(",00 €| €", "");
        String code = b.extraPasse()
                ? "L'article à " + eur(b.extra) + " passe : il te resterait " + eur(b.reste() - b.extra) + "."
                : "L'article à " + eur(b.extra) + " ne passe pas : il te manquerait " + eur(b.extra - Math.max(0, b.reste())) + ".";
        StringBuilder out = new StringBuilder();
        boolean remplace = false, trouve = false;
        Matcher m = PHRASE.matcher(reponse);
        while (m.find()) {
            String ph = m.group();
            String fp = fold(ph).replace(" ", " ").replace(" ", " ");
            boolean parleExtra = fp.matches("(?s).*\\b" + Pattern.quote(prixExtra) + "\\b.*")
                    || fp.matches("(?s).*(quatrieme|cinquieme|autre article|article en plus|supplementaire).*");
            if (parleExtra) {
                trouve = true;
                boolean neg = NEGATIF.matcher(fp).find(), pos = POSITIF.matcher(fp).find();
                boolean faux = (pos && neg) || (b.extraPasse() ? neg && !pos : pos && !neg);
                if (faux) {
                    if (!remplace) out.append(code).append(' ');
                    remplace = true;
                    continue;
                }
            }
            out.append(ph);
        }
        String r = out.toString().replaceAll("[ \\t]{2,}", " ").trim();
        if (!trouve) r = r + (r.isEmpty() ? "" : " ") + code;
        return r;
    }
}
