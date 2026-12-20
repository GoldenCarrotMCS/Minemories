package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Protocol.Scene;
import dev.becerritoo.minemories.common.PhotoProfile.Lens;
import dev.becerritoo.minemories.common.Optics;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StudioTest {
    @Test void equipmentDialsDistinguishMissingGearFromReturningToDefaults() {
        for (int step : new int[]{1, -1}) {
            var d = new CameraPanel.Dials();
            assertFalse(d.turnLens(step, mm -> false));
            assertFalse(d.turnFilter(step, lens -> false));
            assertEquals(35, d.mm);
            assertEquals(Lens.CLEAR, d.filter);
            assertTrue(d.turnLens(step, mm -> mm == 85));
            assertTrue(d.turnFilter(step, lens -> lens == Lens.POLAR));
            assertEquals(85, d.mm);
            assertEquals(Lens.POLAR, d.filter);
            assertTrue(d.turnLens(step, mm -> mm == 85));
            assertTrue(d.turnFilter(step, lens -> lens == Lens.POLAR));
            assertEquals(35, d.mm);
            assertEquals(Lens.CLEAR, d.filter);
        }
    }

    @Test void rearSessionRejectsOldControlsChangedCamerasAndExpiredAims() {
        UUID camera = UUID.randomUUID();
        var aim = new CameraService.AimSession(camera, 7, 1000, 53, true);
        var rear = new CameraService.RearSession(42, 3, aim);
        assertTrue(rear.ownsUse(3, camera, 7, 31000));
        assertFalse(rear.ownsUse(4, camera, 7, 31000));
        assertFalse(rear.ownsUse(3, camera, 8, 31000));
        assertFalse(rear.ownsUse(3, UUID.randomUUID(), 7, 31000));
        assertFalse(rear.ownsUse(3, camera, 7, 61001));
        assertTrue(rear.accepts(new Protocol.RearControl(42, 3, Protocol.RearAction.REFRESH, null)));
        assertFalse(rear.accepts(new Protocol.RearControl(41, 3, Protocol.RearAction.SHOOT, null)));
        assertFalse(rear.accepts(new Protocol.RearControl(42, 4, Protocol.RearAction.SHOOT, null)));
        assertTrue(aim.matches(camera, 7, 31000));
        assertFalse(aim.matches(camera, 7, 61001));
        assertFalse(aim.matches(camera, 8, 31000));
        assertFalse(aim.matches(UUID.randomUUID(), 7, 31000));
    }

    @Test void releaseWhileEditingDoesNotShootOrRestartTheAimSession() {
        var aim = new CameraService.AimSession(UUID.randomUUID(), 7, 1000, 53, false);
        assertTrue(aim.shootOnRelease(false));
        assertFalse(aim.shootOnRelease(true));
        assertFalse(aim.edit(true).shootOnRelease(false));
        assertEquals(aim, aim.edit(true).edit(false));
    }

    @Test void manualFocusWrapsAtTheMountedLensLimit() {
        var d = new CameraPanel.Dials();
        d.mm = 100;
        d.range = 0;
        d.turnRange(1);
        assertEquals(2, d.range);
        d.turnRange(1);
        assertEquals(3, d.range);
        d.mm = 200;
        d.turnRange(-1);
        assertEquals(0, d.range);
        d.turnRange(1);
        assertEquals(20, d.range);
    }

    @Test void scenePresetsLeaveEquipmentStyleAndTimerIntact() {
        var d = new CameraPanel.Dials();
        d.mm = 85; d.filter = Lens.AMBER; d.grain = 1; d.delay = 10;
        d.preset(1);
        assertEquals(Scene.LANDSCAPE, d.scene);
        assertEquals(5, d.aperture);
        d.preset(1);
        assertEquals(Scene.PORTRAIT, d.scene);
        assertEquals(0, d.aperture);
        d.preset(1);
        assertEquals(Scene.ACTION, d.scene);
        assertEquals(5, d.shutter);
        d.preset(1);
        assertEquals(Scene.NIGHT, d.scene);
        assertEquals(4000, d.kelvin);
        d.preset(1);
        assertEquals(Scene.AUTO, d.scene);
        assertEquals(Optics.Mode.AUTO, d.mode);
        assertEquals(5500, d.kelvin);
        d.preset(-1);
        assertEquals(Scene.NIGHT, d.scene);
        assertEquals(85, d.mm);
        assertEquals(Lens.AMBER, d.filter);
        assertEquals(1, d.grain);
        assertEquals(10, d.delay);
    }

    @Test void consentIsOptInRevocableBoundToHostAndSpentOnExposure() {
        var book = new GroupInvitations();
        UUID host = UUID.randomUUID(), guest = UUID.randomUUID(), other = UUID.randomUUID();
        assertTrue(book.invite(host, guest, 0));
        assertTrue(book.consume(host, 1).isEmpty());
        book.invite(host, guest, 2);
        var first = book.current(guest, 2);
        assertFalse(book.invite(other, guest, 3));
        assertTrue(book.accept(guest, first, 4));
        assertTrue(book.decline(guest, book.current(guest, 5)));
        assertTrue(book.consume(host, 6).isEmpty());
        book.invite(host, guest, 10);
        assertFalse(book.accept(guest, first, 11));
        assertTrue(book.accept(guest, book.current(guest, 12), 12));
        assertTrue(book.consume(other, 13).isEmpty());
        assertEquals(Set.of(guest), book.consume(host, 14));
        assertTrue(book.consume(host, 15).isEmpty());
        book.invite(host, guest, 30);
        book.accept(guest, book.current(guest, 31), 31);
        assertTrue(book.consume(host, 60_030).isEmpty());
        book.invite(host, guest, 60_040);
        book.accept(guest, book.current(guest, 60_041), 60_041);
        book.quit(host);
        assertNull(book.current(guest, 60_042));
    }

    @Test void flashAndSpotLightAttenuateAndClamp() {
        var origin = new ServerSceneRenderer.Vec(0, 0, 0);
        var axis = new ServerSceneRenderer.Vec(0, 0, 1);
        var spot = new ServerSceneRenderer.Light(origin, axis, 0.91, 2);
        assertEquals(0.0, spot.contribution(axis.multiply(-1)));
        assertTrue(spot.contribution(axis) > spot.contribution(axis.multiply(4)));
        assertEquals(0x808080, ServerSceneRenderer.illuminate(0x808080, 0));
        assertEquals(0xffffff, ServerSceneRenderer.illuminate(0x808080, 2));
    }

    private static BufferedImage gray(int gray) {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, gray * 0x010101);
        return image;
    }

    @Test void burstUsesThreePrintsWhileCompositesBlendIntoOne() {
        assertEquals(3, StudioMode.BURST.prints());
        assertEquals(1, StudioMode.DOUBLE.prints());
        var blend = StudioMode.DOUBLE.merge(List.of(gray(0), gray(255)));
        assertEquals(186, blend.getRGB(0, 0) & 255);
        var hdr = StudioMode.HDR.merge(List.of(gray(64), gray(64), gray(64)));
        assertTrue((hdr.getRGB(0, 0) & 255) > 64);
        var trail = StudioMode.LONG.merge(List.of(gray(255), gray(0), gray(0), gray(0), gray(0)));
        assertEquals(123, trail.getRGB(0, 0) & 255);
    }

    @Test void seriesChargesGlobalWindowOncePerFrameWithoutPartialAdmission() {
        var limit = new UploadRateLimiter();
        UUID user = UUID.randomUUID();
        assertFalse(limit.acquire(user, true, 0, 4, 5).allowed());
        assertTrue(limit.acquire(user, true, 0, 4, 3).allowed());
        assertTrue(limit.acquire(user, true, 0, 4).allowed());
        assertFalse(limit.acquire(user, true, 0, 4).allowed());
    }
}
