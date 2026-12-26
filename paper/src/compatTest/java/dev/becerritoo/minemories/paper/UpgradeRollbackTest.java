package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.PhotoProfile;
import dev.becerritoo.minemories.common.Video;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** CI 将 dev.56 的两份原始存储类仅改类名后加入测试源集，读写同一份临时存档。 */
class UpgradeRollbackTest {
    @TempDir Path folder;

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
            assertTrue(current.claimCommission(owner, "daily"));
            assertTrue(current.acceptCommission(owner, key));
            assertTrue(current.completeCareer(owner, key, photo, System.currentTimeMillis(), award));
            assertTrue(current.claimCommission(owner, key));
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
            assertFalse(current.claimCommission(owner, key));
            assertTrue(current.negative(photo).isPresent());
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
