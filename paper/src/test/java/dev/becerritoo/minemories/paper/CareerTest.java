package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.*;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CareerTest {
    private static PhotoProfile photo(int dm, int ev) {
        return new PhotoProfile(PhotoProfile.Lens.CLEAR, ev, 0, 0, false, Optics.STANDARD, FilmStock.INSTANT,
                new CaptureSettings(CaptureSettings.Meter.CENTER, 5500, CaptureSettings.Focus.MF, dm));
    }

    @Test void sizeDepthAndExposureAreIndependentAndBounded() {
        assertEquals(new Career.Grade(40, 35, 25), Career.grade(photo(30, 0), .40, 3));
        assertEquals(20, Career.grade(photo(30, 0), .125, 3).composition());
        assertEquals(20, Career.grade(photo(30, 0), 1.4, 3).composition());
        assertEquals(0, Career.grade(photo(10, 0), .40, 10).focus());
        assertEquals(13, Career.grade(photo(30, -4), .40, 3).exposure());
        assertEquals(13, Career.grade(photo(30, 4), .40, 3).exposure());
        assertThrows(IllegalArgumentException.class, () -> Career.grade(photo(30, 0), Double.NaN, 3));
        assertThrows(IllegalArgumentException.class, () -> Career.grade(photo(30, 0), .3, 0));
    }

    @Test void checksOnlyVisibleTargetsInTheFiveFocusZones() {
        var forward = new org.bukkit.util.Vector(0, 0, 1);
        var subject = new CareerSubject.Target(org.bukkit.entity.Cow.class, 3, 1.5);
        var actors = new java.util.concurrent.atomic.AtomicInteger();
        var grade = CareerSubject.sample(photo(30, 0), Career.Subject.ANIMAL, forward, ray -> {
            actors.incrementAndGet();
            return ray.getX() > .1 && ray.getY() < -.1 ? subject : null;
        });
        assertEquals(100, grade.total());
        assertTrue(actors.get() <= 5);
        assertNull(CareerSubject.sample(photo(30, 0), Career.Subject.VILLAGER, forward, ray -> subject));
        assertNull(CareerSubject.sample(photo(30, 0), Career.Subject.ANIMAL, forward, ray -> null));
        assertNull(CareerSubject.sample(photo(30, 0), Career.Subject.MOB, forward,
                ray -> new CareerSubject.Target(org.bukkit.entity.Player.class, 3, 1.8)));
        assertNull(CareerSubject.sample(photo(30, 0), Career.Subject.MOB, forward,
                ray -> new CareerSubject.Target(org.bukkit.entity.Zombie.class, -1, 1.8)));
        assertNotNull(CareerSubject.sample(photo(30, 0), Career.Subject.MONSTER, forward,
                ray -> new CareerSubject.Target(org.bukkit.entity.Zombie.class, 3, 1.8)));
    }

    @Test void rotationConfigAndThresholds() {
        var config = new YamlConfiguration();
        var rules = Career.Rules.load(config);
        var subjects = new HashSet<Career.Subject>();
        var start = LocalDate.of(2026, 12, 30);
        for (int i = 0; i < 4; i++) assertTrue(subjects.add(rules.subject(start.plusDays(i))));
        assertEquals(0, rules.reward(69));
        assertEquals(3, rules.reward(70));
        assertEquals(3, rules.reward(89));
        assertEquals(5, rules.reward(90));
        config.set("career.enabled", false);
        config.set("career.subject", "villager");
        config.set("career.min-score", 95);
        config.set("career.gold", 7);
        var fixed = Career.Rules.load(config);
        assertFalse(fixed.enabled());
        assertEquals(Career.Subject.VILLAGER, fixed.subject(start));
        assertEquals(0, fixed.reward(94));
        assertEquals(9, fixed.reward(95));
        for (String key : new String[]{"max-distance", "gold", "bonus", "min-score", "subject", "enabled"}) {
            config.set("career." + key, "invalid");
            assertThrows(IllegalArgumentException.class, () -> Career.Rules.load(config));
            config.set("career." + key, null);
        }
        config.set("career.gold", 64);
        assertThrows(IllegalArgumentException.class, () -> Career.Rules.load(config));
    }

    @Test void duplicatePhotoCannotFinishAnotherJobOrPayTwice(@TempDir Path folder) {
        UUID owner = UUID.randomUUID(), other = UUID.randomUUID(), photo = UUID.randomUUID();
        String key = Career.key(LocalDate.of(2026, 12, 30));
        var award = new CameraStore.Award(Career.Subject.MOB, new Career.Grade(40, 35, 25), 5);
        try (var db = new CameraStore(folder.toFile())) {
            assertFalse(db.completeCareer(owner, key, photo, Long.MAX_VALUE, award));
            assertTrue(db.acceptCommission(owner, key));
            assertTrue(db.acceptCommission(other, key));
            assertTrue(db.pendingCommissions(owner, 0, "daily", "pro", key).isEmpty());
            assertTrue(db.pendingCommissions(owner, Long.MAX_VALUE, "daily", "pro", key).contains(key));
            assertFalse(db.completeCareer(owner, key, photo, 0, award));
            assertFalse(db.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5), null));
            assertTrue(db.completeCareer(owner, key, photo, System.currentTimeMillis(), award));
            assertFalse(db.completeCareer(other, key, photo, Long.MAX_VALUE, award));
            assertFalse(db.commissionState(other, key).completed());
            assertTrue(db.award(other, key).isEmpty());
            assertFalse(db.completeCareer(owner, key, UUID.randomUUID(), Long.MAX_VALUE, award));
        }
        try (var db = new CameraStore(folder.toFile())) {
            assertEquals(award, db.award(owner, key).orElseThrow());
            assertTrue(db.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5), null));
            assertFalse(db.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5), null));
            assertFalse(db.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), other, key, 5), null));
        }
        try (var db = new CameraStore(folder.toFile())) {
            assertFalse(db.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5), null));
            assertFalse(db.acceptCommission(owner, key));
        }
    }
}
