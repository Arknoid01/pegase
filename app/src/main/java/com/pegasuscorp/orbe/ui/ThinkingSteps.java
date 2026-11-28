package com.pegasuscorp.orbe.ui;

/**
 * Étapes réelles de la réflexion (chatbot, web, souvenirs, modèle…) envoyées depuis le fil de
 * travail vers la ligne « réflexion » de la discussion. Un seul auditeur : la discussion visible.
 */
public final class ThinkingSteps {

    public interface Listener {
        void onStep(String step);

        /** Réflexion de Gemma en cours d'écriture (texte cumulé). */
        default void onLiveThought(String partial) {}

        /** Réflexion de Gemma terminée. */
        default void onLiveThoughtDone(String full) {}
    }

    private static volatile Listener listener;

    private ThinkingSteps() {}

    public static void setListener(Listener l) {
        listener = l;
    }

    public static void clearListener(Listener l) {
        if (listener == l) listener = null;
    }

    public static void live(String partial) {
        Listener l = listener;
        if (l != null && partial != null) l.onLiveThought(partial);
    }

    public static void liveDone(String full) {
        Listener l = listener;
        if (l != null && full != null && !full.trim().isEmpty()) l.onLiveThoughtDone(full.trim());
    }

    /** Depuis n'importe quel fil. */
    public static void post(String step) {
        Listener l = listener;
        if (l != null && step != null && !step.trim().isEmpty()) l.onStep(step.trim());
    }
}
