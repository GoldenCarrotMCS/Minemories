package dev.becerritoo.minemories.paper;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CameraServiceTest {
    @Test
    void onlyOriginalIssuedCameraNamesTriggerRename() {
        assertEquals(true, CameraService.legacyCameraName("§6金胡萝卜 · 摄影相机"));
        assertEquals(true, CameraService.legacyCameraName("§c金胡萝卜 · 损坏的相机"));
        assertEquals(false, CameraService.legacyCameraName("§6MIRA 01"));
        assertEquals(false, CameraService.legacyCameraName("§6金胡萝卜 · 摄影相机 纪念款"));
        assertEquals(false, CameraService.legacyCameraName("§a山海"));
        assertEquals(false, CameraService.legacyCameraName(null));
    }

    @Test
    void usesASafeCaptionAsThePrintedTitle() {
        assertEquals("Minemories 照片", CameraService.itemTitle("  "));
        assertEquals("Atardecer dorado", CameraService.itemTitle("§cAtardecer\ndorado"));

        String longCaption = "a".repeat(80);
        assertEquals(64, CameraService.itemTitle(longCaption).codePointCount(
                0, CameraService.itemTitle(longCaption).length()));
    }

    @Test
    void acceptsSecondTapOnlyAfterTheTouchDebounceWindow() {
        long started = 10_000L;
        assertEquals(false, MobileCameraPolicy.shouldShootOnSecondTap(10_249L, started, false, false));
        assertEquals(true, MobileCameraPolicy.shouldShootOnSecondTap(10_250L, started, false, false));
        assertEquals(false, MobileCameraPolicy.shouldShootOnSecondTap(10_250L, started, true, false));
        assertEquals(false, MobileCameraPolicy.shouldShootOnSecondTap(10_250L, started, false, true));
        assertEquals(false, MobileCameraPolicy.shouldShootOnSecondTap(70_001L, started, false, false));
    }
}
