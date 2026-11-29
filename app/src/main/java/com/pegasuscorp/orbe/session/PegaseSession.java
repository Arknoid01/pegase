package com.pegasuscorp.orbe.session;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.pegasuscorp.orbe.bureau.BureauChatStore;
import com.pegasuscorp.orbe.bureau.BureauMarkdownBrain;
import com.pegasuscorp.orbe.bureau.BureauMarkdownParser;
import com.pegasuscorp.orbe.bureau.BureauPlanningBrain;
import com.pegasuscorp.orbe.bureau.BureauProject;
import com.pegasuscorp.orbe.chat.AgenticChain;
import com.pegasuscorp.orbe.chat.ApiKeyStore;
import com.pegasuscorp.orbe.chat.ChatBackend;
import com.pegasuscorp.orbe.chat.ChatBackendFactory;
import com.pegasuscorp.orbe.chat.ChatSendOptions;
import com.pegasuscorp.orbe.llm.ModelStore;
import com.pegasuscorp.orbe.chat.ChatSessionRegistry;
import com.pegasuscorp.orbe.chat.ChatSpokenErrors;
import com.pegasuscorp.orbe.chat.CloudModelStore;
import com.pegasuscorp.orbe.chat.ConversationManager;
import com.pegasuscorp.orbe.chat.LlmReply;
import com.pegasuscorp.orbe.chat.NativeToolCall;
import com.pegasuscorp.orbe.chat.ToolSuccessHint;
import com.pegasuscorp.orbe.diag.ReasoningCard;
import com.pegasuscorp.orbe.diag.ReasoningStore;
import com.pegasuscorp.orbe.diag.ReasoningTurnCollector;
import com.pegasuscorp.orbe.diag.Trace;
import com.pegasuscorp.orbe.memory.ContextAnalyzer;
import com.pegasuscorp.orbe.memory.IntentDetector;
import com.pegasuscorp.orbe.memory.ContextBuilder;
import com.pegasuscorp.orbe.memory.ContextIntent;
import com.pegasuscorp.orbe.memory.ContextSnapshot;
import com.pegasuscorp.orbe.memory.EphemeralMemoryFilter;
import com.pegasuscorp.orbe.orion.OrionPromptRewriter;
import com.pegasuscorp.orbe.orion.CodeLearnStore;
import com.pegasuscorp.orbe.orion.TaskRisk;
import com.pegasuscorp.orbe.orion.prompt.PromptCompiler;
import com.pegasuscorp.orbe.orion.prompt.ResolvedTask;
import com.pegasuscorp.orbe.orion.qa.OrionQaChecker;
import com.pegasuscorp.orbe.orion.search.FileLocation;
import com.pegasuscorp.orbe.tools.knowledge.BriefTool;
import com.pegasuscorp.orbe.tools.knowledge.DiagTool;
import com.pegasuscorp.orbe.tools.device.MathCalcTrigger;
import com.pegasuscorp.orbe.tools.EmptyToolParams;
import com.pegasuscorp.orbe.tools.Tool;
import com.pegasuscorp.orbe.tools.ToolCallValidator;
import com.pegasuscorp.orbe.tools.ToolCallback;
import com.pegasuscorp.orbe.tools.ToolDispatcher;
import com.pegasuscorp.orbe.tools.ToolRegistry;
import com.pegasuscorp.orbe.tools.ToolResult;
import com.pegasuscorp.orbe.tools.ToolTag;
import com.pegasuscorp.orbe.voice.LockSessionPolicy;
import com.pegasuscorp.orbe.voice.SpeechInputNormalizer;
import com.pegasuscorp.orbe.voice.handlers.SystemIntentHandler;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Session conversationnelle partagée — voix et texte via {@link ChatSessionRegistry}.
 */
public class PegaseSession {

    private static final Object LOCK = new Object();
    private static PegaseSession instance;
    private static long nextRequestId = 1L;

    /** Timeout LLM bureau (Markdown + canvas). */
    public static final long BUREAU_LLM_TIMEOUT_SEC = 15;

    private final Context appContext;
    private ConversationManager conversationOverride;
    private final ToolRegistry toolRegistry;
    private final ToolDispatcher toolDispatcher;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<SessionObserver> observers = new CopyOnWriteArrayList<>();

    private SessionContext sessionContext = new SessionContext(Channel.TEXT, false);
    /** init() d'un autre canal pendant un tour — appliqué à {@link #endTurn()}. */
    private SessionContext pendingSessionContext;
    /** True entre le début de {@link #send} et la fin du tour (réponse / erreur). */
    private boolean turnInFlight;
    /** Canal figé pour le tour en cours (ignore les init() concurrents). */
    private Channel turnChannel;

    /** Contexte du tour en cours — boucle agentique après tool_calls natif. */
    private LlmReply pendingAssistantToolReply;
    private NativeToolCall pendingNativeToolCall;
    /**
     * Appels restants d'un même message assistant (lot) : exécutés dans l'ordre, sans nouvel
     * aller-retour LLM, puis le modèle reçoit tous les résultats.
     */
    /** Consignes reçues pendant un tour agentique, injectées à la prochaine étape LLM. */
    /** Lot d'appels restants et consignes du tour agentique en cours. */
    private final AgenticTurnQueues queues = new AgenticTurnQueues();
    private AgenticChain activeAgenticChain;
    private ChatSendOptions activeAgenticOptions;
    private long activeRequestId;
    private int agenticStepIndex;
    /** Invalide les callbacks agentiques après {@link #clearAgenticState()}. */
    private long agenticOperationGeneration;
    /** Collecte outils / sources pour la ReasoningCard du tour. */
    private ReasoningTurnCollector turnReasoning;
    /** Intent du tour — une seule analyse + un seul {@code routing_match} par message user. */
    private ContextIntent currentTurnIntent;
    /** Texte affiché pour le tour (journal / ombre cloud), sans corps de document joint. */
    private String currentTurnUserMessage;

    /**
     * FileLocation du dernier {@link #rewriteOrionPrompt} (phase plan).
     * À propager vers OrionPromptBuilder — ne pas re-résoudre à l'exécution.
     */
    private volatile FileLocation lastOrionPlanFileLocation;

    private PegaseSession(Context context) {
        appContext = context.getApplicationContext();
        toolRegistry = new ToolRegistry();
        toolDispatcher = new ToolDispatcher(toolRegistry);
    }

    /** Tests : session isolée avec {@link ConversationManager} injecté. */
    PegaseSession(Context context, ConversationManager conversation, ToolRegistry registry) {
        appContext = context != null ? context.getApplicationContext() : null;
        conversationOverride = conversation;
        toolRegistry = registry != null ? registry : new ToolRegistry();
        toolDispatcher = new ToolDispatcher(toolRegistry);
    }

    public static PegaseSession get(Context ctx) {
        synchronized (LOCK) {
            if (instance == null) {
                instance = new PegaseSession(ctx);
            }
            return instance;
        }
    }

    public static void reset(Context ctx) {
        synchronized (LOCK) {
            instance = null;
            ReasoningStore.clear();
            if (ctx != null) {
                ChatSessionRegistry.recreate(ctx);
            }
        }
    }

    /**
     * Configure le canal pour le prochain tour. Si un tour est en vol et que le canal
     * change (voix ↔ copilote ↔ texte…), le contexte est mis en attente pour ne pas
     * écraser les options / outils du tour courant.
     */
    public synchronized void init(SessionContext ctx) {
        if (ctx == null) return;
        if (turnInFlight && sessionContext != null
                && sessionContext.channel != ctx.channel) {
            pendingSessionContext = ctx;
            Trace.error("session", "init deferred channel=" + ctx.channel
                    + " (busy " + sessionContext.channel + ")");
            return;
        }
        sessionContext = ctx;
        if (pendingSessionContext != null
                && pendingSessionContext.channel == ctx.channel) {
            pendingSessionContext = null;
        }
    }

    /**
     * Arrête le tour en cours : les callbacks LLM/outils encore en vol sont ignorés, la file
     * d'appels et les consignes en attente sont vidées.
     *
     * @return true si un tour était en cours
     */
    public boolean cancelTurn() {
        boolean was = turnInFlight;
        ConversationManager conv = conversation();
        if (conv != null) conv.cancelInFlight();
        clearAgenticState();
        endTurn();
        return was;
    }

    /**
     * Ajoute une consigne au tour agentique en cours (« et ajoute aussi… »). Elle est lue par le
     * modèle à sa prochaine étape, sans interrompre l'outil en cours ni relancer le tour.
     *
     * @return false si aucun tour agentique n'est en cours (l'appelant envoie alors normalement)
     */
    public boolean steer(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        if (!turnInFlight || !useAgenticLoop()) return false;
        if (activeAgenticChain == null && pendingNativeToolCall == null) return false;
        if (queues.isIdleTooLong()) return false;
        int pending = queues.addSteering(text.trim());
        Trace.error("agentic", "steering reçu (" + pending + " en attente)");
        return true;
    }

    private void applyPendingSteering() {
        queues.touch();
        queues.drainSteeringInto(activeAgenticChain);
    }

    /** Dernier tour terminé : texte, heure, traité en local ? (suivi de conversation) */
    private String prevReply = "";
    private long prevReplyAt;
    private boolean prevWasLocal;
    private boolean currentTurnLocal;
    /** Qui a décidé ce tour en local (« Local/analyseur », « Local/Qwen… ») — étiquette UI. */
    private String currentTurnChooser = "";

    private void beginTurn() {
        turnInFlight = true;
        turnChannel = sessionContext.channel;
        lastTurnReplyText = "";
        currentTurnLocal = false;
        currentTurnChooser = "";
        if (turnChannel == Channel.TEXT && appContext != null) {
            com.pegasuscorp.orbe.ChatProgressNotifier.onTurnStart(appContext);
        }
    }

    /** Dernier texte de réponse du tour (pour la notification « Pégase a répondu »). */
    private String lastTurnReplyText = "";

    /** Fin de tour — applique un {@link #init} différé s'il y en a un. */
    private synchronized void endTurn() {
        if (!turnInFlight) return;
        prevReply = lastTurnReplyText != null ? lastTurnReplyText : "";
        prevReplyAt = System.currentTimeMillis();
        prevWasLocal = currentTurnLocal;
        if (turnChannel == Channel.TEXT && appContext != null) {
            com.pegasuscorp.orbe.ChatProgressNotifier.onTurnEnd(appContext, lastTurnReplyText);
        }
        turnInFlight = false;
        turnChannel = null;
        if (pendingSessionContext != null) {
            sessionContext = pendingSessionContext;
            pendingSessionContext = null;
            Trace.error("session", "applied deferred init channel=" + sessionContext.channel);
        }
    }

    private Channel effectiveChannel() {
        Channel locked = turnChannel;
        return locked != null ? locked : sessionContext.channel;
    }

    public void addObserver(SessionObserver obs) {
        if (obs != null && !observers.contains(obs)) {
            observers.add(obs);
        }
    }

    public void removeObserver(SessionObserver obs) {
        observers.remove(obs);
    }

    public ConversationManager getConversation() {
        return conversation();
    }

    public void enter() {
        conversation().enter();
    }

    public boolean exit() {
        return conversation().exit();
    }

    public boolean isActive() {
        return conversation().isActive();
    }

    public ConversationManager recreate(Context ctx) {
        if (conversationOverride != null) {
            return conversationOverride;
        }
        Context use = ctx != null ? ctx : appContext;
        return ChatSessionRegistry.recreate(use);
    }

    public void send(String userMessage, SessionObserver obs) {
        send(userMessage, userMessage, obs);
    }

    public void send(String payload, String displayText, SessionObserver obs) {
        if (payload == null || payload.trim().isEmpty()) {
            notifyError(obs, "Message vide.");
            return;
        }
        ConversationManager conv = conversation();
        ensureEntered(conv);

        // Tour en cours : « stop » l'annule, toute autre consigne est ajoutée au tour (steering).
        if (turnInFlight && !PendingToolConfirm.hasPending()) {
            String incoming = displayText != null ? displayText : payload;
            if (TurnCancelPolicy.isCancel(incoming)) {
                cancelTurn();
                notifyReply(obs, "D'accord, j'arrête.", false);
                return;
            }
            if (steer(incoming)) return;
        }

        // Confirm / choix outil → réponse dans la discussion (pas de popup système)
        if (PendingToolConfirm.hasPending()) {
            String userVisible = displayText != null ? displayText : payload;
            conv.recordUserMessage(userVisible);
            if (PendingToolConfirm.tryResolve(userVisible)) {
                notifyReply(obs, "", false);
                return;
            }
            if (PendingToolConfirm.isChoice()) {
                String again = PendingToolConfirm.question();
                String remind = again != null ? again
                        : "Dis le numéro de l'option, ou annule.";
                conv.recordToolReply(remind);
                notifyReply(obs, remind, false);
                return;
            }
            String q = PendingToolConfirm.question();
            String remind = "Je n'ai pas bien compris. "
                    + (q != null ? q : "Confirme ?")
                    + " Dis oui, non, ou annule.";
            conv.recordToolReply(remind);
            notifyReply(obs, remind, false);
            return;
        }

        clearAgenticState();
        beginTurn();
        activeRequestId = nextRequestId++;
        String userVisible = displayText != null ? displayText : payload;
        beginTurnReasoning(userVisible);
        traceUserIngress(userVisible);

        if (MathCalcTrigger.matches(userVisible)
                || MathCalcTrigger.matches(payload)) {
            dispatchDeterministicCalc(conv, userVisible, obs);
            return;
        }

        // « plus de détail » après un brief → cache local, 0 appel LLM / brief()
        if (tryBriefDetailShortCircuit(conv, userVisible, obs)) {
            return;
        }

        // Questions diag / « as-tu appelé diag ? » → local, sans LLM (évite inventer un quota)
        if (tryDiagLocalShortCircuit(conv, userVisible, obs)) {
            return;
        }

        // Batterie / heure / date → device local (évite prose LLM après un device({}) raté)
        if (tryDeviceLocalShortCircuit(conv, userVisible, obs)) {
            return;
        }

        // « ouvre Cursor » (raccourci web / app) → open_app local, jamais le LLM
        // qui invente « ça tourne déjà » sans relancer.
        if (tryOpenAppLocalShortCircuit(conv, userVisible, obs)) {
            return;
        }

        // Commande simple (réveil, minuteur, agenda, notes…) → modèle local sur le téléphone.
        // Repli automatique sur le cloud si le local ne sait pas faire.
        if (tryLocalLlmShortCircuit(conv, userVisible, payload, displayText, obs)) {
            return;
        }

        sendToCloud(conv, payload, displayText, userVisible, obs);
    }

    /** Envoi au fournisseur cloud (chaîne Groq → Cerebras → OpenRouter). */
    private void sendToCloud(ConversationManager conv, String payload, String displayText,
            String userVisible, SessionObserver obs) {
        ChatSendOptions sendOptions = buildSendOptions(userVisible);

        notifyLlmStart(obs);

        // Mode « Toujours local » : pas d'outils natifs côté modèle, la réponse s'écrit en direct.
        boolean localOnly = appContext != null
                && com.pegasuscorp.orbe.llm.LocalLlmServer.isLocalOnly(appContext);
        boolean stream = sessionContext.streamingEnabled && conv.supportsStreaming()
                && (!sendOptions.nativeTools || localOnly);
        if (stream) {
            conv.send(payload, displayText, new ChatBackend.StreamOnReply() {
                @Override
                public void onPartial(String accumulated) {
                    main.post(() -> notifyPartial(obs, accumulated));
                }

                @Override
                public void onReply(String reply) {
                    main.post(() -> handleLlmReply(conv, LlmReply.text(reply), obs));
                }

                @Override
                public void onError(String error) {
                    main.post(() -> handleLlmTransportError(conv, error, obs));
                }
            }, sendOptions);
        } else {
            conv.send(payload, displayText, new ChatBackend.OnReply() {
                @Override
                public void onReply(String reply) {
                    main.post(() -> handleLlmReply(conv, LlmReply.text(reply), obs));
                }

                @Override
                public void onLlmReply(LlmReply reply) {
                    main.post(() -> handleLlmReply(conv, reply, obs));
                }

                @Override
                public void onError(String error) {
                    main.post(() -> handleLlmTransportError(conv, error, obs));
                }
            }, sendOptions);
        }
    }

    /**
     * Édition collaborative Markdown — via le backend PegaseSession, sans polluer l'historique chat.
     */
    public void editBureauMarkdown(String documentMarkdown, String userRequest,
            BureauMarkdownBrain.Callback callback) {
        editBureauMarkdown(documentMarkdown, userRequest, callback, null);
    }

    /**
     * @param maxTokensOverride null = défaut canal BUREAU ; ex. cahier de conception = 4000
     */
    public void editBureauMarkdown(String documentMarkdown, String userRequest,
            BureauMarkdownBrain.Callback callback, Integer maxTokensOverride) {
        if (callback == null) return;
        String req = userRequest == null ? "" : userRequest.trim();
        if (req.isEmpty()) {
            main.post(() -> callback.onError("Demande vide."));
            return;
        }
        traceUserIngress(req);
        clearAgenticState();
        final String doc = documentMarkdown == null ? "" : documentMarkdown;
        final boolean questionMode = BureauMarkdownBrain.isQuestion(req);
        BureauMarkdownBrain.BuiltPrompt built =
                BureauMarkdownBrain.buildPromptMarkdown(appContext, doc, req);
        Trace.bureauAction("llm_request",
                questionMode ? "question" : "edit",
                built.contextChunks);
        final int contextChunks = built.contextChunks;
        String prompt = built.text;
        notifyLlmStart(null);
        ChatSendOptions opts = ChatSendOptions.legacy(Channel.BUREAU);
        if (maxTokensOverride != null && maxTokensOverride > 0) {
            opts = opts.withMaxTokens(maxTokensOverride);
        }
        conversation().completeEphemeral(prompt, new ChatBackend.OnReply() {
            @Override
            public void onLlmReply(LlmReply reply) {
                deliverBureauMarkdown(callback, doc, req, questionMode, contextChunks,
                        reply.content != null ? reply.content : "", false);
            }

            @Override
            public void onReply(String text) {
                deliverBureauMarkdown(callback, doc, req, questionMode, contextChunks,
                        text, false);
            }

            @Override
            public void onError(String error) {
                deliverBureauMarkdownFallback(callback, doc, req, contextChunks, error);
            }
        }, opts, channelTraceSource());
    }

    /**
     * Q&A fil Pégase bureau — historique {@link BureauChatStore}, hors chat voix/texte.
     */
    public void completeBureauThread(String documentMarkdown, String userMessage,
            List<BureauChatStore.Turn> bureauTurns, ChatBackend.OnReply callback) {
        if (callback == null) return;
        String req = userMessage == null ? "" : userMessage.trim();
        if (req.isEmpty()) {
            main.post(() -> callback.onError("Message vide."));
            return;
        }
        traceUserIngress(req);
        clearAgenticState();
        final String doc = documentMarkdown == null ? "" : documentMarkdown;
        BureauMarkdownBrain.BuiltPrompt built =
                BureauMarkdownBrain.buildThreadPrompt(appContext, doc, req);
        Trace.bureauAction("llm_request", "thread", built.contextChunks);
        List<ChatBackend.Turn> hist = new ArrayList<>();
        if (bureauTurns != null) {
            // Les derniers tours seulement (le prompt courant porte le doc)
            int start = Math.max(0, bureauTurns.size() - 12);
            for (int i = start; i < bureauTurns.size(); i++) {
                BureauChatStore.Turn t = bureauTurns.get(i);
                if (t == null || t.text == null || t.text.trim().isEmpty()) continue;
                hist.add(new ChatBackend.Turn(t.fromUser, t.text));
            }
        }
        notifyLlmStart(null);
        conversation().completeBureauThread(hist, built.text, new ChatBackend.OnReply() {
            @Override
            public void onLlmReply(LlmReply reply) {
                callback.onLlmReply(reply);
            }

            @Override
            public void onReply(String text) {
                callback.onReply(text);
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        }, ChatSendOptions.legacy(Channel.BUREAU), channelTraceSource());
    }

    /**
     * Tour d'interview planification Bureau (éphémère, hors historique chat).
     */
    public void completeBureauPlanningTurn(String titleHint,
            List<BureauChatStore.Turn> turns, String userMessage,
            ChatBackend.OnReply callback) {
        if (callback == null) return;
        String req = userMessage == null ? "" : userMessage.trim();
        if (req.isEmpty()) {
            main.post(() -> callback.onError("Message vide."));
            return;
        }
        traceUserIngress(req);
        clearAgenticState();
        String prompt = BureauPlanningBrain.buildInterviewPrompt(titleHint, turns, req);
        Trace.bureauAction("llm_request", "planning_turn", 0);
        notifyLlmStart(null);
        conversation().completeEphemeral(prompt, new ChatBackend.OnReply() {
            @Override
            public void onLlmReply(LlmReply reply) {
                callback.onLlmReply(reply);
            }

            @Override
            public void onReply(String text) {
                callback.onReply(text);
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        }, ChatSendOptions.legacy(Channel.BUREAU), channelTraceSource());
    }

    /**
     * Matérialise un projet JSON depuis le transcript d'interview.
     */
    public void completeBureauPlanningMaterialize(String titleHint,
            List<BureauChatStore.Turn> turns, ChatBackend.OnReply callback) {
        if (callback == null) return;
        traceUserIngress("materialize:" + (titleHint == null ? "" : titleHint));
        clearAgenticState();
        String prompt = BureauPlanningBrain.buildMaterializePrompt(titleHint, turns);
        Trace.bureauAction("llm_request", "planning_materialize", 0);
        notifyLlmStart(null);
        conversation().completeEphemeral(prompt, new ChatBackend.OnReply() {
            @Override
            public void onLlmReply(LlmReply reply) {
                callback.onLlmReply(reply);
            }

            @Override
            public void onReply(String text) {
                callback.onReply(text);
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        }, ChatSendOptions.legacy(Channel.BUREAU), channelTraceSource());
    }

    /**
     * Édition projet structuré — le LLM produit des COMMANDS, pas du Markdown.
     */
    public void completeBureauProjectCommands(BureauProject project, String userRequest,
            ChatBackend.OnReply callback) {
        if (callback == null) return;
        String req = userRequest == null ? "" : userRequest.trim();
        if (req.isEmpty()) {
            main.post(() -> callback.onError("Demande vide."));
            return;
        }
        if (project == null) {
            main.post(() -> callback.onError("Projet introuvable."));
            return;
        }
        traceUserIngress(req);
        clearAgenticState();
        String prompt = BureauPlanningBrain.buildCommandsPrompt(project, req);
        Trace.bureauAction("llm_request", "project_commands", 0);
        notifyLlmStart(null);
        conversation().completeEphemeral(prompt, new ChatBackend.OnReply() {
            @Override
            public void onLlmReply(LlmReply reply) {
                callback.onLlmReply(reply);
            }

            @Override
            public void onReply(String text) {
                callback.onReply(text);
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        }, ChatSendOptions.legacy(Channel.BUREAU), channelTraceSource());
    }

    /**
     * Appel LLM bureau synchrone (canvas {@link com.pegasuscorp.orbe.bureau.BureauBrain}).
     */
    public String completeBureauSync(String prompt) throws Exception {
        traceUserIngress(truncateForTrace(prompt));
        return conversation().completeEphemeralSync(prompt, BUREAU_LLM_TIMEOUT_SEC,
                ChatSendOptions.legacy(Channel.BUREAU), channelTraceSource());
    }

    /**
     * Analyse QA diag — canal TEXT, 800 tokens, hors historique chat.
     */
    public String completeDiagAnalyzeSync(String prompt) throws Exception {
        traceUserIngress(truncateForTrace(prompt));
        return conversation().completeEphemeralSync(prompt, 60,
                ChatSendOptions.legacy(Channel.TEXT).withMaxTokens(800), "diag");
    }

    /**
     * PromptCompiler : questions de précision (apprentissage code) ou Mission pour Orion.
     * @param priorQa précisions déjà fournies (2ᵉ passe), peut être null
     */
    public void rewriteOrionPrompt(String rawUserPrompt, String priorQa,
            ChatBackend.OnReply callback) {
        if (callback == null) return;
        String raw = rawUserPrompt == null ? "" : rawUserPrompt.trim();
        if (raw.isEmpty()) {
            main.post(() -> callback.onError("Écris d'abord ta demande à Orion."));
            return;
        }
        boolean learn = CodeLearnStore.isEnabled(appContext);
        String hint = OrionPromptRewriter.projectHint(appContext);
        String learned = CodeLearnStore.relevantHint(appContext, raw);
        String qa = priorQa == null ? "" : priorQa.trim();
        // 2ᵉ passe avec réponses → forcer Mission
        boolean askPhase = learn && qa.isEmpty();
        FileLocation location = PromptCompiler.findFileLocationForDemand(appContext, raw);
        lastOrionPlanFileLocation = location;
        String meta = OrionPromptRewriter.buildMetaPrompt(
                raw, hint, askPhase, qa, learned, location);
        int snippetTokens = location != null
                ? Math.max(1, location.toPromptBlock().length() / 4) : 0;
        Trace.orionSandwich("plan", snippetTokens, location != null, "READY");
        traceUserIngress(truncateForTrace(raw));
        clearAgenticState();
        notifyLlmStart(null);
        conversation().completeEphemeral(meta, new ChatBackend.OnReply() {
            @Override
            public void onLlmReply(LlmReply reply) {
                String cleaned = OrionPromptRewriter.cleanRewritten(
                        reply != null && reply.content != null ? reply.content : "");
                if (cleaned.isEmpty()) {
                    main.post(() -> callback.onError("Pégase n'a rien renvoyé."));
                    return;
                }
                callback.onLlmReply(LlmReply.text(cleaned));
            }

            @Override
            public void onReply(String text) {
                String cleaned = OrionPromptRewriter.cleanRewritten(text);
                if (cleaned.isEmpty()) {
                    main.post(() -> callback.onError("Pégase n'a rien renvoyé."));
                    return;
                }
                callback.onReply(cleaned);
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        }, ChatSendOptions.legacy(Channel.ORION).withMaxTokens(1100), "orion_rewrite");
    }

    /** Compat : 1ʳᵉ passe sans précisions. */
    public void rewriteOrionPrompt(String rawUserPrompt, ChatBackend.OnReply callback) {
        rewriteOrionPrompt(rawUserPrompt, null, callback);
    }

    /**
     * Emplacement trouvé à la phase plan (rewrite). Peut être null.
     * OrionStreamView le passe à {@code OrionPromptBuilder} sans re-search.
     */
    public FileLocation getLastOrionPlanFileLocation() {
        return lastOrionPlanFileLocation;
    }

    /**
     * QA sémantique Orion — CONFORME / NON_CONFORME (éphémère, hors historique).
     * {@code missionBlock} peut déjà être le prompt de vérification complet (Phase 6).
     */
    public String completeOrionQaSync(String missionBlock, String diffSummary) throws Exception {
        String prompt;
        if (TextUtils.isEmpty(diffSummary) && !TextUtils.isEmpty(missionBlock)
                && missionBlock.contains("=== Diff généré par Orion ===")) {
            prompt = missionBlock;
        } else {
            prompt = OrionQaChecker.buildSemanticPrompt(missionBlock, diffSummary);
        }
        traceUserIngress(truncateForTrace("orion_qa"));
        return conversation().completeEphemeralSync(prompt, 45,
                ChatSendOptions.legacy(Channel.ORION).withMaxTokens(400), "orion_qa");
    }

    /** QA avec tâche enrichie (snippet + risque). */
    public String completeOrionQaSync(ResolvedTask task, String diffSummary) throws Exception {
        boolean full = task == null || task.risk == null
                || task.risk == TaskRisk.HIGH || task.risk == TaskRisk.CRITICAL;
        String prompt = OrionQaChecker.buildVerificationPrompt(task, diffSummary, full);
        traceUserIngress(truncateForTrace("orion_qa"));
        return conversation().completeEphemeralSync(prompt, 45,
                ChatSendOptions.legacy(Channel.ORION).withMaxTokens(
                        full ? 400 : 250), "orion_qa");
    }

    /** Découpage mission LARGE — JSON chunks (éphémère, hors historique). */
    public String completeOrionChunkSync(String decompositionPrompt) throws Exception {
        traceUserIngress(truncateForTrace("orion_chunk"));
        return conversation().completeEphemeralSync(decompositionPrompt, 60,
                ChatSendOptions.legacy(Channel.ORION).withMaxTokens(800), "orion_chunk");
    }

    /** Plan mission MASSIVE — JSON étapes (éphémère, hors historique). */
    public String completeOrionPlanSync(String planPrompt) throws Exception {
        traceUserIngress(truncateForTrace("orion_plan"));
        return conversation().completeEphemeralSync(planPrompt, 60,
                ChatSendOptions.legacy(Channel.ORION).withMaxTokens(1000), "orion_plan");
    }

    /** Planification cachée copilote — éphémère, hors historique (P3 v3). */
    public String completeCopilotReflectionSync(String reflectionPrompt) throws Exception {
        return conversation().completeEphemeralSync(reflectionPrompt, 30,
                ChatSendOptions.legacy(Channel.TEXT).withMaxTokens(350), "copilot_reflection");
    }

    /** Juge mémoire Mem0-style (ADD/UPDATE/DELETE/NOOP) — éphémère, hors historique. */
    public String completeMemoryUpdateSync(String updatePrompt) throws Exception {
        return conversation().completeEphemeralSync(updatePrompt, 30,
                ChatSendOptions.legacy(Channel.TEXT).withMaxTokens(220), "memory_update");
    }

    public Channel getChannel() {
        return effectiveChannel();
    }

    private void deliverBureauMarkdown(BureauMarkdownBrain.Callback callback, String document,
            String userRequest, boolean questionMode, int contextChunks,
            String raw, boolean fallback) {
        String text = raw == null ? "" : raw;
        boolean tableMode = !questionMode && BureauMarkdownBrain.wantsMarkdownTable(userRequest);
        boolean mermaidMode = !questionMode && BureauMarkdownBrain.wantsMermaid(userRequest);
        if (tableMode && !BureauMarkdownBrain.hasMarkdownTableSeparator(text)) {
            // Tableau mal formé (pas de |---|) → insérer la ligne de séparation
            text = BureauMarkdownBrain.ensureMarkdownTableSeparators(text);
            android.util.Log.d("BUREAU", "table_separator_fixed="
                    + BureauMarkdownBrain.hasMarkdownTableSeparator(text));
        }
        if (mermaidMode) {
            text = BureauMarkdownBrain.ensureMermaidFence(text);
            android.util.Log.d("BUREAU", "mermaid_fence="
                    + BureauMarkdownBrain.hasMermaidFence(text));
        }
        if (!fallback && !questionMode && ToolDispatcher.isToolCall(text)) {
            resolveBureauToolCall(callback, document, userRequest, false, contextChunks, text);
            return;
        }
        postBureauMarkdownResult(callback, document, userRequest, questionMode,
                contextChunks, text, fallback);
    }

    /**
     * Si le LLM a émis un JSON d'outil (ex. calculator), l'exécute et remplace
     * le JSON par le résultat avant écriture dans le .md.
     */
    private void resolveBureauToolCall(BureauMarkdownBrain.Callback callback, String document,
            String userRequest, boolean questionMode, int contextChunks, String raw) {
        final String toolId = ToolDispatcher.guessToolId(raw);
        notifyToolStart(null, toolId != null ? toolId : "outil");
        toolDispatcher.dispatch(appContext, raw, new ToolCallback() {
            @Override
            public void onSuccess(ToolResult result) {
                notifyToolEnd(null, toolId != null ? toolId : "outil", true);
                postBureauMarkdownResult(callback, document, userRequest, questionMode,
                        contextChunks,
                        BureauMarkdownBrain.materializeToolResult(raw, result), false);
            }

            @Override
            public void onSuccessAndExit(ToolResult result) {
                onSuccess(result);
            }

            @Override
            public void onConfirmNeeded(String question, Runnable onConfirm, Runnable onCancel) {
                // Bureau : pas de confirmation interactive — on annule le JSON brut
                if (onCancel != null) onCancel.run();
                notifyToolEnd(null, toolId != null ? toolId : "outil", false);
                postBureauMarkdownResult(callback, document, userRequest, questionMode,
                        contextChunks,
                        BureauMarkdownBrain.materializeToolError(raw,
                                "Confirmation requise — outil non exécuté."),
                        false);
            }

            @Override
            public void onError(String error) {
                notifyToolEnd(null, toolId != null ? toolId : "outil", false);
                postBureauMarkdownResult(callback, document, userRequest, questionMode,
                        contextChunks,
                        BureauMarkdownBrain.materializeToolError(raw, error), false);
            }
        });
    }

    private void postBureauMarkdownResult(BureauMarkdownBrain.Callback callback, String document,
            String userRequest, boolean questionMode, int contextChunks,
            String raw, boolean fallback) {
        main.post(() -> {
            BureauMarkdownParser.Parsed parsed = BureauMarkdownParser.parse(raw, document);
            if (questionMode) {
                parsed = BureauMarkdownBrain.finalizeQuestionReply(document, userRequest, parsed);
            }
            boolean halluc = questionMode
                    && BureauMarkdownBrain.isPotentialHallucination(
                            parsed.markdown != null ? parsed.markdown : raw, contextChunks);
            Trace.bureauEditResult(fallback, parsed.replaceAll, parsed.markdown.length(),
                    parsed.speak, halluc);
            callback.onResult(new BureauMarkdownBrain.Result(parsed, raw));
        });
    }

    private void deliverBureauMarkdownFallback(BureauMarkdownBrain.Callback callback,
            String document, String userRequest, int contextChunks, String error) {
        main.post(() -> {
            android.util.Log.w("PegaseSession", "Bureau LLM fallback: " + error);
            BureauMarkdownParser.Parsed fallback =
                    BureauMarkdownBrain.localFallback(userRequest);
            boolean questionMode = BureauMarkdownBrain.isQuestion(userRequest);
            if (questionMode) {
                fallback = BureauMarkdownBrain.finalizeQuestionReply(
                        document, userRequest, fallback);
            }
            boolean halluc = questionMode
                    && BureauMarkdownBrain.isPotentialHallucination(
                            fallback.markdown, contextChunks);
            Trace.bureauEditResult(true, fallback.replaceAll, fallback.markdown.length(),
                    fallback.speak, halluc);
            callback.onResult(new BureauMarkdownBrain.Result(fallback, ""));
        });
    }

    private static String truncateForTrace(String prompt) {
        if (prompt == null) return "";
        int idx = prompt.indexOf("=== DEMANDE ===");
        if (idx >= 0) {
            String tail = prompt.substring(idx);
            return tail.length() > 120 ? tail.substring(0, 120) + "…" : tail;
        }
        return prompt.length() > 80 ? prompt.substring(0, 80) + "…" : prompt;
    }

    /**
     * Après un brief récent, « plus de détail » sert le cache — sans LLM ni brief().
     */
    private boolean tryBriefDetailShortCircuit(ConversationManager conv, String userText,
            SessionObserver obs) {
        if (userText == null || !BriefTool.hasRecentBrief(appContext)) return false;
        String fold = SpeechInputNormalizer.fold(userText).replace('\'', ' ');
        if (!BriefTool.looksLikeBriefDetailFollowUp(fold)) return false;
        String detail = BriefTool.composeBriefDetail(appContext);
        if (detail == null || detail.trim().isEmpty()) return false;
        conv.addUserMessage(userText.trim());
        if (turnReasoning != null) {
            turnReasoning.noteToolStart("brief", new JSONObject());
            turnReasoning.noteToolEnd("brief", true, 0, "cache local — plus de détail");
        }
        conv.recordToolReply(detail.trim());
        publishReasoningForReply(detail.trim());
        notifyReply(obs, detail.trim(), false);
        return true;
    }

    /**
     * Court-circuit diag local : réponse honnête depuis la trace, ou lancement de l'outil.
     * Évite que le LLM invente « j'ai essayé mais quota dépassé ».
     */
    private final java.util.concurrent.ExecutorService localLlmExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Démarre le modèle local et recharge ses caches en arrière-plan (ouverture de la discussion). */
    public void prewarmLocalLlm() {
        if (appContext == null) return;
        final com.pegasuscorp.orbe.llm.LocalLlmServer server =
                com.pegasuscorp.orbe.llm.LocalLlmServer.get(appContext);
        if (!server.isAvailable()) return;
        localLlmExecutor.execute(() -> {
            com.pegasuscorp.orbe.llm.LocalCommandRouter.prewarm(server, toolRegistry);
            // Mode « Toujours local » : consigne de discussion déjà lue quand le 1er message arrive
            if (com.pegasuscorp.orbe.llm.LocalLlmServer.isLocalOnly(appContext)) {
                com.pegasuscorp.orbe.chat.LocalServerChatBackend.prewarm(appContext);
            }
        });
    }

    /**
     * Commande simple → Qwen3.5-2B local ({@link com.pegasuscorp.orbe.llm.LocalCommandRouter}).
     * @return true si le tour est pris en charge (le repli cloud éventuel est fait ici).
     */
    /** Question posée par le chemin local, en attente de la réponse de l'utilisateur. */
    private String localPendingText;
    private long localPendingAt;
    private static final long FOLLOW_UP_WINDOW_MS = 3L * 60 * 1000;
    private static final java.util.regex.Pattern CANCEL_FOLLOW_UP = java.util.regex.Pattern.compile(
            "^(non|laisse tomber|annule|oublie|rien|stop|c'est bon|non merci)\\b.*",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private boolean tryLocalLlmShortCircuit(ConversationManager conv, String userText,
            String payload, String displayText, SessionObserver obs) {
        if (appContext == null || userText == null || userText.trim().isEmpty()) return false;
        if (!com.pegasuscorp.orbe.llm.LocalLlmServer.isEnabled(appContext)) return false;
        final String typed = userText.trim();
        long now = System.currentTimeMillis();

        // 0) Suivi de conversation
        String text = typed;
        if (localPendingText != null && now - localPendingAt < FOLLOW_UP_WINDOW_MS) {
            String pending = localPendingText;
            localPendingText = null;
            java.util.List<String> own = com.pegasuscorp.orbe.llm.LocalCommandRouter.route(typed);
            java.util.List<String> before = com.pegasuscorp.orbe.llm.LocalCommandRouter.route(pending);
            if (CANCEL_FOLLOW_UP.matcher(typed).matches()) {
                localReply(conv, typed, "D'accord, j'annule.", obs);
                return true;
            }
            if (own.isEmpty() || before.containsAll(own)) {
                // Réponse à la question locale : « mets un réveil » + « 7h30 »
                text = pending + " " + typed;
                Trace.error("local_llm", "suivi : " + text);
            }   // sinon : nouvelle demande, la question est abandonnée
        } else if (now - prevReplyAt < FOLLOW_UP_WINDOW_MS && !prevWasLocal
                && prevReply != null && prevReply.trim().endsWith("?")
                && (com.pegasuscorp.orbe.llm.LocalCommandRouter.route(typed).isEmpty()
                    || typed.toLowerCase(java.util.Locale.FRENCH).matches("^(oui|non|ok|d'accord|vas-y|si)\\b.*"))) {
            // Le cloud a posé une question : sa réponse lui revient (ne pas couper sa conversation)
            return false;
        }

        // 1) Formulation évidente → outil direct, sans modèle (< 0,1 s)
        com.pegasuscorp.orbe.llm.LocalCommandRouter.Decision quick =
                com.pegasuscorp.orbe.llm.LocalCommandRouter.quickParse(text);
        if (quick != null && allowToolExecution(obs)) {
            currentTurnLocal = true;
            currentTurnChooser = "Local/analyseur";
            com.pegasuscorp.orbe.diag.TrainingJournal.noteChooser("Local/analyseur");
            Trace.error("local_llm", "analyseur : " + quick.toolIds + " " + quick.params);
            executeToolInternal(quick.toolIds.get(0), quick.params.get(0), typed, obs, true);
            return true;
        }

        // 2) Sinon modèle local (Qwen) si disponible
        final com.pegasuscorp.orbe.llm.LocalLlmServer server =
                com.pegasuscorp.orbe.llm.LocalLlmServer.get(appContext);
        if (!server.isAvailable()) return false;
        if (com.pegasuscorp.orbe.llm.LocalCommandRouter.route(text).isEmpty()) return false;
        if (!allowToolExecution(obs)) return false;   // verrouillé : chemin habituel
        final long requestId = activeRequestId;
        final String modelText = text;
        currentTurnLocal = true;
        notifyLlmStart(obs);
        localLlmExecutor.execute(() -> {
            com.pegasuscorp.orbe.llm.LocalCommandRouter.Decision d =
                    com.pegasuscorp.orbe.llm.LocalCommandRouter.decide(server, toolRegistry, modelText);
            main.post(() -> {
                if (requestId != activeRequestId) return;   // nouvelle demande entre-temps
                if (d == null) {
                    Trace.error("local_llm", (com.pegasuscorp.orbe.llm.LocalLlmServer.isLocalOnly(appContext)
                            ? "repli discussion locale : " : "repli cloud : ") + modelText);
                    currentTurnLocal = false;
                    sendToCloud(conv, payload, displayText, userText, obs);
                    return;
                }
                String label = "Local/" + com.pegasuscorp.orbe.llm.LocalLlmServer.get(appContext).engineLabel();
                currentTurnChooser = label;
                com.pegasuscorp.orbe.diag.TrainingJournal.noteChooser(label);
                Trace.error("local_llm", "ok " + d.latencyMs + " ms : "
                        + (d.clarification != null ? "question" : d.toolIds));
                if (d.clarification != null) {
                    // La réponse de l'utilisateur complétera cette demande (suivi local)
                    localPendingText = modelText;
                    localPendingAt = System.currentTimeMillis();
                    localReply(conv, typed, d.clarification, obs);
                    return;
                }
                // Un appel par tour (les petits modèles enchaînent mal) ; la confirmation
                // affichée est le texte renvoyé par l'outil.
                executeToolInternal(d.toolIds.get(0), d.params.get(0), typed, obs, true);
            });
        });
        return true;
    }

    /** Réponse texte du chemin local (question, annulation) dans l'historique et l'UI. */
    private void localReply(ConversationManager conv, String userText, String reply,
            SessionObserver obs) {
        currentTurnLocal = true;
        conv.addUserMessage(userText);
        conv.recordToolReply(reply);
        publishReasoningForReply(reply);
        notifyReply(obs, reply, false);
    }

    private boolean tryOpenAppLocalShortCircuit(ConversationManager conv, String userText,
            SessionObserver obs) {
        if (userText == null || userText.trim().isEmpty()) return false;
        // « ouvre l'icône / le bouton » → ui_action (copilote), pas open_app.
        String foldUi = SpeechInputNormalizer.fold(userText).replace('\'', ' ')
                .replace('’', ' ');
        if (IntentDetector.looksLikeUi(foldUi)) {
            return false;
        }
        com.pegasuscorp.orbe.voice.IntentParser.Command cmd =
                new com.pegasuscorp.orbe.voice.LocalKeywordParser(appContext).parse(userText);
        if (cmd == null
                || cmd.action != com.pegasuscorp.orbe.voice.IntentParser.Action.OPEN_APP) {
            return false;
        }
        String name = cmd.argument != null ? cmd.argument.trim() : "";
        if (name.isEmpty()) return false;
        if (!allowToolExecution(obs)) {
            conv.addUserMessage(userText.trim());
            conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
            notifyToolBlocked(obs);
            return true;
        }
        try {
            JSONObject params = new JSONObject().put("name", name);
            executeToolInternal("open_app", params, userText.trim(), obs, true);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean tryDeviceLocalShortCircuit(ConversationManager conv, String userText,
            SessionObserver obs) {
        if (userText == null || userText.trim().isEmpty()) return false;
        String fold = SpeechInputNormalizer.fold(userText).replace('\'', ' ')
                .replace('’', ' ').replaceAll("\\s+", " ").trim();
        if (!SystemIntentHandler.looksLikeDevice(fold)) return false;
        if (SystemIntentHandler.asksBatteryConsumption(fold)) return false;
        if (!allowToolExecution(obs)) {
            conv.addUserMessage(userText.trim());
            conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
            notifyToolBlocked(obs);
            return true;
        }
        try {
            JSONObject params = new JSONObject()
                    .put("action", SystemIntentHandler.deviceActionFromFold(fold));
            executeToolInternal("device", params, userText.trim(), obs, true);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean tryDiagLocalShortCircuit(ConversationManager conv, String userText,
            SessionObserver obs) {
        if (userText == null || userText.trim().isEmpty()) return false;
        String fold = SpeechInputNormalizer.fold(userText).replace('\'', ' ')
                .replace('’', ' ').replaceAll("\\s+", " ").trim();
        // « agenda cette semaine » ne doit jamais court-circuiter vers diag weekly
        if (IntentDetector.looksLikeAgenda(fold) || IntentDetector.looksLikeAgendaQuery(fold)) {
            return false;
        }
        if (IntentDetector.looksLikeDiagToolUsageQuestion(fold)) {
            String answer = answerDiagToolUsageFromTrace();
            conv.addUserMessage(userText.trim());
            if (turnReasoning != null) {
                turnReasoning.noteToolStart("diag", new JSONObject());
                turnReasoning.noteToolEnd("diag", true, 0, "lecture trace locale");
            }
            conv.recordToolReply(answer);
            publishReasoningForReply(answer);
            notifyReply(obs, answer, false);
            return true;
        }
        // Relance après un bilan summary → detail (même sans looksLikeDiag)
        boolean deepenAfterSummary = IntentDetector.looksLikeDiagDetailFollowUp(fold)
                && DiagTool.hasRecentSummary(appContext);
        if (!deepenAfterSummary
                && !IntentDetector.looksLikeDiag(fold)
                && !IntentDetector.looksLikeDiagAnalyze(fold)) {
            return false;
        }
        // Bilan / analyse / weekly / relance → outil diag sans passer par le LLM d'abord
        if (!allowToolExecution(obs)) {
            conv.addUserMessage(userText.trim());
            conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
            notifyToolBlocked(obs);
            return true;
        }
        try {
            JSONObject params = new JSONObject();
            if (IntentDetector.looksLikeDiagAnalyze(fold) && !deepenAfterSummary) {
                params.put("action", "analyze");
            } else if (IntentDetector.looksLikeWeeklyDiag(fold) && !deepenAfterSummary) {
                params.put("action", "weekly");
            } else if (IntentDetector.looksLikeDiagSearch(fold) && !deepenAfterSummary) {
                params.put("action", "search");
                params.put("query", userText.trim());
            } else if (deepenAfterSummary
                    || IntentDetector.looksLikeDiagDetail(fold)) {
                params.put("action", "detail");
                params.put("utterance", userText.trim());
                if (deepenAfterSummary) {
                    String day = DiagTool.recentSummaryDayIso(appContext);
                    if (day != null && !day.isEmpty()) params.put("date", day);
                }
            } else {
                params.put("action", "summary");
            }
            executeToolInternal("diag", params, userText.trim(), obs, true);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Lit la trace : y a-t-il eu un tool_start diag récemment ? */
    private String answerDiagToolUsageFromTrace() {
        return DiagTraceAnswers.toolUsage(appContext);
    }

    /**
     * Chiffres + signes maths → calculator déterministe, réponse locale sans LLM.
     */
    private void dispatchDeterministicCalc(ConversationManager conv, String userText,
            SessionObserver obs) {
        if (!allowToolExecution(obs)) {
            conv.addUserMessage(userText);
            conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
            notifyToolBlocked(obs);
            return;
        }
        try {
            JSONObject params = new JSONObject()
                    .put("expression", userText);
            conv.addUserMessage(userText.trim());
            beginTurnReasoning(userText.trim());
            Trace.toolStart("calculator", params, true);
            notifyToolStart(obs, "calculator");
            if (turnReasoning != null) {
                turnReasoning.noteToolStart("calculator", params);
            }
            final long startedAt = System.currentTimeMillis();
            notifyReply(obs, "", true);
            Tool calculator = toolRegistry.findById("calculator");
            if (calculator == null) {
                notifyError(obs, "Calcul impossible : outil calculator introuvable.");
                return;
            }
            calculator.execute(appContext, params, new ToolCallback() {
                @Override
                public void onSuccess(ToolResult result) {
                    main.post(() -> finishDeterministicCalc(conv, startedAt, result, null, obs));
                }

                @Override
                public void onSuccessAndExit(ToolResult result) {
                    main.post(() -> finishDeterministicCalc(conv, startedAt, result, null, obs));
                }

                @Override
                public void onConfirmNeeded(String question, Runnable onConfirm, Runnable onCancel) {
                    main.post(() -> handleToolConfirm(obs, question, onConfirm, onCancel));
                }

                @Override
                public void onChoiceNeeded(String title, String[] labels,
                        java.util.function.IntConsumer onChosen, Runnable onCancel) {
                    main.post(() -> handleToolChoice(obs, title, labels, onChosen, onCancel));
                }

                @Override
                public void onProgress(String message) {
                    if (message != null && !message.isEmpty()) {
                        notifyPartial(obs, message);
                    }
                }

                @Override
                public void onError(String error) {
                    main.post(() -> finishDeterministicCalc(conv, startedAt, null, error, obs));
                }
            });
        } catch (Exception e) {
            notifyError(obs, "Calcul impossible : " + e.getMessage());
        }
    }

    private void finishDeterministicCalc(ConversationManager conv, long startedAt,
            ToolResult result, String error, SessionObserver obs) {
        long duration = System.currentTimeMillis() - startedAt;
        if (error != null) {
            if (turnReasoning != null) {
                turnReasoning.noteToolEnd("calculator", false, duration, error);
            }
            Trace.toolEnd("calculator", false, duration, null, error);
            Trace.toolFailureContext("calculator", "tool_execute_error", error,
                    conv != null ? conv.getLastUserText() : null);
            notifyToolEnd(obs, "calculator", false);
            notifyError(obs, error);
            return;
        }
        if (turnReasoning != null) {
            String preview = result != null ? result.wireText() : "";
            if (preview == null || preview.isEmpty()) {
                preview = result != null ? result.text : "";
            }
            turnReasoning.noteToolEnd("calculator", true, duration, preview);
        }
        String text = result != null ? result.text : "";
        Trace.toolEnd("calculator", true, duration, result != null ? result.wireText() : "", null);
        notifyToolEnd(obs, "calculator", true);
        conv.recordToolReply(text);
        publishReasoningForReply(text);
        notifyReply(obs, text, false);
    }

    private ChatSendOptions buildSendOptions(String userMessage) {
        Channel channel = effectiveChannel();
        ContextIntent intent = currentTurnIntent;
        if (intent == null) {
            intent = ContextAnalyzer.analyze(appContext, userMessage);
        }
        EnumSet<ToolTag> tools = EnumSet.copyOf(intent.allowedTools);
        // Copilote a11y : toujours exposer ui_* / copilot_action / capture.
        if (channel == Channel.COPILOT) {
            tools.add(ToolTag.UI);
        }
        if (!useNativeFunctionCalling()) {
            return ChatSendOptions.legacy(channel)
                    .withAllowedTools(tools)
                    .withIntent(intent);
        }
        if (channel == Channel.VOICE) {
            return ChatSendOptions.forVoice(tools)
                    .withIntent(intent)
                    .withVoiceTokenBudget(appContext);
        }
        return ChatSendOptions.forText(tools).withIntent(intent);
    }

    private boolean useNativeFunctionCalling() {
        Channel channel = effectiveChannel();
        if (channel != Channel.TEXT && channel != Channel.VOICE) {
            return false;
        }
        return CloudModelStore.supportsNativeFunctionCalling(appContext);
    }

    /**
     * Exécution directe sans LLM — trace + historique.
     * @return false si le JSON n'est pas un appel d'outil (fallback chat).
     */
    public boolean executeToolFromJson(String toolJson, String userLine, SessionObserver obs) {
        if (!ToolDispatcher.isToolCall(toolJson)) {
            if (ToolDispatcher.looksLikeToolAttempt(toolJson)) {
                String toolHint = ToolDispatcher.guessToolId(toolJson);
                Trace.toolHesitation(toolHint, "malformed_tool",
                        "JSON d'outil invalide (executeToolFromJson)",
                        userLine);
                notifyError(obs, "Je n'ai pas pu exécuter l'outil — le format était incorrect.");
                return true;
            }
            return false;
        }

        String cleaned = ToolDispatcher.extractJson(toolJson);
        JSONObject json;
        try {
            json = new JSONObject(cleaned);
        } catch (Exception e) {
            notifyError(obs, "Format d'outil invalide — JSON illisible.");
            return true;
        }

        String toolId = json.optString("tool", "").trim();
        if (toolId.isEmpty()) {
            notifyError(obs, "Format d'outil invalide — identifiant manquant.");
            return true;
        }

        JSONObject params = json.optJSONObject("params");
        if (params == null) params = new JSONObject();
        executeToolInternal(toolId, params, userLine, obs, true);
        return true;
    }

    public void executeTool(String toolId, JSONObject params, SessionObserver obs) {
        executeTool(toolId, params, null, obs);
    }

    /** Exécution directe sans LLM — trace + historique. */
    public void executeTool(String toolId, JSONObject params, String userLine, SessionObserver obs) {
        executeToolInternal(toolId, params, userLine, obs, true);
    }

    private void executeToolInternal(String toolId, JSONObject params, String userLine,
            SessionObserver obs, boolean localRouter) {
        if (toolId == null || toolId.trim().isEmpty()) {
            notifyError(obs, "Outil manquant.");
            return;
        }
        ConversationManager conv = conversation();
        ensureEntered(conv);
        if (userLine != null && !userLine.trim().isEmpty()) {
            conv.addUserMessage(userLine.trim());
        }
        JSONObject safeParams = params != null ? params : new JSONObject();

        Tool tool = toolRegistry.findById(toolId.trim());
        if (tool == null) {
            notifyError(obs, ToolRegistry.unknownToolMessage(toolId,
                    toolRegistry.suggestSimilarIds(toolId)));
            return;
        }

        // Outil désactivé par l'utilisateur : refus net, quelle que soit l'origine de l'appel
        if (com.pegasuscorp.orbe.tools.ToolToggles.isDisabled(toolId)) {
            finishTool(conv, toolId.trim(), System.currentTimeMillis(), null,
                    "L'outil « " + toolId.trim() + " » est désactivé dans l'onglet Outils.",
                    false, obs);
            return;
        }

        // Prérequis manquant (permission, accès spécial) : erreur claire, sans lancer l'outil ;
        // en boucle agentique elle revient au modèle, qui l'explique à l'utilisateur.
        com.pegasuscorp.orbe.tools.ToolRequirement missing = tool.requirement(appContext);
        if (missing != null) {
            finishTool(conv, toolId.trim(), System.currentTimeMillis(), null, missing.message,
                    false, obs);
            return;
        }

        // LLM rappelle brief après « plus de détail » → cache, pas de 2e agrégat
        // (avant seed utterance : {} doit rester « vide » pour ce filet)
        if ("brief".equalsIgnoreCase(toolId.trim())
                && BriefTool.hasRecentBrief(appContext)) {
            String last = conv.getLastUserText();
            if (userLine != null && !userLine.trim().isEmpty()) {
                last = userLine.trim();
            }
            String fold = SpeechInputNormalizer.fold(last != null ? last : "")
                    .replace('\'', ' ');
            if (BriefTool.looksLikeBriefDetailFollowUp(fold)
                    || BriefTool.isEmptyBriefParams(safeParams)) {
                String detail = BriefTool.composeBriefDetail(appContext);
                if (detail != null && !detail.trim().isEmpty()) {
                    finishTool(conv, toolId, System.currentTimeMillis(),
                            ToolResult.text(detail.trim()), null, false, obs);
                    return;
                }
            }
        }

        String seedText = userLine != null && !userLine.trim().isEmpty()
                ? userLine.trim()
                : (conv != null ? conv.getLastUserText() : null);
        safeParams = EmptyToolParams.seedUtteranceIfEmpty(toolId.trim(), safeParams, seedText);

        // Consigne négative (« ne crée rien pour le moment ») : elle bloque toute écriture,
        // même si le routeur a reconnu une intention d'agir (journal 2026-11-26).
        if (com.pegasuscorp.orbe.tools.NegativeInstruction.forbidsAction(seedText)
                && com.pegasuscorp.orbe.tools.NegativeInstruction.isWriteCall(toolId, safeParams)) {
            finishTool(conv, toolId, System.currentTimeMillis(),
                    ToolResult.text(com.pegasuscorp.orbe.tools.NegativeInstruction
                            .dryRunReply(toolId.trim(), safeParams)),
                    null, false, obs);
            return;
        }
        // Agenda sans date ni heure : l'outil relit la phrase de Yannick (« demain à 10 h »
        // perdu par le routeur → rangé à aujourd'hui sans heure).
        if ("agenda".equalsIgnoreCase(toolId.trim()) && seedText != null
                && safeParams.optString("start", "").trim().isEmpty()
                && safeParams.optString("date", "").trim().isEmpty()
                && safeParams.optString("time", "").trim().isEmpty()) {
            try {
                safeParams = new JSONObject(safeParams.toString()).put("utterance", seedText);
            } catch (Exception ignored) { }
        }

        // Fallback 120b/Qwen : notepad(add) avec vocabulaire diag = invention probable
        if (shouldBlockNotepadDiagFallback(appContext, toolId, safeParams)) {
            String text = safeParams.optString("text", "").trim();
            String req = (userLine != null && !userLine.trim().isEmpty())
                    ? userLine.trim()
                    : (conv != null ? conv.getLastUserText() : "");
            Trace.phantomBlocked(req, "notepad(add): " + text, "diag_fallback_blocked");
            finishTool(conv, toolId, System.currentTimeMillis(),
                    ToolResult.text("Je ne note pas ça — contenu trop proche d'un diagnostic "
                            + "inventé sur ce modèle."),
                    null, false, obs);
            return;
        }

        Trace.toolStart(toolId, safeParams, localRouter);
        notifyToolStart(obs, toolId);
        if (turnReasoning == null) {
            String seed = userLine != null && !userLine.trim().isEmpty()
                    ? userLine.trim()
                    : (conv != null ? conv.getLastUserText() : "");
            beginTurnReasoning(seed != null ? seed : "");
        }
        if (turnReasoning != null) {
            com.pegasuscorp.orbe.diag.TrainingJournal.noteRouting(localRouter);
            turnReasoning.noteToolStart(toolId, safeParams);
        }
        final long startedAt = System.currentTimeMillis();
        try {
            executeToolGuarded(tool, safeParams, conv, toolId, startedAt, obs);
        } catch (Exception e) {
            android.util.Log.e("PegaseSession", "tool.execute crash: " + toolId, e);
            main.post(() -> finishTool(conv, toolId, startedAt, null,
                    "L'outil " + toolId + " a planté — réessaie.", false, obs));
        }
    }

    private void executeToolGuarded(Tool tool, JSONObject safeParams,
            ConversationManager conv, String toolId, long startedAt, SessionObserver obs) {
        tool.execute(appContext, safeParams, new ToolCallback() {
            @Override
            public void onSuccess(ToolResult result) {
                main.post(() -> finishTool(conv, toolId, startedAt, result, null, false, obs));
            }

            @Override
            public void onSuccessAndExit(ToolResult result) {
                main.post(() -> finishTool(conv, toolId, startedAt, result, null, true, obs));
            }

            @Override
            public void onConfirmNeeded(String question, Runnable onConfirm, Runnable onCancel) {
                main.post(() -> handleToolConfirm(obs, question, onConfirm, onCancel));
            }

            @Override
            public void onChoiceNeeded(String title, String[] labels,
                    java.util.function.IntConsumer onChosen, Runnable onCancel) {
                main.post(() -> handleToolChoice(obs, title, labels, onChosen, onCancel));
            }

            @Override
            public void onProgress(String message) {
                if (message != null && !message.isEmpty()) {
                    notifyToolProgress(obs, message);
                }
            }

            @Override
            public void onError(String error) {
                main.post(() -> finishTool(conv, toolId, startedAt, null, error, false, obs));
            }
        });
    }

    private void handleToolConfirm(SessionObserver obs, String question,
            Runnable onConfirm, Runnable onCancel) {
        boolean handled = false;
        if (obs != null && obs.onConfirmNeeded(question, onConfirm, onCancel)) {
            handled = true;
        }
        if (!handled) {
            for (SessionObserver o : observers) {
                if (o.onConfirmNeeded(question, onConfirm, onCancel)) {
                    handled = true;
                    break;
                }
            }
        }
        if (!handled) {
            // Discussion / voix : question en bulles, pas de popup
            PendingToolConfirm.set(question, onConfirm, onCancel);
            ConversationManager conv = conversation();
            ensureEntered(conv);
            conv.recordToolReply(question);
            notifyReply(obs, question, false);
        }
    }

    private void handleToolChoice(SessionObserver obs, String title, String[] labels,
            java.util.function.IntConsumer onChosen, Runnable onCancel) {
        boolean handled = false;
        if (obs != null && obs.onChoiceNeeded(title, labels, onChosen, onCancel)) {
            handled = true;
        }
        if (!handled) {
            for (SessionObserver o : observers) {
                if (o.onChoiceNeeded(title, labels, onChosen, onCancel)) {
                    handled = true;
                    break;
                }
            }
        }
        if (!handled) {
            String prompt = PendingToolConfirm.formatChoicePrompt(title, labels);
            PendingToolConfirm.setChoice(prompt, labels, onChosen, onCancel);
            ConversationManager conv = conversation();
            ensureEntered(conv);
            conv.recordToolReply(prompt);
            notifyReply(obs, prompt, false);
        }
    }

    private void handleLlmReply(ConversationManager conv, LlmReply reply, SessionObserver obs) {
        if (reply.hasNativeToolCalls()) {
            String preview = reply.content != null ? reply.content : "";
            notifyReply(obs, preview, true);
            if (!allowToolExecution(obs)) {
                conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
                notifyToolBlocked(obs);
                return;
            }
            NativeToolCall call = reply.toolCalls.get(0);
            if (rejectInvalidNativeCall(conv, reply, call, obs)) return;
            pendingAssistantToolReply = reply;
            pendingNativeToolCall = call;
            queues.touch();
            stageBatchRemainder(reply);
            executeToolInternal(call.name, call.arguments, null, obs, false);
            return;
        }

        String text = reply.content != null ? reply.content : "";
        if (ToolDispatcher.isToolCall(text)) {
            notifyReply(obs, text, true);
            if (!allowToolExecution(obs)) {
                conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
                notifyToolBlocked(obs);
                return;
            }
            dispatchToolFromLlm(conv, text, obs);
            return;
        }
        if (ToolDispatcher.looksLikeToolAttempt(text)) {
            String toolHint = ToolDispatcher.guessToolId(text);
            Trace.toolHesitation(toolHint, "malformed_tool",
                    "JSON d'outil invalide dans la réponse LLM",
                    conv.getLastUserText());
            notifyError(obs, "Je n'ai pas pu exécuter l'outil — le format était incorrect.");
            return;
        }
        String lastUser = conv != null ? conv.getLastUserText() : "";
        if (com.pegasuscorp.orbe.copilot.OpenClaimGuard.claimsAlreadyOpen(text)
                && com.pegasuscorp.orbe.copilot.OpenClaimGuard.looksLikeOpenRequest(lastUser)
                && allowToolExecution(obs)) {
            com.pegasuscorp.orbe.voice.IntentParser.Command reopen =
                    new com.pegasuscorp.orbe.voice.LocalKeywordParser(appContext).parse(lastUser);
            if (reopen != null
                    && reopen.action == com.pegasuscorp.orbe.voice.IntentParser.Action.OPEN_APP
                    && reopen.argument != null && !reopen.argument.trim().isEmpty()) {
                try {
                    Trace.error("agentic", "re-open after already-open claim (non-agentic)");
                    executeToolInternal("open_app",
                            new JSONObject().put("name", reopen.argument.trim()),
                            null, obs, true);
                    return;
                } catch (Exception ignored) {
                }
            }
            text = com.pegasuscorp.orbe.copilot.OpenClaimGuard
                    .replaceAlreadyOpenClaim(text, "");
        }
        // Carte avant notify : l'UI refresh Discussion dans onReply et doit déjà trouver la carte.
        markTurnLlmSynthesis(conv);
        publishReasoningForReply(text);
        notifyReply(obs, text, false);
    }

    /**
     * Erreurs transport LLM — trace enrichie sur HTTP 400 validation d'outils.
     */
    private void handleLlmTransportError(ConversationManager conv, String error,
            SessionObserver obs) {
        // 400 tool_choice none : récupérer le dernier résultat d'outil au lieu de « Désolé »
        if (isToolChoiceConflict(error) && activeAgenticChain != null) {
            String fallback = activeAgenticChain.lastToolDisplayText();
            if (fallback != null && !fallback.trim().isEmpty()) {
                Trace.error("agentic", "tool_choice_conflict: " + error);
                finalizeAgentic(conv, obs, fallback);
                return;
            }
        }
        if (isHttp400ToolValidation(error)) {
            String tool = ToolDispatcher.guessToolId(error);
            if (tool == null || tool.isEmpty() || "unknown".equals(tool)) {
                tool = "llm";
            }
            Trace.toolFailureContext(tool, "http_400_tool_validation",
                    summarizeToolValidationError(error),
                    conv != null ? conv.getLastUserText() : null);
        }
        String spoken = ChatSpokenErrors.toUserMessage(error);
        if (turnReasoning == null) {
            beginTurnReasoning(conv != null ? conv.getLastUserText() : "");
        }
        publishReasoningForReply(spoken);
        notifyError(obs, spoken);
    }

    /** Visible tests + logs HTTP 400 validation d'outils Groq/OpenAI. */
    public static boolean isHttp400ToolValidation(String error) {
        return LlmErrorAnalysis.isHttp400ToolValidation(error);
    }

    /** Extrait un aperçu utile du body 400 (failed_generation / message). Visible tests. */
    public static String summarizeToolValidationError(String error) {
        return LlmErrorAnalysis.summarizeToolValidationError(error);
    }

    private void dispatchToolFromLlm(ConversationManager conv, String llmText, SessionObserver obs) {
        String toolHint = ToolDispatcher.guessToolId(llmText);
        if (turnReasoning != null && toolHint != null && !toolHint.isEmpty()) {
            turnReasoning.noteToolStart(toolHint, new JSONObject());
        }
        final long startedAt = System.currentTimeMillis();
        toolDispatcher.dispatch(appContext, llmText, new ToolCallback() {
            @Override
            public void onSuccess(ToolResult result) {
                if (turnReasoning != null && toolHint != null && !toolHint.isEmpty()) {
                    String preview = result != null ? result.text : "";
                    turnReasoning.noteToolEnd(toolHint, true,
                            System.currentTimeMillis() - startedAt, preview);
                }
                deliverToolResult(conv, toolHint != null ? toolHint : "outil",
                        result, false, obs);
            }

            @Override
            public void onSuccessAndExit(ToolResult result) {
                if (turnReasoning != null && toolHint != null && !toolHint.isEmpty()) {
                    String preview = result != null ? result.text : "";
                    turnReasoning.noteToolEnd(toolHint, true,
                            System.currentTimeMillis() - startedAt, preview);
                }
                deliverToolResult(conv, toolHint != null ? toolHint : "outil",
                        result, true, obs);
            }

            @Override
            public void onConfirmNeeded(String question, Runnable onConfirm, Runnable onCancel) {
                main.post(() -> handleToolConfirm(obs, question, onConfirm, onCancel));
            }

            @Override
            public void onChoiceNeeded(String title, String[] labels,
                    java.util.function.IntConsumer onChosen, Runnable onCancel) {
                main.post(() -> handleToolChoice(obs, title, labels, onChosen, onCancel));
            }

            @Override
            public void onProgress(String message) {
                if (message != null && !message.isEmpty()) {
                    notifyToolProgress(obs, message);
                }
            }

            @Override
            public void onError(String error) {
                if (turnReasoning != null && toolHint != null && !toolHint.isEmpty()) {
                    turnReasoning.noteToolEnd(toolHint, false,
                            System.currentTimeMillis() - startedAt, error);
                }
                notifyError(obs, error);
            }
        });
    }

    /**
     * Une erreur d'outil pendant un tour agentique n'interrompt plus le tour : elle est renvoyée
     * au modèle comme résultat d'outil (permission manquante, question de précision…) pour qu'il
     * explique, demande ou change d'approche. Bornée comme les appels refusés ; le reste d'un lot
     * en cours est abandonné.
     *
     * @return true si le tour continue avec le modèle
     */
    private boolean recoverFromToolError(ConversationManager conv, SessionObserver obs,
            LlmReply failedReply, NativeToolCall failedCall, String error) {
        if (!useAgenticLoop() || conv == null || failedReply == null || failedCall == null) {
            return false;
        }
        if (activeAgenticChain != null
                && activeAgenticChain.rejectedStepCount() >= MAX_REJECTED_CALLS_PER_TURN) {
            return false;
        }
        clearPendingToolCall();
        queues.clearBatch();
        if (activeAgenticChain == null) {
            activeAgenticChain = new AgenticChain(conv.historySnapshot(), conv.getLastUserText());
            activeAgenticOptions = buildSendOptions(conv.getLastUserText());
            agenticStepIndex = 0;
        }
        String message = (error != null ? error.trim() : "")
                + " — n'insiste pas avec le même appel ; explique le problème à l'utilisateur, "
                + "pose-lui la question utile ou propose une alternative.";
        activeAgenticChain.addRejectedStep(failedReply, failedCall,
                ToolCallValidator.errorJson(failedCall.name, "TOOL_ERROR", message));
        runAgenticStep(conv, obs);
        return true;
    }

    private void finishTool(ConversationManager conv, String toolId, long startedAt,
            ToolResult result, String error, boolean exit, SessionObserver obs) {
        long duration = System.currentTimeMillis() - startedAt;
        if (error != null) {
            if (turnReasoning != null) {
                turnReasoning.noteToolEnd(toolId, false, duration, error);
            }
            LlmReply failedReply = pendingAssistantToolReply;
            NativeToolCall failedCall = pendingNativeToolCall;
            Trace.toolEnd(toolId, false, duration, null, error);
            Trace.toolFailureContext(toolId, "tool_execute_error", error,
                    conv != null ? conv.getLastUserText() : null);
            notifyToolEnd(obs, toolId, false);
            if (recoverFromToolError(conv, obs, failedReply, failedCall, error)) return;
            clearAgenticState();
            notifyError(obs, error);
            return;
        }
        if (turnReasoning != null) {
            String preview = result != null ? result.wireText() : "";
            if (preview == null || preview.isEmpty()) {
                preview = result != null ? result.text : "";
            }
            turnReasoning.noteToolEnd(toolId, true, duration, preview);
        }
        Trace.toolEnd(toolId, true, duration,
                result != null ? result.wireText() : "", null);
        notifyToolEnd(obs, toolId, true);
        deliverToolResult(conv, toolId, result != null ? result : ToolResult.text(""),
                exit, obs);
    }

    private void deliverToolResult(ConversationManager conv, String toolId, ToolResult result,
            boolean exit, SessionObserver obs) {
        LlmReply assistantReply = pendingAssistantToolReply;
        NativeToolCall nativeCall = pendingNativeToolCall;
        clearPendingToolCall();
        queues.touch();

        // Forcer le contexte positif avant tout appel LLM de synthèse
        String successText = displayForUser(result);
        if (conv != null) {
            conv.recordToolSuccessHint(
                    toolId != null ? toolId : (nativeCall != null ? nativeCall.name : "outil"),
                    successText);
        }

        if (useAgenticLoop() && !exit && assistantReply != null && nativeCall != null) {
            if (activeAgenticChain == null) {
                activeAgenticChain = new AgenticChain(
                        conv.historySnapshot(), conv.getLastUserText());
                activeAgenticOptions = buildSendOptions(conv.getLastUserText());
                agenticStepIndex = 0;
            } else if (conv != null) {
                // Garder la chaîne alignée avec le hint system fraîchement ajouté
                activeAgenticChain.history.clear();
                activeAgenticChain.history.addAll(conv.historySnapshot());
            }
            activeAgenticChain.addStep(assistantReply, nativeCall,
                    synthesisInput(result), displayForUser(result));
            if (result.kind == ToolResult.Kind.IMAGE_URL) {
                notifyToolResult(obs, result);
            }
            if (runNextBatchedCall(conv, obs)) return;
            runAgenticStep(conv, obs);
            return;
        }
        queues.clearBatch();

        // Outil direct (voix / JSON) — pas de synthèse agentique
        if (result.kind == ToolResult.Kind.IMAGE_URL) {
            // Évite d'injecter le brief anglais APOD dans l'historique / TTS ; la description
            // française (traduite par l'outil depuis 2026-11-29) est affichée telle quelle.
            String txt = result.text == null ? "" : result.text.trim();
            boolean englishBrief = txt.isEmpty() || txt.contains("NASA APOD")
                    || txt.contains("Explication :");
            String placeholder = englishBrief ? "Voici la photo NASA du jour." : txt;
            conv.recordToolReply(placeholder);
            publishReasoningForReply(placeholder);
            if (exit) {
                notifyToolExit(obs, result);
            } else {
                notifyToolResult(obs, result);
            }
            return;
        }

        conv.recordToolReply(result.text,
                !EphemeralMemoryFilter.isUiToolId(toolId)
                        && !com.pegasuscorp.orbe.tools.SensitiveTools.isSensitive(toolId));
        publishReasoningForReply(result.text);
        if (exit) {
            notifyToolExit(obs, result);
        } else {
            notifyToolResult(obs, result);
        }
    }

    private void runAgenticStep(ConversationManager conv, SessionObserver obs) {
        runAgenticStep(conv, obs, computeAllowMoreTools());
    }

    private void runAgenticStep(ConversationManager conv, SessionObserver obs,
            boolean allowMoreTools) {
        applyPendingSteering();
        AgenticTurnPolicy.Evaluation eval = AgenticTurnPolicy.evaluate(
                activeAgenticChain, null);
        Trace.agenticStep(activeRequestId, agenticStepIndex, eval.toolStepCount,
                allowMoreTools, eval.sameToolSameArgsCount,
                AgenticTurnPolicy.MAX_TOOLS_PER_TURN);
        ChatSendOptions stepOpts = ChatSendOptions.agenticStep(
                activeAgenticOptions != null
                        ? activeAgenticOptions.allowedTools
                        : ChatSendOptions.legacy().allowedTools,
                allowMoreTools,
                activeAgenticOptions != null
                        ? activeAgenticOptions.channel
                        : effectiveChannel());
        if (activeAgenticOptions != null && activeAgenticOptions.intentName != null) {
            stepOpts = stepOpts.withIntentName(activeAgenticOptions.intentName);
        }
        Channel channel = activeAgenticOptions != null
                ? activeAgenticOptions.channel
                : effectiveChannel();
        if (channel == Channel.VOICE) {
            stepOpts = stepOpts.withVoiceTokenBudget(appContext);
        }
        // Synthèse après search/wiki : budget adapté au canal
        if (!allowMoreTools && activeAgenticChain != null
                && !activeAgenticChain.steps().isEmpty()) {
            AgenticChain.Step last = activeAgenticChain.steps()
                    .get(activeAgenticChain.steps().size() - 1);
            String lastTool = last.toolCall != null ? last.toolCall.name : "";
            if (ToolSuccessHint.isInformational(lastTool)) {
                int cap = channel == Channel.VOICE
                        ? Math.min(Math.max(stepOpts.replyMaxTokens(), 220), 280)
                        : 700;
                if (stepOpts.replyMaxTokens() < cap) {
                    stepOpts = stepOpts.withMaxTokens(cap);
                }
            }
        }
        agenticStepIndex++;
        notifyLlmStart(obs);
        final long agenticGeneration = agenticOperationGeneration;
        boolean streamVoiceSynthesis = !allowMoreTools
                && channel == Channel.VOICE
                && sessionContext.streamingEnabled
                && conv.supportsStreaming();
        ChatBackend.OnReply agenticCallback;
        if (streamVoiceSynthesis) {
            agenticCallback = new ChatBackend.StreamOnReply() {
                @Override
                public void onPartial(String accumulated) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        notifyPartial(obs, accumulated);
                    });
                }

                @Override
                public void onLlmReply(LlmReply reply) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        handleAgenticStepReply(conv, reply, obs);
                    });
                }

                @Override
                public void onReply(String text) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        if (rerunForSteering(conv, obs)) return;
                        finalizeAgentic(conv, obs, text);
                    });
                }

                @Override
                public void onError(String error) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        if (isToolChoiceConflict(error)) {
                            Trace.error("agentic", "tool_choice_conflict: " + error);
                            finalizeAgentic(conv, obs, activeAgenticChain != null
                                    ? activeAgenticChain.lastToolDisplayText() : error);
                            return;
                        }
                        String fallback = activeAgenticChain != null
                                ? activeAgenticChain.lastToolDisplayText() : error;
                        finalizeAgentic(conv, obs, fallback.isEmpty() ? error : fallback);
                    });
                }
            };
        } else {
            agenticCallback = new ChatBackend.OnReply() {
                @Override
                public void onLlmReply(LlmReply reply) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        handleAgenticStepReply(conv, reply, obs);
                    });
                }

                @Override
                public void onReply(String text) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        if (rerunForSteering(conv, obs)) return;
                        finalizeAgentic(conv, obs, text);
                    });
                }

                @Override
                public void onError(String error) {
                    main.post(() -> {
                        if (!isAgenticGenerationCurrent(agenticGeneration)) return;
                        if (isToolChoiceConflict(error)) {
                            Trace.error("agentic", "tool_choice_conflict: " + error);
                            finalizeAgentic(conv, obs, activeAgenticChain != null
                                    ? activeAgenticChain.lastToolDisplayText() : error);
                            return;
                        }
                        String fallback = activeAgenticChain != null
                                ? activeAgenticChain.lastToolDisplayText() : error;
                        finalizeAgentic(conv, obs, fallback.isEmpty() ? error : fallback);
                    });
                }
            };
        }
        conv.sendAgenticStep(activeAgenticChain, stepOpts, agenticCallback);
    }

    private boolean computeAllowMoreTools() {
        if (activeAgenticChain == null) return false;
        return AgenticTurnPolicy.allowMoreToolCalls(activeAgenticChain);
    }

    private static boolean isToolChoiceConflict(String error) {
        return ChatSpokenErrors.isToolChoiceConflict(error);
    }

    /** Visible tests — même heuristique que le recovery agentique. */
    public static boolean isToolChoiceConflictError(String error) {
        return ChatSpokenErrors.isToolChoiceConflict(error);
    }

    private void handleAgenticStepReply(ConversationManager conv, LlmReply reply,
            SessionObserver obs) {
        if (reply.hasNativeToolCalls()) {
            NativeToolCall call = reply.toolCalls.get(0);
            if (rejectInvalidNativeCall(conv, reply, call, obs)) return;
            AgenticTurnPolicy.BlockReason block = AgenticTurnPolicy.blockReason(
                    activeAgenticChain, call);
            if (block != AgenticTurnPolicy.BlockReason.NONE) {
                AgenticTurnPolicy.Evaluation eval = AgenticTurnPolicy.evaluate(
                        activeAgenticChain, call);
                Trace.agenticBlocked(activeRequestId, call.name, block.name(),
                        eval.toolStepCount, eval.sameToolSameArgsCount);
                boolean reopenApp = "open_app".equalsIgnoreCase(call.name)
                        && (block == AgenticTurnPolicy.BlockReason.DUPLICATE_TOOL_ARGS
                        || block == AgenticTurnPolicy.BlockReason.TOOL_ALREADY_USED);
                if (!reopenApp) {
                    // brief déjà joué → prose cache, pas de 2e outil
                    if (activeAgenticChain != null && activeAgenticChain.usedTool("brief")
                            && "brief".equalsIgnoreCase(call.name)) {
                        String detail = BriefTool.composeBriefDetail(appContext);
                        if (detail == null || detail.trim().isEmpty()) {
                            detail = activeAgenticChain.lastToolDisplayText();
                        }
                        finalizeAgentic(conv, obs, detail);
                        return;
                    }
                    // orion_manager({}) répété → statut déjà obtenu
                    if (activeAgenticChain != null && activeAgenticChain.usedTool("orion_manager")
                            && "orion_manager".equalsIgnoreCase(call.name)) {
                        finalizeAgentic(conv, obs, activeAgenticChain.lastToolDisplayText());
                        return;
                    }
                    runAgenticStep(conv, obs, false);
                    return;
                }
                // open_app : exécuter quand même (relance raccourci / app)
            }
            String preview = reply.content != null ? reply.content : "";
            notifyReply(obs, preview, true);
            if (!allowToolExecution(obs)) {
                conv.recordToolReply(LockSessionPolicy.UNLOCK_TOOL_MESSAGE);
                notifyToolBlocked(obs);
                clearAgenticState();
                return;
            }
            pendingAssistantToolReply = reply;
            pendingNativeToolCall = call;
            stageBatchRemainder(reply);
            executeToolInternal(call.name, call.arguments, null, obs, false);
            return;
        }
        if (rerunForSteering(conv, obs)) return;
        finalizeAgentic(conv, obs, reply.content != null ? reply.content : "");
    }

    /**
     * Le modèle allait conclure alors qu'une consigne est arrivée entre-temps : il repart avec
     * elle au lieu de la perdre (sa réponse provisoire est abandonnée).
     */
    private boolean rerunForSteering(ConversationManager conv, SessionObserver obs) {
        if (activeAgenticChain == null || !queues.hasSteering()) return false;
        runAgenticStep(conv, obs);
        return true;
    }

    /** Appels refusés (arguments invalides, sortie tronquée) tolérés par tour avant d'abandonner. */
    private static final int MAX_REJECTED_CALLS_PER_TURN = 2;

    /**
     * Refuse un appel d'outil natif dont le contrat n'est pas respecté, avant toute exécution.
     * Le motif est renvoyé au modèle comme résultat d'outil pour qu'il corrige son appel ;
     * le refus ne consomme ni le plafond d'outils ni l'anti-doublon.
     *
     * @return true si l'appel a été refusé (et pris en charge), false s'il peut être exécuté
     */
    private boolean rejectInvalidNativeCall(ConversationManager conv, LlmReply reply,
            NativeToolCall call, SessionObserver obs) {
        String code = call.rejectionCode;
        String message = call.rejectionMessage;
        if (code == null) {
            Tool tool = toolRegistry.findById(call.name.trim());
            // Outil inconnu : géré plus loin (suggestions de noms proches)
            if (tool != null) {
                ToolCallValidator.Failure failure = ToolCallValidator.validate(tool, call.arguments);
                if (failure != null) {
                    code = failure.code;
                    message = failure.message;
                }
            }
        }
        if (code == null) return false;

        Trace.toolHesitation(call.name, code.toLowerCase(java.util.Locale.ROOT), message, null);
        boolean canRetry = useAgenticLoop() && conv != null
                && (activeAgenticChain == null
                || activeAgenticChain.rejectedStepCount() < MAX_REJECTED_CALLS_PER_TURN);
        if (!canRetry) {
            if (activeAgenticChain != null && !activeAgenticChain.isEmpty()) {
                finalizeAgentic(conv, obs, "");
            } else {
                clearAgenticState();
                notifyError(obs, "Je n'ai pas réussi à utiliser cet outil, reformule ta demande.");
            }
            return true;
        }

        if (activeAgenticChain == null) {
            activeAgenticChain = new AgenticChain(conv.historySnapshot(), conv.getLastUserText());
            activeAgenticOptions = buildSendOptions(conv.getLastUserText());
            agenticStepIndex = 0;
        }
        activeAgenticChain.addRejectedStep(reply, call,
                ToolCallValidator.errorJson(call.name, code, message));
        runAgenticStep(conv, obs);
        return true;
    }

    private void finalizeAgentic(ConversationManager conv, SessionObserver obs, String text) {
        String out = text != null ? text.trim() : "";
        String toolFallback = activeAgenticChain != null
                ? activeAgenticChain.lastToolDisplayText() : "";
        if (out.isEmpty()) {
            out = toolFallback;
        }
        // Après ui_action réussi, le LLM redemande souvent un viewId — ne jamais
        // l'écrire en conversation : on garde le résultat outil (« Clic envoyé… »).
        if (com.pegasuscorp.orbe.copilot.CopilotUiAskGuard.asksForTechnicalViewId(out)) {
            String replaced = com.pegasuscorp.orbe.copilot.CopilotUiAskGuard
                    .replaceTechnicalViewIdAsk(out, toolFallback);
            Trace.error("agentic", "suppressed viewId ask after tools → "
                    + (replaced.length() > 80 ? replaced.substring(0, 80) + "…" : replaced));
            out = replaced;
        }
        // « Ça tourne déjà » sans relance réelle après open_app / demande d'ouverture.
        if (com.pegasuscorp.orbe.copilot.OpenClaimGuard.claimsAlreadyOpen(out)) {
            String replaced = com.pegasuscorp.orbe.copilot.OpenClaimGuard
                    .replaceAlreadyOpenClaim(out, toolFallback);
            Trace.error("agentic", "suppressed already-open claim → " + replaced);
            out = replaced;
        }
        boolean persist = activeAgenticChain == null || !activeAgenticChain.usedSensitiveTool();
        List<String> steeringNotes = activeAgenticChain != null
                ? new ArrayList<>(activeAgenticChain.steering()) : java.util.Collections.emptyList();
        clearAgenticState();
        if (out.isEmpty()) {
            notifyError(obs, "Je n'ai pas pu formuler la réponse.");
            return;
        }
        for (String note : steeringNotes) conv.recordUserMessage(note);
        conv.recordToolReply(out, persist);
        markTurnLlmSynthesis(conv);
        publishReasoningForReply(out);
        notifyReply(obs, out, false);
    }

    private void markTurnLlmSynthesis(ConversationManager conv) {
        if (turnReasoning == null || conv == null) return;
        turnReasoning.markLlmSynthesis(
                conv.lastLlmBackend(), conv.lastLlmLatencyMs(), conv.lastPromptChars());
    }

    private void beginTurnReasoning(String userMessage) {
        String msg = userMessage != null ? userMessage : "";
        currentTurnUserMessage = msg;
        currentTurnIntent = ContextAnalyzer.analyze(appContext, msg, true);
        turnReasoning = new ReasoningTurnCollector(currentTurnIntent.intent);
        com.pegasuscorp.orbe.diag.TrainingJournal.begin(appContext, msg, currentTurnIntent.intent);
        if (appContext == null) return;
        try {
            // Même sélection que le prompt — pas un 2e scoring divergé
            ContextSnapshot snap = ContextBuilder.buildSnapshot(
                    appContext, msg, currentTurnIntent, effectiveChannel());
            turnReasoning.applySnapshot(snap);
            turnReasoning.setSessionUsed(msg);
        } catch (Exception ignored) {
        }
    }

    private void publishReasoningForReply(String reply) {
        if (reply == null || reply.trim().isEmpty()) return;
        if (turnReasoning == null) {
            turnReasoning = new ReasoningTurnCollector("general");
        }
        ConversationManager conv = conversation();
        String backend = currentTurnLocal
                ? (currentTurnChooser.isEmpty() ? "Local/code" : currentTurnChooser)
                : (conv != null ? conv.lastLlmBackend() : "");
        long latency = conv != null && !currentTurnLocal ? conv.lastLlmLatencyMs() : 0L;
        int promptChars = conv != null ? conv.lastPromptChars() : 0;
        ReasoningCard card = turnReasoning.build(reply.trim(), backend, latency, promptChars);
        String shadowUser = currentTurnUserMessage;
        String shadowIntent = currentTurnIntent != null ? currentTurnIntent.intent : "general";
        com.pegasuscorp.orbe.diag.TrainingJournal.end(reply.trim(), backend);
        maybeScheduleCloudTrainingReference(shadowUser, shadowIntent);
        // Indexer sur le texte brut ET la version affichée/stockée (tronquée)
        ReasoningStore.put(reply.trim(), card);
        String stored = com.pegasuscorp.orbe.memory.ConversationHistorySanitizer
                .forAssistant(reply.trim());
        if (stored != null && !stored.isEmpty()) {
            ReasoningStore.put(stored, card);
        }
        String cleaned = com.pegasuscorp.orbe.tools.ToolDispatcher.cleanForDisplay(reply.trim());
        if (cleaned != null && !cleaned.isEmpty()) {
            ReasoningStore.put(cleaned, card);
        }
        Trace.reasoningCard(card);
        turnReasoning = null;
        currentTurnIntent = null;
        currentTurnUserMessage = null;
    }

    /**
     * En mode local seul : envoie la même question au cloud en arrière-plan pour une ligne
     * {@code cloud_reference} dans le journal (sans modifier le chat).
     */
    private void maybeScheduleCloudTrainingReference(String userText, String intent) {
        if (appContext == null || userText == null || userText.trim().isEmpty()) return;
        if (!ModelStore.useLocalLlm(appContext)) return;
        if (!com.pegasuscorp.orbe.diag.TrainingJournal.isCloudReferenceEnabled(appContext)) return;
        if (!ApiKeyStore.hasGroqKey(appContext) && !ApiKeyStore.hasOpenRouterKey(appContext)) return;
        final String prompt = clipCloudShadowPrompt(userText.trim());
        final String intentCopy = intent != null ? intent : "general";
        localLlmExecutor.execute(() -> {
            final String[] holder = new String[1];
            final String[] backendLabel = new String[1];
            final CountDownLatch latch = new CountDownLatch(1);
            try {
                ChatBackend cloud = ChatBackendFactory.cloudDiscussion(appContext);
                backendLabel[0] = cloud.traceBackendLabel();
                cloud.send(Collections.emptyList(), prompt, new ChatBackend.OnReply() {
                    @Override
                    public void onLlmReply(LlmReply reply) {
                        if (reply != null && reply.content != null) holder[0] = reply.content;
                        latch.countDown();
                    }

                    @Override
                    public void onReply(String text) {
                        holder[0] = text;
                        latch.countDown();
                    }

                    @Override
                    public void onError(String error) {
                        latch.countDown();
                    }
                }, ChatSendOptions.legacy());
            } catch (Exception ignored) {
                latch.countDown();
            }
            try {
                if (!latch.await(90, TimeUnit.SECONDS)) return;
            } catch (InterruptedException ignored) {
                return;
            }
            if (holder[0] == null || holder[0].trim().isEmpty()) return;
            com.pegasuscorp.orbe.diag.TrainingJournal.recordCloudReference(
                    prompt, intentCopy, holder[0].trim(),
                    backendLabel[0] != null ? backendLabel[0] : "cloud");
        });
    }

    private static String clipCloudShadowPrompt(String s) {
        if (s.length() <= 1800) return s;
        return s.substring(0, 1800) + "…";
    }

    private boolean isAgenticGenerationCurrent(long captured) {
        return captured == agenticOperationGeneration;
    }

    /** Met en file les appels 2..N d'un message assistant qui en contient plusieurs. */
    private void stageBatchRemainder(LlmReply reply) {
        if (!useAgenticLoop()) {
            queues.clearBatch();
            return;
        }
        queues.stageBatchRemainder(reply);
    }

    /**
     * Exécute le prochain appel du lot s'il reste et s'il est sûr. Au moindre doute (appel refusé,
     * outil inconnu, arguments invalides, politique de tour), le reste du lot est abandonné et le
     * modèle reprend la main avec les résultats déjà obtenus.
     *
     * @return true si un appel a été lancé (la suite est pilotée par son résultat)
     */
    private boolean runNextBatchedCall(ConversationManager conv, SessionObserver obs) {
        while (queues.batchSize() > 0) {
            if (!AgenticTurnPolicy.allowMoreToolCalls(activeAgenticChain)) break;
            NativeToolCall next = queues.pollBatch();
            if (next.isRejected()) break;
            Tool tool = toolRegistry.findById(next.name.trim());
            if (tool == null || ToolCallValidator.validate(tool, next.arguments) != null) break;
            if (AgenticTurnPolicy.blockReason(activeAgenticChain, next)
                    != AgenticTurnPolicy.BlockReason.NONE) {
                break;
            }
            if (!allowToolExecution(obs)) break;
            Trace.error("agentic", "batch: exécute " + next.name + " ("
                    + queues.batchSize() + " restant(s) après)");
            pendingAssistantToolReply = LlmReply.withNativeToolCalls(null,
                    Collections.singletonList(next));
            pendingNativeToolCall = next;
            executeToolInternal(next.name, next.arguments, null, obs, false);
            return true;
        }
        queues.clearBatch();
        return false;
    }

    private void clearPendingToolCall() {
        pendingAssistantToolReply = null;
        pendingNativeToolCall = null;
    }

    private void clearAgenticState() {
        agenticOperationGeneration++;
        clearPendingToolCall();
        queues.clear();
        activeAgenticChain = null;
        activeAgenticOptions = null;
        agenticStepIndex = 0;
    }

    private static String synthesisInput(ToolResult result) {
        if (result == null) return "";
        if (result.kind == ToolResult.Kind.IMAGE_URL) {
            return result.text.isEmpty() ? "Photo NASA du jour affichée." : result.text;
        }
        return result.contextForSynthesis();
    }

    private static String displayForUser(ToolResult result) {
        if (result == null) return "";
        return result.text;
    }

    private boolean useAgenticLoop() {
        return useNativeFunctionCalling();
    }

    /** True pendant une boucle agentique (synthèse LLM après outil). */
    public boolean hasActiveAgenticChain() {
        return activeAgenticChain != null;
    }

    private ConversationManager conversation() {
        if (conversationOverride != null) {
            return conversationOverride;
        }
        return ChatSessionRegistry.get(appContext);
    }

    private void ensureEntered(ConversationManager conv) {
        if (!conv.isActive()) {
            conv.enter();
        }
    }

    private void traceUserIngress(String text) {
        if (effectiveChannel() == Channel.VOICE) {
            return;
        }
        Trace.userMessage(text, channelTraceSource(), false);
    }

    private String channelTraceSource() {
        Channel channel = effectiveChannel();
        if (channel == Channel.VOICE) return "voice";
        if (channel == Channel.BUREAU) return "bureau";
        return "text";
    }

    private boolean allowToolExecution(SessionObserver oneOff) {
        if (oneOff != null && !oneOff.allowToolExecution()) return false;
        for (SessionObserver o : observers) {
            if (!o.allowToolExecution()) return false;
        }
        return true;
    }

    private void notifyReply(SessionObserver oneOff, String text, boolean toolFired) {
        if (text != null && !text.trim().isEmpty()) lastTurnReplyText = text;
        notify(oneOff, o -> o.onReply(text, toolFired));
        if (!toolFired) {
            endTurn();
        }
    }

    private void notifyPartial(SessionObserver oneOff, String accumulated) {
        notify(oneOff, o -> o.onPartial(accumulated));
    }

    private void notifyToolProgress(SessionObserver oneOff, String message) {
        // Statut uniquement — surtout pas onPartial : la bulle copilote écrivait
        // « Action en cours… » comme message assistant, jamais remplacé quand
        // l'outil (scroll/back) finit avec un résultat vide → chat figé sur le
        // statut ; en voix, le statut pouvait même partir en TTS streamé.
        notify(oneOff, o -> o.onToolProgress(message));
    }

    private void notifyToolStart(SessionObserver oneOff, String toolId) {
        notify(oneOff, o -> o.onToolStart(toolId));
    }

    private void notifyToolEnd(SessionObserver oneOff, String toolId, boolean ok) {
        notify(oneOff, o -> o.onToolEnd(toolId, ok));
    }

    private void notifyLlmStart(SessionObserver oneOff) {
        notify(oneOff, SessionObserver::onLlmStart);
    }

    private void notifyToolResult(SessionObserver oneOff, ToolResult result) {
        if (result != null && result.text != null && !result.text.trim().isEmpty()) {
            lastTurnReplyText = result.text;
        }
        notify(oneOff, o -> o.onToolResult(result));
        if (activeAgenticChain == null && pendingNativeToolCall == null) {
            endTurn();
        }
    }

    private void notifyToolExit(SessionObserver oneOff, ToolResult result) {
        if (result != null && result.text != null && !result.text.trim().isEmpty()) {
            lastTurnReplyText = result.text;
        }
        notify(oneOff, o -> o.onToolExit(result));
        endTurn();
    }

    private void notifyToolBlocked(SessionObserver oneOff) {
        notify(oneOff, SessionObserver::onToolBlocked);
        endTurn();
    }

    private void notifyError(SessionObserver oneOff, String message) {
        String userMsg = ChatSpokenErrors.toUserMessage(message);
        if (userMsg != null && !userMsg.trim().isEmpty()) lastTurnReplyText = userMsg;
        notify(oneOff, o -> o.onError(userMsg));
        endTurn();
    }

    private void notify(SessionObserver oneOff, ObserverAction action) {
        if (oneOff != null) {
            action.apply(oneOff);
        }
        for (SessionObserver o : observers) {
            action.apply(o);
        }
    }

    private interface ObserverAction {
        void apply(SessionObserver observer);
    }

    /**
     * Sur backend fallback (120b / Qwen), bloquer notepad(add) si le texte ressemble
     * à un diagnostic inventé.
     */
    static boolean shouldBlockNotepadDiagFallback(Context ctx, String toolId, JSONObject params) {
        if (ctx == null || toolId == null || !"notepad".equalsIgnoreCase(toolId.trim())) {
            return false;
        }
        if (!BriefTool.isOnFallbackBackend(ctx)) return false;
        if (params == null) return false;
        String action = params.optString("action", "list").trim().toLowerCase(Locale.ROOT);
        if (!"add".equals(action)) return false;
        return containsDiagFallbackKeywords(params.optString("text", ""));
    }

    /** Mots typiques d'un diag inventé par le modèle de repli. */
    static boolean containsDiagFallbackKeywords(String text) {
        if (text == null || text.isEmpty()) return false;
        String f = text.toLowerCase(Locale.ROOT)
                .replace('é', 'e').replace('è', 'e').replace('ê', 'e')
                .replace('à', 'a').replace('â', 'a')
                .replace('ô', 'o').replace('ù', 'u').replace('û', 'u')
                .replace('ç', 'c')
                .replace('’', '\'');
        return f.contains("bug")
                || f.contains("erreur")
                || f.contains("plantage")
                || f.contains("probleme")
                || f.contains("notification")
                || f.contains("synchronisation");
    }
}
