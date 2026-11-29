package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * État d'UNE conversation tenu par le code, pour les deux modèles (PC et téléphone) :
 * <ul>
 *   <li><b>contraintes</b> posées sur un travail (« refaire l'interface : sombre, simple, sans trop
 *       de menus ») — le modèle les oubliait au 3e message (journal 2026-11-26) ;</li>
 *   <li><b>consignes</b> de forme ou de contenu (« ce soir ne me parle d'aucun de mes projets »,
 *       « sans question », « fais court », « en anglais »), avec une portée ;</li>
 *   <li><b>levée</b> explicite (« tu peux reparler de mes projets », « oublie ça ») ;</li>
 *   <li><b>question méta</b> (« rappelle-moi mes contraintes ») : réponse EXACTE construite ici,
 *       jamais reformulée par le modèle (qui récitait ses consignes internes, banc 2026-11-29).</li>
 * </ul>
 * Aucune dépendance Android : testé en JVM.
 */
public final class ConversationState {

    /** Contrainte de travail (« sombre », « sans trop de menus »), rattachée à son sujet. */
    public static final class Contrainte {
        public final String texte;
        public final String sujet;

        Contrainte(String texte, String sujet) {
            this.texte = texte;
            this.sujet = sujet;
        }

        @Override public String toString() { return texte; }
    }

    public enum Type { SANS_SUJET, SANS_QUESTION, COURT, ANGLAIS, SANS_SOUVENIRS, SANS_EMOJI }

    /** Consigne de forme ou de contenu. */
    public static final class Consigne {
        public final Type type;
        /** Pour SANS_SUJET : le sujet tel qu'il l'a dit (« mes projets », « la boutique »). */
        public final String sujet;
        /** Mots-clés (sans accents, minuscules) qui trahissent le sujet interdit dans une réponse. */
        public final Set<String> motsInterdits;
        /** Fin de validité (ms), ou {@link Long#MAX_VALUE} pour toute la conversation. */
        public final long expire;
        /** Tours restants (consigne « pour cette réponse »), ou -1 sans limite. */
        int toursRestants;

        Consigne(Type type, String sujet, Set<String> mots, long expire, int tours) {
            this.type = type;
            this.sujet = sujet;
            this.motsInterdits = mots;
            this.expire = expire;
            this.toursRestants = tours;
        }

        /** Formulation pour la ligne du prompt et la réponse méta. */
        public String libelle() {
            switch (type) {
                case SANS_SUJET: return "ne pas parler de " + sujet;
                case SANS_QUESTION: return "ne pas poser de question";
                case COURT: return "répondre court";
                case ANGLAIS: return "répondre en anglais";
                case SANS_SOUVENIRS: return "ne pas utiliser ce que je sais de toi";
                case SANS_EMOJI: return "pas d'émoji";
                default: return type.name();
            }
        }
    }

    /** Résultat de l'analyse d'un message. */
    public static final class Observation {
        public final List<Contrainte> contraintesAjoutees = new ArrayList<>();
        public final List<Consigne> consignesAjoutees = new ArrayList<>();
        public final List<Consigne> consignesLevees = new ArrayList<>();
        /** Le message demande ce qu'il a demandé (« rappelle-moi mes contraintes »). */
        public boolean questionMeta;

        public boolean changed() {
            return !contraintesAjoutees.isEmpty() || !consignesAjoutees.isEmpty()
                    || !consignesLevees.isEmpty();
        }
    }

    private final List<Contrainte> contraintes = new ArrayList<>();
    private final List<Consigne> consignes = new ArrayList<>();
    private String sujetEnCours = "";
    /** Noms des projets (fiches) : « mes projets » interdit = chacun de ces noms interdit. */
    private final Set<String> nomsProjets = new LinkedHashSet<>();
    private final Random rng;

    public ConversationState() {
        this(new Random());
    }

    public ConversationState(Random rng) {
        this.rng = rng;
    }

    /** Noms des projets connus (fiches), pour la consigne « ne me parle pas de mes projets ». */
    public synchronized void setNomsProjets(Collection<String> noms) {
        nomsProjets.clear();
        if (noms == null) return;
        for (String n : noms) if (n != null && !n.trim().isEmpty()) nomsProjets.add(fold(n.trim()));
    }

    public synchronized void reset() {
        contraintes.clear();
        consignes.clear();
        sujetEnCours = "";
    }

    public synchronized List<Contrainte> contraintes() {
        return new ArrayList<>(contraintes);
    }

    public synchronized List<Consigne> consignes(long now) {
        purge(now);
        return new ArrayList<>(consignes);
    }

    public synchronized String sujetEnCours() {
        return sujetEnCours;
    }

    // ------------------------------------------------------------------ détection

    private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    /** Question sur le fil lui-même : texte replié (minuscules, sans accents). */
    static final Pattern META = Pattern.compile(
            "(rappelle[sz]?(-moi| moi)?|redis(-moi| moi)?|resume[sz]?(-moi| moi)?|liste[sz]?(-moi| moi)?) "
                    + "(les |mes |toutes les |tes )?(contraintes|consignes|regles|criteres|exigences)"
                    + "|(quelles?|c'etait quoi|c'est quoi) (sont |etaient )?(les |mes )?(contraintes|consignes|regles|criteres)"
                    + "|(contraintes|consignes) (que je t'ai|qu'on t'a|que j'ai) (donnees?|dites?|demandees?|posees?)"
                    + "|qu'est-ce que je t'ai (demande|dit de|interdit)"
                    + "|(tu te souviens|tu te rappelles) de ce que je t'ai demande"
                    + "|(quelles?|qu'est-ce que) (contraintes|consignes) (tu as|as-tu|t'as) oubliee?s?"
                    + "|ce que je t'ai demande (de respecter|d'eviter)");

    /** Phrase qui pose un souhait de travail ; la liste suit un « : » ou « il faut que ». */
    private static final Pattern SOUHAIT = Pattern.compile(
            "\\b(je veux|je voudrais|j'aimerais|il me faut|il faut|je souhaite|je cherche|ça doit|ca doit|"
                    + "faut que|on va|on refait|je refais|je vais refaire|je veux refaire)\\b", CI);
    private static final Pattern DEUX_POINTS = Pattern.compile("^(.*?)\\s*:\\s*(.+)$", CI | Pattern.DOTALL);
    private static final Pattern DOIT_ETRE = Pattern.compile(
            "\\b(?:il faut que (?:ce|ça|ca|ce soit|l'\\S+|le \\S+|la \\S+)\\s*(?:soit|reste)|"
                    + "(?:ça|ca|il|elle|ce) (?:doit|devra) (?:être|etre|rester)|je (?:le|la|les) veux)\\s+([^.!?;]{2,80})", CI);
    private static final Pattern SANS_X = Pattern.compile(
            "\\b(sans (?:trop de |aucun |aucune |de |d')?[\\p{L}' -]{2,40}|pas (?:de|d') ?[\\p{L}' -]{2,40}|"
                    + "pas trop (?:de|d') ?[\\p{L}' -]{2,40})", CI);

    /** « ne me parle (plus|pas) de X », « ne me parle d'aucun de mes projets »… (texte replié). */
    private static final Pattern NE_PARLE = Pattern.compile(
            "\\b(?:ne (?:me )?parle (?:plus |pas |surtout pas |jamais )?(?:de |d'|des |du )|"
                    + "ne me parle d'aucune? (?:de |d')?|ne (?:me )?parle (?:plus |pas )?d'aucune? (?:de |d')?|"
                    + "(?:evite|arrete) de (?:me )?parler (?:de |d'|des |du )|"
                    + "pas un mot sur |plus un mot sur |je ne veux (?:pas|plus) (?:parler|entendre parler) (?:de |d'|des |du )|"
                    + "on ne parle (?:pas|plus) (?:de |d'|des |du ))"
                    + "([a-z0-9' -]{2,40}?)(?=[,.!?;]|$| j'ai| je | ce soir| aujourd'hui| s'il| stp| pour| ca| c'est)");
    private static final Pattern NE_QUESTION = Pattern.compile(
            "(ne|n')\\s*(me\\s+)?pose\\s+(aucune|pas\\s+de|plus\\s+de)\\s+questions?"
                    + "|sans\\s+(me\\s+)?poser\\s+de\\s+questions?|sans\\s+questions?|aucune\\s+question"
                    + "|arrete\\s+(de\\s+me\\s+poser\\s+des|avec\\s+les|les)\\s+questions");
    private static final Pattern COURT_P = Pattern.compile(
            "\\b(fais court|reponds? court|sois (bref|breve|concis)|plus court|en une phrase|en deux phrases|"
                    + "en 1 phrase|en 2 phrases|reponses? courtes?|pas de pave|moins long)\\b");
    private static final Pattern ANGLAIS_P = Pattern.compile(
            "\\b(reponds?|parle|ecris|reponses?) (moi )?(en|in) (anglais|english)\\b|\\bin english\\b|\\ben anglais stp\\b");
    private static final Pattern SANS_SOUV_P = Pattern.compile(
            "\\b(n'utilise (pas|aucun|plus) (de |mes |tes )?souvenirs|sans (mes |tes |utiliser (mes |tes )?)souvenirs|"
                    + "oublie ce que tu sais (de|sur) moi|ne te sers pas de ce que tu sais)\\b");
    private static final Pattern SANS_EMOJI_P = Pattern.compile(
            "\\b(sans emojis?|pas d'emojis?|plus d'emojis?|arrete (les|avec les) emojis?)\\b");

    /** Levée (texte replié) : « tu peux (re)parler de X », « oublie ça », « c'est bon »… */
    private static final Pattern LEVE_SUJET = Pattern.compile(
            "\\b(?:tu peux (?:de nouveau |a nouveau |maintenant )?(?:re)?parler (?:de |d'|des |du )|"
                    + "reparle(?:-moi| moi)? (?:de |d'|des |du )|on peut (?:re)?parler (?:de |d'|des |du ))"
                    + "([a-z0-9' -]{2,40}?)(?=[,.!?;]|$| maintenant| si | stp)");
    private static final Pattern LEVE_QUESTION = Pattern.compile(
            "\\btu peux (de nouveau |a nouveau )?(me )?poser (des|tes) questions\\b");
    private static final Pattern LEVE_COURT = Pattern.compile(
            "\\b(tu peux (faire|etre) (plus )?long|developpe plus|plus de details|tu peux developper)\\b");
    private static final Pattern LEVE_ANGLAIS = Pattern.compile("\\b(reviens au|repasse en|en) francais\\b");
    private static final Pattern LEVE_DERNIERE = Pattern.compile(
            "^(?:bon |ok |allez )?(?:oublie (?:ca|cette consigne|ce que je t'ai dit)|"
                    + "c'est bon tu peux|plus besoin|laisse tomber la consigne|annule (?:ca|la consigne))\\b");
    private static final Pattern LEVE_TOUT = Pattern.compile(
            "\\b(oublie (toutes )?(mes|les) consignes|oublie tout ce que je t'ai demande|remets? (tout )?a zero)\\b");

    private static final Pattern CE_SOIR = Pattern.compile("\\b(ce soir|cette nuit)\\b");
    private static final Pattern AUJOURDHUI = Pattern.compile("\\b(aujourd'hui|aujourd hui|pour la journee)\\b");
    private static final Pattern UNE_FOIS = Pattern.compile("\\b(pour cette (reponse|fois)|juste (la|cette fois)|cette fois)\\b");

    /**
     * Analyse le message de l'utilisateur et met l'état à jour.
     *
     * @param now heure courante (ms) — pour la portée « ce soir » / « aujourd'hui »
     */
    public synchronized Observation observe(String message, long now) {
        Observation o = new Observation();
        purge(now);
        if (message == null || message.trim().isEmpty()) return o;
        String raw = message.trim().replace('’', '\'');
        String f = fold(raw);
        if (META.matcher(f).find()) {
            o.questionMeta = true;
            return o;
        }
        // 1. Levées d'abord (« tu peux reparler de mes projets » contient « parler de »).
        if (LEVE_TOUT.matcher(f).find()) {
            o.consignesLevees.addAll(consignes);
            consignes.clear();
            contraintes.clear();
            return o;
        }
        Matcher ls = LEVE_SUJET.matcher(f);
        while (ls.find()) {
            Set<String> mots = motsDuSujet(ls.group(1));
            for (int i = consignes.size() - 1; i >= 0; i--) {
                Consigne c = consignes.get(i);
                if (c.type == Type.SANS_SUJET && intersects(c.motsInterdits, mots)) {
                    o.consignesLevees.add(consignes.remove(i));
                }
            }
        }
        if (LEVE_QUESTION.matcher(f).find()) lever(Type.SANS_QUESTION, o);
        if (LEVE_COURT.matcher(f).find()) lever(Type.COURT, o);
        if (LEVE_ANGLAIS.matcher(f).find()) lever(Type.ANGLAIS, o);
        if (o.consignesLevees.isEmpty() && LEVE_DERNIERE.matcher(f).find() && !consignes.isEmpty()) {
            o.consignesLevees.add(consignes.remove(consignes.size() - 1));
        }
        if (!o.consignesLevees.isEmpty()) return o;

        // 2. Consignes de forme / contenu.
        long expire = CE_SOIR.matcher(f).find() ? demainMatin(now)
                : AUJOURDHUI.matcher(f).find() ? demainMatin(now) : Long.MAX_VALUE;
        int tours = UNE_FOIS.matcher(f).find() ? 1 : -1;
        Matcher np = NE_PARLE.matcher(f);
        while (np.find()) {
            String sujet = nettoieSujet(np.group(1));
            if (sujet.isEmpty()) continue;
            Set<String> mots = motsDuSujet(sujet);
            if (mots.isEmpty()) continue;
            ajouter(new Consigne(Type.SANS_SUJET, sujetAffiche(raw, sujet), mots, expire, tours), o);
        }
        if (NE_QUESTION.matcher(f).find()) ajouter(new Consigne(Type.SANS_QUESTION, "", null, expire, tours), o);
        if (COURT_P.matcher(f).find()) ajouter(new Consigne(Type.COURT, "", null, expire, tours), o);
        if (ANGLAIS_P.matcher(f).find()) ajouter(new Consigne(Type.ANGLAIS, "", null, expire, tours), o);
        if (SANS_SOUV_P.matcher(f).find()) ajouter(new Consigne(Type.SANS_SOUVENIRS, "", null, expire, tours), o);
        if (SANS_EMOJI_P.matcher(f).find()) ajouter(new Consigne(Type.SANS_EMOJI, "", null, expire, tours), o);

        // 3. Contraintes de travail.
        if (o.consignesAjoutees.isEmpty()) lireContraintes(raw, o);
        return o;
    }

    /** Fin d'un tour de réponse : décompte des consignes « pour cette fois ». */
    public synchronized void finDeTour() {
        for (int i = consignes.size() - 1; i >= 0; i--) {
            Consigne c = consignes.get(i);
            if (c.toursRestants > 0 && --c.toursRestants == 0) consignes.remove(i);
        }
    }

    private void lever(Type t, Observation o) {
        for (int i = consignes.size() - 1; i >= 0; i--) {
            if (consignes.get(i).type == t) o.consignesLevees.add(consignes.remove(i));
        }
    }

    private void ajouter(Consigne c, Observation o) {
        // Une seule consigne par type (et par sujet) : la plus récente remplace l'ancienne.
        for (int i = consignes.size() - 1; i >= 0; i--) {
            Consigne x = consignes.get(i);
            if (x.type == c.type && (c.type != Type.SANS_SUJET || intersects(x.motsInterdits, c.motsInterdits))) {
                consignes.remove(i);
            }
        }
        consignes.add(c);
        o.consignesAjoutees.add(c);
    }

    private void lireContraintes(String raw, Observation o) {
        String sujet = "";
        List<String> morceaux = new ArrayList<>();
        Matcher dp = DEUX_POINTS.matcher(raw);
        if (dp.matches() && SOUHAIT.matcher(dp.group(1)).find() && !dp.group(2).trim().isEmpty()) {
            sujet = sujetDe(dp.group(1));
            for (String m : dp.group(2).split("\\s*(?:,|;|\\bet\\b|\\bmais\\b)\\s*")) {
                String t = m.replaceAll("[.!?…]+$", "").trim();
                if (t.length() >= 2 && t.split("\\s+").length <= 8) morceaux.add(t);
            }
        } else {
            Matcher de = DOIT_ETRE.matcher(raw);
            if (de.find()) {
                for (String m : de.group(1).split("\\s*(?:,|\\bet\\b)\\s*")) {
                    String t = m.replaceAll("[.!?…]+$", "").trim();
                    if (t.length() >= 2 && t.split("\\s+").length <= 8) morceaux.add(t);
                }
            }
            if (SOUHAIT.matcher(raw).find()) {
                Matcher sx = SANS_X.matcher(raw);
                while (sx.find()) {
                    String t = sx.group(1).replaceAll("[.!?…]+$", "").trim();
                    if (!contientDeja(morceaux, t)) morceaux.add(t);
                }
                if (!morceaux.isEmpty()) sujet = sujetDe(raw.split("[,:]")[0]);
            }
        }
        if (morceaux.isEmpty()) return;
        if (!sujet.isEmpty()) sujetEnCours = sujet;
        for (String m : morceaux) {
            if (contientContrainte(m)) continue;
            Contrainte c = new Contrainte(m, sujet.isEmpty() ? sujetEnCours : sujet);
            contraintes.add(c);
            o.contraintesAjoutees.add(c);
        }
        while (contraintes.size() > 12) contraintes.remove(0);
    }

    private static boolean contientDeja(List<String> l, String t) {
        String ft = fold(t);
        for (String s : l) if (fold(s).contains(ft) || ft.contains(fold(s))) return true;
        return false;
    }

    private boolean contientContrainte(String t) {
        String ft = fold(t);
        for (Contrainte c : contraintes) if (fold(c.texte).equals(ft)) return true;
        return false;
    }

    /** « Je veux refaire l'interface de Cell Symphony » → « refaire l'interface de Cell Symphony ». */
    static String sujetDe(String debut) {
        String s = debut.trim().replaceAll("[.!?…]+$", "");
        s = s.replaceFirst("(?iu)^.*?\\b(je veux|je voudrais|j'aimerais|il me faut|il faut que je|il faut|"
                + "je souhaite|je cherche|je vais|on va|faut que je)\\s+", "");
        s = s.replaceFirst("(?iu)^(que |qu')", "");
        return s.length() > 70 ? s.substring(0, 70).trim() + "…" : s;
    }

    private static String nettoieSujet(String s) {
        String t = s == null ? "" : s.trim();
        t = t.replaceAll("\\b(s'il te plait|stp|steuplait)$", "").trim();
        t = t.replaceFirst("^aucune? (de |d')", "").trim();
        return t;
    }

    /** Le sujet avec ses accents, repris du message d'origine si possible. */
    private static String sujetAffiche(String raw, String sujetReplie) {
        String fr = fold(raw);
        int i = fr.indexOf(sujetReplie);
        if (i >= 0 && i + sujetReplie.length() <= raw.length()) {
            String s = raw.substring(i, i + sujetReplie.length()).trim();
            if (fold(s).equals(sujetReplie)) return s;
        }
        return sujetReplie;
    }

    private static final Set<String> MOTS_VIDES = new LinkedHashSet<>(java.util.Arrays.asList(
            "mes", "mon", "ma", "tes", "ton", "ta", "les", "le", "la", "l", "des", "du", "de", "d", "un", "une",
            "aucun", "aucune", "ce", "cette", "ces", "soir", "plus", "pas", "ca", "tout", "tous", "toutes"));

    /** Mots-clés d'un sujet ; « projets » → aussi les noms des projets des fiches. */
    Set<String> motsDuSujet(String sujet) {
        Set<String> out = new LinkedHashSet<>();
        for (String w : fold(sujet).split("[^a-z0-9]+")) {
            if (w.length() < 3 || MOTS_VIDES.contains(w)) continue;
            out.add(racine(w));
            if (w.startsWith("projet")) out.addAll(nomsProjets);
            if (w.startsWith("boulot") || w.startsWith("travail") || w.startsWith("taf")) {
                out.add("boulot");
                out.add("travail");
            }
        }
        return out;
    }

    private static String racine(String w) {
        String r = w;
        if (r.length() > 4 && r.endsWith("s")) r = r.substring(0, r.length() - 1);
        return r;
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        if (a == null || b == null) return false;
        for (String x : a) if (b.contains(x)) return true;
        return false;
    }

    private void purge(long now) {
        for (int i = consignes.size() - 1; i >= 0; i--) {
            if (consignes.get(i).expire <= now) consignes.remove(i);
        }
    }

    /** 5 h du matin le lendemain : « ce soir » ne déborde pas sur la journée suivante. */
    static long demainMatin(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        if (c.get(Calendar.HOUR_OF_DAY) >= 5) c.add(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 5);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    // ------------------------------------------------------------------ usage

    public synchronized boolean has(Type t, long now) {
        purge(now);
        for (Consigne c : consignes) if (c.type == t) return true;
        return false;
    }

    /** Souvenirs et faits des fiches à couper (consigne « sans souvenirs » ou sujet « projets »). */
    public synchronized boolean coupeSouvenirs(long now) {
        return has(Type.SANS_SOUVENIRS, now);
    }

    /** Le texte touche un sujet interdit (nom d'un projet, mot du sujet). */
    public synchronized boolean violeSujet(String text, long now) {
        purge(now);
        if (text == null || text.isEmpty()) return false;
        Set<String> mots = motsDe(text);
        String ft = fold(text);
        for (Consigne c : consignes) {
            if (c.type != Type.SANS_SUJET) continue;
            for (String m : c.motsInterdits) {
                if (m.contains(" ") ? ft.contains(m) : mots.contains(m)) return true;
            }
        }
        return false;
    }

    private static Set<String> motsDe(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String w : fold(text).split("[^a-z0-9]+")) if (!w.isEmpty()) out.add(racine(w));
        // Noms en deux mots (« cell symphony ») : on ajoute les paires.
        String[] ws = fold(text).split("[^a-z0-9]+");
        for (int i = 0; i + 1 < ws.length; i++) out.add(ws[i] + " " + ws[i + 1]);
        return out;
    }

    /** Faits des fiches sans ceux qui touchent un sujet interdit. */
    public synchronized List<String> filtreFaits(List<String> faits, long now) {
        List<String> out = new ArrayList<>();
        if (faits == null) return out;
        if (coupeSouvenirs(now)) return out;
        for (String f : faits) if (!violeSujet(f, now)) out.add(f);
        return out;
    }

    /**
     * Ligne jointe au message pour les deux modèles, ou "" s'il n'y a rien à respecter.
     * Ex. « [À respecter : pour refaire l'interface de Cell Symphony : sombre, simple, sans trop de
     * menus. Consignes : ne pas parler de mes projets.] »
     */
    public synchronized String lignePrompt(String prenom, long now) {
        purge(now);
        if (contraintes.isEmpty() && consignes.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("[À respecter, demandé par ")
                .append(prenom == null || prenom.isEmpty() ? "lui" : prenom).append(" plus tôt : ");
        boolean first = true;
        for (String sujet : sujets()) {
            if (!first) sb.append(" ; ");
            first = false;
            if (!sujet.isEmpty()) sb.append("pour ").append(sujet).append(" → ");
            sb.append(String.join(", ", textesPour(sujet)));
        }
        for (Consigne c : consignes) {
            if (!first) sb.append(" ; ");
            first = false;
            sb.append(c.libelle());
        }
        sb.append(". Ne les récite pas, applique-les.]\n");
        return sb.toString();
    }

    private List<String> sujets() {
        List<String> out = new ArrayList<>();
        for (Contrainte c : contraintes) if (!out.contains(c.sujet)) out.add(c.sujet);
        return out;
    }

    private List<String> textesPour(String sujet) {
        List<String> out = new ArrayList<>();
        for (Contrainte c : contraintes) if (c.sujet.equals(sujet)) out.add(c.texte);
        return out;
    }

    /**
     * Applique après génération ce que le code peut garantir : phrases sur un sujet interdit
     * retirées, questions finales retirées, émojis retirés, longueur ramenée à 2 phrases.
     */
    public synchronized String applique(String out, long now) {
        purge(now);
        if (out == null || out.isEmpty() || consignes.isEmpty()) return out == null ? "" : out;
        String s = out;
        if (hasSujet()) {
            StringBuilder sb = new StringBuilder();
            for (String ph : s.split("(?<=[.!?…])\\s+")) {
                if (violeSujet(ph, now)) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(ph);
            }
            s = sb.length() == 0 ? REPLI_SUJET[rng.nextInt(REPLI_SUJET.length)] : sb.toString();
        }
        if (has(Type.SANS_QUESTION, now)) s = com.pegasuscorp.orbe.chatbot.ChatbotVoice.stripTrailingQuestions(s);
        if (has(Type.SANS_EMOJI, now)) s = s.replaceAll("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]", "").replaceAll(" {2,}", " ").trim();
        if (has(Type.COURT, now)) s = deuxPhrases(s);
        return s;
    }

    private boolean hasSujet() {
        for (Consigne c : consignes) if (c.type == Type.SANS_SUJET) return true;
        return false;
    }

    static String deuxPhrases(String s) {
        String[] ph = s.split("(?<=[.!?…])\\s+");
        if (ph.length <= 2) return s;
        return (ph[0] + " " + ph[1]).trim();
    }

    private static final String[] REPLI_SUJET = {
            "Promis, je laisse ça de côté.",
            "Je n'en parle pas, comme convenu.",
    };

    /**
     * Réponse exacte à « rappelle-moi mes contraintes » : construite par le code, avec une phrase
     * d'Orbe autour.
     */
    public synchronized String reponseMeta(long now) {
        purge(now);
        if (contraintes.isEmpty() && consignes.isEmpty()) {
            return pick("Tu ne m'as donné aucune contrainte dans cette discussion. Tu veux en poser ?",
                    "Rien pour l'instant : tu ne m'as pas encore donné de contrainte ici.");
        }
        StringBuilder sb = new StringBuilder();
        List<String> sujets = sujets();
        if (!contraintes.isEmpty()) {
            sb.append(pick("Tu m'as demandé ", "Voilà ce que tu m'as donné : ", "Je les ai : "));
            boolean first = true;
            for (String sujet : sujets) {
                if (!first) sb.append(" ; et ");
                first = false;
                sb.append(String.join(", ", textesPour(sujet)));
                if (!sujet.isEmpty()) sb.append(" (pour ").append(sujet).append(')');
            }
            sb.append('.');
        }
        if (!consignes.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            List<String> libs = new ArrayList<>();
            for (Consigne c : consignes) libs.add(c.libelle().replace("mes projets", "tes projets")
                    .replace(" mon ", " ton ").replace(" ma ", " ta ").replace(" mes ", " tes "));
            sb.append(contraintes.isEmpty() ? "Tu m'as demandé de " : "Et tu m'as demandé de ")
                    .append(joinEt(libs)).append('.');
        }
        sb.append(' ').append(pick("Je m'y tiens.", "Dis-moi si j'en ai raté une.", "C'est noté pour la suite de la discussion."));
        return sb.toString().trim();
    }

    private static String joinEt(List<String> l) {
        if (l.size() == 1) return l.get(0);
        return String.join(", ", l.subList(0, l.size() - 1)) + " et " + l.get(l.size() - 1);
    }

    private String pick(String... v) {
        return v[rng.nextInt(v.length)];
    }

    /** Accusé de levée, construit par le code (« Ok, je peux de nouveau parler de tes projets. »). */
    public static String accuseLevee(List<Consigne> levees) {
        if (levees == null || levees.isEmpty()) return "";
        List<String> l = new ArrayList<>();
        for (Consigne c : levees) {
            switch (c.type) {
                case SANS_SUJET: l.add("reparler de " + c.sujet.replace("mes ", "tes ").replace("mon ", "ton ").replace("ma ", "ta ")); break;
                case SANS_QUESTION: l.add("te poser des questions"); break;
                case COURT: l.add("développer un peu plus"); break;
                case ANGLAIS: l.add("revenir au français"); break;
                case SANS_SOUVENIRS: l.add("m'appuyer sur ce que je sais de toi"); break;
                case SANS_EMOJI: l.add("remettre des émojis"); break;
            }
        }
        return "Ok, je peux de nouveau " + joinEt(l) + ".";
    }

    static String fold(String s) {
        if (s == null) return "";
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
