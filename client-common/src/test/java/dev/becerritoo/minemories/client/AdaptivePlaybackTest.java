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
