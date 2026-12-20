package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Protocol.RearAction;
import dev.becerritoo.minemories.common.Protocol.RearHint;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RearRequestTest {
    @Test void onlyOneMatchingShutterConfirmationCanReleaseTheScreen() {
        var request = new RearRequest();
        assertFalse(request.accept(RearHint.READY));
        assertFalse(request.accept(RearHint.SHOOTING));
        assertTrue(request.await(RearAction.SHOOT, 0));
        assertTrue(request.busy());
        assertFalse(request.accept(RearHint.NO_FILTER));
        assertTrue(request.shooting());
        assertTrue(request.accept(RearHint.SHOOTING));
        assertFalse(request.busy());
        assertFalse(request.accept(RearHint.SHOOTING));
    }

    @Test void deniedShutterUnlocksControlsAndPanelCannotArmAShot() {
        var request = new RearRequest();
        request.accept(RearHint.READY);
        for (var reason : new RearHint[]{RearHint.SNEAK, RearHint.UNAVAILABLE, RearHint.EXPIRED}) {
            assertTrue(request.await(RearAction.SHOOT, 0));
            assertFalse(request.accept(reason));
            assertFalse(request.busy());
        }
        assertTrue(request.await(RearAction.PANEL, 50));
        assertFalse(request.accept(RearHint.SHOOTING));
        assertFalse(request.expired(4_000_000_049L));
        assertTrue(request.expired(4_000_000_050L));
    }

    @Test void olderPaperDoesNotBlockWaitingForAnUnknownReply() {
        var request = new RearRequest();
        assertFalse(request.await(RearAction.PANEL, 0));
        assertFalse(request.await(RearAction.SHOOT, 0));
        assertFalse(request.busy());
    }
}
