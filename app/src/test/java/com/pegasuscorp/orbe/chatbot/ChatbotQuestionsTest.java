package com.pegasuscorp.orbe.chatbot;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

/** Questions finales rationnées : seulement si le message l'appelle et pas déjà posée récemment. */
public class ChatbotQuestionsTest {

    private static final String OUT = "Belle journée pour une balade avec Rex. Tu es allé où ?";
    private static final String SANS = "Belle journée pour une balade avec Rex.";

    @Test
    public void messageCourtOuDemandeDAvisGardeLaQuestion() {
        assertEquals(OUT, ChatbotVoice.rationQuestions(OUT, Collections.emptyList(), "coucou"));
        assertEquals(OUT, ChatbotVoice.rationQuestions(OUT,
                Arrays.asList("Ah oui.", "Bien vu.", "Ok, bonne idée."), "J'ai promené Rex, t'en penses quoi ?"));
        assertEquals(OUT, ChatbotVoice.rationQuestions(OUT, null, "je m'ennuie un peu ce soir franchement"));
    }

    @Test
    public void recitSansInvitationRetireLaQuestion() {
        assertEquals(SANS, ChatbotVoice.rationQuestions(OUT, Collections.emptyList(),
                "Je suis fan de Ferrari depuis des années, c'est toujours la même chose"));
    }

    @Test
    public void questionDansLesTroisDernieresRetireLaSuivante() {
        assertEquals(SANS, ChatbotVoice.rationQuestions(OUT,
                Arrays.asList("Et ça s'est passé comment ?", "Ça devait être sympa.", "Ah oui."), "bof"));
        assertEquals(SANS, ChatbotVoice.rationQuestions(OUT,
                Arrays.asList("Ça devait être sympa.", "Tu as aimé ?"), "à ton avis je fais quoi"));
    }

    @Test
    public void questionSeuleOuResteTropCourtGardee() {
        String recit = "Je suis allé me promener longtemps avec le chien cet après-midi";
        assertEquals("Tu es allé où ?", ChatbotVoice.rationQuestions("Tu es allé où ?", Arrays.asList("Et alors ?"), recit));
        assertEquals("Ah bon. Tu es allé où ?", ChatbotVoice.rationQuestions("Ah bon. Tu es allé où ?", Arrays.asList("Et alors ?"), recit));
    }

    @Test
    public void sansQuestionInchange() {
        String out = "Ça devait être sympa.";
        assertEquals(out, ChatbotVoice.rationQuestions(out, Arrays.asList("Et alors ?"), "bof"));
    }
}
