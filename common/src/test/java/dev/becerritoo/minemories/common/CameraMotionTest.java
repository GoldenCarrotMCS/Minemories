package dev.becerritoo.minemories.common;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CameraMotionTest {
    @Test void tripodAndFastExposuresPreserveDetail() {
        var slow = Optics.dial(200, Optics.Mode.M, 2, 0, 0);
        var image = new BufferedImage(9, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(4, 0, 0xffffff);
        CameraMotion.handHeld(image, slow, true);
        CameraMotion.handHeld(image, Optics.dial(200, Optics.Mode.S, 2, 6, 0), false);
        CameraMotion.handHeld(image, Optics.dial(200, Optics.Mode.AUTO, 2, 0, 0), false);
        assertEquals(255, image.getRGB(4, 0) & 255);
        assertEquals(0, image.getRGB(3, 0) & 255);
        CameraMotion.handHeld(image, slow, false);
        assertEquals(156, image.getRGB(3, 0) & 255, 1);
        assertEquals(image.getRGB(3, 0), image.getRGB(5, 0));
        assertEquals(0, image.getRGB(6, 0) & 255);
        assertTrue(CameraMotion.radius(slow, 3840, false) > CameraMotion.radius(slow, 1080, false));
    }
}
