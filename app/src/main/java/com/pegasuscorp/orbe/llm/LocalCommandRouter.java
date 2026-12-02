package com.pegasuscorp.orbe.llm;

import com.pegasuscorp.orbe.tools.OpenAiToolSchemaBuilder;
import com.pegasuscorp.orbe.tools.Tool;
import com.pegasuscorp.orbe.tools.ToolRegistry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Commandes simples traitées par le modèle local (Qwen3.5-2B via {@link LocalLlmServer}).
 *
 * <p>Recette validée sur le Nothing Phone (1), 27/28 au banc « pegase_hard » :
 * <ol>
 *   <li>tri des outils par mots-clés (1–2 outils envoyés au lieu de tous) ;</li>
 *   <li>prompt court + 2 exemples tutoyés, réflexion désactivée, température 0,3 ;</li>
 *   <li>garde-fous code : jours de réveil seulement si répétition demandée, heure / durée /
 *       période reprises dans la phrase si le modèle les oublie ;</li>
 *   <li>la confirmation affichée est le texte de l'outil (pas de 2e passage du modèle).</li>
 * </ol>
 * Tout échec (pas de route, pas d'appel d'outil exploitable, délai) → {@code null} : l'appelant
 * repasse par le chemin cloud habituel.
 */
public final class LocalCommandRouter {

    /** Résultat : soit des appels d'outils, soit une question de clarification. */
    public static final class Decision {
        public final List<String> toolIds = new ArrayList<>();
        public final List<JSONObject> params = new ArrayList<>();
        public String clarification;
        public long latencyMs;
    }

    private static final String[][] ROUTES = {
            {"alarm", "reveil|reveille|alarme"},
            {"timer", "minuteur|chrono|compte a rebours"},
            {"agenda", "rendez[- ]?vous|\\brdv\\b|agenda|calendrier|prevu|reunion|planning|j'ai quoi|qu'est-ce que j'ai|qu'est ce que j'ai"},
            {"weather", "\\bmeteo\\b|quel temps|pleuvoir|\\bpluie\\b|manteau|parapluie|\\bneige"},
            {"spotify", "musique|chanson|playlist|ecouter|\\bmets du\\b|\\bmets de la\\b|\\bjoue\\b|spotify"},
            {"memory", "retiens|souviens-toi|n'oublie pas|memorise|rappelle-toi"},
            {"notepad", "\\bnote\\b|\\bnoter\\b|\\bliste\\b|courses|\\btache|rappelle[- ]?moi"},
            {"sms", "\\bmessage\\b|\\bsms\\b|texto|ecris a"},
            // Pas « elle s'appelle Prune », « je m'appelle », « on va l'appeler Rex » (journal 2026-11-30 :
            // « le chat qu'on vient d'adopter, Prune elle s'appelle » → « Qui veux-tu appeler ? »).
            {"call", "(?<![smtl]')\\bappelle\\b|telephone a|(?<![smtl]')\\bappeler\\b"},
            {"brief", "brief du matin|brief du jour|mon brief|resume ma journee|resumé ma journée|"
                    + "quoi de neuf ce matin|mon matin"},
            {"f1", "\\bf1\\b|formule 1|formula 1|grand prix|\\bgp d|\\bgp de|debrief f1|week-end f1"},
            {"messageries", "messagerie|non lu|non lus|pas lu|qui m'a ecrit|qui ma ecrit|"
                    + "sms non|whatsapp non|messages non"},
            {"wikipedia", "\\bwikipedia\\b|c'est quoi|qu'est-ce que c'est|qu'est ce que c'est|"
                    + "definition de|définition de"},
            {"batterie", "batterie|niveau de charge|qui consomme|consomme le plus|consomment le plus"},
            {"news", "actualite|actualités|actualite|les infos|fil info|titres du jour|news du jour"},
    };
    private static final Pattern REPEAT = Pattern.compile(
            "tous les|chaque|du lundi|en semaine|le week-end|les (lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)s?\\b");
    private static final Pattern HOUR = Pattern.compile("\\b(\\d{1,2})\\s*h\\s*(\\d{2})?");
    private static final Pattern DURATION = Pattern.compile(
            "(\\d+)\\s*(h|heures?|min|minutes?|s|sec|secondes?)\\b");
    private static final Pattern PERIOD = Pattern.compile(
            "demain|aujourd'hui|ce soir|cette semaine");

    private LocalCommandRouter() {}

    // ======================================================================
    // Analyseur instantané (sans modèle) pour les formulations évidentes.
    // Ne renvoie une décision que s'il est sûr ; sinon null → modèle local.
    // ======================================================================

    private static final String[][] NUMBER_WORDS = {
            {"une", "1"}, {"un", "1"}, {"deux", "2"}, {"trois", "3"}, {"quatre", "4"},
            {"cinq", "5"}, {"six", "6"}, {"sept", "7"}, {"huit", "8"}, {"neuf", "9"},
            {"dix", "10"}, {"onze", "11"}, {"douze", "12"}, {"quinze", "15"},
            {"vingt", "20"}, {"trente", "30"}, {"quarante-cinq", "45"}, {"quarante", "40"},
            {"cinquante", "50"}, {"soixante", "60"},
    };
    private static final Pattern Q_TIMER = Pattern.compile(
            "^(?:(?:mets?|lance|demarre|programme|fais)(?:-moi)?\\s+)?(?:un|le|1)?\\s*(?:minuteur|chrono|timer|compte a rebours)"
                    + "\\s*(?:de|pour|dans|sur)?\\s*(\\d+)\\s*(h|heures?|min|minutes?|s|sec|secondes?)"
                    + "(?:\\s*(?:et\\s+)?(\\d+)\\s*(min|minutes?|s|sec|secondes?)?)?"
                    + "(?:\\s+pour\\s+(?:les\\s+|le\\s+|la\\s+|l')?([a-z' -]{2,30}))?\\s*[.!]?$");
    private static final Pattern Q_ALARM = Pattern.compile(
            "^(?:reveille[- ]moi|(?:mets?|programme|regle)(?:-moi)?\\s+(?:(?:un|1)\\s+reveil|(?:une|1)\\s+alarme)|reveil|alarme)"
                    + "\\s*(?:pour\\s+)?(demain\\s+(?:matin\\s+)?)?(?:a\\s+)?(\\d{1,2})\\s*h\\s*(\\d{2})?(.*)$");
    private static final Pattern Q_NOTE = Pattern.compile(
            "^(?:note|noter|prends note)\\s+(?:que\\s+|qu')?(.{3,})$");
    private static final Pattern Q_LIST_ADD = Pattern.compile(
            "^ajoute\\s+(.{2,}?)\\s+(?:a|dans|sur)\\s+(?:ma|la|mes)\\s+(?:liste|notes?)(?:\\s+de courses)?\\s*[.!]?$");
    private static final Pattern Q_MEMORY = Pattern.compile(
            "^(?:retiens|souviens-toi|memorise)\\s+(?:bien\\s+)?(?:que\\s+|qu')?(.{3,})$");
    private static final Pattern Q_MUSIC_PLAY = Pattern.compile(
            "^(?:mets?|joue|lance)\\s+(?:du|de la|des|un peu de)\\s+(.{2,}?)(?:\\s+sur spotify)?\\s*[.!]?$");
    private static final Pattern Q_AGENDA = Pattern.compile(
            "(prevu|rendez[- ]?vous|\\brdv\\b|agenda|au programme|j'ai quoi)");
    private static final Pattern Q_BRIEF = Pattern.compile(
            "(brief du matin|brief du jour|mon brief|resume ma journee|resumé ma journée|"
                    + "quoi de neuf ce matin)");
    private static final Pattern Q_F1 = Pattern.compile(
            "(\\bf1\\b|formule 1|debrief f1|week[- ]?end f1)");
    /**
     * Une vraie demande F1 (résultats, classement, horaires…) ou un message très court
     * (« debrief F1 »). Pas une phrase de discussion qui cite la F1 (journal 2026-11-29 :
     * « malheureusement il y a le gp de f1 en même temps 😂 » → fiche complète du Grand Prix).
     */
    static final Pattern F1_DEMANDE = Pattern.compile(
            "\\b(debrief|resultats?|classements?|gagne|vainqueur|podium|qualifs?|qualifications?|grille|depart|"
                    + "quand|prochain|prochaine|heure|horaires?|ou en est|en direct|live|infos?|news|resume|donne|"
                    + "montre|dis[- ]moi|statut|status|championnat|calendrier|pole)\\b");

    static boolean estDemandeF1(String fk) {
        return fk.split("\\s+").length <= 4 || F1_DEMANDE.matcher(fk).find();
    }

    private static final Pattern Q_REMIND = Pattern.compile(
            "^rappelle[- ]?moi\\s+(?:de |d')?(.{3,})$");
    /** SMS / WhatsApp non lus — analyseur sans modèle. */
    private static final Pattern Q_MSG_UNREAD = Pattern.compile(
            "\\b(sms|message|whatsapp|messagerie)\\b.*\\b(non lus?|pas lu)\\b|"
                    + "\\b(non lus?|pas lu)\\b.*\\b(sms|message|whatsapp|messagerie)\\b|"
                    + "qui m'a ecrit|qui ma ecrit");

    /** Batterie DU TÉLÉPHONE (app Jauge) — pas celle d'un portable à acheter ni d'une voiture. */
    /**
     * Photo astronomique du jour : l'outil existait mais seule la voix le déclenchait (journal
     * 2026-11-29 : « Tu as la photo du jour de la nasa ? » → « Pas de photo sous les yeux »).
     */
    static final Pattern Q_NASA = Pattern.compile(
            "\\b(nasa|apod)\\b|photo (astronomique |de l'espace |de l'astronomie )?du jour|image (astronomique )?du jour");

    private static final Pattern Q_BATTERY = Pattern.compile(
            "\\b(batterie|niveau de charge)\\b");
    private static final Pattern Q_BATTERY_NOT = Pattern.compile(
            "\\b(voiture|ordi|ordinateur|pc|laptop|portable pour|acheter|velo|trottinette|autonomie)\\b");
    /** Question de raisonnement qui MENTIONNE la batterie (« est-ce forcément lié ? trois explications… »,
     *  journal 2026-11-26 : répondait « Batterie à 95 pour cent. ») : on laisse le modèle répondre. */
    private static final Pattern Q_BATTERY_REASONING = Pattern.compile(
            "explications? possibles|hypotheses?|forcement lie|distingue|comment verifier|trois explications");
    private static final Pattern Q_BATTERY_CONSO = Pattern.compile(
            "consomm|vide|bouffe|mange|applis?|applications?|\\bapps?\\b");

    /** Décision immédiate sans modèle, ou null. {@code latencyMs} = 0. */
    public static Decision quickParse(String userText) {
        if (userText == null) return null;
        String orig = userText.trim();
        String fk = foldKeepLength(orig);           // même longueur que orig (extraits de texte)
        String fn = numbersToDigits(fold(orig));    // chiffres pour durées / heures
        try {
            Matcher m = Q_TIMER.matcher(fn);
            if (m.matches()) {
                String dur = m.group(1) + " " + m.group(2)
                        + (m.group(3) != null ? " " + m.group(3) + " " + (m.group(4) != null ? m.group(4) : "min") : "");
                JSONObject a = new JSONObject().put("action", "start").put("duration", dur.trim());
                if (m.group(5) != null) a.put("label", m.group(5).trim());
                return decision("timer", a);
            }
            m = Q_ALARM.matcher(fn);
            if (m.matches()) {
                int h = Integer.parseInt(m.group(2));
                int mi = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;
                String rest = m.group(4) != null ? m.group(4) : "";
                JSONObject a = new JSONObject().put("action", "add");
                if (rest.matches(".*\\b(du soir|de l'apres-midi)\\b.*") && h < 12) h += 12;
                if (rest.matches(".*(du lundi au vendredi|en semaine).*")) {
                    a.put("days", new JSONArray(new int[]{1, 2, 3, 4, 5}));
                } else if (rest.matches(".*tous les jours.*")) {
                    a.put("days", new JSONArray(new int[]{1, 2, 3, 4, 5, 6, 7}));
                } else if (rest.matches(".*(le week-?end).*")) {
                    a.put("days", new JSONArray(new int[]{6, 7}));
                }
                String leftover = rest.replaceAll("du lundi au vendredi|en semaine|tous les jours|le week-?end"
                        + "|demain|du matin|du soir|de l'apres-midi|pile|s'il te plait|stp|[.,!]", "").trim();
                if (h > 23 || mi > 59 || !leftover.isEmpty()) return null;
                a.put("hour", h).put("minute", mi);
                return decision("alarm", a);
            }
            if (Q_NASA.matcher(fk).find() && fk.split("\\s+").length <= 15
                    && !fk.matches(".*\\b(c'est quoi|qu'est-ce que|histoire|fusee|mission|artemis)\\b.*")) {
                return decision("nasa", new JSONObject());
            }
            if (Q_BATTERY.matcher(fk).find() && !Q_BATTERY_NOT.matcher(fk).find()
                    && !Q_BATTERY_REASONING.matcher(fk).find() && fk.split("\\s+").length <= 22) {
                boolean conso = Q_BATTERY_CONSO.matcher(fk).find();
                boolean level = !conso || fk.matches(".*\\b(combien|reste|niveau|pourcentage|%)\\b.*");
                // « combien il reste ET quelles applis » : les deux mesures en un seul appel
                return decision("batterie", new JSONObject().put("action",
                        level && conso ? "etat_conso" : level ? "etat" : "conso"));
            }
            if (Q_MSG_UNREAD.matcher(fk).find()) {
                JSONObject a = new JSONObject().put("action", "unread");
                if (fk.contains("sms")) a.put("service", "sms");
                else if (fk.contains("whatsapp")) a.put("service", "whatsapp");
                else if (fk.contains("messenger") || fk.contains("messagerie")) {
                    a.put("service", "messenger");
                }
                return decision("messageries", a);
            }
            // Messages / appels : jamais par l'analyseur (destinataire et texte à vérifier)
            if (fk.matches(".*\\b(message|sms|texto|ecris a|telephone)\\b.*")
                    || fk.matches(".*(?<![smtl]')\\bappelle\\b.*")) return null;
            if (!fk.endsWith("?")) {
                m = Q_LIST_ADD.matcher(fk);
                if (m.matches()) return decision("notepad", new JSONObject()
                        .put("action", "add").put("text", capitalize(orig.substring(m.start(1), m.end(1)))));
                m = Q_NOTE.matcher(fk);
                if (m.matches() && !fk.startsWith("note mes") && !fk.contains("mes notes")) {
                    return decision("notepad", new JSONObject()
                            .put("action", "add").put("text", capitalize(stripEnd(orig.substring(m.start(1))))));
                }
                m = Q_MEMORY.matcher(fk);
                if (m.matches()) return decision("memory", new JSONObject()
                        .put("action", "add").put("text", capitalize(stripEnd(orig.substring(m.start(1))))));
                if (fk.matches("^(pause|mets? (la musique )?en pause|stoppe? la musique)[.!]?$")) {
                    return decision("spotify", new JSONObject().put("action", "pause"));
                }
                if (fk.matches("^((chanson|musique|morceau|titre) suivante?|suivant)[.!]?$")) {
                    return decision("spotify", new JSONObject().put("action", "next"));
                }
                m = Q_MUSIC_PLAY.matcher(fk);
                if (m.matches() && !fk.matches(".*\\b(liste|notes?|courses|minuteur|reveil|alarme|agenda)\\b.*")) return decision("spotify", new JSONObject()
                        .put("action", "play").put("query", orig.substring(m.start(1), m.end(1))));
            }
            // Lecture d'agenda : question + mot d'agenda + période claire, sans verbe d'ajout
            boolean question = fk.endsWith("?") || fk.startsWith("qu'") || fk.startsWith("j'ai")
                    || fk.startsWith("est-ce");
            if (question && Q_AGENDA.matcher(fk).find()
                    && !fk.matches(".*\\b(ajoute|mets|cree|note|annule|supprime|programme (un|une|le|la))\\b.*")) {
                String act = fk.contains("demain") ? "tomorrow"
                        : fk.contains("cette semaine") ? "week"
                        : (fk.contains("aujourd'hui") || fk.contains("ce soir")) ? "today" : null;
                if (act != null) return decision("agenda", new JSONObject().put("action", act));
            }
            if (Q_BRIEF.matcher(fk).find()) {
                return decision("brief", new JSONObject().put("action", "brief"));
            }
            m = Q_REMIND.matcher(fk);
            if (m.matches()) {
                return decision("notepad", new JSONObject()
                        .put("action", "add")
                        .put("text", capitalize(stripEnd(orig.substring(m.start(1)))))
                        .put("is_reminder", true));
            }
            if (Q_F1.matcher(fk).find() && estDemandeF1(fk)) {
                return decision("f1", new JSONObject().put("action", "debrief").put("mode", "quick"));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static Decision decision(String tool, JSONObject args) {
        Decision d = new Decision();
        d.toolIds.add(tool);
        d.params.add(args);
        d.latencyMs = 0;
        return d;
    }

    /** Minuscules sans accents, MÊME longueur que l'original (pour extraire des sous-chaînes). */
    static String foldKeepLength(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toLowerCase(Locale.FRENCH).toCharArray()) {
            if (c == '’') { b.append('\''); continue; }
            String n = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
            b.append(n.isEmpty() ? c : n.charAt(0));
        }
        return b.toString();
    }

    private static String numbersToDigits(String f) {
        String out = " " + f + " ";
        for (String[] nw : NUMBER_WORDS) {
            out = out.replaceAll("(?<=[\\s'])" + nw[0] + "(?=\\s)", nw[1]);
        }
        return out.trim();
    }

    private static String stripEnd(String s) {
        return s.replaceAll("[\\s.!]+$", "");
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Identifiants d'outils pertinents pour la phrase (vide = pas une commande simple). */
    public static List<String> route(String userText) {
        String f = fold(userText);
        Set<String> out = new LinkedHashSet<>();
        for (String[] r : ROUTES) {
            if (Pattern.compile(r[1]).matcher(f).find()) out.add(r[0]);
        }
        if (out.contains("f1") && !estDemandeF1(f)) out.remove("f1");
        // « Réorganise mon planning, je n'ai que 2 h » : il organise ses tâches, il ne lit pas l'agenda.
        if (com.pegasuscorp.orbe.chat.Organisation.estOrganisation(userText)) {
            out.remove("agenda");
            out.remove("notepad");
        }
        if (Q_MSG_UNREAD.matcher(f).find()) {
            out.add("messageries");
            out.remove("sms");
        }
        if (out.contains("sms") || out.contains("call")) out.add("contacts");
        boolean keepForQuestion = out.contains("weather") || out.contains("wikipedia")
                || out.contains("news") || out.contains("messageries")
                || out.contains("brief") || out.contains("f1") || out.contains("batterie");
        // Question de culture → cloud discussion, sauf si un outil local pertinent est déjà routé
        if (f.matches("^(qui|pourquoi|comment|combien|c'est quoi|explique).*") && !keepForQuestion) {
            out.clear();
        }
        // Question sur ce qu'il sait de l'utilisateur (« tu te souviens de ce que j'aime comme
        // musique ? ») → discussion avec les souvenirs, pas une commande Spotify.
        if (f.matches("^(tu te souviens|te souviens-tu|tu te rappelles|tu sais ce que|tu sais quel|"
                + "est-ce que tu sais|est-ce que tu te souviens|qu'est-ce que j'aime|"
                + "qu'est ce que j'aime|c'est quoi mon|c'est quoi ma|quel est mon|quelle est ma).*")) {
            out.clear();
        }
        // « rappelle-toi » = mémoire durable ; « rappelle-moi » = rappel / bloc-notes
        if (f.matches("^rappelle[- ]?moi\\b.*")) {
            out.remove("memory");
            if (!out.contains("notepad")) out.add("notepad");
        }
        return new ArrayList<>(out);
    }

    // ======================================================================
    // Modèle local en SORTIE COMPACTE : une ligne « outil action clé="valeur" »
    // imposée par une grammaire GBNF (≈3–25 jetons au lieu de 40–120 en JSON
    // tool_calls) ; prompt 3× plus court que les schémas OpenAI.
    // ======================================================================

    /** Spécification compacte d'un outil : actions, paramètres, aide, exemples (phrase → ligne). */
    private static final class Spec {
        final String[] actions, params;
        final String help;
        final String[][] examples;
        Spec(String[] actions, String[] params, String help, String[]... examples) {
            this.actions = actions; this.params = params; this.help = help; this.examples = examples;
        }
    }

    private static final java.util.Map<String, Spec> SPECS = new java.util.LinkedHashMap<>();
    static {
        SPECS.put("alarm", new Spec(new String[]{"add", "list"}, new String[]{"hour", "minute", "label", "days"},
                "réveil ; hour et minute en chiffres ; days seulement si répétition (1=lun…7=dim, ex. \"1,2,3,4,5\")",
                new String[]{"réveille-moi à 7h15 du lundi au vendredi", "alarm add hour=\"7\" minute=\"15\" days=\"1,2,3,4,5\""}));
        SPECS.put("timer", new Spec(new String[]{"start", "list"}, new String[]{"duration", "label"},
                "minuteur ; duration telle que dite",
                new String[]{"minuteur de 5 min pour le thé", "timer start duration=\"5 min\" label=\"thé\""}));
        SPECS.put("agenda", new Spec(new String[]{"add", "today", "tomorrow", "week", "delete"},
                new String[]{"title", "start", "location"},
                "agenda ; add = ajouter (start tel que dit, vide si pas de date) ; today/tomorrow/week = lire",
                new String[]{"ajoute réunion vendredi 10h au bureau", "agenda add title=\"réunion\" start=\"vendredi 10h\" location=\"bureau\""},
                new String[]{"j'ai des trucs aujourd'hui ?", "agenda today"}));
        SPECS.put("weather", new Spec(new String[]{}, new String[]{"city", "days"},
                "météo ; days = nombre de jours (1 = aujourd'hui, 2 = demain)",
                new String[]{"il fera beau à Nice demain ?", "weather city=\"Nice\" days=\"2\""}));
        SPECS.put("spotify", new Spec(new String[]{"play", "pause", "next", "previous"}, new String[]{"query"},
                "musique", new String[]{"mets un peu de rock", "spotify play query=\"rock\""}));
        SPECS.put("memory", new Spec(new String[]{"add", "forget"}, new String[]{"text"},
                "mémoire durable (préférences, infos perso)",
                new String[]{"souviens-toi que mon frère s'appelle Paul", "memory add text=\"mon frère s'appelle Paul\""}));
        SPECS.put("notepad", new Spec(new String[]{"add", "list", "done"}, new String[]{"text"},
                "bloc-notes / liste de tâches ou de courses",
                new String[]{"mets des piles sur ma liste", "notepad add text=\"des piles\""}));
        SPECS.put("sms", new Spec(new String[]{}, new String[]{"to", "message"},
                "SMS ; to et message UNIQUEMENT s'ils sont dits",
                new String[]{"écris à Léa que j'arrive", "sms to=\"Léa\" message=\"j'arrive\""}));
        SPECS.put("call", new Spec(new String[]{}, new String[]{"contact"},
                "appel téléphonique", new String[]{"appelle Marc", "call contact=\"Marc\""}));
        SPECS.put("brief", new Spec(new String[]{"brief", "detail", "list"}, new String[]{"query", "type"},
                "brief du matin (cache local, pas le web)",
                new String[]{"brief du matin", "brief brief"},
                new String[]{"plus de détail sur le brief", "brief detail"}));
        SPECS.put("f1", new Spec(new String[]{"debrief", "status", "live", "refresh"},
                new String[]{"mode", "text"},
                "F1 ; debrief par défaut, mode quick sauf « en détail »",
                new String[]{"debrief F1", "f1 debrief mode=\"quick\""},
                new String[]{"où en est la F1 ?", "f1 status"}));
        SPECS.put("messageries", new Spec(new String[]{"unread", "list", "open"},
                new String[]{"service", "categorie"},
                "SMS / WhatsApp / Messenger ; unread par défaut",
                new String[]{"mes SMS non lus", "messageries unread service=\"sms\""},
                new String[]{"qui m'a écrit", "messageries unread"}));
        SPECS.put("batterie", new Spec(new String[]{"etat", "conso", "recharges"}, new String[]{},
                "batterie du téléphone (app Jauge) ; etat = niveau et temps restant ; conso = apps qui la vident",
                new String[]{"il me reste combien de batterie ?", "batterie etat"},
                new String[]{"quelles applis vident ma batterie", "batterie conso"}));
        SPECS.put("wikipedia", new Spec(new String[]{}, new String[]{"query", "lang"},
                "Wikipedia ; query = sujet demandé",
                new String[]{"c'est quoi la photosynthèse", "wikipedia query=\"photosynthèse\""}));
        SPECS.put("news", new Spec(new String[]{}, new String[]{"query", "count"},
                "actualités FR ; query optionnel",
                new String[]{"les actus du jour", "news"},
                new String[]{"actualités sur le climat", "news query=\"climat\""}));
    }
    private static final Pattern KV = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    /** Outils du groupe ayant une spec compacte et existant dans Orbe. */
    private static List<String> compactTools(List<String> ids, ToolRegistry registry) {
        List<String> out = new ArrayList<>();
        for (String id : ids) if (SPECS.containsKey(id) && registry.findById(id) != null) out.add(id);
        return out;
    }

    private static boolean allowsAsk(List<String> tools) {
        return tools.contains("sms") || tools.contains("call");
    }

    /** Grammaire GBNF : une commande d'un des outils (ou « ? … » pour SMS / appel). */
    static String grammar(List<String> tools) {
        StringBuilder g = new StringBuilder();
        g.append("root ::= ").append(allowsAsk(tools) ? "ask | call" : "call").append('\n');
        g.append("ask ::= \"? \" [^\\n]{3,150}\n");
        g.append("val ::= \"\\\"\" [^\"\\n]{1,80} \"\\\"\"\n");
        StringBuilder call = new StringBuilder("call ::= ");
        for (int i = 0; i < tools.size(); i++) {
            String t = tools.get(i);
            Spec sp = SPECS.get(t);
            call.append(i > 0 ? " | " : "").append("t").append(t);
            g.append("t").append(t).append(" ::= \"").append(t).append('"');
            if (sp.actions.length > 0) {
                g.append(" (\" \" (");
                for (int k = 0; k < sp.actions.length; k++) g.append(k > 0 ? " | " : "").append('"').append(sp.actions[k]).append('"');
                g.append("))");
            }
            g.append(" (\" \" p").append(t).append(")*\n");
            g.append("p").append(t).append(" ::= (");
            for (int k = 0; k < sp.params.length; k++) g.append(k > 0 ? " | " : "").append('"').append(sp.params[k]).append('"');
            g.append(") \"=\" val\n");
        }
        g.append(call).append('\n');
        return g.toString();
    }

    /**
     * Même format que {@link #grammar} exprimé en expression régulière, pour la contrainte de
     * décodage de LiteRT-LM (qui n'accepte pas le GBNF de llama.cpp).
     */
    static String regex(List<String> tools) {
        StringBuilder calls = new StringBuilder();
        for (int i = 0; i < tools.size(); i++) {
            String t = tools.get(i);
            Spec sp = SPECS.get(t);
            if (i > 0) calls.append('|');
            calls.append(t);
            if (sp.actions.length > 0) calls.append(" (").append(String.join("|", sp.actions)).append(')');
            calls.append("( (").append(String.join("|", sp.params)).append(")=\"[^\"\\n]{1,80}\")*");
        }
        String c = "(" + calls + ")";
        return allowsAsk(tools) ? "(\\? [^\\n]{3,150}|" + c + ")" : c;
    }

    /** Prompt fixe (système + exemples) puis la phrase ; l'heure est à la fin (cache réutilisable). */
    static JSONArray compactMessages(List<String> tools, String userText) throws Exception {
        StringBuilder lines = new StringBuilder();
        for (String t : tools) {
            Spec sp = SPECS.get(t);
            lines.append("- ").append(t).append(" : ");
            if (sp.actions.length > 0) lines.append("actions ").append(String.join("|", sp.actions)).append(" ; ");
            lines.append(sp.help).append('\n');
        }
        String sys = "Tu es Pégase, l'assistant de ton utilisateur sur son téléphone. Tu le tutoies. "
                + "Réponds par UNE seule ligne : une commande « outil action clé=\"valeur\" » avec seulement "
                + "les paramètres utiles (valeurs telles que dites, rien d'inventé)"
                + (allowsAsk(tools) ? ", ou « ? » si le destinataire ou le contenu manque" : "")
                + ".\nOutils :\n" + lines;
        JSONArray m = new JSONArray().put(new JSONObject().put("role", "system").put("content", sys));
        for (String t : tools) {
            for (String[] ex : SPECS.get(t).examples) {
                m.put(new JSONObject().put("role", "user").put("content", ex[0]));
                m.put(new JSONObject().put("role", "assistant").put("content", ex[1]));
            }
        }
        String now = new SimpleDateFormat("EEEE d MMMM yyyy, HH'h'mm", Locale.FRENCH).format(new Date());
        m.put(new JSONObject().put("role", "user").put("content",
                userText.trim() + "\n\n(Nous sommes le " + now + ".)"));
        return m;
    }

    /** « alarm add hour="7" » → (outil, paramètres typés). null si illisible. */
    static Object[] parseCompact(String line, List<String> tools) throws Exception {
        String l = line.trim();
        int sp = l.indexOf(' ');
        String tool = sp < 0 ? l : l.substring(0, sp);
        if (!tools.contains(tool)) return null;
        JSONObject a = new JSONObject();
        String rest = sp < 0 ? "" : l.substring(sp + 1).trim();
        if (!rest.isEmpty() && !rest.contains("=")) {
            a.put("action", rest.split("\\s+")[0]);
        } else if (!rest.isEmpty() && rest.indexOf(' ') > 0 && !rest.substring(0, rest.indexOf(' ')).contains("=")) {
            a.put("action", rest.substring(0, rest.indexOf(' ')));
        }
        Matcher m = KV.matcher(rest);
        while (m.find()) {
            String k = m.group(1), v = m.group(2).trim();
            if (v.isEmpty()) continue;
            if (k.equals("hour") || k.equals("minute") || (tool.equals("weather") && k.equals("days"))) {
                if (!v.matches("\\d{1,2}")) continue;
                a.put(k, Integer.parseInt(v));
            } else if (tool.equals("alarm") && k.equals("days")) {
                JSONArray days = new JSONArray();
                for (String d : v.split("[,; ]+")) if (d.matches("[1-7]")) days.put(Integer.parseInt(d));
                if (days.length() > 0) a.put("days", days);
            } else {
                a.put(k, v);
            }
        }
        return new Object[]{tool, a};
    }

    /** Valeurs texte dont aucun mot n'est dans la phrase = recopiées d'un exemple → retirées. */
    static void dropCopiedValues(String tool, JSONObject a, String userText) {
        String f = fold(userText);
        java.util.Iterator<String> it = a.keys();
        List<String> drop = new ArrayList<>();
        while (it.hasNext()) {
            String k = it.next();
            // « start » vérifié aussi : sinon l'heure du message (« Nous sommes le… ») est recopiée
            if (k.equals("action") || k.equals("duration")) continue;
            Object v = a.opt(k);
            // Heure d'une alarme : un nombre absent de la phrase (« mets un réveil ») est inventé
            if (tool.equals("alarm") && (k.equals("hour") || k.equals("minute")) && v instanceof Number) {
                String num = String.valueOf(((Number) v).intValue());
                if (!Pattern.compile("(^|[^0-9])" + num + "([^0-9]|$)").matcher(f).find()) drop.add(k);
                continue;
            }
            if (!(v instanceof String)) continue;
            boolean seen = false;
            for (String w : fold((String) v).split("[^a-z0-9']+")) {
                if (w.length() >= 3 && f.contains(w)) { seen = true; break; }
            }
            if (!seen) drop.add(k);
        }
        for (String k : drop) a.remove(k);
    }

    /**
     * Demande au modèle local quoi faire. Bloquant (≈1–4 s à chaud) : hors thread UI.
     * @return décision, ou null → repli cloud.
     */
    public static Decision decide(LocalLlmServer server, ToolRegistry registry, String userText) {
        List<String> ids = route(userText);
        if (ids.isEmpty() || server == null || registry == null) return null;
        List<String> tools = compactTools(ids, registry);
        if (tools.isEmpty()) return null;
        long t0 = System.currentTimeMillis();
        try {
            if (!server.ensureStarted()) return null;
            JSONArray msgs = compactMessages(tools, userText);
            String key = String.join("+", ids);
            int slot = GROUPS.indexOf(key);
            String cacheName = slot >= 0 ? cacheName(key, msgs) : null;
            if (slot < 0) slot = LocalLlmServer.SLOT_COUNT - 1;      // combinaison rare
            JSONObject kw = new JSONObject().put("enable_thinking", false);
            JSONObject body = new JSONObject()
                    .put("messages", msgs)
                    .put("grammar", grammar(tools))
                    .put("regex", regex(tools))
                    .put("temperature", 0.2)
                    .put("max_tokens", 64)
                    .put("chat_template_kwargs", kw);
            JSONObject resp;
            if (cacheName != null) {
                JSONObject templateBody = new JSONObject().put("messages", msgs).put("chat_template_kwargs", kw);
                resp = server.chatInSlot(body, slot, cacheName, templateBody, 45_000);
            } else {
                body.put("id_slot", slot);
                resp = server.chat(body, 45_000);
            }
            String line = resp.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content", "").trim();
            Decision d = new Decision();
            d.latencyMs = System.currentTimeMillis() - t0;
            if (line.startsWith("?")) {
                // La question est formulée par le code (le modèle tourne mal ses phrases)
                d.clarification = tools.contains("call") && !tools.contains("sms")
                        ? "Qui veux-tu appeler ?"
                        : "À qui veux-tu envoyer un message, et qu'est-ce que je lui dis ?";
                return d;
            }
            Object[] parsed = parseCompact(line, tools);
            if (parsed == null) return null;
            String name = (String) parsed[0];
            JSONObject args = (JSONObject) parsed[1];
            dropCopiedValues(name, args, userText);
            fixAction(name, args, null);
            String ask = needsClarification(name, args, userText);
            if (ask == null && name.equals("alarm") && "add".equals(args.optString("action", "add"))
                    && !args.has("hour") && !HOUR.matcher(fold(userText)).find()) {
                ask = "À quelle heure ?";
            }
            if (ask != null) { d.clarification = ask; return d; }
            args = guard(name, args, userText);
            if (args == null) return null;
            d.toolIds.add(name);
            d.params.add(args);
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** Nom du cache : change si le prompt fixe (système + exemples) change. */
    private static String cacheName(String key, JSONArray msgs) throws Exception {
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < msgs.length() - 1; i++) prefix.append(msgs.getJSONObject(i).toString());
        return key.replace('+', '_') + "-c1-" + Integer.toHexString(prefix.toString().hashCode());
    }

    /**
     * Démarre le serveur et nettoie les caches obsolètes (bloquant, hors UI).
     * Appelé à l'ouverture de la discussion : le chargement (~7 s) se fait pendant la frappe.
     */
    public static void prewarm(LocalLlmServer server, ToolRegistry registry) {
        if (server == null || registry == null || !server.isAvailable()) return;
        if (!server.ensureStarted()) return;
        try {
            java.util.Set<String> keep = new java.util.HashSet<>();
            for (String key : GROUPS) {
                List<String> tools = compactTools(java.util.Arrays.asList(key.split("\\+")), registry);
                if (tools.isEmpty()) continue;
                keep.add(LocalLlmServer.fileFor(cacheName(key, compactMessages(tools, "x"))));
            }
            server.pruneCaches(keep);   // anciens formats / prompts modifiés
        } catch (Exception ignored) {
        }
    }

    /** Groupes d'outils ayant un slot (cache) réservé, index = numéro de slot. */
    private static final List<String> GROUPS = java.util.Arrays.asList(
            "alarm", "timer", "agenda", "weather", "spotify", "memory", "notepad",
            "sms+contacts", "call+contacts");

    private static final java.util.Map<String, String[]> KNOWN_ACTIONS = new java.util.HashMap<>();
    static {
        KNOWN_ACTIONS.put("notepad", new String[]{"add", "list", "list_history", "list_tomorrow", "remove", "done", "clear"});
        KNOWN_ACTIONS.put("memory", new String[]{"add", "list", "forget"});
        KNOWN_ACTIONS.put("alarm", new String[]{"add", "list", "recent"});
        KNOWN_ACTIONS.put("timer", new String[]{"start", "list", "recent", "open"});
        KNOWN_ACTIONS.put("agenda", new String[]{"add", "list", "today", "tomorrow", "week", "delete", "open"});
        KNOWN_ACTIONS.put("spotify", new String[]{"play", "playlist", "pause", "next", "previous", "now_playing"});
        KNOWN_ACTIONS.put("messageries", new String[]{"unread", "list", "open"});
        KNOWN_ACTIONS.put("brief", new String[]{"brief", "detail", "list"});
        KNOWN_ACTIONS.put("f1", new String[]{"debrief", "status", "live", "refresh"});
    }

    /** Action hors de l'énumération du schéma → action la plus probable. */
    static void fixAction(String tool, JSONObject a, JSONArray tools) throws Exception {
        JSONArray allowed = null;
        String[] known = KNOWN_ACTIONS.get(tool);
        if (known != null) allowed = new JSONArray(java.util.Arrays.asList(known));
        for (int i = 0; tools != null && i < tools.length(); i++) {
            JSONObject f = tools.getJSONObject(i).getJSONObject("function");
            if (!tool.equals(f.optString("name"))) continue;
            JSONObject props = f.optJSONObject("parameters") != null
                    ? f.getJSONObject("parameters").optJSONObject("properties") : null;
            JSONObject act = props != null ? props.optJSONObject("action") : null;
            if (allowed == null) allowed = act != null ? act.optJSONArray("enum") : null;
        }
        if (allowed == null || !a.has("action")) return;
        String cur = a.optString("action");
        for (int i = 0; i < allowed.length(); i++) if (cur.equals(allowed.optString(i))) return;
        // « note », « save », « create »… avec un contenu → ajout
        if (a.has("text") || a.has("title") || a.has("start") || a.has("hour")) a.put("action", "add");
        else if ("timer".equals(tool)) a.put("action", "start");
        else a.remove("action");
    }

    /** SMS / appel dont le destinataire ou le texte ne viennent pas de la phrase → on demande. */
    static String needsClarification(String tool, JSONObject a, String userText) {
        String f = fold(userText);
        if ("sms".equals(tool)) {
            String to = fold(a.optString("to", ""));
            String msg = fold(a.optString("message", ""));
            boolean toOk = !to.isEmpty() && f.contains(to.split(" ")[0]);
            boolean msgOk = false;
            for (String w : msg.split("[^a-z0-9']+")) {
                if (w.length() > 3 && f.contains(w)) { msgOk = true; break; }
            }
            if (!toOk && !msgOk) return "À qui veux-tu envoyer un message, et qu'est-ce que je lui dis ?";
            if (!toOk) return "À qui veux-tu envoyer ce message ?";
            if (!msgOk) return "Qu'est-ce que je lui écris ?";
        }
        if ("call".equals(tool)) {
            String c = fold(a.optString("contact", ""));
            if (c.isEmpty() || !f.contains(c.split(" ")[0])) return "Qui veux-tu appeler ?";
        }
        return null;
    }

    // ---- Garde-fous (ce que le petit modèle rate le plus) ----

    static JSONObject guard(String tool, JSONObject a, String userText) throws Exception {
        String f = fold(userText);
        switch (tool) {
            case "alarm": {
                if (a.has("days") && !REPEAT.matcher(f).find()) a.remove("days");
                if ("add".equals(a.optString("action", "add")) && !a.has("hour") && !a.has("time")) {
                    Matcher m = HOUR.matcher(f);
                    if (!m.find()) return null;
                    a.put("hour", Integer.parseInt(m.group(1)));
                    a.put("minute", m.group(2) != null ? Integer.parseInt(m.group(2)) : 0);
                }
                if (!a.has("action")) a.put("action", "add");
                return a;
            }
            case "timer": {
                if (!a.has("action")) a.put("action", "start");
                a.remove("confirm");
                a.remove("when");     // souvent l'heure du message recopiée
                if (a.has("label") && !f.contains(fold(a.optString("label")).split(" ")[0])) a.remove("label");
                if ("start".equals(a.optString("action"))) {
                    // Le code fait foi : « 30 sec » ne devient jamais 30 minutes.
                    Matcher m = DURATION.matcher(f);
                    if (m.find()) {
                        a.remove("minutes"); a.remove("seconds");
                        a.put("duration", m.group(0));
                    } else if (!a.has("minutes") && !a.has("seconds") && !a.has("duration")) {
                        return null;
                    }
                }
                return a;
            }
            case "notepad":
            case "memory": {
                // Pas d'échéance ni de projet inventés (souvent recopiés de l'heure du message)
                if (a.has("due_date") && !f.matches(".*(demain|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|\\d+ ?(janv|fev|mars|avr|mai|juin|juil|aout|sept|oct|nov|dec)).*"))
                    a.remove("due_date");
                if (a.has("projet_tag") && !f.contains("projet")) a.remove("projet_tag");
                a.remove("reminder_at");
                return a;
            }
            case "agenda": {
                String act = a.optString("action", "");
                Matcher p = PERIOD.matcher(f);
                if (p.find() && ("today".equals(act) || "list".equals(act))) {
                    String w = p.group();
                    if (w.equals("demain")) a.put("action", "tomorrow");
                    else if (w.equals("cette semaine")) a.put("action", "week");
                }
                String now = a.optString("action", "");
                if (now.equals("today") || now.equals("tomorrow") || now.equals("week")
                        || now.equals("list")) {
                    // Lecture : pas de titre / date recopiés de l'exemple de la description
                    a.remove("start"); a.remove("end"); a.remove("title");
                }
                return a;
            }
            case "sms":
                // Pas de texte inventé : le message doit venir de la phrase.
                if (a.optString("message", "").trim().isEmpty()) return null;
                return a;
            case "messageries":
                if (!a.has("action")) a.put("action", "unread");
                return a;
            case "wikipedia":
                if (!a.has("query")) {
                    Matcher wm = Pattern.compile(
                            "(?i)(?:c'est quoi|qu'est-ce que c'est|qu'est ce que c'est|"
                                    + "définition de|definition de)\\s+(.+)").matcher(userText.trim());
                    if (wm.find()) a.put("query", stripEnd(wm.group(1)));
                    else return null;
                }
                return a;
            case "news":
                return a;
            default:
                return a;
        }
    }

    // ---- Prompt ----

    private static JSONArray messages(String userText) throws Exception {
        String now = new SimpleDateFormat("EEEE d MMMM yyyy, HH'h'mm", Locale.FRENCH).format(new Date());
        // Prompt système FIXE (aucune heure dedans) : sinon le cache de préfixe ne sert jamais.
        String sys = "Tu es Pégase, l'assistant personnel de ton utilisateur sur son téléphone Android. "
                + "Tu le tutoies toujours. La date et l'heure actuelles sont indiquées à la fin "
                + "de chaque demande. "
                + "Utilise un outil quand c'est utile ; écris les dates, heures et durées comme "
                + "l'utilisateur les a dites (« jeudi 14h30 », « 12 minutes »). "
                + "Ne remplis que les paramètres nécessaires, rien d'inventé. "
                + "Si la demande est trop vague pour agir, pose UNE question courte. "
                + "Réponds en français, brièvement.";
        return new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", sys))
                .put(new JSONObject().put("role", "user").put("content", "Tu peux baisser le son ?"))
                .put(new JSONObject().put("role", "assistant").put("content",
                        "Je n'ai pas d'outil pour le volume ici, désolé. Utilise les boutons de ton téléphone."))
                .put(new JSONObject().put("role", "user").put("content", "Ok merci, t'es au top."))
                .put(new JSONObject().put("role", "assistant").put("content",
                        "Avec plaisir ! Dis-moi si tu as besoin d'autre chose."))
                .put(new JSONObject().put("role", "user").put("content",
                        userText.trim() + "\n\n(Nous sommes le " + now + ".)"));
    }

    private static JSONObject parseArgs(Object raw) {
        try {
            if (raw instanceof JSONObject) return (JSONObject) raw;
            String s = raw != null ? raw.toString() : "{}";
            return new JSONObject(s.isEmpty() ? "{}" : s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static String fold(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s.toLowerCase(Locale.FRENCH), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        return n.replace('’', '\'').replaceAll("\\s+", " ").trim();
    }
}
