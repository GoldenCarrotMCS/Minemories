package dev.becerritoo.minemories.client;

import org.junit.jupiter.api.Test;
import static dev.becerritoo.minemories.client.MjpegAvi.*;
import static org.junit.jupiter.api.Assertions.*;

class ClipTimelineTest {
    @Test
    void preparationNeverUsesRecordingTime() {
        long ready = 9_000_000_000L;
        var clock = new ClipTimeline(LIMIT, 0);
        assertFalse(clock.start(ready - 1, false));
        assertTrue(clock.preparing());
        assertTrue(clock.label(ready, "", 50, String::length).contains("取消"));
        assertTrue(clock.start(ready, true));
        assertFalse(clock.start(ready + 1, true));
        assertEquals(0, clock.slot(ready));
        assertFalse(clock.expired(ready + 29_999_999_999L));
        assertTrue(clock.expired(ready + 30_000_000_000L));
        clock.stop(ready + 31_000_000_000L, 1799);
        assertEquals(1800, clock.frames());
    }

    @Test
    void cancellationAndTimeoutDoNotCreateFrames() {
        var cancelled = new ClipTimeline(180, 0);
        cancelled.stop(100, -1);
        assertFalse(cancelled.start(200, true));
        assertEquals(0, cancelled.frames());
        var slow = new ClipTimeline(180, 0);
        assertTrue(slow.expired(10_000_000_000L));
        assertFalse(slow.start(10_000_000_000L, true));
        slow.stop(10_000_000_000L, -1);
        assertEquals(0, slow.frames());
    }

    @Test
    void tailWaitIsBoundedAndDoesNotExtendTheClip() {
        var clock = new ClipTimeline(180, 0);
        assertTrue(clock.start(0, true));
        clock.stop(1_000_000_000L, 60);
        assertTrue(clock.awaitTail(1_499_999_999L, 1));
        assertFalse(clock.awaitTail(1_500_000_000L, 1));
        assertFalse(clock.awaitTail(1_000_000_000L, 0));
        clock.stop(3_000_000_000L, 179);
        assertEquals(60, clock.slot(3_000_000_000L));
        assertEquals(61, clock.frames());
    }

    @Test void jitterAroundVsyncDoesNotDropEveryOtherFrame() {
        var clock = new ClipTimeline(LIMIT, 0);
        assertTrue(clock.start(0, true));
        for (int i = 0; i < LIMIT; i++) {
            long nanos = i * 1_000_000_000L / FPS + (i % 2 == 0 ? 750_000 : -750_000);
            assertEquals(i, clock.captureSlot(nanos));
        }
        assertEquals(1799, clock.captureSlot(29_999_999_999L));
    }

    @Test
    void narrowHudKeepsTimeThenSegmentThenZoom() {
        String detail = "2/7 段 · 45mm";
        String segment = "预览 12/30s · 2/7 段";
        assertEquals(segment, ClipTimeline.fit("预览", 12, 30, detail, segment.length(), String::length));
        assertEquals("REC 12/30s", ClipTimeline.fit("REC", 12, 30, detail, 10, String::length));
        assertEquals("12/30s", ClipTimeline.fit("REC", 12, 30, detail, 6, String::length));
        assertEquals("预览 12/30s · 2/7 段 · 45mm · C 停止",
                ClipTimeline.fit("预览", 12, 30, detail, 50, String::length));
    }
}
