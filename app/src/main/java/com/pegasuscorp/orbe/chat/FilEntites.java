package com.pegasuscorp.orbe.chat;

import com.pegasuscorp.orbe.chatbot.Fiches;
import com.pegasuscorp.orbe.chatbot.Normalizer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Entités actives du fil (docs/plan-memoire-nothing.md, 3.1) : les deux dernières entités des
 * fiches citées, par lui ou par Orbe, avec leur genre. Un message court sans entité qui contient
 * un pronom (« il l'a bien acceptée ») renvoie à l'entité active du bon genre : son nom est ajouté
 * à la CLÉ DE RECHERCHE seulement (banque, fiches, carnet), jamais au texte montré ni au modèle.
 */
public final class FilEntites {

    public static final int MAX_ACTIVES = 2;
    public static final int MAX_MOTS_RENVOI = 8;

    private final List<Fiches.Entite> actives = new ArrayList<>();

    public synchronized void reset() {
        actives.clear();
    }

    public synchronized List<Fiches.Entite> actives() {
        return new ArrayList<>(actives);
    }

    /** Entités citées dans {@code texte}, dans l'ordre du texte ; la dernière devient la plus récente. */
    public synchronized void noter(String texte, Fiches fiches) {
        if (texte == null || fiches == null) return;
        for (Fiches.Entite e : fiches.findInOrder(Normalizer.normalize(texte).key)) {
            for (int i = actives.size() - 1; i >= 0; i--) if (actives.get(i).id.equals(e.id)) actives.remove(i);
            actives.add(e);
            while (actives.size() > MAX_ACTIVES) actives.remove(0);
        }
    }

    private static final Pattern PRONOM = Pattern.compile(
            "(^|[^a-z])(il|elle|lui|la|le|l'|ses|son|sa|eux|elles|ils)([^a-z]|$)");
    private static final Pattern MASC = Pattern.compile("(^|[^a-z])(il|ils|le)([^a-z]|$)");
    private static final Pattern FEM = Pattern.compile("(^|[^a-z])(elle|elles|la)([^a-z]|$)");

    /**
     * L'entité à laquelle renvoie un message court sans entité, ou null.
     */
    public synchronized Fiches.Entite renvoi(String message, Fiches fiches) {
        if (message == null || actives.isEmpty()) return null;
        String f = fold(message);
        if (f.split("\\s+").length > MAX_MOTS_RENVOI) return null;
        if (fiches != null && !fiches.find(Normalizer.normalize(message).key).isEmpty()) return null;
        Matcher m = PRONOM.matcher(f);
        if (!m.find()) return null;
        // « il » / « le » → masculin ; « elle » / « la » → féminin ; sinon le plus récent.
        // Sujet d'abord : « il l'a acceptée » → « il » décide, pas « la ».
        String genre = "";
        Matcher mm = MASC.matcher(f), mf = FEM.matcher(f);
        int im = mm.find() ? mm.start(2) : Integer.MAX_VALUE;
        int iff = mf.find() ? mf.start(2) : Integer.MAX_VALUE;
        if (im < iff) genre = "m";
        else if (iff < im) genre = "f";
        for (int i = actives.size() - 1; i >= 0; i--) {
            Fiches.Entite e = actives.get(i);
            if (genre.isEmpty() || e.genre.isEmpty() || e.genre.equals(genre)) return e;
        }
        return null;
    }

    /** Clé de recherche : le message, plus le nom de l'entité de renvoi s'il y en a une. */
    public String cle(String message, Fiches fiches) {
        Fiches.Entite e = renvoi(message, fiches);
        return e == null ? message : message + " (" + e.nom + ")";
    }

    static String fold(String s) {
        return Normalizer.stripAccents(s.toLowerCase(Locale.FRENCH).replace('’', '\''));
    }
}
