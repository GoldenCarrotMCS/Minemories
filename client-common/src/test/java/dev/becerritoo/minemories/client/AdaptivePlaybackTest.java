package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptivePlaybackTest {
    private static byte[] gray(int shade) throws java.io.IOException {
        var image = new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(new java.awt.Color(shade, shade, shade));
            g.fillRect(0, 0, Video.WIDTH, Video.HEIGHT);
        } finally { g.dispose(); }
        return Video.jpeg(image);
    }

    @Test void delayedClockCannotReplayEarlierFramesAfterSmoothCorrectionOrIsolatedDelay() throws Exception {
        for (boolean smooth : new boolean[]{true, false}) {
            var buffer = new PlaybackBuffer(Video.NONE, Runnable::run);
            buffer.sync(new Video.Clock(60, 60, 0, false, false), 0);
            int current = smooth ? 33 : 39;
            long shown = smooth ? 550_000_000L : 650_000_000L;
            buffer.offer(smooth ? 32 : 30, gray(30));
            buffer.offer(current, gray(120));
            buffer.offer(current + 1, gray(210));
            assertEquals(120, buffer.poll(shown)[0] & 255, 2);
            // 迟到的半秒校时分别把预测位置拉回第 32 和第 30 帧。
            long arrival = shown + 1_000_000L;
            buffer.sync(new Video.Clock(60, 60, 500_000_000L, false, false), arrival);
            assertNull(buffer.poll(arrival));
            long recovered = arrival + (smooth ? 25_000_000L : 17_000_000L);
            assertEquals(210, buffer.poll(recovered)[0] & 255, 2);
        }
    }

    @Test void missingReferencesAndClockResponsesShareRetryLimit() {
        var buffer = new PlaybackBuffer(Video.NONE, Runnable::run);
        var clock = Video.decode(new Video.Clock(60, 3, 0, true, false).encode(Video.NONE));
        var cached = Video.decode(Video.signal(Video.CACHED, Video.NONE, 0));
        assertFalse(buffer.receive(clock, 0));
        assertTrue(buffer.receive(cached, 0));
        assertFalse(buffer.receive(clock, 50_000_000L));
        assertFalse(buffer.receive(cached, 499_999_999L));
        assertTrue(buffer.receive(clock, 500_000_000L));
        buffer.clear();
        assertTrue(buffer.requestFrames(500_000_001L));
        assertFalse(buffer.receive(cached, 500_000_002L));
    }

    @Test void sustainedDelayReanchorsWithoutPlayingBackwards() throws Exception {
        var buffer = new PlaybackBuffer(Video.NONE, Runnable::run);
        buffer.sync(new Video.Clock(60, 120, 0, false, false), 0);
        buffer.offer(39, gray(60));
        buffer.offer(60, gray(90));
        buffer.offer(69, gray(120));
        buffer.offer(70, gray(210));
        buffer.sync(new Video.Clock(60, 120, 500_000_000L, false, false), 650_000_000L);
        assertEquals(60, buffer.poll(650_000_000L)[0] & 255, 2);
        assertEquals(120, buffer.poll(1_150_000_000L)[0] & 255, 2);
        buffer.sync(new Video.Clock(60, 120, 1_000_000_000L, false, false), 1_150_000_000L);
        assertNull(buffer.poll(1_170_000_000L));
        assertEquals(210, buffer.poll(1_317_000_000L)[0] & 255, 2);
    }

    @Test void earlierServerAnchorCanRestartALoopWithoutFreezingOnOldServers() throws Exception {
        var buffer = new PlaybackBuffer(Video.NONE, Runnable::run);
        buffer.sync(new Video.Clock(60, 3, 2_000_000_000L, false, true), 0);
        buffer.offer(0, gray(30));
        buffer.offer(1, gray(120));
        assertEquals(30, buffer.poll(0)[0] & 255, 2);
        buffer.sync(new Video.Clock(60, 3, 17_000_000L, false, true), 17_000_000L);
        assertEquals(120, buffer.poll(17_000_000L)[0] & 255, 2);
    }

    @Test void firstLoopCannotShowPrefetchedTailBeforeFirstFrameArrives() throws Exception {
        var buffer = new PlaybackBuffer(Video.NONE, Runnable::run);
        buffer.sync(new Video.Clock(60, 3, 0, false, true), 0);
        buffer.offer(2, gray(210));
        assertNull(buffer.poll(0));
        assertNull(buffer.poll(17_000_000L));
        buffer.offer(1, gray(120));
        assertEquals(120, buffer.poll(18_000_000L)[0] & 255, 2);
        assertEquals(210, buffer.poll(34_000_000L)[0] & 255, 2);
        buffer.offer(0, gray(30));
        assertEquals(30, buffer.poll(50_000_000L)[0] & 255, 2);
    }

    @Test void pauseWaitsForExactFrameAndControlsAllowRepositioning() throws Exception {
        var buffer = new PlaybackBuffer(Video.NONE, Runnable::run);
        buffer.sync(new Video.Clock(60, 3, 0, false, true), 0);
        buffer.offer(0, gray(30));
        buffer.offer(2, gray(210));
        assertEquals(210, buffer.poll(34_000_000L)[0] & 255, 2);
        buffer.sync(new Video.Clock(60, 3, 17_000_000L, true, true), 40_000_000L);
        assertNull(buffer.poll(41_000_000L), "暂停时不能回看相邻帧");
        buffer.offer(1, gray(120));
        assertEquals(120, buffer.poll(42_000_000L)[0] & 255, 2);
        assertNull(buffer.poll(540_000_000L));
        buffer.sync(new Video.Clock(60, 3, 0, false, true), 550_000_000L);
        assertEquals(30, buffer.poll(550_000_000L)[0] & 255, 2);
        assertEquals(120, buffer.poll(567_000_000L)[0] & 255, 2);
    }

    @Test void rateAwareDownshiftIgnoresStaleJobsAndWaitsBeforeRecovery() {
        var budget = new DecodeBudget();
        for (int i = 0; i < 8; i++) budget.sample(720, 24, 20_000_000);
        assertEquals(720, budget.ceiling());
        for (int i = 0; i < 7; i++) budget.sample(720, 60, 20_000_000);
        assertEquals(720, budget.ceiling());
        budget.sample(720, 60, 20_000_000);
        assertEquals(360, budget.ceiling());
        for (int i = 0; i < 8; i++) budget.sample(360, 60, 20_000_000);
        assertEquals(180, budget.ceiling());
        for (int i = 0; i < 183; i++) {
            budget.sample(720, 60, 25_000_000);
            budget.sample(180, 60, 3_000_000);
        }
        assertEquals(180, budget.ceiling());
        budget.sample(180, 60, 3_000_000);
        assertEquals(360, budget.ceiling());
        for (int i = 0; i < 184; i++) budget.sample(360, 60, 4_000_000);
        assertEquals(720, budget.ceiling());
    }

    @Test void failedPromotionBacksOffAndStablePlaybackRestoresNormalWait() {
        var budget = new DecodeBudget();
        int attempt = 0;
        for (int seconds : new int[]{3, 6, 12, 12, 3}) {
            for (int i = 0; i < 8; i++) budget.sample(720, 24, 40_000_000);
            for (int i = 1; i < seconds * 24; i++) budget.sample(360, 24, 1_000_000);
            assertEquals(360, budget.ceiling());
            budget.sample(360, 24, 1_000_000);
            assertEquals(720, budget.ceiling());
            if (seconds == 12 && ++attempt == 2)
                for (int i = 0; i < 72; i++) budget.sample(720, 24, 20_000_000);
        }
    }

    @Test void pausedTargetCanRetryAfterSaturationAndRecoverAfterReset() throws Exception {
        var jobs = new ArrayList<Runnable>();
        var buffer = new PlaybackBuffer(Video.NONE, jobs::add);
        var paused = new Video.Clock(60, 60, 700_000_000L, true, false);
        assertFalse(buffer.missingPausedFrame(paused));
        buffer.sync(paused, 0);
        assertTrue(buffer.missingPausedFrame(paused));
        var jpeg = Video.jpeg(new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB));
        for (int i = 0; i <= 42; i++) buffer.offer(i, jpeg);
        assertFalse(buffer.missingPausedFrame(paused));
        assertNull(buffer.poll(1));
        assertEquals(40, jobs.size());
        jobs.get(7).run();
        assertNull(buffer.poll(2));
        assertEquals(41, jobs.size());
        jobs.getLast().run();
        assertEquals(320 * 180, buffer.poll(3).length);
        buffer.clear();
        assertFalse(buffer.missingPausedFrame(paused));
    }

    @Test void pausedFrameEvictedByPrefetchRecoversLocallyOnNextClock() throws Exception {
        var jobs = new ArrayList<Runnable>();
        var buffer = new PlaybackBuffer(Video.NONE, jobs::add);
        var paused = new Video.Clock(60, 60, 650_000_000L, true, false);
        buffer.sync(paused, 0);
        var jpeg = Video.jpeg(new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB));
        for (int i = 0; i < 40; i++) buffer.offer(i, jpeg);
        jobs.get(39).run();
        buffer.offer(40, jpeg);
        assertNull(buffer.poll(1));
        assertFalse(buffer.missingPausedFrame(paused));
        buffer.sync(paused, 500_000_000L);
        jobs.getFirst().run();
        assertNull(buffer.poll(500_000_001L));
        assertEquals(42, jobs.size());
        jobs.getLast().run();
        assertEquals(320 * 180, buffer.poll(500_000_002L).length);
    }

    @Test void staticLoopReusesDecodedAliasesAfterOriginalWasEvicted() throws Exception {
        var jobs = new ArrayList<Runnable>();
        var buffer = new PlaybackBuffer(Video.NONE, jobs::add);
        buffer.sync(new Video.Clock(60, 60, 0, false, true), 0);
        buffer.offer(0, Video.jpeg(new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB)));
        jobs.getFirst().run();
        for (int i = 1; i < 60; i++) assertTrue(buffer.reuse(i, i - 1));
        for (int i = 0; i < 60; i++) assertTrue(buffer.replay(i));
        assertEquals(1, jobs.size());
        assertNotNull(buffer.poll(1_500_000_000L));
    }

    @Test void referencesSharePendingDecodeSurviveSourceReplacementAndExpireOnStop() throws Exception {
        var jobs = new ArrayList<Runnable>();
        var buffer = new PlaybackBuffer(Video.NONE, jobs::add);
        buffer.sync(new Video.Clock(60, 3, 17_000_000L, true, false), 0);
        assertFalse(buffer.reuse(1, 0));
        var jpeg = Video.jpeg(new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB));
        buffer.offer(0, jpeg);
        assertTrue(buffer.reuse(1, 0));
        assertTrue(buffer.reuse(2, 1));
        assertFalse(buffer.reuse(3, 0));
        assertEquals(1, jobs.size());
        buffer.offer(0, jpeg);
        assertEquals(2, jobs.size());
        jobs.getFirst().run();
        assertEquals(320 * 180, buffer.poll(0).length);
        buffer.sync(new Video.Clock(60, 3, 34_000_000L, true, false), 0);
        assertNull(buffer.poll(0), "同一静帧只上传一次纹理");
        buffer.clear();
        assertFalse(buffer.reuse(1, 0));
    }
}
