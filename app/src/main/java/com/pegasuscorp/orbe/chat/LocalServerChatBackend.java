package com.pegasuscorp.orbe.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.pegasuscorp.orbe.chatbot.ChatbotEngine;
import com.pegasuscorp.orbe.chatbot.ChatbotStore;
import com.pegasuscorp.orbe.chatbot.ChatbotVoice;
import com.pegasuscorp.orbe.chatbot.Normalizer;
import com.pegasuscorp.orbe.llm.LocalLlmServer;
import com.pegasuscorp.orbe.llm.PegasePrompt;
import com.pegasuscorp.orbe.memory.UserProfileStore;
import com.pegasuscorp.orbe.tools.Tool;
import com.pegasuscorp.orbe.tools.ToolCallback;
import com.pegasuscorp.orbe.tools.ToolRegistry;
import com.pegasuscorp.orbe.tools.ToolResult;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Discussion 100 % téléphone : le modèle local ({@link LocalLlmServer}, Gemma 4 E2B) répond,
 * sans outils natifs (les petits modèles les appellent mal : 9/14 au banc), avec :
 * <ol>
 *   <li>un prompt court (personnalité, prénom, date) : la lecture du prompt coûte ~30 jetons/s ;</li>
 *   <li>les derniers tours de la conversation ;</li>
 *   <li>une décision « recherche web ou non » contrainte par grammaire, puis le moteur de
 *       recherche privé d'Orbe (outil {@code search}) dont le résultat est joint au message.</li>
 * </ol>
 * Les commandes (réveil, minuteur, agenda…) restent au {@link com.pegasuscorp.orbe.llm.LocalCommandRouter}.
 */
public final class LocalServerChatBackend implements ChatBackend {

    private static final String TAG = "LocalChat";
    private static final int MAX_WINDOW = 12;
    private static final int KEEP_AFTER_JUMP = 6;
    private static final int MAX_TURN_CHARS = 700;
    /** Budget prompt discussion (slot 4096 jetons ≈ 12–14k car. utiles). */
    private static final int CHAT_PROMPT_MAX_CHARS = 13_000;
    private static final int REPLY_MAX_TOKENS_SHORT = 220;
    private static final int REPLY_MAX_TOKENS_WEB = 280;
    /** Partage de vie, émotion, doute — un peu plus de place pour empathie + relance. */
    private static final int REPLY_MAX_TOKENS_EMOTION = 420;
    private static final int REPLY_MAX_TOKENS_EXPLAIN = 520;
    private static final int REPLY_MAX_TOKENS_DOCUMENT = 640;
    /** Tour personnel / émotionnel (hors petites phrases d'accueil). */
    static final Pattern EMOTIONAL_TURN = Pattern.compile(
            "\\b(j'ai peur|je stress|j'en ai (assez|marre)|ça me (fait|stress|inqui)|"
                    + "triste|content|heureux|déçu|déprime|inquiet|angoiss|émotion|"
                    + "si jamais|j'espère (pas|que)|je pense (arrêter|changer|quitter)|"
                    + "dernier .{0,25}(noël|fois)|plus en tant que|pré.?commande|"
                    + "c'est un pari|dur pour moi|pas facile pour moi|reconversion)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern EXPLAIN_ASK = Pattern.compile(
            "\\b(explique|expliques|d[ée]taille|d[ée]veloppe|raconte|en d[ée]tail|"
                    + "comment [çc]a marche|pourquoi .* en profondeur|"
                    + "r[ée]sume|r[ée]sume-moi|synth[èe]se|synth[ée]tise)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DOCUMENT_ATTACHED = Pattern.compile(
            "---\\s*\\nDocument joint", Pattern.CASE_INSENSITIVE);
    private static final int REPLY_TIMEOUT_MS = 240_000;
    /** Petites phrases sans besoin de web (évite une décision de ~3 s). */
    private static final Pattern SMALL_TALK = Pattern.compile(
            "^(salut|coucou|bonjour|bonsoir|hello|merci|ok|okay|d'accord|top|super|cool|génial|"
                    + "bonne nuit|à plus|a plus|ça va|ca va|oui|non|lol|mdr|haha)\\b.{0,25}$",
            Pattern.CASE_INSENSITIVE);

    private final Context app;
    private final ToolRegistry registry = new ToolRegistry();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    public LocalServerChatBackend(Context context) {
        this.app = context.getApplicationContext();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    @Override
    public String traceBackendLabel() {
        return "Local/" + LocalLlmServer.get(app).engineLabel();
    }

    @Override
    public void send(List<Turn> history, String userMessage, OnReply callback) {
        send(history, userMessage, callback, ChatSendOptions.legacy());
    }

    @Override
    public void send(List<Turn> history, String userMessage, OnReply callback,
            ChatSendOptions options) {
        final List<Turn> hist = history != null ? new ArrayList<>(history) : new ArrayList<>();
        // Sans historique = tâche de fond (résumé de session, tri des spams SMS, éditeur de
        // mémoire, traduction…) : réponse BRUTE. Surtout pas de recherche web (le texte d'un SMS
        // partirait chez Brave), ni personnalité, ni souvenirs, ni limite de 2-3 phrases.
        // La discussion passe toujours par ConversationManager, dont l'historique contient au
        // moins le tour en cours.
        final boolean raw = hist.isEmpty();
        io.execute(() -> {
            try {
                String reply = raw ? rawReply(userMessage) : reply(hist, userMessage, callback);
                main.post(() -> callback.onReply(reply));
            } catch (Exception e) {
                Log.w(TAG, "échec", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                main.post(() -> callback.onError("Modèle local : " + msg));
            }
        });
    }

    /** Boucle agentique non gérée en local : on rend le dernier résultat d'outil tel quel. */
    @Override
    public void sendAgenticContinuation(AgenticChain chain, ChatSendOptions options,
            OnReply callback) {
        if (chain != null && callback != null) {
            callback.onLlmReply(LlmReply.text(chain.lastToolResult()));
        }
    }

    /** Plafond d'un prompt de tâche de fond (≈3 300 jetons, slot de 4 096). */
    static final int RAW_MAX_CHARS = 11_000;

    /** Tâche de fond : le prompt tel quel, emplacement dédié, sans flux. */
    private String rawReply(String prompt) throws Exception {
        LocalLlmServer server = LocalLlmServer.get(app);
        if (!server.isAvailable()) {
            throw new IllegalStateException("le modèle " + LocalLlmServer.MODEL_LABEL
                    + " n'est pas installé (Réglages → Cerveau)");
        }
        if (!server.ensureStarted()) throw new IllegalStateException("démarrage impossible");
        JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "user")
                .put("content", clipRaw(prompt)));
        JSONObject body = new JSONObject()
                .put("messages", msgs)
                .put("temperature", 0.2)
                .put("max_tokens", 700)
                .put("id_slot", LocalLlmServer.BACKGROUND_SLOT)
                .put("cache_prompt", true)
                .put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));
        long t0 = System.currentTimeMillis();
        JSONObject r = server.chat(body, REPLY_TIMEOUT_MS);
        String out = r.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "").trim();
        Log.i(TAG, "tâche de fond " + (System.currentTimeMillis() - t0) + " ms, "
                + (prompt != null ? prompt.length() : 0) + " car. ["
                + (prompt == null ? "" : prompt.substring(0, Math.min(60, prompt.length()))
                        .replace('\n', ' ')) + "…]");
        if (out.isEmpty()) throw new IllegalStateException("réponse vide");
        return out;
    }

    /** Garde le début (consignes) et la fin (le plus récent) d'un prompt trop long. */
    static String clipRaw(String prompt) {
        if (prompt == null) return "";
        if (prompt.length() <= RAW_MAX_CHARS) return prompt;
        int head = RAW_MAX_CHARS / 3;
        int tail = RAW_MAX_CHARS - head - 20;
        return prompt.substring(0, head) + "\n[…]\n" + prompt.substring(prompt.length() - tail);
    }

    /** Banc (debug) : décision du chatbot et garde-fou du dernier appel de reply(). */
    volatile ChatbotEngine.Decision benchDecision;
    volatile String benchRaw;
    volatile boolean benchGuard;

    public ChatbotEngine.Decision benchDecisionForTest() { return benchDecision; }
    public String benchRawForTest() { return benchRaw; }
    volatile String benchThought;
    public String benchThoughtForTest() { return benchThought; }
    public boolean benchGuardForTest() { return benchGuard; }

    /** Banc des faits inventés (debug) : même chemin qu'un message tapé, historique vide. */
    public String benchReply(String user) throws Exception {
        benchDecision = null; benchRaw = null; benchGuard = false; benchThought = null;
        ChatbotEngine bot = ChatbotStore.of(app).get();
        if (bot != null) bot.resetConversation();
        return reply(new java.util.ArrayList<>(), user, null);
    }

    /**
     * Banc multi-tours (debug) : un tour d'une conversation rejouée. {@code history} contient
     * les tours précédents (utilisateur / Orbe) ; le chatbot n'est remis à zéro qu'au 1er tour.
     */
    public String benchTurn(List<Turn> history, String user) throws Exception {
        benchDecision = null; benchRaw = null; benchGuard = false; benchThought = null;
        lastSource = null;
        ChatbotEngine bot = ChatbotStore.of(app).get();
        if (bot != null && history.isEmpty()) bot.resetConversation();
        List<Turn> h = new java.util.ArrayList<>(history);
        h.add(new Turn(true, user));   // reply() retire le dernier tour utilisateur
        return reply(h, user, null);
    }

    /** Chemin de la dernière réponse (banque, reformule, libre…), pour le banc. */
    public static volatile JSONObject lastSource;

    /** Consignes et contraintes de la conversation en cours, tenues par le code. */
    final ConversationState etat = new ConversationState();

    /** Aucun tour avant le message en cours : nouvelle conversation, l'état repart de zéro. */
    static boolean nouvelleConversation(List<Turn> history) {
        int n = 0;
        for (Turn t : history) if (!t.system) n++;
        return n <= 1;
    }

    /** Entités actives du fil (renvois « il », « elle »). */
    final FilEntites fil = new FilEntites();

    private void preparerEtat(ChatbotEngine bot, List<Turn> history) {
        if (nouvelleConversation(history)) {
            etat.reset();
            fil.reset();
        }
        if (bot != null && bot.fiches() != null) {
            List<String> noms = new ArrayList<>();
            for (com.pegasuscorp.orbe.chatbot.Fiches.Entite e : bot.fiches().entites) {
                if ("projet".equals(e.type)) noms.add(e.nom);
            }
            etat.setNomsProjets(noms);
        }
    }

    /** Réponse construite par le code (question sur le fil, levée de consigne) : sortie directe. */
    private String reponseEtat(ChatbotEngine bot, String reply, String path) {
        if (bot != null) bot.rememberSpoken(reply);
        lastWebQuery = null;
        journalSource(path, null, null);
        etat.finDeTour();
        return reply;
    }

    private String reply(List<Turn> history, String userMessage, OnReply callback) throws Exception {
        String user = userMessage != null ? userMessage.trim() : "";
        // Chatbot hybride d'abord (règles + banque par sens + fiches, ≈15 ms) : une réponse
        // connue sort tout de suite, une idée est reformulée par l'E2B (plan-chatbot-hybride.md).
        ChatbotEngine bot = null;
        ChatbotEngine.Decision cb = null;
        String finalStep = null;   // « Je prépare ma réponse… » : affiché juste avant l'écriture
        final ThoughtComposer pensee = new ThoughtComposer();
        boolean factualBypass = false;   // banque écartée pour une question factuelle
        // État de la conversation (consignes, contraintes) : avant tout le reste.
        final long now = System.currentTimeMillis();
        ChatbotEngine botEtat = ChatbotStore.of(app).get();
        preparerEtat(botEtat, history);
        final com.pegasuscorp.orbe.chatbot.Fiches fiches = botEtat != null ? botEtat.fiches() : null;
        // Renvoi (« il l'a bien acceptée ») : le nom de l'entité du fil s'ajoute à la CLÉ de
        // recherche (banque, fiches, carnet), jamais au texte montré ni envoyé au modèle.
        final String cle = fil.cle(user, fiches);
        if (!cle.equals(user)) Log.i(TAG, "renvoi : clé de recherche « " + cle + " »");
        // Suite du message précédent (« préparer ça », « Et Léa a ri… ») : dit au modèle,
        // et la banque ne reformule pas (elle ne voit que le message seul).
        final String precedentUser = previousUserText(history, user);
        final Suite.Genre genreSuite = Suite.genre(user, precedentUser);
        final String ligneSuite = Suite.ligne(user, precedentUser);
        if (ligneSuite != null) Log.i(TAG, "suite du message précédent");
        // Changement de sujet (« Au fait… ») : le fil repart de zéro, sans l'historique.
        final boolean changeSujet = Suite.changeDeSujet(user);
        final List<String> nomsAvant = new ArrayList<>();
        if (changeSujet) {
            for (com.pegasuscorp.orbe.chatbot.Fiches.Entite e : fil.actives()) nomsAvant.add(e.nom);
            fil.reset();
            Log.i(TAG, "changement de sujet" + (nomsAvant.isEmpty() ? "" : " (on laisse " + nomsAvant + ")"));
        }
        fil.noter(user, fiches);
        final List<com.pegasuscorp.orbe.chatbot.Fiches.Entite> citees = fiches != null
                ? fiches.findInOrder(Normalizer.normalize(cle).key) : new ArrayList<>();
        // Carnet : phrases candidates et sujets du jour (fil à part, ≈ 1 ms).
        if (chatbotEligible(user)) {
            List<String> sujets = new ArrayList<>();
            for (com.pegasuscorp.orbe.chatbot.Fiches.Entite e : citees) sujets.add(e.nom);
            com.pegasuscorp.orbe.chatbot.CarnetStore.of(app).noterMessage(user, fiches, sujets);
        }
        ConversationState.Observation obs = etat.observe(user, now);
        if (obs.questionMeta) {
            Log.i(TAG, "question sur le fil : réponse construite par le code");
            return reponseEtat(botEtat, etat.reponseMeta(now), "etat_conversation");
        }
        if (!obs.consignesLevees.isEmpty() && user.split("\\s+").length <= 12) {
            return reponseEtat(botEtat, ConversationState.accuseLevee(obs.consignesLevees), "etat_levee");
        }
        if (obs.changed()) Log.i(TAG, "état : +" + obs.contraintesAjoutees.size() + " contrainte(s), +"
                + obs.consignesAjoutees.size() + " consigne(s), -" + obs.consignesLevees.size());
        // Reproche (« à côté de la plaque ») ou fausse prémisse (« mon téléphone c'est un iPhone ») :
        // pas de réponse toute faite de la banque, une consigne précise au modèle.
        final boolean reproche = Premisses.reproche(user);
        // Organisation (tâches + temps) et problème chiffré : le code calcule, le modèle explique,
        // jamais une réponse toute faite de la banque.
        final Organisation.Demande orga = Organisation.demande(user, userTurnsBefore(history, user));
        final String calculs = Calculs.ligne(user);
        final boolean raisonne = orga != null || !calculs.isEmpty();
        if (orga != null) Log.i(TAG, "organisation : " + orga.taches.size() + " tâche(s), " + orga.minutes + " min");
        if (!calculs.isEmpty()) Log.i(TAG, "problème chiffré : calculs du code");
        final Premisses.Premisse premisseObj = botEtat != null && botEtat.fiches() != null
                ? Premisses.detecte(user, Premisses.avecAppareil(botEtat.fiches().moi,
                        android.os.Build.MANUFACTURER, android.os.Build.MODEL)) : null;
        final String premisse = premisseObj == null ? null : premisseObj.ligne();
        if (reproche) Log.i(TAG, "reproche sur la réponse précédente");
        if (premisse != null) Log.i(TAG, "fausse prémisse relevée (fiche)");
        // Question de rappel (« Où habite ma sœur déjà ? ») : le code cherche la réponse dans la
        // conversation, puis le carnet, puis les fiches, et la donne comme UNE idée à reformuler.
        // Ni banque (« le chien de mon voisin » → le chien de la fiche) ni web (banc mémoire 2026-11-29).
        com.pegasuscorp.orbe.chatbot.Souvenance.Trouve souvenance = null;
        if (chatbotEligible(user) && !reproche && premisse == null && !etat.coupeSouvenirs(now)) {
            ChatbotEngine botS = ChatbotStore.of(app).get();
            if (botS != null) {
                try {
                    souvenance = com.pegasuscorp.orbe.chatbot.Souvenance.cherche(user, userTurnsBefore(history, user),
                            com.pegasuscorp.orbe.chatbot.CarnetStore.of(app).get(), fiches,
                            UserProfileStore.getInstance(app).getUserName(), com.pegasuscorp.orbe.chatbot.Carnet.jour(now));
                } catch (Exception e) {
                    Log.w(TAG, "souvenance : " + e.getMessage());
                }
                if (souvenance != null && etat.violeSujet(souvenance.idee, now)) souvenance = null;
                if (souvenance != null) {
                    bot = botS;
                    cb = souvenance.decision();
                    benchDecision = cb;
                    Log.i(TAG, "souvenance (" + souvenance.source + ") : « " + clip(souvenance.origine) + " »");
                } else if (com.pegasuscorp.orbe.chatbot.Souvenance.sansTrace(user, !citees.isEmpty())) {
                    Log.i(TAG, "question de rappel sans trace : réponse honnête du code");
                    String[] v = com.pegasuscorp.orbe.chatbot.Souvenance.SANS_TRACE;
                    return reponseEtat(botS, v[(int) (System.nanoTime() % v.length)], "memoire_sans_trace");
                }
            }
        }
        if (cb == null && chatbotEligible(user) && !reproche && premisse == null && !raisonne) {
            bot = ChatbotStore.of(app).get();
            if (bot != null) {
                cb = bot.decide(cle);
                benchDecision = cb;
                Log.i(TAG, "chatbot " + cb + (cb.ideas.isEmpty() ? "" : " idées=" + cb.ideas.size()));
                // Question factuelle (« qui est… », actu, prix…) : le web passe avant la banque.
                // (2026-11-27 : « qui est charcle leclerc ? » → banque « blague » à 0,70.)
                if (!"faible".equals(cb.zone) && webNeed(user) == WEB_YES && cb.score < 0.9f) {
                    Log.i(TAG, "chatbot ignoré : question factuelle, recherche web");
                    cb = null;
                    benchDecision = null;
                    factualBypass = true;
                }
            }
            if (cb != null) {
                // Vraies étapes du chatbot vers la ligne « réflexion » de la discussion.
                boolean reconnu = false;
                for (String st : cb.steps) {
                    if (st.startsWith("Je prépare") || st.startsWith("Je réfléchis")) {
                        finalStep = st;
                        continue;
                    }
                    String th = pensee.fromChatbotStep(st);
                    if (th != null) {
                        com.pegasuscorp.orbe.ui.ThinkingSteps.post(th);
                        reconnu = true;
                    }
                }
                if (!reconnu && !"forte".equals(cb.zone)) {
                    com.pegasuscorp.orbe.ui.ThinkingSteps.post(pensee.free(cb.task, user));
                }
                // Consigne en cours : la banque ne doit pas la contourner (sujet interdit, anglais).
                if (etat.violeSujet(cb.reply, now) || etat.has(ConversationState.Type.ANGLAIS, now)) {
                    cb.reply = "";
                    cb.ideas.clear();
                }
                for (java.util.Iterator<String> it = cb.ideas.iterator(); it.hasNext(); ) {
                    if (etat.violeSujet(it.next(), now)) it.remove();
                }
                cb.facts = etat.filtreFaits(cb.facts, now);
                if ("forte".equals(cb.zone) && !cb.reply.isEmpty()) {
                    lastWebQuery = null;
                    String direct = etat.applique(cb.reply, now);
                    if (!direct.equals(cb.reply)) bot.rememberSpoken(direct);
                    journalSource("banque", cb, null);
                    etat.finDeTour();
                    return direct;
                }
            }
        }
        LocalLlmServer server = LocalLlmServer.get(app);
        if (!server.isAvailable()) {
            throw new IllegalStateException("le modèle " + LocalLlmServer.MODEL_LABEL
                    + " n'est pas installé (Réglages → Cerveau)");
        }
        if (!server.ensureStarted()) throw new IllegalStateException("démarrage impossible");
        // Vraies étapes : où je réfléchis (PC / téléphone, réveil demandé), indices du moment.
        String engineStep = pensee.engine(server.isRemoteActive(), server.wakeRequestedLast);
        if (engineStep != null) com.pegasuscorp.orbe.ui.ThinkingSteps.post(engineStep);
        String contextStep = pensee.context(user, java.util.Calendar.getInstance());
        if (contextStep != null) com.pegasuscorp.orbe.ui.ThinkingSteps.post(contextStep);

        // L'historique fourni se termine par le tour utilisateur en cours : on le remplace
        // par userMessage (qui peut porter des consignes internes).
        if (!history.isEmpty() && history.get(history.size() - 1).fromUser) {
            history.remove(history.size() - 1);
        }
        String lastAssistant = changeSujet ? null : lastAssistantText(history);

        final boolean reformulate = cb != null && "moyenne".equals(cb.zone) && !cb.ideas.isEmpty()
                && (ligneSuite == null || souvenance != null);
        // Réponse libre derrière le chatbot (zone faible) : personnalité courte, sans le bloc
        // souvenirs ni la consigne « 4 à 6 phrases ». Le banc du 2026-11-25 montrait 60 %
        // d'inventions avec le grand prompt (« je me souviens de ton chien… », Fableris partout).
        // Question factuelle sortie de la banque : même prompt court (sans souvenirs) — le grand
        // prompt + souvenirs faisait 35 s sur CPU pour « qui est Charles Leclerc ? ».
        final boolean shortVoice = cb != null || factualBypass || reproche || premisse != null;
        // Demande de travail (« propose-moi trois choses… ») : l'E2B la traite avec de la place.
        final boolean task = cb != null && !reformulate && cb.task;

        String web = null;
        int need = reformulate || raisonne ? WEB_NO : webNeed(user);
        String query;
        String question = user;
        if (need != WEB_YES && lastWebQuery != null && QUESTION.matcher(user).find()
                && FOLLOW_UP.matcher(user).find()) {
            // « des explications à ça ? » juste après une recherche : même sujet, nouvel angle.
            // Le moteur cherche avec la QUESTION : elle doit porter le sujet, pas « ça ».
            query = lastWebQuery + " — " + user;
            question = query;
        } else {
            query = need == WEB_YES ? user
                    : need == WEB_ASK ? webQuery(server, user, lastAssistant) : null;
        }
        if (query != null) {
            com.pegasuscorp.orbe.ui.ThinkingSteps.post(factualBypass || need == WEB_YES
                    ? pensee.factual() + " " + pensee.searching() : pensee.searching());
            web = runSearch(query, question);
            com.pegasuscorp.orbe.ui.ThinkingSteps.post(pensee.searchFound(web));
        } else if (cb == null && !factualBypass) {
            com.pegasuscorp.orbe.ui.ThinkingSteps.post(pensee.free(false, user));
        }
        lastWebQuery = web != null ? query : null;
        // Politesse courte (bonjour, merci…) : on repart de zéro, sans souvenirs ni vieux sujet
        boolean social = isShortSocial(user);
        // Question sur votre passé commun (« où on en était », « notre dernière décision ») :
        // seuls les souvenirs font foi. Sans souvenir, réponse honnête SANS l'E2B, qui sinon
        // invente des décisions plausibles (Fableris, journal 2026-11-26).
        final boolean pastQ = ASKS_PAST.matcher(Normalizer.stripAccents(user.toLowerCase(java.util.Locale.FRENCH).replace('’', '\''))).find();
        String memories = social || (reformulate && !pastQ) || etat.coupeSouvenirs(now)
                || (shortVoice && !pastQ && !ASKS_MEMORY.matcher(user.replace('’', '\'')).find())
                ? null : memoriesFor(user);
        if (memories != null && etat.violeSujet(memories, now)) memories = null;
        if (memories != null) com.pegasuscorp.orbe.ui.ThinkingSteps.post(pensee.memoriesFound(memories));
        // Rappel (fiches + carnet + résumé du jour) : zone faible, tâche, chemin complet.
        // Rien en reformulation ni en zone forte (l'E2B recrachait les faits, 2026-11-25).
        final boolean memoireQ = pastQ || ASKS_MEMORY.matcher(user.replace('’', '\'')).find();
        com.pegasuscorp.orbe.chatbot.Rappel.Resultat rappel = null;
        if (!reformulate && web == null && !social && !etat.coupeSouvenirs(now)) {
            try {
                com.pegasuscorp.orbe.chatbot.CarnetStore cs = com.pegasuscorp.orbe.chatbot.CarnetStore.of(app);
                rappel = com.pegasuscorp.orbe.chatbot.Rappel.choisir(user, citees, cs.get(), cs.vecteurs(),
                        cb != null ? cb.embedding : null, now, memoireQ, t -> etat.violeSujet(t, now));
                if (rappel.lignes == 0) rappel = null;
            } catch (Exception e) {
                Log.w(TAG, "rappel : " + e.getMessage());
            }
        }
        if (pastQ && memories == null && web == null && rappel == null) {
            Log.i(TAG, "passé commun sans souvenir : réponse honnête sans E2B");
            String honest = NO_TRACE_REPLIES[(int) (System.nanoTime() % NO_TRACE_REPLIES.length)];
            if (bot != null) bot.rememberSpoken(honest);
            journalSource("passe_sans_souvenir", cb, null);
            return honest;
        }
        boolean emotional = !shortVoice && looksEmotionalTurn(user);

        JSONArray msgs = new JSONArray();
        // Reformulation : prompt court et 3 échanges (le grand prompt faisait broder l'E2B :
        // faits ajoutés, 4-6 phrases). LiteRT repart d'une conversation neuve à chaque appel,
        // changer de système ne coûte rien.
        // Longueur visée (moteur + message) : plus bavard sur le PC et quand il raconte.
        final ChatbotVoice.Longueur longueur =
                ChatbotVoice.longueur(server.isRemoteActive(), user, looksEmotionalTurn(user));
        msgs.put(new JSONObject().put("role", "system").put("content", shortVoice
                ? ChatbotVoice.persona(UserProfileStore.getInstance(app).getUserName(), longueur)
                : systemPrompt()));
        List<Turn> recent = changeSujet ? new ArrayList<>()
                : shortVoice ? lastTurns(history, 6)
                : social ? lastTurns(history, 2) : recentTurns(history);
        StringBuilder pendingSystem = new StringBuilder();
        String lastRole = "system";
        for (Turn t : recent) {
            if (t.system) {      // indice d'outil : rattaché au prochain message utilisateur
                pendingSystem.append('[').append(clip(t.text)).append("]\n");
                continue;
            }
            String role = t.fromUser ? "user" : "assistant";
            String text = clip(t.text);
            if (t.fromUser && pendingSystem.length() > 0) {
                text = pendingSystem + text;
                pendingSystem.setLength(0);
            }
            if (role.equals(lastRole)) {          // les gabarits exigent l'alternance
                JSONObject prev = msgs.getJSONObject(msgs.length() - 1);
                prev.put("content", prev.getString("content") + "\n" + text);
            } else {
                if (lastRole.equals("system") && role.equals("assistant")) {
                    msgs.put(new JSONObject().put("role", "user").put("content", "…"));
                }
                msgs.put(new JSONObject().put("role", role).put("content", text));
                lastRole = role;
            }
        }
        StringBuilder u = new StringBuilder(pendingSystem);
        if (memories != null) {
            u.append("[Tes souvenirs sur ").append(UserProfileStore.getInstance(app).getUserName())
                    .append(", à utiliser seulement si c'est vraiment pertinent pour ce message : ")
                    .append(memories).append("]\n");
        }
        if (pastQ) {
            u.append("[Question sur ce que vous avez dit ou décidé avant : réponds UNIQUEMENT avec ce ")
                    .append("qui est écrit dans les souvenirs ci-dessus. Pour tout le reste, dis ")
                    .append("franchement que tu n'en as pas de trace. N'invente aucune décision, étape, ")
                    .append("contrainte ni date, et n'écris jamais de texte entre crochets.]\n");
        }
        if (emotional && web == null) {
            u.append("[Tour personnel ou émotionnel : prends ton temps, 4 à 6 phrases, ")
                    .append("réagis à ce qu'il vient de dire, relance avec une question courte ")
                    .append("ou une invitation à en dire plus.]\n");
        }
        if (web != null) {
            u.append("[Ce que TA recherche web vient de trouver (pas dit par ")
                    .append(UserProfileStore.getInstance(app).getUserName())
                    .append(") : ").append(web).append("]\n");
        }
        // Pas d'heure ici ni dans le système : tout ce qui change d'un message à l'autre casse
        // le cache du serveur (≈600 jetons relus, ≈12–15 s). La date du jour suffit.
        if (rappel != null) {
            u.append(rappel.bloc);                          // fiches + carnet, 3 lignes datées
        } else if (cb != null && !reformulate && web == null && citees.isEmpty()) {
            u.append(ChatbotVoice.factsLine(cb.facts));     // (sans entité citée : faits de la banque)
        }
        if (task) u.append(ChatbotVoice.taskPrompt());
        u.append(com.pegasuscorp.orbe.chatbot.Adresse.ligneGenre(citees));   // « Rex : un mâle (dis « il ») »
        if (!reformulate) {
            u.append(Fond.ligne(user));   // comparaison / alternatives / apprendre : sur le fond
            // Sens lu de travers par le petit modèle (litote, énigme, blague, « en ») : dit en clair.
            u.append(Organisation.ligne(orga));
            u.append(calculs);
            String sens = Sens.lignes(user, precedentUser, userTurnsBefore(history, user));
            if (!sens.isEmpty()) {
                Log.i(TAG, "sens précisé au modèle : " + clip(sens.trim()));
                u.append(sens);
            }
        }
        if (reproche) u.append(Premisses.ligneReproche(precedentUser));
        if (premisse != null) u.append(premisse);
        if (ligneSuite != null) u.append(ligneSuite);
        if (changeSujet) u.append(Suite.ligneChangement());
        u.append(etat.lignePrompt(UserProfileStore.getInstance(app).getUserName(), now));
        user = fitUserMessage(user, estimatePromptChars(msgs, u, memories, web));
        if (reformulate) {
            u.append(ChatbotVoice.ideasPrompt(
                    UserProfileStore.getInstance(app).getUserName(), user, cb, longueur.idees));
        } else {
            u.append(user);
        }
        // Réflexion écrite par le modèle avant sa réponse (affichée dans le bloc 💭) :
        // une phrase pour Gemma (téléphone), un vrai petit monologue pour Qwen (PC, plus rapide).
        final boolean pc = server.isRemoteActive();
        final int maxThought = pc ? ThoughtSplit.MAX_THOUGHT_CHARS_PC : ThoughtSplit.MAX_THOUGHT_CHARS;
        u.append(pc ? ThoughtPrompt.forPc(new java.util.Random(), java.util.Calendar.getInstance(),
                lastAssistant, memories, userMessage) : THOUGHT_PROMPT);
        if (lastRole.equals("user")) {
            JSONObject prev = msgs.getJSONObject(msgs.length() - 1);
            prev.put("content", prev.getString("content") + "\n" + u);
        } else {
            msgs.put(new JSONObject().put("role", "user").put("content", u.toString()));
        }

        JSONObject body = new JSONObject()
                .put("messages", msgs)
                .put("temperature", reformulate ? ChatbotVoice.TEMP_IDEES
                        : web != null ? 0.4 : shortVoice ? ChatbotVoice.TEMP_LIBRE
                        : (emotional ? 0.78 : 0.7))
                .put("top_p", 0.9)
                .put("max_tokens", (reformulate ? longueur.tokensIdees
                        : task ? ChatbotVoice.MAX_TOKENS_TACHE
                        : shortVoice && web == null ? longueur.tokens
                        : raisonne ? Math.max(ChatbotVoice.MAX_TOKENS_TACHE, maxReplyTokens(user, false))
                        : maxReplyTokens(user, web != null)) + (pc ? THOUGHT_TOKENS_PC : THOUGHT_TOKENS))
                .put("id_slot", LocalLlmServer.CHAT_SLOT)
                .put("cache_prompt", true)
                .put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));
        if (server.usesLitert() && !LocalLlmServer.isModelLoaded()) {
            com.pegasuscorp.orbe.ui.ThinkingSteps.post(pensee.warmUp());
        }
        // (Le « plan » composé est remplacé par la vraie réflexion de Gemma, écrite juste après.)
        long t0 = System.currentTimeMillis();
        final String[] lastThought = {""};
        // Réflexion de Qwen (PC, « réfléchis bien… ») : affichée en direct dans la ligne 💭.
        LocalLlmServer.reasoningListener = com.pegasuscorp.orbe.ui.ThinkingSteps::live;
        String full;
        try {
        full = server.chatStream(body, REPLY_TIMEOUT_MS, acc -> {
            ThoughtSplit sp = ThoughtSplit.of(acc, false, maxThought);
            if (!sp.thought.equals(lastThought[0])) {
                lastThought[0] = sp.thought;
                com.pegasuscorp.orbe.ui.ThinkingSteps.live(sp.thought);
            }
            if (callback instanceof StreamOnReply && !sp.answer.isEmpty()) {
                String shown = PegasePrompt.sanitizeForDisplay(sp.answer);
                main.post(() -> ((StreamOnReply) callback).onPartial(shown));
            }
        });
        } finally {
            LocalLlmServer.reasoningListener = null;
        }
        ThoughtSplit finalSplit = ThoughtSplit.of(full, true, maxThought);
        String qwenThought = server.lastReasoning == null ? "" : server.lastReasoning.trim();
        benchThought = qwenThought.isEmpty() ? finalSplit.thought : qwenThought;
        com.pegasuscorp.orbe.ui.ThinkingSteps.liveDone(benchThought);
        if (!qwenThought.isEmpty()) Log.i(TAG, "réflexion de Qwen : " + qwenThought.length() + " car.");
        if (!finalSplit.thought.isEmpty()) Log.i(TAG, "pensée de Gemma : " + finalSplit.thought.length() + " car.");
        full = finalSplit.answer;
        // Réponse d'avant recopiée : une 2e tentative avec « tu as déjà dit… » (≈ +10 s, rare).
        {
            List<String> avant = new ArrayList<>();
            for (Turn t : lastTurns(history, 6)) if (!t.fromUser && !t.system && t.text != null) avant.add(t.text);
            String deja = ChatbotVoice.repete(full, avant);
            final boolean faux = ChatbotVoice.toutFaux(PegasePrompt.sanitizeForDisplay(full));
            if (deja != null && !reformulate || faux) {
                Log.i(TAG, faux ? "réponse sans contenu (promesse / consigne récitée) : 2e tentative"
                        : "réponse recopiée de la précédente : 2e tentative");
                JSONArray ms = body.getJSONArray("messages");
                JSONObject last = ms.getJSONObject(ms.length() - 1);
                last.put("content", (faux ? ChatbotVoice.LIGNE_SANS_FAUX : ChatbotVoice.ligneNePasRepeter(deja))
                        + last.getString("content"));
                body.put("temperature", Math.max(0.9, body.optDouble("temperature", 0.7)));
                try {
                    String full2 = server.chatStream(body, REPLY_TIMEOUT_MS, acc -> {
                        ThoughtSplit sp = ThoughtSplit.of(acc, false, maxThought);
                        if (callback instanceof StreamOnReply && !sp.answer.isEmpty()) {
                            String shown = PegasePrompt.sanitizeForDisplay(sp.answer);
                            main.post(() -> ((StreamOnReply) callback).onPartial(shown));
                        }
                    });
                    String a2 = ThoughtSplit.of(full2, true, maxThought).answer;
                    if (!a2.trim().isEmpty() && ChatbotVoice.repete(a2, avant) == null
                            && !ChatbotVoice.toutFaux(PegasePrompt.sanitizeForDisplay(a2))) full = a2;
                } catch (Exception e) {
                    Log.w(TAG, "2e tentative : " + e.getMessage());
                }
            }
            String sansRedite = ChatbotVoice.sansPhrasesRepetees(full, avant);
            if (!sansRedite.equals(full)) {
                Log.i(TAG, "phrase déjà dite retirée");
                full = sansRedite;
            }
        }
        Log.i(TAG, "réponse " + (System.currentTimeMillis() - t0) + " ms, web=" + (web != null)
                + ", souvenirs=" + (memories != null)
                + " · " + LocalLlmServer.describeTimings(server.lastTimings));
        // Limite de jetons atteinte (le serveur le dit) : on coupe à la dernière phrase complète,
        // même courte. Sinon la réponse est finie : point final si le modèle l'a oublié
        // (banc 2026-11-29 : « …le meilleur plat du jour » sans point, 131 jetons sur 300).
        final boolean coupee = "length".equals(server.lastFinishReason);
        if (coupee) Log.i(TAG, "réponse coupée par la limite de jetons");
        String out = coupee ? trimTruncated(PegasePrompt.sanitizeForDisplay(full).trim())
                : trimUnfinished(PegasePrompt.sanitizeForDisplay(full).trim());
        benchRaw = out;
        // Gabarit recopié (« On avait décidé de [résumer brièvement l'étape précédente] ») :
        // les phrases à trous partent ; s'il ne reste rien, réponse honnête.
        String filled = stripPlaceholders(out);
        if (!filled.equals(out)) {
            Log.i(TAG, "gabarit à crochets retiré de la réponse");
            out = filled.isEmpty() ? NO_TRACE_REPLIES[0] : filled;
        }
        // « J'ai bien noté… » : la discussion n'écrit rien (seuls les outils le font, avant elle).
        String sansFausseAction = ChatbotVoice.stripFakeActions(out);
        if (!sansFausseAction.equals(out)) {
            Log.i(TAG, "fausse action retirée (« j'ai noté… » sans outil)");
            out = sansFausseAction;
        }
        // Plan sans toutes les tâches, sans durées ou hors du temps donné : le plan du code.
        if (orga != null && !Organisation.planValide(out, orga)) {
            String plan = Organisation.planDuCode(orga);
            if (plan != null) {
                Log.i(TAG, "organisation : plan du modèle incomplet ou hors temps, plan du code");
                out = plan;
            }
        }
        // Conclusion contraire au calcul (« tu peux… mais non ») : la phrase du code.
        if (!calculs.isEmpty()) {
            String juste = Calculs.corrige(out, userMessage);
            if (!juste.equals(out)) {
                Log.i(TAG, "problème chiffré : conclusion corrigée par le calcul");
                out = juste;
            }
        }
        // Reproche : l'excuse est écrite par le code, le modèle a répondu au message d'avant.
        if (reproche) {
            out = Premisses.avecExcuse(out, new java.util.Random());
            Log.i(TAG, "reproche : excuse du code + réponse au message d'avant");
        }
        // Changement de sujet : les phrases qui ressortent l'entité d'avant partent.
        if (changeSujet) {
            String sans = Suite.sansSujetPrecedent(out, nomsAvant, user);
            if (!sans.equals(out)) {
                Log.i(TAG, "changement de sujet : phrase sur le sujet d'avant retirée");
                out = sans;
            }
        }
        // Fausse prémisse : la remarque est écrite par le code, le modèle a répondu sur le vrai appareil.
        if (premisseObj != null) {
            out = Premisses.avecRemarque(out, premisseObj);
            Log.i(TAG, "fausse prémisse : remarque du code");
        }
        // Il parle À l'utilisateur : ni 3e personne (« Yannick semble ravi »), ni vouvoiement.
        String adresse = com.pegasuscorp.orbe.chatbot.Adresse.tutoie(
                com.pegasuscorp.orbe.chatbot.Adresse.sansTroisiemePersonne(out,
                        UserProfileStore.getInstance(app).getUserName()));
        if (!coupee) adresse = com.pegasuscorp.orbe.chatbot.Adresse.pointFinal(adresse);
        if (!adresse.equals(out)) {
            Log.i(TAG, "adresse corrigée (3e personne / vouvoiement / point final)");
            out = adresse;
        }
        String sansJournee = Journee.sansJourneeInventee(out, user, userTurnsBefore(history, user));
        if (!sansJournee.equals(out)) {
            Log.i(TAG, "phrase inventée sur sa journée retirée");
            out = sansJournee;
        }
        String genre = com.pegasuscorp.orbe.chatbot.Adresse.sansMauvaisGenre(out, citees);
        if (!genre.equals(out)) {
            Log.i(TAG, "phrase au mauvais genre retirée (fiche)");
            out = genre;
        }
        // Même formule d'ouverture que l'une des 3 dernières réponses (« Pas mal, ») : retirée.
        List<String> previousReplies = new ArrayList<>();
        for (Turn t : lastTurns(history, 6)) if (!t.fromUser && !t.system && t.text != null) previousReplies.add(t.text);
        String sansTic = ChatbotVoice.stripRepeatedOpener(out, previousReplies);
        if (!sansTic.equals(out)) {
            Log.i(TAG, "formule d'ouverture répétée retirée");
            out = sansTic;
        }
        // Question finale seulement si le message l'appelle et pas déjà posée (sauf demande de travail).
        if (!task) {
            String sansQuestion = ChatbotVoice.rationQuestions(out, previousReplies, user);
            if (!sansQuestion.equals(out)) {
                Log.i(TAG, "question finale retirée (message qui ne l'appelle pas, ou question récente)");
                out = sansQuestion;
            }
        }
        if (cb != null) {
            out = ChatbotVoice.cleanEmojis(out);
            if (task) out = ChatbotVoice.stripGreeting(out);
            // « Ne me pose aucune question » : l'E2B finit quand même par « Qu'en penses-tu ? ».
            if (ChatbotVoice.forbidsQuestions(user)) out = ChatbotVoice.stripTrailingQuestions(out);
            // Garde-fou : un nombre ou un nom propre de l'idée a disparu → l'idée brute.
            // Garde-fou inverse : un nom propre ou un nombre qui ne vient de nulle part = inventé.
            if (reformulate && !out.equals(cb.ideas.get(0))) {
                StringBuilder provided = new StringBuilder(user).append('\n')
                        .append(String.join("\n", cb.ideas)).append('\n')
                        .append(String.join("\n", cb.facts)).append('\n')
                        .append(UserProfileStore.getInstance(app).getUserName());
                for (Turn t : lastTurns(history, 6)) if (t.text != null) provided.append('\n').append(t.text);
                if (ChatbotVoice.addedEssentials(out, provided.toString())) {
                    Log.i(TAG, "chatbot : fait ajouté par l'E2B, idée servie telle quelle");
                    benchGuard = true;
                    out = souvenance != null ? souvenance.repli : cb.ideas.get(0);
                }
            }
            // Réponse de mémoire : le souvenir doit rester (ni démenti ni perdu), sinon la phrase du code.
            if (reformulate && !benchGuard && cb.source != null && cb.source.startsWith("memoire:")
                    && !com.pegasuscorp.orbe.chatbot.Souvenance.reformulationFidele(out, cb.ideas.get(0), user)) {
                Log.i(TAG, "souvenance : reformulation infidèle, ses mots cités");
                benchGuard = true;
                out = souvenance != null ? souvenance.repli : cb.ideas.get(0);
            }
            bot.rememberSpoken(out);
        }
        // Consignes garanties par le code (sujet interdit, sans question, court, sans émoji).
        String respecte = etat.applique(out, now);
        if (!respecte.equals(out)) {
            Log.i(TAG, "état : réponse ajustée aux consignes");
            out = respecte;
            if (bot != null) bot.rememberSpoken(out);
        }
        etat.finDeTour();
        fil.noter(out, fiches);
        if (out.isEmpty()) throw new IllegalStateException("réponse vide");
        try {
            JSONObject src = new JSONObject()
                    .put("web", web != null)
                    .put("souvenirs", memories != null)
                    .put("prompt", shortVoice ? "court" : "complet")
                    .put("longueur", longueur.nom);
            if (rappel != null) src.put("rappel", new JSONArray(rappel.ids)).put("rappel_lignes", rappel.lignes);
            if (!cle.equals(userMessage == null ? "" : userMessage.trim())) src.put("renvoi", cle);
            if (ligneSuite != null) src.put("suite", genreSuite.name().toLowerCase(java.util.Locale.ROOT));
            if (cb != null && cb.evenement) src.put("evenement", true);
            if (cb == null && !factualBypass) src.put("chatbot", bot == null ? "non_consulte" : "aucun");
            if (!out.equals(benchRaw)) src.put("brut_llm", clip(benchRaw));
            journalSource(benchGuard ? "idee_brute" : reformulate ? "reformule" : task ? "tache"
                    : factualBypass ? "factuel" : cb != null ? "libre" : "complet", cb, src);
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Chemin de la réponse vers le journal d'entraînement (banque, reformulation, libre…). */
    private static void journalSource(String path, ChatbotEngine.Decision cb, JSONObject extra) {
        try {
            JSONObject d = extra != null ? extra : new JSONObject();
            if (cb != null) {
                d.put("zone", cb.zone).put("entree", cb.source)
                        .put("score", Math.round(cb.score * 100) / 100.0);
                if (!cb.ideas.isEmpty()) d.put("idee", clip(cb.ideas.get(0)));
                if (cb.task) d.put("demande_de_travail", true);
            }
            com.pegasuscorp.orbe.diag.TrainingJournal.noteSource(path, d);
            lastSource = new JSONObject(d.toString()).put("path", path);
        } catch (Exception ignored) {
        }
    }

    /** Passé commun : décisions, étapes, « où on en était » (texte sans accents, minuscules). */
    static final Pattern ASKS_PAST = Pattern.compile(
            "\\b((on|nous) (avait|avions) (decide|parle|discute|dit|prevu|choisi|convenu)"
                    + "|ou (on|nous) en (etait|etions)|la ou (on|nous) (s'etait|s'etions|etait) arretes?"
                    + "|(notre|nos|la) dernieres? decisions?|les decisions qu'on|ce qu'on avait (dit|decide|prevu)"
                    + "|notre historique|dans notre historique|dans tes souvenirs|consulte tes souvenirs"
                    + "|dont (on|nous) (avait|avons|avions) parle|tu te souviens (de ce qu|qu'on|quand on)"
                    + "|on reprend notre projet)");

    static final String[] NO_TRACE_REPLIES = {
            "Honnêtement, je n'ai aucune trace de ça dans mes souvenirs. Tu me redis où on en était ? Je le retiens ensuite.",
            "Je ne retrouve rien là-dessus dans ce que j'ai gardé, et je préfère ne pas inventer. Tu me rafraîchis la mémoire ?",
    };

    private static final Pattern PLACEHOLDER = Pattern.compile("\\[[^\\]\\n]*\\p{L}{3,}[^\\]\\n]*\\]");

    /** Retire les phrases qui contiennent un trou de gabarit « [mentionner la prochaine étape] ». */
    static String stripPlaceholders(String text) {
        if (text == null || !PLACEHOLDER.matcher(text).find()) return text == null ? "" : text;
        StringBuilder sb = new StringBuilder();
        for (String sentence : text.split("(?<=[.!?…])\\s+")) {
            if (PLACEHOLDER.matcher(sentence).find()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(sentence);
        }
        return sb.toString().trim();
    }

    /** Message ordinaire tapé ou dicté (pas de document joint, pas de consigne interne). */
    static boolean chatbotEligible(String user) {
        return user != null && !user.isEmpty() && user.length() <= 300 && !user.startsWith("[")
                && !DOCUMENT_ATTACHED.matcher(user).find();
    }

    /** Il parle de ses souvenirs : on garde le bloc souvenirs même derrière le chatbot. */
    /**
     * Le message demande ce qu'Orbe sait / a retenu → les souvenirs sont joints. Banc
     * 2026-11-29 : « tu as quoi dans ta mémoire concernant Fableris ? » et « je t'avais parlé
     * d'elle » passaient sans souvenirs (E2B : « je n'ai aucune info sur Fableris »).
     */
    static final Pattern ASKS_MEMORY = Pattern.compile(
            "(?<!\\p{L})(souviens|rappelles?|t'avais (dit|parl[ée])|je t'ai (dit|parl[ée])|on avait|"
                    + "tu sais (que|si|ce que|qui)|qu'est-ce que tu sais|que sais-tu|tu connais|"
                    + "(ta|dans ta|en) m[ée]moire|tes souvenirs|tu as retenu|t'as retenu|"
                    + "tu as (quoi|quelque chose) (sur|concernant|à propos)|t'as quoi sur)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static final int WEB_NO = 0, WEB_YES = 1, WEB_ASK = 2;
    /** Requête de la dernière recherche réussie (relances « et pourquoi ? »). */
    private volatile String lastWebQuery;
    private static final Pattern FOLLOW_UP = Pattern.compile(
            "\\b(explications?|pourquoi|comment [cç]a|plus de d[ée]tails|en savoir plus|"
                    + "et (lui|elle|eux|apr[eè]s)|quoi d'autre|c'est vrai|depuis quand|la suite)\\b",
            Pattern.CASE_INSENSITIVE);
    /** Demandes de faits frais sans ambiguïté : recherche directe, sans décision du modèle. */
    private static final Pattern WEB_SURE = Pattern.compile(
            "\\b(prix|tarifs?|combien co[uû]te|cours de|en bourse|r[ée]sultats?|score|classement|"
                    + "qui a gagn[ée]|vainqueur|actualit[ée]s?|news|derni[eè]res? nouvelles|"
                    + "horaires?|ouvert ce|programme t[ée]l[ée]|sorti[e]? quand|date de sortie|"
                    + "qu'a dit|qu'est-ce qu'a dit|d[ée]claration)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern QUESTION = Pattern.compile(
            "\\?|^(qui|que|quoi|quel|quelle|quels|quelles|quand|o[uù]|comment|pourquoi|combien|"
                    + "est-ce|c'est quoi|tu sais|tu connais|dis-moi|explique|raconte|on a des|"
                    + "il y a|y a-t-il)\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * Réponse coupée par la limite de longueur (« …n'étaient plus sombres, mais ») : on la ramène
     * à sa dernière phrase complète, si elle garde au moins la moitié du texte.
     */
    static String trimUnfinished(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.isEmpty() || t.matches("(?s).*[.!?…»\")\\]]\\s*$")
                || Character.getType(t.codePointBefore(t.length())) == Character.OTHER_SYMBOL
                || Character.isSurrogate(t.charAt(t.length() - 1))) {
            return t;   // fini proprement (ponctuation ou émoji)
        }
        int cut = -1;
        for (int i = t.length() - 1; i > 0; i--) {
            char c = t.charAt(i);
            if ((c == '.' || c == '!' || c == '?' || c == '…')
                    && (i + 1 == t.length() || Character.isWhitespace(t.charAt(i + 1)))) {
                cut = i + 1;
                break;
            }
        }
        if (cut < 0 || cut < t.length() / 2) return t;
        return t.substring(0, cut).trim();
    }

    /**
     * Réponse réellement coupée (finish_reason « length ») : dernière phrase complète, quelle
     * que soit sa longueur ; sans aucune fin de phrase, points de suspension.
     */
    static String trimTruncated(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.isEmpty() || t.matches("(?s).*[.!?…»\")\\]]\\s*$")) return t;
        for (int i = t.length() - 1; i > 0; i--) {
            char c = t.charAt(i);
            if ((c == '.' || c == '!' || c == '?' || c == '…')
                    && (i + 1 == t.length() || Character.isWhitespace(t.charAt(i + 1)))) {
                return t.substring(0, i + 1).trim();
            }
        }
        return t.replaceAll("[\\s,;:]+$", "") + "…";
    }

    /** Consigne de réflexion courte (une phrase) avant la réponse. */
    // L'exemple ne contient AUCUNE réponse : l'E2B recopiait « Grosse journée ? Repose-toi bien. »
    // mot pour mot (journal 2026-11-28 « on mange avec les copains », banc 2026-11-29).
    // Sans le mot « format » : l'E2B répondait « je garde bien le format en tête » (banc 2026-11-29).
    static final String THOUGHT_PROMPT = "\n\nCommence TOUJOURS ta réponse par <pensée>une phrase "
            + "courte à la première personne : ce que tu as compris et comment tu vas répondre</pensée>, "
            + "puis écris ta réponse à son message, avec tes propres mots. Exemple de pensée seulement : "
            + "<pensée>Il me raconte un truc qui lui fait plaisir, je réagis et je rebondis dessus.</pensée>";
    /** Place pour la pensée (~25-35 jetons). */
    static final int THOUGHT_TOKENS = 48;

    /** Monologue intérieur de Qwen sur le PC (consigne : {@link ThoughtPrompt}), ~60-110 jetons. */
    static final int THOUGHT_TOKENS_PC = 140;


    /** « cherche… », « sur internet » : demande explicite. */
    private static final Pattern WEB_EXPLICIT = Pattern.compile(
            "\\b(cherche|recherche|regarde sur|sur (le )?(web|net|internet)|google|v[ée]rifie en ligne)",
            Pattern.CASE_INSENSITIVE);
    /** Indices de fait récent / qui change. */
    private static final Pattern WEB_FRESH = Pattern.compile(
            "\\b(aujourd'hui|hier|avant-hier|ce matin|cette semaine|ce week-?end|en ce moment|"
                    + "actuellement|actuel(le)?s?|r[ée]cemment|derni[eè]re?s?|nouveaux?|nouvelles?|"
                    + "cette ann[ée]e|20[2-3][0-9]|maintenant|toujours en vie|est mort|d[ée]c[ée]d[ée])\\b",
            Pattern.CASE_INSENSITIVE);
    /** Question sur moi, toi ou nous : pas de web (avis, humeur, projets perso). */
    private static final Pattern WEB_PERSONAL = Pattern.compile(
            "\\b(je|j'|tu|t'|toi|moi|me|m'|mon|ma|mes|ton|ta|tes|on|nous|notre|nos|votre|vos)\\b",
            Pattern.CASE_INSENSITIVE);
    /** « tu sais / tu connais… » : demande de savoir malgré le « tu ». */
    private static final Pattern WEB_KNOW = Pattern.compile(
            "\\b(tu sais|sais-tu|tu connais|connais-tu|dis-moi|tu peux me dire|peux-tu me dire|"
                    + "tu pourrais me dire|tu me dis|t'as vu|tu as vu|tu as entendu)\\b", Pattern.CASE_INSENSITIVE);
    /** Questions de fait précis (personne, date, lieu, nombre). */
    private static final Pattern WEB_FACT = Pattern.compile(
            "^(qui|quand|o[uù]|combien|quel|quelle|quels|quelles)\\b|\\b(qui est|qui a|c'est qui|quand est|quand sort|quand a lieu|o[uù] est)\\b"
                    + "|\\b(me dire|savoir|sais-tu|tu sais)\\s+(qui|quand|o[uù]|combien|quel|quelle)\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * Décision web par règles, sans appel au modèle (≈10 s sur CPU) : oui pour les faits frais,
     * précis ou demandés ; non pour les avis, l'humeur, les explications générales.
     * (2026-11-27 : remplace la décision par Gemma, WEB_ASK n'est plus renvoyé.)
     */
    static int webNeed(String user) {
        String u = user == null ? "" : user.trim();
        if (u.length() <= 3 || SMALL_TALK.matcher(u).matches()) return WEB_NO;
        if (WEB_EXPLICIT.matcher(u).find() || WEB_SURE.matcher(u).find()) return WEB_YES;
        if (!QUESTION.matcher(u).find()) return WEB_NO;      // affirmation, émotion, opinion
        boolean personal = WEB_PERSONAL.matcher(u).find() && !WEB_KNOW.matcher(u).find();
        if (personal) return WEB_NO;                         // « tu penses quoi… », « je devrais… »
        if (WEB_FRESH.matcher(u).find() || WEB_FACT.matcher(u).find()) return WEB_YES;
        return WEB_NO;                                       // « pourquoi le ciel est bleu ? » : le modèle explique
    }

    /** Précharge la consigne de discussion dans son slot (ouverture du chat, hors UI). */
    public static void prewarm(Context ctx) {
        ChatbotStore.of(ctx).get();   // banque + empreintes (≈1-7 s la 1re fois)
        try {
            LocalLlmServer server = LocalLlmServer.get(ctx);
            if (!server.isAvailable() || !server.ensureStarted()) return;
            LocalServerChatBackend b = new LocalServerChatBackend(ctx);
            JSONArray m = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", b.systemPrompt()))
                    .put(new JSONObject().put("role", "user").put("content", "…"));
            server.chat(new JSONObject().put("messages", m).put("max_tokens", 1)
                    .put("id_slot", LocalLlmServer.CHAT_SLOT).put("cache_prompt", true)
                    .put("chat_template_kwargs", new JSONObject().put("enable_thinking", false)),
                    120_000);
            b.webQuery(server, "tu as vu le match d'hier ?", null);   // exemples de la décision en cache
        } catch (Exception e) {
            Log.w(TAG, "préchauffage : " + e.getMessage());
        }
    }

    private String systemPrompt() {
        UserProfileStore p = UserProfileStore.getInstance(app);
        String now = new SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRENCH).format(new Date());
        StringBuilder sb = new StringBuilder();
        sb.append("Tu es ").append(p.getAssistantName()).append(", l'assistant personnel de ")
                .append(p.getUserName()).append(", sur son téléphone. Tu le tutoies et tu lui parles directement ")
                .append("(jamais « vous », jamais de lui à la 3e personne). ")
                .append("Personnalité : ").append(p.getAssistantPersonality()).append('\n')
                .append("Réponds en français, comme à l'oral. Fait simple : 2 ou 3 phrases courtes ; ")
                .append("partage de vie, émotion ou doute : 4 à 6 phrases chaleureuses, empathie, ")
                .append("et souvent une question ou une relance en fin pour continuer la discussion. ")
                .append("Un peu plus long si besoin (explications détaillées sur demande). Sans listes, ")
                .append("markdown ni emojis. Reste sur ce que ").append(p.getUserName())
                .append(" vient de dire et ne contredis pas ce qu'il affirme sur sa propre vie. ")
                .append("Quand un bloc entre crochets donne ce que ta recherche web a trouvé, c'est ")
                .append("toi qui l'as cherché (dis « d'après ce que j'ai trouvé ») : appuie-toi dessus ")
                .append("et n'invente aucun chiffre, nom ni fait qui n'y figure pas ; si tu ne sais ")
                .append("pas, dis-le simplement. Recopie les nombres exactement comme dans la source ")
                .append("(« 2,126 € », pas « 2126 euros »). Tu es une IA : tu n'as ni journée, ni ")
                .append("activités, ni souvenirs personnels ; ne t'invente jamais de vie ou ")
                .append("d'expérience, ramène plutôt la conversation sur lui. Ce que tu sais de lui ")
                .append("vient seulement de cette consigne et des souvenirs entre crochets : cite un souvenir ")
                .append("seulement s'il colle vraiment au sujet du moment (sinon ignore-le). S'il te ")
                .append("demande si tu te souviens de quelque chose qui n'y est pas, dis honnêtement ")
                .append("que tu ne sais pas et propose qu'il te le dise. Tu ne peux pas agir (réveil, message, brief, "
                + "sms, F1…) dans cette réponse : ne dis JAMAIS « c'est fait » ou « je l'ai noté » pour une action ; ")
                .append("propose plutôt une commande claire (« mets un réveil à 7h », « brief du matin », …). ")
                // Règles du harnais de tests (cadrage Orbe, 2026-11-24)
                .append("Une question courte reçoit une réponse courte, sans pivoter vers un autre sujet. ")
                .append("Pas de flatterie (« excellente question », « super pertinent »), et pas de « n'hésite pas », ")
                .append("« il est important de noter », « en tant qu'assistant ». ")
                .append("Une question de culture générale se répond directement, sans détour.\n");
        List<String> projects = p.getProjectsList();
        if (projects != null && !projects.isEmpty()) {
            sb.append("Ses projets : ").append(String.join(", ",
                    projects.subList(0, Math.min(6, projects.size())))).append(".\n");
        }
        List<String> interests = p.getInterestsList();
        if (interests != null && !interests.isEmpty()) {
            sb.append("Ses centres d'intérêt : ").append(String.join(", ",
                    interests.subList(0, Math.min(6, interests.size())))).append(".\n");
        }
        sb.append("Nous sommes le ").append(now).append('.');
        return sb.toString();
    }

    /**
     * Décision contrainte par grammaire : « non » ou « web &lt;requête&gt; ». ~2–4 s à chaud.
     * @return la requête, ou null si pas de recherche.
     */
    private String webQuery(LocalLlmServer server, String user, String lastAssistant) {
        try {
            String sys = "Tu décides si la dernière phrase de l'utilisateur demande une information "
                    + "à vérifier sur le web : actualité, sport, résultats, personnes, entreprises, "
                    + "bourse, prix, horaires, lieux, déclarations, chiffres, événements récents. "
                    + "Réponds « web » suivi d'une requête courte avec les noms propres (complète "
                    + "avec le contexte si la phrase y fait référence), ou « non » pour une "
                    + "discussion, une opinion, une émotion, une blague ou une question sur lui.";
            JSONArray m = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", sys))
                    .put(new JSONObject().put("role", "user").put("content", "salut, ça va ?"))
                    .put(new JSONObject().put("role", "assistant").put("content", "non"))
                    .put(new JSONObject().put("role", "user").put("content",
                            "qui a gagné le dernier match du PSG ?"))
                    .put(new JSONObject().put("role", "assistant").put("content",
                            "web résultat dernier match PSG"))
                    .put(new JSONObject().put("role", "user").put("content",
                            "j'en ai marre de ma journée"))
                    .put(new JSONObject().put("role", "assistant").put("content", "non"))
                    .put(new JSONObject().put("role", "user").put("content", "qui es-tu ?"))
                    .put(new JSONObject().put("role", "assistant").put("content", "non"))
                    .put(new JSONObject().put("role", "user").put("content",
                            "(Contexte, ta réponse précédente : « Le cours d'Airbus a chuté de 8 % "
                                    + "cette semaine. »)\nil s'est passé quoi ?"))
                    .put(new JSONObject().put("role", "assistant").put("content",
                            "web raison chute action Airbus cette semaine"));
            String content = (lastAssistant != null
                    ? "(Contexte, ta réponse précédente : « " + clip(lastAssistant, 300) + " »)\n"
                    : "") + user;
            m.put(new JSONObject().put("role", "user").put("content", content));
            JSONObject body = new JSONObject()
                    .put("messages", m)
                    .put("grammar", "root ::= \"non\" | \"web \" [^\\n]{3,90}\n")
                    .put("regex", "non|web [^\\n]{3,90}")
                    .put("temperature", 0.1)
                    .put("max_tokens", 32)
                    .put("id_slot", LocalLlmServer.WEB_DECISION_SLOT)
                    .put("cache_prompt", true)
                    .put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));
            long t0 = System.currentTimeMillis();
            JSONObject r = server.chat(body, 60_000);
            String line = r.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content", "").trim();
            Log.i(TAG, "décision web " + (System.currentTimeMillis() - t0) + " ms : "
                    + (line.startsWith("web") ? "oui" : "non"));
            if (!line.startsWith("web ")) return null;
            String q = line.substring(4).trim();
            return q.isEmpty() ? null : q;
        } catch (Exception e) {
            Log.w(TAG, "décision web : " + e.getMessage());
            return null;
        }
    }

    /** Outil {@code search} d'Orbe (moteur privé, Tavily en secours, filtre de confidentialité). */
    private String runSearch(String query, String question) {
        Tool tool = registry.findById("search");
        if (tool == null) return null;
        final String[] out = {null};
        CountDownLatch done = new CountDownLatch(1);
        try {
            JSONObject params = new JSONObject().put("query", query).put("question", question);
            main.post(() -> tool.execute(app, params, new ToolCallback() {
                @Override public void onSuccess(ToolResult result) {
                    out[0] = result == null ? null : compactSearch(result);
                    done.countDown();
                }
                @Override public void onConfirmNeeded(String q, Runnable ok, Runnable cancel) {
                    done.countDown();
                }
                @Override public void onError(String error) {
                    out[0] = "(recherche impossible : " + error + ")";
                    done.countDown();
                }
            }));
            done.await(45, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
        return out[0];
    }

    /**
     * Réponse extraite + passages sourcés (contexte LLM du moteur), sans les consignes du
     * cloud, plafonné : chaque jeton du prompt coûte ~25 ms à lire sur le téléphone.
     */
    static String compactSearch(ToolResult r) {
        String ctx = r.llmContext;
        if (ctx == null || ctx.trim().isEmpty()) return clip(r.text, 600);
        StringBuilder sb = new StringBuilder();
        for (String line : ctx.split("\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("[") || l.startsWith("Question :")) continue;
            if (l.startsWith("Source ")) l = clip(l, 350);
            sb.append(l).append(' ');
            if (sb.length() > 1100) break;
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? clip(r.text, 600) : clip(out, 1200);
    }

    /** Jusqu'à 3 souvenirs pertinents (recherche sémantique locale, MiniLM), ou null. */
    private String memoriesFor(String user) {
        try {
            List<com.pegasuscorp.orbe.memory.MemoryEntry> mem =
                    com.pegasuscorp.orbe.memory.MemoryRepository.getInstance(app)
                            .getRelevantMemoriesSemantic(user, new ArrayList<>(), new ArrayList<>(), 3,
                                    com.pegasuscorp.orbe.memory.MemoryRepository.SEMANTIC_MIN_SCORE + 0.06f);
            if (mem == null || mem.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            for (com.pegasuscorp.orbe.memory.MemoryEntry m : mem) {
                if (m.content == null || m.content.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append(" ; ");
                sb.append(clip(m.content, 220));
            }
            return sb.length() == 0 ? null : sb.toString();
        } catch (Exception e) {
            Log.w(TAG, "souvenirs : " + e.getMessage());
            return null;
        }
    }

    private static String lastAssistantText(List<Turn> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            Turn t = history.get(i);
            if (!t.fromUser && !t.system && !t.text.isEmpty()) return t.text;
        }
        return null;
    }

    /** Premier tour gardé (texte), stable d'un message à l'autre tant que possible. */
    private String anchorText;

    /**
     * Fenêtre d'historique par PALIERS : même point de départ tant qu'on reste sous
     * {@link #MAX_WINDOW} tours, puis saut aux {@link #KEEP_AFTER_JUMP} derniers. Une fenêtre
     * qui glisse d'un tour à chaque message changerait le début du prompt → tout relu.
     */
    /** Dernier message de l'utilisateur avant {@code current} (null s'il n'y en a pas). */
    static String previousUserText(List<Turn> history, String current) {
        if (history == null) return null;
        String cur = current == null ? "" : current.trim();
        boolean skippedCurrent = false;
        for (int i = history.size() - 1; i >= 0; i--) {
            Turn t = history.get(i);
            if (!t.fromUser || t.system || t.text == null) continue;
            if (!skippedCurrent && t.text.trim().equals(cur)) { skippedCurrent = true; continue; }
            return t.text;
        }
        return null;
    }

    /** Les {@code n} derniers tours seulement (sans toucher à la fenêtre par paliers). */
    /** Ses messages de la conversation avant le message en cours (20 au plus, du plus ancien au plus récent). */
    static List<String> userTurnsBefore(List<Turn> history, String user) {
        List<String> out = new ArrayList<>();
        int end = history.size();
        if (end > 0 && history.get(end - 1).fromUser && user.equals(history.get(end - 1).text == null ? "" : history.get(end - 1).text.trim())) end--;
        for (int i = Math.max(0, end - 40); i < end; i++) {
            Turn t = history.get(i);
            if (t.fromUser && !t.system && t.text != null && !t.text.trim().isEmpty()) out.add(t.text.trim());
        }
        return out.size() > 20 ? new ArrayList<>(out.subList(out.size() - 20, out.size())) : out;
    }

    private static List<Turn> lastTurns(List<Turn> history, int n) {
        int start = Math.max(0, history.size() - n);
        return new ArrayList<>(history.subList(start, history.size()));
    }

    /** Message de politesse court : « bonjour », « merci », « ok ça va ? »… (pas une vraie question). */
    static boolean isShortSocial(String user) {
        if (user == null) return false;
        String t = user.trim().toLowerCase(java.util.Locale.FRENCH);
        if (t.isEmpty() || t.length() > 30) return false;
        return t.matches("^(bonjour|bonsoir|salut|hello|coucou|hey|merci|merci beaucoup|ok|okay|d'accord|"
                + "oui|non|super|top|parfait|ça va|ca va|bonne nuit|à plus|a plus)"
                + "( (ça va|ca va|toi|vous|à toi|à vous|pégase|pegase))?[ !.?,…]*$");
    }

    private synchronized List<Turn> recentTurns(List<Turn> history) {
        int start = -1;
        if (anchorText != null) {
            for (int i = history.size() - 1; i >= 0; i--) {
                if (history.get(i).text.equals(anchorText)) { start = i; break; }
            }
        }
        if (start < 0 || history.size() - start > MAX_WINDOW) {
            start = Math.max(0, history.size() - KEEP_AFTER_JUMP);
        }
        anchorText = start < history.size() ? history.get(start).text : null;
        return new ArrayList<>(history.subList(start, history.size()));
    }

    private static String clip(String s) {
        return clip(s, MAX_TURN_CHARS);
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    static boolean looksEmotionalTurn(String user) {
        if (user == null || user.trim().isEmpty()) return false;
        String t = user.trim();
        if (SMALL_TALK.matcher(t).matches()) return false;
        if (t.length() < 12) return false;
        return EMOTIONAL_TURN.matcher(t).find();
    }

    static int maxReplyTokens(String user, boolean hasWeb) {
        if (user != null && DOCUMENT_ATTACHED.matcher(user).find()) return REPLY_MAX_TOKENS_DOCUMENT;
        if (user != null && EXPLAIN_ASK.matcher(user).find()) return REPLY_MAX_TOKENS_EXPLAIN;
        if (user != null && looksEmotionalTurn(user)) return REPLY_MAX_TOKENS_EMOTION;
        if (hasWeb) return REPLY_MAX_TOKENS_WEB;
        return REPLY_MAX_TOKENS_SHORT;
    }

    static int estimatePromptChars(JSONArray msgs, StringBuilder prefix, String memories, String web) {
        int n = prefix.length();
        if (memories != null) n += memories.length();
        if (web != null) n += web.length();
        try {
            for (int i = 0; i < msgs.length(); i++) {
                n += msgs.getJSONObject(i).optString("content", "").length();
            }
        } catch (Exception ignored) {
        }
        return n;
    }

    /** Tronque un message utilisateur trop long pour tenir dans le slot 4096. */
    public static String fitUserMessage(String user, int usedChars) {
        if (user == null) return "";
        int budget = CHAT_PROMPT_MAX_CHARS - usedChars - 400;
        if (budget < 1500) budget = 1500;
        if (user.length() <= budget) return user;
        int head = budget / 3;
        int tail = budget - head - 24;
        return user.substring(0, head) + "\n[… texte raccourci …]\n"
                + user.substring(user.length() - tail);
    }
}
