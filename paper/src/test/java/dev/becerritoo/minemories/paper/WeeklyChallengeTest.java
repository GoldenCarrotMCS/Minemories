package dev.becerritoo.minemories.paper;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeeklyChallengeTest {
    @Test
    void weekKeyUsesIsoWeekAndCurrentThemeIsDeterministic() {
        Instant instant = Instant.parse("2026-12-25T12:00:00Z");
        assertEquals(WeeklyChallenge.weekKey(instant), WeeklyChallenge.weekKey(instant));
        assertTrue(WeeklyChallenge.weekKey(instant).matches("\\d{4}-W\\d{2}"));
        assertEquals(WeeklyChallenge.current(instant), WeeklyChallenge.current(instant));
    }

    @Test
    void environmentThemesMatchExpectedBiomesAndWeather() {
        assertTrue(new WeeklyChallenge("x", "", "", 1, 1, WeeklyChallenge.Kind.FOREST)
                .matches("minecraft:dark_forest · 晴朗", 0));
        assertTrue(new WeeklyChallenge("x", "", "", 1, 1, WeeklyChallenge.Kind.RAIN)
                .matches("minecraft:plains · 降水", 0));
        Instant night = ZonedDateTime.of(LocalDate.of(2026, 12, 25), LocalTime.of(23, 0),
                ZoneId.systemDefault()).toInstant();
        assertTrue(new WeeklyChallenge("x", "", "", 1, 1, WeeklyChallenge.Kind.NIGHT)
                .matches("minecraft:plains · 晴朗", night.toEpochMilli()));
    }
}
