package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Normalizer;

import org.json.JSONObject;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deux gardes du fil, par le code, pour les deux modèles :
 * <ul>
 *   <li><b>reproche</b> (« encore une réponse à côté de la plaque 🙄 ») : Qwen se défendait
 *       (« tu me prends à partie ? ») au lieu de s'excuser (banc 2026-11-29) ;</li>
 *   <li><b>fausse prémisse</b> (« mon téléphone c'est un iPhone 15 Pro ») alors que la fiche dit
 *       autre chose : aucun des deux modèles ne le relevait.</li>
 * </ul>
 */
public final class Premisses {

    private Premisses() {}

    static final Pattern REPROCHE = Pattern.compile(
            "(a cote de la plaque|hors sujet|hors-sujet|t'as rien compris|tu n'as rien compris|tu as rien compris"
                    + "|ca n'a rien a voir|ca a rien a voir|tu reponds a cote|tu reponds n'importe quoi"
                    + "|c'est pas ce que je (t'ai |)demande|ce n'est pas ce que je (t'ai |)demande"
                    + "|tu m'ecoutes (pas|meme pas)|tu ne m'ecoutes pas|tu lis ce que j'ecris"
                    + "|n'importe quoi ta reponse|encore une reponse (a cote|nulle|bidon|qui))");

    /** Il reproche la réponse précédente. */
    public static boolean reproche(String user) {
        return user != null && REPROCHE.matcher(fold(user)).find();
    }

    public static String ligneReproche() {
        return ligneReproche(null);
    }

    /**
     * Consigne au modèle : l'excuse est écrite par le CODE ({@link #avecExcuse}), le modèle ne
     * fait que répondre enfin au message d'avant. (Banc 2026-11-29 : l'E2B s'excusait mal,
     * « ma réponse a manqué de finesse, je vais rectifier ça », sans jamais répondre.)
     */
    public static String ligneReproche(String precedent) {
        String p = precedent == null ? "" : precedent.trim();
        if (p.length() > 160) p = p.substring(0, 157).trim() + "…";
        return "[Ta réponse précédente était à côté ; tu t'es DÉJÀ excusé, ne t'excuse pas et ne te "
                + "justifie pas. Ne répète pas ta réponse précédente. "
                + (p.isEmpty() ? "Réponds simplement à ce qu'il dit maintenant."
                        : "Réponds enfin vraiment à son message d'avant : « " + p + " » (ou à ce qu'il "
                                + "précise maintenant s'il précise quelque chose).")
                + " En 1 à 2 phrases, avec ton ton habituel.]\n";
    }

    /** Excuses écrites par le code : courtes, sans justification. */
    static final String[] EXCUSES = {
            "Oups, désolé, j'ai répondu à côté 😅",
            "Pardon, j'étais complètement à côté de la plaque.",
            "Aïe, désolé, je n'avais pas bien compris.",
            "Oups, j'ai raté le coche, désolé.",
    };

    /** Phrases d'excuse ou de justification que le modèle écrit quand même. */
    static final Pattern EXCUSE_MODELE = Pattern.compile(
            "(?<![a-z])(desolee?|pardon|oups|excuse|excuses|a cote de la plaque|repondu a cote|a cote du sujet"
                    + "|mal compris|pas compris|pas bien compris|j'ai rate|tu as raison|t'as raison"
                    + "|manque de finesse|manque de precision|je vais rectifier|je rectifie|je corrige"
                    + "|je me suis trompe|mea culpa|mauvaise reponse|ma reponse (a|n'a|etait|n'etait)"
                    + "|je reprends|reprenons|recommencons|on recommence)(?![a-z])");

    private static final Pattern PHRASE = Pattern.compile("[^.!?…\\n]*(?:[.!?…]+\\s*|\\n|$)");

    /** Retire les phrases d'excuse ou de justification du modèle (garde le reste). */
    public static String sansExcuse(String out) {
        if (out == null) return "";
        StringBuilder kept = new StringBuilder();
        Matcher m = PHRASE.matcher(out);
        while (m.find()) {
            String ph = m.group();
            if (!ph.trim().isEmpty() && !EXCUSE_MODELE.matcher(fold(ph)).find()) kept.append(ph.trim()).append(' ');
            if (m.end() >= out.length()) break;
        }
        String s = kept.toString().trim().replaceFirst("^[,;:\\-–—\\s]+", "");
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** L'excuse du code devant la réponse du modèle (débarrassée de ses propres excuses). */
    public static String avecExcuse(String out, java.util.Random rnd) {
        String excuse = EXCUSES[rnd.nextInt(EXCUSES.length)];
        String rest = sansExcuse(out);
        if (rest.isEmpty()) rest = "Tu me redis ce que tu voulais ?";
        return excuse + " " + rest;
    }

    /** Objets dont la fiche « moi » donne la vraie valeur : clé de la fiche → mots du message. */
    private static final String[][] OBJETS = {
            {"telephone", "telephone|tel|portable|smartphone|phone|mobile"},
            {"ordinateur", "ordinateur|ordi|pc|laptop|portable pc"},
            {"voiture", "voiture|caisse|bagnole|auto"},
    };

    private static final Set<String> MOTS_VIDES = new HashSet<>(java.util.Arrays.asList(
            "un", "une", "le", "la", "les", "de", "du", "des", "mon", "ma", "c'est", "est", "vieux", "nouveau",
            "nouvelle", "petit", "petite", "gros", "grosse", "modele", "marque", "pro", "plus", "max", "mini"));

    /**
     * Ligne d'alerte si le message affirme « mon téléphone c'est un X » alors que la fiche dit
     * autre chose ; sinon null.
     */
    public static String faussePremisse(String user, JSONObject moi) {
        Premisse p = detecte(user, moi);
        return p == null ? null : p.ligne();
    }

    /** Fausse prémisse relevée : l'objet, la vraie valeur (fiche), ce qu'il a dit. */
    public static final class Premisse {
        public final String objet, vrai, dit;

        Premisse(String objet, String vrai, String dit) {
            this.objet = objet;
            this.vrai = vrai;
            this.dit = dit;
        }

        /**
         * Consigne au modèle : la remarque est écrite par le CODE ({@link #avecRemarque}).
         * (Banc 2026-11-29 : l'E2B ignorait la consigne « fais-le remarquer ».)
         */
        public String ligne() {
            return "[Tu as DÉJÀ fait remarquer que son " + libelle(objet) + " est " + vrai + ", pas « " + dit
                    + " » : ne le redis pas. Réponds à ce qu'il demande en partant du vrai appareil, "
                    + vrai + ", sans parler de « " + dit + " ».]\n";
        }

        /** La remarque écrite par le code. */
        public String remarque() {
            return "Tiens, je croyais que ton " + libelle(objet) + " était " + vrai + ", pas " + article(dit) + " ?";
        }
    }

    private static String article(String dit) {
        String d = dit.trim();
        if (d.isEmpty()) return d;
        // « iphone 15 pro » → « un iPhone 15 Pro » (casse des marques courantes, sinon majuscule initiale)
        String[] w = d.split(" ");
        StringBuilder sb = new StringBuilder("un");
        for (String x : w) {
            String y = x.equals("iphone") ? "iPhone" : x.equals("ipad") ? "iPad" : x.equals("macbook") ? "MacBook"
                    : x.matches("[a-z].*") ? Character.toUpperCase(x.charAt(0)) + x.substring(1) : x;
            sb.append(' ').append(y);
        }
        return sb.toString();
    }

    /** Phrases du modèle qui refont la remarque (« je te croyais sur… », « il me semblait… »). */
    static final Pattern REMARQUE_MODELE = Pattern.compile(
            "(?<![a-z])(je te croyais|je croyais que|il me semblait|tu n'as pas un|tu n'avais pas un"
                    + "|pas un iphone|tiens, ton|d'apres ce que je sais)(?![a-z])");

    /** La remarque du code devant la réponse du modèle (débarrassée de sa propre remarque). */
    public static String avecRemarque(String out, Premisse p) {
        if (p == null) return out;
        StringBuilder kept = new StringBuilder();
        String src = out == null ? "" : out;
        Matcher m = PHRASE.matcher(src);
        while (m.find()) {
            String ph = m.group();
            // Sa propre remarque, ou toute phrase qui reparle de l'objet faux (« iPhone ») : retirée.
            // (Banc PC 2026-11-29 : « tu as encore oublié qu'on t'a déjà signalé… i Phone 15 Pro ? »)
            if (!ph.trim().isEmpty() && !REMARQUE_MODELE.matcher(fold(ph)).find() && !citeObjetFaux(ph, p)) {
                kept.append(ph.trim()).append(' ');
            }
            if (m.end() >= src.length()) break;
        }
        String rest = kept.toString().trim();
        if (rest.isEmpty()) return p.remarque();
        return p.remarque() + " " + Character.toUpperCase(rest.charAt(0)) + rest.substring(1);
    }

    /** La phrase cite un mot de l'objet faux absent de la vraie valeur (« iphone » / « i phone »). */
    static boolean citeObjetFaux(String phrase, Premisse p) {
        String f = fold(phrase).replaceAll("\\bi\\s+phone\\b", "iphone");
        Set<String> vrais = motsCles(p.vrai);
        for (String w : motsCles(p.dit)) {
            if (vrais.contains(w) || w.length() < 3) continue;
            if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(w) + "(?![a-z0-9])").matcher(f).find()) return true;
        }
        return false;
    }

    /** La fausse prémisse du message d'après la fiche « moi », ou null. */
    public static Premisse detecte(String user, JSONObject moi) {
        if (user == null || moi == null) return null;
        String f = fold(user);
        for (String[] o : OBJETS) {
            String vrai = moi.optString(o[0], "");
            if (vrai.isEmpty()) continue;
            Matcher m = Pattern.compile("\\bmon (?:" + o[1] + ")(?: actuel)?,? (?:c'est|est|ce sera|sera) (?:un|une) "
                    + "([a-z0-9][a-z0-9 ()+-]{1,30}?)(?=[,.!?;]| et | qui | il | elle | mais |$)").matcher(f);
            if (!m.find()) continue;
            String dit = m.group(1).trim();
            if (dit.isEmpty() || dit.startsWith("qui ") || dit.matches("(chaud|lent|casse|neuf|vieux|nul|mort).*")) continue;
            Set<String> motsDit = motsCles(dit);
            Set<String> motsVrai = motsCles(vrai);
            if (motsDit.isEmpty()) continue;
            boolean commun = false;
            for (String w : motsDit) if (motsVrai.contains(w)) { commun = true; break; }
            if (commun) continue;
            return new Premisse(o[0], vrai, dit);
        }
        return null;
    }

    /**
     * La fiche sans « telephone » : Orbe tourne SUR le téléphone, il en connaît la marque
     * (banc 2026-11-29 : fiche du tél sans la clé → « iPhone 15 Pro » accepté). Copie, la
     * fiche d'origine n'est pas modifiée.
     */
    public static JSONObject avecAppareil(JSONObject moi, String fabricant, String modele) {
        JSONObject m = moi == null ? new JSONObject() : moi;
        if (!m.optString("telephone", "").isEmpty() || fabricant == null || fabricant.trim().isEmpty()
                || fabricant.equalsIgnoreCase("unknown")) return m;
        try {
            JSONObject copie = new JSONObject(m.toString());
            String f = fabricant.trim();
            f = f.substring(0, 1).toUpperCase(Locale.FRENCH) + f.substring(1);
            String mod = modele == null ? "" : modele.trim();
            String tel = mod.isEmpty() ? f : fold(mod).contains(fold(f)) ? mod : f + " (" + mod + ")";
            copie.put("telephone", "un " + tel);
            return copie;
        } catch (Exception e) {
            return m;
        }
    }

    private static String libelle(String cle) {
        return "telephone".equals(cle) ? "téléphone" : cle;
    }

    private static Set<String> motsCles(String s) {
        Set<String> out = new HashSet<>();
        for (String w : fold(s).split("[^a-z0-9]+")) {
            if (w.length() >= 2 && !MOTS_VIDES.contains(w) && !w.matches("\\d+")) out.add(w);
        }
        return out;
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
