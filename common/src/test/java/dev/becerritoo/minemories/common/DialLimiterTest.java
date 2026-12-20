package dev.becerritoo.minemories.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DialLimiterTest {
    @Test void rapidClicksCanArriveTogetherButSustainedScrollingIsBounded() {
        var client = new DialLimiter(5);
        var server = new DialLimiter(8);
        for (int i = 0; i < 5; i++) {
            assertTrue(client.take(i * 1_000_000L));
            assertTrue(server.take(100_000_000L));
        }
        assertFalse(client.take(49_999_999L));
        assertTrue(client.take(50_000_000L));
        assertFalse(client.take(50_000_001L));
        for (int i = 0; i < 3; i++) assertTrue(server.take(100_000_000L));
        assertFalse(server.take(100_000_000L));
        assertTrue(server.take(150_000_000L));
        for (int i = 0; i < 5; i++) assertTrue(client.take(10_000_000_000L));
        assertFalse(client.take(10_000_000_000L));
    }
}
