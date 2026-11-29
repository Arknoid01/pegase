package com.pegasuscorp.orbe.tools.knowledge;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Photo astronomique du jour (APOD). Depuis la migration de l'APOD vers science.nasa.gov
 * (constaté le 2026-11-29), l'API api.nasa.gov renvoie le bon texte mais le titre
 * « NASA Science » et le LOGO de la NASA comme image, quelle que soit la date, ou une
 * erreur 500. Dans ces cas, on lit la page https://science.nasa.gov/apod/ elle-même.
 */
public final class ApodClient {

    public static final class Apod {
        public String title = "";
        public String explanation = "";
        /** Image à afficher (taille mobile) ; vide si vidéo sans vignette. */
        public String imageUrl = "";
        public String mediaType = "image";
    }

    static final String PAGE_URL = "https://science.nasa.gov/apod/";
    private static final int TIMEOUT_MS = 8000;

    private ApodClient() {}

    /** API d'abord, page APOD en secours. Lève une exception si aucune source ne répond. */
    public static Apod fetch(String apiKey) throws Exception {
        Apod api = null;
        try {
            api = fromApi(get("https://api.nasa.gov/planetary/apod?api_key="
                    + (apiKey == null || apiKey.isEmpty() ? "DEMO_KEY" : apiKey)));
        } catch (Exception ignored) {
            // 500 / réseau : on tente la page
        }
        if (api != null && !looksBroken(api)) return api;
        try {
            Apod page = parsePage(get(PAGE_URL));
            if (page != null) {
                if (page.explanation.isEmpty() && api != null) page.explanation = api.explanation;
                return page;
            }
        } catch (Exception e) {
            if (api == null) throw e;
        }
        if (api == null) throw new IllegalStateException("APOD indisponible");
        // Page illisible : texte de l'API, sans le logo pris pour une photo.
        if (isLogo(api.imageUrl)) api.imageUrl = "";
        if ("NASA Science".equalsIgnoreCase(api.title)) api.title = "";
        return api;
    }

    static Apod fromApi(String json) throws Exception {
        JSONObject res = new JSONObject(json);
        if (res.has("code") && res.optInt("code") >= 400) throw new IllegalStateException("API " + res.optInt("code"));
        Apod a = new Apod();
        a.title = res.optString("title", "");
        a.explanation = res.optString("explanation", "");
        a.mediaType = res.optString("media_type", "image");
        String url = res.optString("url", "");
        String thumb = res.optString("thumbnail_url", "");
        a.imageUrl = "video".equals(a.mediaType) ? thumb : url;
        if (a.imageUrl.startsWith("http://")) a.imageUrl = "https://" + a.imageUrl.substring(7);
        return a;
    }

    /** Réponse de l'API abîmée par la migration : logo à la place de la photo, titre générique. */
    static boolean looksBroken(Apod a) {
        return isLogo(a.imageUrl) || "NASA Science".equalsIgnoreCase(a.title.trim())
                || a.title.trim().isEmpty();
    }

    static boolean isLogo(String url) {
        return url != null && (url.contains("nasa-logo") || url.contains("/themes/nasa-child/"));
    }

    private static final Pattern IMG = Pattern.compile(
            "https://assets\\.science\\.nasa\\.gov/dynamicimage/assets/science/cds/apod/[^\"\\s?]+\\.(?:jpe?g|png|gif|webp)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern H2 = Pattern.compile("<h2[^>]*>(.*?)</h2>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern YOUTUBE = Pattern.compile(
            "<iframe[^>]+src=\"(https://www\\.youtube(?:-nocookie)?\\.com/embed/[^\"?]+)", Pattern.CASE_INSENSITIVE);

    /** Lit la page APOD : titre (h2 avant « Explanation »), image, explication. */
    static Apod parsePage(String html) {
        if (html == null) return null;
        int ex = html.indexOf("Explanation:");
        if (ex < 0) return null;
        Apod a = new Apod();
        String before = html.substring(Math.max(0, ex - 20000), ex);
        Matcher h = H2.matcher(before);
        while (h.find()) {
            String t = clean(h.group(1));
            if (!t.isEmpty()) a.title = t;
        }
        Matcher img = IMG.matcher(before);
        String last = "";
        while (img.find()) last = img.group();
        if (!last.isEmpty()) {
            a.imageUrl = last + "?w=1280&fit=clip";   // taille mobile (l'original fait souvent 2000 px+)
        } else {
            Matcher yt = YOUTUBE.matcher(before);
            if (yt.find()) {
                a.mediaType = "video";
                String id = yt.group(1).substring(yt.group(1).lastIndexOf('/') + 1);
                a.imageUrl = "https://img.youtube.com/vi/" + id + "/hqdefault.jpg";
            }
        }
        int end = html.indexOf("</p>", ex);
        String body = html.substring(ex + "Explanation:".length(), end > ex ? end : Math.min(html.length(), ex + 4000));
        int tomorrow = body.indexOf("Tomorrow's picture");
        if (tomorrow > 0) body = body.substring(0, tomorrow);
        a.explanation = clean(body);
        if (a.title.isEmpty() && a.imageUrl.isEmpty()) return null;
        return a;
    }

    private static String clean(String s) {
        String t = s.replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&#039;", "'")
                .replace("&#8217;", "’").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">");
        return t.replaceAll("\\s+", " ").replaceAll(" ([.,;:!?)])", "$1").trim();
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Orbe");
        int code = c.getResponseCode();
        if (code >= 400) throw new IllegalStateException("HTTP " + code);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }
}
