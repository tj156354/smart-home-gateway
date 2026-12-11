package com.smarthome.service;

import com.smarthome.service.AlbumStore.PhotoRow;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * 相册索引器：夜间每日一次全量增量扫描 + 白天文件变更事件即时增量，单线程串行避免争抢主机 CPU/磁盘。
 * 增量判据 (rel,size,mtime)：未变跳过、新增/改动重算 dHash+GPS+地点+拍摄时间、消失删除（仅在线盘，离线盘行保留）。
 * 天然断点续跑：逐文件幂等 upsert + 增量跳过，中断后下次扫描自动补齐，无需显式检查点。
 * 相似分组双体系合并：PhotoHash.group（dHash 汉明，MIH 分带）抓近似重复 +
 * PhotoEmbedService.group（CLIP 语义余弦）抓同场景不同构图，任一体系同组即连通；模型缺失时降级为仅 dHash。
 * 索引为系统后台作业，不带 SecurityContext，索引全部图片；可见性在查询时按当前用户 accessFilter 过滤。
 */
@Service
public class AlbumIndexService {

    private static final Logger log = LoggerFactory.getLogger(AlbumIndexService.class);
    private static final String OTHER_PLACE = "其他地点";

    private final FileBrowserService fs;
    private final AlbumStore store;
    private final GeoCoder geo;
    private final PhotoEmbedService embedder;
    private final SceneClassifier scenes;
    private final int similarThreshold;
    private final double semanticThreshold;
    private final int embedBackfillLimit;
    private final int sceneBackfillLimit;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "album-index");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean fullPending = new AtomicBoolean(false);

    public AlbumIndexService(FileBrowserService fs, AlbumStore store, GeoCoder geo, PhotoEmbedService embedder,
                             SceneClassifier scenes,
                             @Value("${album.similar-threshold:10}") int similarThreshold,
                             @Value("${album.semantic-threshold:0.88}") double semanticThreshold,
                             @Value("${album.embed-backfill-limit:2000}") int embedBackfillLimit,
                             @Value("${album.scene-backfill-limit:2000}") int sceneBackfillLimit) {
        this.fs = fs;
        this.store = store;
        this.geo = geo;
        this.embedder = embedder;
        this.scenes = scenes;
        this.similarThreshold = similarThreshold;
        this.semanticThreshold = semanticThreshold;
        this.embedBackfillLimit = embedBackfillLimit;
        this.sceneBackfillLimit = sceneBackfillLimit;
    }

    @jakarta.annotation.PostConstruct
    void initialIndex() {
        // 首次部署（从未索引过）立即异步建库，便于上线即可用；此后靠夜间 cron + 事件增量，不再每次启动全量。
        if (store.available() && store.getMeta("last_run") == null) {
            triggerReindex();
        }
    }

    /** 每日夜间一次全量增量扫描（默认 02:00），兼做存量缩略图批转、相似重聚类、孤儿清理。 */
    @Scheduled(cron = "${album.index-cron:0 0 2 * * *}")
    void nightlyIndex() {
        triggerReindex();
    }

    @EventListener
    void onFileChange(AlbumChangeEvent event) {
        if (!store.available()) return;
        executor.submit(() -> {
            try {
                handleEvent(event);
            } catch (RuntimeException ex) {
                log.warn("相册增量索引事件处理失败：{}", ex.getMessage());
            }
        });
    }

    /** 管理端手动触发全量重建（异步）。 */
    public void triggerReindex() {
        if (!store.available()) return;
        if (!fullPending.compareAndSet(false, true)) return;
        executor.submit(() -> {
            fullPending.set(false);
            try {
                runFullIndex();
            } catch (RuntimeException ex) {
                log.warn("相册全量索引失败：{}", ex.getMessage());
            }
        });
    }

    private void handleEvent(AlbumChangeEvent event) {
        switch (event.type()) {
            case UPLOAD, RESTORE -> {
                for (String rel : event.rels()) indexByRel(rel);
            }
            case DELETE -> {
                for (String rel : event.rels()) store.deletePrefix(rel);
            }
            case MOVE -> {
                for (Map.Entry<String, String> e : event.moves().entrySet()) {
                    store.rekeyPrefix(e.getKey(), e.getValue(), FileBrowserService.driveOf(e.getValue()));
                }
            }
        }
    }

    private void indexByRel(String rel) {
        try {
            Path path = fs.resolve(rel);
            if (!Files.isRegularFile(path)) return;
            String name = path.getFileName().toString();
            if (!"image".equals(FileBrowserService.kindOf(name))) return;
            indexFile(path, rel, FileBrowserService.driveOf(rel), Files.size(path),
                    Files.getLastModifiedTime(path).toMillis());
        } catch (IOException | RuntimeException ignored) {
            // 单文件索引失败不影响其余
        }
    }

    private void runFullIndex() {
        if (!store.available() || !running.compareAndSet(false, true)) return;
        long start = System.currentTimeMillis();
        try {
            if (!"1".equals(store.getMeta("thumbs_migrated"))) {
                int converted = fs.convertLegacyThumbs();
                store.setMeta("thumbs_migrated", "1");
                log.info("存量缩略图 PNG→JPEG 批转完成：{} 张", converted);
            }
            Set<String> online = fs.onlineDriveNames();
            List<Path> roots = fs.onlineDriveRoots();
            Map<String, PhotoRow> existing = new HashMap<>();
            for (PhotoRow row : store.allPhotos()) existing.put(row.rel(), row);
            Set<String> seen = new HashSet<>();
            int[] added = {0};
            for (Path root : roots) {
                if (!Files.isDirectory(root)) continue;
                try {
                    Files.walkFileTree(root, new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            if (dir.equals(root)) return FileVisitResult.CONTINUE;
                            String name = dir.getFileName().toString();
                            return FileBrowserService.isHiddenOrSystem(name)
                                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            String name = file.getFileName().toString();
                            if (FileBrowserService.isHiddenOrSystem(name) || !attrs.isRegularFile()
                                    || !"image".equals(FileBrowserService.kindOf(name))) {
                                return FileVisitResult.CONTINUE;
                            }
                            String rel = fs.relOf(file);
                            seen.add(rel);
                            long size = attrs.size();
                            long mtime = attrs.lastModifiedTime().toMillis();
                            PhotoRow old = existing.get(rel);
                            if (old != null && old.size() == size && old.mtime() == mtime) {
                                return FileVisitResult.CONTINUE;
                            }
                            indexFile(file, rel, FileBrowserService.driveOf(rel), size, mtime);
                            added[0]++;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
                } catch (IOException ex) {
                    log.warn("遍历盘 {} 失败：{}", root, ex.getMessage());
                }
            }
            List<String> gone = new ArrayList<>();
            for (PhotoRow row : existing.values()) {
                if (seen.contains(row.rel())) continue;
                if (online != null && !online.contains(row.drive())) continue; // 离线盘行保留
                gone.add(row.rel());
            }
            store.deletePhotos(gone);
            int filled = backfillEmbeddings(online);
            int scenesFilled = backfillScenes(online);
            regroupSimilar();
            reconcileThumbs(seen, online);
            store.setMeta("last_run", String.valueOf(System.currentTimeMillis()));
            log.info("相册全量索引完成：新增/更新 {}，删除 {}，向量回填 {}，场景回填 {}，库内 {} 张，耗时 {}ms",
                    added[0], gone.size(), filled, scenesFilled, store.photoCount(), System.currentTimeMillis() - start);
        } finally {
            running.set(false);
        }
    }

    private void indexFile(Path path, String rel, String drive, long size, long mtime) {
        long capture = 0;
        Double lat = null, lon = null;
        String place = null;
        long phash = 0;
        byte[] embedding = null;
        SceneClassifier.Scene scene = null;
        try (InputStream in = Files.newInputStream(path)) {
            byte[] head = in.readNBytes(ExifGps.SCAN_BYTES);
            capture = ExifCapture.captureMillis(head);
            double[] gps = ExifGps.latLon(head);
            if (gps != null) {
                lat = gps[0];
                lon = gps[1];
                place = geo.place(lat, lon);
            }
        } catch (IOException | RuntimeException ignored) {
            // 头部读取失败按无 EXIF 处理，仍尝试算指纹
        }
        try {
            // 语义模型启用时解码到 512（短边≥256 保证裁剪质量），否则维持 320 只算 dHash
            BufferedImage img = FileBrowserService.decodeScaled(path, embedder.enabled() ? 512 : 320);
            if (img != null) {
                phash = PhotoHash.dHash(img);
                float[] vec = embedder.embed(img);
                scene = scenes.classify(img);
                img.flush();
                if (vec != null) embedding = PhotoEmbedService.toBytes(vec);
            }
        } catch (IOException | RuntimeException ignored) {
            // 解码失败（HEIC/损坏）指纹记 0，不参与相似分组
        }
        store.upsertPhoto(new PhotoRow(rel, drive, path.getFileName().toString(), size, mtime, "image",
                phash, lat, lon, place, capture, -1, "ok", System.currentTimeMillis()),
                place == null ? null : "gps");
        if (embedding != null) store.updateEmbedding(rel, embedding);
        if (scene != null) store.updateScene(rel, scene.label(), scene.score());
    }

    /**
     * 存量照片语义向量回填：每轮上限 embedBackfillLimit 张（默认 2000，约 20–40 分钟），
     * 分几晚跑完，避免一次性长负载压垮弱供电主机；每张之间 sleep 200ms 削峰。
     * 只处理在线盘；解码失败（HEIC 等）跳过，下轮再试。
     */
    private int backfillEmbeddings(Set<String> online) {
        if (!embedder.enabled()) return 0;
        long start = System.currentTimeMillis();
        int done = 0;
        for (String rel : store.relsMissingEmbedding()) {
            if (done >= embedBackfillLimit) break;
            if (online != null && !online.contains(FileBrowserService.driveOf(rel))) continue;
            try {
                Path path = fs.resolve(rel);
                if (!Files.isRegularFile(path)) continue;
                BufferedImage img = FileBrowserService.decodeScaled(path, 512);
                if (img == null) continue;
                float[] vec = embedder.embed(img);
                img.flush();
                if (vec != null) {
                    store.updateEmbedding(rel, PhotoEmbedService.toBytes(vec));
                    done++;
                }
                Thread.sleep(200);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException ignored) {
                // 单张失败不影响其余
            }
        }
        if (done > 0) log.info("语义向量回填 {} 张，耗时 {}ms", done, System.currentTimeMillis() - start);
        return done;
    }

    /**
     * 存量照片场景分类回填：与向量回填同策略（每轮上限 sceneBackfillLimit 张、
     * 张间 sleep 200ms 削峰、只处理在线盘），排在向量回填之后，两模型各自独立降级。
     */
    private int backfillScenes(Set<String> online) {
        if (!scenes.enabled()) return 0;
        long start = System.currentTimeMillis();
        int done = 0;
        for (String rel : store.relsMissingScene()) {
            if (done >= sceneBackfillLimit) break;
            if (online != null && !online.contains(FileBrowserService.driveOf(rel))) continue;
            try {
                Path path = fs.resolve(rel);
                if (!Files.isRegularFile(path)) continue;
                BufferedImage img = FileBrowserService.decodeScaled(path, 320);
                if (img == null) continue;
                SceneClassifier.Scene scene = scenes.classify(img);
                img.flush();
                if (scene != null) {
                    store.updateScene(rel, scene.label(), scene.score());
                    done++;
                }
                Thread.sleep(200);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException ignored) {
                // 单张失败不影响其余
            }
        }
        if (done > 0) log.info("场景分类回填 {} 张，耗时 {}ms", done, System.currentTimeMillis() - start);
        return done;
    }

    private void regroupSimilar() {
        List<PhotoRow> rows = store.allOkPhotos();
        long[] hashes = new long[rows.size()];
        for (int i = 0; i < rows.size(); i++) hashes[i] = rows.get(i).phash();
        int[] labels = PhotoHash.group(hashes, similarThreshold);
        Map<String, byte[]> embeddings = store.allEmbeddings();
        if (!embeddings.isEmpty()) {
            float[][] vectors = new float[rows.size()][];
            for (int i = 0; i < rows.size(); i++) {
                byte[] blob = embeddings.get(rows.get(i).rel());
                if (blob != null) vectors[i] = PhotoEmbedService.toFloats(blob);
            }
            long t0 = System.currentTimeMillis();
            int[] semantic = PhotoEmbedService.group(vectors, semanticThreshold);
            labels = PhotoEmbedService.merge(labels, semantic);
            log.info("语义重聚类完成：{} 张有向量，阈值 {}，耗时 {}ms",
                    embeddings.size(), semanticThreshold, System.currentTimeMillis() - t0);
        }
        Map<String, Integer> updates = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) updates.put(rows.get(i).rel(), labels[i]);
        store.updateSimilarGroups(updates);
    }

    /** 清理孤儿缩略图：rel 已知但本次扫描未出现（被删/移走）且所属盘在线 → 删行 + 删 .jpg。 */
    private void reconcileThumbs(Set<String> seen, Set<String> online) {
        for (AlbumStore.ThumbEntry entry : store.thumbEntries()) {
            if (entry.rel() == null || seen.contains(entry.rel())) continue;
            String drive = FileBrowserService.driveOf(entry.rel());
            if (online != null && !online.contains(drive)) continue;
            store.removeThumb(entry.key());
            try {
                Files.deleteIfExists(fs.thumbDir().resolve(entry.key() + ".jpg"));
            } catch (IOException ignored) {
                // 删除失败下次再试
            }
        }
    }

    // ===== 查询（请求线程，带当前用户可见性过滤） =====

    public record AlbumPhoto(String rel, String name, String alias, long size, long modified,
                             long capture, String place, int group) {}

    public record PlaceBucket(String place, int count, String coverRel) {}

    public record GroupBucket(int group, int count, String coverRel) {}

    /** 场景桶：scene 为规范英文键（查询用），label 为中文展示名。 */
    public record SceneBucket(String scene, String label, int count, String coverRel) {}

    public record AlbumStatus(boolean available, int photos, int places, int groups,
                              long thumbBytes, int thumbCount, String lastRun, boolean indexing) {}

    private List<PhotoRow> visiblePhotos() {
        if (!store.available()) return List.of();
        List<PhotoRow> rows = store.okPhotosOnDrives(fs.onlineDriveNames());
        Predicate<String> access = fs.accessFilter();
        List<PhotoRow> out = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) if (access.test(row.rel())) out.add(row);
        return out;
    }

    private static AlbumPhoto toView(PhotoRow row, FileBrowserService fs) {
        return new AlbumPhoto(row.rel(), row.name(), fs.aliasOf(row.rel()), row.size(), row.mtime(),
                row.capture(), row.place(), row.similarGroup());
    }

    private static PhotoRow cover(List<PhotoRow> rows) {
        PhotoRow best = rows.get(0);
        for (PhotoRow row : rows) {
            long a = row.capture() > 0 ? row.capture() : row.mtime();
            long b = best.capture() > 0 ? best.capture() : best.mtime();
            if (a > b) best = row;
        }
        return best;
    }

    public List<PlaceBucket> places() {
        Map<String, List<PhotoRow>> byPlace = new LinkedHashMap<>();
        for (PhotoRow row : visiblePhotos()) {
            byPlace.computeIfAbsent(row.place() == null ? OTHER_PLACE : row.place(), k -> new ArrayList<>()).add(row);
        }
        List<PlaceBucket> out = new ArrayList<>();
        for (Map.Entry<String, List<PhotoRow>> e : byPlace.entrySet()) {
            out.add(new PlaceBucket(e.getKey(), e.getValue().size(), cover(e.getValue()).rel()));
        }
        out.sort(Comparator.comparingInt(PlaceBucket::count).reversed());
        return out;
    }

    public List<GroupBucket> similarGroups() {
        Map<Integer, List<PhotoRow>> byGroup = new LinkedHashMap<>();
        for (PhotoRow row : visiblePhotos()) {
            if (row.similarGroup() < 0) continue;
            byGroup.computeIfAbsent(row.similarGroup(), k -> new ArrayList<>()).add(row);
        }
        List<GroupBucket> out = new ArrayList<>();
        for (Map.Entry<Integer, List<PhotoRow>> e : byGroup.entrySet()) {
            out.add(new GroupBucket(e.getKey(), e.getValue().size(), cover(e.getValue()).rel()));
        }
        out.sort(Comparator.comparingInt(GroupBucket::count).reversed());
        return out;
    }

    public List<AlbumPhoto> photosByPlace(String place) {
        boolean other = OTHER_PLACE.equals(place);
        List<PhotoRow> rows = new ArrayList<>();
        for (PhotoRow row : visiblePhotos()) {
            if (other ? row.place() == null : place.equals(row.place())) rows.add(row);
        }
        rows.sort(Comparator.comparingLong((PhotoRow r) -> r.capture() > 0 ? r.capture() : r.mtime()).reversed());
        List<AlbumPhoto> out = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) out.add(toView(row, fs));
        return out;
    }

    public List<AlbumPhoto> photosByGroup(int group) {
        List<PhotoRow> rows = new ArrayList<>();
        for (PhotoRow row : visiblePhotos()) if (row.similarGroup() == group) rows.add(row);
        rows.sort(Comparator.comparingLong((PhotoRow r) -> r.capture() > 0 ? r.capture() : r.mtime()).reversed());
        List<AlbumPhoto> out = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) out.add(toView(row, fs));
        return out;
    }

    public List<SceneBucket> sceneBuckets() {
        Map<String, String> sceneOf = store.allScenes();
        Map<String, List<PhotoRow>> byScene = new LinkedHashMap<>();
        for (PhotoRow row : visiblePhotos()) {
            String scene = sceneOf.get(row.rel());
            if (scene == null) continue;
            byScene.computeIfAbsent(scene, k -> new ArrayList<>()).add(row);
        }
        List<SceneBucket> out = new ArrayList<>(byScene.size());
        for (Map.Entry<String, List<PhotoRow>> e : byScene.entrySet()) {
            out.add(new SceneBucket(e.getKey(), scenes.zhLabel(e.getKey()), e.getValue().size(), cover(e.getValue()).rel()));
        }
        out.sort(Comparator.comparingInt(SceneBucket::count).reversed());
        return out;
    }

    public List<AlbumPhoto> photosByScene(String scene) {
        Map<String, String> sceneOf = store.allScenes();
        List<PhotoRow> rows = new ArrayList<>();
        for (PhotoRow row : visiblePhotos()) {
            if (scene.equals(sceneOf.get(row.rel()))) rows.add(row);
        }
        rows.sort(Comparator.comparingLong((PhotoRow r) -> r.capture() > 0 ? r.capture() : r.mtime()).reversed());
        List<AlbumPhoto> out = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) out.add(toView(row, fs));
        return out;
    }

    public AlbumStatus status() {
        return new AlbumStatus(store.available(), store.photoCount(), places().size(), similarGroups().size(),
                store.thumbTotalBytes(), store.thumbCount(), store.getMeta("last_run"), running.get());
    }

    // ===== 地点运营：无地点照片按目录归集 + 人工批量打标 =====

    public record DirBucket(String dir, int count, String coverRel, long latest) {}

    /**
     * 把「其他地点」按所属目录归集，供人工一次性给整组照片指定地点。
     * 目录取 rel 的父路径；count 为可见且无地点的照片数；latest 为该组最新拍摄/修改时间。
     */
    public List<DirBucket> unplacedByDir() {
        Map<String, List<PhotoRow>> byDir = new LinkedHashMap<>();
        for (PhotoRow row : visiblePhotos()) {
            if (row.place() != null) continue;
            String rel = row.rel();
            int slash = rel.lastIndexOf('/');
            String dir = slash < 0 ? "" : rel.substring(0, slash);
            byDir.computeIfAbsent(dir, k -> new ArrayList<>()).add(row);
        }
        List<DirBucket> out = new ArrayList<>(byDir.size());
        for (Map.Entry<String, List<PhotoRow>> e : byDir.entrySet()) {
            List<PhotoRow> rows = e.getValue();
            long latest = 0;
            for (PhotoRow r : rows) {
                long t = r.capture() > 0 ? r.capture() : r.mtime();
                if (t > latest) latest = t;
            }
            out.add(new DirBucket(e.getKey(), rows.size(), cover(rows).rel(), latest));
        }
        out.sort(Comparator.comparingInt(DirBucket::count).reversed());
        return out;
    }

    /**
     * 人工批量指定地点（source=manual）。之后重索引不会覆盖该地点。
     * @return 实际更新的照片数
     */
    public int assignPlace(List<String> rels, String place) {
        if (place == null || place.isBlank() || rels == null || rels.isEmpty()) return 0;
        return store.assignPlace(rels, place.trim(), "manual");
    }

    /** 某目录下所有无地点照片的 rel（供前端「整组归置」直接调用）。 */
    public List<String> unplacedRelsInDir(String dir) {
        String prefix = dir == null ? "" : dir;
        List<String> out = new ArrayList<>();
        for (PhotoRow row : visiblePhotos()) {
            if (row.place() != null) continue;
            String rel = row.rel();
            if (prefix.isEmpty() || rel.equals(prefix) || rel.startsWith(prefix + "/")) out.add(rel);
        }
        return out;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}