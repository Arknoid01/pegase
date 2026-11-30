package com.pegasuscorp.orbe.chat;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Orbe n'invente pas sa journée : sans qu'il parle du moment, de sa journée ou de sa fatigue,
 * les phrases qui affirment quelque chose dessus partent (« Tu as l'air pressé aujourd'hui ! »,
 * « …faire la sieste comme toi ce matin », « hier c'était un mélange de… » : Qwen, banc réel
 * 2026-11-30). Une vraie question (« Tu as une journée chargée ? ») reste. Classe pure.
 */
public final class Journee {

    private Journee() {}

    /** Il parle du moment, de sa journée, de sa forme. */
    static final Pattern PARLE = Pattern.compile(
            "(?<!\\p{L})(heures?|tard|tôt|nuit|minuit|dormir|dors|dodo|coucher|couche|réveil|réveillé|insomnie|"
                    + "sommeil|fatigué|fatiguée|crevé|crevée|épuisé|épuisée|matin|soir|journée|aujourd'hui|hier|"
                    + "semaine|week-end|weekend|boulot|taf|travail|bossé|travaillé|stress|stressé|pressé|sieste)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Phrase d'Orbe qui affirme quelque chose sur sa journée ou son état. */
    static final Pattern INVENTE = Pattern.compile(
            "(?<!\\p{L})(ce matin|aujourd'hui|hier|cette nuit|ce soir|ta journée|grosse journée|journée chargée|"
                    + "sieste|tu as l'air|t'as l'air|tu sembles|un petit air|comme toi)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern PHRASE = Pattern.compile("[^.!?…\\n]*(?:[.!?…]+\\s*|\\n|$)");

    /** Il en a parlé dans ce message ou les deux d'avant. */
    public static boolean enParle(String message, List<String> messagesAvant) {
        if (message != null && PARLE.matcher(message).find()) return true;
        if (messagesAvant != null) {
            for (int i = Math.max(0, messagesAvant.size() - 2); i < messagesAvant.size(); i++) {
                String m = messagesAvant.get(i);
                if (m != null && PARLE.matcher(m).find()) return true;
            }
        }
        return false;
    }

    /** Retire les phrases inventées sur sa journée ; garde la réponse si tout partirait. */
    public static String sansJourneeInventee(String out, String message, List<String> messagesAvant) {
        if (out == null || out.isEmpty() || enParle(message, messagesAvant)) return out;
        StringBuilder sb = new StringBuilder();
        boolean retire = false;
        Matcher m = PHRASE.matcher(out);
        while (m.find()) {
            String ph = m.group();
            if (ph.isEmpty()) continue;
            String t = ph.trim();
            boolean question = t.endsWith("?");
            Matcher inv = INVENTE.matcher(t);
            boolean invente = inv.find() && (!question || t.toLowerCase(java.util.Locale.FRENCH).contains("comme toi"));
            if (invente) { retire = true; continue; }
            sb.append(ph);
        }
        String r = sb.toString().trim();
        if (!retire || r.isEmpty()) return out;
        return Character.toUpperCase(r.charAt(0)) + r.substring(1);
    }
}
