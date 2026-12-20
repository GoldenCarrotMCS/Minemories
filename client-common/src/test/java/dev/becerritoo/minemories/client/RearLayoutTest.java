package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Protocol.Dial;
import java.nio.ByteBuffer;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RearLayoutTest {
    @Test void everyDialIsReachableOutsideTheLiveImageAndShutter() {
        for (var ui : new RearLayout[]{RearLayout.fit(320, 240), RearLayout.fit(854, 480)}) {
            var seen = EnumSet.noneOf(Dial.class);
            var live = ui.live();
            for (boolean right : new boolean[]{false, true}) {
                for (int i = 0; i < 8; i++) {
                    var key = ui.dial(right, i);
                    assertTrue(right ? key.x() >= live.x() + live.w() : key.x() + key.w() <= live.x());
                    assertTrue(key.y() + key.h() <= ui.shutter().y());
                    assertTrue(seen.add(ui.at(key.x() + key.w() / 2, key.y() + key.h() / 2)));
                }
            }
            assertEquals(EnumSet.allOf(Dial.class), seen);
            assertNull(ui.at(ui.width() / 2, ui.height() / 2));
            assertTrue(live.y() + live.h() < ui.shutter().y());
            assertEquals(live.w() * (double) ui.height() / ui.width(), live.h(), 1);
        }
    }

    @Test void fullScreenHidesBothDialBanksAndUsesTheWholeFrame() {
        var rear = RearLayout.fit(480, 270);
        var full = rear.fullScreen();
        assertEquals(new RearLayout.Box(0, 0, 480, 270), full.live());
        for (var key : new RearLayout.Box[]{rear.dial(false, 1), rear.dial(true, 3)}) {
            assertNotNull(rear.at(key.x(), key.y()));
            assertNull(full.at(key.x(), key.y()));
        }
    }

    @Test void viewportUsesBottomOriginAndTelephotoDragIsSlower() {
        var ui = RearLayout.fit(641, 359);
        var live = ui.live();
        var data = ByteBuffer.allocate(16);
        ui.writeViewport(data);
        data.flip();
        assertEquals(live.x(), data.getFloat() * ui.width(), 0.001);
        assertEquals(ui.height() - live.y() - live.h(), data.getFloat() * ui.height(), 0.001);
        assertEquals(live.w(), data.getFloat() * ui.width(), 0.001);
        assertEquals(live.h(), data.getFloat() * ui.height(), 0.001);
        assertEquals(18, 0.15 * ui.turn(live.w(), 35), 0.001);
        assertEquals(-3.15, 0.15 * ui.turn(-live.w(), 200), 0.001);
    }
}
