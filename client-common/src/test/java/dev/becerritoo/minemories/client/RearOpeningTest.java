package dev.becerritoo.minemories.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RearOpeningTest {
    private static int open(RearOpening opening) {
        for (int i = 0; i < 4; i++) assertEquals(0, opening.tick(true, 0));
        int id = opening.tick(true, 0);
        assertNotEquals(0, id);
        return id;
    }

    @Test void quickUseBeforeSlotSyncAndRepeatedUseShareOneRequest() {
        var opening = new RearOpening();
        assertTrue(opening.use(true, false));
        int id = open(opening);
        for (int i = 0; i < 10; i++) {
            assertTrue(opening.use(true, false));
            assertEquals(0, opening.tick(true, i));
            assertEquals(id, opening.pending());
        }
        opening.released();
        assertTrue(opening.use(true, false));
        assertEquals(0, opening.tick(true, 20));
        assertTrue(opening.acknowledge(id, 21));
        assertFalse(opening.acknowledge(id, 22));
        assertTrue(opening.ownsInput());
        // Esc 后长按不弹回，释放再按可以重新打开同一台相机。
        assertTrue(opening.use(true, false));
        assertEquals(0, opening.tick(true, 23));
        opening.released();
        assertTrue(opening.use(true, false));
        assertEquals(id + 1, opening.tick(true, 24));
    }

    @Test void onlyAnUnconfirmedServerMayFallBackAndOnlyOnAFreshPress() {
        var opening = new RearOpening();
        int first = open(opening);
        assertTrue(opening.use(true, false));
        assertTrue(opening.expired(3_000_000_000L));
        assertFalse(opening.acknowledge(first, 3_000_000_000L));
        opening.timeout();
        assertTrue(opening.use(true, false));
        opening.released();
        assertFalse(opening.use(true, false));
        opening.changeHand();
        int second = open(opening);
        assertFalse(opening.acknowledge(first, 1));
        assertTrue(opening.acknowledge(second, 1));
        opening.changeHand();
        open(opening);
        opening.timeout();
        assertTrue(opening.ownsInput());
        assertTrue(opening.use(true, false));
        assertNotEquals(0, opening.tick(true, 4_000_000_000L));
        opening.disconnect();
        assertFalse(opening.ownsInput());
    }

    @Test void interruptedOpenDoesNotReplaceContainersOrReopenUntilRequested() {
        var opening = new RearOpening();
        int id = open(opening);
        opening.cancel();
        assertFalse(opening.acknowledge(id, 20));
        assertEquals(0, opening.tick(true, 21));
        opening.resume();
        int next = open(opening);
        opening.changeHand();
        assertFalse(opening.acknowledge(next, 30));
        assertNotEquals(next, open(opening));
    }

    @Test void delayedChannelRegistrationDoesNotStartSpyglassWhileOpening() {
        var opening = new RearOpening();
        assertTrue(opening.use(false, false));
        for (int i = 0; i < 19; i++) assertEquals(0, opening.tick(false, i));
        assertFalse(opening.channelMissing());
        assertTrue(opening.use(false, false));
        assertNotEquals(0, opening.tick(true, 20));
        assertFalse(opening.channelMissing());
        opening.released();
        assertTrue(opening.use(false, false));
        opening.disconnect();
        assertTrue(opening.use(false, false));
        for (int i = 0; i < 20; i++) assertEquals(0, opening.tick(false, i));
        assertTrue(opening.channelMissing());
        opening.cancel();
        assertTrue(opening.use(false, false));
        opening.released();
        assertFalse(opening.use(false, false));
    }

    @Test void sneakOnlyRoutesToEquipmentOnAFreshPress() {
        var opening = new RearOpening();
        assertFalse(opening.use(true, true));
        assertTrue(opening.use(true, false));
        assertTrue(opening.ownsInput());
        assertTrue(opening.use(true, true));
        int id = open(opening);
        assertTrue(opening.use(true, true));
        opening.released();
        assertFalse(opening.use(true, true));
        opening.cancel();
        assertFalse(opening.acknowledge(id, 1));
        assertEquals(0, opening.tick(true, 2));
    }
}
