package com.pegasuscorp.orbe.iface;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Pensées repliées des dernières réponses (mémoire de la session), retrouvées par le texte de la réponse. */
public final class ThoughtStore {

    public static final class Thought {
        public final String text;
        public final int seconds;

        Thought(String text, int seconds) {
            this.text = text;
            this.seconds = seconds;
        }
    }

    private static final int MAX = 60;
    private static final LinkedHashMap<String, Thought> MAP = new LinkedHashMap<>();

    private ThoughtStore() {}

    public static synchronized void put(String reply, String thought, int seconds) {
        if (reply == null || thought == null || thought.trim().isEmpty()) return;
        String k = reply.trim();
        if (k.isEmpty()) return;
        MAP.put(k, new Thought(thought.trim(), Math.max(1, seconds)));
        while (MAP.size() > MAX) {
            Iterator<String> it = MAP.keySet().iterator();
            it.next();
            it.remove();
        }
    }

    public static synchronized Thought find(String reply) {
        if (reply == null) return null;
        String k = reply.trim();
        if (k.isEmpty()) return null;
        Thought t = MAP.get(k);
        if (t != null) return t;
        // Réponse enregistrée un peu différente (nettoyage) : correspondance par préfixe.
        for (Map.Entry<String, Thought> e : MAP.entrySet()) {
            String r = e.getKey();
            if (r.length() > 20 && (k.startsWith(r) || r.startsWith(k))) return e.getValue();
        }
        return null;
    }
}
