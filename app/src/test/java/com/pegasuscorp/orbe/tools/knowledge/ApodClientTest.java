package com.pegasuscorp.orbe.tools.knowledge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** APOD après la migration vers science.nasa.gov (API : logo + « NASA Science »). */
@RunWith(RobolectricTestRunner.class)
public class ApodClientTest {

    // Extrait réduit de https://science.nasa.gov/apod/ (structure du 2026-11-29).
    static final String PAGE = "<div><h2>Autre article</h2>"
            + "<figure><a href=\"x\"><img src=\"https://www.nasa.gov/wp-content/uploads/2026/03/suit-patch.jpg?w=150\">"
            + "<img srcset=\"https://assets.science.nasa.gov/dynamicimage/assets/science/cds/apod/apod/2026/november/a17anaglyph_f.jpg?w=2014&h=2048&fit=clip 1899w\" /></a></figure>"
            + "<h2 class=\"display-48\">Apollo 17 VIP Site Anaglyph</h2>"
            + "<p class=\"media-detail-hero__description\"> <strong>Explanation:</strong> Get out your "
            + "<a href=\"y\">red/blue glasses</a> and check out this stereo scene .<br><br>"
            + "<strong>Tomorrow's picture: </strong>dark cloud </p><table></table>";

    @Test
    public void litLaPage() {
        ApodClient.Apod a = ApodClient.parsePage(PAGE);
        assertEquals("Apollo 17 VIP Site Anaglyph", a.title);
        assertEquals("https://assets.science.nasa.gov/dynamicimage/assets/science/cds/apod/apod/2026/november/a17anaglyph_f.jpg?w=1280&fit=clip",
                a.imageUrl);
        assertEquals("Get out your red/blue glasses and check out this stereo scene.", a.explanation);
    }

    @Test
    public void reconnaitLaReponseAbimeeDeLApi() throws Exception {
        ApodClient.Apod casse = ApodClient.fromApi("{\"title\":\"NASA Science\",\"media_type\":\"image\","
                + "\"url\":\"https://science.nasa.gov/wp-content/themes/nasa-child/assets/images/nasa-logo@2x.png\","
                + "\"explanation\":\"Get out your red/blue glasses\"}");
        assertTrue(ApodClient.looksBroken(casse));
        ApodClient.Apod ok = ApodClient.fromApi("{\"title\":\"M31\",\"media_type\":\"image\","
                + "\"url\":\"http://apod.nasa.gov/apod/image/m31.jpg\",\"explanation\":\"x\"}");
        assertFalse(ApodClient.looksBroken(ok));
        assertEquals("https://apod.nasa.gov/apod/image/m31.jpg", ok.imageUrl);
    }

    @Test
    public void pageSansExplicationIgnoree() {
        assertEquals(null, ApodClient.parsePage("<html>rien</html>"));
    }
}
