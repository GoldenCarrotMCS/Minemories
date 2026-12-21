package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Protocol.Dial;
import dev.becerritoo.minemories.client.RearLayout.Button;
import java.nio.ByteBuffer;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RearLayoutTest {
    @Test void earlyLeftPressOwnsOnlyTheVisibleShutterInBothViews() {
        for (var rear : new RearLayout[]{RearLayout.fit(320, 240), RearLayout.fit(641, 359),
                RearLayout.fit(1920, 1080)}) {
            for (var layout : new RearLayout[]{rear, rear.fullScreen()}) {
                var b = layout.shutter();
                for (int x = 0; x < layout.width(); x++) {
                    double y = b.y() + b.h() / 2.0;
                    assertEquals(b.contains(x, y), layout.shutterPress(0, x, y));
                    assertFalse(layout.shutterPress(1, x, y));
                }
                assertFalse(layout.shutterPress(0, b.x(), b.y() - .01));
                assertFalse(layout.shutterPress(0, b.x(), b.y() + b.h()));
            }
        }
    }

    @Test void allVisibleButtonsWinOverLiveViewAndHiddenControlsDoNotInterceptIt() {
        for (var ui : new RearLayout[]{RearLayout.fit(320, 240), RearLayout.fit(427, 240),
                RearLayout.fit(641, 359), RearLayout.fit(854, 480)}) {
            var full = ui.fullScreen();
            for (var layout : new RearLayout[]{ui, full}) {
                hit(layout, layout.viewSwitch(), Button.VIEW);
                hit(layout, layout.shutter(), Button.SHUTTER);
                hit(layout, layout.exit(), Button.EXIT);
                assertEquals(Button.LIVE, layout.buttonAt(layout.width() / 2, layout.height() / 2));
            }
            hit(ui, ui.gear(), Button.GEAR);
            hit(ui, ui.drive(), Button.DRIVE);
            hit(ui, ui.size(), Button.SIZE);
            hit(ui, ui.aid(0), Button.DISPLAY);
            hit(ui, ui.aid(1), Button.GRID);
            hit(ui, ui.aid(2), Button.FORMAT);
            for (var box : new RearLayout.Box[]{ui.gear(), ui.drive(), ui.size(), ui.aid(0), ui.aid(1), ui.aid(2)})
                hit(full, box, Button.LIVE);
        }
    }

    private static void hit(RearLayout layout, RearLayout.Box box, Button expected) {
        assertTrue(box.w() > 0 && box.h() > 0);
        for (double x : new double[]{box.x(), box.x() + box.w() / 2.0, box.x() + box.w() - .01}) {
            for (double y : new double[]{box.y(), box.y() + box.h() / 2.0, box.y() + box.h() - .01}) {
                assertNull(layout.at(x, y));
                assertEquals(expected, layout.buttonAt(x, y));
            }
        }
    }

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
