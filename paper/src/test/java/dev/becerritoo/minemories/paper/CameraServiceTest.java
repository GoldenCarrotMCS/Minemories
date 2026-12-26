package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CameraServiceTest {
    @Test void cinemaUsesOwnModelDuringWearRepairAndMigration() {
        var model = CameraBody.Model.MIRA_C;
        var body = new CameraBody(model, 75, 21);
        var worn = new CameraStore.CameraRecord(java.util.UUID.randomUUID(), 10, CameraStore.WORN, 64, 93, 64, body);
        assertEquals("§cMIRA C · 已损坏", CameraService.cameraName(worn));
        assertEquals("§6MIRA C", CameraService.cameraName(worn.repaired(40)));
        assertEquals(true, CameraService.defaultCameraName("§6MIRA C"));
        assertEquals(false, CameraService.defaultCameraName("§6MIRA C · 个人"));
        var values = List.of("mira_c", "custom");
        assertEquals(values, CameraService.cameraModelStrings(model, List.of("mira_02", "custom")));
        assertEquals(values, CameraService.cameraModelStrings(model, values));
        assertEquals(List.of("mira_02", "custom"), CameraService.cameraModelStrings(CameraBody.Model.MIRA_02, values));
        assertEquals(body, body.service(CameraBody.Service.UPGRADE));
    }

    @Test void upgradedCameraKeepsCustomNameAndModelOnRepair() {
        var model = CameraBody.Model.MIRA_02;
        var body = new CameraBody(model, 4, 17);
        var worn = new CameraStore.CameraRecord(java.util.UUID.randomUUID(), 8, CameraStore.WORN, 64, 70, 64, body);
        assertEquals("§cMIRA 02 · 已损坏", CameraService.cameraName(worn));
        var repaired = worn.repaired(56);
        assertEquals("§6MIRA 02", CameraService.cameraName(repaired));
        assertEquals(body, repaired.body());
        assertEquals(true, CameraService.defaultCameraName(CameraService.cameraName(worn)));
        assertEquals(false, CameraService.defaultCameraName("§6MIRA 01 · 山海"));
        var values = List.of("mira_02", "custom");
        assertEquals(values, CameraService.cameraModelStrings(model, List.of("custom")));
        assertEquals(values, CameraService.cameraModelStrings(model, values));
        assertEquals(List.of("custom"), CameraService.cameraModelStrings(
                CameraBody.Model.MIRA_01, values));
    }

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
