package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.client.CameraPan.Angle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CameraPanTest {
    private static CameraPan route() {
        var pan = new CameraPan();
        pan.edit(true, new Angle(179, -100));
        pan.edit(false, new Angle(-179, 100));
        return pan;
    }

    @Test void rejectsMissingOrEquivalentEndsAndAllowsReplacingEither() {
        var pan = new CameraPan();
        assertNotNull(pan.problem());
        pan.edit(false, new Angle(1, 0));
        assertNotNull(pan.problem());
        pan.edit(true, new Angle(721, 0));
        assertThrows(IllegalStateException.class, () -> pan.begin(true, 0));
        pan.edit(false, new Angle(-1, 0));
        assertNull(pan.problem());
        pan.begin(true, 0);
        assertEquals(720, pan.sample(pan.duration() / 2).yaw(), 1e-8);
        pan.stop();
        pan.clear();
        assertNotNull(pan.problem());
        pan.edit(true, new Angle(42, 0));
        assertNotNull(pan.problem());
    }

    @Test void holdsBothEndsAndEasesAcrossTheSeamWithoutAFullRotation() {
        var pan = route();
        pan.begin(true, 0);
        assertTrue(pan.preview());
        assertEquals(new Angle(179, -90), pan.sample(250_000_000));
        assertEquals(new Angle(180, 0), pan.sample(pan.duration() / 2));
        assertEquals(new Angle(181, 90), pan.sample(pan.duration() - 250_000_000));
        assertTrue(pan.sample(500_000_000).yaw() < 179.01);
        double previous = 179;
        for (int i = 0; i <= 120; i++) {
            double yaw = pan.sample(i * pan.duration() / 120).yaw();
            assertTrue(yaw >= previous && yaw - previous < .04);
            previous = yaw;
        }
        assertEquals(-2, CameraPan.shortest(179 - (-179)));
        assertEquals(2, CameraPan.shortest(-179 - 179 + 720), 1e-8);
    }

    @Test void recordingStartsOnlyWhenReadyAndMatchesPreviewEvenAfterMissedFrames() {
        var pan = route();
        for (int seconds : new int[]{5, 10, 15, 3, 5}) {
            assertEquals(seconds, pan.seconds());
            long duration = seconds * 1_000_000_000L;
            assertEquals(seconds * MjpegAvi.FPS, ClipCapture.durationFrames(pan.duration()));
            pan.begin(true, 0);
            var preview = pan.sample(duration / 3);
            pan.stop();
            pan.begin(false, 0);
            assertTrue(pan.arming());
            long start = 17_000_000_000L;
            assertNull(pan.sample(start));
            assertFalse(pan.finished(start));
            pan.writerReady(start);
            pan.cycle();
            pan.clear();
            assertEquals(seconds, pan.seconds());
            assertEquals(preview, pan.sample(start + duration / 3));
            assertFalse(pan.finished(start + duration - 1));
            assertTrue(pan.finished(start + duration));
            assertEquals(new Angle(181, 90), pan.sample(start + duration + 600_000_000));
            pan.stop();
            assertNull(pan.sample(start + duration));
            pan.cycle();
        }
    }

    @Test void previewAndRecordingRestorePortraitDriveAndRespectAnInvalidatedLock() {
        var original = new Shot(Shot.Format.VERTICAL, 2, Shot.Drive.STACK, .2, .7, 10, .5);
        var clip = original.forClip();
        assertEquals(Shot.DEFAULT.exposure(.5), clip);
        assertEquals(original, original.afterClip(clip));
        assertEquals(original.exposure(null), original.afterClip(clip.exposure(null)));
        var wide = new Shot(Shot.Format.WIDE, 4, Shot.Drive.SINGLE, .8, .3, 12);
        assertEquals(new Shot(Shot.Format.WIDE, 1, Shot.Drive.SINGLE, .8, .3, 12), wide.forClip());
        assertEquals(wide, wide.afterClip(wide.forClip()));
    }

    @Test void cancelledWriterCannotStartMovementAndReplayResetsTheClock() {
        var pan = route();
        pan.begin(false, 0);
        pan.stop();
        pan.writerReady(1);
        assertFalse(pan.active());
        pan.begin(true, 2);
        pan.stop();
        pan.begin(true, 9_000_000_000L);
        assertEquals(0, pan.elapsedSeconds(9_000_000_000L));
        assertEquals(new Angle(179, -90), pan.sample(9_000_000_000L));
    }
}
