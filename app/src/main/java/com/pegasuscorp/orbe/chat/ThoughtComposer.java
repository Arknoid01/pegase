package com.pegasuscorp.orbe.chat;

import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Transforme les VRAIES étapes du chemin local (chatbot, fiche, web, souvenirs, choix de réponse)
 * en pensée naturelle à la première personne, affichée comme la réflexion d'un modèle qui
 * raisonne. Rien n'est inventé : chaque phrase correspond à une étape réellement faite ;
 * seules les tournures varient (demande de Yannick, 2026-11-27).
 */
public final class ThoughtComposer {

    private final Random rnd;

    public ThoughtComposer() {
        this(new Random());
    }

    ThoughtComposer(Random rnd) {
        this.rnd = rnd;
    }

    /** Phrases récemment affichées (toutes instances) : on évite de redire la même tournure. */
    private static final java.util.ArrayDeque<String> RECENT = new java.util.ArrayDeque<>();
    private static final int RECENT_MAX = 16;

    private String pick(String... v) {
        String choice = v[rnd.nextInt(v.length)];
        synchronized (RECENT) {
            for (int i = 0; i < 4 && v.length > 1 && RECENT.contains(choice); i++) {
                choice = v[rnd.nextInt(v.length)];
            }
            RECENT.addLast(choice);
            while (RECENT.size() > RECENT_MAX) RECENT.removeFirst();
        }
        return choice;
    }

    /** Pour les tests : repartir sans historique de tournures. */
    static void resetRecent() {
        synchronized (RECENT) { RECENT.clear(); }
    }

    private static final Pattern RECONNAIS = Pattern.compile("^Je reconnais : (.+?)(?: \\((.+)\\))?$");
    private static final Pattern FICHE = Pattern.compile("^Je retrouve ma fiche « (.+) »$");

    /** Étape préparée par ChatbotEngine (« Je reconnais : thème (geste) », « Je retrouve ma fiche « X » »). */
    public String fromChatbotStep(String step) {
        if (step == null) return null;
        Matcher m = RECONNAIS.matcher(step.trim());
        if (m.find()) {
            String theme = m.group(1).trim();
            String geste = m.group(2) == null ? "" : m.group(2).trim();
            String a = pick("Ça parle de " + theme + ".",
                    "Je reconnais ce genre de message : " + theme + ".",
                    "D'accord, il me parle de " + theme + ".",
                    "Ah, " + theme + ". Je vois le genre.",
                    "Ok, on est sur " + theme + ".");
            String b = gesteEnPensee(geste);
            return b == null ? a : a + " " + b;
        }
        m = FICHE.matcher(step.trim());
        if (m.find()) {
            String f = m.group(1).trim();
            return pick("Je me rappelle ce que je sais sur " + f + ".",
                    "J'ai une fiche sur " + f + ", ça m'aide.",
                    "Je repense à " + f + ".",
                    "Je ressors ce que j'ai noté sur " + f + ".");
        }
        return null;
    }

    private String gesteEnPensee(String geste) {
        String g = geste.toLowerCase(java.util.Locale.FRENCH);
        if (g.isEmpty()) return null;
        if (g.contains("émotion") || g.contains("emotion") || g.contains("accueil") || g.contains("écoute"))
            return pick("Il a surtout besoin d'être écouté.", "Pas de leçon, juste de l'écoute.",
                    "Doucement. D'abord l'écouter.");
        if (g.contains("relance") || g.contains("question"))
            return pick("Je vais rebondir avec une petite question.", "Une relance, ça ira bien.",
                    "Je lui renvoie la balle avec une question.");
        if (g.contains("avis") || g.contains("opinion"))
            return pick("Il veut mon avis, je vais le donner franchement.", "Je vais lui dire ce que j'en pense.");
        if (g.contains("blague") || g.contains("humour"))
            return pick("Ton léger, ça s'y prête.", "On peut rester dans l'humour.",
                    "Allez, on s'amuse un peu.");
        return null;
    }

    /** Message que la banque ne connaît pas. */
    public String free(boolean task, String user) {
        String u = user == null ? "" : user.toLowerCase(java.util.Locale.FRENCH);
        if (u.contains("raconte") || u.contains("histoire") || u.contains("invente"))
            return pick("Il veut une histoire. Je cherche une idée qui sort un peu de l'ordinaire…",
                    "Une histoire… Je pars sur quelque chose de simple, avec une petite surprise.");
        if (task)
            return pick("Il me demande un vrai travail, je vais organiser ma réponse.",
                    "Ok, c'est une demande concrète. Je structure avant d'écrire.");
        return pick("Message libre. Je réfléchis à ce qu'il veut vraiment dire…",
                "Je relis son message pour bien saisir l'intention…",
                "Pas de réponse toute faite ici, je prends le temps d'y penser…",
                "Hmm. Je cherche par où le prendre…",
                "Je pèse un peu ce qu'il me dit…");
    }

    public String factual() {
        return pick("C'est une question de fait. Je préfère vérifier plutôt que de me fier à ma mémoire…",
                "Question précise : je vais chercher la bonne info.",
                "Mieux vaut vérifier avant de répondre.");
    }

    public String searching() {
        return pick("Je lance une recherche…", "Je regarde ce qu'on trouve en ligne…", "Je cherche…",
                "Je vais voir ce que dit le web…");
    }

    private static final Pattern EXTRAITE = Pattern.compile("Réponse extraite : (.+?)(?= Source \\d|$)");
    private static final Pattern SOURCE1 = Pattern.compile("Source 1 — ([^ ]+) : (.+?)(?= Source \\d|$)");

    /** Ce que la recherche a vraiment trouvé (contexte compacté de la recherche). */
    public String searchFound(String web) {
        if (web == null || web.trim().isEmpty()) {
            return pick("Je ne trouve rien de fiable en ligne. Je m'appuierai sur ce que je sais, prudemment.",
                    "Rien de solide dans les résultats… je resterai prudent.");
        }
        String site = null, extrait = null;
        Matcher s = SOURCE1.matcher(web);
        if (s.find()) {
            site = siteLisible(s.group(1));
            extrait = s.group(2);
        }
        Matcher e = EXTRAITE.matcher(web);
        if (e.find()) extrait = e.group(1);
        int n = countSources(web);
        String lu = n > 1 ? pick("J'ai parcouru " + n + " sources. ", n + " pages lues. ", "") : "";
        if (extrait == null) return lu + pick("J'ai trouvé des sources, je les lis.", "J'ai de quoi répondre.");
        String court = phraseCourte(extrait, 170);
        String où = site != null ? site : "les sources";
        return lu + pick("D'après " + où + " : « " + court + " »",
                où.substring(0, 1).toUpperCase(java.util.Locale.FRENCH) + où.substring(1) + " dit : « " + court + " »");
    }

    public String memories() {
        return pick("Je repense à ce qu'il m'a déjà raconté…", "Je fouille dans mes souvenirs de nos échanges…");
    }

    /** Souvenir vraiment retrouvé (premier des souvenirs passés au modèle), cité en bref. */
    public String memoriesFound(String memories) {
        if (memories == null || memories.trim().isEmpty()) return memories();
        String first = phraseCourte(memories.split(" ; ")[0], 110);
        return pick("Je fouille dans mes souvenirs… ", "Je repense à nos échanges… ", "")
                + pick("Ah oui : « " + first + " »", "Ça me revient : « " + first + " »",
                "Je me souviens : « " + first + " »");
    }

    public String warmUp() {
        return pick("Je rassemble mes idées…", "Je me concentre…", "Je m'échauffe un peu…");
    }

    /**
     * Où je réfléchis vraiment : le PC (Qwen 9B) ou le téléphone (repli), et si je viens de
     * demander au relais de réveiller le PC.
     */
    private static volatile Boolean lastEngine;

    /** null si rien de neuf à dire (même moteur que la fois d'avant, pas de réveil). */
    public String engine(boolean pc, boolean wakeRequested) {
        boolean changed = lastEngine == null || lastEngine != pc;
        lastEngine = pc;
        if (!changed && !wakeRequested) return null;
        if (pc) return pick("Je passe la question au PC, j'ai de la place pour bien faire.",
                "Le PC est réveillé, je réfléchis là-bas.", "Je m'installe sur le PC pour y penser.");
        if (wakeRequested) return pick("Le PC dort… je le réveille pour la suite, et je réponds d'ici en attendant.",
                "Pas de PC pour l'instant, je le secoue un peu. Je me débrouille avec le téléphone.");
        return pick("Je réfléchis directement sur le téléphone.", "Je reste sur le téléphone, ça ira.");
    }

    /** Indices vrais du moment ou du message (heure, longueur, ponctuation) ; null si rien de notable. */
    public String context(String user, java.util.Calendar now) {
        String u = user == null ? "" : user.trim();
        int h = now == null ? 12 : now.get(java.util.Calendar.HOUR_OF_DAY);
        if (u.length() > 400) return pick("Long message. Je lis tout avant de répondre…",
                "Il y a de la matière, je prends le temps de tout lire…");
        if (h < 5 || h >= 23) return pick("Il est " + h + " h… il ne dort pas, lui.",
                "À cette heure-ci ? Bon, je suis là.", "Tard, tout ça. Je vais faire simple.");
        if (u.endsWith("!!") || u.endsWith("!!!")) return pick("Oh, il y a de l'énergie dans ce message.",
                "Ça s'enflamme, on dirait.");
        if (u.endsWith("??")) return pick("Il a l'air de vraiment vouloir savoir.", "Question pressante, on dirait.");
        return null;
    }

    private static int countSources(String web) {
        Matcher m = Pattern.compile("Source \\d+ —").matcher(web);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    /** Juste avant l'écriture : le type de réponse choisi. */
    public String plan(boolean reformulate, boolean task, boolean web, String user) {
        String u = user == null ? "" : user.toLowerCase(java.util.Locale.FRENCH);
        if (web) return pick("Je réponds simplement, avec l'essentiel.", "Je fais court et clair.");
        if (u.contains("raconte") || u.contains("histoire")) return pick("C'est parti.", "Allez, je me lance.");
        if (task) return pick("Je mets tout ça en ordre.", "Je rédige proprement.");
        if (reformulate) return pick("Je lui réponds à ma façon, avec une petite relance.",
                "Quelques mots sincères, sans en faire trop.");
        return pick("Je formule ma réponse.", "Je vois ce que je vais lui dire.");
    }

    private static String siteLisible(String site) {
        String s = site.replaceFirst("^www\\.", "");
        if (s.contains("wikipedia.org")) return "Wikipédia";
        return s;
    }

    private static String phraseCourte(String t, int max) {
        String x = t.replaceAll("\\s+", " ").trim();
        int fin = x.indexOf(". ");
        if (fin > 40 && fin < max) return x.substring(0, fin + 1);
        if (x.length() <= max) return x;
        int sp = x.lastIndexOf(' ', max);
        return x.substring(0, sp > 60 ? sp : max) + "…";
    }
}
