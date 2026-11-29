package com.pegasuscorp.orbe.tools.knowledge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** La traduction NASA est refusée si elle est restée en anglais. */
public class NasaFrenchTest {

    @Test
    public void detecteLAnglais() {
        assertTrue(NasaReplyHelper.looksEnglish("Get out your red/blue glasses and check out this "
                + "stereo scene from the valley of Taurus-Littrow on the Moon."));
        assertFalse(NasaReplyHelper.looksEnglish("Le site VIP d'Apollo 17 : sors tes lunettes "
                + "rouge et bleu pour voir le rover lunaire en 3D, avec le module et les collines."));
    }
}
