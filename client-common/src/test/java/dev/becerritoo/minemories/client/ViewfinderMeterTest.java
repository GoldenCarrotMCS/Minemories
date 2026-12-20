package dev.becerritoo.minemories.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ViewfinderMeterTest {
    @Test
    void lifecycleAllowsOnlyOneReadbackAndFinishesTheMatchingRequest() {
        var idle = ViewfinderMeter.MeterLifecycle.idle();
        var reading = idle.start(100, 200);

        assertTrue(reading.reading());
        assertEquals(1, reading.requestId());
        assertFalse(reading.canStart(100));
        assertEquals(reading, reading.finish(99));

        var finished = reading.finish(reading.requestId());
        assertFalse(finished.reading());
        assertTrue(finished.canStart(300));
    }

    @Test
    void exitInvalidatesCallbacksButKeepsInFlightReadUntilFinally() {
        var reading = ViewfinderMeter.MeterLifecycle.idle().start(100, 200);
        var exited = reading.exit();

        assertTrue(exited.reading());
        assertNotEquals(reading.generation(), exited.generation());
        assertEquals(exited, exited.finish(reading.requestId() - 1));
        var finished = exited.finish(reading.requestId());
        assertFalse(finished.reading());

        var reentered = finished.start(500, 200);
        assertTrue(reentered.reading());
        assertTrue(reentered.requestId() > reading.requestId());
    }

    @Test
    void failureEntersBackoffAndTheNextAttemptCanRecover() {
        var reading = ViewfinderMeter.MeterLifecycle.idle().start(100, 200);
        var failed = reading.fail(reading.requestId(), 1_000, 500);

        assertFalse(failed.reading());
        assertFalse(failed.canStart(1_499));
        assertTrue(failed.canStart(1_500));
    }
}
