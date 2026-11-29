package com.pegasuscorp.orbe.chatbot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Déclencheur de la passe d'extraction du carnet ({@link FaitExtracteur#passe}) : écran éteint
 * ET en charge, au plus une passe par heure, arrêt immédiat si l'écran se rallume.
 * Même déclencheur que le ménage des SMS ({@code SmsAutoCleaner}), plus la condition « en charge »
 * (docs/plan-memoire-nothing.md, 1.3 ; décision proposée : en charge seulement).
 */
public final class CarnetWorker {

    private static final String TAG = "PegaseCarnet";
    static final long INTERVALLE_MS = 60L * 60 * 1000;
    static final long DELAI_MS = 2L * 60 * 1000;
    private static final String PREFS = "carnet_worker";
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile boolean registered = false;

    private CarnetWorker() {}

    /** À l'extinction de l'écran et au branchement du chargeur. */
    public static synchronized void register(Context ctx) {
        if (ctx == null || registered) return;
        Context app = ctx.getApplicationContext();
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    // Décalé : le ménage des SMS part aussi à l'extinction et occupe le modèle ~1 min.
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(() -> peutEtreLancer(app), DELAI_MS);
                }
            };
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_POWER_CONNECTED);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(r, f);
            }
            registered = true;
        } catch (Exception e) {
            Log.w(TAG, "écoute écran / chargeur impossible", e);
        }
    }

    static boolean ecranAllume(Context ctx) {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    static boolean enCharge(Context ctx) {
        Intent b = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return false;
        int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
                || b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    /** Lance une passe si les conditions sont réunies (fil à part). */
    public static void peutEtreLancer(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (ecranAllume(app) || !enCharge(app)) return;
        long last = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("derniere", 0);
        if (System.currentTimeMillis() - last < INTERVALLE_MS) return;
        Carnet c = CarnetStore.of(app).get();
        boolean jourAResumer = false;
        for (Carnet.Jour j : c.jours) if (j.resume.isEmpty() && !j.phrases.isEmpty()) { jourAResumer = true; break; }
        if (c.candidats.isEmpty() && !jourAResumer) return;
        lancer(app, false);
    }

    /**
     * @param force debug : sans condition d'écran ni de charge
     */
    public static void lancer(Context app, boolean force) {
        if (!RUNNING.compareAndSet(false, true)) {
            Log.i(TAG, "passe déjà en cours");
            return;
        }
        new Thread(() -> {
            try {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putLong("derniere", System.currentTimeMillis()).apply();
                long t0 = System.currentTimeMillis();
                org.json.JSONArray r = FaitExtracteur.passe(app, FaitExtracteur.MAX_PAR_PASSE,
                        force ? null : () -> ecranAllume(app));
                Log.i(TAG, "PASSE FIN " + r.length() + " phrase(s) en " + (System.currentTimeMillis() - t0) + " ms");
            } catch (Throwable t) {
                Log.w(TAG, "passe : " + t);
            } finally {
                RUNNING.set(false);
            }
        }, "carnet-passe").start();
    }
}
