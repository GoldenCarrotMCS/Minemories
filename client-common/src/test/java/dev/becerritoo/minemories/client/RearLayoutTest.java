package dev.becerritoo.minemories.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.becerritoo.minemories.common.Protocol.Dial;
import dev.becerritoo.minemories.client.RearLayout.Button;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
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
                    assertEquals(b.contains(x, y), layout.shutterPress(InputConstants.MOUSE_BUTTON_LEFT, x, y));
                    assertFalse(layout.shutterPress(InputConstants.MOUSE_BUTTON_RIGHT, x, y));
                }
                assertFalse(layout.shutterPress(InputConstants.MOUSE_BUTTON_LEFT, b.x(), b.y() - .01));
                assertFalse(layout.shutterPress(InputConstants.MOUSE_BUTTON_LEFT, b.x(), b.y() + b.h()));
            }
        }
    }

    @Test void realMouseButtonsSeparateTurningFocusAndMeteringInBothViews() {
        var rear = RearLayout.fit(641, 359);
        for (var layout : new RearLayout[]{rear, rear.fullScreen()}) {
            double x = layout.width() / 2.0, y = layout.height() / 2.0;
            assertEquals(Button.LIVE, layout.press(InputConstants.MOUSE_BUTTON_LEFT, x, y));
            assertEquals(Button.FOCUS, layout.press(InputConstants.MOUSE_BUTTON_RIGHT, x, y));
            assertEquals(Button.AE_LOCK, layout.press(InputConstants.MOUSE_BUTTON_MIDDLE, x, y));
            assertEquals(Button.NONE, layout.press(InputConstants.MOUSE_BUTTON_4, x, y));
            var shutter = layout.shutter();
            x = shutter.x() + shutter.w()/2.0;
            assertEquals(Button.SHUTTER, layout.press(InputConstants.MOUSE_BUTTON_LEFT, x, shutter.y()));
            assertEquals(Button.NONE, layout.press(InputConstants.MOUSE_BUTTON_RIGHT, x, shutter.y()));
            assertEquals(Button.NONE, layout.press(InputConstants.MOUSE_BUTTON_MIDDLE, x, shutter.y()));
            assertFalse(layout.shutterPress(InputConstants.MOUSE_BUTTON_LEFT, x, y));
        }
    }

    @Test void draggingAcrossShutterAndReleasingInOneFrameGivesTheSameTurnAsSeveralFrames() {
        var rear = RearLayout.fit(640, 360);
        var left = new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0);
        for (var layout : new RearLayout[]{rear, rear.fullScreen()}) {
            var down = new MouseButtonEvent(270, 145, left);
            var move = new MouseButtonEvent(285.5, 218.75, left);
            var up = new MouseButtonEvent(layout.shutter().x() + 5, layout.shutter().y() + 4, left);
            assertEquals(Button.LIVE, layout.press(down.button(), down.x(), down.y()));
            assertTrue(layout.shutter().contains(up.x(), up.y()));
            var direct = layout.drag(down, up, 35);
            var first = layout.drag(down, move, 35);
            var last = layout.drag(move, up, 35);
            assertTrue(direct.horizontal() > 0 && direct.vertical() != 0);
            assertEquals(direct.horizontal(), first.horizontal() + last.horizontal(), 1e-9);
            assertEquals(direct.vertical(), first.vertical() + last.vertical(), 1e-9);
            assertEquals(new RearLayout.Turn(0, 0), layout.drag(up, up, 35));
            assertTrue(layout.drag(up, down, 35).horizontal() < 0);
        }
    }

    @Test void leftAndRightStepInOppositeDirectionsOnlyOnAdjustableControls() {
        var layout = RearLayout.fit(427, 240);
        assertEquals(1, RearLayout.step(InputConstants.MOUSE_BUTTON_LEFT));
        assertEquals(-1, RearLayout.step(InputConstants.MOUSE_BUTTON_RIGHT));
        assertEquals(0, RearLayout.step(InputConstants.MOUSE_BUTTON_MIDDLE));
        for (var box : new RearLayout.Box[]{layout.drive(), layout.size()}) {
            assertEquals(layout.buttonAt(box.x(), box.y()), layout.press(InputConstants.MOUSE_BUTTON_RIGHT, box.x(), box.y()));
            assertEquals(Button.NONE, layout.press(InputConstants.MOUSE_BUTTON_MIDDLE, box.x(), box.y()));
        }
        assertEquals(Button.NONE, layout.press(InputConstants.MOUSE_BUTTON_RIGHT, layout.gear().x(), layout.gear().y()));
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
            hit(ui, ui.file(), Button.FILE);
            hit(ui, ui.wheel(), Button.WHEEL);
            var pad = new Button[]{Button.UP, Button.LEFT, Button.OK, Button.RIGHT, Button.DOWN};
            for (int i = 0; i < 5; i++) hit(ui, ui.pad(i), pad[i]);
            for (var box : new RearLayout.Box[]{ui.gear(), ui.drive(), ui.size(), ui.aid(0), ui.aid(1), ui.aid(2), ui.wheel()}) {
                var target = full.buttonAt(box.x()+box.w()/2., box.y()+box.h()/2.);
                assertTrue(target == Button.LIVE || target == Button.SHUTTER || target == Button.EXIT);
            }
        }
    }

    private static void hit(RearLayout layout, RearLayout.Box box, Button expected) {
        assertTrue(box.w() > 0 && box.h() > 0);
        for (double x : new double[]{box.x(), box.x() + box.w() / 2.0, box.x() + box.w() - .01}) {
            for (double y : new double[]{box.y(), box.y() + box.h() / 2.0, box.y() + box.h() - .01}) {
                assertNull(layout.at(x, y));
                assertEquals(expected, layout.buttonAt(x, y));
                assertEquals(expected, layout.press(InputConstants.MOUSE_BUTTON_LEFT, x, y));
            }
        }
    }

    @Test void everyDialIsReachableOutsideTheLiveImageAndShutter() {
        for (var ui : new RearLayout[]{RearLayout.fit(320, 240), RearLayout.fit(854, 480)}) {
            var seen = EnumSet.noneOf(Dial.class);
            var live = ui.live();
            assertEquals(.88, ui.frame().w() / (double) ui.width(), .005);
            assertTrue(live.w() > .59 * ui.width());
            for (var page : new RearLayout[]{ui, ui.nextPage()}) {
                for (int i = 0; i < 8; i++) {
                    var key = page.dial(i);
                    assertTrue(key.y() + key.h() <= live.y() || key.y() >= live.y() + live.h());
                    int x = key.x()+key.w()/2, y = key.y()+key.h()/2;
                    assertEquals(Button.NONE, page.buttonAt(x,y));
                    assertTrue(seen.add(page.at(x,y)));
                }
            }
            assertEquals(EnumSet.allOf(Dial.class), seen);
            assertNull(ui.at(ui.width() / 2, ui.height() / 2));
            assertTrue(live.x() + live.w() < ui.shutter().x());
            assertEquals(live.w() * (double) ui.height() / ui.width(), live.h(), 1);
        }
    }

    @Test void fullScreenHidesBothDialBanksAndUsesTheWholeFrame() {
        var rear = RearLayout.fit(480, 270);
        var full = rear.fullScreen();
        assertEquals(new RearLayout.Box(0, 0, 480, 270), full.live());
        for (var key : new RearLayout.Box[]{rear.dial(1), rear.dial(7)}) {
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
