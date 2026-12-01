package com.pegasuscorp.orbe.chat;

/**
 * Sépare la courte réflexion de Gemma (« <pensée>…</pensée> ») de sa réponse, en flux.
 * Garde-fous : pas de balise au début → tout est réponse ; balise jamais refermée ou pensée
 * trop longue → la balise est retirée et tout redevient réponse.
 */
public final class ThoughtSplit {

    public static final int MAX_THOUGHT_CHARS = 320;
    /** Qwen sur le PC : monologue intérieur plus riche (2 à 4 phrases). */
    public static final int MAX_THOUGHT_CHARS_PC = 700;
    private static final String[] OPEN = {"<pensée>", "<pensee>", "<Pensée>"};
    private static final String[] CLOSE = {"</pensée>", "</pensee>", "</Pensée>"};

    /** Reste de balise fermante ratée en fin de ligne (« > », « </pens », « </> »). */
    private static final java.util.regex.Pattern FERMETURE_RATEE =
            java.util.regex.Pattern.compile("\\s*(?:</?\\p{L}*>?|>)\\s*$");

    public final String thought;
    public final String answer;
    /** Vrai tant que la pensée est en cours d'écriture (réponse pas encore commencée). */
    public final boolean thinking;

    private ThoughtSplit(String thought, String answer, boolean thinking) {
        this.thought = thought;
        this.answer = answer;
        this.thinking = thinking;
    }

    /** @param fin vrai pour le texte final (plus rien n'arrivera). */
    public static ThoughtSplit of(String acc, boolean fin) {
        return of(acc, fin, MAX_THOUGHT_CHARS);
    }

    public static ThoughtSplit of(String acc, boolean fin, int maxThoughtChars) {
        String s = acc == null ? "" : acc;
        String t = s.replaceFirst("^\\s+", "");
        if (t.isEmpty()) return new ThoughtSplit("", "", !fin);
        int open = -1, openLen = 0;
        for (String o : OPEN) {
            if (t.startsWith(o)) { open = 0; openLen = o.length(); break; }
            if (!fin && o.startsWith(t)) return new ThoughtSplit("", "", true);   // « <pen » : on attend
        }
        if (open < 0) return new ThoughtSplit("", s.trim(), false);
        String rest = t.substring(openLen);
        int close = -1, closeLen = 0;
        for (String c : CLOSE) {
            int i = rest.indexOf(c);
            if (i >= 0 && (close < 0 || i < close)) { close = i; closeLen = c.length(); }
        }
        if (close < 0) {
            // Balise mal refermée puis retour à la ligne (banc 2026-12-01 : « …le ton complice ?>\n
            // Leclerc a un talent… ») : la 1re ligne est la pensée, la suite la réponse.
            int nl = rest.indexOf('\n');
            if (fin && nl > 0 && nl <= maxThoughtChars && !rest.substring(nl).trim().isEmpty()) {
                String pensee = FERMETURE_RATEE.matcher(rest.substring(0, nl)).replaceFirst("").trim();
                return new ThoughtSplit(pensee, rest.substring(nl).trim(), false);
            }
            if (fin || rest.length() > maxThoughtChars) {
                return new ThoughtSplit("", rest.trim(), false);   // jamais refermée : tout est réponse
            }
            // Fin de balise en cours d'arrivée (« </pen ») : on ne l'affiche pas.
            int lt = rest.lastIndexOf('<');
            String vis = lt >= 0 && rest.length() - lt < 10 ? rest.substring(0, lt) : rest;
            return new ThoughtSplit(vis.trim(), "", true);
        }
        String pensee = rest.substring(0, close).trim();
        String reponse = rest.substring(close + closeLen).trim();
        if (pensee.length() > maxThoughtChars) {
            return new ThoughtSplit("", (pensee + " " + reponse).trim(), false);
        }
        return new ThoughtSplit(pensee, reponse, false);
    }
}
