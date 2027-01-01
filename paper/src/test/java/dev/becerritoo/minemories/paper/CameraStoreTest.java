package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.PhotoProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CameraStoreTest {
    @TempDir
    Path temporary;

    @Test void digitalCaptureNeedsNoRollAndNeverSpendsTwice() {
        try (var store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(128);
            for (int i = 0; i < 24; i++) {
                var shot = store.reserveDigital(camera.id(), camera.revision(), true, true);
                assertTrue(shot.success());
                assertFalse(store.reserveDigital(camera.id(), camera.revision(), true, true).success());
                camera = shot.camera();
                assertEquals(i + 1, camera.body().used());
                assertEquals(47 - i, camera.body().charge());
                assertEquals(i + 1, camera.damage());
            }
            assertEquals(CameraStore.ShotStatus.FULL, store.reserveDigital(camera.id(), camera.revision(), true, true).status());
            camera = store.service(camera.id(), camera.revision(), CameraBody.Service.CARD).orElseThrow();
            assertTrue(store.recent(camera.id()).isEmpty());
            assertEquals(24, camera.body().charge());
            assertTrue(store.reserveDigital(camera.id(), camera.revision(), false, true).success());
        }
    }

    @Test void digitalShotsLeaveLoadedLegacyRollIntactEvenWithResourcesDisabled() {
        try (var store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(128);
            var roll = store.createRoll(12, FilmStock.MONO);
            camera = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 1).camera();
            var original = store.roll(roll.id()).orElseThrow();
            var first = store.reserveDigital(camera.id(), camera.revision(), true, true);
            assertTrue(first.success());
            var second = store.reserveDigital(camera.id(), first.camera().revision(), true, false);
            assertTrue(second.success());
            assertEquals(first.camera().body(), second.camera().body());
            assertEquals(2, second.camera().damage());
            assertEquals(1, store.recent(camera.id()).size());
            assertEquals(original, store.roll(roll.id()).orElseThrow());
            assertEquals(12, store.remainingExposures(camera.id()));
        }
    }

    @Test
    void migratesExistingCameraWithoutChangingItsRevision() throws Exception {
        UUID id = UUID.randomUUID(), roll = UUID.randomUUID();
        try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + temporary.resolve("cameras.db"));
             var sql = db.createStatement()) {
            sql.execute("""
                    CREATE TABLE cameras (id TEXT PRIMARY KEY, revision INTEGER NOT NULL, state TEXT NOT NULL,
                    damage INTEGER NOT NULL, shutter_count INTEGER NOT NULL, max_damage INTEGER NOT NULL,
                    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)
                    """);
            sql.execute("INSERT INTO cameras VALUES('" + id + "',9,'ACTIVE',3,6,64,1,1)");
            sql.execute("""
                    CREATE TABLE rolls (id TEXT PRIMARY KEY, revision INTEGER NOT NULL, state TEXT NOT NULL,
                    exposures INTEGER NOT NULL, capacity INTEGER NOT NULL, camera_id TEXT,
                    position INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)
                    """);
            sql.execute("INSERT INTO rolls VALUES('" + roll + "',7,'ACTIVE',6,8,'" + id + "',0,1,1)");
        }
        try (var store = new CameraStore(temporary.toFile())) {
            assertEquals(new CameraStore.CameraRecord(id, 9, "ACTIVE", 3, 6, 64, CameraBody.STANDARD),
                    store.camera(id).orElseThrow());
            assertTrue(store.recent(id).isEmpty());
            assertEquals(2, store.remainingExposures(id));
            var shot = store.reserveShot(id, 9, true);
            assertEquals(roll, shot.roll().id());
            assertEquals(FilmStock.INSTANT, shot.roll().stock());
            var upgrade = store.service(id, shot.camera().revision(), CameraBody.Service.UPGRADE).orElseThrow();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_02, 95, 1), upgrade.body());
            assertEquals(7, upgrade.shutterCount());
            assertEquals(4, upgrade.damage());
        }
        try (var store = new CameraStore(temporary.toFile())) {
            assertEquals(1, store.remainingExposures(id));
            var last = store.reserveShot(id, 11, true);
            assertTrue(last.rollConsumed());
            assertEquals(roll, last.roll().id());
            assertEquals(2, store.recent(id).size());
            assertEquals(CameraStore.ShotStatus.NO_FILM, store.reserveShot(id, 12, true).status());
            assertEquals(last.camera(), store.camera(id).orElseThrow());
        }
    }

    @Test
    void fullCardAndEmptyBatteryDoNotSpendFilmOrDamageAndCardChangeKeepsNegatives() {
        try (var store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(128);
            var roll = store.createRoll(64, FilmStock.MONO);
            camera = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 3).camera();
            for (int cycle = 0; cycle < 2; cycle++) {
                for (int frame = 1; frame <= 24; frame++) {
                    var shot = store.reserveShot(camera.id(), camera.revision(), false);
                    assertTrue(shot.success());
                    camera = shot.camera();
                    assertEquals(frame, camera.body().used());
                    assertEquals(48 - cycle * 24 - frame, camera.body().charge());
                    if (frame == 24) {
                        var id = shot.photoId();
                        var info = new CameraStore.ShotInfo("A", 1, "test", PhotoProfile.CLEAR);
                        store.saveNegative(new CameraStore.Negative(id, new byte[16384], "A", "B", FilmStock.MONO), info);
                        var recent = store.recent(camera.id());
                        assertEquals(5, recent.size());
                        assertEquals(12,store.cardPage(camera.id(),1,12).size());
                        assertEquals(12,store.cardPage(camera.id(),1,12).getFirst().slot());
                        assertEquals(1,store.cardPage(camera.id(),1,12).getLast().slot());
                        assertEquals(new CameraStore.Entry(24, FilmStock.MONO, null, true), recent.getFirst());
                        assertEquals(20, recent.getLast().slot());
                        if (cycle == 0) {
                            assertEquals(CameraStore.ShotStatus.FULL, store.reserveShot(camera.id(), camera.revision(), true).status());
                            assertEquals(camera, store.camera(camera.id()).orElseThrow());
                            assertEquals(shot.roll(), store.roll(roll.id()).orElseThrow());
                        }
                        camera = store.service(camera.id(), camera.revision(), CameraBody.Service.CARD).orElseThrow();
                        assertTrue(store.recent(camera.id()).isEmpty());
                        assertTrue(store.negative(id).isPresent());
                        assertEquals(info, store.archive(id).orElseThrow().info());
                        assertTrue(store.develop(id, 42 + cycle));
                        assertEquals(id, store.print(42 + cycle).orElseThrow().photoId());
                    }
                }
            }
            assertEquals(CameraStore.ShotStatus.EMPTY, store.reserveShot(camera.id(), camera.revision(), true).status());
            assertEquals(camera, store.camera(camera.id()).orElseThrow());
            assertEquals(48, store.roll(roll.id()).orElseThrow().exposures());
            var bypass = store.reserveShot(camera.id(), camera.revision(), true, false);
            assertTrue(bypass.success());
            assertEquals(49, bypass.roll().exposures());
            assertEquals(1, bypass.camera().damage());
            assertEquals(camera.body(), bypass.camera().body());
            assertTrue(store.service(camera.id(), camera.revision(), CameraBody.Service.CHARGE).isEmpty());
            camera = store.service(camera.id(), bypass.camera().revision(), CameraBody.Service.CHARGE).orElseThrow();
            assertEquals(CameraBody.STANDARD, camera.body());
            assertTrue(store.service(camera.id(), camera.revision(), CameraBody.Service.CHARGE).isEmpty());
        }
    }

    @Test
    void upgradeSurvivesRepairAndRestartWithRollAndIndexIntact() {
        CameraStore.CameraRecord repaired;
        try (var store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(16);
            var roll = store.createRoll(3);
            var attached = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 1);
            var shot = store.reserveShot(camera.id(), attached.camera().revision(), true);
            var upgraded = store.service(camera.id(), shot.camera().revision(), CameraBody.Service.UPGRADE).orElseThrow();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_02, 95, 1), upgraded.body());
            assertEquals(1, upgraded.damage());
            assertEquals(1, upgraded.shutterCount());
            assertTrue(store.service(camera.id(), upgraded.revision(), CameraBody.Service.UPGRADE).isEmpty());
            assertTrue(store.service(camera.id(), shot.camera().revision(), CameraBody.Service.CARD).isEmpty());
            repaired = store.repair(camera.id(), upgraded.revision(), 0).orElseThrow();
            assertEquals(upgraded.body(), repaired.body());
        }
        try (var store = new CameraStore(temporary.toFile())) {
            assertEquals(repaired, store.camera(repaired.id()).orElseThrow());
            assertEquals(2, store.remainingExposures(repaired.id()));
            assertEquals(1, store.recent(repaired.id()).size());
            assertTrue(store.destroyCamera(repaired.id(), repaired.revision()));
            assertTrue(store.recent(repaired.id()).isEmpty());
        }
    }

    @Test void secondGenerationProtectsLastNegativeAcrossCardChangeAndCameraLoss() {
        UUID photo;
        var info = new CameraStore.ShotInfo("A", 1, "test", PhotoProfile.CLEAR);
        try (var store = new CameraStore(temporary.toFile())) {
            var first = store.createCamera(128);
            var roll = store.createRoll(65, FilmStock.MONO);
            var loaded = store.attach(first.id(), first.revision(), roll.id(), roll.revision(), 1).camera();
            var camera = store.service(first.id(), loaded.revision(), CameraBody.Service.UPGRADE).orElseThrow();
            for (int i = 0; i < 62; i++) camera = store.reserveShot(first.id(), camera.revision(), false).camera();
            assertEquals(2, camera.body().free());
            assertTrue(camera.body().problem(StudioMode.BURST.prints()) != null);
            camera = store.reserveShot(first.id(), camera.revision(), true).camera();
            var last = store.reserveShot(first.id(), camera.revision(), true);
            camera = last.camera();
            assertEquals(new CameraBody(CameraBody.Model.MIRA_02, 32, 64), camera.body());
            photo = last.photoId();
            store.saveNegative(new CameraStore.Negative(photo, new byte[16384], "A", "B", FilmStock.MONO), info);
            assertEquals(CameraStore.ShotStatus.FULL, store.reserveShot(first.id(), camera.revision(), true).status());
            assertEquals(camera, store.camera(first.id()).orElseThrow());
            assertEquals(1, store.remainingExposures(first.id()));
            var other = store.createCamera(8);
            var secondRoll = store.createRoll(1);
            other = store.attach(other.id(), other.revision(), secondRoll.id(), secondRoll.revision(), 1).camera();
            other = store.reserveShot(other.id(), other.revision(), true).camera();
            var changed = store.service(first.id(), camera.revision(), CameraBody.Service.CARD).orElseThrow();
            assertTrue(store.service(first.id(), camera.revision(), CameraBody.Service.CARD).isEmpty());
            assertTrue(store.recent(first.id()).isEmpty());
            assertEquals(1, store.recent(other.id()).size());
            assertTrue(store.destroyCamera(first.id(), changed.revision()));
        }
        try (var store = new CameraStore(temporary.toFile())) {
            store.savePrint(UUID.randomUUID(), 7, new byte[16384]);
            assertThrows(IllegalStateException.class, () -> store.develop(photo, 7));
            assertEquals("B", store.negative(photo).orElseThrow().caption());
            assertTrue(store.develop(photo, 8));
            assertFalse(store.develop(photo, 9));
            assertEquals(new CameraStore.Archive(info, 8), store.archive(photo).orElseThrow());
        }
    }

    @Test void cardDoesNotAdvertiseConsumedOrReassignedOriginalMaps() {
        try (var store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(8);
            var roll = store.createRoll(1);
            var loaded = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 1).camera();
            var shot = store.reserveShot(camera.id(), loaded.revision(), true);
            var info = new CameraStore.ShotInfo("A", 1, "test", PhotoProfile.CLEAR);
            store.savePrint(shot.photoId(), 42, new byte[16384], 1, 0, 0, info);
            assertEquals(new CameraStore.Entry(1, FilmStock.INSTANT, 42, false), store.recent(camera.id()).getFirst());
            assertTrue(store.consumeOriginal(42).consumed());
            var consumed = new CameraStore.Entry(1, FilmStock.INSTANT, null, false);
            assertEquals(consumed, store.recent(camera.id()).getFirst());
            store.savePrint(UUID.randomUUID(), 42, new byte[16384]);
            assertEquals(consumed, store.recent(camera.id()).getFirst());
            assertEquals(42, store.archive(shot.photoId()).orElseThrow().originalMap());
        }
    }

    @Test
    void advancesRevisionsAndRejectsAStaleCopy() {
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(64);
            var roll = store.createRoll(12);
            var attachment = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 3);
            assertTrue(attachment.success());

            var first = store.reserveShot(camera.id(), attachment.camera().revision(), true);
            assertTrue(first.success());
            assertEquals(1, first.camera().damage());
            assertEquals(1, first.roll().exposures());

            var duplicate = store.reserveShot(camera.id(), attachment.camera().revision(), true);
            assertFalse(duplicate.success());
            assertEquals(CameraStore.ShotStatus.DUPLICATE, duplicate.status());

            assertEquals(0, store.album(camera.id()).rolls().getFirst().photos().size());
        }
    }

    @Test
    void repairsAndDeletesOnlyTheCurrentRevision() {
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(8);
            var roll = store.createRoll(2);
            var attachment = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 1);
            var shot = store.reserveShot(camera.id(), attachment.camera().revision(), true);
            var repaired = store.repair(camera.id(), shot.camera().revision(), 0).orElseThrow();
            assertEquals(0, repaired.damage());
            assertFalse(store.destroyCamera(camera.id(), shot.camera().revision()));
            assertTrue(store.destroyCamera(camera.id(), repaired.revision()));
            assertTrue(store.camera(camera.id()).isEmpty());
        }
    }

    @Test
    void persistsMapPixelsIndependentlyFromTheRoll() {
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(8);
            var roll = store.createRoll(2);
            var attachment = store.attach(camera.id(), camera.revision(), roll.id(), roll.revision(), 1);
            var shot = store.reserveShot(camera.id(), attachment.camera().revision(), true);
            byte[] pixels = new byte[128 * 128];
            pixels[42] = 12;

            store.savePrint(shot.photoId(), 91, pixels);
            assertEquals(1, store.prints().size());
            assertEquals(12, store.prints().getFirst().pixels()[42]);
            assertEquals(1, store.print(91).orElseThrow().gridSize());

            assertTrue(store.destroyCamera(camera.id(), shot.camera().revision()));
            assertEquals(1, store.prints().size());
        }
    }

    @Test
    void sharesHighResolutionSourceUntilTheLastOriginalIsConsumed() {
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            var photoId = java.util.UUID.randomUUID();
            byte[] mural = new byte[512 * 512];
            java.util.Arrays.fill(mural, (byte) 4);
            byte[] tile = new byte[128 * 128];

            store.saveRender(photoId, 4, mural);
            store.savePrint(photoId, 100, tile);
            store.savePrint(photoId, 101, tile);
            store.savePrint(photoId, 102, tile, 4, 1, 0);

            assertEquals(512 * 512, store.render(photoId, 4).orElseThrow().length);
            assertEquals(2, store.originalCount(photoId));
            var print = store.print(102).orElseThrow();
            assertEquals(4, print.gridSize());
            assertEquals(1, print.tileX());
            assertEquals(0, print.tileY());

            var first = store.consumeOriginal(100);
            assertTrue(first.consumed());
            assertEquals(1, first.remainingOriginals());
            assertTrue(store.render(photoId, 4).isPresent());

            var last = store.consumeOriginal(101);
            assertTrue(last.consumed());
            assertEquals(0, last.remainingOriginals());
            assertTrue(last.sourceDeleted());
            assertTrue(store.render(photoId, 4).isEmpty());
            assertFalse(store.consumeOriginal(101).consumed());
        }
    }

    @Test
    void consumesOnlyTheExhaustedRollAndKeepsTheNextOneLoaded() {
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(8);
            var firstRoll = store.createRoll(1);
            var firstAttachment = store.attach(camera.id(), camera.revision(),
                    firstRoll.id(), firstRoll.revision(), 3);
            var secondRoll = store.createRoll(2);
            var secondAttachment = store.attach(camera.id(), firstAttachment.camera().revision(),
                    secondRoll.id(), secondRoll.revision(), 3);

            var shot = store.reserveShot(camera.id(), secondAttachment.camera().revision(), true);

            assertTrue(shot.success());
            assertTrue(shot.rollConsumed());
            assertTrue(store.roll(firstRoll.id()).isEmpty());
            assertTrue(store.roll(secondRoll.id()).isPresent());
            assertEquals(2, store.remainingExposures(camera.id()));
        }
    }

    @Test
    void muralIsAtomicAndUndeliveredTilesSurviveRestart() {
        UUID owner = UUID.randomUUID();
        UUID photo = UUID.randomUUID();
        byte[] pixels = new byte[128 * 128];
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            store.savePrint(photo, 1, pixels);
            store.saveRender(photo, 2, new byte[256 * 256]);
            var tiles = new java.util.ArrayList<CameraStore.PrintRecord>();
            for (int i = 0; i < 4; i++) {
                tiles.add(new CameraStore.PrintRecord(2 + i, photo, pixels, 2, i % 2, i / 2));
            }
            tiles.set(3, new CameraStore.PrintRecord(2, photo, pixels, 2, 1, 1));
            assertThrows(IllegalStateException.class, () -> store.consumeOriginal(1, tiles, owner, "Foto"));
            assertEquals(1, store.prints().size());
            assertTrue(store.print(1).isPresent());
            assertTrue(store.render(photo, 2).isPresent());
            assertTrue(store.pendingTiles(owner).isEmpty());
            tiles.set(3, new CameraStore.PrintRecord(5, photo, pixels, 2, 1, 1));
            assertTrue(store.consumeOriginal(1, tiles, owner, "Foto").consumed());
            assertFalse(store.consumeOriginal(1, tiles, owner, "Foto").consumed());
            store.acknowledgeTiles(owner, List.of(2, 3));
        }
        try (CameraStore store = new CameraStore(temporary.toFile())) {
            assertEquals(4, store.prints().size());
            assertTrue(store.render(photo, 2).isEmpty());
            assertEquals(List.of(4, 5), store.pendingTiles(owner).stream().map(CameraStore.PendingTile::mapId).toList());
            store.acknowledgeTiles(owner, List.of(4, 5));
            assertTrue(store.pendingTiles(owner).isEmpty());
        }
    }

    @Test void stockFollowsRollAndSwitchesWhenConsumed() {
        try (var store = new CameraStore(temporary.toFile())) {
            var camera = store.createCamera(64);
            var instant = store.createRoll(1);
            var mono = store.createRoll(18, FilmStock.MONO);
            var first = store.attach(camera.id(), 1, instant.id(), 1, 3);
            var second = store.attach(camera.id(), first.camera().revision(), mono.id(), 1, 3);
            assertEquals(FilmStock.INSTANT, store.nextStock(camera.id()));
            var shot = store.reserveShot(camera.id(), second.camera().revision(), true);
            assertTrue(shot.rollConsumed());
            assertEquals(FilmStock.MONO, store.nextStock(camera.id()));
            var next = store.reserveShot(camera.id(), shot.camera().revision(), true);
            assertEquals(FilmStock.MONO, next.roll().stock());
            var roll = store.detach(camera.id(), next.camera().revision()).roll();
            assertEquals(FilmStock.MONO, roll.stock());
            assertEquals(17, roll.capacity() - roll.exposures());
        }
    }

    @Test
    void weeklyChallengeDeduplicatesPhotosAndAllowsOneClaim() {
        UUID player = UUID.randomUUID();
        UUID photo = UUID.randomUUID();
        try (var store = new CameraStore(temporary.toFile())) {
            var first = store.recordChallengePhoto(player, "2026-W52", "forest", photo);
            assertEquals(1, first.count());
            var duplicate = store.recordChallengePhoto(player, "2026-W52", "forest", photo);
            assertEquals(1, duplicate.count());
            store.recordChallengePhoto(player, "2026-W52", "forest", UUID.randomUUID());
            store.recordChallengePhoto(player, "2026-W52", "forest", UUID.randomUUID());
            assertTrue(store.claimChallenge(player, "2026-W52", "forest", 3));
            assertFalse(store.claimChallenge(player, "2026-W52", "forest", 3));
            assertTrue(store.challengeProgress(player, "2026-W52", "forest").claimed());
        }
    }

    @Test
    void professionalCommissionUsesShutterTimeAndPersistsIndependently() {
        UUID player = UUID.randomUUID();
        String pro = "2026-12-25-pro";
        String daily = "2026-12-25-forest";
        try (var store = new CameraStore(temporary.toFile())) {
            assertTrue(store.acceptCommission(player, daily));
            assertTrue(store.acceptCommission(player, pro));
            assertFalse(store.completeCommission(player, pro, 1L));
            assertFalse(store.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), player, pro, 4), null));
            assertTrue(store.completeCommission(player, pro, System.currentTimeMillis()));
        }
        try (var store = new CameraStore(temporary.toFile())) {
            assertFalse(store.commissionState(player, daily).completed());
            assertFalse(store.completeCommission(player, pro, System.currentTimeMillis()));
            assertTrue(store.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), player, pro, 4), null));
            assertFalse(store.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), player, pro, 4), null));
            assertTrue(store.completeCommission(player, daily));
            assertTrue(store.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), player, daily, 2), null));
        }
    }

    @Test
    void commissionMovesFromAcceptedToCompletedToClaimedOnce() {
        UUID player = UUID.randomUUID();
        try (var store = new CameraStore(temporary.toFile())) {
            assertTrue(store.acceptCommission(player, "2026-12-25-forest"));
            assertFalse(store.acceptCommission(player, "2026-12-25-forest"));
            assertTrue(store.commissionState(player, "2026-12-25-forest").accepted());
            assertTrue(store.completeCommission(player, "2026-12-25-forest"));
            assertFalse(store.completeCommission(player, "2026-12-25-forest"));
            assertTrue(store.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), player, "2026-12-25-forest", 2), null));
            assertFalse(store.payouts.reserve(new PayoutLedger.Ticket(UUID.randomUUID(), player, "2026-12-25-forest", 2), null));
            var state = store.commissionState(player, "2026-12-25-forest");
            assertTrue(state.completed());
            assertTrue(state.claimed());
        }
    }

    @Test void developsOnceAndKeepsTheOriginalAlbumItemAcrossRestart() {
        UUID id = UUID.randomUUID(), album = UUID.randomUUID();
        var info = new CameraStore.ShotInfo("A", 1234L, "plains", new dev.becerritoo.minemories.common.PhotoProfile(
                dev.becerritoo.minemories.common.PhotoProfile.Lens.AMBER, 0, 0, 0, false,
                dev.becerritoo.minemories.common.Optics.STANDARD, FilmStock.DAYLIGHT));
        var page = new CameraStore.Page(18, 42, new byte[]{5, 9});
        try (var store = new CameraStore(temporary.toFile())) {
            store.saveNegative(new CameraStore.Negative(id, new byte[16384], "A", "B", FilmStock.DAYLIGHT), info);
            assertEquals("B", store.negative(id).orElseThrow().caption());
            assertTrue(store.develop(id, 42));
            assertFalse(store.develop(id, 43));
            assertTrue(store.negative(id).isEmpty());
            assertEquals(id, store.print(42).orElseThrow().photoId());
            assertTrue(store.insertPage(album, page));
            assertFalse(store.consumeOriginal(42).consumed());
            assertFalse(store.insertPage(UUID.randomUUID(), page));
        }
        try (var store = new CameraStore(temporary.toFile())) {
            store.savePrint(id, 43, new byte[16384]);
            assertEquals(new CameraStore.Archive(info, 42), store.archive(store.print(43).orElseThrow().photoId()).orElseThrow());
            assertEquals(18, store.pages(album).getFirst().slot());
            assertTrue(store.removePage(album, page));
            assertFalse(store.removePage(album, page));
            assertTrue(store.pages(album).isEmpty());
        }
    }
}
