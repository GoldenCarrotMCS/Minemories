package dev.becerritoo.minemories.paper;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhotoCommissionTest {
    @Test
    void dailyCommissionIsStableAndHasAKey() {
        Instant instant = Instant.parse("2026-12-25T12:00:00Z");
        PhotoCommission commission = PhotoCommission.current(instant);
        assertEquals(commission, PhotoCommission.current(instant));
        assertTrue(commission.key().startsWith("2026-12-25-"));
        assertFalse(commission.requirement().isBlank());
    }

    @Test
    void commissionConditionsMatchTheirEnvironment() {
        assertTrue(new PhotoCommission("x", "", "", "", 1, PhotoCommission.Kind.WATER)
                .matches("minecraft:river · 晴朗", 0));
        assertTrue(new PhotoCommission("x", "", "", "", 1, PhotoCommission.Kind.RAIN)
                .matches("minecraft:plains · 雷雨", 0));
        Instant night = ZonedDateTime.of(LocalDate.of(2026, 12, 25), LocalTime.of(22, 0),
                ZoneId.systemDefault()).toInstant();
        assertTrue(new PhotoCommission("x", "", "", "", 1, PhotoCommission.Kind.NIGHT)
                .matches("minecraft:plains · 晴朗", night.toEpochMilli()));
    }
}
