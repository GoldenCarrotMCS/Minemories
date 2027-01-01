package dev.becerritoo.minemories.paper;

import dev.becerritoo.minemories.common.CameraBody;
import dev.becerritoo.minemories.common.FilmStock;
import dev.becerritoo.minemories.common.PhotoProfile;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 以 SQLite 保存相机、胶卷、地图像素及放大源图；按修订号更新物品状态。 */
final class CameraStore implements AutoCloseable {
    static final String ACTIVE = "ACTIVE";
    static final String WORN = "WORN";
    private final String jdbcUrl;
    final PayoutLedger payouts = new PayoutLedger(this);

    CameraStore(File dataFolder) {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            throw new IllegalStateException("No se pudo crear la carpeta de Minemories");
        }
        jdbcUrl = "jdbc:sqlite:" + new File(dataFolder, "cameras.db").getAbsolutePath();
        initialize();
    }

    private void initialize() {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS cameras (
                      id TEXT PRIMARY KEY,
                      revision INTEGER NOT NULL,
                      state TEXT NOT NULL,
                      damage INTEGER NOT NULL,
                      shutter_count INTEGER NOT NULL,
                      max_damage INTEGER NOT NULL,
                      created_at INTEGER NOT NULL,
                      updated_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS rolls (
                      id TEXT PRIMARY KEY,
                      revision INTEGER NOT NULL,
                      state TEXT NOT NULL,
                      exposures INTEGER NOT NULL,
                      capacity INTEGER NOT NULL,
                      camera_id TEXT,
                      position INTEGER,
                      created_at INTEGER NOT NULL,
                      updated_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS rolls_camera ON rolls(camera_id, position)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS photos (
                      id TEXT PRIMARY KEY,
                      roll_id TEXT NOT NULL,
                      slot INTEGER NOT NULL,
                      player_uuid TEXT NOT NULL,
                      player_name TEXT NOT NULL,
                      created_at INTEGER NOT NULL,
                      caption TEXT NOT NULL DEFAULT '',
                      image BLOB,
                      UNIQUE(roll_id, slot)
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS photos_roll ON photos(roll_id, slot)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS prints (
                      map_id INTEGER PRIMARY KEY,
                      photo_id TEXT NOT NULL,
                      pixels BLOB NOT NULL,
                      grid_size INTEGER NOT NULL DEFAULT 1,
                      tile_x INTEGER NOT NULL DEFAULT 0,
                      tile_y INTEGER NOT NULL DEFAULT 0,
                      created_at INTEGER NOT NULL
                    )
                    """);
            ensureColumn(connection, "prints", "grid_size", "INTEGER NOT NULL DEFAULT 1");
            ensureColumn(connection, "prints", "tile_x", "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(connection, "prints", "tile_y", "INTEGER NOT NULL DEFAULT 0");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS photo_renders (
                      photo_id TEXT NOT NULL,
                      grid_size INTEGER NOT NULL,
                      pixels BLOB NOT NULL,
                      created_at INTEGER NOT NULL,
                      PRIMARY KEY(photo_id, grid_size)
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS pending_tiles (
                      map_id INTEGER PRIMARY KEY,
                      player_uuid TEXT NOT NULL,
                      title TEXT NOT NULL
                    )
                    """);
            // 老机身直接获得满电和空卡，原修订号及胶卷关联不变。
            ensureColumn(connection, "cameras", "model", "TEXT NOT NULL DEFAULT 'MIRA_01'");
            // 旧版只认识 01/02。电影机沿用 02 的电池和卡规格，型号标志单独保留。
            ensureColumn(connection, "cameras", "cinema", "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(connection, "cameras", "charge", "INTEGER NOT NULL DEFAULT " + CameraBody.STANDARD.charge());
            statement.execute("CREATE TABLE IF NOT EXISTS camera_card (camera_id TEXT NOT NULL, "
                    + "slot INTEGER NOT NULL, photo_id TEXT NOT NULL UNIQUE, stock TEXT NOT NULL, "
                    + "PRIMARY KEY(camera_id,slot))");
            ensureColumn(connection, "rolls", "stock", "TEXT NOT NULL DEFAULT 'INSTANT'");
            statement.execute("CREATE TABLE IF NOT EXISTS shot_info (id TEXT PRIMARY KEY, author TEXT NOT NULL, "
                    + "captured INTEGER NOT NULL, environment TEXT NOT NULL, profile TEXT NOT NULL, original_map INTEGER)");
            ensureColumn(connection, "shot_info", "author_uuid", "TEXT");
            statement.execute("CREATE TABLE IF NOT EXISTS weekly_challenge_photos ("
                    + "player_uuid TEXT NOT NULL, week_key TEXT NOT NULL, challenge_id TEXT NOT NULL, "
                    + "photo_id TEXT NOT NULL, submitted_at INTEGER NOT NULL, "
                    + "PRIMARY KEY(player_uuid,week_key,challenge_id,photo_id))");
            statement.execute("CREATE INDEX IF NOT EXISTS weekly_challenge_lookup ON weekly_challenge_photos "
                    + "(player_uuid,week_key,challenge_id)");
            statement.execute("CREATE TABLE IF NOT EXISTS weekly_challenge_claims ("
                    + "player_uuid TEXT NOT NULL, week_key TEXT NOT NULL, challenge_id TEXT NOT NULL, "
                    + "claimed_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,week_key,challenge_id))");
            statement.execute("CREATE TABLE IF NOT EXISTS photo_commissions ("
                    + "player_uuid TEXT NOT NULL, commission_key TEXT NOT NULL, status INTEGER NOT NULL, "
                    + "accepted_at INTEGER NOT NULL, completed_at INTEGER, claimed_at INTEGER, "
                    + "PRIMARY KEY(player_uuid,commission_key))");
            PayoutLedger.initialize(statement);
            // 增量表，旧版仍可以按原字段读取相机、底片和普通委托。
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS career_results (
                      player_uuid TEXT NOT NULL, commission_key TEXT NOT NULL,
                      photo_id TEXT NOT NULL UNIQUE, subject TEXT NOT NULL,
                      composition INTEGER NOT NULL, focus INTEGER NOT NULL, exposure INTEGER NOT NULL,
                      gold INTEGER NOT NULL CHECK(gold BETWEEN 1 AND 64),
                      PRIMARY KEY(player_uuid,commission_key)
                    )
                    """);
            statement.execute("CREATE TABLE IF NOT EXISTS negatives (id TEXT PRIMARY KEY, pixels BLOB NOT NULL, "
                    + "author TEXT NOT NULL, caption TEXT NOT NULL, stock TEXT NOT NULL)");
            statement.execute("CREATE TABLE IF NOT EXISTS album_pages (album TEXT NOT NULL, "
                    + "slot INTEGER NOT NULL CHECK(slot BETWEEN 0 AND 26), map_id INTEGER NOT NULL UNIQUE, "
                    + "item BLOB NOT NULL, PRIMARY KEY(album,slot))");
            // 引入 Instax 后，胶卷用完最后一次曝光就会消耗。
            // 保留旧照片记录，以免影响已经打印的地图。
            statement.executeUpdate("DELETE FROM rolls WHERE camera_id IS NOT NULL AND exposures>=capacity");
        } catch (SQLException exception) {
            throw failure("No se pudo abrir cameras.db", exception);
        }
    }

    synchronized CameraRecord createCamera(int maxDamage) {
        return createCamera(maxDamage, CameraBody.Model.MIRA_01);
    }

    private static String storageModel(CameraBody.Model model) {
        return (model == CameraBody.Model.MIRA_C ? CameraBody.Model.MIRA_02 : model).name();
    }

    synchronized CameraRecord createCamera(int maxDamage, CameraBody.Model model) {
        UUID id = UUID.randomUUID();
        long now = System.currentTimeMillis();
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO cameras(id,revision,state,damage,shutter_count,max_damage,created_at,updated_at,model,charge,cinema) "
                        + "VALUES(?,1,?,0,0,?,?,?,?,?,?)")) {
            statement.setString(1, id.toString());
            statement.setString(2, ACTIVE);
            statement.setInt(3, maxDamage);
            statement.setLong(4, now);
            statement.setLong(5, now);
            statement.setString(6, storageModel(model));
            statement.setInt(7, model.battery);
            statement.setInt(8, model == CameraBody.Model.MIRA_C ? 1 : 0);
            statement.executeUpdate();
            return new CameraRecord(id, 1L, ACTIVE, 0, 0, maxDamage, new CameraBody(model, model.battery, 0));
        } catch (SQLException exception) {
            throw failure("No se pudo crear la cámara", exception);
        }
    }

    synchronized RollRecord createRoll(int capacity) {
        return createRoll(capacity, FilmStock.INSTANT);
    }

    synchronized RollRecord createRoll(int capacity, FilmStock stock) {
        UUID id = UUID.randomUUID();
        long now = System.currentTimeMillis();
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO rolls(id,revision,state,exposures,capacity,camera_id,position,created_at,updated_at,stock) "
                        + "VALUES(?,1,?,0,?,NULL,NULL,?,?,?)")) {
            statement.setString(1, id.toString());
            statement.setString(2, ACTIVE);
            statement.setInt(3, capacity);
            statement.setLong(4, now);
            statement.setLong(5, now);
            statement.setString(6, stock.name());
            statement.executeUpdate();
            return new RollRecord(id, 1L, ACTIVE, 0, capacity, null, null, stock);
        } catch (SQLException exception) {
            throw failure("No se pudo crear el rollo", exception);
        }
    }

    synchronized Optional<CameraRecord> camera(UUID id) {
        try (Connection connection = connect()) {
            return Optional.ofNullable(readCamera(connection, id));
        } catch (SQLException exception) {
            throw failure("No se pudo consultar la cámara", exception);
        }
    }

    synchronized Optional<RollRecord> roll(UUID id) {
        try (Connection connection = connect()) {
            return Optional.ofNullable(readRoll(connection, id));
        } catch (SQLException exception) {
            throw failure("No se pudo consultar el rollo", exception);
        }
    }

    synchronized Attachment attach(UUID cameraId, long cameraRevision, UUID rollId, long rollRevision,
                                   int maximumRolls) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                CameraRecord camera = readCamera(connection, cameraId);
                RollRecord roll = readRoll(connection, rollId);
                if (camera == null || roll == null) {
                    return rollback(connection, Attachment.failure("物品已失效。"));
                }
                if (camera.revision() != cameraRevision || roll.revision() != rollRevision) {
                    return rollback(connection, Attachment.failure("物品版本已过期。"));
                }
                if (!ACTIVE.equals(roll.state()) || roll.cameraId() != null) {
                    return rollback(connection, Attachment.failure("该胶卷已装入其他相机。"));
                }
                if (roll.exposures() >= roll.capacity()) {
                    return rollback(connection, Attachment.failure("该胶卷已用尽。"));
                }
                int count;
                int position;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT COUNT(*), COALESCE(MAX(position),-1)+1 FROM rolls WHERE camera_id=?")) {
                    statement.setString(1, cameraId.toString());
                    try (ResultSet result = statement.executeQuery()) {
                        result.next();
                        count = result.getInt(1);
                        position = result.getInt(2);
                    }
                }
                if (count >= maximumRolls) {
                    return rollback(connection, Attachment.failure("相机最多可装入 " + maximumRolls + " 卷胶卷。"));
                }
                long now = System.currentTimeMillis();
                update(connection, "UPDATE cameras SET revision=revision+1,updated_at=? WHERE id=? AND revision=?",
                        now, cameraId.toString(), cameraRevision);
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE rolls SET revision=revision+1,camera_id=?,position=?,updated_at=? WHERE id=? AND revision=?")) {
                    statement.setString(1, cameraId.toString());
                    statement.setInt(2, position);
                    statement.setLong(3, now);
                    statement.setString(4, rollId.toString());
                    statement.setLong(5, rollRevision);
                    requireOne(statement.executeUpdate());
                }
                Attachment result = Attachment.success(readCamera(connection, cameraId), readRoll(connection, rollId));
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException exception) {
                rollbackQuietly(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo cargar el rollo", exception);
        }
    }

    synchronized Attachment detach(UUID cameraId, long cameraRevision) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                CameraRecord camera = readCamera(connection, cameraId);
                if (camera == null) {
                    return rollback(connection, Attachment.failure("相机已失效。"));
                }
                if (camera.revision() != cameraRevision) {
                    return rollback(connection, Attachment.failure("物品版本已过期。"));
                }
                RollRecord selected = null;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT * FROM rolls WHERE camera_id=? AND state=? AND exposures<capacity "
                                + "ORDER BY position DESC LIMIT 1")) {
                    statement.setString(1, cameraId.toString());
                    statement.setString(2, ACTIVE);
                    try (ResultSet result = statement.executeQuery()) {
                        if (result.next()) {
                            selected = mapRoll(result);
                        }
                    }
                }
                if (selected == null) {
                    return rollback(connection, Attachment.failure(
                            "相机内没有可取出的胶卷。"));
                }
                long now = System.currentTimeMillis();
                update(connection, "UPDATE cameras SET revision=revision+1,updated_at=? WHERE id=? AND revision=?",
                        now, cameraId.toString(), cameraRevision);
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE rolls SET revision=revision+1,camera_id=NULL,position=NULL,updated_at=? "
                                + "WHERE id=? AND revision=?")) {
                    statement.setLong(1, now);
                    statement.setString(2, selected.id().toString());
                    statement.setLong(3, selected.revision());
                    requireOne(statement.executeUpdate());
                }
                Attachment result = Attachment.success(readCamera(connection, cameraId), readRoll(connection, selected.id()));
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException exception) {
                rollbackQuietly(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo extraer el rollo", exception);
        }
    }

    /** 卡中只记录曝光索引，冲洗或打印后的状态通过照片编号查询。 */
    record Entry(int slot, FilmStock stock, Integer mapId, boolean negative) { }

    synchronized List<Entry> recent(UUID cameraId) {
        return cardPage(cameraId, 0, 5);
    }

    synchronized List<Entry> cardPage(UUID cameraId, int page, int count) {
        if (page < 0 || page > 63 || count < 1 || count > 45) throw new IllegalArgumentException();
        try (var db = connect(); var sql = db.prepareStatement("""
                SELECT c.slot,c.stock,p.map_id,n.id FROM camera_card c
                LEFT JOIN shot_info s ON s.id=c.photo_id LEFT JOIN negatives n ON n.id=c.photo_id
                LEFT JOIN prints p ON p.map_id=s.original_map AND p.photo_id=c.photo_id AND p.grid_size=1
                WHERE c.camera_id=? ORDER BY c.slot DESC LIMIT ? OFFSET ?
                """)) {
            sql.setString(1, cameraId.toString());
            sql.setInt(2, count);
            sql.setInt(3, page * count);
            var entries = new ArrayList<Entry>();
            try (var row = sql.executeQuery()) {
                while (row.next()) {
                    int map = row.getInt(3);
                    Integer original = row.wasNull() ? null : map;
                    entries.add(new Entry(row.getInt(1), FilmStock.valueOf(row.getString(2)),
                            original, row.getString(4) != null));
                }
            }
            return entries;
        } catch (SQLException ex) {
            throw failure("无法读取存储卡", ex);
        }
    }

    synchronized Optional<CameraRecord> service(UUID id, long revision, CameraBody.Service action) {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try {
                var current = readCamera(db, id);
                if (current == null || current.revision() != revision) return rollback(db, Optional.empty());
                var next = current.body().service(action);
                if (next.equals(current.body())) return rollback(db, Optional.empty());
                try (var sql = db.prepareStatement("UPDATE cameras SET revision=revision+1,model=?,charge=?,updated_at=? "
                        + "WHERE id=? AND revision=?")) {
                    sql.setString(1, storageModel(next.model()));
                    sql.setInt(2, next.charge());
                    sql.setLong(3, System.currentTimeMillis());
                    sql.setString(4, id.toString());
                    sql.setLong(5, revision);
                    requireOne(sql.executeUpdate());
                }
                if (action == CameraBody.Service.CARD) clearCard(db, id);
                var result = readCamera(db, id);
                db.commit();
                return Optional.of(result);
            } catch (SQLException | RuntimeException error) {
                rollbackQuietly(db);
                throw error;
            }
        } catch (SQLException ex) {
            throw failure("无法维护相机", ex);
        }
    }

    private static void clearCard(Connection db, UUID id) throws SQLException {
        try (var sql = db.prepareStatement("DELETE FROM camera_card WHERE camera_id=?")) {
            sql.setString(1, id.toString());
            sql.executeUpdate();
        }
    }

    synchronized ShotResult reserveShot(UUID cameraId, long expectedRevision, boolean consumeDurability) {
        return reserveShot(cameraId, expectedRevision, consumeDurability, true);
    }

    /** 同一事务校验修订号，结算胶卷、磨损和可选的机身消耗。 */
    synchronized ShotResult reserveShot(UUID cameraId, long expectedRevision, boolean consumeDurability, boolean resources) {
        return reserve(cameraId, expectedRevision, consumeDurability, resources, false);
    }

    synchronized ShotResult reserveDigital(UUID cameraId, long revision, boolean wear, boolean resources) {
        return reserve(cameraId, revision, wear, resources, true);
    }

    private ShotResult reserve(UUID cameraId, long expectedRevision, boolean consumeDurability,
                               boolean resources, boolean digital) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                CameraRecord camera = readCamera(connection, cameraId);
                if (camera == null) {
                    return rollback(connection, ShotResult.failure(ShotStatus.UNKNOWN, "相机已失效。"));
                }
                if (camera.revision() != expectedRevision) {
                    return rollback(connection, ShotResult.failure(ShotStatus.DUPLICATE,
                            "相机版本已变更。"));
                }
                if (camera.damage() >= camera.maxDamage() || WORN.equals(camera.state())) {
                    return rollback(connection, ShotResult.failure(ShotStatus.WORN, "相机已损坏。"));
                }
                if (resources && camera.body().problem(1) != null) {
                    return rollback(connection, ShotResult.failure(camera.body().charge() == 0
                            ? ShotStatus.EMPTY : ShotStatus.FULL, camera.body().problem(1)));
                }
                RollRecord roll = digital ? null : firstAvailableRoll(connection, cameraId);
                if (!digital && roll == null) {
                    return rollback(connection, ShotResult.failure(ShotStatus.NO_FILM,
                            "没有可用的胶卷，请先装卷。"));
                }
                int damage = Math.min(camera.maxDamage(), camera.damage() + (consumeDurability ? 1 : 0));
                String state = damage >= camera.maxDamage() ? WORN : ACTIVE;
                long now = System.currentTimeMillis();
                UUID photoId = UUID.randomUUID();
                if (resources) {
                    try (var card = connection.prepareStatement(
                            "INSERT INTO camera_card(camera_id,slot,photo_id,stock) VALUES(?,?,?,?)")) {
                        card.setString(1, cameraId.toString());
                        card.setInt(2, camera.body().used() + 1);
                        card.setString(3, photoId.toString());
                        card.setString(4, (digital ? FilmStock.INSTANT : roll.stock()).name());
                        requireOne(card.executeUpdate());
                    }
                }
                int usedExposures = digital ? 0 : roll.exposures() + 1;
                boolean rollConsumed = !digital && usedExposures >= roll.capacity();
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE cameras SET revision=revision+1,state=?,damage=?,shutter_count=shutter_count+1,updated_at=?,charge=charge-? "
                                + "WHERE id=? AND revision=?")) {
                    statement.setString(1, state);
                    statement.setInt(2, damage);
                    statement.setLong(3, now);
                    statement.setInt(4, resources ? 1 : 0);
                    statement.setString(5, cameraId.toString());
                    statement.setLong(6, expectedRevision);
                    requireOne(statement.executeUpdate());
                }
                if (!digital) try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE rolls SET revision=revision+1,exposures=exposures+1,updated_at=? "
                                + "WHERE id=? AND revision=? AND exposures<capacity")) {
                    statement.setLong(1, now);
                    statement.setString(2, roll.id().toString());
                    statement.setLong(3, roll.revision());
                    requireOne(statement.executeUpdate());
                }
                if (rollConsumed) {
                    try (PreparedStatement statement = connection.prepareStatement(
                            "DELETE FROM rolls WHERE id=? AND revision=?")) {
                        statement.setString(1, roll.id().toString());
                        statement.setLong(2, roll.revision() + 1);
                        requireOne(statement.executeUpdate());
                    }
                }
                CameraRecord updatedCamera = readCamera(connection, cameraId);
                connection.commit();
                RollRecord updatedRoll = digital ? null : new RollRecord(roll.id(), roll.revision() + 1, roll.state(),
                        usedExposures, roll.capacity(), roll.cameraId(), roll.position(), roll.stock());
                return ShotResult.success(photoId, updatedCamera, updatedRoll, rollConsumed);
            } catch (SQLException | RuntimeException exception) {
                rollbackQuietly(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo registrar la fotografía", exception);
        }
    }

    synchronized Optional<CameraRecord> repair(UUID cameraId, long expectedRevision, int newDamage) {
        try (Connection connection = connect()) {
            CameraRecord camera = readCamera(connection, cameraId);
            if (camera == null || camera.revision() != expectedRevision) {
                return Optional.empty();
            }
            var repaired = camera.repaired(newDamage);
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE cameras SET revision=revision+1,state=?,damage=?,updated_at=? WHERE id=? AND revision=?")) {
                statement.setString(1, repaired.state());
                statement.setInt(2, repaired.damage());
                statement.setLong(3, System.currentTimeMillis());
                statement.setString(4, cameraId.toString());
                statement.setLong(5, expectedRevision);
                if (statement.executeUpdate() != 1) {
                    return Optional.empty();
                }
            }
            return Optional.of(repaired);
        } catch (SQLException exception) {
            throw failure("No se pudo reparar la cámara", exception);
        }
    }

    synchronized FilmStock nextStock(UUID camera) {
        try (Connection db = connect()) {
            RollRecord next = firstAvailableRoll(db, camera);
            return next == null ? FilmStock.INSTANT : next.stock();
        } catch (SQLException ex) {
            throw failure("无法读取待曝光胶卷", ex);
        }
    }

    record ShotInfo(String author, long captured, String environment, PhotoProfile profile, Career.Grade grade, UUID authorId) {
        ShotInfo(String author, long captured, String environment, PhotoProfile profile) {
            this(author, captured, environment, profile, null, null);
        }
    }
    record Archive(ShotInfo info, int originalMap) { }

    private static void archive(Connection db, UUID id, ShotInfo info, Integer original) throws SQLException {
        if (info == null) return;
        try (var sql = db.prepareStatement("INSERT INTO shot_info(id,author,captured,environment,profile,original_map,author_uuid) "
                + "VALUES(?,?,?,?,?,?,?)")) {
            sql.setString(1, id.toString());
            sql.setString(2, info.author());
            sql.setLong(3, info.captured());
            sql.setString(4, info.environment());
            sql.setString(5, info.profile().captureToken("archive"));
            sql.setObject(6, original);
            sql.setString(7, info.authorId() == null ? null : info.authorId().toString());
            requireOne(sql.executeUpdate());
        }
    }

    // 新相纸按作者 UUID 授权，旧档只承认原件和原作者名，且只能展示相纸裁切范围。
    record Exhibit(UUID id, int map, boolean full) {}

    Optional<Exhibit> exhibit(int map, UUID viewer, String name) throws SQLException {
        try (var db = connect(); var sql = db.prepareStatement("""
                SELECT s.id,s.author,s.author_uuid,s.original_map FROM prints p
                JOIN shot_info s ON p.photo_id=s.id WHERE p.map_id=? AND p.grid_size=1
                """)) {
            sql.setInt(1, map);
            try (var row = sql.executeQuery()) {
                if (!row.next()) return Optional.empty();
                String owner = row.getString("author_uuid");
                if (owner == null) {
                    if (!name.equals(row.getString("author")) || row.getInt("original_map") != map || row.wasNull())
                        return Optional.empty();
                } else if (!viewer.toString().equals(owner)) return Optional.empty();
                return Optional.of(new Exhibit(UUID.fromString(row.getString("id")), map, owner != null));
            }
        }
    }

    synchronized Optional<Archive> archive(UUID id) {
        try (var db = connect(); var sql = db.prepareStatement("SELECT * FROM shot_info WHERE id=?")) {
            sql.setString(1, id.toString());
            try (var row = sql.executeQuery()) {
                if (!row.next()) return Optional.empty();
                String authorId = row.getString("author_uuid");
                var info = new ShotInfo(row.getString("author"), row.getLong("captured"), row.getString("environment"),
                        PhotoProfile.fromToken(row.getString("profile")), null, authorId == null ? null : UUID.fromString(authorId));
                return Optional.of(new Archive(info, row.getInt("original_map")));
            }
        } catch (SQLException ex) {
            throw failure("无法读取拍摄档案", ex);
        }
    }

    synchronized ChallengeProgress recordChallengePhoto(UUID player, String weekKey, String challengeId, UUID photoId) {
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            try (PreparedStatement insert = db.prepareStatement(
                    "INSERT OR IGNORE INTO weekly_challenge_photos(player_uuid,week_key,challenge_id,photo_id,submitted_at) "
                            + "VALUES(?,?,?,?,?)")) {
                insert.setString(1, player.toString());
                insert.setString(2, weekKey);
                insert.setString(3, challengeId);
                insert.setString(4, photoId.toString());
                insert.setLong(5, System.currentTimeMillis());
                insert.executeUpdate();
            }
            int count = challengeCount(db, player, weekKey, challengeId);
            boolean claimed = challengeClaimed(db, player, weekKey, challengeId);
            db.commit();
            return new ChallengeProgress(count, claimed);
        } catch (SQLException ex) {
            throw failure("无法记录每周摄影任务", ex);
        }
    }

    synchronized ChallengeProgress challengeProgress(UUID player, String weekKey, String challengeId) {
        try (Connection db = connect()) {
            return new ChallengeProgress(challengeCount(db, player, weekKey, challengeId),
                    challengeClaimed(db, player, weekKey, challengeId));
        } catch (SQLException ex) {
            throw failure("无法读取每周摄影任务", ex);
        }
    }

    synchronized boolean claimChallenge(UUID player, String weekKey, String challengeId, int target) {
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            if (challengeCount(db, player, weekKey, challengeId) < target
                    || challengeClaimed(db, player, weekKey, challengeId)) {
                return rollback(db, false);
            }
            try (PreparedStatement insert = db.prepareStatement(
                    "INSERT OR IGNORE INTO weekly_challenge_claims(player_uuid,week_key,challenge_id,claimed_at) "
                            + "VALUES(?,?,?,?)")) {
                insert.setString(1, player.toString());
                insert.setString(2, weekKey);
                insert.setString(3, challengeId);
                insert.setLong(4, System.currentTimeMillis());
                boolean claimed = insert.executeUpdate() == 1;
                if (claimed) db.commit(); else db.rollback();
                return claimed;
            }
        } catch (SQLException ex) {
            throw failure("无法领取每周摄影任务奖励", ex);
        }
    }

    // 一次读取本次快门前已接、仍在进行的任务。避免为未接单的玩家逐项打开数据库。
    synchronized java.util.Set<String> pendingCommissions(UUID player, long captured, String daily, String pro, String career) {
        try (var db = connect(); var query = db.prepareStatement("SELECT commission_key FROM photo_commissions "
                + "WHERE player_uuid=? AND commission_key IN (?,?,?) AND status=1 AND accepted_at<=?")) {
            query.setString(1, player.toString());
            query.setString(2, daily);
            query.setString(3, pro);
            query.setString(4, career);
            query.setLong(5, captured);
            var keys = new java.util.HashSet<String>();
            try (var result = query.executeQuery()) {
                while (result.next()) keys.add(result.getString(1));
            }
            return java.util.Set.copyOf(keys);
        } catch (SQLException ex) { throw failure("无法读取快门委托", ex); }
    }

    synchronized CommissionState commissionState(UUID player, String commissionKey) {
        try (Connection db = connect(); PreparedStatement query = db.prepareStatement(
                """
                SELECT status, (SELECT state FROM commission_payouts p
                  WHERE p.player_uuid=c.player_uuid AND p.commission_key=c.commission_key
                  AND p.state IN ('REVIEW','READY'))
                FROM photo_commissions c WHERE player_uuid=? AND commission_key=?
                """)) {
            query.setString(1, player.toString());
            query.setString(2, commissionKey);
            try (ResultSet result = query.executeQuery()) {
                if (!result.next()) return CommissionState.NONE;
                return CommissionState.fromStatus(result.getInt(1), result.getString(2));
            }
        } catch (SQLException ex) {
            throw failure("无法读取摄影委托", ex);
        }
    }

    synchronized boolean acceptCommission(UUID player, String commissionKey) {
        try (Connection db = connect(); PreparedStatement insert = db.prepareStatement(
                "INSERT OR IGNORE INTO photo_commissions(player_uuid,commission_key,status,accepted_at) VALUES(?,?,1,?)")) {
            insert.setString(1, player.toString());
            insert.setString(2, commissionKey);
            insert.setLong(3, System.currentTimeMillis());
            return insert.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw failure("无法领取摄影委托", ex);
        }
    }

    synchronized boolean completeCommission(UUID player, String commissionKey) {
        return completeCommission(player, commissionKey, System.currentTimeMillis());
    }

    synchronized boolean completeCommission(UUID player, String commissionKey, long captured) {
        try (Connection db = connect(); PreparedStatement update = db.prepareStatement(
                "UPDATE photo_commissions SET status=2,completed_at=? WHERE player_uuid=? AND commission_key=? "
                        + "AND status=1 AND accepted_at<=?")) {
            update.setLong(1, System.currentTimeMillis());
            update.setString(2, player.toString());
            update.setString(3, commissionKey);
            update.setLong(4, captured);
            return update.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw failure("无法完成摄影委托", ex);
        }
    }

    record Award(Career.Subject subject, Career.Grade grade, int gold) {}

    synchronized Optional<Award> award(UUID player, String key) {
        try (var db = connect(); var select = db.prepareStatement(
                "SELECT * FROM career_results WHERE player_uuid=? AND commission_key=?")) {
            select.setString(1, player.toString());
            select.setString(2, key);
            try (var row = select.executeQuery()) {
                if (!row.next()) return Optional.empty();
                return Optional.of(new Award(Career.Subject.valueOf(row.getString("subject")),
                        new Career.Grade(row.getInt("composition"), row.getInt("focus"), row.getInt("exposure")),
                        row.getInt("gold")));
            }
        } catch (SQLException ex) { throw failure("无法读取职业评分", ex); }
    }

    synchronized boolean completeCareer(UUID player, String key, UUID photo, long captured, Award award) {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try (var update = db.prepareStatement("UPDATE photo_commissions SET status=2,completed_at=? "
                    + "WHERE player_uuid=? AND commission_key=? AND status=1 AND accepted_at<=?");
                 var insert = db.prepareStatement("INSERT INTO career_results "
                    + "(player_uuid,commission_key,photo_id,subject,composition,focus,exposure,gold) "
                    + "VALUES(?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING")) {
                update.setLong(1, System.currentTimeMillis());
                update.setString(2, player.toString());
                update.setString(3, key);
                update.setLong(4, captured);
                if (update.executeUpdate() != 1) return rollback(db, false);
                insert.setString(1, player.toString());
                insert.setString(2, key);
                insert.setString(3, photo.toString());
                insert.setString(4, award.subject().name());
                insert.setInt(5, award.grade().composition());
                insert.setInt(6, award.grade().focus());
                insert.setInt(7, award.grade().exposure());
                insert.setInt(8, award.gold());
                if (insert.executeUpdate() != 1) return rollback(db, false);
                db.commit();
                return true;
            } catch (SQLException | RuntimeException ex) {
                rollbackQuietly(db);
                throw ex;
            }
        } catch (SQLException ex) { throw failure("无法保存职业评分", ex); }
    }

    private static int challengeCount(Connection db, UUID player, String weekKey, String challengeId)
            throws SQLException {
        try (PreparedStatement query = db.prepareStatement(
                "SELECT COUNT(*) FROM weekly_challenge_photos WHERE player_uuid=? AND week_key=? AND challenge_id=?")) {
            query.setString(1, player.toString());
            query.setString(2, weekKey);
            query.setString(3, challengeId);
            try (ResultSet result = query.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }

    private static boolean challengeClaimed(Connection db, UUID player, String weekKey, String challengeId)
            throws SQLException {
        try (PreparedStatement query = db.prepareStatement(
                "SELECT 1 FROM weekly_challenge_claims WHERE player_uuid=? AND week_key=? AND challenge_id=?")) {
            query.setString(1, player.toString());
            query.setString(2, weekKey);
            query.setString(3, challengeId);
            try (ResultSet result = query.executeQuery()) {
                return result.next();
            }
        }
    }

    record Negative(UUID id, byte[] pixels, String author, String caption, FilmStock stock) {}

    synchronized void saveNegative(Negative film, ShotInfo info) {
        if (film.pixels().length != 128 * 128) throw new IllegalArgumentException("底片尺寸错误");
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement(
                "INSERT INTO negatives(id,pixels,author,caption,stock) VALUES(?,?,?,?,?)")) {
            db.setAutoCommit(false);
            sql.setString(1, film.id().toString());
            sql.setBytes(2, film.pixels());
            sql.setString(3, film.author());
            sql.setString(4, film.caption());
            sql.setString(5, film.stock().name());
            sql.executeUpdate();
            archive(db, film.id(), info, null);
            db.commit();
        } catch (SQLException ex) {
            throw failure("无法保存底片", ex);
        }
    }

    synchronized Optional<Negative> negative(UUID id) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement("SELECT * FROM negatives WHERE id=?")) {
            sql.setString(1, id.toString());
            try (ResultSet row = sql.executeQuery()) {
                if (!row.next()) return Optional.empty();
                return Optional.of(new Negative(id, row.getBytes("pixels"), row.getString("author"),
                        row.getString("caption"), FilmStock.valueOf(row.getString("stock"))));
            }
        } catch (SQLException ex) {
            throw failure("无法读取底片", ex);
        }
    }

    // 底片与成片只能有一种处于有效状态。即使胶卷已耗尽也可以单独冲洗。
    synchronized boolean develop(UUID id, int mapId) {
        try (Connection db = connect(); PreparedStatement insert = db.prepareStatement(
                "INSERT INTO prints(map_id,photo_id,pixels,grid_size,tile_x,tile_y,created_at) "
                        + "SELECT ?,id,pixels,1,0,0,? FROM negatives WHERE id=?");
             PreparedStatement delete = db.prepareStatement("DELETE FROM negatives WHERE id=?")) {
            db.setAutoCommit(false);
            try {
                insert.setInt(1, mapId);
                insert.setLong(2, System.currentTimeMillis());
                insert.setString(3, id.toString());
                if (insert.executeUpdate() == 0) return rollback(db, false);
                delete.setString(1, id.toString());
                requireOne(delete.executeUpdate());
                try (var update = db.prepareStatement("UPDATE shot_info SET original_map=? WHERE id=?")) {
                    update.setInt(1, mapId);
                    update.setString(2, id.toString());
                    update.executeUpdate(); // 旧底片没有拍摄参数。
                }
                db.commit();
                return true;
            } catch (SQLException ex) {
                rollbackQuietly(db);
                throw ex;
            }
        } catch (SQLException ex) {
            throw failure("底片冲洗失败", ex);
        }
    }

    record Page(int slot, int mapId, byte[] item) {}

    synchronized List<Page> pages(UUID album) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement(
                "SELECT slot,map_id,item FROM album_pages WHERE album=? ORDER BY slot")) {
            sql.setString(1, album.toString());
            List<Page> pages = new ArrayList<>();
            try (ResultSet row = sql.executeQuery()) {
                while (row.next()) pages.add(new Page(row.getInt(1), row.getInt(2), row.getBytes(3)));
            }
            return pages;
        } catch (SQLException ex) {
            throw failure("无法读取相册", ex);
        }
    }

    synchronized boolean insertPage(UUID album, Page page) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement(
                "INSERT OR IGNORE INTO album_pages(album,slot,map_id,item) "
                        + "SELECT ?,?,map_id,? FROM prints WHERE map_id=? AND grid_size=1")) {
            sql.setString(1, album.toString());
            sql.setInt(2, page.slot());
            sql.setBytes(3, page.item());
            sql.setInt(4, page.mapId());
            return sql.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw failure("无法收藏照片", ex);
        }
    }

    synchronized boolean removePage(UUID album, Page page) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement(
                "DELETE FROM album_pages WHERE album=? AND slot=? AND map_id=? AND item=?")) {
            sql.setString(1, album.toString());
            sql.setInt(2, page.slot());
            sql.setInt(3, page.mapId());
            sql.setBytes(4, page.item());
            return sql.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw failure("无法取出照片", ex);
        }
    }

    synchronized void finishPhoto(UUID photoId, String caption, byte[] thumbnail) {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "UPDATE photos SET caption=?,image=? WHERE id=? AND image IS NULL")) {
            statement.setString(1, caption == null ? "" : caption);
            statement.setBytes(2, thumbnail);
            statement.setString(3, photoId.toString());
            requireOne(statement.executeUpdate());
        } catch (SQLException exception) {
            throw failure("No se pudo guardar la fotografía en el rollo", exception);
        }
    }

    synchronized void savePrint(UUID photoId, int mapId, byte[] pixels) {
        savePrint(photoId, mapId, pixels, 1, 0, 0, null);
    }

    synchronized void savePrint(UUID photoId, int mapId, byte[] pixels,
                                int gridSize, int tileX, int tileY) {
        savePrint(photoId, mapId, pixels, gridSize, tileX, tileY, null);
    }

    synchronized void savePrint(UUID photoId, int mapId, byte[] pixels, int gridSize, int tileX, int tileY, ShotInfo info) {
        if (pixels == null || pixels.length != 128 * 128) {
            throw new IllegalArgumentException("El mapa debe contener 16384 píxeles");
        }
        if (gridSize < 1 || tileX < 0 || tileY < 0 || tileX >= gridSize || tileY >= gridSize) {
            throw new IllegalArgumentException("La posición del mapa no es válida");
        }
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "INSERT OR REPLACE INTO prints(map_id,photo_id,pixels,grid_size,tile_x,tile_y,created_at) "
                        + "VALUES(?,?,?,?,?,?,?)")) {
            connection.setAutoCommit(false);
            statement.setInt(1, mapId);
            statement.setString(2, photoId.toString());
            statement.setBytes(3, pixels);
            statement.setInt(4, gridSize);
            statement.setInt(5, tileX);
            statement.setInt(6, tileY);
            statement.setLong(7, System.currentTimeMillis());
            statement.executeUpdate();
            archive(connection, photoId, info, mapId);
            connection.commit();
        } catch (SQLException exception) {
            throw failure("No se pudo guardar la impresión fotográfica", exception);
        }
    }

    synchronized List<PrintRecord> prints() {
        List<PrintRecord> prints = new ArrayList<>();
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "SELECT map_id,photo_id,pixels,grid_size,tile_x,tile_y FROM prints ORDER BY map_id");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                byte[] pixels = result.getBytes("pixels");
                if (pixels != null && pixels.length == 128 * 128) {
                    prints.add(new PrintRecord(result.getInt("map_id"),
                            UUID.fromString(result.getString("photo_id")), pixels,
                            result.getInt("grid_size"), result.getInt("tile_x"), result.getInt("tile_y")));
                }
            }
            return List.copyOf(prints);
        } catch (SQLException exception) {
            throw failure("No se pudieron restaurar las impresiones", exception);
        }
    }

    synchronized Optional<PrintRecord> print(int mapId) {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "SELECT map_id,photo_id,pixels,grid_size,tile_x,tile_y FROM prints WHERE map_id=?")) {
            statement.setInt(1, mapId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                byte[] pixels = result.getBytes("pixels");
                if (pixels == null || pixels.length != 128 * 128) {
                    return Optional.empty();
                }
                return Optional.of(new PrintRecord(result.getInt("map_id"),
                        UUID.fromString(result.getString("photo_id")), pixels,
                        result.getInt("grid_size"), result.getInt("tile_x"), result.getInt("tile_y")));
            }
        } catch (SQLException exception) {
            throw failure("No se pudo consultar la impresión", exception);
        }
    }

    synchronized void saveRender(UUID photoId, int gridSize, byte[] pixels) {
        int expected = 128 * gridSize * 128 * gridSize;
        if (gridSize < 2 || gridSize > 4 || pixels == null || pixels.length != expected) {
            throw new IllegalArgumentException("La ampliación no tiene dimensiones válidas");
        }
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "INSERT OR REPLACE INTO photo_renders(photo_id,grid_size,pixels,created_at) VALUES(?,?,?,?)")) {
            statement.setString(1, photoId.toString());
            statement.setInt(2, gridSize);
            statement.setBytes(3, pixels);
            statement.setLong(4, System.currentTimeMillis());
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw failure("No se pudo guardar la ampliación fotográfica", exception);
        }
    }

    synchronized Optional<byte[]> render(UUID photoId, int gridSize) {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "SELECT pixels FROM photo_renders WHERE photo_id=? AND grid_size=?")) {
            statement.setString(1, photoId.toString());
            statement.setInt(2, gridSize);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                byte[] pixels = result.getBytes(1);
                int expected = 128 * gridSize * 128 * gridSize;
                return pixels != null && pixels.length == expected
                        ? Optional.of(pixels.clone()) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw failure("No se pudo consultar la ampliación", exception);
        }
    }

    synchronized boolean deleteRender(UUID photoId, int gridSize) {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM photo_renders WHERE photo_id=? AND grid_size=?")) {
            statement.setString(1, photoId.toString());
            statement.setInt(2, gridSize);
            return statement.executeUpdate() == 1;
        } catch (SQLException exception) {
            throw failure("No se pudo consumir la ampliación", exception);
        }
    }

    /** 消耗一张单格原片；最后一张原片消失时才清理共享的放大源图。 */
    synchronized OriginalConsumption consumeOriginal(int mapId) {
        return consumeOriginal(mapId, List.of(), null, "");
    }

    /** 拼块、待交付记录和原片消耗共用同一个事务，避免中途失败只存下半幅图。 */
    synchronized OriginalConsumption consumeOriginal(int mapId, List<PrintRecord> tiles, UUID owner, String title) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                UUID photoId;
                int gridSize;
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT photo_id,grid_size FROM prints WHERE map_id=?")) {
                    select.setInt(1, mapId);
                    try (ResultSet result = select.executeQuery()) {
                        if (!result.next()) {
                            return rollback(connection, OriginalConsumption.missing());
                        }
                        photoId = UUID.fromString(result.getString("photo_id"));
                        gridSize = result.getInt("grid_size");
                    }
                }
                if (gridSize != 1) {
                    return rollback(connection, OriginalConsumption.missing());
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM prints WHERE map_id=? AND grid_size=1 "
                                + "AND NOT EXISTS (SELECT 1 FROM album_pages WHERE map_id=prints.map_id)")) {
                    delete.setInt(1, mapId);
                    if (delete.executeUpdate() != 1) {
                        return rollback(connection, OriginalConsumption.missing());
                    }
                }
                if (!tiles.isEmpty()) saveTiles(connection, photoId, tiles, owner, title);
                int remaining;
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM prints WHERE photo_id=? AND grid_size=1")) {
                    count.setString(1, photoId.toString());
                    try (ResultSet result = count.executeQuery()) {
                        remaining = result.next() ? result.getInt(1) : 0;
                    }
                }
                boolean sourceDeleted = false;
                if (remaining == 0) {
                    try (PreparedStatement delete = connection.prepareStatement(
                            "DELETE FROM photo_renders WHERE photo_id=?")) {
                        delete.setString(1, photoId.toString());
                        sourceDeleted = delete.executeUpdate() > 0;
                    }
                }
                connection.commit();
                return new OriginalConsumption(true, photoId, remaining, sourceDeleted);
            } catch (SQLException | RuntimeException exception) {
                rollbackQuietly(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo consumir la Instax original", exception);
        }
    }

    private static void saveTiles(Connection connection, UUID photoId, List<PrintRecord> tiles,
                                  UUID owner, String title) throws SQLException {
        int grid = tiles.getFirst().gridSize();
        if (grid < 2 || grid > 4 || tiles.size() != grid * grid) throw new IllegalArgumentException("Mural incompleto");
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO prints(map_id,photo_id,pixels,grid_size,tile_x,tile_y,created_at) VALUES(?,?,?,?,?,?,?)");
             PreparedStatement pending = connection.prepareStatement(
                     "INSERT INTO pending_tiles(map_id,player_uuid,title) VALUES(?,?,?)")) {
            for (int i = 0; i < tiles.size(); i++) {
                PrintRecord tile = tiles.get(i);
                if (!photoId.equals(tile.photoId()) || tile.gridSize() != grid || tile.tileX() != i % grid
                        || tile.tileY() != i / grid || tile.pixels.length != 128 * 128) {
                    throw new IllegalArgumentException("Pieza de mural inválida");
                }
                insert.setInt(1, tile.mapId());
                insert.setString(2, photoId.toString());
                insert.setBytes(3, tile.pixels);
                insert.setInt(4, grid);
                insert.setInt(5, tile.tileX());
                insert.setInt(6, tile.tileY());
                insert.setLong(7, System.currentTimeMillis());
                insert.addBatch();
                pending.setInt(1, tile.mapId());
                pending.setString(2, owner.toString());
                pending.setString(3, title);
                pending.addBatch();
            }
            insert.executeBatch();
            pending.executeBatch();
        }
    }

    record PendingTile(int mapId, int gridSize, int tileX, int tileY, String title) {}

    synchronized List<PendingTile> pendingTiles(UUID player) {
        try (Connection connection = connect(); PreparedStatement select = connection.prepareStatement(
                "SELECT map_id,grid_size,tile_x,tile_y,title FROM pending_tiles JOIN prints USING(map_id) "
                        + "WHERE player_uuid=? ORDER BY map_id")) {
            select.setString(1, player.toString());
            List<PendingTile> tiles = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) tiles.add(new PendingTile(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                        rs.getInt(4), rs.getString(5)));
            }
            return tiles;
        } catch (SQLException error) {
            throw failure("No se pudieron leer las entregas pendientes", error);
        }
    }

    synchronized void acknowledgeTiles(UUID player, List<Integer> mapIds) {
        try (Connection connection = connect(); PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM pending_tiles WHERE map_id=? AND player_uuid=?")) {
            connection.setAutoCommit(false);
            for (int id : mapIds) {
                delete.setInt(1, id);
                delete.setString(2, player.toString());
                delete.addBatch();
            }
            delete.executeBatch();
            connection.commit();
        } catch (SQLException error) {
            throw failure("No se pudo confirmar la entrega", error);
        }
    }

    synchronized int originalCount(UUID photoId) {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM prints WHERE photo_id=? AND grid_size=1")) {
            statement.setString(1, photoId.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        } catch (SQLException exception) {
            throw failure("No se pudieron contar las Instax originales", exception);
        }
    }

    synchronized Album album(UUID cameraId) {
        try (Connection connection = connect()) {
            CameraRecord camera = readCamera(connection, cameraId);
            if (camera == null) {
                return new Album(List.of());
            }
            List<AlbumRoll> rolls = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT * FROM rolls WHERE camera_id=? ORDER BY position")) {
                statement.setString(1, cameraId.toString());
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        RollRecord roll = mapRoll(result);
                        rolls.add(new AlbumRoll(roll, photos(connection, roll.id())));
                    }
                }
            }
            return new Album(List.copyOf(rolls));
        } catch (SQLException exception) {
            throw failure("No se pudo abrir el álbum", exception);
        }
    }

    synchronized int remainingExposures(UUID cameraId) {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(SUM(capacity-exposures),0) FROM rolls WHERE camera_id=? AND state=?")) {
            statement.setString(1, cameraId.toString());
            statement.setString(2, ACTIVE);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo consultar el rollo", exception);
        }
    }

    synchronized boolean destroyCamera(UUID cameraId, long expectedRevision) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement photos = connection.prepareStatement(
                        "DELETE FROM photos WHERE roll_id IN (SELECT id FROM rolls WHERE camera_id=?)")) {
                    photos.setString(1, cameraId.toString());
                    photos.executeUpdate();
                }
                try (PreparedStatement rolls = connection.prepareStatement("DELETE FROM rolls WHERE camera_id=?")) {
                    rolls.setString(1, cameraId.toString());
                    rolls.executeUpdate();
                }
                int changed;
                clearCard(connection, cameraId);
                try (PreparedStatement camera = connection.prepareStatement(
                        "DELETE FROM cameras WHERE id=? AND revision=?")) {
                    camera.setString(1, cameraId.toString());
                    camera.setLong(2, expectedRevision);
                    changed = camera.executeUpdate();
                }
                if (changed != 1) {
                    connection.rollback();
                    return false;
                }
                connection.commit();
                return true;
            } catch (SQLException exception) {
                rollbackQuietly(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo eliminar la cámara", exception);
        }
    }

    synchronized boolean destroyRoll(UUID rollId, long expectedRevision) {
        try (Connection connection = connect()) {
            RollRecord roll = readRoll(connection, rollId);
            if (roll == null || roll.cameraId() != null || roll.revision() != expectedRevision) {
                return false;
            }
            try (PreparedStatement photos = connection.prepareStatement("DELETE FROM photos WHERE roll_id=?")) {
                photos.setString(1, rollId.toString());
                photos.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM rolls WHERE id=? AND revision=? AND camera_id IS NULL")) {
                statement.setString(1, rollId.toString());
                statement.setLong(2, expectedRevision);
                return statement.executeUpdate() == 1;
            }
        } catch (SQLException exception) {
            throw failure("No se pudo eliminar el rollo", exception);
        }
    }

    synchronized Stats stats() {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            int cameras;
            int rolls;
            int photos;
            try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM cameras")) {
                result.next();
                cameras = result.getInt(1);
            }
            try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM rolls")) {
                result.next();
                rolls = result.getInt(1);
            }
            try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM prints")) {
                result.next();
                photos = result.getInt(1);
            }
            return new Stats(cameras, rolls, photos);
        } catch (SQLException exception) {
            throw failure("No se pudieron consultar las estadísticas", exception);
        }
    }

    private List<PhotoRecord> photos(Connection connection, UUID rollId) throws SQLException {
        List<PhotoRecord> photos = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM photos WHERE roll_id=? AND image IS NOT NULL ORDER BY slot")) {
            statement.setString(1, rollId.toString());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    photos.add(new PhotoRecord(
                            UUID.fromString(result.getString("id")),
                            rollId,
                            result.getInt("slot"),
                            UUID.fromString(result.getString("player_uuid")),
                            result.getString("player_name"),
                            result.getLong("created_at"),
                            result.getString("caption"),
                            result.getBytes("image")
                    ));
                }
            }
        }
        return List.copyOf(photos);
    }

    private RollRecord firstAvailableRoll(Connection connection, UUID cameraId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM rolls WHERE camera_id=? AND state=? AND exposures<capacity ORDER BY position LIMIT 1")) {
            statement.setString(1, cameraId.toString());
            statement.setString(2, ACTIVE);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? mapRoll(result) : null;
            }
        }
    }

    private CameraRecord readCamera(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT cameras.*,(SELECT COUNT(*) FROM camera_card WHERE camera_id=cameras.id) AS used "
                        + "FROM cameras WHERE id=?")) {
            statement.setString(1, id.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return new CameraRecord(id, result.getLong("revision"), result.getString("state"),
                        result.getInt("damage"), result.getInt("shutter_count"), result.getInt("max_damage"),
                        new CameraBody(result.getInt("cinema") == 1 ? CameraBody.Model.MIRA_C
                                : CameraBody.Model.valueOf(result.getString("model")),
                                result.getInt("charge"), result.getInt("used")));
            }
        }
    }

    private RollRecord readRoll(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM rolls WHERE id=?")) {
            statement.setString(1, id.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? mapRoll(result) : null;
            }
        }
    }

    private static RollRecord mapRoll(ResultSet result) throws SQLException {
        String camera = result.getString("camera_id");
        int position = result.getInt("position");
        return new RollRecord(UUID.fromString(result.getString("id")), result.getLong("revision"),
                result.getString("state"), result.getInt("exposures"), result.getInt("capacity"),
                camera == null ? null : UUID.fromString(camera), camera == null ? null : position,
                FilmStock.valueOf(result.getString("stock")));
    }

    Connection connect() throws SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=5000");
        }
        return connection;
    }

    private static void ensureColumn(Connection connection, String table, String column, String definition)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA table_info(" + table + ")");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                if (column.equalsIgnoreCase(result.getString("name"))) {
                    return;
                }
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private static void update(Connection connection, String sql, long now, String id, long revision)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, now);
            statement.setString(2, id);
            statement.setLong(3, revision);
            requireOne(statement.executeUpdate());
        }
    }

    private static void requireOne(int changed) throws SQLException {
        if (changed != 1) {
            throw new SQLException("La revisión cambió durante la operación");
        }
    }

    private static <T> T rollback(Connection connection, T value) throws SQLException {
        connection.rollback();
        return value;
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
        }
    }

    private static IllegalStateException failure(String message, SQLException exception) {
        return new IllegalStateException(message + ": " + exception.getMessage(), exception);
    }

    @Override
    public void close() {
        // 每次操作都自行关闭短连接，这里没有常驻连接需要释放。
    }

    record CameraRecord(UUID id, long revision, String state, int damage, int shutterCount, int maxDamage,
                        CameraBody body) {
        CameraRecord repaired(int target) {
            int value = Math.clamp(target, 0, maxDamage);
            return new CameraRecord(id, revision + 1, value >= maxDamage ? WORN : ACTIVE,
                    value, shutterCount, maxDamage, body);
        }

        CameraRecord(UUID id, long revision, String state, int damage, int shutterCount, int maxDamage) {
            this(id, revision, state, damage, shutterCount, maxDamage, CameraBody.STANDARD);
        }
    }

    /** exposures 表示已使用次数，capacity 为总容量；装载时另记所属相机与顺序。 */
    record RollRecord(UUID id, long revision, String state, int exposures, int capacity,
                      UUID cameraId, Integer position, FilmStock stock) {
    }

    record PhotoRecord(UUID id, UUID rollId, int slot, UUID playerId, String playerName,
                       long createdAt, String caption, byte[] image) {
        PhotoRecord {
            image = image.clone();
        }

        @Override
        public byte[] image() {
            return image.clone();
        }
    }

    /** 每张地图对应一条记录；同一照片的副本和拼块共用 photoId，但各有 mapId。 */
    record PrintRecord(int mapId, UUID photoId, byte[] pixels, int gridSize, int tileX, int tileY) {
        PrintRecord {
            pixels = pixels.clone();
        }

        @Override
        public byte[] pixels() {
            return pixels.clone();
        }
    }

    record OriginalConsumption(boolean consumed, UUID photoId, int remainingOriginals,
                               boolean sourceDeleted) {
        static OriginalConsumption missing() {
            return new OriginalConsumption(false, null, 0, false);
        }
    }

    record AlbumRoll(RollRecord roll, List<PhotoRecord> photos) {
    }

    record Album(List<AlbumRoll> rolls) {
    }

    record Stats(int cameras, int rolls, int photos) {
    }

    record ChallengeProgress(int count, boolean claimed) {
    }

    record CommissionState(boolean accepted, boolean completed, boolean claimed, String payout) {
        static final CommissionState NONE = new CommissionState(false, false, false, null);

        static CommissionState fromStatus(int status, String payout) {
            return new CommissionState(status >= 1, status >= 2, status >= 3, payout);
        }
    }

    record Attachment(boolean success, String message, CameraRecord camera, RollRecord roll) {
        static Attachment success(CameraRecord camera, RollRecord roll) {
            return new Attachment(true, "", camera, roll);
        }

        static Attachment failure(String message) {
            return new Attachment(false, message, null, null);
        }
    }

    enum ShotStatus { OK, UNKNOWN, DUPLICATE, WORN, NO_FILM, EMPTY, FULL }

    record ShotResult(ShotStatus status, String message, UUID photoId, CameraRecord camera,
                      RollRecord roll, boolean rollConsumed) {
        static ShotResult success(UUID photoId, CameraRecord camera, RollRecord roll, boolean rollConsumed) {
            return new ShotResult(ShotStatus.OK, "", photoId, camera, roll, rollConsumed);
        }

        static ShotResult failure(ShotStatus status, String message) {
            return new ShotResult(status, message, null, null, null, false);
        }

        boolean success() {
            return status == ShotStatus.OK;
        }
    }
}
