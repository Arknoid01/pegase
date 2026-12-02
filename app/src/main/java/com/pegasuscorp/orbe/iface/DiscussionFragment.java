package com.pegasuscorp.orbe.iface;

import com.pegasuscorp.orbe.R;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.pegasuscorp.orbe.ConversationChatAdapter;
import com.pegasuscorp.orbe.PortraitActivity;
import com.pegasuscorp.orbe.chat.ApiKeyStore;
import com.pegasuscorp.orbe.chat.ChatSessionRegistry;
import com.pegasuscorp.orbe.chat.LocalServerChatBackend;
import com.pegasuscorp.orbe.llm.ModelStore;
import com.pegasuscorp.orbe.chat.ChatVoiceBridge;
import com.pegasuscorp.orbe.chat.OpenRouterVisionClient;
import com.pegasuscorp.orbe.contextstore.ContextualFileStore;
import com.pegasuscorp.orbe.diag.Trace;
import com.pegasuscorp.orbe.fs.UriDisplayNames;
import com.pegasuscorp.orbe.memory.MemoryRepository;
import com.pegasuscorp.orbe.session.PegaseSession;
import com.pegasuscorp.orbe.session.TurnCancelPolicy;
import com.pegasuscorp.orbe.session.SessionObserver;
import com.pegasuscorp.orbe.tools.PegaseInterfaceData;
import com.pegasuscorp.orbe.tools.ToolResult;
import com.pegasuscorp.orbe.tools.knowledge.NasaImageHelper;
import com.pegasuscorp.orbe.ui.OrbeTokens;
import com.pegasuscorp.orbe.ui.PegaseSheets;
import com.pegasuscorp.orbe.ui.ThinkingView;
import com.pegasuscorp.orbe.voice.PegaseVisualPhase;
import com.pegasuscorp.orbe.voice.PegaseVisualStateHub;
import com.pegasuscorp.orbe.voice.PegaseWakeController;
import com.pegasuscorp.orbe.voice.PttTouchHelper;
import com.pegasuscorp.orbe.voice.VoiceManager;
import com.pegasuscorp.orbe.voice.VoicePushToTalk;
import com.pegasuscorp.orbe.voice.VoiceWakeClient;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.pegasuscorp.orbe.iface.IfaceUi.C_CARD;
import static com.pegasuscorp.orbe.iface.IfaceUi.C_MUTED;
import static com.pegasuscorp.orbe.iface.IfaceUi.dp;
import static com.pegasuscorp.orbe.iface.IfaceUi.makeIconButton;
import static com.pegasuscorp.orbe.iface.IfaceUi.matchWrap;
import static com.pegasuscorp.orbe.iface.IfaceUi.matchWeight;
import static com.pegasuscorp.orbe.iface.IfaceUi.showBottomSheet;

/** Onglet Discussion (RecyclerView + ThinkingView + envoi texte). */
public class DiscussionFragment extends Fragment {

    public static final int REQ_CHAT_PICK_MD = 4713;
    /** Sélecteur unique : PDF, image, texte (.md, .txt, …). */
    public static final int REQ_CHAT_PICK_DOCUMENT = 4714;
    private static final int MAX_DOCUMENT_TEXT_CHARS = 20_000;
    /** Budget document en mode Gemma local (évite d'exploser le slot 4096). */
    private static final int MAX_DOCUMENT_TEXT_CHARS_LOCAL = 6_000;

    private enum PendingDocKind { TEXT, PDF, IMAGE }

    private PegaseInterfaceHost host;
    private PegaseInterfaceViewModel viewModel;

    private boolean memoryBannerCollapsed;
    private TextView conversationEmptyView;
    private RecyclerView conversationList;
    private ConversationChatAdapter conversationAdapter;
    private TextView memoryBannerView;
    private TextView contextGaugeView;
    private EditText chatInput;
    private android.widget.ImageButton chatSendBtn;
    private boolean sendBusy;
    /** Consignes envoyées pendant le tour en cours : affichées en bulle jusqu'à la fin du tour. */
    private final List<String> pendingSteeringNotes = new ArrayList<>();
    private android.widget.ImageButton chatPttBtn;
    private TextView chatContextsLine;
    private TextView visionAttachBadge;
    private ThinkingView thinkingView;
    private String lastConversationText = "";
    private MemoryRepository.OnTurnsChangedListener turnsListener;
    private PegaseVisualStateHub.Listener visualStateListener;

    /** Pièce jointe vision en attente (image ou PDF) — envoi au prochain ↗. */
    @Nullable private Uri pendingDocUri;
    @Nullable private PendingDocKind pendingDocKind;
    @Nullable private String pendingDocName;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (!(context instanceof PegaseInterfaceHost)) {
            throw new IllegalStateException("Host must implement PegaseInterfaceHost");
        }
        host = (PegaseInterfaceHost) context;
        viewModel = host.getInterfaceViewModel();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        Context ctx = requireContext();
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        memoryBannerCollapsed = true;
        memoryBannerView = new TextView(ctx);
        memoryBannerView.setTextColor(Color.parseColor("#AA35D0DD"));
        memoryBannerView.setTextSize(11);
        memoryBannerView.setTypeface(OrbeTokens.typeLight());
        memoryBannerView.setMaxLines(1);
        memoryBannerView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        memoryBannerView.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        GradientDrawable bannerBg = new GradientDrawable();
        bannerBg.setCornerRadius(dp(ctx, OrbeTokens.RADIUS_SM));
        bannerBg.setColor(Color.parseColor("#1435D0DD"));
        bannerBg.setStroke(dp(ctx, 1), Color.parseColor("#3335D0DD"));
        memoryBannerView.setBackground(bannerBg);
        memoryBannerView.setOnClickListener(v -> {
            PegaseSheets.haptic(v);
            PortraitActivity.open(ctx);
        });
        memoryBannerView.setOnLongClickListener(v -> {
            PegaseSheets.haptic(v);
            memoryBannerCollapsed = !memoryBannerCollapsed;
            refreshMemoryBanner();
            return true;
        });
        // Bandeau mémoire retiré de l'écran de discussion (demande de Yannick, 2026-11-24).
        // La vue reste créée (refreshMemoryBanner) mais n'est plus ajoutée à la mise en page.
        refreshMemoryBanner();

        contextGaugeView = new TextView(ctx);
        contextGaugeView.setTextSize(10);
        contextGaugeView.setTypeface(OrbeTokens.typeLight());
        contextGaugeView.setPadding(dp(ctx, 10), 0, dp(ctx, 10), dp(ctx, 4));
        contextGaugeView.setVisibility(View.GONE);
        root.addView(contextGaugeView, matchWrap());

        conversationEmptyView = new TextView(ctx);
        conversationEmptyView.setText("— Aucun message. Écris à Pégase ci-dessous.");
        conversationEmptyView.setTextColor(Color.parseColor(C_MUTED));
        conversationEmptyView.setTextSize(14);
        conversationEmptyView.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        root.addView(conversationEmptyView, matchWrap());

        conversationList = new RecyclerView(ctx);
        conversationList.setLayoutManager(new LinearLayoutManager(ctx));
        conversationList.setClipToPadding(false);
        conversationList.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        conversationAdapter = new ConversationChatAdapter();
        conversationList.setAdapter(conversationAdapter);
        // Pas de fondu à chaque mise à jour du texte en cours d'écriture (sinon « clignotement »)
        if (conversationList.getItemAnimator() instanceof androidx.recyclerview.widget.SimpleItemAnimator) {
            ((androidx.recyclerview.widget.SimpleItemAnimator) conversationList.getItemAnimator())
                    .setSupportsChangeAnimations(false);
        }
        root.addView(conversationList, matchWeight());

        thinkingView = new ThinkingView(ctx);
        LinearLayout.LayoutParams thinkLp = matchWrap();
        thinkLp.topMargin = dp(ctx, 6);
        thinkLp.bottomMargin = dp(ctx, 2);
        root.addView(thinkingView, thinkLp);

        visualStateListener = phase -> runOnUi(() -> {
            if (!isAdded() || thinkingView == null) return;
            if (host != null && !host.isDiscussionTabVisible()) return;
            if (phase == PegaseVisualPhase.MIC_LISTENING) {
                thinkingView.onMicListening();
            } else if (phase == PegaseVisualPhase.THINKING) {
                thinkingView.onLlmStart();
            } else if (phase == PegaseVisualPhase.IDLE) {
                thinkingView.onMicIdle();
            }
        });
        PegaseVisualStateHub.addListener(visualStateListener);

        try {
            MemoryRepository.getInstance(ctx).reloadRecentTurnsFromDisk();
        } catch (Exception ignored) {
        }
        lastConversationText = "";
        refreshConversationIfNeeded();

        chatContextsLine = new TextView(ctx);
        chatContextsLine.setTextSize(11);
        chatContextsLine.setTextColor(Color.parseColor("#88FFFFFF"));
        chatContextsLine.setPadding(0, dp(ctx, 4), 0, 0);
        chatContextsLine.setVisibility(View.GONE);
        root.addView(chatContextsLine, matchWrap());

        visionAttachBadge = new TextView(ctx);
        visionAttachBadge.setTextSize(12);
        visionAttachBadge.setTextColor(Color.parseColor("#E0FFFFFF"));
        visionAttachBadge.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        visionAttachBadge.setVisibility(View.GONE);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(ctx, OrbeTokens.RADIUS_SM));
        badgeBg.setColor(Color.parseColor("#2235D0DD"));
        badgeBg.setStroke(dp(ctx, 1), Color.parseColor("#5535D0DD"));
        visionAttachBadge.setBackground(badgeBg);
        visionAttachBadge.setOnClickListener(v -> {
            PegaseSheets.haptic(v);
            clearPendingDocument();
            Toast.makeText(requireContext(), "Pièce jointe retirée", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams badgeLp = matchWrap();
        badgeLp.topMargin = dp(ctx, 6);
        root.addView(visionAttachBadge, badgeLp);

        // Barre de saisie piste A : une pilule (champ, envoi si texte, menu « + », micro turquoise).
        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(ctx, 18), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6));
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(ctx, 28));
        pill.setColor(Color.parseColor(C_CARD));
        pill.setStroke(dp(ctx, 1), Color.parseColor(OrbeTokens.SEP));
        inputRow.setBackground(pill);
        LinearLayout.LayoutParams rowLp = matchWrap();
        rowLp.topMargin = dp(ctx, 10);
        root.addView(inputRow, rowLp);

        chatInput = new EditText(ctx);
        chatInput.setHint("Écris à Pégase…");
        chatInput.setHintTextColor(Color.parseColor("#6F959C"));
        chatInput.setTextColor(Color.parseColor("#E6F4F6"));
        chatInput.setTextSize(15);
        chatInput.setBackgroundColor(Color.TRANSPARENT);
        chatInput.setPadding(0, dp(ctx, 8), dp(ctx, 4), dp(ctx, 8));
        chatInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(android.text.Editable e) { majBoutonEnvoi(); }
        });
        chatInput.setMinHeight(dp(ctx, 44));
        chatInput.setMaxLines(4);
        chatInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        chatInput.setRawInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        chatInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        chatInput.setOnEditorActionListener((textView, actionId, event) -> {
            boolean enter = event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO
                    || enter) {
                sendTextChatMessage();
                return true;
            }
            return false;
        });
        chatInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) scrollConversationToEnd();
        });
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inputRow.addView(chatInput, inputLp);

        chatSendBtn = iconeBouton(ctx, R.drawable.ic_ui_send, "Envoyer", "#5FE1EC", null);
        chatSendBtn.setOnClickListener(v -> sendTextChatMessage());
        chatSendBtn.setVisibility(View.GONE);
        inputRow.addView(chatSendBtn, new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44)));

        // « + » : nouvelle discussion, joindre un document, exporter… (menu existant)
        android.widget.ImageButton convMenu = iconeBouton(ctx, R.drawable.ic_ui_plus, "Plus d'options", "#8FB4BB", null);
        convMenu.setOnClickListener(v -> showConversationMenu());
        inputRow.addView(convMenu, new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44)));

        chatPttBtn = iconeBouton(ctx, R.drawable.ic_ui_mic,
                ctx.getString(com.pegasuscorp.orbe.R.string.voice_ptt_mic), "#06262B", "#3FD6E4");
        PttTouchHelper.attach(chatPttBtn, ctx, requireActivity(),
                VoicePushToTalk.Channel.DISCUSSION, new VoicePushToTalk.Callback() {
                    @Override
                    public void onTranscript(String text) {
                        if (!isAdded() || chatInput == null) return;
                        chatInput.setText(text);
                        sendTextChatMessage();
                    }

                    @Override
                    public void onListeningChanged(boolean listening) {
                        if (!isAdded() || chatPttBtn == null) return;
                        chatPttBtn.setAlpha(listening ? 1f : 0.75f);
                    }
                });
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44));
        micLp.setMarginStart(dp(ctx, 4));
        inputRow.addView(chatPttBtn, micLp);

        refreshChatContextsLine();
        deliverPendingChatPhrase();

        return root;
    }

    @Override
    public void onResume() {
        super.onResume();
        applyDiscussionTabMode(true);
        ensureTurnsListener();
        com.pegasuscorp.orbe.ui.ThinkingSteps.setListener(stepListener);
        refreshConversationIfNeeded();
        deliverPendingChatPhrase();
    }

    @Override
    public void onStart() {
        super.onStart();
        // Garder le listener même si un autre onglet est visible (ViewPager pause).
        ensureTurnsListener();
    }

    @Override
    public void onPause() {
        com.pegasuscorp.orbe.ui.ThinkingSteps.clearListener(stepListener);
        applyDiscussionTabMode(false);
        // Ne pas retirer le listener ici — sinon addTurn n'actualise plus la liste.
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        paceHandler.removeCallbacks(paceTick);
        paceRunning = false;
        // Discussion fermée pendant que la réponse s'écrivait : on la termine pour de bon, sinon
        // l'envoi reste « en cours » (« Pégase réfléchit… » affiché sans message, bug 2026-11-27).
        if (pacer.isFinal() && pacer.isActive()) {
            if (!pendingThought.isEmpty()) {
                ThoughtStore.put(pacer.target(), pendingThought, pendingThoughtSeconds);
                pendingThought = "";
            }
            pacer.reset();
            livePartialText = "";
            PegaseWakeController.setAssistantThinking(false);
            if (viewModel != null) viewModel.setChatSending(false);
        }
        if (visualStateListener != null) {
            PegaseVisualStateHub.removeListener(visualStateListener);
            visualStateListener = null;
        }
        clearTurnsListener();
        conversationList = null;
        conversationAdapter = null;
        chatInput = null;
        chatSendBtn = null;
        chatPttBtn = null;
        visionAttachBadge = null;
        thinkingView = null;
        super.onDestroyView();
    }

    @Override
    public void onDetach() {
        clearTurnsListener();
        host = null;
        viewModel = null;
        super.onDetach();
    }

    private void ensureTurnsListener() {
        if (getContext() == null) return;
        if (turnsListener == null) {
            turnsListener = this::refreshConversationIfNeeded;
        }
        MemoryRepository.getInstance(requireContext()).setOnTurnsChangedListener(turnsListener);
    }

    private void clearTurnsListener() {
        if (getContext() != null && turnsListener != null) {
            MemoryRepository repo = MemoryRepository.getInstance(requireContext());
            if (repo.getOnTurnsChangedListener() == turnsListener) {
                repo.setOnTurnsChangedListener(null);
            }
        }
        turnsListener = null;
    }

    public boolean hasChatInput() {
        return chatInput != null;
    }

    public void requestChatFocus() {
        if (chatInput == null) return;
        chatInput.post(() -> {
            if (chatInput == null || getContext() == null) return;
            chatInput.setFocusable(true);
            chatInput.setFocusableInTouchMode(true);
            chatInput.requestFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(chatInput,
                        android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    public void invalidateConversationCache() {
        lastConversationText = "";
    }

    public void scrollConversationToEnd() {
        if (conversationList == null || conversationAdapter == null) return;
        if (host != null && !host.isDiscussionTabVisible()) return;
        int n = conversationAdapter.getItemCount();
        if (n > 0) {
            conversationList.scrollToPosition(n - 1);
        }
    }

    public void refreshConversationIfNeeded() {
        if (conversationList == null || conversationAdapter == null || getContext() == null) {
            return;
        }
        refreshMemoryBanner();
        refreshContextGauge();
        List<PegaseInterfaceData.ChatMessageUi> messages =
                withLivePartial(withPendingSteering(PegaseInterfaceData.conversationMessages(requireContext())));
        String signature = conversationSignature(messages);
        if (signature.equals(lastConversationText)) return;
        lastConversationText = signature;
        conversationAdapter.submit(messages, !livePartialText.isEmpty());
        if (conversationEmptyView != null) {
            conversationEmptyView.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
        }
        boolean visible = isResumed()
                && (host == null || host.isDiscussionTabVisible());
        if (visible) {
            conversationList.post(this::scrollConversationToEnd);
        }
    }

    /** Texte de la réponse en cours d'écriture (streaming), affiché en fin de fil. */
    private String livePartialText = "";

    /** Vraies étapes de réflexion (chatbot, web, souvenirs, modèle) → ligne de réflexion. */
    private final com.pegasuscorp.orbe.ui.ThinkingSteps.Listener stepListener =
            new com.pegasuscorp.orbe.ui.ThinkingSteps.Listener() {
        // Seulement pendant un message tapé ici : le vocal, les tâches de fond et les bancs de
        // test ne doivent pas ouvrir un bloc que personne ne refermera.
        private boolean ok() {
            return isAdded() && thinkingView != null
                    && (host == null || host.isDiscussionTabVisible())
                    && viewModel != null && viewModel.isChatSending();
        }

        @Override public void onStep(String step) {
            runOnUi(() -> { if (ok()) { touchWatchdog(); thinkingView.onStep(step); } });
        }

        @Override public void onLiveThought(String partial) {
            runOnUi(() -> { if (ok()) { touchWatchdog(); thinkingView.onLiveThought(partial); } });
        }

        @Override public void onLiveThoughtDone(String full) {
            runOnUi(() -> { if (ok()) thinkingView.onLiveThoughtDone(full); });
        }
    };

    /** Garde-fou : « en cours » sans aucun signe de vie pendant 4 min → on remet à zéro. */
    private static final long WATCHDOG_MS = 4 * 60_000L;
    private final Runnable watchdog = this::onWatchdog;

    private void onWatchdog() {
        if (viewModel == null || !viewModel.isChatSending()) return;
        android.util.Log.w("DiscussionFragment", "envoi resté en cours sans réponse : remise à zéro");
        paceHandler.removeCallbacks(paceTick);
        paceRunning = false;
        pacer.reset();
        livePartialText = "";
        PegaseWakeController.setAssistantThinking(false);
        if (thinkingView != null && isAdded()) thinkingView.onComplete();
        finishTextChatReply();
    }

    private void touchWatchdog() {
        paceHandler.removeCallbacks(watchdog);
        paceHandler.postDelayed(watchdog, WATCHDOG_MS);
    }

    /** Écriture à cadence régulière de la réponse (morceaux du modèle ou bloc entier). */
    private final TypewriterPacer pacer = new TypewriterPacer();
    private final android.os.Handler paceHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean paceRunning = false;
    private final Runnable paceTick = new Runnable() {
        @Override public void run() {
            paceRunning = false;
            if (!isAdded() || conversationAdapter == null
                    || (host != null && !host.isDiscussionTabVisible())) {
                // Onglet quitté : on montre tout, sans animation.
                pacer.flush();
            } else if (livePartialText.isEmpty() && thinkingView != null
                    && !thinkingView.readyForAnswer()) {
                // On laisse lire la dernière étape de réflexion avant d'écrire.
                pacer.tick(System.nanoTime());
                pacer.holdStart();
            } else if (pacer.tick(System.nanoTime())) {
                boolean premier = livePartialText.isEmpty();
                if (premier && thinkingView != null) {
                    // La pensée se replie : on la garde pour l'afficher sous 🔍.
                    pendingThought = thinkingView.thoughtText();
                    pendingThoughtSeconds = thinkingView.thoughtSeconds();
                    thinkingView.onComplete();
                }
                livePartialText = pacer.shown();
                if (!conversationAdapter.updateLive(livePartialText)) refreshConversationIfNeeded();
                // Défilement : seulement à l'apparition de la bulle ; ensuite la bulle suit le bas
                // d'elle-même si l'utilisateur n'a pas remonté le fil.
                if (premier) scrollConversationToEnd();
            }
            if (pacer.isDone()) {
                finishPacedReply();
                return;
            }
            if (pacer.shown().length() < pacer.target().length() || !pacer.isFinal()) schedulePace();
        }
    };

    private void schedulePace() {
        if (paceRunning) return;
        paceRunning = true;
        paceHandler.postDelayed(paceTick, 16);
    }

    private String pendingThought = "";
    private int pendingThoughtSeconds = 0;

    /** Réponse finale entièrement écrite : on remet le fil normal (message enregistré). */
    private void finishPacedReply() {
        if (!pendingThought.isEmpty()) {
            ThoughtStore.put(pacer.target(), pendingThought, pendingThoughtSeconds);
            pendingThought = "";
        }
        pacer.reset();
        livePartialText = "";
        lastConversationText = "";
        refreshConversationIfNeeded();
        PegaseWakeController.setAssistantThinking(false);
        if (thinkingView != null && isAdded()) thinkingView.onComplete();
        finishTextChatReply();
    }

    /** Ajoute la réponse en cours d'écriture comme message de Pégase (vide = rien). */
    private List<PegaseInterfaceData.ChatMessageUi> withLivePartial(
            List<PegaseInterfaceData.ChatMessageUi> messages) {
        boolean pacingFinal = pacer.isFinal() && pacer.isActive();
        if (!pacingFinal && (livePartialText == null || livePartialText.isEmpty())) return messages;
        List<PegaseInterfaceData.ChatMessageUi> out = new ArrayList<>(messages);
        // Réponse déjà enregistrée mais pas encore entièrement écrite : on cache la version
        // complète et on garde la bulle en cours d'écriture.
        if (pacingFinal && !out.isEmpty()) {
            PegaseInterfaceData.ChatMessageUi last = out.get(out.size() - 1);
            String t = pacer.target().trim();
            if (!last.fromUser && last.text != null && !t.isEmpty()
                    && (last.text.trim().equals(t) || last.text.trim().startsWith(t)
                        || t.startsWith(last.text.trim()))) {
                out.remove(out.size() - 1);
            }
        }
        String live = pacingFinal ? pacer.shown() : livePartialText;
        if (live == null || live.isEmpty()) return out;
        out.add(new PegaseInterfaceData.ChatMessageUi(false, "Pégase", live, ""));
        return out;
    }

    /**
     * Ajoute en fin de fil une bulle par consigne envoyée pendant le tour en cours. Une fois le
     * tour terminé, la consigne est enregistrée dans l'historique et la bulle provisoire disparaît.
     */
    private List<PegaseInterfaceData.ChatMessageUi> withPendingSteering(
            List<PegaseInterfaceData.ChatMessageUi> messages) {
        return withSteeringNotes(messages, pendingSteeringNotes);
    }

    static List<PegaseInterfaceData.ChatMessageUi> withSteeringNotes(
            List<PegaseInterfaceData.ChatMessageUi> messages, List<String> notes) {
        if (notes.isEmpty()) return messages;
        List<PegaseInterfaceData.ChatMessageUi> out = new ArrayList<>(messages);
        for (String note : notes) {
            out.add(new PegaseInterfaceData.ChatMessageUi(true, "Toi",
                    "↪ Consigne : " + note, "prise en compte à la prochaine étape"));
        }
        return out;
    }

    private static String conversationSignature(List<PegaseInterfaceData.ChatMessageUi> messages) {
        StringBuilder sb = new StringBuilder();
        sb.append(messages.size()).append('|');
        for (PegaseInterfaceData.ChatMessageUi m : messages) {
            sb.append(m.fromUser ? 'U' : 'A').append(':')
                    .append(m.text != null ? m.text.length() : 0).append(':')
                    .append(m.text != null ? m.text.hashCode() : 0).append(':')
                    .append(m.reasoning != null ? 'R' : '-').append(';');
        }
        return sb.toString();
    }

    private void applyDiscussionTabMode(boolean active) {
        Context ctx = getContext();
        if (ctx == null) return;
        if (active) {
            PegaseWakeController.setTextDiscussionActive(true);
            VoiceWakeClient.get().stopListening(ctx);
            VoiceManager voice = ChatVoiceBridge.getSharedVoice(ctx);
            if (voice != null) {
                voice.cancelScheduledListening();
                voice.stopListening();
            }
            return;
        }
        PegaseWakeController.setTextDiscussionActive(false);
        rearmWakeIfSilent(ctx);
    }

    /**
     * Réarme le wake en quittant l'onglet — jamais pendant que Pégase parle.
     * L'analyse d'image / PDF est lue à voix haute ({@code speak}) : rouvrir le micro
     * tout de suite ferait écouter Pégase sa propre voix (faux positif de mot d'éveil).
     * Dans ce cas le réarmement est porté par le callback de fin de TTS.
     */
    private void rearmWakeIfSilent(Context ctx) {
        if (ctx == null) return;
        if (ChatSessionRegistry.isActive() || PegaseWakeController.isVoiceChatActive()) return;
        VoiceManager voice = ChatVoiceBridge.getSharedVoice(ctx);
        if (voice != null && voice.isSpeaking()) return;
        VoiceWakeClient.get().startListening(ctx);
    }

    /** Fin de lecture d'une réponse texte : réarmer si l'onglet a été quitté entre-temps. */
    private void rearmWakeAfterSpeech(Context appCtx) {
        if (appCtx == null) return;
        if (PegaseWakeController.isTextDiscussionActive()) return;
        if (ChatSessionRegistry.isActive() || PegaseWakeController.isVoiceChatActive()) return;
        VoiceWakeClient.get().startListening(appCtx);
    }

    /** Livré aussi depuis PegaseInterfaceActivity (onNewIntent / onResume). */
    public void deliverPendingChatPhrase() {
        if (viewModel == null || chatInput == null) return;
        String phrase = viewModel.takePendingChatPhrase();
        if (phrase == null || phrase.isEmpty()) return;
        chatInput.setText(phrase);
        chatInput.post(this::sendTextChatMessage);
    }

    private void showConversationMenu() {
        showBottomSheet(requireContext(), "Discussion", new String[]{
                "Envoyer",
                "Nouvelle discussion",
                "Joindre un document",
                "Contextes .md (plans)",
                "Exporter la conversation",
                "Actualiser",
                "Rechercher dans l'historique"
        }, which -> {
            if (which == 0) sendTextChatMessage();
            else if (which == 1) confirmStartNewDiscussion();
            else if (which == 2) pickDocumentForChat();
            else if (which == 3) showChatMdAttachMenu();
            else if (which == 4) exportConversation();
            else if (which == 5) {
                lastConversationText = "";
                refreshConversationIfNeeded();
            } else if (which == 6) showHistorySearch();
        });
    }

    private void confirmStartNewDiscussion() {
        if (viewModel != null && viewModel.isChatSending()) {
            Toast.makeText(requireContext(),
                    "Attends la fin de la réponse en cours.", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean hasHistory = false;
        try {
            hasHistory = !PegaseInterfaceData.conversationMessages(requireContext()).isEmpty()
                    || ChatSessionRegistry.isActive();
        } catch (Exception ignored) {}
        if (!hasHistory) {
            startNewDiscussion();
            return;
        }
        new AlertDialog.Builder(requireContext())
                .setTitle("Nouvelle discussion ?")
                .setMessage("Termine celle-ci (résumé en mémoire) et en démarre une vide.")
                .setPositiveButton("Nouvelle", (d, w) -> startNewDiscussion())
                .setNegativeButton("Annuler", null)
                .show();
    }

    /** Fin de session + historique vide, prêt pour un nouveau fil. */
    private void startNewDiscussion() {
        Context ctx = requireContext();
        pendingSteeringNotes.clear();
        if (viewModel != null) viewModel.setChatSending(false);
        setSendButtonBusy(false);
        if (thinkingView != null) thinkingView.reset();

        boolean saved = false;
        try {
            saved = ChatSessionRegistry.finalizeSession();
        } catch (Exception ignored) {}
        try {
            MemoryRepository.getInstance(ctx).clearRecentTurns();
        } catch (Exception ignored) {}
        try {
            ChatSessionRegistry.recreate(ctx);
        } catch (Exception ignored) {}

        if (chatInput != null) chatInput.setText("");
        clearPendingDocument();
        lastConversationText = "";
        refreshConversationIfNeeded();
        if (host != null) host.updateSubtitle();
        Toast.makeText(ctx, saved
                        ? "Discussion terminée — nouvelle conversation"
                        : "Nouvelle conversation",
                Toast.LENGTH_SHORT).show();
        if (chatInput != null) chatInput.requestFocus();
    }

    /** Recherche par mots-clés dans les résumés de sessions et les derniers échanges. */
    private void showHistorySearch() {
        Context ctx = requireContext();
        EditText input = new EditText(ctx);
        input.setHint("Mot ou sujet (ex. Lisbonne)");
        input.setSingleLine(true);
        new AlertDialog.Builder(ctx)
                .setTitle("Rechercher dans nos conversations")
                .setView(input)
                .setPositiveButton("Chercher", (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (q.isEmpty()) return;
                    MemoryRepository repo = MemoryRepository.getInstance(ctx);
                    List<String> hits = com.pegasuscorp.orbe.tools.memory.ConversationHistoryTool
                            .search(q, repo.getAllSessionSummaries(), repo.getRecentTurns(), 8);
                    TextView text = new TextView(ctx);
                    text.setText(hits.isEmpty() ? "Rien trouvé sur « " + q + " »."
                            : String.join("\n\n", hits));
                    text.setTextSize(13);
                    text.setPadding(dp(ctx, 20), dp(ctx, 12), dp(ctx, 20), dp(ctx, 12));
                    text.setTextIsSelectable(true);
                    ScrollView sv = new ScrollView(ctx);
                    sv.addView(text);
                    new AlertDialog.Builder(ctx).setTitle("« " + q + " »").setView(sv)
                            .setPositiveButton("Fermer", null).show();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void showChatMdAttachMenu() {
        CharSequence[] items = new CharSequence[]{
                "Charger un contexte Pégase",
                "Importer un .md du téléphone",
                "Décharger tous les contextes"
        };
        new AlertDialog.Builder(requireContext())
                .setTitle("Documents .md")
                .setItems(items, (d, which) -> {
                    if (which == 0) pickContextsToLoadForChat();
                    else if (which == 1) pickChatMdFromPhone();
                    else {
                        ContextualFileStore.getInstance(requireContext()).unload("tout");
                        refreshChatContextsLine();
                        Toast.makeText(requireContext(), "Contextes déchargés",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Fermer", null)
                .show();
    }

    private void pickContextsToLoadForChat() {
        ContextualFileStore store = ContextualFileStore.getInstance(requireContext());
        // Projets Bureau absents des contextes → les proposer / synchroniser
        ensureBureauProjectsAsContexts(requireContext(), store);

        List<ContextualFileStore.Meta> metas = store.listContexts();
        if (metas.isEmpty()) {
            Toast.makeText(requireContext(),
                    "Aucun plan / contexte .md — crée un plan dans le Bureau d'abord.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[metas.size()];
        boolean[] checked = new boolean[metas.size()];
        for (int i = 0; i < metas.size(); i++) {
            ContextualFileStore.Meta m = metas.get(i);
            labels[i] = m.filename + (m.loaded ? " ✓" : "");
            checked[i] = m.loaded;
        }
        new AlertDialog.Builder(requireContext())
                .setTitle("Contextes à charger")
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) ->
                        checked[which] = isChecked)
                .setPositiveButton("OK", (d, w) -> {
                    for (int i = 0; i < metas.size(); i++) {
                        ContextualFileStore.Meta m = metas.get(i);
                        if (checked[i]) {
                            store.load(m.keyword);
                        } else if (m.loaded) {
                            store.unload(m.keyword);
                        }
                    }
                    refreshChatContextsLine();
                    Toast.makeText(requireContext(),
                            "Contextes mis à jour — Pégase les lit au prochain message",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    /** Miroir des plans Bureau → contextes chat (pour import conversation). */
    private static void ensureBureauProjectsAsContexts(Context ctx, ContextualFileStore store) {
        if (ctx == null || store == null) return;
        try {
            for (String slug : com.pegasuscorp.orbe.bureau.BureauProjectStore.listSlugs(ctx)) {
                if (slug == null || slug.isEmpty()) continue;
                if (store.contextExists(slug)) continue;
                String md = com.pegasuscorp.orbe.bureau.BureauProjectStore.loadMarkdown(ctx, slug);
                if (md == null || md.trim().isEmpty()) {
                    com.pegasuscorp.orbe.bureau.BureauProject p =
                            com.pegasuscorp.orbe.bureau.BureauProjectStore.load(ctx, slug);
                    if (p != null) {
                        md = com.pegasuscorp.orbe.bureau.BureauMarkdownBuilder.render(p);
                    }
                }
                if (md != null && !md.trim().isEmpty()) {
                    store.save(slug, md);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void pickDocumentForChat() {
        if (viewModel != null && viewModel.isChatSending()) {
            Toast.makeText(requireContext(), "Attends la fin de la réponse en cours.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/pdf",
                    "image/*",
                    "text/*",
                    "application/json",
                    "application/xml",
            });
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQ_CHAT_PICK_DOCUMENT);
        } catch (Exception e) {
            Toast.makeText(requireContext(), "Sélecteur de fichiers indisponible",
                    Toast.LENGTH_SHORT).show();
        }
    }

    @Nullable
    private PendingDocKind kindFromUri(@NonNull Uri uri) {
        Context ctx = requireContext();
        String mime = ctx.getContentResolver().getType(uri);
        String name = uriDisplayName(uri).toLowerCase(Locale.ROOT);
        if ("application/pdf".equals(mime) || name.endsWith(".pdf")) {
            return PendingDocKind.PDF;
        }
        if ((mime != null && mime.startsWith("image/"))
                || name.matches(".*\\.(png|jpe?g|webp|gif|bmp|heic)$")) {
            return PendingDocKind.IMAGE;
        }
        if ("application/zip".equals(mime) || name.endsWith(".zip")) {
            return null;
        }
        return PendingDocKind.TEXT;
    }

    private boolean ensureOpenRouterReady() {
        if (viewModel != null && viewModel.isChatSending()) {
            Toast.makeText(requireContext(), "Attends la fin de la réponse en cours.",
                    Toast.LENGTH_SHORT).show();
            return false;
        }
        if (!ApiKeyStore.hasOpenRouterKey(requireContext())) {
            Toast.makeText(requireContext(),
                    "Clé OpenRouter requise (Réglages → Clés API).",
                    Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private String documentPromptFromInput(@Nullable PendingDocKind kind) {
        String typed = chatInput != null ? chatInput.getText().toString().trim() : "";
        if (!typed.isEmpty()) return typed;
        if (kind == PendingDocKind.PDF) {
            return "Analyse ce PDF : résumé clair et points importants.";
        }
        if (kind == PendingDocKind.IMAGE) {
            return "Analyse cette image : décris, lis le texte, dis l'essentiel.";
        }
        return "Analyse ce document : résume clairement et réponds à ma question si j'en pose une.";
    }

    /** Document en attente : analyse au prochain envoi (↗). */
    private void attachPendingDocument(@NonNull Uri uri, @NonNull PendingDocKind kind) {
        if (getContext() == null) return;
        try {
            requireContext().getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
        pendingDocUri = uri;
        pendingDocKind = kind;
        pendingDocName = uriDisplayName(uri);
        refreshDocumentAttachBadge();
        if (chatInput != null) {
            chatInput.setHint("Consigne pour ce document (puis ↗)");
            chatInput.requestFocus();
        }
        Toast.makeText(requireContext(),
                "Document prêt — écris ta consigne puis envoie",
                Toast.LENGTH_SHORT).show();
    }

    private void clearPendingDocument() {
        pendingDocUri = null;
        pendingDocKind = null;
        pendingDocName = null;
        refreshDocumentAttachBadge();
        if (chatInput != null) {
            chatInput.setHint("Écris à Pégase…");
        }
    }

    private void refreshDocumentAttachBadge() {
        if (visionAttachBadge == null) return;
        if (pendingDocUri == null) {
            visionAttachBadge.setVisibility(View.GONE);
            visionAttachBadge.setText("");
            return;
        }
        String name = pendingDocName != null ? pendingDocName : "fichier";
        if (name.length() > 28) name = name.substring(0, 25) + "…";
        String icon = pendingDocKind == PendingDocKind.PDF ? "📄"
                : pendingDocKind == PendingDocKind.IMAGE ? "🖼️" : "📎";
        visionAttachBadge.setText(icon + " " + name + "  ×");
        visionAttachBadge.setVisibility(View.VISIBLE);
    }

    private void startVisionAnalysis(Uri uri, boolean pdf, String prompt) {
        if (uri == null || getContext() == null || viewModel == null) return;
        Context ctx = requireContext();
        String usePrompt = prompt != null ? prompt.trim() : "";
        if (usePrompt.isEmpty()) {
            usePrompt = documentPromptFromInput(pdf ? PendingDocKind.PDF : PendingDocKind.IMAGE);
        }

        String displayName = uriDisplayName(uri);
        String userLabel = (pdf ? "📄 Analyse PDF : " : "🖼️ Analyse image : ")
                + displayName + "\n« " + usePrompt + " »";

        if (!ChatSessionRegistry.get(ctx).isActive()) {
            PegaseWakeController.setTextDiscussionActive(true);
            VoiceWakeClient.get().stopListening(ctx);
        }
        ensureTurnsListener();
        MemoryRepository.getInstance(ctx).addTurn(true, userLabel);

        viewModel.setChatSending(true);
        if (chatSendBtn != null) chatSendBtn.setEnabled(false);
        if (thinkingView != null) {
            thinkingView.reset();
            PegaseWakeController.setAssistantThinking(true);
            thinkingView.onLlmStart();
        }
        if (host != null) host.updateSubtitle();
        lastConversationText = "";
        refreshConversationIfNeeded();
        Toast.makeText(ctx, "Analyse OpenRouter…", Toast.LENGTH_SHORT).show();

        final String finalPrompt = usePrompt;
        OpenRouterVisionClient.Callback cb = new OpenRouterVisionClient.Callback() {
            @Override
            public void onSuccess(String analysis) {
                if (!isAdded()) return;
                MemoryRepository.getInstance(requireContext()).addTurn(false, analysis);
                lastConversationText = "";
                refreshConversationIfNeeded();
                if (thinkingView != null) thinkingView.onComplete();
                PegaseWakeController.setAssistantThinking(false);
                try {
                    Context appCtx = requireContext().getApplicationContext();
                    ChatVoiceBridge.getSharedVoice(requireActivity())
                            .speak(analysis, () -> rearmWakeAfterSpeech(appCtx));
                } catch (Exception ignored) {}
                finishTextChatReply();
            }

            @Override
            public void onError(String message) {
                if (!isAdded()) return;
                String err = message != null ? message : "Analyse impossible";
                MemoryRepository.getInstance(requireContext()).addTurn(false, err);
                lastConversationText = "";
                refreshConversationIfNeeded();
                if (thinkingView != null) thinkingView.onError();
                PegaseWakeController.setAssistantThinking(false);
                Toast.makeText(requireContext(), err, Toast.LENGTH_LONG).show();
                finishTextChatReply();
            }
        };

        if (pdf) {
            OpenRouterVisionClient.analyzePdfUri(ctx, uri, displayName, finalPrompt, cb);
        } else {
            OpenRouterVisionClient.analyzeImageUri(ctx, uri, finalPrompt, cb);
        }
    }

    private String uriDisplayName(Uri uri) {
        return UriDisplayNames.fromUri(getContext(), uri, "fichier");
    }

    private void pickChatMdFromPhone() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "text/markdown", "text/plain", "text/*", "application/octet-stream"
            });
            startActivityForResult(intent, REQ_CHAT_PICK_MD);
        } catch (Exception e) {
            Toast.makeText(requireContext(), "Sélecteur de fichiers indisponible",
                    Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CHAT_PICK_MD
                && resultCode == android.app.Activity.RESULT_OK
                && data != null && data.getData() != null) {
            onChatPickMdResult(data.getData());
        } else if (requestCode == REQ_CHAT_PICK_DOCUMENT
                && resultCode == android.app.Activity.RESULT_OK
                && data != null && data.getData() != null) {
            Uri uri = data.getData();
            PendingDocKind kind = kindFromUri(uri);
            if (kind == null) {
                Toast.makeText(requireContext(),
                        "Les archives ZIP ne sont pas encore prises en charge ici.",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if ((kind == PendingDocKind.PDF || kind == PendingDocKind.IMAGE)
                    && !ApiKeyStore.hasOpenRouterKey(requireContext())) {
                Toast.makeText(requireContext(),
                        "PDF et images nécessitent une clé OpenRouter (Réglages → Clés API).",
                        Toast.LENGTH_LONG).show();
                return;
            }
            attachPendingDocument(uri, kind);
        }
    }

    /** Texte (.md, .txt, …) : même tour LLM que le chat, document inclus dans le message. */
    private void startTextDocumentChat(@NonNull Uri uri, String prompt) {
        if (getContext() == null || viewModel == null) return;
        Context ctx = requireContext();
        String displayName = uriDisplayName(uri);
        String usePrompt = prompt != null ? prompt.trim() : "";
        if (usePrompt.isEmpty()) {
            usePrompt = documentPromptFromInput(PendingDocKind.TEXT);
        }
        String content;
        try {
            content = readChatUriUtf8(uri);
        } catch (Exception e) {
            Toast.makeText(ctx, "Impossible de lire ce fichier.", Toast.LENGTH_LONG).show();
            return;
        }
        if (TextUtils.isEmpty(content)) {
            Toast.makeText(ctx, "Fichier vide.", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean localLlm = ModelStore.useLocalLlm(ctx);
        int cap = localLlm ? MAX_DOCUMENT_TEXT_CHARS_LOCAL : MAX_DOCUMENT_TEXT_CHARS;
        if (localLlm) {
            int overhead = usePrompt.length() + displayName.length() + 80;
            content = LocalServerChatBackend.fitUserMessage(content, overhead);
        } else if (content.length() > cap) {
            content = content.substring(0, cap)
                    + "\n\n[… document tronqué à " + cap + " caractères]";
        }
        String userLabel = "📎 Document « " + displayName + " »\n« " + usePrompt + " »";
        String composed = usePrompt + "\n\n---\nDocument joint « " + displayName + " » :\n\n" + content;

        if (!ChatSessionRegistry.get(ctx).isActive()) {
            PegaseWakeController.setTextDiscussionActive(true);
            VoiceWakeClient.get().stopListening(ctx);
        }
        ensureTurnsListener();
        chatInput.setText("");
        viewModel.setChatSending(true);
        setSendButtonBusy(true);
        if (thinkingView != null) {
            thinkingView.reset();
        }
        if (host != null) host.updateSubtitle();
        MemoryRepository.getInstance(ctx).addTurn(true, userLabel);
        PegaseSession.get(ctx).send(composed, userLabel, textSessionObserver());
        lastConversationText = "";
        refreshConversationIfNeeded();
    }

    public void onChatPickMdResult(Uri uri) {
        if (uri == null || getContext() == null) return;
        try {
            String name = UriDisplayNames.fromUri(requireContext(), uri, "import.md");
            if (!name.toLowerCase(Locale.ROOT).endsWith(".md")) {
                name = name + ".md";
            }
            String content = readChatUriUtf8(uri);
            if (TextUtils.isEmpty(content)) {
                Toast.makeText(requireContext(), "Fichier vide", Toast.LENGTH_SHORT).show();
                return;
            }
            final String label = name;
            final String body = content;
            final String keyword = name.replace("-context.md", "")
                    .replace(".md", "")
                    .replace('_', ' ')
                    .trim();
            new AlertDialog.Builder(requireContext())
                    .setTitle("Importer « " + label + " »")
                    .setMessage("Enregistrer dans tes contextes Pégase et le charger "
                            + "pour cette discussion ?")
                    .setPositiveButton("Sauver + charger", (d, w) -> {
                        ContextualFileStore store =
                                ContextualFileStore.getInstance(requireContext());
                        store.save(keyword, body);
                        String msg = store.load(keyword);
                        refreshChatContextsLine();
                        if (msg == null) {
                            Toast.makeText(requireContext(),
                                    "Fichier sauvé mais pas chargé — réessaie via « Charger un contexte »",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(requireContext(),
                                    msg + " Pégase le lira au prochain message.",
                                    Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNeutralButton("Charger sans sauver", (d, w) -> {
                        ContextualFileStore store =
                                ContextualFileStore.getInstance(requireContext());
                        String tempKey = "import-" + System.currentTimeMillis();
                        store.save(tempKey, body);
                        String msg = store.load(tempKey);
                        refreshChatContextsLine();
                        if (msg == null) {
                            Toast.makeText(requireContext(), "Échec du chargement temporaire",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(requireContext(),
                                    "Contexte temporaire chargé — lu au prochain message",
                                    Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNegativeButton("Annuler", null)
                    .show();
        } catch (Exception e) {
            Toast.makeText(requireContext(), "Import impossible : " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private String readChatUriUtf8(Uri uri) throws Exception {
        InputStream in = requireContext().getContentResolver().openInputStream(uri);
        if (in == null) throw new IllegalStateException("stream null");
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private void refreshChatContextsLine() {
        if (chatContextsLine == null || getContext() == null) return;
        List<String> names =
                ContextualFileStore.getInstance(requireContext()).getLoadedDisplayNames();
        if (names == null || names.isEmpty()) {
            chatContextsLine.setVisibility(View.GONE);
            chatContextsLine.setText("");
            chatContextsLine.setOnClickListener(null);
            return;
        }
        StringBuilder sb = new StringBuilder("Joints : ");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(names.get(i));
        }
        sb.append("  ·  tap pour gérer");
        chatContextsLine.setText(sb.toString());
        chatContextsLine.setVisibility(View.VISIBLE);
        chatContextsLine.setOnClickListener(v -> showChatMdAttachMenu());
    }

    private void applyMemoryBannerCollapse() {
        if (memoryBannerView == null || getContext() == null) return;
        if (memoryBannerCollapsed) {
            memoryBannerView.setMaxLines(1);
            memoryBannerView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        } else {
            memoryBannerView.setMaxLines(8);
            memoryBannerView.setEllipsize(null);
            memoryBannerView.setLineSpacing(dp(requireContext(), 2), 1f);
        }
    }

    private void refreshMemoryBanner() {
        if (memoryBannerView == null || getContext() == null) return;
        String reminder = PegaseInterfaceData.formatMemoryReminder(requireContext());
        if (reminder.isEmpty()) {
            memoryBannerView.setText("Portrait · ce qu'elle croit savoir de toi");
            memoryBannerView.setVisibility(View.VISIBLE);
            memoryBannerCollapsed = true;
            applyMemoryBannerCollapse();
            return;
        }
        if (memoryBannerCollapsed) {
            String oneLine = reminder.replace("\n", " · ");
            if (oneLine.length() > 64) oneLine = oneLine.substring(0, 61) + "…";
            memoryBannerView.setText("Portrait · " + oneLine);
        } else {
            memoryBannerView.setText(reminder);
        }
        memoryBannerView.setVisibility(View.VISIBLE);
        applyMemoryBannerCollapse();
    }

    private void sendTextChatMessage() {
        if (chatInput == null || viewModel == null) return;
        // Réponse terminée mais encore en train de s'écrire : on la finit d'un coup, puis on envoie.
        if (pacer.isFinal() && pacer.isActive()) {
            paceHandler.removeCallbacks(paceTick);
            paceRunning = false;
            pacer.flush();
            finishPacedReply();
        }
        if (viewModel.isChatSending()) {
            handleSendWhileBusy();
            return;
        }
        String text = chatInput.getText().toString().trim();

        if (pendingDocUri != null && pendingDocKind != null) {
            Uri uri = pendingDocUri;
            PendingDocKind kind = pendingDocKind;
            String prompt = text;
            chatInput.setText("");
            clearPendingDocument();
            if (kind == PendingDocKind.TEXT) {
                startTextDocumentChat(uri, prompt);
                return;
            }
            if (!ensureOpenRouterReady()) return;
            startVisionAnalysis(uri, kind == PendingDocKind.PDF, prompt);
            return;
        }

        if (text.isEmpty()) return;

        Context ctx = requireContext();
        if (Trace.looksLikeStressToggle(text)) {
            Trace.setStressTest(!Trace.isStressTest());
            chatInput.setText("");
            Toast.makeText(ctx, Trace.isStressTest()
                            ? "Mode test activé — événements marqués stress"
                            : "Mode test désactivé — usage réel",
                    Toast.LENGTH_LONG).show();
            return;
        }

        if (!ChatSessionRegistry.get(ctx).isActive()) {
            PegaseWakeController.setTextDiscussionActive(true);
            VoiceWakeClient.get().stopListening(ctx);
        }

        ensureTurnsListener();
        chatInput.setText("");
        viewModel.setChatSending(true);
        setSendButtonBusy(true);
        if (thinkingView != null) {
            thinkingView.reset();
        }
        if (host != null) host.updateSubtitle();

        // addTurn est synchrone dans send() — rafraîchir après pour voir la bulle user.
        // Réponse précédente encore en cours d'écriture : on l'affiche en entier tout de suite.
        if (pacer.isActive()) {
            paceHandler.removeCallbacks(paceTick);
            paceRunning = false;
            pacer.reset();
            livePartialText = "";
        }
        touchWatchdog();
        PegaseSession.get(ctx).send(text, textSessionObserver());
        lastConversationText = "";
        refreshConversationIfNeeded();
    }

    private SessionObserver textSessionObserver() {
        return new SessionObserver() {
            @Override
            public void onToolStart(String toolId) {
                runOnUi(() -> {
                    if (!isAdded() || thinkingView == null) return;
                    if (host != null && !host.isDiscussionTabVisible()) return;
                    PegaseWakeController.setAssistantThinking(true);
                    thinkingView.onToolStart(toolId);
                });
            }

            @Override
            public void onToolEnd(String toolId, boolean ok) {
                runOnUi(() -> {
                    if (!isAdded() || thinkingView == null) return;
                    if (host != null && !host.isDiscussionTabVisible()) return;
                    thinkingView.onToolEnd(toolId, ok);
                });
            }

            @Override
            public void onLlmStart() {
                runOnUi(() -> {
                    if (!isAdded() || thinkingView == null) return;
                    if (host != null && !host.isDiscussionTabVisible()) return;
                    PegaseWakeController.setAssistantThinking(true);
                    thinkingView.onLlmStart();
                });
            }

            @Override
            public void onPartial(String accumulated) {
                runOnUi(() -> {
                    if (!isAdded() || conversationAdapter == null) return;
                    if (host != null && !host.isDiscussionTabVisible()) return;
                    // Pas d'affichage direct : le régulateur écrit à cadence fixe.
                    touchWatchdog();
                    pacer.setTarget(accumulated == null ? "" : accumulated);
                    schedulePace();
                });
            }

            @Override
            public void onReply(String reply, boolean toolFired) {
                runOnUi(() -> {
                    boolean visible = isAdded() && conversationAdapter != null
                            && (host == null || host.isDiscussionTabVisible());
                    if (toolFired || !visible || reply == null || reply.trim().isEmpty()) {
                        pacer.reset();
                        livePartialText = "";
                        lastConversationText = "";
                        refreshConversationIfNeeded();
                        if (toolFired) return;
                        PegaseWakeController.setAssistantThinking(false);
                        if (thinkingView != null && isAdded()) thinkingView.onComplete();
                        finishTextChatReply();
                        return;
                    }
                    // Même cadence pour une réponse instantanée (banque, outil) que pour le flux.
                    touchWatchdog();
                    pacer.markFinal(reply);
                    schedulePace();
                });
            }

            @Override
            public void onToolResult(ToolResult result) {
                runOnUi(() -> handleSessionToolResult(result));
            }

            @Override
            public void onToolExit(ToolResult result) {
                runOnUi(() -> {
                    PegaseWakeController.setAssistantThinking(false);
                    if (thinkingView != null && isAdded()) thinkingView.onComplete();
                    handleSessionToolResult(result);
                });
            }

            @Override
            public void onToolBlocked() {
                runOnUi(() -> {
                    PegaseWakeController.setAssistantThinking(false);
                    if (thinkingView != null && isAdded()) thinkingView.onError();
                    if (isAdded()) {
                        Toast.makeText(requireContext(),
                                "Action bloquée — déverrouille la session.",
                                Toast.LENGTH_LONG).show();
                    }
                    finishTextChatReply();
                });
            }

            @Override
            public void onError(String message) {
                runOnUi(() -> {
                    PegaseWakeController.setAssistantThinking(false);
                    if (thinkingView != null && isAdded()) thinkingView.onError();
                    if (isAdded() && message != null && !message.isEmpty()) {
                        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
                    }
                    finishTextChatReply();
                });
            }

            @Override
            public void onToolProgress(String message) {
                runOnUi(() -> {
                    if (!isAdded()) return;
                    if (message == null || message.isEmpty()) return;
                    if (host != null && !host.isDiscussionTabVisible()) {
                        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
                    }
                    if (host != null) host.updateSubtitle();
                });
            }

            @Override
            public boolean onConfirmNeeded(String question, Runnable onConfirm, Runnable onCancel) {
                return false;
            }

            @Override
            public boolean onChoiceNeeded(String title, String[] labels,
                    java.util.function.IntConsumer onChosen, Runnable onCancel) {
                return false;
            }
        };
    }

    private void runOnUi(Runnable r) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(r);
        } else if (viewModel != null) {
            // Fragment détaché : débloquer l'envoi quand même.
            r.run();
        }
    }

    private void handleSessionToolResult(ToolResult result) {
        if (result != null
                && result.kind == ToolResult.Kind.IMAGE_URL
                && result.imageUrl != null && !result.imageUrl.isEmpty()
                && isAdded()) {
            NasaImageHelper.showImageUrl(requireContext(), result.imageUrl);
        }
        if (thinkingView != null && isAdded()) thinkingView.onComplete();
        finishTextChatReply();
    }

    /** Bouton d'envoi : « ↗ » au repos, « ⏹ » pendant un tour (arrêt ou consigne). */
    private void setSendButtonBusy(boolean busy) {
        if (chatSendBtn == null) return;
        chatSendBtn.setEnabled(true);
        sendBusy = busy;
        chatSendBtn.setImageResource(busy ? R.drawable.ic_ui_stop : R.drawable.ic_ui_send);
        chatSendBtn.setContentDescription(busy ? "Arrêter" : "Envoyer");
        majBoutonEnvoi();
    }

    /** Envoi visible seulement s'il y a du texte, ou pendant un tour (bouton « arrêter »). */
    private void majBoutonEnvoi() {
        if (chatSendBtn == null || chatInput == null) return;
        boolean texte = chatInput.getText() != null && chatInput.getText().toString().trim().length() > 0;
        chatSendBtn.setVisibility(texte || sendBusy ? View.VISIBLE : View.GONE);
    }

    /** Bouton rond à icône vectorielle (piste A) ; fond null = transparent. */
    private static android.widget.ImageButton iconeBouton(Context ctx, int icone, String nom,
            String teinte, String fond) {
        android.widget.ImageButton b = new android.widget.ImageButton(ctx);
        b.setImageResource(icone);
        b.setContentDescription(nom);
        b.setImageTintList(android.content.res.ColorStateList.valueOf(Color.parseColor(teinte)));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(fond == null ? Color.TRANSPARENT : Color.parseColor(fond));
        b.setBackground(bg);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    /**
     * Pendant un tour : champ vide ou « stop » = arrête le tour ; sinon le texte est ajouté au
     * tour agentique en cours comme consigne (steering).
     */
    private void handleSendWhileBusy() {
        Context ctx = requireContext();
        PegaseSession session = PegaseSession.get(ctx);
        String text = chatInput.getText().toString().trim();
        if (text.isEmpty() || TurnCancelPolicy.isCancel(text)) {
            if (session.cancelTurn()) {
                chatInput.setText("");
                PegaseWakeController.setAssistantThinking(false);
                if (thinkingView != null) thinkingView.onComplete();
                finishTextChatReply();
                Toast.makeText(ctx, "Arrêté", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(ctx, "Envoi en cours…", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (session.steer(text)) {
            chatInput.setText("");
            pendingSteeringNotes.add(text);
            lastConversationText = "";
            refreshConversationIfNeeded();
        } else {
            Toast.makeText(ctx, "Réponse en cours — appuie sur ⏹ pour l'arrêter",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Jauge « Contexte » : part du budget du prompt utilisée par la dernière requête. */
    private void refreshContextGauge() {
        if (contextGaugeView == null) return;
        if (!com.pegasuscorp.orbe.chat.PromptStats.hasData()) {
            contextGaugeView.setVisibility(View.GONE);
            return;
        }
        int pct = com.pegasuscorp.orbe.chat.PromptStats.percent();
        boolean compacted = com.pegasuscorp.orbe.chat.PromptStats.compactedRecently(120_000L);
        contextGaugeView.setText(com.pegasuscorp.orbe.chat.PromptStats.formatGauge(pct, compacted));
        contextGaugeView.setTextColor(Color.parseColor(
                pct >= 90 ? "#F44336" : pct >= 70 ? "#FFB74D" : "#88FFFFFF"));
        contextGaugeView.setVisibility(View.VISIBLE);
    }

    private void finishTextChatReply() {
        paceHandler.removeCallbacks(watchdog);
        refreshContextGauge();
        pendingSteeringNotes.clear();
        if (viewModel != null) viewModel.setChatSending(false);
        if (!isAdded()) return;
        setSendButtonBusy(false);
        lastConversationText = "";
        refreshConversationIfNeeded();
        if (host != null) host.updateSubtitle();
        if (chatInput != null) {
            chatInput.requestFocus();
        }
    }

    private void exportConversation() {
        Context ctx = requireContext();
        String text = PegaseInterfaceData.formatConversation(ctx);
        try {
            File dir = new File(ctx.getCacheDir(), "generated");
            if (!dir.exists()) dir.mkdirs();
            String name = "conversation_pegase_"
                    + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.FRENCH).format(new Date())
                    + ".txt";
            File out = new File(dir, name);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            }
            Toast.makeText(ctx, "Exporté : " + name, Toast.LENGTH_SHORT).show();
            if (host != null) {
                host.openFilesTab();
                host.refreshFilesTab();
            }
        } catch (Exception e) {
            Toast.makeText(ctx, "Export impossible", Toast.LENGTH_SHORT).show();
        }
    }
}
