package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.paper.PayoutLedger.Outcome;
import dev.becerritoo.minemories.paper.PayoutLedger.Ticket;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PayoutLedgerTest {
    @TempDir Path folder;
    private final UUID owner = UUID.randomUUID();

    private Ticket completed(CameraStore db, String key) {
        assertTrue(db.acceptCommission(owner, key));
        assertTrue(db.completeCommission(owner, key));
        return new Ticket(UUID.randomUUID(), owner, key, 4);
    }

    @Test void interruptedAttemptRequiresReviewAndOnlyOwnerCanRecoverOriginalAmount() throws Exception {
        Ticket first;
        try (var db = new CameraStore(folder.toFile())) {
            first = completed(db, "2026-12-01-career");
            assertTrue(db.payouts.reserve(first, null));
        }
        try (var db = new CameraStore(folder.toFile())) {
            var ledger = db.payouts;
            assertEquals(first, ledger.review(1).getFirst());
            assertEquals("REVIEW", db.commissionState(owner, first.key()).payout());
            assertTrue(ledger.ready(owner, true).isEmpty());
            assertFalse(ledger.reserve(first, null));
            assertTrue(ledger.resolve(first.id(), Outcome.READY, "operator"));
            assertFalse(ledger.resolve(first.id(), Outcome.CONFIRMED, "other"));
            assertTrue(ledger.review(1).isEmpty());
            assertTrue(ledger.ready(owner, false).isEmpty());
            assertTrue(ledger.ready(UUID.randomUUID(), true).isEmpty());
        }
        try (var db = new CameraStore(folder.toFile())) {
            var ledger = db.payouts;
            assertEquals(first, ledger.ready(owner, true).getFirst());
            assertEquals("READY", db.commissionState(owner, first.key()).payout());
            assertFalse(ledger.reserve(new Ticket(UUID.randomUUID(), UUID.randomUUID(), first.key(), 4), first.id()));
            assertFalse(ledger.reserve(new Ticket(UUID.randomUUID(), owner, first.key(), 5), first.id()));
            assertFalse(ledger.reserve(new Ticket(UUID.randomUUID(), owner, "other", 4), first.id()));
            var retry = new Ticket(UUID.randomUUID(), owner, first.key(), 4);
            assertTrue(ledger.reserve(retry, first.id()));
            assertFalse(ledger.reserve(retry, first.id()));
            assertFalse(ledger.resolve(first.id(), Outcome.READY, "stale"));
            assertEquals(retry, ledger.review(1).getFirst());
            assertTrue(ledger.resolve(retry.id(), Outcome.PAID, "system"));
            assertFalse(ledger.resolve(retry.id(), Outcome.READY, "stale"));
            assertNull(db.commissionState(owner, first.key()).payout());
            assertTrue(db.commissionState(owner, first.key()).claimed());
            try (var con = db.connect(); var query = con.createStatement();
                 var rows = query.executeQuery("SELECT a.resolved_by,a.state,b.state FROM commission_payouts a "
                         + "JOIN commission_payouts b ON b.previous_id=a.id")) {
                assertTrue(rows.next());
                assertEquals("operator", rows.getString(1));
                assertEquals("RETRIED", rows.getString(2));
                assertEquals("PAID", rows.getString(3));
            }
        }
    }

    @Test void invalidInsertRollsBackBothInitialAndReplacementReservations() {
        try (var db = new CameraStore(folder.toFile())) {
            var ticket = completed(db, "daily");
            var ledger = db.payouts;
            assertThrows(IllegalStateException.class, () -> ledger.reserve(
                    new Ticket(ticket.id(), owner, ticket.key(), 65), null));
            assertFalse(db.commissionState(owner, ticket.key()).claimed());
            assertTrue(ledger.reserve(ticket, null));
            assertTrue(ledger.resolve(ticket.id(), Outcome.READY, "system"));
            assertThrows(IllegalStateException.class, () -> ledger.reserve(ticket, ticket.id()));
            assertEquals(ticket, ledger.ready(owner, false).getFirst());
        }
    }

    @Test void concurrentReservationsAndResolutionsHaveOneWinner() throws Exception {
        try (var db = new CameraStore(folder.toFile()); var workers = Executors.newFixedThreadPool(2)) {
            var ledger = db.payouts;
            var first = completed(db, "pro");
            var second = new Ticket(UUID.randomUUID(), owner, first.key(), 4);
            var gate = new CountDownLatch(1);
            var a = workers.submit(() -> { gate.await(); return ledger.reserve(first, null); });
            var b = workers.submit(() -> { gate.await(); return ledger.reserve(second, null); });
            gate.countDown();
            assertNotEquals(a.get(), b.get());
            assertEquals(1, ledger.review(1).size());
            var id = ledger.review(1).getFirst().id();
            var c = workers.submit(() -> ledger.resolve(id, Outcome.CONFIRMED, "one"));
            var d = workers.submit(() -> ledger.resolve(id, Outcome.READY, "two"));
            assertNotEquals(c.get(), d.get());
            assertTrue(ledger.review(1).isEmpty());
        }
    }

    @Test void reviewPaginationAndConfirmedDelivery() {
        try (var db = new CameraStore(folder.toFile())) {
            for (int i = 0; i < 11; i++) assertTrue(db.payouts.reserve(completed(db, "day-" + i), null));
            assertThrows(IllegalArgumentException.class, () -> db.payouts.review(0));
            assertEquals(10, db.payouts.review(1).size());
            var last = db.payouts.review(2).getFirst();
            assertFalse(db.payouts.review(1).contains(last));
            assertTrue(db.payouts.resolve(last.id(), Outcome.CONFIRMED, "console"));
            assertFalse(db.payouts.resolve(last.id(), Outcome.READY, "console"));
            assertTrue(db.payouts.ready(owner, true).isEmpty());
        }
    }
}
