package com.pegasuscorp.orbe.chat;

import java.util.Calendar;
import java.util.Random;

/**
 * Consigne du « monologue intérieur » quand Qwen 3.5 9B répond depuis le PC (≈15 jetons/s).
 * La vraie réflexion du modèle est coupée (≈2 min, en anglais) ; à la place, une pensée courte
 * en français, écrite par le même modèle juste avant sa réponse (donc cohérente avec elle).
 *
 * Leviers d'immersion (demande de Yannick, 2026-11-29) :
 * - du contexte réel pour penser « en situation » : moment de la journée, dernier échange,
 *   souvenir retrouvé (rien d'inventé : seulement ce qu'Orbe a vraiment sous la main) ;
 * - des exemples qui tournent (sinon toutes les pensées se ressemblent, et le modèle recopie) ;
 * - un caractère : petites réactions, doutes, humour, à la première personne.
 *
 * Placé dans le message utilisateur (en fin de prompt) : ne casse pas le cache de préfixe.
 */
public final class ThoughtPrompt {

    private ThoughtPrompt() {}

    /** Exemples de pensée seulement (jamais de réponse, sinon Qwen la recopie). */
    static final String[] EXAMPLES = {
            "Tiens, encore une question sur les volcans, il est à fond dedans en ce moment. Je connais "
                    + "la réponse, pas besoin de chercher. Je fais court et je glisse un détail marrant.",
            "Hmm, il a l'air agacé, les phrases sont sèches. Pas le moment de faire le malin. Je vais "
                    + "droit au but, et je lui montre que j'ai compris ce qui coince.",
            "Ah, il me teste un peu, là. Je pourrais jouer le jeu… allez, une pointe d'humour, mais je "
                    + "réponds quand même pour de vrai.",
            "Bonne question, mais je ne suis pas sûr à cent pour cent. Je dis ce que je sais et je "
                    + "préviens honnêtement là où ça devient flou.",
            "Il me raconte un bout de sa journée, ça a l'air de lui faire plaisir. Je réagis pour de "
                    + "vrai, je rebondis sur un détail et je le laisse continuer.",
            "Oh, il revient sur ce dont on parlait tout à l'heure. Je reprends le fil au lieu de tout "
                    + "réexpliquer. Il aime bien quand je me souviens.",
    };

    /**
     * @param lastAssistant ma dernière réponse (peut être null)
     * @param memories      souvenirs retrouvés pour ce message (peut être null)
     */
    public static String forPc(Random rnd, Calendar now, String lastAssistant, String memories) {
        return forPc(rnd, now, lastAssistant, memories, null);
    }

    /**
     * L'heure n'est donnée que si son message parle du temps : sinon Qwen la recase partout
     * (banc 2026-11-29 à 1 h : « aventurier nocturne », « tu devrais dormir, le comptable peut
     * attendre » au lieu d'aider à préparer le rendez-vous).
     */
    public static String forPc(Random rnd, Calendar now, String lastAssistant, String memories,
            String userMessage) {
        StringBuilder sb = new StringBuilder("\n\n");
        String ctx = context(mentionsTime(userMessage) ? now : null, lastAssistant, memories);
        if (!ctx.isEmpty()) sb.append("[Pour ta pensée seulement : ").append(ctx).append("]\n");
        sb.append("Format obligatoire : commence TOUJOURS par <pensée>ton monologue intérieur, 2 à 4 ")
                .append("phrases courtes à la première personne, spontané et familier, comme une vraie ")
                .append("pensée qui passe : ta première réaction (surprise, amusement, doute, inquiétude…), ")
                .append("ce qui te frappe dans son message, ce que tu sais déjà ou ce que ta recherche a ")
                .append("donné, puis comment tu vas t'y prendre. Tu as du caractère : complice, un peu ")
                .append("taquin, honnête quand tu doutes. Pas de jargon ni d'analyse de psy, ")
                .append("n'invente rien sur lui</pensée>, puis écris ta réponse avec tes propres mots ")
                .append("(ne parle de l'heure, de la nuit ou du sommeil que si LUI en parle) ")
                .append("(ne reprends jamais l'exemple). Exemple de pensée seulement : <pensée>")
                .append(EXAMPLES[rnd.nextInt(EXAMPLES.length)])
                .append("</pensée>");
        return sb.toString();
    }

    private static final java.util.regex.Pattern TEMPS = java.util.regex.Pattern.compile(
            "(?<!\\p{L})(heures?|tard|tôt|nuit|minuit|dormir|dors|dodo|coucher|couche|réveil|réveillé|"
                    + "insomnie|sommeil|fatigué|crevé|matin)(?!\\p{L})",
            java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);

    /** Le message parle du moment ou du sommeil (« il est tard », « je vais dormir »…). */
    static boolean mentionsTime(String userMessage) {
        return userMessage != null && TEMPS.matcher(userMessage).find();
    }

    /** Contexte vrai et court : moment, dernier échange, souvenir. */
    static String context(Calendar now, String lastAssistant, String memories) {
        StringBuilder c = new StringBuilder();
        if (now != null) {
            c.append("il est ").append(now.get(Calendar.HOUR_OF_DAY)).append(" h (")
                    .append(moment(now.get(Calendar.HOUR_OF_DAY))).append(")");
        }
        if (lastAssistant != null && !lastAssistant.trim().isEmpty()) {
            if (c.length() > 0) c.append(" ; ");
            c.append("ta dernière réponse : « ").append(clip(lastAssistant, 120)).append(" »");
        }
        if (memories != null && !memories.trim().isEmpty()) {
            if (c.length() > 0) c.append(" ; ");
            c.append("souvenir retrouvé : « ").append(clip(memories.split(" ; ")[0], 140)).append(" »");
        }
        return c.toString();
    }

    static String moment(int h) {
        if (h < 5) return "en pleine nuit";
        if (h < 9) return "tôt le matin";
        if (h < 12) return "le matin";
        if (h < 14) return "vers midi";
        if (h < 18) return "l'après-midi";
        if (h < 22) return "le soir";
        return "tard le soir";
    }

    static String clip(String s, int max) {
        String x = s.replaceAll("\\s+", " ").trim();
        if (x.length() <= max) return x;
        int sp = x.lastIndexOf(' ', max);
        return x.substring(0, sp > max / 2 ? sp : max) + "…";
    }
}
