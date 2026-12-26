package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.client.CameraPan.Angle;
import dev.becerritoo.minemories.common.LensSpec;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CameraPanTest {
    @Test void cinemaPlaybackAndRecordingFollowTheSamePaceAcrossWrapAndZoom() {
        var pan = new CameraPan();
        pan.edit(true, new Angle(170, 0, 28));
        pan.insert(new Angle(-170, 10, 40));
        pan.edit(false, new Angle(-150, 20, 70));
        assertEquals(CameraPan.Drive.SETTLE, CameraPan.Drive.FREE.step(-1));
        assertEquals(CameraPan.Drive.FREE, CameraPan.Drive.SETTLE.step(1));
        pan.cycle(-1);
        assertEquals(3, pan.seconds());
        pan.cycle(1);
        assertEquals(5, pan.seconds());
        long justBeforeMiddle = 2_400_000_000L;
        for (var pace : CameraPan.Drive.values()) {
            pan.begin(true, 0, pace);
            var frame = pan.sample(justBeforeMiddle);
            if (pace == CameraPan.Drive.SETTLE) {
                assertEquals(new Angle(190, 10, 40), frame);
                assertEquals(frame, pan.sample(2_600_000_000L));
            } else assertTrue(frame.yaw() < 190);
            if (pace == CameraPan.Drive.LINEAR) {
                assertEquals(new Angle(175, 2.5, 31), pan.sample(812_500_000L));
            }
            pan.stop();
            pan.begin(false, 0, pace);
            assertNull(pan.sample(0));
            pan.writerReady(777);
            assertEquals(frame, pan.sample(justBeforeMiddle + 777));
            assertEquals(new Angle(210, 20, 70), pan.sample(pan.duration() + 777));
            pan.stop();
        }
    }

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
        for (int seconds : new int[]{5, 10, 15, 20, 30, 3, 5}) {
            assertEquals(seconds, pan.seconds());
            long duration = seconds * 1_000_000_000L;
            assertEquals(seconds * MjpegAvi.FPS, ClipTimeline.durationFrames(pan.duration()));
            pan.begin(true, 0);
            var preview = pan.sample(duration / 3);
            pan.stop();
            pan.begin(false, 0);
            assertTrue(pan.arming());
            long start = 17_000_000_000L;
            assertNull(pan.sample(start));
            assertEquals(0, pan.progress(start));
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

    @Test void intermediatePointsAreOrderedBoundedAndEditableEvenAfterSettingAnEnd() {
        var pan = new CameraPan();
        pan.insert(new Angle(40, 0));
        assertFalse(pan.marked());
        pan.edit(true, new Angle(0, 0));
        pan.edit(false, new Angle(70, 0));
        for (int i = 1; i <= 7; i++) pan.insert(new Angle(i * 10, i));
        assertEquals(7, pan.segments());
        pan.undo();
        assertEquals(6, pan.segments());
        pan.insert(new Angle(60, 0));
        pan.begin(true, 0);
        pan.undo();
        pan.edit(false, new Angle(100, 0));
        pan.insert(new Angle(100, 0));
        pan.clear();
        assertEquals(7, pan.segments());
        for (int i = 0; i <= 7; i++) {
            long time = 250_000_000L + Math.round(4_500_000_000.0 * i / 7);
            assertEquals(i / 7.0, pan.progress(time), 1e-8);
            assertEquals(i * 10, pan.sample(time).yaw(), 1e-6);
            assertEquals(i < 6 ? i : 0, pan.sample(time).pitch(), 1e-6);
        }
        assertEquals(7, pan.segment(pan.duration()));
        pan.stop();
        pan.clear();
        assertFalse(pan.marked());
        assertEquals(1, pan.segments());
    }

    @Test void closedRouteCrossesTheSeamAndContinuesThroughSameDirectionKnots() {
        var pan = new CameraPan();
        pan.edit(true, new Angle(170, 0));
        pan.insert(new Angle(-100, 20));
        pan.insert(new Angle(-10, 30));
        pan.insert(new Angle(80, 20));
        pan.edit(false, new Angle(170, 0));
        assertNull(pan.problem());
        pan.begin(true, 0);
        long center = pan.duration() / 2;
        assertEquals(new Angle(350, 30), pan.sample(center));
        double left = 350 - pan.sample(center - 1_000_000).yaw();
        double right = pan.sample(center + 1_000_000).yaw() - 350;
        assertTrue(left > .07);
        assertEquals(left, right, 1e-7);
        assertEquals(new Angle(530, 0), pan.sample(pan.duration()));
    }

    @Test void zoomUsesOnlyTheFourZoomStopsAndSupportsNoRotation() {
        for (LensSpec spec : LensSpec.values()) {
            boolean zoom = spec.mm == 28 || spec.mm == 40 || spec.mm == 55 || spec.mm == 70;
            assertEquals(zoom, Angle.mark(0, 0, spec).zoom());
        }
        var pan = new CameraPan();
        pan.edit(true, Angle.mark(4, 3, LensSpec.ZOOM_28));
        pan.edit(false, Angle.mark(4, 3, LensSpec.STANDARD));
        pan.insert(Angle.mark(1, 2, LensSpec.BUILT_IN));
        assertNotNull(pan.problem());
        assertEquals(1, pan.segments());
        pan.edit(false, Angle.mark(4, 3, LensSpec.ZOOM_70));
        assertNull(pan.problem(LensSpec.ZOOM_40));
        assertNotNull(pan.problem(LensSpec.BUILT_IN));
        pan.begin(true, 0);
        assertEquals(new Angle(4, 3, 49), pan.sample(pan.duration() / 2));
        pan.stop();
        pan.clear();
        pan.edit(true, Angle.mark(4, 3, LensSpec.STANDARD));
        pan.edit(false, Angle.mark(0, 3, LensSpec.ZOOM_40));
        assertNotNull(pan.problem());
    }

    @Test void zoomReversalAndHoldDoNotOvershootAndRecordingFollowsPreview() {
        var pan = new CameraPan();
        pan.edit(true, new Angle(179, -90, 28));
        pan.insert(new Angle(-175, 90, 70));
        pan.insert(new Angle(-175, 90, 70));
        pan.edit(false, new Angle(-179, 0, 40));
        pan.begin(true, 0);
        var preview = new Angle[121];
        for (int i = 0; i <= 120; i++) {
            Angle a = preview[i] = pan.sample(i * pan.duration() / 120);
            assertTrue(a.zoomMm() >= 28 && a.zoomMm() <= 70);
            assertTrue(a.yaw() >= 179 && a.yaw() <= 185);
            if (i >= 42 && i <= 78) assertEquals(new Angle(185, 90, 70), a);
        }
        pan.stop();
        pan.begin(false, 0);
        assertNull(pan.sample(100));
        long start = 6_000_000_000L;
        pan.writerReady(start);
        for (int i = 0; i <= 120; i += 5) assertEquals(preview[i], pan.sample(start + i * pan.duration() / 120));
        pan.stop();
        assertNull(pan.sample(start));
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
