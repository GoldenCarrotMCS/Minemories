package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptivePlaybackTest {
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
