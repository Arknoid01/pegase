package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

/** Questions finales rationnées : au plus une réponse sur trois finit par « … ? ». */
public class ChatbotQuestionsTest {

    @Test
    public void premiereQuestionGardee() {
        String out = "Belle journée pour une balade. Tu es allé où ?";
        assertEquals(out, ChatbotVoice.rationQuestions(out, Collections.emptyList()));
        assertEquals(out, ChatbotVoice.rationQuestions(out, Arrays.asList("Ah oui ?", "Bien vu.", "Ok, bonne idée.")));
    }

    @Test
    public void questionRecenteRetireLaSuivante() {
        String out = "Belle journée pour une balade avec Rex. Tu es allé où ?";
        assertEquals("Belle journée pour une balade avec Rex.",
                ChatbotVoice.rationQuestions(out, Arrays.asList("Et ça s'est passé comment ?", "Ça devait être sympa.")));
        assertEquals("Belle journée pour une balade avec Rex.",
                ChatbotVoice.rationQuestions(out, Arrays.asList("Ça devait être sympa.", "Tu as aimé ?")));
    }

    @Test
    public void questionSeuleOuResteTropCourtGardee() {
        assertEquals("Tu es allé où ?", ChatbotVoice.rationQuestions("Tu es allé où ?", Arrays.asList("Et alors ?")));
        assertEquals("Ah bon. Tu es allé où ?", ChatbotVoice.rationQuestions("Ah bon. Tu es allé où ?", Arrays.asList("Et alors ?")));
    }

    @Test
    public void sansQuestionInchange() {
        String out = "Ça devait être sympa.";
        assertEquals(out, ChatbotVoice.rationQuestions(out, Arrays.asList("Et alors ?")));
    }
}
