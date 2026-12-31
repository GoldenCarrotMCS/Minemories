package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.MapPaletteCodec;
import java.sql.*;
import java.time.*;
import java.util.*;

/** 只保留自愿提交的地图画面。录像引用已有存档，不复制视频或公开原片。 */
final class CommunityStore {
    static final int PAGE = 8;
    private final CameraStore cameras;
    private final Clock clock;

    record Author(UUID id, String name) {}
    record Photo(int number, String byline, String caption, byte[] pixels) {}
    record Capsule(int number, String sender, LocalDate date, byte[] pixels, UUID clip, UUID owner) {}
    record Round(LocalDate monday, boolean voting) {
        private static final List<String> THEMES = List.of("归途", "光与影", "水边的城", "荒野来客", "夜班", "高处见");
        String theme() { return THEMES.get(Math.floorMod(Math.floorDiv(monday.toEpochDay(), 7), THEMES.size())); }
        Round previous() { return new Round(monday.minusWeeks(1), false); }
    }

    CommunityStore(CameraStore cameras, Clock clock) {
        this.cameras = cameras;
        this.clock = clock.withZone(ZoneOffset.UTC);
        try (var db = cameras.connect(); var s = db.createStatement()) {
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS press_articles(
                  id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, author TEXT NOT NULL,
                  photo TEXT UNIQUE NOT NULL, caption TEXT NOT NULL, pixels BLOB NOT NULL,
                  issue INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL DEFAULT 0)
                """);
            s.executeUpdate("CREATE INDEX IF NOT EXISTS press_queue ON press_articles(issue,owner)");
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS capsules(
                  id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, author TEXT NOT NULL,
                  recipient TEXT NOT NULL, created INTEGER NOT NULL, unlock INTEGER NOT NULL, pixels BLOB, clip TEXT,
                  CHECK ((pixels IS NULL) <> (clip IS NULL)))
                """);
            s.executeUpdate("CREATE INDEX IF NOT EXISTS capsule_inbox ON capsules(recipient,id)");
            s.executeUpdate("CREATE INDEX IF NOT EXISTS capsule_sender ON capsules(owner,created)");
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS festival_entries(
                  id INTEGER PRIMARY KEY AUTOINCREMENT, week INTEGER NOT NULL, owner TEXT NOT NULL,
                  author TEXT NOT NULL, pixels BLOB NOT NULL, UNIQUE(week,owner))
                """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS festival_votes(
                  week INTEGER NOT NULL, voter TEXT NOT NULL, entry INTEGER NOT NULL, PRIMARY KEY(week,voter))
                """);
            s.executeUpdate("CREATE INDEX IF NOT EXISTS festival_scores ON festival_votes(entry)");
        } catch (SQLException e) { throw new IllegalStateException("无法初始化摄影社区", e); }
    }

    LocalDate today() { return LocalDate.now(clock); }
    Round round() {
        LocalDate date = today();
        int day = date.getDayOfWeek().getValue();
        return new Round(date.minusDays(day - 1), day >= 5);
    }

    private CameraStore.PrintRecord original(Author author, int map) throws SQLException {
        var proof = cameras.exhibit(map, author.id(), author.name()).orElseThrow(() -> invalid("主手请持自己拍摄的单张相纸。"));
        return cameras.print(map).filter(r -> proof.id().equals(r.photoId()) && r.gridSize() == 1
                && MapPaletteCodec.valid(r.pixels())).orElseThrow(() -> invalid("相纸已失效。"));
    }

    static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
    private static PreparedStatement sql(Connection db, String query, Object... args) throws SQLException {
        var s = db.prepareStatement(query);
        try {
            for (int i = 0; i < args.length; i++) {
                Object a = args[i];
                if (a instanceof byte[] pixels) s.setBytes(i + 1, pixels);
                else s.setObject(i + 1, a instanceof UUID ? a.toString() : a);
            }
            return s;
        } catch (SQLException e) { s.close(); throw e; }
    }

    private int insert(String error, String query, Object... args) throws SQLException {
        try (var db = cameras.connect(); var s = sql(db, query, args)) {
            if (s.executeUpdate() != 1) throw invalid(error);
            try (var last = db.createStatement(); var r = last.executeQuery("SELECT last_insert_rowid()")) {
                r.next(); return r.getInt(1);
            }
        }
    }

    int submit(Author author, int map, String caption) throws SQLException {
        if (caption.isBlank() || caption.length() > 72 || caption.indexOf('§') >= 0 || caption.chars().anyMatch(Character::isISOControl))
            throw invalid("配文限 1 至 72 字，不能带控制符或颜色代码。");
        var photo = original(author, map);
        return insert("该照片已投稿，或已有三篇待审。", """
            INSERT OR IGNORE INTO press_articles(owner,author,photo,caption,pixels)
            SELECT ?,?,?,?,? WHERE (SELECT COUNT(*) FROM press_articles WHERE issue=0 AND owner=?) < 3
            """, author.id(), author.name(), photo.photoId(), caption, photo.pixels(), author.id());
    }

    int publish(List<Integer> articles) throws SQLException {
        if (articles.isEmpty() || articles.size() > 4 || new HashSet<>(articles).size() != articles.size())
            throw invalid("一期选 1 至 4 个不同稿号，空格分隔。");
        try (var db = cameras.connect()) {
            db.setAutoCommit(false);
            try {
                int issue;
                try (var s = db.createStatement(); var r = s.executeQuery("SELECT COALESCE(MAX(issue),0)+1 FROM press_articles")) {
                    r.next(); issue = r.getInt(1);
                }
                int position = 0;
                for (int id : articles) {
                    try (var s = sql(db, "UPDATE press_articles SET issue=?,position=? WHERE id=? AND issue=0", issue, position++, id)) {
                        if (s.executeUpdate() != 1) throw invalid("存在无效或已发行的稿号，整期未发行。");
                    }
                }
                db.commit();
                return issue;
            } catch (SQLException | RuntimeException e) { db.rollback(); throw e; }
        }
    }

    void reject(int id) throws SQLException {
        try (var db = cameras.connect(); var s = sql(db, "DELETE FROM press_articles WHERE id=? AND issue=0", id)) {
            if (s.executeUpdate() == 0) throw invalid("没有此待审稿件。");
        }
    }

    List<String> issues(int page) throws SQLException {
        try (var db = cameras.connect(); var s = sql(db, """
                SELECT issue,COUNT(*) FROM press_articles WHERE issue>0 GROUP BY issue ORDER BY issue DESC LIMIT ? OFFSET ?
                """, PAGE, offset(page)); var r = s.executeQuery()) {
            List<String> result = new ArrayList<>();
            while (r.next()) result.add("第 " + r.getInt(1) + " 期 · " + r.getInt(2) + " 篇");
            return result;
        }
    }

    List<Photo> pending(int page) throws SQLException {
        return photos("SELECT id,author,caption,NULL FROM press_articles WHERE issue=0 ORDER BY id LIMIT ? OFFSET ?", PAGE, offset(page));
    }
    List<Photo> issue(int issue) throws SQLException {
        if (issue <= 0) throw invalid("请输入正确的期号。");
        return photos("SELECT id,author,caption,pixels FROM press_articles WHERE issue=? ORDER BY position", issue);
    }
    Photo article(int id, boolean editor) throws SQLException {
        var result = photos("SELECT id,author,caption,pixels FROM press_articles WHERE id=? AND (issue>0 OR ?=1)", id, editor ? 1 : 0);
        if (result.isEmpty()) throw invalid("没有可读的稿件。");
        return result.getFirst();
    }

    private static int offset(int page) {
        if (page < 1 || page > 100000) throw invalid("页码超出范围。");
        return (page - 1) * PAGE;
    }
    private List<Photo> photos(String query, Object... args) throws SQLException {
        try (var db = cameras.connect(); var s = sql(db, query, args); var r = s.executeQuery()) {
            List<Photo> result = new ArrayList<>();
            while (r.next()) result.add(new Photo(r.getInt(1), r.getString(2), r.getString(3), r.getBytes(4)));
            return result;
        }
    }

    int seal(Author author, int map, UUID clip, UUID recipient, LocalDate unlock) throws SQLException {
        var now = today();
        if (!unlock.isAfter(now) || unlock.isAfter(now.plusYears(5))) throw invalid("开封日须在明天至五年内，按 UTC 计算。");
        byte[] pixels = clip == null ? original(author, map).pixels() : null;
        return insert("每人每个 UTC 日最多封存三份。", """
            INSERT INTO capsules(owner,author,recipient,unlock,pixels,clip,created)
            SELECT ?,?,?,?,?,?,? WHERE (SELECT COUNT(*) FROM capsules WHERE owner=? AND created=?) < 3
            """, author.id(), author.name(), recipient, unlock.toEpochDay(), pixels, clip, now.toEpochDay(), author.id(), now.toEpochDay());
    }

    List<String> inbox(UUID recipient, int page) throws SQLException {
        try (var db = cameras.connect(); var s = sql(db, """
                SELECT id,author,unlock,clip IS NULL FROM capsules WHERE recipient=? ORDER BY id DESC LIMIT ? OFFSET ?
                """, recipient, PAGE, offset(page)); var r = s.executeQuery()) {
            List<String> result = new ArrayList<>();
            while (r.next()) result.add("#" + r.getInt(1) + " · " + r.getString(2) + (r.getBoolean(4) ? " · 照片 " : " · 录像 ")
                    + LocalDate.ofEpochDay(r.getLong(3)) + (r.getLong(3) <= today().toEpochDay() ? " 可打开" : " 封存中"));
            return result;
        }
    }

    Capsule open(UUID recipient, int number) throws SQLException {
        try (var db = cameras.connect(); var s = sql(db, """
                SELECT author,unlock,pixels,clip,owner FROM capsules WHERE recipient=? AND id=? AND unlock<=?
                """, recipient, number, today().toEpochDay()); var r = s.executeQuery()) {
            if (!r.next()) throw invalid("胶囊尚未到期或不在你的收件箱。使用 capsule list 查看。");
            String clip = r.getString(4);
            return new Capsule(number, r.getString(1), LocalDate.ofEpochDay(r.getLong(2)), r.getBytes(3),
                    clip == null ? null : UUID.fromString(clip), UUID.fromString(r.getString(5)));
        }
    }

    int enter(Author author, int map) throws SQLException {
        var round = round();
        if (round.voting()) throw invalid("本周已进入投票，请下周再来。");
        return insert("本周已经参展。", """
            INSERT OR IGNORE INTO festival_entries(week,owner,author,pixels) VALUES(?,?,?,?)
            """, round.monday().toEpochDay(), author.id(), author.name(), original(author, map).pixels());
    }

    void vote(UUID voter, int number) throws SQLException {
        var round = round();
        if (!round.voting()) throw invalid("每周五至周日开放投票，按 UTC 计算。");
        insert("每周限投一次，不能投给自己或非本周作品。", """
            INSERT OR IGNORE INTO festival_votes(week,voter,entry)
            SELECT week,?,id FROM festival_entries WHERE week=? AND id=? AND owner<>?
            """, voter, round.monday().toEpochDay(), number, voter);
    }

    List<Photo> ballot(int page) throws SQLException {
        var current = round();
        if (!current.voting()) throw invalid("周五才公开本周匿名作品。");
        return photos("SELECT id,'匿名','',NULL FROM festival_entries WHERE week=? ORDER BY id LIMIT ? OFFSET ?",
                current.monday().toEpochDay(), PAGE, offset(page));
    }

    Photo entry(int id) throws SQLException {
        var current = round();
        long week = current.monday().toEpochDay();
        var result = photos("""
            SELECT id,CASE WHEN week=? THEN '匿名' ELSE author END,'',pixels FROM festival_entries
            WHERE id=? AND (week<? OR (week=? AND ?=1))
            """, week, id, week, week, current.voting() ? 1 : 0);
        if (result.isEmpty()) throw invalid("作品未公开或编号无效。");
        return result.getFirst();
    }

    List<Photo> winners(int page, boolean slides) throws SQLException {
        return photos("""
            SELECT e.id,e.author,COUNT(v.entry)||' 票',CASE WHEN ?=1 THEN e.pixels END FROM festival_entries e
            LEFT JOIN festival_votes v ON e.id=v.entry WHERE e.week=? GROUP BY e.id
            ORDER BY COUNT(v.entry) DESC,e.id LIMIT ? OFFSET ?
            """, slides ? 1 : 0, round().previous().monday().toEpochDay(), PAGE, offset(page));
    }
}
