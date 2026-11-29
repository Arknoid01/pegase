package com.pegasuscorp.orbe.tools.knowledge;

import com.pegasuscorp.orbe.tools.ToolResult;

import android.content.Context;

import com.pegasuscorp.orbe.chat.ChatBackend;
import com.pegasuscorp.orbe.chat.ChatBackendFactory;

import java.util.ArrayList;

/** Traduction/résumé français du texte NASA APOD (anglais). */
public final class NasaReplyHelper {

    public interface TranslateCallback {
        void onTranslated(String french);
        void onError(String error);
    }

    private NasaReplyHelper() {}

    public static String extractImageUrl(String reply) {
        ToolResult result = ToolResult.fromWire(reply);
        return result.kind == ToolResult.Kind.IMAGE_URL && result.imageUrl != null
                ? result.imageUrl : "";
    }

    public static String extractEnglishText(String reply) {
        return ToolResult.fromWire(reply).text;
    }

    /** Consigne de traduction (tâche de fond, sans personnalité ni historique). */
    static String frenchPrompt(String title, String explanation) {
        return "Traduis en français et résume en 2 à 3 phrases simples, à l'oral, la description "
                + "de la photo astronomique du jour de la NASA ci-dessous. Commence par le titre "
                + "traduit suivi de deux-points. Réponds UNIQUEMENT en français, sans ajouter de "
                + "fait ni de question.\n\nTitre : " + title + "\nExplication : " + explanation;
    }

    /**
     * Description française (bloquant, hors thread UI), ou null si la traduction échoue ou
     * reste en anglais. Passe par le modèle de l'appli en mode brut (historique vide).
     */
    public static String toFrenchBlocking(Context ctx, String title, String explanation, long timeoutMs) {
        if (explanation == null || explanation.trim().isEmpty()) return null;
        final String[] out = {null};
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        try {
            ChatBackendFactory.create(ctx).send(new ArrayList<>(), frenchPrompt(title, explanation),
                    new ChatBackend.OnReply() {
                        @Override public void onReply(String reply) { out[0] = reply; done.countDown(); }
                        @Override public void onError(String error) { done.countDown(); }
                    });
            if (!done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return null;
        } catch (Exception e) {
            return null;
        }
        String fr = out[0] == null ? "" : out[0].trim();
        return fr.isEmpty() || looksEnglish(fr) ? null : fr;
    }

    /** Beaucoup de mots-outils anglais : la traduction n'a pas eu lieu. */
    static boolean looksEnglish(String text) {
        String t = " " + text.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z' ]", " ") + " ";
        int en = 0, fr = 0;
        for (String w : new String[]{" the ", " and ", " of ", " is ", " this ", " with ", " from "}) {
            if (t.contains(w)) en++;
        }
        for (String w : new String[]{" le ", " la ", " les ", " et ", " de ", " des ", " est ", " une "}) {
            if (t.contains(w)) fr++;
        }
        return en >= 3 && en > fr;
    }

    public static void translate(Context ctx, String englishText, TranslateCallback cb) {
        if (englishText == null || englishText.isEmpty()) {
            cb.onError("Description NASA vide.");
            return;
        }
        ChatBackendFactory.create(ctx).send(new ArrayList<>(), englishText,
                new ChatBackend.OnReply() {
                    @Override
                    public void onReply(String translated) {
                        cb.onTranslated(translated);
                    }

                    @Override
                    public void onError(String error) {
                        cb.onError(error);
                    }
                });
    }
}
