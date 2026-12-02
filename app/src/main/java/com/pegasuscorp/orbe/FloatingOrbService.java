package com.pegasuscorp.orbe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.PopupMenu;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import androidx.core.app.NotificationCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.pegasuscorp.orbe.copilot.CopilotBubblePanel;
import com.pegasuscorp.orbe.copilot.CopilotController;
import com.pegasuscorp.orbe.copilot.CopilotPrefs;
import com.pegasuscorp.orbe.voice.PegaseWakeController;
import com.pegasuscorp.orbe.voice.PegaseVisualPhase;
import com.pegasuscorp.orbe.voice.PegaseVisualStateHub;

/**
 * Orbe flottante par-dessus toutes les apps.
 *
 * Modes :
 *  - {@link OverlayMode#VOICE} : discussion vocale en cours (tap → MainActivity).
 *  - {@link OverlayMode#COPILOT} : copilote permanent, bulle messenger, capture écran.
 *
 * Prérequis : permission SYSTEM_ALERT_WINDOW.
 */
public class FloatingOrbService extends Service {

    public enum OverlayMode {
        VOICE,
        COPILOT
    }

    private static final String CHANNEL_ID = "pegase_overlay";
    private static final int NOTIF_ID = 42;
    private static final int VOICE_ORB_PX = 160;
    private static final int COPILOT_ORB_PX = 56;
    private static final int BUBBLE_W_DP = 340;   // piste A : bulle plus large (2026-12-02)
    private static final int BUBBLE_H_DP = 380;

    private static volatile boolean running;
    private static volatile OverlayMode currentMode = OverlayMode.VOICE;
    private static volatile FloatingOrbService instance;

    private WindowManager wm;
    private FrameLayout overlayRoot;
    private View orbView;
    private CopilotBubblePanel bubblePanel;
    private WindowManager.LayoutParams layoutParams;
    private CopilotController copilotController;
    private boolean bubbleExpanded;
    private boolean foregroundStarted;
    /** Bulle repliée temporairement pour laisser passer un geste a11y. */
    private boolean gestureCollapsedBubble;
    private float density;
    /** Hauteur IME (px) — pour remonter / réduire la bulle au-dessus du clavier. */
    private int imeBottomPx;
    /**
     * Y « au repos » avant le lift clavier. Tant que l'IME est ouvert on recalcule
     * depuis cette valeur (évite de remonter à chaque inset). Au close → restaurer.
     */
    private int restingY;
    private boolean imeLiftActive;
    private DragAndTapListener dragListener;
    private PegaseVisualStateHub.Listener visualStateListener;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        density = getResources().getDisplayMetrics().density;
        createNotificationChannel();
        if (!startAsForeground()) {
            stopSelf();
            return;
        }
        showOverlay();
        running = true;
        visualStateListener = phase -> applyOrbVisualPhase(phase);
        PegaseVisualStateHub.addListener(visualStateListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!foregroundStarted) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && intent.hasExtra("mode")) {
            String mode = intent.getStringExtra("mode");
            if ("copilot".equals(mode)) {
                currentMode = OverlayMode.COPILOT;
            } else if ("voice".equals(mode)) {
                currentMode = OverlayMode.VOICE;
            }
        }
        if (overlayRoot == null) showOverlay();
        else applyModeLayout();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        if (visualStateListener != null) {
            PegaseVisualStateHub.removeListener(visualStateListener);
            visualStateListener = null;
        }
        detachCopilot();
        removeOverlay();
        foregroundStarted = false;
        running = false;
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private boolean startAsForeground() {
        try {
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, notification);
            }
            foregroundStarted = true;
            return true;
        } catch (SecurityException e) {
            android.util.Log.e("FloatingOrb",
                    "Permission FGS manquante — orbe flottante désactivée", e);
        } catch (RuntimeException e) {
            android.util.Log.e("FloatingOrb", "Impossible de démarrer en premier plan", e);
        }
        foregroundStarted = false;
        running = false;
        return false;
    }

    private void showOverlay() {
        if (overlayRoot != null) return;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        overlayRoot = new FrameLayout(this);
        overlayRoot.setBackgroundColor(Color.TRANSPARENT);

        // Orbe en haut de la fenêtre : params.x/y = position de l'orbe (pas le haut d'une
        // grande bulle), sinon clamp empêche d'aller au-dessus de la moitié d'écran.
        orbView = new MiniOrbView(this, currentMode == OverlayMode.COPILOT);
        overlayRoot.addView(orbView, new FrameLayout.LayoutParams(
                orbSizePx(), orbSizePx(), Gravity.END | Gravity.TOP));

        if (currentMode == OverlayMode.COPILOT) {
            setupCopilotBubble();
            bubbleExpanded = CopilotPrefs.isBubbleOpen(this);
        }

        layoutParams = buildLayoutParams();
        int savedX = CopilotPrefs.getOrbX(this);
        int savedY = CopilotPrefs.getOrbY(this);
        if (savedX >= 0 && savedY >= 0) {
            layoutParams.x = savedX;
            layoutParams.y = savedY;
        } else {
            layoutParams.x = dp(12);
            layoutParams.y = dp(120);
        }

        attachOrbTouchListener();
        setupImeInsets();

        try {
            wm.addView(overlayRoot, layoutParams);
            if (currentMode == OverlayMode.COPILOT) {
                attachCopilot();
                // Après addView seulement — showBubble appelle updateViewLayout.
                if (bubbleExpanded) showBubble();
            }
        } catch (Exception e) {
            android.util.Log.e("FloatingOrb", "Overlay impossible", e);
            overlayRoot = null;
            stopSelf();
        }
    }

    private void setupCopilotBubble() {
        bubblePanel = new CopilotBubblePanel(this);
        bubblePanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams bubbleLp = new FrameLayout.LayoutParams(
                dp(BUBBLE_W_DP), dp(BUBBLE_H_DP), Gravity.END | Gravity.TOP);
        bubbleLp.topMargin = orbSizePx() + dp(8);
        overlayRoot.addView(bubblePanel, bubbleLp);
        bubblePanel.setListener(new CopilotBubblePanel.Listener() {
            @Override
            public void onSend(String text) {
                if (copilotController != null) copilotController.sendUserMessage(text);
            }

            @Override
            public void onCaptureScreen() {
                if (copilotController != null) {
                    copilotController.captureAndAnalyze(null);
                }
            }

            @Override
            public void onRememberScreen() {
                if (copilotController != null) copilotController.rememberFromScreen();
            }

            @Override
            public void onClose() {
                toggleBubble(false);
            }

            @Override
            public void onOpenPegase() {
                PegaseInterfaceActivity.open(FloatingOrbService.this);
            }

            @Override
            public void onPttTranscript(String text) {
                if (copilotController != null) copilotController.sendUserMessage(text);
            }
        });
    }

    private void attachCopilot() {
        copilotController = CopilotController.get(this);
        copilotController.attach(new CopilotController.BubbleSink() {
            @Override
            public void onUserMessage(String text) {
                if (bubblePanel != null) bubblePanel.addUserMessage(text);
            }

            @Override
            public void onAssistantMessage(String text) {
                if (bubblePanel != null) bubblePanel.addAssistantMessage(text);
            }

            @Override
            public void onAssistantPartial(String text) {
                if (bubblePanel != null) bubblePanel.updateAssistantPartial(text);
            }

            @Override
            public void onStatus(String status) {
                if (bubblePanel != null) bubblePanel.setStatus(status);
            }

            @Override
            public void onError(String message) {
                if (bubblePanel != null) bubblePanel.showError(message);
            }

            @Override
            public void onSendingChanged(boolean sending) {
                if (bubblePanel != null) bubblePanel.setSending(sending);
                PegaseWakeController.setAssistantThinking(sending);
            }

            @Override
            public void onConfirmNeeded(String question, Runnable onConfirm, Runnable onCancel) {
                if (bubblePanel != null) {
                    bubblePanel.showConfirm(question, onConfirm, onCancel);
                }
            }
        });
    }

    private void detachCopilot() {
        if (copilotController != null) {
            copilotController.detach();
            copilotController = null;
        }
    }

    private void attachOrbTouchListener() {
        dragListener = new DragAndTapListener(wm, layoutParams, overlayRoot,
                this::orbSizePx,
                () -> {
            // AlwaysOn : toujours la bulle copilote, même si un show(VOICE) a
            // écrasé le mode (ex. après ouverture Chrome / Cursor).
            if (currentMode != OverlayMode.COPILOT && CopilotPrefs.isAlwaysOn(this)) {
                currentMode = OverlayMode.COPILOT;
                applyModeLayout();
                toggleBubble(true);
                return;
            }
            if (currentMode == OverlayMode.COPILOT) {
                toggleBubble(!bubbleExpanded);
            } else {
                // Mode voix : le tap ouvre la bulle de discussion (pop-up), pas l'accueil.
                currentMode = OverlayMode.COPILOT;
                applyModeLayout();
                toggleBubble(true);
            }
        }, () -> {
            if (currentMode == OverlayMode.COPILOT) {
                showCopilotMenu();
            } else if (CopilotPrefs.isAlwaysOn(this)) {
                currentMode = OverlayMode.COPILOT;
                applyModeLayout();
                showCopilotMenu();
            }
        }, this::onOrbDragSettled);
        orbView.setOnTouchListener(dragListener);
    }

    /** Insets IME → remonte la fenêtre et réduit la bulle pour garder la conversation visible. */
    private void setupImeInsets() {
        if (overlayRoot == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(overlayRoot, (v, insets) -> {
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int bottom = Math.max(0, ime.bottom);
            if (bottom != imeBottomPx) {
                imeBottomPx = bottom;
                applyImeAwareLayout();
            }
            return insets;
        });
        // Fallback : frame visible (certains overlays ne dispatchent pas bien les insets IME)
        overlayRoot.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (!bubbleExpanded || overlayRoot == null || layoutParams == null) return;
            android.graphics.Rect visible = new android.graphics.Rect();
            overlayRoot.getWindowVisibleDisplayFrame(visible);
            int screenH = screenHeightPx();
            int inferred = Math.max(0, screenH - visible.bottom);
            // Ignore micro-variations / barre de nav seule
            if (inferred < dp(80)) inferred = 0;
            if (inferred != imeBottomPx) {
                imeBottomPx = inferred;
                applyImeAwareLayout();
            }
        });
    }

    private void applyImeAwareLayout() {
        if (layoutParams == null || wm == null || overlayRoot == null) return;
        if (currentMode != OverlayMode.COPILOT || !bubbleExpanded || bubblePanel == null) {
            return;
        }
        // Clavier fermé → revenir à la position mémorisée (sinon l'orbe reste trop haut).
        if (imeBottomPx <= 0) {
            restoreRestingLayoutAfterIme();
            return;
        }

        int screenH = screenHeightPx();
        int orb = orbSizePx();
        int gap = dp(8);
        int pad = dp(8);
        int maxBubble = dp(BUBBLE_H_DP);
        int minBubble = dp(160);
        int visibleBottom = Math.max(orb + gap + minBubble, screenH - imeBottomPx);

        if (!imeLiftActive) {
            restingY = layoutParams.y;
            imeLiftActive = true;
        }
        // Toujours partir du Y au repos — pas du Y déjà lifté.
        int y = restingY;
        int need = orb + gap + maxBubble + pad;
        if (y + need > visibleBottom) {
            y = Math.max(0, visibleBottom - need);
        }
        int availableForBubble = visibleBottom - y - orb - gap - pad;
        int bubbleH = Math.max(minBubble, Math.min(maxBubble, availableForBubble));
        need = orb + gap + bubbleH + pad;
        if (y + need > visibleBottom) {
            y = Math.max(0, visibleBottom - need);
            availableForBubble = visibleBottom - y - orb - gap - pad;
            bubbleH = Math.max(minBubble, Math.min(maxBubble, availableForBubble));
            need = orb + gap + bubbleH + pad;
        }

        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) bubblePanel.getLayoutParams();
        if (blp.height != bubbleH || blp.topMargin != orb + gap) {
            blp.height = bubbleH;
            blp.topMargin = orb + gap;
            bubblePanel.setLayoutParams(blp);
        }
        layoutParams.y = y;
        layoutParams.height = need;
        try {
            wm.updateViewLayout(overlayRoot, layoutParams);
        } catch (Exception ignored) {}
        bubblePanel.post(bubblePanel::scrollToBottom);
    }

    /** Remet Y + hauteur bulle après fermeture IME. */
    private void restoreRestingLayoutAfterIme() {
        if (layoutParams == null || wm == null || bubblePanel == null) return;
        int orb = orbSizePx();
        int gap = dp(8);
        int pad = dp(8);
        int bubbleH = dp(BUBBLE_H_DP);
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) bubblePanel.getLayoutParams();
        if (blp.height != bubbleH || blp.topMargin != orb + gap) {
            blp.height = bubbleH;
            blp.topMargin = orb + gap;
            bubblePanel.setLayoutParams(blp);
        }
        if (imeLiftActive) {
            layoutParams.y = restingY;
            imeLiftActive = false;
        }
        layoutParams.height = orb + gap + bubbleH + pad;
        clampOrbOnScreen();
        try {
            wm.updateViewLayout(overlayRoot, layoutParams);
        } catch (Exception ignored) {}
    }

    /** Appelé après un drag : la position visible devient le nouveau repos. */
    void onOrbDragSettled(int x, int y) {
        if (imeLiftActive) {
            restingY = y;
        }
        CopilotPrefs.setOrbPosition(this, x, y);
    }

    private int screenHeightPx() {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
            return dm.heightPixels;
        }
        return getResources().getDisplayMetrics().heightPixels;
    }

    private int screenWidthPx() {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
            return dm.widthPixels;
        }
        return getResources().getDisplayMetrics().widthPixels;
    }

    private void toggleBubble(boolean open) {
        bubbleExpanded = open;
        CopilotPrefs.setBubbleOpen(this, open);
        if (open) showBubble();
        else hideBubble();
    }

    private void showBubble() {
        if (bubblePanel == null || overlayRoot == null || layoutParams == null || wm == null) {
            return;
        }
        // Passthrough a11y coincé → taps / updateLayout explosent sur certains OEM.
        gestureCollapsedBubble = false;
        bubblePanel.setVisibility(View.VISIBLE);
        applyExpandedWindowSize();
        updateWindowFocus();
        applyImeAwareLayout();
        bubblePanel.post(() -> {
            if (bubblePanel == null) return;
            bubblePanel.focusInput();
        });
        // Fallback si les insets IME arrivent en retard sur overlay
        overlayRoot.postDelayed(this::applyImeAwareLayout, 280);
        overlayRoot.postDelayed(this::applyImeAwareLayout, 560);
    }

    private void hideBubble() {
        if (bubblePanel == null) return;
        bubblePanel.hideKeyboard();
        imeBottomPx = 0;
        if (imeLiftActive && layoutParams != null) {
            layoutParams.y = restingY;
            imeLiftActive = false;
        }
        // Restaure hauteur bulle par défaut
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) bubblePanel.getLayoutParams();
        blp.height = dp(BUBBLE_H_DP);
        blp.topMargin = orbSizePx() + dp(8);
        bubblePanel.setLayoutParams(blp);
        bubblePanel.setVisibility(View.GONE);
        applyCollapsedWindowSize();
        updateWindowFocus();
    }

    private void applyModeLayout() {
        if (overlayRoot == null || orbView == null) return;
        FrameLayout.LayoutParams orbLp = (FrameLayout.LayoutParams) orbView.getLayoutParams();
        int size = orbSizePx();
        orbLp.width = size;
        orbLp.height = size;
        orbLp.gravity = Gravity.END | Gravity.TOP;
        if (orbView instanceof MiniOrbView) {
            ((MiniOrbView) orbView).setDiscreet(currentMode == OverlayMode.COPILOT);
        }
        orbView.requestLayout();
        if (currentMode == OverlayMode.COPILOT) {
            if (bubblePanel == null) setupCopilotBubble();
            attachCopilot();
            if (bubbleExpanded) showBubble();
            else hideBubble();
        } else {
            detachCopilot();
            if (bubblePanel != null) bubblePanel.setVisibility(View.GONE);
            applyCollapsedWindowSize();
            updateWindowFocus();
        }
    }

    private void applyOrbVisualPhase(PegaseVisualPhase phase) {
        if (!(orbView instanceof MiniOrbView)) return;
        ((MiniOrbView) orbView).applyVisualPhase(phase);
    }

    private void applyExpandedWindowSize() {
        if (layoutParams == null || wm == null || overlayRoot == null) return;
        if (overlayRoot.getParent() == null) return;
        layoutParams.width = dp(BUBBLE_W_DP);
        layoutParams.height = dp(BUBBLE_H_DP) + orbSizePx() + dp(16);
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        clampOrbOnScreen();
        try {
            wm.updateViewLayout(overlayRoot, layoutParams);
        } catch (Exception e) {
            android.util.Log.w("FloatingOrb", "applyExpandedWindowSize", e);
        }
    }

    private void applyCollapsedWindowSize() {
        if (layoutParams == null || wm == null || overlayRoot == null) return;
        if (overlayRoot.getParent() == null) return;
        layoutParams.width = orbSizePx();
        layoutParams.height = orbSizePx();
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        clampOrbOnScreen();
        try {
            wm.updateViewLayout(overlayRoot, layoutParams);
        } catch (Exception e) {
            android.util.Log.w("FloatingOrb", "applyCollapsedWindowSize", e);
        }
    }

    /** Clamp pour que l'orbe (pas toute la bulle) reste dans l'écran. */
    private void clampOrbOnScreen() {
        if (layoutParams == null) return;
        int maxX = Math.max(0, screenWidthPx() - orbSizePx());
        int maxY = Math.max(0, screenHeightPx() - orbSizePx());
        layoutParams.x = Math.max(0, Math.min(layoutParams.x, maxX));
        layoutParams.y = Math.max(0, Math.min(layoutParams.y, maxY));
    }

    /**
     * Orbe seule : non focusable (ne vole pas le clavier des autres apps).
     * Bulle ouverte : focusable + cible IME — sans {@code FLAG_ALT_FOCUSABLE_IM},
     * qui empêche justement le clavier sur une fenêtre focusable.
     */
    private void updateWindowFocus() {
        if (layoutParams == null || wm == null || overlayRoot == null) return;
        if (overlayRoot.getParent() == null) return;
        if (currentMode == OverlayMode.COPILOT && bubbleExpanded) {
            layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            layoutParams.softInputMode =
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        } else {
            layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            layoutParams.softInputMode =
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        }
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        try {
            wm.updateViewLayout(overlayRoot, layoutParams);
        } catch (Exception e) {
            android.util.Log.w("FloatingOrb", "updateWindowFocus", e);
        }
    }

    private void showCopilotMenu() {
        PopupMenu menu = new PopupMenu(this, orbView);
        menu.getMenu().add(0, 1, 0, bubbleExpanded ? "Fermer la bulle" : "Ouvrir la bulle");
        menu.getMenu().add(0, 2, 0, "Ouvrir Pégase");
        menu.getMenu().add(0, 3, 0,
                CopilotPrefs.isAlwaysOn(this) ? "Désactiver l'orbe" : "Activer l'orbe");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    toggleBubble(!bubbleExpanded);
                    return true;
                case 2:
                    PegaseInterfaceActivity.open(this);
                    return true;
                case 3:
                    boolean on = !CopilotPrefs.isAlwaysOn(this);
                    CopilotPrefs.setAlwaysOn(this, on);
                    if (!on) hide(this);
                    else Toast.makeText(this, "Orbe copilote activée", Toast.LENGTH_SHORT).show();
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
    }

    private WindowManager.LayoutParams buildLayoutParams() {
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        int w = currentMode == OverlayMode.COPILOT && bubbleExpanded
                ? dp(BUBBLE_W_DP) : orbSizePx();
        int h = currentMode == OverlayMode.COPILOT && bubbleExpanded
                ? dp(BUBBLE_H_DP) + orbSizePx() + dp(16) : orbSizePx();
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w, h, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    private int orbSizePx() {
        return currentMode == OverlayMode.COPILOT ? dp(COPILOT_ORB_PX) : VOICE_ORB_PX;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    private void removeOverlay() {
        if (wm != null && overlayRoot != null) {
            try { wm.removeView(overlayRoot); } catch (Exception ignored) {}
            overlayRoot = null;
            orbView = null;
            bubblePanel = null;
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Pégase copilote", NotificationManager.IMPORTANCE_MIN);
            ch.setDescription("Orbe flottante Pégase");
            ch.setSound(null, null);
            ch.enableVibration(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent open = currentMode == OverlayMode.COPILOT
                ? new Intent(this, PegaseInterfaceActivity.class)
                : new Intent(this, MainActivity.class)
                        .putExtra("resume_chat", true);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = currentMode == OverlayMode.COPILOT
                ? "Copilote actif — tap l'orbe pour discuter"
                : "Discussion en cours — tap l'orbe pour revenir";

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Pégase")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(tap)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build();
    }

    /** Orbe pendant discussion vocale (legacy). */
    public static void show(Context ctx) {
        show(ctx, OverlayMode.VOICE);
    }

    public static void showCopilot(Context ctx) {
        if (!CopilotPrefs.isAlwaysOn(ctx)) return;
        if (!android.provider.Settings.canDrawOverlays(ctx)) return;
        if (com.pegasuscorp.orbe.intentions.PegaseModeStore.isAutoDriveActive(ctx)) return;
        show(ctx, OverlayMode.COPILOT);
    }

    /** Orbe texte (bulle pop-up) visible hors de l'app, sans réglage copilote « toujours actif ». */
    public static void showTextOrb(Context ctx) {
        if (!android.provider.Settings.canDrawOverlays(ctx)) return;
        if (com.pegasuscorp.orbe.intentions.PegaseModeStore.isAutoDriveActive(ctx)) return;
        show(ctx, OverlayMode.COPILOT);
    }

    private static void show(Context ctx, OverlayMode mode) {
        if (NasaImagePreviewActivity.isShowing()) return;
        currentMode = mode;
        try {
            Intent i = new Intent(ctx, FloatingOrbService.class);
            i.putExtra("mode", mode == OverlayMode.COPILOT ? "copilot" : "voice");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception e) {
            android.util.Log.w("FloatingOrb", "Démarrage orbe flottante impossible", e);
        }
    }

    public static void hide(Context ctx) {
        if (!running) return;
        ctx.stopService(new Intent(ctx, FloatingOrbService.class));
    }

    public static boolean isRunning() {
        return running;
    }

    public static OverlayMode getMode() {
        return currentMode;
    }

    /** Bounds écran de la fenêtre overlay (orbe ± bulle), ou null si absente. */
    public static android.graphics.Rect getOverlayScreenBounds() {
        FloatingOrbService s = instance;
        if (s == null || s.overlayRoot == null) return null;
        int w = s.overlayRoot.getWidth();
        int h = s.overlayRoot.getHeight();
        if (w <= 0 || h <= 0) return null;
        int[] loc = new int[2];
        s.overlayRoot.getLocationOnScreen(loc);
        return new android.graphics.Rect(loc[0], loc[1], loc[0] + w, loc[1] + h);
    }

    public static boolean containsScreenPoint(float x, float y) {
        android.graphics.Rect r = getOverlayScreenBounds();
        return r != null && r.contains(Math.round(x), Math.round(y));
    }

    /**
     * Pendant un geste a11y : la bulle ne doit pas absorber le tap.
     * {@code dispatchGesture} est async — appeler {@code false} dans le callback / timeout.
     */
    public static void setTouchPassthrough(boolean passthrough) {
        FloatingOrbService s = instance;
        if (s == null || s.layoutParams == null || s.wm == null || s.overlayRoot == null) {
            return;
        }
        Runnable apply = () -> {
            if (s.layoutParams == null || s.wm == null || s.overlayRoot == null) return;
            if (passthrough) {
                s.layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
                try {
                    s.wm.updateViewLayout(s.overlayRoot, s.layoutParams);
                } catch (Exception ignored) {}
            } else {
                s.updateWindowFocus();
            }
        };
        runOnMain(apply);
    }

    /**
     * Si le tap tombe dans la bulle : la replie (orbe seule) + passthrough.
     * FLAG_NOT_TOUCHABLE seul ne suffit pas sur certains OEM (geste absorbé quand même).
     * @return true si évacuation faite (attendre 1–2 frames avant dispatchGesture)
     */
    public static boolean evacuateForScreenTap(float x, float y) {
        FloatingOrbService s = instance;
        if (s == null) {
            setTouchPassthrough(true);
            return false;
        }
        // Toujours passthrough avant geste. Collapse synchrone si déjà sur le main
        // (sinon le caller doit différer dispatchGesture — voir tapScreen).
        boolean[] evacuated = {false};
        Runnable apply = () -> {
            if (s.overlayRoot == null || s.layoutParams == null) {
                setTouchPassthrough(true);
                return;
            }
            boolean hit = containsScreenPoint(x, y);
            if (hit && s.bubbleExpanded) {
                s.gestureCollapsedBubble = true;
                s.bubbleExpanded = false;
                s.hideBubble();
                android.util.Log.i("FloatingOrb",
                        "evacuateForScreenTap collapsed bubble for tap "
                                + Math.round(x) + "," + Math.round(y));
                evacuated[0] = true;
            }
            setTouchPassthrough(true);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply.run();
        } else {
            new Handler(Looper.getMainLooper()).post(apply);
        }
        return evacuated[0];
    }

    /** Remet la bulle après un geste (si on l'avait repliée). */
    public static void restoreAfterScreenGesture() {
        FloatingOrbService s = instance;
        if (s == null) {
            setTouchPassthrough(false);
            return;
        }
        runOnMain(() -> {
            setTouchPassthrough(false);
            if (s.gestureCollapsedBubble) {
                s.gestureCollapsedBubble = false;
                if (currentMode == OverlayMode.COPILOT) {
                    s.bubbleExpanded = true;
                    CopilotPrefs.setBubbleOpen(s, true);
                    s.showBubble();
                    android.util.Log.i("FloatingOrb", "restoreAfterScreenGesture reopened bubble");
                }
            }
        });
    }

    private static void runOnMain(Runnable r) {
        if (r == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            new Handler(Looper.getMainLooper()).post(r);
        }
    }

    /**
     * Petite orbe vivante : respiration, halo, étincelle en orbite ;
     * accélère quand Pégase réfléchit ({@link #setActive}).
     */
    private static class MiniOrbView extends View {

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sparkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private final List<ValueAnimator> animators = new ArrayList<>();

        private boolean discreet;
        private boolean active;
        private boolean micListening;
        private float breath;
        private float haloPhase;
        private float orbitAngle;
        private float thinkAngle;

        MiniOrbView(Context ctx, boolean discreet) {
            super(ctx);
            this.discreet = discreet;
            setBackgroundColor(Color.TRANSPARENT);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            haloPaint.setStyle(Paint.Style.STROKE);
            haloPaint.setColor(Color.parseColor("#35D0DD"));
            sparkPaint.setColor(Color.parseColor("#D0FFFE"));
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            arcPaint.setColor(Color.parseColor("#B8FBF6"));
        }

        void setDiscreet(boolean discreet) {
            if (this.discreet == discreet) return;
            this.discreet = discreet;
            rebuildStaticPaints();
            if (isAttachedToWindow()) startLife();
            invalidate();
        }

        void setActive(boolean active) {
            if (this.active == active) return;
            this.active = active;
            // couleur de l'orbe : vert cristal pendant la réflexion
            rebuildStaticPaints();
            invalidate();
        }

        void setMicListening(boolean listening) {
            if (micListening == listening) return;
            micListening = listening;
            invalidate();
        }

        void applyVisualPhase(PegaseVisualPhase phase) {
            PegaseVisualPhase p = phase != null ? phase : PegaseVisualPhase.IDLE;
            setMicListening(p.isListening());
            setActive(p.isThinking());
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startLife();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopLife();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            rebuildStaticPaints();
        }

        private void rebuildStaticPaints() {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = baseRadius(w, h);
            glowPaint.setColor(discreet ? Color.parseColor("#1835D0DD")
                    : Color.parseColor("#3035D0DD"));
            glowPaint.setMaskFilter(new android.graphics.BlurMaskFilter(
                    r * (discreet ? 0.22f : 0.38f),
                    android.graphics.BlurMaskFilter.Blur.NORMAL));
            updateOrbShader(w / 2f, h / 2f, r);
        }

        private float baseRadius(int w, int h) {
            // Laisse de la place pour halo + pulse sans clipper le coin.
            return Math.min(w, h) * (discreet ? 0.34f : 0.36f);
        }

        private void updateOrbShader(float cx, float cy, float r) {
            float lift = breath * (active ? 0.22f : 0.12f);
            int coreA = discreet ? (0x70 + (int) (lift * 0x50)) : (0xD0 + (int) (lift * 0x2F));
            int midA = discreet ? (0x48 + (int) (lift * 0x40)) : 0xFF;
            int edgeA = discreet ? (0x28 + (int) (lift * 0x28)) : 0xFF;
            // Cristal cyan au repos, vert cristal pendant la réflexion
            int core = active
                    ? Color.argb(Math.min(255, coreA), 0xD8, 0xFF, 0xE6)
                    : Color.argb(Math.min(255, coreA), 0xD0, 0xFF, 0xFE);
            int mid = active
                    ? Color.argb(Math.min(255, midA), 0x3D, 0xE0, 0x8C)
                    : Color.argb(Math.min(255, midA), 0x35, 0xD0, 0xDD);
            int edge = active
                    ? Color.argb(Math.min(255, edgeA), 0x0B, 0x7A, 0x4A)
                    : Color.argb(Math.min(255, edgeA), 0x0B, 0x7D, 0x8F);
            paint.setShader(new RadialGradient(cx, cy, Math.max(1f, r),
                    new int[]{core, mid, edge},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        }

        private void startLife() {
            stopLife();

            ValueAnimator breathAnim = ValueAnimator.ofFloat(0f, 1f);
            breathAnim.setDuration(discreet ? 3200 : 2600);
            breathAnim.setRepeatMode(ValueAnimator.REVERSE);
            breathAnim.setRepeatCount(ValueAnimator.INFINITE);
            breathAnim.setInterpolator(new AccelerateDecelerateInterpolator());
            breathAnim.addUpdateListener(v -> {
                breath = (float) v.getAnimatedValue();
                postInvalidateOnAnimation();
            });
            breathAnim.start();
            animators.add(breathAnim);

            ValueAnimator halo = ValueAnimator.ofFloat(0f, 1f);
            halo.setDuration(discreet ? 2800 : 2200);
            halo.setRepeatCount(ValueAnimator.INFINITE);
            halo.setInterpolator(new LinearInterpolator());
            halo.addUpdateListener(v -> {
                haloPhase = (float) v.getAnimatedValue();
                postInvalidateOnAnimation();
            });
            halo.start();
            animators.add(halo);

            ValueAnimator orbit = ValueAnimator.ofFloat(0f, 360f);
            orbit.setDuration(discreet ? 5600 : 4200);
            orbit.setRepeatCount(ValueAnimator.INFINITE);
            orbit.setInterpolator(new LinearInterpolator());
            orbit.addUpdateListener(v -> {
                orbitAngle = (float) v.getAnimatedValue();
                if (active) {
                    thinkAngle = (thinkAngle + 4.5f) % 360f;
                }
                postInvalidateOnAnimation();
            });
            orbit.start();
            animators.add(orbit);
        }

        private void stopLife() {
            for (ValueAnimator a : animators) {
                a.cancel();
            }
            animators.clear();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w / 2f;
            float cy = h / 2f;
            float base = baseRadius(w, h);
            float pulseAmp = active ? 0.11f
                    : (micListening ? 0.095f : (discreet ? 0.055f : 0.08f));
            float r = base * (1f + breath * pulseAmp);

            // Halo respirant / onde qui s'étend
            float wave = haloPhase;
            float haloR = base * (1.15f + wave * (discreet ? 0.35f : 0.55f));
            int haloAlpha = (int) ((1f - wave) * (discreet ? 70 : 110)
                    * (active ? 1.35f : 1f));
            if (haloAlpha > 4) {
                haloPaint.setAlpha(Math.min(255, haloAlpha));
                haloPaint.setStrokeWidth(base * (discreet ? 0.06f : 0.08f)
                        * (1f + breath * 0.4f));
                c.drawCircle(cx, cy, haloR, haloPaint);
            }
            // Second halo décalé (plus discret)
            float wave2 = (haloPhase + 0.45f) % 1f;
            float haloR2 = base * (1.05f + wave2 * (discreet ? 0.28f : 0.42f));
            int haloAlpha2 = (int) ((1f - wave2) * (discreet ? 40 : 70));
            if (haloAlpha2 > 4) {
                haloPaint.setAlpha(haloAlpha2);
                haloPaint.setStrokeWidth(base * 0.045f);
                c.drawCircle(cx, cy, haloR2, haloPaint);
            }

            // Glow doux (voix) + léger en copilote
            glowPaint.setAlpha(discreet
                    ? (28 + (int) (breath * 22) + (active ? 18 : 0))
                    : (48 + (int) (breath * 36)));
            c.drawCircle(cx, cy, r * (discreet ? 1.18f : 1.32f), glowPaint);

            updateOrbShader(cx, cy, r);
            c.drawCircle(cx, cy, r, paint);

            // Étincelle en orbite — présence vivante
            float orbitR = base * (discreet ? 0.92f : 1.05f);
            double rad = Math.toRadians(orbitAngle);
            float sx = cx + (float) Math.cos(rad) * orbitR;
            float sy = cy + (float) Math.sin(rad) * orbitR * 0.72f;
            float sparkR = base * (discreet ? 0.09f : 0.11f)
                    * (0.75f + breath * 0.45f);
            sparkPaint.setAlpha(discreet ? 160 : 210);
            c.drawCircle(sx, sy, sparkR, sparkPaint);
            sparkPaint.setAlpha(discreet ? 70 : 100);
            c.drawCircle(sx, sy, sparkR * 1.8f, sparkPaint);

            // Arc « réflexion » quand actif
            if (active) {
                float ar = r * 1.22f;
                arcRect.set(cx - ar, cy - ar, cx + ar, cy + ar);
                arcPaint.setStrokeWidth(base * 0.07f);
                arcPaint.setAlpha(190);
                c.drawArc(arcRect, thinkAngle, 100f, false, arcPaint);
                arcPaint.setAlpha(70);
                c.drawArc(arcRect, thinkAngle + 180f, 50f, false, arcPaint);
            }

        }
    }

    private static class DragAndTapListener implements View.OnTouchListener {

        private final WindowManager wm;
        private final WindowManager.LayoutParams params;
        private final View root;
        private final java.util.function.IntSupplier orbSizePx;
        private final Runnable onTap;
        private final Runnable onLongPress;
        private final java.util.function.BiConsumer<Integer, Integer> onSettled;

        private float startX, startY;
        private int startParamX, startParamY;
        private boolean dragged;
        private long downTime;

        DragAndTapListener(WindowManager wm, WindowManager.LayoutParams p, View root,
                           java.util.function.IntSupplier orbSizePx,
                           Runnable onTap, Runnable onLongPress,
                           java.util.function.BiConsumer<Integer, Integer> onSettled) {
            this.wm = wm;
            this.params = p;
            this.root = root;
            this.orbSizePx = orbSizePx;
            this.onTap = onTap;
            this.onLongPress = onLongPress;
            this.onSettled = onSettled;
        }

        private void clampPosition() {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            // Clamp sur la taille de l'orbe (pas la fenêtre entière) → orbe libre sur tout l'écran
            int clamp = Math.max(1, orbSizePx.getAsInt());
            int maxX = Math.max(0, dm.widthPixels - clamp);
            int maxY = Math.max(0, dm.heightPixels - clamp);
            params.x = Math.max(0, Math.min(params.x, maxX));
            params.y = Math.max(0, Math.min(params.y, maxY));
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    startX = e.getRawX();
                    startY = e.getRawY();
                    startParamX = params.x;
                    startParamY = params.y;
                    dragged = false;
                    downTime = System.currentTimeMillis();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - startX, dy = e.getRawY() - startY;
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) dragged = true;
                    if (dragged) {
                        params.x = startParamX + (int) dx;
                        params.y = startParamY + (int) dy;
                        clampPosition();
                        wm.updateViewLayout(root, params);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    clampPosition();
                    wm.updateViewLayout(root, params);
                    if (onSettled != null) {
                        onSettled.accept(params.x, params.y);
                    } else {
                        CopilotPrefs.setOrbPosition(v.getContext(), params.x, params.y);
                    }
                    long elapsed = System.currentTimeMillis() - downTime;
                    if (!dragged) {
                        if (elapsed > 500 && onLongPress != null) onLongPress.run();
                        else onTap.run();
                    }
                    return true;
            }
            return false;
        }
    }
}
