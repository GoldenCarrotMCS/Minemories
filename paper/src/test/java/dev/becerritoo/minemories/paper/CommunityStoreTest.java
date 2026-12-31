package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.*;
import dev.becerritoo.minemories.paper.CommunityStore.Author;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CommunityStoreTest {
    @TempDir Path dir;
    private final Author alice = new Author(UUID.randomUUID(), "Alice");
    private final Author bob = new Author(UUID.randomUUID(), "Bob");
    private final LocalDate monday = LocalDate.of(2026, 12, 28);

    private CommunityStore at(CameraStore store, int days) {
        var instant = monday.plusDays(days).atStartOfDay(ZoneOffset.UTC).toInstant();
        return new CommunityStore(store, Clock.fixed(instant, ZoneOffset.ofHours(-8)));
    }

    private byte[] register(CameraStore store, Author author, int map) {
        var pixels = new byte[16384];
        Arrays.fill(pixels, (byte) (8 + map));
        var info = new CameraStore.ShotInfo(author.name(), 1234L, "plains",
                new PhotoProfile(PhotoProfile.Lens.AMBER, 0, 0, 0, false, Optics.STANDARD, FilmStock.DAYLIGHT), null, author.id());
        store.savePrint(UUID.randomUUID(), map, pixels, 1, 0, 0, info);
        return pixels;
    }

    @Test void issueIsAtomicAndOnlyPublishedPhotosSurviveAsPublicCopies() throws Exception {
        int first, second;
        try (var store = new CameraStore(dir.toFile())) {
            var news = at(store, 0);
            for (int i = 1; i <= 4; i++) register(store, alice, i);
            assertThrows(IllegalArgumentException.class, () -> news.submit(bob, 1, "冒名"));
            assertThrows(IllegalArgumentException.class, () -> news.submit(alice, 1, "§c"));
            first = news.submit(alice, 1, "归途");
            assertThrows(IllegalArgumentException.class, () -> news.submit(alice, 1, "重复"));
            second = news.submit(alice, 2, "夜景");
            int last = news.submit(alice, 3, "退稿");
            assertThrows(IllegalArgumentException.class, () -> news.submit(alice, 4, "第四篇"));
            assertThrows(IllegalArgumentException.class, () -> news.publish(List.of(first, 9999)));
            assertThrows(IllegalArgumentException.class, () -> news.publish(List.of(first, first)));
            assertThrows(IllegalArgumentException.class, () -> news.article(first, false));
            assertThrows(IllegalArgumentException.class, () -> news.issue(0));
            assertEquals(3, news.pending(1).size());
            assertEquals("归途", news.article(first, true).caption());
            news.reject(last);
            assertEquals(1, news.publish(List.of(second, first)));
            assertThrows(IllegalArgumentException.class, () -> news.reject(second));
            assertTrue(news.pending(1).isEmpty());
            assertTrue(store.consumeOriginal(1).consumed());
        }
        try (var store = new CameraStore(dir.toFile())) {
            var news = at(store, 1);
            assertEquals(1, news.issues(1).size());
            assertEquals(List.of(second, first), news.issue(1).stream().map(CommunityStore.Photo::number).toList());
            assertEquals(9, news.article(first, false).pixels()[0]);
            assertThrows(IllegalArgumentException.class, () -> news.publish(List.of(first)));
        }
    }

    @Test void capsulesAreBoundToRecipientAndUnlockAtUtcMidnightAcrossRestart() throws Exception {
        int photo, movie;
        UUID clip = UUID.randomUUID();
        try (var store = new CameraStore(dir.toFile())) {
            register(store, alice, 11);
            var boxes = at(store, 0);
            assertThrows(IllegalArgumentException.class, () -> boxes.seal(bob, 11, null, alice.id(), monday.plusDays(1)));
            assertThrows(IllegalArgumentException.class, () -> boxes.seal(alice, 11, null, bob.id(), monday));
            assertThrows(IllegalArgumentException.class, () -> boxes.seal(alice, 11, null, bob.id(), monday.plusYears(6)));
            photo = boxes.seal(alice, 11, null, bob.id(), monday.plusDays(1));
            movie = boxes.seal(alice, -1, clip, bob.id(), monday.plusDays(2));
            boxes.seal(alice, 11, null, alice.id(), monday.plusDays(3));
            assertThrows(IllegalArgumentException.class, () -> boxes.seal(alice, 11, null, bob.id(), monday.plusDays(4)));
            assertThrows(IllegalArgumentException.class, () -> boxes.open(bob.id(), photo));
            assertEquals(2, boxes.inbox(bob.id(), 1).size());
            assertFalse(boxes.inbox(bob.id(), 1).toString().contains(clip.toString()));
        }
        try (var store = new CameraStore(dir.toFile())) {
            var tomorrow = at(store, 1);
            assertThrows(IllegalArgumentException.class, () -> tomorrow.open(alice.id(), photo));
            assertEquals(19, tomorrow.open(bob.id(), photo).pixels()[0]);
            assertThrows(IllegalArgumentException.class, () -> tomorrow.open(bob.id(), movie));
            var opened = at(store, 2).open(bob.id(), movie);
            assertEquals(clip, opened.clip());
            assertEquals(alice.id(), opened.owner());
            assertNull(opened.pixels());
        }
    }

    @Test void weeklyVotingIsAnonymousUntilRolloverAndTourUsesSnapshots() throws Exception {
        int a, b;
        try (var store = new CameraStore(dir.toFile())) {
            register(store, alice, 1);
            register(store, bob, 2);
            var signup = at(store, 3);
            assertEquals(monday, signup.round().monday());
            assertThrows(IllegalArgumentException.class, () -> signup.enter(bob, 1));
            a = signup.enter(alice, 1);
            b = signup.enter(bob, 2);
            assertThrows(IllegalArgumentException.class, () -> signup.enter(alice, 1));
            assertThrows(IllegalArgumentException.class, () -> signup.vote(bob.id(), a));
            assertThrows(IllegalArgumentException.class, () -> signup.entry(a));
            var friday = at(store, 4);
            assertThrows(IllegalArgumentException.class, () -> friday.enter(alice, 1));
            assertEquals("匿名", friday.entry(a).byline());
            assertTrue(friday.ballot(1).stream().allMatch(item -> item.byline().equals("匿名") && item.pixels() == null));
            assertThrows(IllegalArgumentException.class, () -> friday.vote(alice.id(), a));
            friday.vote(alice.id(), b);
            assertTrue(friday.winners(1, true).isEmpty());
        }
        try (var store = new CameraStore(dir.toFile())) {
            assertThrows(IllegalArgumentException.class, () -> at(store, 6).vote(alice.id(), b));
            var next = at(store, 7);
            assertNotEquals(at(store, 0).round().theme(), next.round().theme());
            assertEquals("Alice", next.entry(a).byline());
            assertNull(next.winners(1, false).getFirst().pixels());
            var best = next.winners(1, true).getFirst();
            assertEquals("Bob", best.byline());
            assertEquals("1 票", best.caption());
            var slide = Gallery.festivalSlide(best, false);
            assertEquals(48, slide.standard().frames().length);
            assertNull(slide.hd());
            assertTrue(Gallery.Work.festival(best).label().contains("Bob"));
            assertThrows(IllegalArgumentException.class, () -> at(store, 11).vote(bob.id(), a));
            next.enter(alice, 1);
        }
    }
}
