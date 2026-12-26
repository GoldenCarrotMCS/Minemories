package dev.becerritoo.minemories.paper;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 每次实际发放有独立流水。背包不参与 SQL 事务，未确认的发放一律留待核实。 */
final class PayoutLedger {
    record Ticket(UUID id, UUID player, String key, int gold) {}
    enum Outcome { PAID, CONFIRMED, READY }
    private final CameraStore store;

    PayoutLedger(CameraStore store) { this.store = store; }

    static void initialize(Statement sql) throws SQLException {
        sql.execute("""
                CREATE TABLE IF NOT EXISTS commission_payouts (
                  id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, commission_key TEXT NOT NULL,
                  gold INTEGER NOT NULL CHECK(gold BETWEEN 1 AND 64), created_at INTEGER NOT NULL,
                  state TEXT NOT NULL CHECK(state IN ('REVIEW','READY','RETRIED','PAID','CONFIRMED')),
                  resolved_at INTEGER, resolved_by TEXT, previous_id TEXT UNIQUE
                )
                """);
        sql.execute("""
                CREATE UNIQUE INDEX IF NOT EXISTS pending_commission
                ON commission_payouts(player_uuid,commission_key) WHERE state IN ('REVIEW','READY')
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS payout_queue ON commission_payouts(state,created_at,id)");
    }

    // 先在同一个写事务内锁定旧版领奖状态并建流水。重试只消费一张已放行的流水。
    boolean reserve(Ticket ticket, UUID previous) {
        String lock = previous == null
                ? "UPDATE photo_commissions SET status=3,claimed_at=? WHERE player_uuid=? AND commission_key=? AND status=2"
                : "UPDATE commission_payouts SET state='RETRIED' WHERE id=? AND player_uuid=? AND commission_key=? "
                  + "AND gold=? AND state='READY'";
        try (var db = store.connect()) {
            db.setAutoCommit(false);
            try (var update = db.prepareStatement(lock);
                 var add = db.prepareStatement("""
                         INSERT INTO commission_payouts(id,player_uuid,commission_key,gold,created_at,state,previous_id)
                         VALUES(?,?,?,?,?,'REVIEW',?)
                         """)) {
                long now = System.currentTimeMillis();
                if (previous == null) update.setLong(1, now);
                else {
                    update.setString(1, previous.toString());
                    update.setInt(4, ticket.gold());
                }
                update.setString(2, ticket.player().toString());
                update.setString(3, ticket.key());
                if (update.executeUpdate() != 1) {
                    db.rollback();
                    return false;
                }
                add.setString(1, ticket.id().toString());
                add.setString(2, ticket.player().toString());
                add.setString(3, ticket.key());
                add.setInt(4, ticket.gold());
                add.setLong(5, now);
                add.setString(6, previous == null ? null : previous.toString());
                add.executeUpdate();
                db.commit();
                return true;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) { throw new IllegalStateException("委托发奖登记失败", error); }
    }

    boolean resolve(UUID id, Outcome outcome, String actor) {
        try (var db = store.connect(); var update = db.prepareStatement("""
                UPDATE commission_payouts SET state=?, resolved_at=?, resolved_by=? WHERE id=? AND state='REVIEW'
                """)) {
            update.setString(1, outcome.name());
            update.setLong(2, System.currentTimeMillis());
            update.setString(3, actor);
            update.setString(4, id.toString());
            return update.executeUpdate() == 1;
        } catch (SQLException error) { throw new IllegalStateException("委托发奖确认失败", error); }
    }

    List<Ticket> review(int page) { return queue(null, page, true); }
    List<Ticket> ready(UUID player, boolean career) { return queue(java.util.Objects.requireNonNull(player), 1, career); }

    private List<Ticket> queue(UUID player, int page, boolean career) {
        if (page < 1) throw new IllegalArgumentException("页码从 1 开始");
        String filter = player == null ? "state='REVIEW'" : "state='READY' AND player_uuid=?";
        if (!career) filter += " AND commission_key NOT LIKE '%-career'";
        try (var db = store.connect(); var query = db.prepareStatement(
                "SELECT id,player_uuid,commission_key,gold FROM commission_payouts WHERE " + filter
                        + " ORDER BY created_at,id LIMIT 10 OFFSET ?")) {
            if (player != null) query.setString(1, player.toString());
            query.setLong(player == null ? 1 : 2, (page - 1L) * 10);
            var tickets = new ArrayList<Ticket>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) tickets.add(new Ticket(UUID.fromString(rows.getString(1)),
                        UUID.fromString(rows.getString(2)), rows.getString(3), rows.getInt(4)));
            }
            return tickets;
        } catch (SQLException error) { throw new IllegalStateException("无法读取委托发奖流水", error); }
    }
}
