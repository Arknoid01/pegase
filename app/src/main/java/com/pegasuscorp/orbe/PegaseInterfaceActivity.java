package com.pegasuscorp.orbe;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.viewpager2.widget.ViewPager2;

import com.pegasuscorp.orbe.chat.ChatSessionRegistry;
import com.pegasuscorp.orbe.chat.ChatVoiceBridge;
import com.pegasuscorp.orbe.iface.DiscussionFragment;
import com.pegasuscorp.orbe.iface.FilesFragment;
import com.pegasuscorp.orbe.iface.IfaceUi;
import com.pegasuscorp.orbe.iface.OrionTabFragment;
import com.pegasuscorp.orbe.iface.PegaseInterfaceHost;
import com.pegasuscorp.orbe.iface.PegaseInterfacePagerAdapter;
import com.pegasuscorp.orbe.iface.PegaseInterfaceViewModel;
import com.pegasuscorp.orbe.llm.LlmEngineManager;
import com.pegasuscorp.orbe.llm.ModelStore;
import com.pegasuscorp.orbe.session.Channel;
import com.pegasuscorp.orbe.session.PegaseSession;
import com.pegasuscorp.orbe.session.SessionContext;
import com.pegasuscorp.orbe.tools.knowledge.NasaImageHelper;
import com.pegasuscorp.orbe.tools.knowledge.NasaReplyHelper;
import com.pegasuscorp.orbe.ui.OrbeTokens;
import com.pegasuscorp.orbe.ui.PegaseSheets;
import com.pegasuscorp.orbe.voice.PegaseWakeController;

/**
 * Coquille Pégase : en-tête + onglets emoji + ViewPager2 (5 Fragments).
 */
public class PegaseInterfaceActivity extends AppCompatActivity implements PegaseInterfaceHost {

    private static final long SUBTITLE_TICK_MS = 1500;

    private PegaseInterfaceViewModel viewModel;
    private ViewPager2 viewPager;
    private View[] tabButtons = new View[5];
    private TextView subtitleView;
    private TextView headerStatusDot;
    private Boolean lastHeaderOnline;
    private boolean subtitleCollapsed;
    private float density;
    private final Handler subtitleHandler = new Handler(Looper.getMainLooper());
    private final Runnable subtitleTick = new Runnable() {
        @Override
        public void run() {
            updateSubtitle();
            if (!isFinishing()) {
                subtitleHandler.postDelayed(this, SUBTITLE_TICK_MS);
            }
        }
    };

    public static void open(Context ctx) {
        PegaseInterfaceState.openOrBringToFront(ctx);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        PegaseInterfaceState.attach(this);
        viewModel = new ViewModelProvider(this).get(PegaseInterfaceViewModel.class);
        // Streaming activé : la réponse s'écrit au fil de la génération (texte mot à mot)
        PegaseSession.get(this).init(new SessionContext(Channel.TEXT, true));

        if (!android.provider.Settings.canDrawOverlays(this)) {
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Orbe flottante")
                    .setMessage("Pour rester visible quand tu utilises d'autres apps, "
                            + "Pégase a besoin de s'afficher par-dessus elles.")
                    .setPositiveButton("Autoriser", (d, w) -> startActivity(
                            new android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    android.net.Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("Plus tard", null)
                    .show();
        }

        density = getResources().getDisplayMetrics().density;
        int pad = dp(14);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor(IfaceUi.C_BG));
        root.setPadding(pad, pad, pad, pad);

        // En-tête piste A (2026-12-02) : petite orbe, « Pégase », où il réfléchit (PC / téléphone).
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(4), 0, dp(10));
        root.addView(header, IfaceUi.matchWrap());

        View miniOrb = new View(this);
        miniOrb.setBackgroundResource(R.drawable.orbe_mini);
        miniOrb.setElevation(dp(6));
        miniOrb.setOutlineSpotShadowColor(Color.parseColor("#3FD6E4"));
        miniOrb.setOutlineAmbientShadowColor(Color.parseColor("#3FD6E4"));
        LinearLayout.LayoutParams orbLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        orbLp.setMarginEnd(dp(12));
        header.addView(miniOrb, orbLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        header.addView(titleCol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(this);
        title.setText("Pégase");
        title.setTextColor(Color.parseColor("#E6F4F6"));
        title.setTextSize(20);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setOnClickListener(v -> {
            if (subtitleView == null) return;
            PegaseSheets.haptic(v);
            boolean show = subtitleView.getVisibility() != View.VISIBLE;
            subtitleView.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) {
                subtitleCollapsed = false;
                applySubtitleCollapse();
            }
        });
        titleCol.addView(title);

        headerStatusDot = new TextView(this);
        headerStatusDot.setTextSize(12);
        headerStatusDot.setTextColor(Color.parseColor(IfaceUi.C_MUTED));
        headerStatusDot.setCompoundDrawablePadding(dp(6));
        headerStatusDot.setGravity(Gravity.CENTER_VERTICAL);
        headerStatusDot.setText("…");
        headerStatusDot.setOnClickListener(v -> {
            PegaseSheets.haptic(v);
            expliquerMoteur();
        });
        titleCol.addView(headerStatusDot);

        android.widget.ImageButton settingsBtn = iconeRonde(R.drawable.ic_ui_settings, "Réglages");
        settingsBtn.setOnClickListener(v -> {
            PegaseSheets.haptic(v);
            startActivity(new Intent(this, ApiSettingsActivity.class));
        });
        header.addView(settingsBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView subtitle = new TextView(this);
        subtitleView = subtitle;
        updateSubtitle();
        subtitle.setTextColor(Color.parseColor(IfaceUi.C_MUTED));
        subtitle.setTextSize(12);
        subtitle.setTypeface(OrbeTokens.typeLight());
        subtitle.setMaxLines(3);
        subtitle.setPadding(0, dp(4), 0, dp(6));
        subtitle.setVisibility(View.GONE);
        subtitle.setOnClickListener(v -> {
            subtitleCollapsed = !subtitleCollapsed;
            applySubtitleCollapse();
        });
        root.addView(subtitle);

        // Onglets en bas (piste A), icônes au trait ; ajoutés après le ViewPager.
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER);
        tabRow.setPadding(0, dp(8), 0, 0);

        tabButtons[TAB_CONV] = makeTabButton(tabRow, R.drawable.ic_ui_chat, "Discussion", TAB_CONV);
        tabButtons[TAB_NOTEPAD] = makeTabButton(tabRow, R.drawable.ic_ui_note, "Notes", TAB_NOTEPAD);
        tabButtons[TAB_ORION] = makeTabButton(tabRow, R.drawable.ic_ui_desk, "Bureau", TAB_ORION);
        tabButtons[TAB_TOOLS] = makeTabButton(tabRow, R.drawable.ic_ui_tool, "Outils", TAB_TOOLS);
        tabButtons[TAB_FILES] = makeTabButton(tabRow, R.drawable.ic_ui_folder, "Fichiers", TAB_FILES);

        viewPager = new ViewPager2(this);
        viewPager.setId(View.generateViewId());
        viewPager.setOffscreenPageLimit(4);
        viewPager.setAdapter(new PegaseInterfacePagerAdapter(this));
        viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                viewModel.setActiveTab(position);
                styleAllTabs(position);
            }
        });
        root.addView(viewPager, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(tabRow, IfaceUi.matchWrap());

        final boolean[] imeShown = {false};
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int bottom = Math.max(bars.bottom, ime.bottom);
            root.setPadding(pad + bars.left, bars.top + pad, pad + bars.right, bottom + pad);
            boolean imeNow = insets.isVisible(WindowInsetsCompat.Type.ime());
            // Ouverture effective seulement : un simple changement de hauteur (panneau emoji,
            // etc.) ne doit pas redonner le focus, sinon le clavier se réinitialise et se ferme.
            boolean imeOpened = imeNow && !imeShown[0];
            if (imeNow != imeShown[0]) {
                // défilement à l'ouverture comme à la fermeture du clavier
                imeShown[0] = imeNow;
                DiscussionFragment disc = findDiscussionFragment();
                if (disc != null) disc.scrollConversationToEnd();
            }
            if (imeOpened) {
                // Ne recentrer Orion que si l'onglet Orion est actif
                // (sinon le typeField Orion vole le focus de « Écris à Pégase… »).
                onKeyboardVisible();
            }
            return insets;
        });

        setContentView(root);

        applyAssistantLaunch(getIntent());
        String initialTab = getIntent().getStringExtra(PegaseInterfaceState.EXTRA_TAB);
        if (initialTab != null && !initialTab.isEmpty()) {
            applyTabFromIntent(getIntent());
        } else {
            showTab(TAB_CONV);
        }
        styleAllTabs(viewModel.getActiveTabValue());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyAssistantLaunch(intent);
        applyTabFromIntent(intent);
        deliverPendingChatIfAny();
    }

    /**
     * Deep link {@code pegase://open/...} ou App Action {@code feature} → onglet.
     */
    private void applyAssistantLaunch(Intent intent) {
        if (intent == null) return;
        String tab = null;
        android.net.Uri data = intent.getData();
        if (data != null && "pegase".equals(data.getScheme()) && "open".equals(data.getHost())) {
            String path = data.getPath();
            if (path != null) {
                path = path.replaceFirst("^/", "");
                if ("orion".equalsIgnoreCase(path)) {
                    tab = PegaseInterfaceState.TAB_ORION;
                } else if ("notepad".equalsIgnoreCase(path)) {
                    tab = PegaseInterfaceState.TAB_NOTEPAD;
                } else if (!path.isEmpty()) {
                    tab = PegaseInterfaceState.TAB_CONVERSATION;
                }
            }
            if (tab == null) {
                tab = PegaseInterfaceState.TAB_CONVERSATION;
            }
            intent.putExtra(PegaseInterfaceState.EXTRA_TAB, tab);
            ChatVoiceBridge.onInterfaceOpening();
            return;
        }
        String feature = intent.getStringExtra("feature");
        if (feature == null || feature.isEmpty()) return;
        String f = feature.trim().toLowerCase(java.util.Locale.ROOT);
        if ("orion".equals(f) || f.contains("orion") || f.contains("code")) {
            tab = PegaseInterfaceState.TAB_ORION;
        } else {
            tab = PegaseInterfaceState.TAB_CONVERSATION;
        }
        intent.putExtra(PegaseInterfaceState.EXTRA_TAB, tab);
        ChatVoiceBridge.onInterfaceOpening();
    }

    private void applyTabFromIntent(Intent intent) {
        if (intent == null) return;
        String tab = intent.getStringExtra(PegaseInterfaceState.EXTRA_TAB);
        String orionPrompt = intent.getStringExtra(PegaseInterfaceState.EXTRA_ORION_PROMPT);
        if (orionPrompt != null && !orionPrompt.isEmpty()) {
            PegaseInterfaceState.setPendingOrionPrompt(orionPrompt);
            intent.removeExtra(PegaseInterfaceState.EXTRA_ORION_PROMPT);
        }
        if (tab == null || tab.isEmpty()) {
            if (orionPrompt != null && !orionPrompt.isEmpty()) {
                showTab(TAB_ORION);
                deliverOrionPrefill();
            }
            return;
        }
        if (PegaseInterfaceState.TAB_NOTEPAD.equals(tab)) {
            showTab(TAB_NOTEPAD);
        } else if (PegaseInterfaceState.TAB_ORION.equals(tab)) {
            showTab(TAB_ORION);
            deliverOrionPrefill();
        } else if (PegaseInterfaceState.TAB_TOOLS.equals(tab)) {
            showTab(TAB_TOOLS);
        } else if (PegaseInterfaceState.TAB_FILES.equals(tab)) {
            showTab(TAB_FILES);
        } else {
            showTab(TAB_CONV);
        }
        intent.removeExtra(PegaseInterfaceState.EXTRA_TAB);
    }

    /** Intention Oui → phrase chat même si l'activité était déjà au premier plan. */
    private void deliverPendingChatIfAny() {
        String pending = PegaseInterfaceState.peekPendingChatPhrase();
        if (pending == null || pending.isEmpty()) return;
        showTab(TAB_CONV);
        DiscussionFragment disc = findDiscussionFragment();
        if (disc != null) {
            disc.deliverPendingChatPhrase();
        }
    }

    private void deliverOrionPrefill() {
        OrionTabFragment orion = findOrionTabFragment();
        if (orion != null) {
            orion.deliverOrionPrefill();
        }
    }

    @Override
    public void updateSubtitle() {
        if (subtitleView == null) return;
        updateHeaderStatus();
        if (viewModel != null && viewModel.isChatSending()) {
            subtitleView.setVisibility(View.VISIBLE);
            if (ModelStore.useLocalLlm(this)) {
                boolean loaded = LlmEngineManager.getInstance().getEngine().isModelLoaded();
                if (!loaded) {
                    subtitleView.setText("Chargement du modèle local… (première réponse plus longue)");
                } else {
                    subtitleView.setText("Pégase réfléchit… · modèle local");
                }
            } else {
                subtitleView.setText("Pégase réfléchit…");
            }
            applySubtitleCollapse();
            return;
        }
        if (ChatSessionRegistry.isActive()) {
            subtitleView.setText("Dernière session : discussion texte connectée");
        } else {
            subtitleView.setText("Dernière session : —");
        }
        applySubtitleCollapse();
    }

    private void applySubtitleCollapse() {
        if (subtitleView == null) return;
        if (subtitleCollapsed) {
            subtitleView.setMaxLines(1);
            subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        } else {
            subtitleView.setMaxLines(3);
            subtitleView.setEllipsize(null);
        }
    }

    /** Dernière sonde du moteur (PC / téléphone / aucun) et son heure. */
    private volatile com.pegasuscorp.orbe.llm.LocalLlmServer.Moteur moteurSonde;
    private volatile long moteurSondeAt;
    private volatile boolean sondeEnCours;
    private static final long SONDE_MS = 20_000;

    /**
     * Ligne sous « Pégase » : où il réfléchit. Sonde du PC toutes les 20 s hors thread UI ; affichage
     * à chaque tic. Point 5 (2026-12-02) : le repli local ne doit plus être silencieux.
     */
    private void updateHeaderStatus() {
        if (headerStatusDot == null) return;
        boolean local = com.pegasuscorp.orbe.llm.LocalLlmServer.isEnabled(this);
        if (local && !sondeEnCours && System.currentTimeMillis() - moteurSondeAt > SONDE_MS) {
            sondeEnCours = true;
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                try {
                    moteurSonde = com.pegasuscorp.orbe.llm.LocalLlmServer.get(app).sonde();
                } catch (Exception ignored) {
                    moteurSonde = null;
                } finally {
                    moteurSondeAt = System.currentTimeMillis();
                    sondeEnCours = false;
                    subtitleHandler.post(this::updateHeaderStatus);
                }
            }, "sonde-moteur").start();
        }
        String texte;
        String point;
        boolean online;
        if (!local) {
            online = com.pegasuscorp.orbe.chat.ApiKeyStore.hasGroqKey(this)
                    || com.pegasuscorp.orbe.chat.ApiKeyStore.hasGeminiKey(this)
                    || !android.text.TextUtils.isEmpty(com.pegasuscorp.orbe.chat.ApiKeyStore.getOpenRouterKey(this))
                    || !android.text.TextUtils.isEmpty(com.pegasuscorp.orbe.chat.ApiKeyStore.getCerebrasKey(this));
            texte = online ? "Dans le cloud" : "Hors ligne";
            point = online ? "#5EE08F" : "#F07A6A";
        } else if (moteurSonde == null) {
            online = true;
            texte = "Je regarde où réfléchir…";
            point = "#6F959C";
        } else {
            switch (moteurSonde) {
                case PC:
                    online = true;
                    texte = "Sur le PC · rapide";
                    point = "#5EE08F";
                    break;
                case TELEPHONE:
                    online = true;
                    boolean pc = com.pegasuscorp.orbe.llm.LocalLlmServer.get(this).pcConfigure();
                    texte = pc ? "Sur le téléphone · PC injoignable" : "Sur le téléphone";
                    point = pc ? "#F2B35E" : "#3FD6E4";
                    break;
                default:
                    online = false;
                    texte = "Hors ligne";
                    point = "#F07A6A";
            }
        }
        if (!texte.equals(String.valueOf(headerStatusDot.getText()))) {
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(Color.parseColor(point));
            d.setSize(dp(7), dp(7));
            headerStatusDot.setCompoundDrawablesRelativeWithIntrinsicBounds(d, null, null, null);
            headerStatusDot.setText(texte);
            headerStatusDot.setContentDescription("Pégase réfléchit : " + texte);
        }
        if (lastHeaderOnline != null && lastHeaderOnline != online) PegaseSheets.haptic(headerStatusDot);
        lastHeaderOnline = online;
    }

    /** Tap sur le statut : explication, et Tailscale à ouvrir si le PC ne répond pas. */
    private void expliquerMoteur() {
        moteurSondeAt = 0;   // nouvelle sonde au prochain tic
        if (moteurSonde == com.pegasuscorp.orbe.llm.LocalLlmServer.Moteur.TELEPHONE
                && com.pegasuscorp.orbe.llm.LocalLlmServer.get(this).pcConfigure()) {
            Intent ts = getPackageManager().getLaunchIntentForPackage("com.tailscale.ipn");
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Le PC ne répond pas")
                    .setMessage("Je réfléchis sur le téléphone, plus lentement. Souvent, c'est Tailscale "
                            + "qui est coupé sur le téléphone, ou le PC qui est éteint.")
                    .setPositiveButton(ts != null ? "Ouvrir Tailscale" : "OK", (dlg, w) -> {
                        if (ts != null) startActivity(ts);
                    })
                    .setNegativeButton("Plus tard", null)
                    .show();
        } else {
            Toast.makeText(this, String.valueOf(headerStatusDot.getText()), Toast.LENGTH_SHORT).show();
        }
    }

    /** Appelé par PegaseInterfaceState quand le modèle Piper change. */
    public void reloadPiperModel() {
        ChatVoiceBridge.reloadSharedPiper();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ChatProgressNotifier.onInterfaceResumed(this);
        PegaseSession.get(this).init(new SessionContext(Channel.TEXT, true));
        // TEST à froid : préchauffage retiré (le modèle se charge au 1er message)
        // PegaseSession.get(this).prewarmLocalLlm();
        FloatingOrbService.hide(this);
        updateSubtitle();
        subtitleHandler.removeCallbacks(subtitleTick);
        subtitleHandler.post(subtitleTick);
        resumeChatListening();
        deliverPendingChatIfAny();
    }

    @Override
    protected void onPause() {
        ChatProgressNotifier.onInterfacePaused(this);
        subtitleHandler.removeCallbacks(subtitleTick);
        ChatVoiceBridge.getSharedVoice(this).stopListening();
        // Ne pas afficher l'orbe pendant la fermeture (Back) — la session
        // sera finalisée dans onDestroy / onInterfaceClosed.
        if (!isFinishing()
                && android.provider.Settings.canDrawOverlays(this)) {
            // Orbe texte permanente hors de l'app (tap = bulle pop-up).
            // Le mode voix reste sur l'appui long de l'accueil, jamais ici.
            FloatingOrbService.showTextOrb(this);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        subtitleHandler.removeCallbacks(subtitleTick);
        PegaseWakeController.setTextDiscussionActive(false);
        PegaseInterfaceState.detach(this);
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        OrionTabFragment orion = findOrionTabFragment();
        if (orion != null && orion.handleActivityResult(requestCode, resultCode, data)) {
            return;
        }
        if (requestCode == DiscussionFragment.REQ_CHAT_PICK_MD
                && resultCode == RESULT_OK && data != null && data.getData() != null) {
            DiscussionFragment disc = findDiscussionFragment();
            if (disc != null) disc.onChatPickMdResult(data.getData());
        }
    }

    @Override
    public Activity getHostActivity() {
        return this;
    }

    @Override
    public PegaseInterfaceViewModel getInterfaceViewModel() {
        return viewModel;
    }

    @Override
    public void openFilesTab() {
        showTab(TAB_FILES);
    }

    @Override
    public void openDiscussionTab() {
        if (isFinishing() || isDestroyed()) return;
        OrionTabFragment orion = findOrionTabFragment();
        if (orion != null) orion.releaseInputFocus();
        showTab(TAB_CONV);
        DiscussionFragment disc = findDiscussionFragment();
        if (disc != null) {
            disc.invalidateConversationCache();
            disc.refreshConversationIfNeeded();
            disc.requestChatFocus();
        }
    }

    @Override
    public void showTab(int tab) {
        if (viewPager == null) return;
        if (tab < 0 || tab >= PegaseInterfacePagerAdapter.TAB_COUNT) tab = TAB_CONV;
        if (tab != TAB_ORION) {
            OrionTabFragment orion = findOrionTabFragment();
            if (orion != null) orion.releaseInputFocus();
        }
        viewModel.setActiveTab(tab);
        viewPager.setCurrentItem(tab, false);
        styleAllTabs(tab);
        if (tab == TAB_ORION) {
            viewPager.post(this::deliverOrionPrefill);
        }
    }

    @Override
    public boolean isDiscussionTabVisible() {
        return viewModel != null
                && viewModel.getActiveTabValue() == TAB_CONV;
    }

    @Override
    public void refreshDiscussionIfNeeded() {
        DiscussionFragment disc = findDiscussionFragment();
        if (disc != null) disc.refreshConversationIfNeeded();
    }

    @Override
    public void refreshFilesTab() {
        FilesFragment files = findFilesFragment();
        if (files != null) files.forceRefresh();
    }

    @Override
    public void onKeyboardVisible() {
        if (viewModel != null && viewModel.getActiveTabValue() == TAB_ORION) {
            OrionTabFragment orion = findOrionTabFragment();
            if (orion != null) orion.onKeyboardVisible();
            return;
        }
        if (viewModel != null && viewModel.getActiveTabValue() == TAB_CONV) {
            DiscussionFragment disc = findDiscussionFragment();
            if (disc != null) disc.requestChatFocus();
        }
    }

    @Override
    public void resumeChatListening() {
        if (!ChatVoiceBridge.isChatActive()) return;
        DiscussionFragment disc = findDiscussionFragment();
        if (isDiscussionTabVisible() && disc != null && disc.hasChatInput()) return;
        subtitleHandler.postDelayed(() -> {
            if (!isFinishing()) {
                ChatVoiceBridge.getSharedVoice(PegaseInterfaceActivity.this)
                        .resumeListeningAfterReply();
            }
        }, 600);
    }

    @Override
    public void showNasaImage(String reply) {
        if (NasaReplyHelper.extractImageUrl(reply).isEmpty()) {
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Ça n'a pas marché")
                    .setMessage("Pas de photo disponible (vidéo ou contenu non image).")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        NasaImageHelper.show(this, reply);
        refreshDiscussionIfNeeded();
    }

    private DiscussionFragment findDiscussionFragment() {
        return findPagerFragment(TAB_CONV, DiscussionFragment.class);
    }

    private OrionTabFragment findOrionTabFragment() {
        return findPagerFragment(TAB_ORION, OrionTabFragment.class);
    }

    private FilesFragment findFilesFragment() {
        return findPagerFragment(TAB_FILES, FilesFragment.class);
    }

    @SuppressWarnings("unchecked")
    private <T extends Fragment> T findPagerFragment(int position, Class<T> type) {
        // FragmentStateAdapter tags: "f" + itemId (default = position)
        Fragment f = getSupportFragmentManager().findFragmentByTag("f" + position);
        if (type.isInstance(f)) return (T) f;
        for (Fragment child : getSupportFragmentManager().getFragments()) {
            if (type.isInstance(child)) return (T) child;
        }
        return null;
    }

    private android.widget.ImageButton makeTabButton(LinearLayout row, int icone, String nom, int tabIndex) {
        android.widget.ImageButton b = new android.widget.ImageButton(this);
        b.setImageResource(icone);
        b.setContentDescription(nom);
        b.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        b.setPadding(0, 0, 0, 0);
        b.setOnClickListener(v -> {
            if (viewModel.getActiveTabValue() == tabIndex) return;
            PegaseSheets.haptic(v);
            showTab(tabIndex);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp.setMargins(dp(6), 0, dp(6), 0);
        row.addView(b, lp);
        return b;
    }

    /** Bouton rond à icône (réglages…) : fond carte, icône grise. */
    private android.widget.ImageButton iconeRonde(int icone, String nom) {
        android.widget.ImageButton b = new android.widget.ImageButton(this);
        b.setImageResource(icone);
        b.setContentDescription(nom);
        b.setImageTintList(android.content.res.ColorStateList.valueOf(Color.parseColor(IfaceUi.C_MUTED)));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor(IfaceUi.C_CARD));
        b.setBackground(bg);
        return b;
    }

    private void styleAllTabs(int active) {
        for (int i = 0; i < tabButtons.length; i++) {
            styleTab(tabButtons[i], i == active);
        }
    }

    private void styleTab(View v, boolean active) {
        if (!(v instanceof android.widget.ImageButton)) return;
        android.widget.ImageButton b = (android.widget.ImageButton) v;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(active ? Color.parseColor(OrbeTokens.CARD_ACTIVE) : Color.TRANSPARENT);
        b.setBackground(bg);
        b.setImageTintList(android.content.res.ColorStateList.valueOf(
                Color.parseColor(active ? "#5FE1EC" : "#6F959C")));
    }

    private int dp(int v) {
        return (int) (v * density);
    }
}
