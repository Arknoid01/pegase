package com.pegasuscorp.orbe.llm;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Repli immédiat sur le téléphone : panne de connexion au PC, ou PC qui répond sans rien produire. */
@RunWith(RobolectricTestRunner.class)
public class ReplilocalTest {

    @Test
    public void panneDeConnexion() {
        assertTrue(LocalLlmServer.estPanneConnexion(new java.net.SocketTimeoutException(
                "failed to connect to /100.97.80.33 (port 8091) from /100.110.112.66 (port 40244) after 3000ms")));
        assertTrue(LocalLlmServer.estPanneConnexion(new java.net.ConnectException("Connection refused")));
        assertTrue(LocalLlmServer.estPanneConnexion(new java.io.IOException("x", new java.net.NoRouteToHostException())));
    }

    @Test
    public void pasUnDelaiDeLecture() {
        // Délai de lecture : le PC génère peut-être encore → pas de double réponse.
        assertFalse(LocalLlmServer.estPanneConnexion(new java.net.SocketTimeoutException("Read timed out")));
        assertFalse(LocalLlmServer.estPanneConnexion(new java.io.IOException("llama-server HTTP 500")));
    }

    @Test
    public void echecServeur() {
        assertTrue(LocalLlmServer.estEchecServeur(new java.io.IOException("llama-server HTTP 500")));
        assertTrue(LocalLlmServer.estEchecServeur(new IllegalStateException("HTTP 502: {\"error\":\"ollama : x\"}")));
        assertFalse(LocalLlmServer.estEchecServeur(new IllegalStateException("HTTP 401: clé manquante")));
        assertFalse(LocalLlmServer.estEchecServeur(new java.net.SocketTimeoutException("Read timed out")));
        assertTrue(LocalLlmServer.estEchecServeur(new java.io.IOException(
                "unexpected end of stream on com.android.okhttp.Address@de1eb249")));
        assertTrue(LocalLlmServer.estEchecServeur(new java.net.SocketException("Connection reset")));
        assertTrue(LocalLlmServer.estEchecServeur(new java.io.EOFException()));
    }

    @Test
    public void reponseVide() throws Exception {
        assertTrue(LocalLlmServer.reponseVide(new org.json.JSONObject(
                "{\"error\":{\"message\":\"decode() failed: ErrorOutOfDeviceMemory\"}}")));
        assertTrue(LocalLlmServer.reponseVide(new org.json.JSONObject("{\"choices\":[]}")));
        assertTrue(LocalLlmServer.reponseVide(new org.json.JSONObject(
                "{\"choices\":[{\"message\":{\"content\":\"  \"}}]}")));
        assertFalse(LocalLlmServer.reponseVide(new org.json.JSONObject(
                "{\"choices\":[{\"message\":{\"content\":\"Bonjour.\"}}]}")));
        assertFalse(LocalLlmServer.reponseVide(new org.json.JSONObject(
                "{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":[{\"id\":\"1\"}]}}]}")));
    }
}
