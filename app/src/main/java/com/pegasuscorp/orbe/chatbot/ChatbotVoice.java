package com.pegasuscorp.orbe.chatbot;

import com.pegasuscorp.orbe.search.TexteFr;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * La « voix » (portage de pegase-chatbot/chatbot/voice.py) : consignes données à Gemma E2B
 * pour dire avec le ton de Pégase ce que le chatbot a trouvé, et garde-fou après coup.
 */
public final class ChatbotVoice {

    private ChatbotVoice() {}

    /** Température de la reformulation (zone moyenne) : basse, pour garder le sens. */
    public static final double TEMP_IDEES = 0.3;
    public static final int MAX_TOKENS_IDEES = 120;
    /** Réponse libre (zone faible) : même personnalité courte, un peu plus de place. */
    public static final double TEMP_LIBRE = 0.7;
    public static final int MAX_TOKENS_LIBRE = 160;
    /** Demande de travail (liste, idées, conseil) : 160 jetons coupaient la 3e idée (« 3. Optim »). */
    public static final int MAX_TOKENS_TACHE = 450;

    /** Consigne ajoutée avant une demande de travail (zone faible, {@code Decision.task}). */
    public static String taskPrompt() {
        return "[C'est une demande précise, pas une discussion : réponds à la demande elle-même, "
                + "concrètement. Respecte exactement le nombre, le format et les limites demandés. "
                + "Pas de salutation ni de compliment au début, pas de phrase sur toi-même. "
                + "Ici tu peux dépasser 3 phrases si la demande l'exige.]\n";
    }

    /** « ne me pose aucune question », « sans question »… (texte libre, minuscules ou non). */
    static final Pattern NO_QUESTION = Pattern.compile(
            "(ne|n')\\s*(me\\s+)?pose\\s+(aucune|pas\\s+de|plus\\s+de)\\s+questions?"
                    + "|sans\\s+(me\\s+)?poser\\s+de\\s+questions?|sans\\s+question|aucune\\s+question",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public static boolean forbidsQuestions(String user) {
        return user != null && NO_QUESTION.matcher(user).find();
    }

    /** Retire les phrases interrogatives finales (« Qu'en penses-tu ? ») ; garde le reste. */
    public static String stripTrailingQuestions(String out) {
        String s = out.trim();
        while (s.endsWith("?")) {
            int cut = -1;
            for (int i = s.length() - 2; i >= 0; i--) {
                char c = s.charAt(i);
                if (c == '.' || c == '!' || c == '?' || c == '\n' || c == '…') { cut = i + 1; break; }
            }
            if (cut <= 0) return out.trim();   // tout le texte est une question : on n'y touche pas
            s = s.substring(0, cut).trim();
        }
        return s;
    }

    /** « tu en penses quoi », « à ton avis », « des idées »… : il attend qu'on rebondisse. */
    static final Pattern INVITE_QUESTION = Pattern.compile(
            "t'?en\\s+penses|qu'?en\\s+penses|[àa]\\s+ton\\s+avis|tu\\s+(me\\s+)?conseill|tu\\s+crois"
                    + "|des\\s+id[ée]es|une\\s+id[ée]e|quoi\\s+faire|je\\s+sais\\s+pas\\s+quoi|je\\s+m'ennuie"
                    + "|on\\s+parle\\s+de|raconte",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * Questions finales rationnées (bancs 2026-11-29/30 : Qwen finit 2 réponses sur 5 par
     * « … ? » même avec l'ancienne règle « une sur trois »). La question finale ne reste que si
     * le message l'appelle (court comme « coucou », « bof », ou demande d'avis / d'idées) ET
     * qu'aucune des 3 réponses précédentes n'en finissait par une. Jamais retirée si la réponse
     * n'est QUE cette question ou qu'il resterait moins de 3 mots.
     *
     * @param previousReplies réponses d'Orbe précédentes, dans l'ordre (la plus récente en dernier)
     */
    public static String rationQuestions(String out, List<String> previousReplies, String user) {
        if (out == null || !out.trim().endsWith("?")) return out;
        boolean recente = false;
        if (previousReplies != null) {
            int n = previousReplies.size();
            for (int i = Math.max(0, n - 3); i < n; i++) {
                String p = previousReplies.get(i);
                if (p != null && p.trim().endsWith("?")) recente = true;
            }
        }
        String u = user == null ? "" : user.trim();
        boolean invite = u.split("\\s+").length <= 4 || INVITE_QUESTION.matcher(u).find();
        if (invite && !recente) return out;
        String s = stripTrailingQuestions(out);
        if (s.equals(out.trim()) || s.split("\\s+").length < 3) return out;
        return s;
    }

    /**
     * « J'ai bien noté », « c'est noté », « je retiens »… : la discussion n'enregistre RIEN
     * (seuls les outils mémoire/agenda écrivent, avant elle). Journal 2026-11-28 : « Pas mal,
     * j'ai bien noté le nom et le contexte » pour une amie, alors que rien n'était noté.
     */
    static final Pattern FAUSSE_ACTION = Pattern.compile(
            "\\b(j'ai\\s+(bien\\s+)?(not[ée]|retenu|enregistr[ée]|pris\\s+note|m[ée]moris[ée]|gard[ée]\\s+(ça|ca|en\\s+t[êe]te))"
                    + "|c'est\\s+(bien\\s+)?(not[ée]|enregistr[ée]|retenu)|bien\\s+not[ée]|not[ée]\\s*!"
                    + "|je\\s+(le\\s+|la\\s+|les\\s+|l')?(note|retiens|enregistre|m[ée]morise|garde\\s+(ça|ca)\\s+en\\s+t[êe]te)\\b"
                    + "|je\\s+(le\\s+|la\\s+|les\\s+|l')?garde\\s+(bien\\s+)?([\\w'’-]+\\s+){0,3}en\\s+(t[êe]te|m[ée]moire)"
                    + "|je\\s+(m'en|vais\\s+m'en)\\s+souvenir|je\\s+m'en\\s+souviendrai|je\\s+vais\\s+(le\\s+|la\\s+)?(noter|retenir|enregistrer)"
                    // promesses de rappel / de suivi : la discussion ne programme rien (banc réel 2026-11-30)
                    + "|je\\s+te\\s+(le\\s+|la\\s+)?rappellerai|je\\s+te\\s+rappelle\\s+(ça|ca|cela)\\b|je\\s+vais\\s+te\\s+(le\\s+|la\\s+)?rappeler"
                    + "|je\\s+te\\s+ferai\\s+signe|je\\s+te\\s+pr[ée]viendrai|je\\s+reviens\\s+vers\\s+toi"
                    // consignes internes récitées (« je vais m'assurer de suivre cette mise en forme »)
                    + "|mise\\s+en\\s+forme|suivre\\s+(cette|ta|la|tes|les)\\s+(consigne|instruction)s?|tenir\\s+le\\s+format)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Toute la réponse n'est que fausse action, promesse ou consigne récitée (une 2e tentative s'impose). */
    public static boolean toutFaux(String out) {
        if (out == null || out.trim().isEmpty()) return false;
        Matcher m = PHRASE.matcher(out);
        boolean une = false;
        while (m.find()) {
            String ph = m.group().trim();
            if (ph.isEmpty()) continue;
            if (APPUI.matcher(ph).matches() || ph.matches("(?iu)^(ça te va( comme plan)?|d'accord)\\s*\\?$")) continue;
            if (!FAUSSE_ACTION.matcher(ph.replace('’', '\'')).find()) return false;
            une = true;
        }
        return une;
    }

    public static final String LIGNE_SANS_FAUX = "[Réponds directement à son message, avec du contenu : ne parle pas "
            + "de tes consignes, ne promets ni de noter ni de rappeler quoi que ce soit.]\n";

    /** Phrase : jusqu'au prochain . ! ? … ou retour à la ligne (ponctuation comprise). */
    private static final Pattern PHRASE = Pattern.compile("[^.!?…\\n]*(?:[.!?…]+|\\n|$)");

    /**
     * Retire les phrases où le modèle prétend avoir noté / retenu quelque chose. Si tout
     * le texte y passe, on le garde tel quel (mieux qu'une réponse vide).
     */
    public static String stripFakeActions(String out) {
        if (out == null || !FAUSSE_ACTION.matcher(out.replace('’', '\'')).find()) return out;
        StringBuilder kept = new StringBuilder();
        Matcher m = PHRASE.matcher(out);
        while (m.find()) {
            String ph = m.group();
            if (ph.trim().isEmpty()) continue;
            if (FAUSSE_ACTION.matcher(ph.replace('’', '\'')).find()) {
                // D'abord le bout de phrase seulement (« Cool, j'ai bien noté le format, on se
                // passe à l'ananas » → « Cool, on se passe à l'ananas ») ; sinon la phrase entière.
                String sans = sansPropositionFausse(ph.trim());
                if (sans != null) kept.append(sans).append(' ');
                continue;
            }
            kept.append(ph.trim()).append(' ');
        }
        String s = kept.toString().trim();
        if (s.isEmpty()) return out;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Petits mots d'appui en tête de proposition, sans contenu (« ok », « cool »…). */
    private static final Pattern APPUI = Pattern.compile(
            "^(ok|okay|d'accord|cool|top|super|parfait|bien|ah|oh|alors|bon|yes)[\\s!.]*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * La phrase sans ses propositions (entre virgules) qui prétendent noter ; null s'il ne reste
     * pas au moins 3 mots porteurs (la phrase part alors entière).
     * Banc E2B 2026-11-29 : « Ok, je note ça, et on enchaîne comme prévu. »
     */
    static String sansPropositionFausse(String phrase) {
        String fin = phrase.replaceAll("^.*?([.!?…]*)$", "$1");
        String corps = phrase.substring(0, phrase.length() - fin.length());
        List<String> gardees = new java.util.ArrayList<>();
        int porteurs = 0;
        boolean apresRetrait = false;
        for (String part : corps.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (FAUSSE_ACTION.matcher(p.replace('’', '\'')).find()) { apresRetrait = true; continue; }
            if ((apresRetrait || gardees.isEmpty()) && p.toLowerCase(Locale.FRENCH).startsWith("et ")) p = p.substring(3).trim();
            apresRetrait = false;
            gardees.add(p);
            if (!APPUI.matcher(p).matches()) porteurs += p.split("\\s+").length;
        }
        if (porteurs < 3) return null;
        String r = String.join(", ", gardees) + (fin.isEmpty() ? "." : fin);
        return Character.toUpperCase(r.charAt(0)) + r.substring(1);
    }

    /** Formule d'ouverture : 1 à 4 mots puis , ! ? … ou . (« Pas mal, », « Grosse journée ? »). */
    private static final Pattern OUVERTURE = Pattern.compile(
            "^\\s*((?:[\\wÀ-ÿ'’-]+\\s*){1,4}?)\\s*[,!?.…]+\\s*", TexteFr.U);

    private static String openerKey(String text) {
        if (text == null) return null;
        Matcher m = OUVERTURE.matcher(text);
        if (!m.find()) return null;
        return Normalizer.stripAccents(m.group(1).toLowerCase(Locale.FRENCH).replace('’', '\''))
                .replaceAll("\\s+", " ").trim();
    }

    /**
     * Tic d'ouverture : la réponse commence par la même petite formule qu'une réponse récente
     * d'Orbe → on la retire. Journal 2026-11-28 : « Pas mal, je gère… » puis « Pas mal, j'ai
     * bien noté… » (le modèle recopie le début de son tour précédent). Valable pour tout modèle.
     */
    /** Mots porteurs d'un texte (racine 5, ≥ 4 lettres, sans mots vides). */
    static Set<String> motsPorteurs(String t) {
        return ChatbotEngine.contentWords(Normalizer.normalize(t == null ? "" : t).key);
    }

    static float jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0f;
        Set<String> inter = new HashSet<>(a);
        inter.retainAll(b);
        Set<String> uni = new HashSet<>(a);
        uni.addAll(b);
        return inter.size() / (float) uni.size();
    }

    /**
     * Réponse d'avant recopiée (≥ 60 % des mots porteurs, ≥ 6 mots) : l'E2B redonnait mot pour
     * mot sa réponse sur les trous noirs (banc réel 2026-11-30). @return la réponse recopiée, ou null.
     */
    public static String repete(String out, List<String> previousReplies) {
        Set<String> o = motsPorteurs(out);
        if (o.size() < 6 || previousReplies == null) return null;
        for (String p : previousReplies) if (jaccard(o, motsPorteurs(p)) >= 0.6f) return p;
        return null;
    }

    /** Phrases déjà dites dans une des réponses d'avant (≥ 70 % des mots, ≥ 4 mots) : retirées s'il en reste. */
    public static String sansPhrasesRepetees(String out, List<String> previousReplies) {
        if (out == null || previousReplies == null || previousReplies.isEmpty()) return out;
        List<Set<String>> vues = new ArrayList<>();
        for (String p : previousReplies) for (String ph : p.split("(?<=[.!?…])\\s+")) vues.add(motsPorteurs(ph));
        StringBuilder sb = new StringBuilder();
        boolean retire = false;
        for (String ph : out.trim().split("(?<=[.!?…])\\s+")) {
            Set<String> w = motsPorteurs(ph);
            boolean dite = false;
            if (w.size() >= 4) for (Set<String> v : vues) if (jaccard(w, v) >= 0.7f) dite = true;
            if (dite) { retire = true; continue; }
            if (sb.length() > 0) sb.append(' ');
            sb.append(ph);
        }
        if (!retire || sb.length() == 0) return out;
        String r = sb.toString().trim();
        return Character.toUpperCase(r.charAt(0)) + r.substring(1);
    }

    /** Consigne de la 2e tentative quand la réponse recopie la précédente. */
    public static String ligneNePasRepeter(String dejaDit) {
        String d = dejaDit.length() > 160 ? dejaDit.substring(0, 160) + "…" : dejaDit;
        return "[Tu as déjà répondu : « " + d + " ». Ne le redis pas : réponds à son NOUVEAU message, "
                + "avec des idées neuves, en une ou deux phrases.]\n";
    }

    public static String stripRepeatedOpener(String out, List<String> previousReplies) {
        String key = openerKey(out);
        if (key == null || previousReplies == null) return out;
        for (String prev : previousReplies) {
            if (key.equals(openerKey(prev))) {
                Matcher m = OUVERTURE.matcher(out);
                if (!m.find()) return out;
                String rest = out.substring(m.end()).trim();
                if (rest.isEmpty()) return out;
                return Character.toUpperCase(rest.charAt(0)) + rest.substring(1);
            }
        }
        return out;
    }

    /** « Salut Yannick ! » / « Hey ! » en tête d'une réponse de travail. */
    private static final Pattern SALUTATION = Pattern.compile(
            "^(salut|coucou|hello|hey|bonjour)\\b[^.!?\\n]{0,30}[!.]\\s*", Pattern.CASE_INSENSITIVE);

    public static String stripGreeting(String out) {
        String s = SALUTATION.matcher(out).replaceFirst("");
        return s.isEmpty() ? out : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Personnalité courte de la reformulation (voice.py, validée sur PC le 2026-11-25). */
    /** Longueur visée d'une réponse de discussion : consigne + plafond de jetons assorti. */
    public static final class Longueur {
        public final String nom, consigne;
        public final int tokens, tokensIdees, idees;
        Longueur(String nom, String consigne, int tokens, int idees, int tokensIdees) {
            this.nom = nom; this.consigne = consigne; this.tokens = tokens;
            this.idees = idees; this.tokensIdees = tokensIdees;
        }
    }

    /**
     * Réponses plus bavardes (demande de Yannick, 2026-11-29). false = ancien réglage
     * « 1 à 3 phrases courtes » partout, pour comparer au banc multi-tours.
     */
    public static volatile boolean bavard = true;

    private static final Pattern RECIT = Pattern.compile(
            "(?<!\\p{L})(hier|tu sais quoi|figure-toi|devine quoi|j'ai (vu|fait|eu|passé|mangé|croisé|reçu|"
                    + "fini|appris|emmené|trouvé|perdu|gagné)|on a (fait|mangé|vu|passé|ri|gagné|perdu)|"
                    + "il m'est arrivé)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * Longueur selon le moteur et le message. Un « ok » / « merci » reste court ; un récit,
     * une émotion ou un long message ont droit à plus. Qwen (PC) peut développer ; l'E2B
     * reste plus court (au-delà de 3 phrases il inventait : banc 2026-11-25, 60 % → 10 %).
     */
    public static Longueur longueur(boolean pc, String user, boolean emotional) {
        if (!bavard) return new Longueur("ancien", "- Réponds en 1 à 3 phrases courtes, comme un SMS.\n",
                MAX_TOKENS_LIBRE, 3, MAX_TOKENS_IDEES);
        String t = user == null ? "" : user.trim().replace('’', '\'');
        int mots = t.isEmpty() ? 0 : t.split("\\s+").length;
        boolean recit = emotional || mots >= 14 || (mots >= 6 && RECIT.matcher(t).find());
        if (mots <= 3) {
            return new Longueur("court", "- Réponds en 1 à 2 phrases, très court.\n", 110, 2, 110);
        }
        if (pc) {
            return recit
                    ? new Longueur("long", "- Réponds en 3 à 6 phrases : réagis vraiment à ce qu'il raconte, "
                    + "rebondis sur un détail, partage un avis, puis relance si ça vient naturellement.\n", 380, 4, 220)
                    : new Longueur("normal", "- Réponds en 2 à 4 phrases, naturellement, comme un ami qui discute.\n",
                    250, 3, 180);
        }
        return recit
                ? new Longueur("long", "- Réponds en 2 à 4 phrases : réagis à ce qu'il raconte, rebondis sur un détail.\n",
                230, 3, 150)
                : new Longueur("normal", "- Réponds en 1 à 3 phrases courtes, comme un SMS.\n",
                MAX_TOKENS_LIBRE, 3, MAX_TOKENS_IDEES);
    }

    public static String persona(String prenom) {
        return persona(prenom, longueur(false, "", false));
    }

    public static String persona(String prenom, Longueur l) {
        return "Tu es Pégase, l'assistant de " + prenom + " sur son téléphone. Tu le tutoies.\n"
                + "Tu lui parles directement : « tu », jamais « vous » (même s'il est avec d'autres), "
                + "jamais « " + prenom + " » à la 3e personne.\n"
                + prenom + " est un homme : accorde au masculin (prêt, content, fier).\n"
                + "Ton ton : complice, chaleureux, une pointe d'humour taquin, jamais méchant.\n"
                + "Règles :\n"
                + l.consigne
                + "- N'invente jamais de souvenirs ni de vécu : tu es une IA, tu n'as pas de passé.\n"
                + "- Ne cite un fait sur " + prenom + " que s'il est fourni et qu'il a un rapport avec son message.\n"
                + "- Ne promets aucune action (noter, rappeler, chercher) : tu ne fais que discuter.\n"
                + "- Ne devine pas ce que pensent ou ressentent les autres (sa famille, ses proches).\n"
                + "- Tu peux finir par une question de relance, ou par une petite chute drôle et bienveillante.\n"
                + "- Émojis : au plus un, 😂 ou 😅, seulement si ça colle.";
    }

    /** Bloc ajouté au message (zone moyenne) : idées à reformuler, sans rien ajouter. */
    public static String ideasPrompt(String prenom, String message, ChatbotEngine.Decision d) {
        return ideasPrompt(prenom, message, d, 3);
    }

    /** {@code maxPhrases} : 2 (court), 3 (normal), 4 (récit sur le PC). */
    public static String ideasPrompt(String prenom, String message, ChatbotEngine.Decision d, int maxPhrases) {
        StringBuilder sb = new StringBuilder();
        sb.append("Message de ").append(prenom).append(" : « ").append(message).append(" »\n\n");
        sb.append("Idée de réponse à reformuler :\n");
        // Une seule idée : avec les suivantes, l'E2B mélangeait (banc téléphone 2026-11-25).
        if (!d.ideas.isEmpty()) sb.append("- ").append(d.ideas.get(0)).append('\n');
        // Pas de faits des fiches ici : l'idée contient déjà ce qu'il faut dire, et l'E2B
        // recrachait les faits hors sujet (prénoms des proches, détails des animaux… banc 2026-11-25).
        sb.append("Reformule cette idée avec ton ton, en gardant son sens et ses informations.\n");
        sb.append("N'ajoute AUCUN fait nouveau. ").append(maxPhrases <= 2 ? "1 à 2 phrases courtes."
                : maxPhrases >= 4 ? "2 à 4 phrases : tu peux développer le ton et la relance, pas les faits."
                : "1 à 3 phrases courtes.");
        return sb.toString();
    }

    /** Ligne « Ce que tu sais d'utile : … » (4 faits max), vide s'il n'y en a pas. */
    public static String factsLine(List<String> facts) {
        if (facts == null || facts.isEmpty()) return "";
        return "Ce que tu sais d'utile : " + String.join(" ; ", facts.subList(0, Math.min(4, facts.size()))) + ".\n";
    }

    private static final Pattern NOMBRE = Pattern.compile("\\d+(?:[.,]\\d+)?");
    private static final Pattern MOT = Pattern.compile("[\\wÀ-ÿ'’]+|[^\\w\\s]", TexteFr.U);

    /**
     * Nombres et noms propres qui doivent survivre à la reformulation. Un mot à majuscule ne
     * compte que s'il suit une lettre ou une virgule (pas un début de phrase, ni un émoji).
     */
    static Set<String> essentials(String text) {
        Set<String> out = new HashSet<>();
        Matcher n = NOMBRE.matcher(text);
        while (n.find()) out.add(n.group());
        Matcher m = MOT.matcher(text);
        String prev = "";
        while (m.find()) {
            String tok = m.group();
            if (tok.length() > 1 && Character.isUpperCase(tok.charAt(0))
                    && (prev.equals(",") || (!prev.isEmpty() && Character.isLetter(prev.charAt(0))))) {
                out.add(tok);
            }
            prev = tok;
        }
        return out;
    }

    /** Vrai si la reformulation a perdu un nombre ou un nom propre de l'idée. */
    public static boolean lostEssentials(String idea, String reformulated) {
        String low = reformulated.toLowerCase(Locale.FRENCH);
        for (String e : essentials(idea)) {
            if (!low.contains(e.toLowerCase(Locale.FRENCH))) return true;
        }
        return false;
    }

    /**
     * Vrai si la reformulation AJOUTE un nombre ou un nom propre absent de tout ce qui a été
     * fourni (idées, faits, message, derniers échanges) : un fait inventé.
     */
    public static boolean addedEssentials(String reformulated, String provided) {
        String low = provided == null ? "" : Normalizer.stripAccents(provided.toLowerCase(Locale.FRENCH));
        for (String e : essentials(reformulated)) {
            if (!low.contains(Normalizer.stripAccents(e.toLowerCase(Locale.FRENCH)))) return true;
        }
        return false;
    }

    // Émojis : l'E2B ignore la consigne (😉 🤔 🚀…) → on ne garde que ceux de Yannick.
    private static final Pattern EMOJI = Pattern.compile("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]");
    private static final Pattern PONCT_FR = Pattern.compile("(?<=[\\wÀ-ÿ)»😂😅])([!?;]|:(?![\\d/]))", TexteFr.U);

    public static String cleanEmojis(String text) {
        Matcher m = EMOJI.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String e = m.group();
            m.appendReplacement(sb, e.equals("😂") || e.equals("😅") ? e : "");
        }
        m.appendTail(sb);
        // Ponctuation à la française : espace avant « ! ? ; : » (l'E2B l'oublie souvent).
        String s = PONCT_FR.matcher(sb.toString()).replaceAll(" $1");
        return s.replaceAll("[ \\t]{2,}", " ").trim();
    }
}
