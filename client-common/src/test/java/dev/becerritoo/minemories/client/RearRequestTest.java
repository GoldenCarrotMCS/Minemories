package dev.becerritoo.minemories.client;

import dev.becerritoo.minemories.common.Protocol;
import dev.becerritoo.minemories.common.Protocol.RearAction;
import dev.becerritoo.minemories.common.Protocol.RearHint;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RearRequestTest {
    @Test void onlyOneMatchingShutterConfirmationCanReleaseTheScreen() {
        var request = new RearRequest();
        assertFalse(request.accept(RearHint.READY));
        assertFalse(request.accept(RearHint.SHOOTING));
        assertFalse(request.closeAfterSend(RearAction.SHOOT, 0, () -> true));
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
            assertFalse(request.closeAfterSend(RearAction.SHOOT, 0, () -> true));
            assertTrue(request.shooting());
            assertFalse(request.accept(reason));
            assertFalse(request.busy());
        }
        assertFalse(request.closeAfterSend(RearAction.PANEL, 50, () -> true));
        assertFalse(request.acceptTrigger(42, "nonce.rear42", 51));
        assertFalse(request.accept(RearHint.SHOOTING));
        assertFalse(request.expired(4_000_000_049L));
        assertTrue(request.expired(4_000_000_050L));
    }

    @Test void olderPaperDoesNotBlockWaitingForAnUnknownReply() {
        var request = new RearRequest();
        assertTrue(request.closeAfterSend(RearAction.PANEL, 0, () -> true));
        assertTrue(request.closeAfterSend(RearAction.SHOOT, 0, () -> true));
        assertFalse(request.closeAfterSend(RearAction.SHOOT, 0, () -> false));
        assertFalse(request.busy());
    }

    @Test void loadedButtonSendsOneShutterAndHandlesImmediateReply() throws Exception {
        var request = new RearRequest();
        request.accept(RearHint.READY);
        assertEquals(RearAction.PANEL, RearRequest.shutterAction(0));
        var action = RearRequest.shutterAction(1);
        var packet = Protocol.decodeRearControl(new Protocol.RearControl(42, 3, action, null).encode());
        assertEquals(RearAction.SHOOT, packet.action());
        var reply = Protocol.decodeRearNotice(new Protocol.RearNotice(packet.session(), RearHint.SHOOTING).encode());
        assertFalse(request.closeAfterSend(action, 0, () -> {
            assertTrue(request.shooting());
            assertFalse(request.closeAfterSend(action, 1, () -> fail("重复点击不应发包")));
            assertTrue(request.accept(reply.hint()));
            return true;
        }));
        assertFalse(request.busy());
        assertFalse(request.acceptTrigger(42, "nonce.rear42", 2));
    }

    @Test void failedSendUnlocksAndOnlyMatchingTriggerCanReplaceMissingNotice() {
        var request = new RearRequest();
        request.accept(RearHint.READY);
        assertFalse(request.closeAfterSend(RearAction.SHOOT, 0, () -> false));
        assertFalse(request.busy());
        assertFalse(request.closeAfterSend(RearAction.SHOOT, 1, () -> true));
        assertFalse(request.acceptTrigger(42, "nonce", 2));
        assertFalse(request.acceptTrigger(42, "nonce.rear142", 2));
        assertTrue(request.acceptTrigger(42, "nonce.rear42", 3));
        assertFalse(request.accept(RearHint.SHOOTING));
        assertFalse(request.busy());
        assertFalse(request.closeAfterSend(RearAction.SHOOT, 10, () -> true));
        assertFalse(request.acceptTrigger(42, "nonce.rear42", 4_000_000_010L));
    }
}
