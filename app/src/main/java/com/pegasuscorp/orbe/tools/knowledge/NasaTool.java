package com.pegasuscorp.orbe.tools.knowledge;

import com.pegasuscorp.orbe.tools.ToolTag;

import com.pegasuscorp.orbe.tools.ToolResult;

import com.pegasuscorp.orbe.tools.Tool;
import com.pegasuscorp.orbe.tools.ToolCallback;

import android.content.Context;
import com.pegasuscorp.orbe.chat.ApiKeyStore;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Informations spatiales via l'API de la NASA.
 * Supporte principalement l'APOD (Astronomy Picture of the Day).
 */
public final class NasaTool implements Tool {

    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Override public String id() { return "nasa"; }

    @Override public ToolTag tag() { return ToolTag.NASA; }

    @Override
    public String description() {
        return "nasa() — Image astronomique du jour NASA (APOD) + explication.";
    }

    @Override
    public void execute(Context ctx, JSONObject params, ToolCallback cb) {
        String key = ApiKeyStore.getNasaApiKey(ctx);
        if (key.isEmpty()) {
            key = "DEMO_KEY"; // La NASA autorise une démo limitée
        }

        final String finalKey = key;
        io.execute(() -> {
            try {
                // API d'abord, page science.nasa.gov/apod/ en secours (API cassée depuis la
                // migration : logo à la place de la photo, titre « NASA Science », erreurs 500).
                ApodClient.Apod apod = ApodClient.fetch(finalKey);
                String title = apod.title.isEmpty() ? "Photo astronomique du jour" : apod.title;
                String explanation = apod.explanation;
                // Tronque l'explication pour ne pas saturer le contexte
                if (explanation.length() > 800) explanation = explanation.substring(0, 800);
                String displayUrl = apod.imageUrl;

                // Description en français dès l'outil : la discussion écrite n'affichait que
                // « Voici la photo NASA du jour » et le brief recopiait l'anglais (2026-11-29).
                String french = NasaReplyHelper.toFrenchBlocking(ctx, title, explanation, 60_000);
                String summary = french != null ? french
                        : "NASA APOD du jour (traduis et résume en 2-3 phrases en français oral) :\n"
                        + "Titre : " + title + "\n"
                        + "Explication : " + explanation;

                if (!displayUrl.isEmpty()) {
                    cb.onSuccess(ToolResult.imageUrl(summary, displayUrl));
                } else {
                    cb.onSuccess(ToolResult.text(summary));
                }

            } catch (Exception e) {
                cb.onError("La NASA ne répond pas pour l'instant (" + e.getMessage() + ").");
            }
        });
    }
}
