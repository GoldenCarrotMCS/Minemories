package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** CI 将 dev.56 至 dev.58 的原始存储类仅改类名后加入测试源集，读写同一份临时存档。 */
class UpgradeRollbackTest {
    @TempDir Path folder;

    @Test void exhibitionOwnershipSurvivesRollbackAndOldWritesStayCropped() throws Exception {
        UUID owner = UUID.randomUUID(), photo = UUID.randomUUID(), oldPhoto = UUID.randomUUID();
        var pixels = new byte[16384];
        try (var current = new CameraStore(folder.toFile())) {
            current.savePrint(photo, 1, pixels, 1, 0, 0,
                    new CameraStore.ShotInfo("Tester", 1, "forest", PhotoProfile.CLEAR, null, owner));
        }
        try (var old = new Dev56CameraStore(folder.toFile())) {
            assertEquals("Tester", old.archive(photo).orElseThrow().info().author());
            old.saveNegative(new Dev56CameraStore.Negative(oldPhoto, pixels, "Tester", "A", FilmStock.MONO),
                    new Dev56CameraStore.ShotInfo("Tester", 2, "forest", PhotoProfile.CLEAR));
        }
        try (var current = new CameraStore(folder.toFile())) {
            assertTrue(current.develop(oldPhoto, 2));
            assertTrue(current.exhibit(1, owner, "Renamed").orElseThrow().full());
            assertFalse(current.exhibit(2, owner, "Tester").orElseThrow().full());
            assertTrue(current.exhibit(1, UUID.randomUUID(), "Tester").isEmpty());
        }
    }

    @Test void oldAndNewStoresCanTakeTurnsWithoutRestoringSpentRewards() {
        UUID owner = UUID.randomUUID(), camera, photo;
        String key = "2026-12-31-career";
        var award = new CameraStore.Award(Career.Subject.ANIMAL, new Career.Grade(35, 35, 25), 5);
        try (var old = new Dev56CameraStore(folder.toFile())) {
            var body = old.createCamera(64);
            camera = body.id();
            var roll = old.createRoll(8, FilmStock.MONO);
            var loaded = old.attach(camera, body.revision(), roll.id(), roll.revision(), 1).camera();
            var first = old.reserveShot(camera, loaded.revision(), true);
            photo = first.photoId();
            old.saveNegative(new Dev56CameraStore.Negative(photo, new byte[16384], "Tester", "A", FilmStock.MONO),
                    new Dev56CameraStore.ShotInfo("Tester", 1L, "forest", PhotoProfile.CLEAR));
            assertTrue(old.acceptCommission(owner, "daily"));
            assertTrue(old.completeCommission(owner, "daily"));
        }
        try (var current = new CameraStore(folder.toFile())) {
            assertEquals(7, current.remainingExposures(camera));
            assertEquals(FilmStock.MONO, current.negative(photo).orElseThrow().stock());
            assertEquals("Tester", current.archive(photo).orElseThrow().info().author());
            assertTrue(current.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, "daily", 2), null));
            assertTrue(current.acceptCommission(owner, key));
            assertTrue(current.completeCareer(owner, key, photo, System.currentTimeMillis(), award));
            assertTrue(current.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5), null));
            var second = current.reserveShot(camera, current.camera(camera).orElseThrow().revision(), true);
            assertTrue(second.success());
        }
        try (var old = new Dev56CameraStore(folder.toFile())) {
            assertFalse(old.claimCommission(owner, "daily"));
            assertEquals(6, old.remainingExposures(camera));
            assertEquals(2, old.camera(camera).orElseThrow().shutterCount());
            assertTrue(old.negative(photo).isPresent());
            assertTrue(old.reserveShot(camera, old.camera(camera).orElseThrow().revision(), true).success());
        }
        try (var current = new CameraStore(folder.toFile())) {
            assertEquals(5, current.remainingExposures(camera));
            assertEquals(award, current.award(owner, key).orElseThrow());
            assertFalse(current.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5), null));
            assertTrue(current.negative(photo).isPresent());
        }
    }

    @Test void dev57RecognizesPendingClaimsAndPreservesRecoveryAcrossRollback() {
        UUID owner = UUID.randomUUID();
        String key = "2026-12-25-career";
        var first = new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5);
        try (var old = new Dev57CameraStore(folder.toFile())) {
            assertTrue(old.acceptCommission(owner, key));
            var award = new Dev57CameraStore.Award(Career.Subject.ANIMAL, new Career.Grade(35, 35, 25), 5);
            assertTrue(old.completeCareer(owner, key, UUID.randomUUID(), System.currentTimeMillis(), award));
            assertTrue(old.acceptCommission(owner, "paid"));
            assertTrue(old.completeCommission(owner, "paid"));
            assertTrue(old.claimCommission(owner, "paid"));
        }
        try (var current = new CameraStore(folder.toFile())) {
            assertTrue(current.payouts.review(1).isEmpty());
            assertTrue(current.commissionState(owner, "paid").claimed());
            assertEquals(5, current.award(owner, key).orElseThrow().gold());
            assertTrue(current.payouts.reserve(first, null));
        }
        try (var old = new Dev57CameraStore(folder.toFile())) {
            assertTrue(old.commissionState(owner, key).claimed());
            assertFalse(old.claimCommission(owner, key));
            assertEquals(5, old.award(owner, key).orElseThrow().gold());
            assertTrue(old.acceptCommission(owner, "pro"));
            assertTrue(old.completeCommission(owner, "pro"));
        }
        try (var current = new CameraStore(folder.toFile())) {
            assertTrue(current.commissionState(owner, "pro").completed());
            assertEquals(first, current.payouts.review(1).getFirst());
            assertTrue(current.payouts.resolve(first.id(), PayoutLedger.Outcome.READY, "operator"));
        }
        try (var old = new Dev57CameraStore(folder.toFile())) {
            assertFalse(old.claimCommission(owner, key));
        }
        try (var current = new CameraStore(folder.toFile())) {
            assertEquals(first, current.payouts.ready(owner, true).getFirst());
            var replacement = new PayoutLedger.Ticket(UUID.randomUUID(), owner, key, 5);
            assertTrue(current.payouts.reserve(replacement, first.id()));
            assertTrue(current.payouts.resolve(replacement.id(), PayoutLedger.Outcome.PAID, "system"));
        }
    }

    @Test void cinemaFallsBackTo02AndKeepsItsIdentityWhenUpgradedAgain() {
        UUID camera;
        try (var current = new CameraStore(folder.toFile())) {
            var cinema = current.createCamera(40, CameraBody.Model.MIRA_C);
            camera = cinema.id();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_C, 96, 0), cinema.body());
            assertEquals(cinema, current.camera(camera).orElseThrow());
            assertTrue(current.service(camera, cinema.revision(), CameraBody.Service.UPGRADE).isEmpty());
            var roll = current.createRoll(6);
            var loaded = current.attach(camera, cinema.revision(), roll.id(), roll.revision(), 1).camera();
            assertTrue(current.reserveShot(camera, loaded.revision(), true).success());
        }
        try (var old = new Dev58CameraStore(folder.toFile())) {
            var compatible = old.camera(camera).orElseThrow();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_02, 95, 1), compatible.body());
            var charged = old.service(camera, compatible.revision(), CameraBody.Service.CHARGE).orElseThrow();
            assertTrue(old.reserveShot(camera, charged.revision(), true).success());
        }
        try (var current = new CameraStore(folder.toFile())) {
            var cinema = current.camera(camera).orElseThrow();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_C, 95, 2), cinema.body());
            assertEquals(4, current.remainingExposures(camera));
            var cleared = current.service(camera, cinema.revision(), CameraBody.Service.CARD).orElseThrow();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_C, 95, 0), cleared.body());
        }
        try (var old = new Dev58CameraStore(folder.toFile())) {
            assertEquals(CameraBody.Model.MIRA_02, old.camera(camera).orElseThrow().body().model());
        }
    }

    @Test void sixtyFpsMoviesAreReadableInBothDirections() throws Exception {
        var old = new Dev56VideoLibrary(folder);
        var current = new VideoLibrary(folder);
        var owner = UUID.randomUUID();
        var id = UUID.randomUUID();
        var jpeg = Video.jpeg(new BufferedImage(Video.WIDTH, Video.HEIGHT, BufferedImage.TYPE_INT_RGB));
        var packet = new Video(Video.UPLOAD, id, 0, jpeg);
        var before = new Dev56VideoLibrary.Upload(id, 1, 60);
        assertTrue(before.add(packet));
        old.save(new Dev56VideoLibrary.Clip(owner, id), before);
        var clip = current.scan().get(id);
        assertEquals(60, current.load(clip).fps());
        var after = new VideoLibrary.Upload(id, 1, 60);
        assertTrue(after.add(packet));
        var second = new VideoLibrary.Clip(owner, UUID.randomUUID());
        current.save(second, after);
        var movie = old.load(old.scan().get(second.id()));
        assertEquals(60, movie.fps());
        assertEquals(Video.HEIGHT, Video.read(movie.frames()[0]).getHeight());
    }
}
