package com.smarthome.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 相册主机侧 SQLite 索引库（root/.album/album.db，落在主机 SSD，不随外接盘拔插丢失）。
 * 三张表：photo（地点/相似/拍摄时间索引）、thumb_cache（缩略图 LRU 元数据）、index_meta（断点/版本）。
 * 单连接 + WAL + synchronized：夜间索引写与白天浏览读串行化，WAL 保证读不阻塞、崩溃可恢复。
 * 原生库加载失败或 album.enabled=false 时 conn=null，全部方法降级为空操作，浏览/上传不受影响。
 * 后续 Python ML 侧车（人脸/场景/证件）用内置 sqlite3 直接读写同一 photo 表，跨语言零桥接。
 */
@Service
public class AlbumStore {

    private static final Logger log = LoggerFactory.getLogger(AlbumStore.class);

    private final Path dbFile;
    private Connection conn;

    @Autowired
    public AlbumStore(@Value("${file-browser.directory:./data/family-space}") String directory,
                      @Value("${album.enabled:true}") boolean enabled) {
        this(enabled ? Paths.get(directory).toAbsolutePath().normalize().resolve(".album").resolve("album.db") : null);
    }

    AlbumStore(Path dbFile) {
        this.dbFile = dbFile;
        if (dbFile == null) return;
        try {
            Files.createDirectories(dbFile.getParent());
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA busy_timeout=5000");
                st.execute("PRAGMA foreign_keys=ON");
            }
            initSchema();
            log.info("相册索引库就绪：{}", dbFile);
        } catch (SQLException | IOException | RuntimeException ex) {
            conn = null;
            log.warn("相册索引库初始化失败（地点/相似分类降级关闭，文件浏览不受影响）：{}", ex.getMessage());
        }
    }

    private void initSchema() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS photo(
                      rel TEXT PRIMARY KEY, drive TEXT NOT NULL, name TEXT NOT NULL,
                      size INTEGER NOT NULL, mtime INTEGER NOT NULL, kind TEXT NOT NULL,
                      phash INTEGER NOT NULL DEFAULT 0, lat REAL, lon REAL, place TEXT,
                      place_source TEXT,
                      capture INTEGER NOT NULL DEFAULT 0, similar_group INTEGER NOT NULL DEFAULT -1,
                      status TEXT NOT NULL DEFAULT 'ok', indexed_at INTEGER NOT NULL)
                    """);
            // 老库升级：place_source 记录地点来源（gps/manual），手工地点不被重索引覆盖
            ensureColumn("photo", "place_source", "TEXT");
            // 老库升级：emb = 语义嵌入向量 BLOB（512×float32 小端），NULL=未算/模型未启用
            ensureColumn("photo", "emb", "BLOB");
            // 老库升级：scene = Places365 场景规范键，scene_score = top-1 softmax 置信度
            ensureColumn("photo", "scene", "TEXT");
            ensureColumn("photo", "scene_score", "REAL");
            // 老库升级：faces_at = 人脸扫描完成时间戳，NULL=未扫（区分「扫过无脸」与「没扫过」）
            ensureColumn("photo", "faces_at", "INTEGER");
            // 老库升级：doc_type = 证件探针预测类别（none=非证件），doc_score = top-1 概率
            ensureColumn("photo", "doc_type", "TEXT");
            ensureColumn("photo", "doc_score", "REAL");
            st.execute("CREATE INDEX IF NOT EXISTS idx_photo_scene ON photo(scene)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_photo_doc ON photo(doc_type)");
            // 证件人工标注（训练样本，预测时优先级高于模型输出）
            st.execute("""
                    CREATE TABLE IF NOT EXISTS doc_label(
                      rel TEXT PRIMARY KEY, label TEXT NOT NULL, at INTEGER NOT NULL)
                    """);
            // 证件线性探针权重（单行表）：labels 逗号分隔，weights/bias 为小端 float32 BLOB
            st.execute("""
                    CREATE TABLE IF NOT EXISTS doc_model(
                      id INTEGER PRIMARY KEY CHECK(id=1), labels TEXT NOT NULL, weights BLOB NOT NULL,
                      bias BLOB NOT NULL, samples INTEGER NOT NULL, fingerprint TEXT NOT NULL,
                      trained_at INTEGER NOT NULL)
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS face(
                      id INTEGER PRIMARY KEY AUTOINCREMENT,
                      rel TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, w REAL NOT NULL, h REAL NOT NULL,
                      score REAL NOT NULL, emb BLOB NOT NULL, person_id INTEGER NOT NULL DEFAULT -1,
                      indexed_at INTEGER NOT NULL)
                    """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_face_rel ON face(rel)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_face_person ON face(person_id)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS person(
                      id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, created_at INTEGER NOT NULL)
                    """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_photo_drive ON photo(drive)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_photo_status ON photo(status)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_photo_place ON photo(place)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_photo_group ON photo(similar_group)");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS thumb_cache(
                      key TEXT PRIMARY KEY, rel TEXT, bytes INTEGER NOT NULL, atime INTEGER NOT NULL)
                    """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_thumb_atime ON thumb_cache(atime)");
            st.execute("CREATE TABLE IF NOT EXISTS index_meta(k TEXT PRIMARY KEY, v TEXT)");
        }
    }

    /** 幂等补列：老库缺列时 ALTER 添加，新库已是 CREATE 定义的一部分，直接命中返回。 */
    private void ensureColumn(String table, String column, String type) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) return;
            }
        }
        try (Statement st = conn.createStatement()) {
            st.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
            log.info("相册索引库补列：{}.{}", table, column);
        }
    }

    public boolean available() {
        return conn != null;
    }

    public Path dbFile() {
        return dbFile;
    }

    /** 索引照片行。lat/lon/place 可空（无 GPS）；similar_group=-1 表示未分组。 */
    public record PhotoRow(String rel, String drive, String name, long size, long mtime, String kind,
                           long phash, Double lat, Double lon, String place, long capture,
                           int similarGroup, String status, long indexedAt) {}

    public synchronized void upsertPhoto(PhotoRow r) {
        upsertPhoto(r, r.place() == null ? null : "gps");
    }

    /**
     * 索引照片行并标注地点来源（gps / manual）。
     * 已手工指定地点（place_source='manual'）的行，重索引时不覆盖 place 与 place_source，
     * 否则整库重建会把手动纠正的地点冲回「其他地点」。
     */
    public synchronized void upsertPhoto(PhotoRow r, String placeSource) {
        if (conn == null) return;
        String sql = """
                INSERT INTO photo(rel,drive,name,size,mtime,kind,phash,lat,lon,place,place_source,capture,similar_group,status,indexed_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(rel) DO UPDATE SET
                  drive=excluded.drive, name=excluded.name, size=excluded.size, mtime=excluded.mtime,
                  kind=excluded.kind, phash=excluded.phash, lat=excluded.lat, lon=excluded.lon,
                  place=CASE WHEN photo.place_source='manual' THEN photo.place ELSE excluded.place END,
                  place_source=CASE WHEN photo.place_source='manual' THEN photo.place_source ELSE excluded.place_source END,
                  capture=excluded.capture, status=excluded.status, indexed_at=excluded.indexed_at,
                  emb=CASE WHEN photo.size=excluded.size AND photo.mtime=excluded.mtime THEN photo.emb ELSE NULL END,
                  scene=CASE WHEN photo.size=excluded.size AND photo.mtime=excluded.mtime THEN photo.scene ELSE NULL END,
                  scene_score=CASE WHEN photo.size=excluded.size AND photo.mtime=excluded.mtime THEN photo.scene_score ELSE NULL END,
                  faces_at=CASE WHEN photo.size=excluded.size AND photo.mtime=excluded.mtime THEN photo.faces_at ELSE NULL END,
                  doc_type=CASE WHEN photo.size=excluded.size AND photo.mtime=excluded.mtime THEN photo.doc_type ELSE NULL END,
                  doc_score=CASE WHEN photo.size=excluded.size AND photo.mtime=excluded.mtime THEN photo.doc_score ELSE NULL END
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, r.rel());
            ps.setString(2, r.drive());
            ps.setString(3, r.name());
            ps.setLong(4, r.size());
            ps.setLong(5, r.mtime());
            ps.setString(6, r.kind());
            ps.setLong(7, r.phash());
            if (r.lat() == null) ps.setNull(8, java.sql.Types.REAL); else ps.setDouble(8, r.lat());
            if (r.lon() == null) ps.setNull(9, java.sql.Types.REAL); else ps.setDouble(9, r.lon());
            ps.setString(10, r.place());
            ps.setString(11, placeSource);
            ps.setLong(12, r.capture());
            ps.setInt(13, r.similarGroup());
            ps.setString(14, r.status());
            ps.setLong(15, r.indexedAt());
            ps.executeUpdate();
        } catch (SQLException ex) {
            log.warn("写入照片索引失败 {}：{}", r.rel(), ex.getMessage());
        }
    }

    public synchronized PhotoRow getPhoto(String rel) {
        if (conn == null) return null;
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM photo WHERE rel=?")) {
            ps.setString(1, rel);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readPhoto(rs) : null;
            }
        } catch (SQLException ex) {
            return null;
        }
    }

    public synchronized List<PhotoRow> allOkPhotos() {
        return queryPhotos("SELECT * FROM photo WHERE status='ok'", null);
    }

    public synchronized List<PhotoRow> allPhotos() {
        return queryPhotos("SELECT * FROM photo", null);
    }

    /** 在线盘上的有效照片；drives 为 null 表示不过滤（本地开发单目录）。 */
    public synchronized List<PhotoRow> okPhotosOnDrives(Collection<String> drives) {
        if (drives == null) return allOkPhotos();
        if (drives.isEmpty()) return List.of();
        StringBuilder sql = new StringBuilder("SELECT * FROM photo WHERE status='ok' AND drive IN (");
        List<String> list = new ArrayList<>(drives);
        for (int i = 0; i < list.size(); i++) sql.append(i == 0 ? "?" : ",?");
        sql.append(")");
        return queryPhotos(sql.toString(), list);
    }

    private List<PhotoRow> queryPhotos(String sql, List<String> args) {
        List<PhotoRow> out = new ArrayList<>();
        if (conn == null) return out;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (args != null) for (int i = 0; i < args.size(); i++) ps.setString(i + 1, args.get(i));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(readPhoto(rs));
            }
        } catch (SQLException ex) {
            log.warn("查询照片索引失败：{}", ex.getMessage());
        }
        return out;
    }

    private static PhotoRow readPhoto(ResultSet rs) throws SQLException {
        double lat = rs.getDouble("lat");
        boolean latNull = rs.wasNull();
        double lon = rs.getDouble("lon");
        boolean lonNull = rs.wasNull();
        return new PhotoRow(rs.getString("rel"), rs.getString("drive"), rs.getString("name"),
                rs.getLong("size"), rs.getLong("mtime"), rs.getString("kind"), rs.getLong("phash"),
                latNull ? null : lat, lonNull ? null : lon, rs.getString("place"), rs.getLong("capture"),
                rs.getInt("similar_group"), rs.getString("status"), rs.getLong("indexed_at"));
    }

    public synchronized void deletePhoto(String rel) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM photo WHERE rel=?")) {
            ps.setString(1, rel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        deleteFaces(rel);
        deleteDocLabels(List.of(rel));
    }

    public synchronized void deletePhotos(Collection<String> rels) {
        if (conn == null || rels.isEmpty()) return;
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM photo WHERE rel=?")) {
            for (String rel : rels) { ps.setString(1, rel); ps.addBatch(); }
            ps.executeBatch();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM face WHERE rel=?")) {
            for (String rel : rels) { ps.setString(1, rel); ps.addBatch(); }
            ps.executeBatch();
        } catch (SQLException ignored) {
        }
        deleteDocLabels(rels);
    }

    /** 移动/改名：内容不变只换键，保留已算好的 phash/GPS/地点/分组，避免重算。 */
    public synchronized void rekey(String oldRel, String newRel, String newName, String newDrive) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE photo SET rel=?, name=?, drive=? WHERE rel=?")) {
            ps.setString(1, newRel);
            ps.setString(2, newName);
            ps.setString(3, newDrive);
            ps.setString(4, oldRel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement("UPDATE face SET rel=? WHERE rel=?")) {
            ps.setString(1, newRel);
            ps.setString(2, oldRel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement("UPDATE doc_label SET rel=? WHERE rel=?")) {
            ps.setString(1, newRel);
            ps.setString(2, oldRel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    /** 删除文件夹时连带其后代索引行（rel 本身或 rel/ 前缀）。 */
    public synchronized void deletePrefix(String rel) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM photo WHERE rel=? OR rel LIKE ? || '/%'")) {
            ps.setString(1, rel);
            ps.setString(2, rel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM face WHERE rel=? OR rel LIKE ? || '/%'")) {
            ps.setString(1, rel);
            ps.setString(2, rel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM doc_label WHERE rel=? OR rel LIKE ? || '/%'")) {
            ps.setString(1, rel);
            ps.setString(2, rel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    /** 移动文件夹：精确键改名 + 后代键按前缀整体迁移（保留 phash/GPS/分组），drive 统一改为新盘。 */
    public synchronized void rekeyPrefix(String oldRel, String newRel, String newDrive) {
        if (conn == null) return;
        rekey(oldRel, newRel, lastSegment(newRel), newDrive);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE photo SET rel=? || substr(rel, ?), drive=? WHERE rel LIKE ? || '/%'")) {
            ps.setString(1, newRel);
            ps.setInt(2, oldRel.length() + 1);
            ps.setString(3, newDrive);
            ps.setString(4, oldRel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE face SET rel=? || substr(rel, ?) WHERE rel LIKE ? || '/%'")) {
            ps.setString(1, newRel);
            ps.setInt(2, oldRel.length() + 1);
            ps.setString(3, oldRel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE doc_label SET rel=? || substr(rel, ?) WHERE rel LIKE ? || '/%'")) {
            ps.setString(1, newRel);
            ps.setInt(2, oldRel.length() + 1);
            ps.setString(3, oldRel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    private static String lastSegment(String rel) {
        int slash = rel.lastIndexOf('/');
        return slash < 0 ? rel : rel.substring(slash + 1);
    }

    /** 缩略图 LRU 条目（key + 关联 rel，存量批转的 rel 为 null），供夜间孤儿清理。 */
    public record ThumbEntry(String key, String rel) {}

    public synchronized List<ThumbEntry> thumbEntries() {
        List<ThumbEntry> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT key,rel FROM thumb_cache")) {
            while (rs.next()) out.add(new ThumbEntry(rs.getString(1), rs.getString(2)));
        } catch (SQLException ignored) {
        }
        return out;
    }

    /** 夜间重聚类后批量回写相似组号（单事务）。 */
    public synchronized void updateSimilarGroups(Map<String, Integer> relToGroup) {
        if (conn == null || relToGroup.isEmpty()) return;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE photo SET similar_group=? WHERE rel=?")) {
            conn.setAutoCommit(false);
            for (Map.Entry<String, Integer> e : relToGroup.entrySet()) {
                ps.setInt(1, e.getValue());
                ps.setString(2, e.getKey());
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
        } catch (SQLException ex) {
            log.warn("回写相似分组失败：{}", ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    // ===== 语义嵌入向量 =====

    public synchronized void updateEmbedding(String rel, byte[] emb) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE photo SET emb=? WHERE rel=?")) {
            ps.setBytes(1, emb);
            ps.setString(2, rel);
            ps.executeUpdate();
        } catch (SQLException ex) {
            log.warn("写入语义向量失败 {}：{}", rel, ex.getMessage());
        }
    }

    /** 有效照片的已算向量（rel → 小端 float32 BLOB），供夜间语义重聚类。 */
    public synchronized Map<String, byte[]> allEmbeddings() {
        Map<String, byte[]> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel,emb FROM photo WHERE status='ok' AND emb IS NOT NULL")) {
            while (rs.next()) out.put(rs.getString(1), rs.getBytes(2));
        } catch (SQLException ex) {
            log.warn("查询语义向量失败：{}", ex.getMessage());
        }
        return out;
    }

    /** 有效照片中尚未算向量的 rel（存量回填用）。 */
    public synchronized List<String> relsMissingEmbedding() {
        List<String> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel FROM photo WHERE status='ok' AND emb IS NULL")) {
            while (rs.next()) out.add(rs.getString(1));
        } catch (SQLException ex) {
            log.warn("查询待回填向量照片失败：{}", ex.getMessage());
        }
        return out;
    }

    // ===== 场景分类 =====

    public synchronized void updateScene(String rel, String scene, double score) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE photo SET scene=?, scene_score=? WHERE rel=?")) {
            ps.setString(1, scene);
            ps.setDouble(2, score);
            ps.setString(3, rel);
            ps.executeUpdate();
        } catch (SQLException ex) {
            log.warn("写入场景分类失败 {}：{}", rel, ex.getMessage());
        }
    }

    /** 有效照片的已分类场景（rel → 规范键）。 */
    public synchronized Map<String, String> allScenes() {
        Map<String, String> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel,scene FROM photo WHERE status='ok' AND scene IS NOT NULL")) {
            while (rs.next()) out.put(rs.getString(1), rs.getString(2));
        } catch (SQLException ex) {
            log.warn("查询场景分类失败：{}", ex.getMessage());
        }
        return out;
    }

    /** 有效照片中尚未分类的 rel（存量回填用）。 */
    public synchronized List<String> relsMissingScene() {
        List<String> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel FROM photo WHERE status='ok' AND scene IS NULL")) {
            while (rs.next()) out.add(rs.getString(1));
        } catch (SQLException ex) {
            log.warn("查询待分类照片失败：{}", ex.getMessage());
        }
        return out;
    }

    // ===== 地点来源与人工归置 =====

    /** 无地点的有效照片 rel 列表（用于按目录归集与人工打标）。 */
    public synchronized List<String> unplacedRels() {
        List<String> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel FROM photo WHERE status='ok' AND place IS NULL")) {
            while (rs.next()) out.add(rs.getString(1));
        } catch (SQLException ex) {
            log.warn("查询无地点照片失败：{}", ex.getMessage());
        }
        return out;
    }

    /**
     * 批量指定地点（source=manual）。单事务提交，任一失败整体回滚。
     * @return 实际更新的行数
     */
    public synchronized int assignPlace(Collection<String> rels, String place, String source) {
        if (conn == null || rels == null || rels.isEmpty()) return 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE photo SET place=?, place_source=? WHERE rel=?")) {
            conn.setAutoCommit(false);
            for (String rel : rels) {
                ps.setString(1, place);
                ps.setString(2, source);
                ps.setString(3, rel);
                ps.addBatch();
            }
            int[] counts = ps.executeBatch();
            conn.commit();
            int updated = 0;
            for (int c : counts) {
                if (c > 0 || c == Statement.SUCCESS_NO_INFO) updated++;
            }
            return updated;
        } catch (SQLException ex) {
            log.warn("批量设置地点失败：{}", ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
            return 0;
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    // ===== 人脸与人物 =====

    public record FaceRow(long id, String rel, double x, double y, double w, double h,
                          float score, byte[] emb, int personId) {}

    /** 轻量引用（不带向量），供人物桶/照片查询。 */
    public record FaceRef(long id, String rel, int personId, float score) {}

    /** 重扫某照片的人脸：整组替换（内容变了旧脸作废），并打 faces_at 标记。单事务。 */
    public synchronized void replaceFaces(String rel, List<FaceService.Face> faces) {
        if (conn == null) return;
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM face WHERE rel=?");
             PreparedStatement ins = conn.prepareStatement(
                     "INSERT INTO face(rel,x,y,w,h,score,emb,person_id,indexed_at) VALUES(?,?,?,?,?,?,?,-1,?)")) {
            conn.setAutoCommit(false);
            del.setString(1, rel);
            del.executeUpdate();
            long now = System.currentTimeMillis();
            for (FaceService.Face f : faces) {
                ins.setString(1, rel);
                ins.setDouble(2, f.x());
                ins.setDouble(3, f.y());
                ins.setDouble(4, f.w());
                ins.setDouble(5, f.h());
                ins.setFloat(6, f.score());
                ins.setBytes(7, PhotoEmbedService.toBytes(f.emb()));
                ins.setLong(8, now);
                ins.addBatch();
            }
            ins.executeBatch();
            try (PreparedStatement mark = conn.prepareStatement("UPDATE photo SET faces_at=? WHERE rel=?")) {
                mark.setLong(1, now);
                mark.setString(2, rel);
                mark.executeUpdate();
            }
            conn.commit();
        } catch (SQLException ex) {
            log.warn("写入人脸失败 {}：{}", rel, ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    public synchronized void deleteFaces(String rel) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM face WHERE rel=?")) {
            ps.setString(1, rel);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    /** 有效照片中尚未扫过人脸的 rel（faces_at IS NULL，含「扫过无脸」的排除）。 */
    public synchronized List<String> relsMissingFaces() {
        List<String> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel FROM photo WHERE status='ok' AND faces_at IS NULL")) {
            while (rs.next()) out.add(rs.getString(1));
        } catch (SQLException ex) {
            log.warn("查询待扫人脸照片失败：{}", ex.getMessage());
        }
        return out;
    }

    /** 未归属人物的脸（含向量），供夜间聚类。 */
    public synchronized List<FaceRow> unassignedFaces() {
        List<FaceRow> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,rel,x,y,w,h,score,emb,person_id FROM face WHERE person_id=-1 ORDER BY score DESC")) {
            while (rs.next()) out.add(readFace(rs));
        } catch (SQLException ex) {
            log.warn("查询未归属人脸失败：{}", ex.getMessage());
        }
        return out;
    }

    /** 已归属人物的脸向量（person → emb 列表），供质心计算。 */
    public synchronized Map<Integer, List<byte[]>> assignedEmbeddingsByPerson() {
        Map<Integer, List<byte[]>> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT person_id,emb FROM face WHERE person_id>=0")) {
            while (rs.next()) out.computeIfAbsent(rs.getInt(1), k -> new ArrayList<>()).add(rs.getBytes(2));
        } catch (SQLException ex) {
            log.warn("查询人物向量失败：{}", ex.getMessage());
        }
        return out;
    }

    private static FaceRow readFace(ResultSet rs) throws SQLException {
        return new FaceRow(rs.getLong("id"), rs.getString("rel"), rs.getDouble("x"), rs.getDouble("y"),
                rs.getDouble("w"), rs.getDouble("h"), rs.getFloat("score"), rs.getBytes("emb"), rs.getInt("person_id"));
    }

    public synchronized void updateFacePerson(long faceId, int personId) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE face SET person_id=? WHERE id=?")) {
            ps.setInt(1, personId);
            ps.setLong(2, faceId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            log.warn("归属人脸失败 {}：{}", faceId, ex.getMessage());
        }
    }

    /** 新建人物（name 可空=未命名），返回自增 id；失败返回 -1。 */
    public synchronized long createPerson(String name) {
        if (conn == null) return -1;
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO person(name,created_at) VALUES(?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setLong(2, System.currentTimeMillis());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1;
            }
        } catch (SQLException ex) {
            log.warn("新建人物失败：{}", ex.getMessage());
            return -1;
        }
    }

    public synchronized void renamePerson(long personId, String name) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE person SET name=? WHERE id=?")) {
            ps.setString(1, name);
            ps.setLong(2, personId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            log.warn("重命名人物失败 {}：{}", personId, ex.getMessage());
        }
    }

    /** 合并人物：from 的脸全部归入 into，删除 from。单事务。 */
    public synchronized void mergePersons(long from, long into) {
        if (conn == null || from == into) return;
        try (PreparedStatement upd = conn.prepareStatement("UPDATE face SET person_id=? WHERE person_id=?");
             PreparedStatement del = conn.prepareStatement("DELETE FROM person WHERE id=?")) {
            conn.setAutoCommit(false);
            upd.setLong(1, into);
            upd.setLong(2, from);
            upd.executeUpdate();
            del.setLong(1, from);
            del.executeUpdate();
            conn.commit();
        } catch (SQLException ex) {
            log.warn("合并人物失败 {}→{}：{}", from, into, ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    /** 纠错：把 personId 在指定照片里的脸改归 targetPersonId。返回更新行数。 */
    public synchronized int reassignFaces(int personId, Collection<String> rels, int targetPersonId) {
        if (conn == null || rels == null || rels.isEmpty()) return 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE face SET person_id=? WHERE person_id=? AND rel=?")) {
            conn.setAutoCommit(false);
            int updated = 0;
            for (String rel : rels) {
                ps.setInt(1, targetPersonId);
                ps.setInt(2, personId);
                ps.setString(3, rel);
                updated += ps.executeUpdate();
            }
            conn.commit();
            return updated;
        } catch (SQLException ex) {
            log.warn("人脸纠错失败：{}", ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
            return 0;
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    public synchronized List<FaceRef> faceRefs() {
        List<FaceRef> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id,rel,person_id,score FROM face WHERE person_id>=0")) {
            while (rs.next()) out.add(new FaceRef(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getFloat(4)));
        } catch (SQLException ex) {
            log.warn("查询人脸引用失败：{}", ex.getMessage());
        }
        return out;
    }

    public synchronized Map<Integer, String> personNames() {
        Map<Integer, String> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id,name FROM person")) {
            while (rs.next()) out.put(rs.getInt(1), rs.getString(2));
        } catch (SQLException ex) {
            log.warn("查询人物失败：{}", ex.getMessage());
        }
        return out;
    }

    /** 清理没有任何脸的空人物（合并/纠错后产生）。 */
    public synchronized void cleanupEmptyPersons() {
        if (conn == null) return;
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("DELETE FROM person WHERE id NOT IN (SELECT DISTINCT person_id FROM face WHERE person_id>=0)");
        } catch (SQLException ex) {
            log.warn("清理空人物失败：{}", ex.getMessage());
        }
    }

    // ===== 证件分类（人工标注 + 线性探针） =====

    public record DocSample(String rel, String label, byte[] emb) {}

    public record DocModelRow(List<String> labels, float[][] weights, float[] bias, int samples,
                              String fingerprint, long trainedAt) {}

    private void deleteDocLabels(Collection<String> rels) {
        if (conn == null || rels == null || rels.isEmpty()) return;
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM doc_label WHERE rel=?")) {
            for (String rel : rels) { ps.setString(1, rel); ps.addBatch(); }
            ps.executeBatch();
        } catch (SQLException ignored) {
        }
    }

    /** 人工标注/取消标注：label 为空则删除标注行。单事务。@return 受影响行数 */
    public synchronized int setDocLabels(Collection<String> rels, String label) {
        if (conn == null || rels == null || rels.isEmpty()) return 0;
        boolean clear = label == null || label.isBlank();
        try {
            conn.setAutoCommit(false);
            int updated = 0;
            if (clear) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM doc_label WHERE rel=?")) {
                    for (String rel : rels) {
                        ps.setString(1, rel);
                        updated += ps.executeUpdate();
                    }
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO doc_label(rel,label,at) VALUES(?,?,?)
                        ON CONFLICT(rel) DO UPDATE SET label=excluded.label, at=excluded.at
                        """)) {
                    long now = System.currentTimeMillis();
                    for (String rel : rels) {
                        ps.setString(1, rel);
                        ps.setString(2, label);
                        ps.setLong(3, now);
                        updated += ps.executeUpdate();
                    }
                }
            }
            conn.commit();
            return updated;
        } catch (SQLException ex) {
            log.warn("写入证件标注失败：{}", ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
            return 0;
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    public synchronized Map<String, String> docLabels() {
        Map<String, String> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel,label FROM doc_label")) {
            while (rs.next()) out.put(rs.getString(1), rs.getString(2));
        } catch (SQLException ex) {
            log.warn("查询证件标注失败：{}", ex.getMessage());
        }
        return out;
    }

    public synchronized Map<String, Integer> docLabelCounts() {
        Map<String, Integer> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT label,COUNT(*) FROM doc_label GROUP BY label")) {
            while (rs.next()) out.put(rs.getString(1), rs.getInt(2));
        } catch (SQLException ex) {
            log.warn("统计证件标注失败：{}", ex.getMessage());
        }
        return out;
    }

    /** 训练样本：已标注且已算向量的有效照片（无向量的标注等向量回填后下一轮再训）。 */
    public synchronized List<DocSample> docSamples() {
        List<DocSample> out = new ArrayList<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("""
                     SELECT d.rel,d.label,p.emb FROM doc_label d JOIN photo p ON p.rel=d.rel
                     WHERE p.status='ok' AND p.emb IS NOT NULL ORDER BY d.rel
                     """)) {
            while (rs.next()) out.add(new DocSample(rs.getString(1), rs.getString(2), rs.getBytes(3)));
        } catch (SQLException ex) {
            log.warn("查询证件训练样本失败：{}", ex.getMessage());
        }
        return out;
    }

    public synchronized void saveDocModel(DocModelRow row) {
        if (conn == null || row == null) return;
        int classes = row.weights().length;
        int dim = classes == 0 ? 0 : row.weights()[0].length;
        float[] flat = new float[classes * dim];
        for (int k = 0; k < classes; k++) System.arraycopy(row.weights()[k], 0, flat, k * dim, dim);
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO doc_model(id,labels,weights,bias,samples,fingerprint,trained_at) VALUES(1,?,?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET labels=excluded.labels, weights=excluded.weights,
                  bias=excluded.bias, samples=excluded.samples, fingerprint=excluded.fingerprint,
                  trained_at=excluded.trained_at
                """)) {
            ps.setString(1, String.join(",", row.labels()));
            ps.setBytes(2, PhotoEmbedService.toBytes(flat));
            ps.setBytes(3, PhotoEmbedService.toBytes(row.bias()));
            ps.setInt(4, row.samples());
            ps.setString(5, row.fingerprint());
            ps.setLong(6, row.trainedAt());
            ps.executeUpdate();
        } catch (SQLException ex) {
            log.warn("保存证件探针模型失败：{}", ex.getMessage());
        }
    }

    public synchronized DocModelRow loadDocModel() {
        if (conn == null) return null;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT labels,weights,bias,samples,fingerprint,trained_at FROM doc_model WHERE id=1")) {
            if (!rs.next()) return null;
            List<String> labels = List.of(rs.getString(1).split(","));
            float[] flat = PhotoEmbedService.toFloats(rs.getBytes(2));
            float[] bias = PhotoEmbedService.toFloats(rs.getBytes(3));
            int classes = labels.size();
            int dim = classes == 0 ? 0 : flat.length / classes;
            float[][] weights = new float[classes][dim];
            for (int k = 0; k < classes; k++) System.arraycopy(flat, k * dim, weights[k], 0, dim);
            return new DocModelRow(labels, weights, bias, rs.getInt(4), rs.getString(5), rs.getLong(6));
        } catch (SQLException | RuntimeException ex) {
            log.warn("读取证件探针模型失败：{}", ex.getMessage());
            return null;
        }
    }

    /** 批量回写证件预测（单事务）；预测为空则清空全部预测。 */
    public synchronized void updateDocs(Map<String, DocProbeService.Prediction> predictions) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE photo SET doc_type=?, doc_score=? WHERE rel=?")) {
            conn.setAutoCommit(false);
            for (Map.Entry<String, DocProbeService.Prediction> e : predictions.entrySet()) {
                ps.setString(1, e.getValue().label());
                ps.setDouble(2, e.getValue().score());
                ps.setString(3, e.getKey());
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
        } catch (SQLException ex) {
            log.warn("回写证件预测失败：{}", ex.getMessage());
            try { conn.rollback(); } catch (SQLException ignored) { }
        } finally {
            try { conn.setAutoCommit(true); } catch (SQLException ignored) { }
        }
    }

    public synchronized void clearDocTypes() {
        if (conn == null) return;
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("UPDATE photo SET doc_type=NULL, doc_score=NULL");
        } catch (SQLException ex) {
            log.warn("清空证件预测失败：{}", ex.getMessage());
        }
    }

    /** 有效照片的证件预测（rel → 类别键，含 none）。 */
    public synchronized Map<String, String> allDocTypes() {
        Map<String, String> out = new java.util.HashMap<>();
        if (conn == null) return out;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT rel,doc_type FROM photo WHERE status='ok' AND doc_type IS NOT NULL")) {
            while (rs.next()) out.put(rs.getString(1), rs.getString(2));
        } catch (SQLException ex) {
            log.warn("查询证件预测失败：{}", ex.getMessage());
        }
        return out;
    }

    // ===== 缩略图 LRU =====

    public synchronized void touchThumb(String key, String rel, long bytes) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO thumb_cache(key,rel,bytes,atime) VALUES(?,?,?,?)
                ON CONFLICT(key) DO UPDATE SET rel=excluded.rel, bytes=excluded.bytes, atime=excluded.atime
                """)) {
            ps.setString(1, key);
            ps.setString(2, rel);
            ps.setLong(3, bytes);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    /** 存量 PNG→JPEG 批转时登记，保留原文件 mtime 作为 atime，避免新转的全部排在 LRU 队尾。 */
    public synchronized void registerThumb(String key, String rel, long bytes, long atime) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO thumb_cache(key,rel,bytes,atime) VALUES(?,?,?,?)
                ON CONFLICT(key) DO UPDATE SET rel=excluded.rel, bytes=excluded.bytes, atime=excluded.atime
                """)) {
            ps.setString(1, key);
            ps.setString(2, rel);
            ps.setLong(3, bytes);
            ps.setLong(4, atime);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public synchronized java.util.Set<String> allThumbKeys() {
        java.util.Set<String> keys = new java.util.HashSet<>();
        if (conn == null) return keys;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT key FROM thumb_cache")) {
            while (rs.next()) keys.add(rs.getString(1));
        } catch (SQLException ignored) {
        }
        return keys;
    }

    public synchronized void removeThumb(String key) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM thumb_cache WHERE key=?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public synchronized long thumbTotalBytes() {
        if (conn == null) return 0;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COALESCE(SUM(bytes),0) FROM thumb_cache")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException ex) {
            return 0;
        }
    }

    public synchronized int thumbCount() {
        if (conn == null) return 0;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM thumb_cache")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException ex) {
            return 0;
        }
    }

    /** 淘汰最久未访问的缩略图直到总量≤上限，返回应删除文件的缓存键（调用方删 .jpg）。 */
    public synchronized List<String> evictThumbs(long capBytes) {
        List<String> evicted = new ArrayList<>();
        if (conn == null) return evicted;
        long total = thumbTotalBytes();
        if (total <= capBytes) return evicted;
        try (PreparedStatement sel = conn.prepareStatement(
                "SELECT key,bytes FROM thumb_cache ORDER BY atime ASC LIMIT ?")) {
            // 逐批取最旧条目，累计到低于上限为止
            while (total > capBytes) {
                sel.setInt(1, 200);
                List<String> keys = new ArrayList<>();
                long freed = 0;
                try (ResultSet rs = sel.executeQuery()) {
                    while (rs.next() && total - freed > capBytes) {
                        keys.add(rs.getString("key"));
                        freed += rs.getLong("bytes");
                    }
                }
                if (keys.isEmpty()) break;
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM thumb_cache WHERE key=?")) {
                    for (String k : keys) { del.setString(1, k); del.addBatch(); }
                    del.executeBatch();
                }
                evicted.addAll(keys);
                total -= freed;
            }
        } catch (SQLException ex) {
            log.warn("缩略图 LRU 淘汰失败：{}", ex.getMessage());
        }
        return evicted;
    }

    // ===== 断点/版本元数据 =====

    public synchronized String getMeta(String k) {
        if (conn == null) return null;
        try (PreparedStatement ps = conn.prepareStatement("SELECT v FROM index_meta WHERE k=?")) {
            ps.setString(1, k);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException ex) {
            return null;
        }
    }

    public synchronized void setMeta(String k, String v) {
        if (conn == null) return;
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO index_meta(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v")) {
            ps.setString(1, k);
            ps.setString(2, v);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
    }

    public synchronized int photoCount() {
        if (conn == null) return 0;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM photo WHERE status='ok'")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException ex) {
            return 0;
        }
    }

    /** 回填阶段进度：一次扫描取向量/场景/人脸已扫张数（COUNT(列) 只数非空），
     *  供前端区分「这一阶段还没轮到」与「跑完了确实没有」。 */
    public synchronized int[] backfillProgress() {
        int[] zero = {0, 0, 0};
        if (conn == null) return zero;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(emb), COUNT(scene), COUNT(faces_at) FROM photo WHERE status='ok'")) {
            return rs.next() ? new int[]{rs.getInt(1), rs.getInt(2), rs.getInt(3)} : zero;
        } catch (SQLException ex) {
            return zero;
        }
    }

    @PreDestroy
    public synchronized void close() {
        if (conn != null) {
            try { conn.close(); } catch (SQLException ignored) { }
            conn = null;
        }
    }
}