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
import java.util.stream.Stream;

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
    private final FaceService faces;
    private final int similarThreshold;
    private final double semanticThreshold;
    private final int embedBackfillLimit;
    private final int sceneBackfillLimit;
    private final int faceBackfillLimit;
    private final double faceClusterThreshold;
    private final double docThreshold;
    private final long catchupMinIntervalMs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "album-index");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean fullPending = new AtomicBoolean(false);

    public AlbumIndexService(FileBrowserService fs, AlbumStore store, GeoCoder geo, PhotoEmbedService embedder,
                             SceneClassifier scenes, FaceService faces,
                             @Value("${album.similar-threshold:10}") int similarThreshold,
                             @Value("${album.semantic-threshold:0.88}") double semanticThreshold,
                             @Value("${album.embed-backfill-limit:2000}") int embedBackfillLimit,
                             @Value("${album.scene-backfill-limit:2000}") int sceneBackfillLimit,
                             @Value("${album.face-backfill-limit:1500}") int faceBackfillLimit,
                             @Value("${album.face-cluster-threshold:0.5}") double faceClusterThreshold,
                             @Value("${album.doc-threshold:0.6}") double docThreshold,
                             @Value("${album.catchup-min-hours:20}") double catchupMinHours) {
        this.fs = fs;
        this.store = store;
        this.geo = geo;
        this.embedder = embedder;
        this.scenes = scenes;
        this.faces = faces;
        this.similarThreshold = similarThreshold;
        this.semanticThreshold = semanticThreshold;
        this.embedBackfillLimit = embedBackfillLimit;
        this.sceneBackfillLimit = sceneBackfillLimit;
        this.faceBackfillLimit = faceBackfillLimit;
        this.faceClusterThreshold = faceClusterThreshold;
        this.docThreshold = docThreshold;
        this.catchupMinIntervalMs = (long) (catchupMinHours * 3600_000L);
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

    /** 主机夜里常关机，02:00 的 cron 多半错过：开机 10 分钟后起每 30 分钟查一次，
     * 距上次完成超过 catchup-min-hours（默认 20 小时）才补跑一轮，仍是一天一次。 */
    @Scheduled(initialDelayString = "${album.catchup-initial-delay-ms:600000}",
            fixedDelayString = "${album.catchup-check-ms:1800000}")
    void catchUpIndex() {
        if (!store.available() || running.get() || fullPending.get()) return;
        if (!dueForCatchUp(store.getMeta("last_run"), System.currentTimeMillis(), catchupMinIntervalMs)) return;
        log.info("相册索引补跑：距上次完成已超过 {} 小时", catchupMinIntervalMs / 3600_000);
        triggerReindex();
    }

    static boolean dueForCatchUp(String lastRun, long now, long minIntervalMs) {
        if (lastRun == null) return true;
        return now - Long.parseLong(lastRun) >= minIntervalMs;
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

    /** 清掉历史上已被索引的私有照片（含人脸/证件标注级联），此后私有目录整体不再进索引。 */
    private void purgePrivateFolders(List<Path> roots) {
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> children = Files.list(root)) {
                for (Path child : children.filter(Files::isDirectory).toList()) {
                    String rel = fs.relOf(child);
                    if (fs.isPrivateRel(rel)) store.deletePrefix(rel);
                }
            } catch (IOException | RuntimeException ex) {
                log.warn("私有目录清理跳过 {}: {}", root, ex.getMessage());
            }
        }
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
                    // 移进私有目录 = 退出自动归类，直接删行；移出则照常改键
                    if (fs.isPrivateRel(e.getValue())) store.deletePrefix(e.getKey());
                    else store.rekeyPrefix(e.getKey(), e.getValue(), FileBrowserService.driveOf(e.getValue()));
                }
            }
        }
    }

    private void indexByRel(String rel) {
        try {
            if (fs.isPrivateRel(rel)) return; // 私有文件夹不进自动归类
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
            purgePrivateFolders(roots);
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
                            // 私有文件夹整体不参与自动归类（人物/场景/证件/相似/地点一律不进）
                            return FileBrowserService.isHiddenOrSystem(name) || fs.isPrivateRel(fs.relOf(dir))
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
            int facesFilled = backfillFaces(online);
            clusterFaces();
            applyDocProbe();
            regroupSimilar();
            reconcileThumbs(seen, online);
            store.setMeta("last_run", String.valueOf(System.currentTimeMillis()));
            log.info("相册全量索引完成：新增/更新 {}，删除 {}，向量回填 {}，场景回填 {}，人脸回填 {}，库内 {} 张，耗时 {}ms",
                    added[0], gone.size(), filled, scenesFilled, facesFilled, store.photoCount(), System.currentTimeMillis() - start);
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
        List<FaceService.Face> faceList = null;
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
            // 人脸启用时解码到 640（检测输入分辨率），否则语义 512 / 仅 dHash 320
            int decode = faces.enabled() ? 640 : embedder.enabled() ? 512 : 320;
            BufferedImage img = FsImageCodec.decodeScaled(path, decode);
            if (img != null) {
                phash = PhotoHash.dHash(img);
                float[] vec = embedder.embed(img);
                scene = scenes.classify(img);
                if (faces.enabled()) faceList = faces.detectAndEmbed(img);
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
        if (faceList != null) store.replaceFaces(rel, faceList);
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
                BufferedImage img = FsImageCodec.decodeScaled(path, 512);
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
                BufferedImage img = FsImageCodec.decodeScaled(path, 320);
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

    /**
     * 存量照片人脸扫描回填：与向量/场景回填同策略（每轮上限 faceBackfillLimit 张、
     * 张间 sleep 200ms、只处理在线盘），排在场景回填之后。无脸照片也打标记不重扫。
     */
    private int backfillFaces(Set<String> online) {
        if (!faces.enabled()) return 0;
        long start = System.currentTimeMillis();
        int done = 0;
        for (String rel : store.relsMissingFaces()) {
            if (done >= faceBackfillLimit) break;
            if (online != null && !online.contains(FileBrowserService.driveOf(rel))) continue;
            try {
                Path path = fs.resolve(rel);
                if (!Files.isRegularFile(path)) continue;
                BufferedImage img = FsImageCodec.decodeScaled(path, 640);
                if (img == null) continue;
                List<FaceService.Face> found = faces.detectAndEmbed(img);
                img.flush();
                store.replaceFaces(rel, found);
                done++;
                Thread.sleep(200);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException ignored) {
                // 单张失败不影响其余
            }
        }
        if (done > 0) log.info("人脸扫描回填 {} 张，耗时 {}ms", done, System.currentTimeMillis() - start);
        return done;
    }

    /**
     * 人脸归属聚类：未归属脸按分数降序，与各人物质心（成员向量均值再归一化）余弦比较，
     * ≥ faceClusterThreshold 归入最相似人物，否则新建未命名人物。命名/合并/纠错走前端人工运营。
     */
    private void clusterFaces() {
        List<AlbumStore.FaceRow> unassigned = store.unassignedFaces();
        if (unassigned.isEmpty()) return;
        long start = System.currentTimeMillis();
        Map<Integer, double[]> sums = new HashMap<>();
        Map<Integer, Integer> counts = new HashMap<>();
        for (Map.Entry<Integer, List<byte[]>> e : store.assignedEmbeddingsByPerson().entrySet()) {
            double[] sum = new double[PhotoEmbedService.DIM];
            for (byte[] blob : e.getValue()) {
                float[] v = PhotoEmbedService.toFloats(blob);
                for (int i = 0; i < sum.length && i < v.length; i++) sum[i] += v[i];
            }
            sums.put(e.getKey(), sum);
            counts.put(e.getKey(), e.getValue().size());
        }
        int assigned = 0, created = 0;
        for (AlbumStore.FaceRow face : unassigned) {
            float[] vec = PhotoEmbedService.toFloats(face.emb());
            int best = -1;
            double bestSim = faceClusterThreshold;
            for (Map.Entry<Integer, double[]> e : sums.entrySet()) {
                double sim = cosine(vec, e.getValue());
                if (sim > bestSim) {
                    bestSim = sim;
                    best = e.getKey();
                }
            }
            if (best < 0) {
                long id = store.createPerson(null);
                if (id < 0) continue;
                best = (int) id;
                double[] sum = new double[PhotoEmbedService.DIM];
                for (int i = 0; i < sum.length && i < vec.length; i++) sum[i] = vec[i];
                sums.put(best, sum);
                counts.put(best, 0);
                created++;
            } else {
                assigned++;
            }
            store.updateFacePerson(face.id(), best);
            double[] sum = sums.get(best);
            for (int i = 0; i < sum.length && i < vec.length; i++) sum[i] += vec[i];
            counts.merge(best, 1, Integer::sum);
        }
        store.cleanupEmptyPersons();
        log.info("人脸聚类完成：{} 张脸，归入既有 {}，新建人物 {}，阈值 {}，耗时 {}ms",
                unassigned.size(), assigned, created, faceClusterThreshold, System.currentTimeMillis() - start);
    }

    /** vec 已归一化；centroid 为未归一化累加和，内部归一化后点积。 */
    private static double cosine(float[] vec, double[] centroid) {
        double norm = 0, dot = 0;
        for (int i = 0; i < centroid.length; i++) {
            norm += centroid[i] * centroid[i];
            if (i < vec.length) dot += vec[i] * centroid[i];
        }
        norm = Math.sqrt(norm);
        return norm < 1e-8 ? -1 : dot / norm;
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
                              long thumbBytes, int thumbCount, String lastRun, boolean indexing,
                              int embedded, int scened, int faceScanned) {}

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

    // ===== 人物（人脸聚类 + 命名/合并/纠错运营） =====

    /** 人物桶：name 可空（前端显示「未命名」），count 为可见照片数，封面取最高分脸所在照片。 */
    public record PersonBucket(int id, String name, int count, String coverRel) {}

    public List<PersonBucket> persons() {
        Set<String> visible = new HashSet<>();
        for (PhotoRow row : visiblePhotos()) visible.add(row.rel());
        Map<Integer, String> names = store.personNames();
        Map<Integer, Set<String>> relsOf = new LinkedHashMap<>();
        Map<Integer, AlbumStore.FaceRef> bestOf = new HashMap<>();
        for (AlbumStore.FaceRef ref : store.faceRefs()) {
            if (!visible.contains(ref.rel())) continue;
            relsOf.computeIfAbsent(ref.personId(), k -> new HashSet<>()).add(ref.rel());
            AlbumStore.FaceRef best = bestOf.get(ref.personId());
            if (best == null || ref.score() > best.score()) bestOf.put(ref.personId(), ref);
        }
        List<PersonBucket> out = new ArrayList<>(relsOf.size());
        for (Map.Entry<Integer, Set<String>> e : relsOf.entrySet()) {
            out.add(new PersonBucket(e.getKey(), names.get(e.getKey()), e.getValue().size(),
                    bestOf.get(e.getKey()).rel()));
        }
        out.sort(Comparator.comparingInt(PersonBucket::count).reversed());
        return out;
    }

    public List<AlbumPhoto> photosByPerson(int personId) {
        Set<String> rels = new HashSet<>();
        for (AlbumStore.FaceRef ref : store.faceRefs()) {
            if (ref.personId() == personId) rels.add(ref.rel());
        }
        List<PhotoRow> rows = new ArrayList<>();
        for (PhotoRow row : visiblePhotos()) if (rels.contains(row.rel())) rows.add(row);
        rows.sort(Comparator.comparingLong((PhotoRow r) -> r.capture() > 0 ? r.capture() : r.mtime()).reversed());
        List<AlbumPhoto> out = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) out.add(toView(row, fs));
        return out;
    }

    public void renamePerson(int personId, String name) {
        store.renamePerson(personId, name == null || name.isBlank() ? null : name.trim());
    }

    public void mergePersons(int from, int into) {
        store.mergePersons(from, into);
        store.cleanupEmptyPersons();
    }

    /**
     * 纠错：把某人物在指定照片里的脸移出。targetPersonId 为空则新建未命名人物承接。
     * @return 实际移出的脸数
     */
    public int reassignFaces(int personId, List<String> rels, Integer targetPersonId) {
        int target = targetPersonId != null ? targetPersonId : (int) store.createPerson(null);
        if (target < 0 || target == personId) return 0;
        int updated = store.reassignFaces(personId, rels, target);
        store.cleanupEmptyPersons();
        return updated;
    }

    /**
     * 证件线性探针：标注样本指纹变化时重训（样本没变不重训、不清预测），
     * 随后对所有已算向量的照片回写预测（纯向量运算，不解码图片，秒级）。
     * 样本不足（类别数 <2 或某类少于 MIN_PER_CLASS）时整体跳过，保留上一版模型结果。
     */
    private void applyDocProbe() {
        List<AlbumStore.DocSample> samples = store.docSamples();
        if (samples.isEmpty()) return;
        List<DocProbeService.Sample> probeSamples = new ArrayList<>(samples.size());
        StringBuilder fingerprintSource = new StringBuilder();
        Set<String> classes = new HashSet<>();
        for (AlbumStore.DocSample sample : samples) {
            float[] vec = PhotoEmbedService.toFloats(sample.emb());
            if (vec.length != PhotoEmbedService.DIM) continue;
            probeSamples.add(new DocProbeService.Sample(vec, sample.label()));
            classes.add(sample.label());
            fingerprintSource.append(sample.rel()).append('=').append(sample.label()).append(';');
        }
        if (probeSamples.isEmpty()) return;
        String fingerprint = Integer.toHexString(fingerprintSource.toString().hashCode());
        AlbumStore.DocModelRow current = store.loadDocModel();
        DocProbeService.Model model;
        if (current != null && fingerprint.equals(current.fingerprint())) {
            model = new DocProbeService.Model(current.labels(), current.weights(), current.bias(), current.samples());
        } else {
            model = DocProbeService.train(probeSamples, PhotoEmbedService.DIM);
            if (model == null) {
                log.info("证件探针样本不足（需 ≥2 类且每类 ≥{} 张，当前 {} 类 {} 张），跳过训练",
                        DocProbeService.MIN_PER_CLASS, classes.size(), probeSamples.size());
                return;
            }
            store.saveDocModel(new AlbumStore.DocModelRow(model.labels(), model.weights(), model.bias(),
                    model.samples(), fingerprint, System.currentTimeMillis()));
            store.clearDocTypes();
            log.info("证件探针训练完成：{} 类 {} 张样本，训练集准确率 {}，阈值 {}",
                    model.classes(), model.samples(),
                    String.format("%.2f", DocProbeService.trainAccuracy(model, probeSamples, docThreshold)), docThreshold);
        }
        Map<String, DocProbeService.Prediction> predictions = new HashMap<>();
        for (Map.Entry<String, byte[]> e : store.allEmbeddings().entrySet()) {
            float[] vec = PhotoEmbedService.toFloats(e.getValue());
            if (vec.length != PhotoEmbedService.DIM) continue;
            predictions.put(e.getKey(), DocProbeService.predict(model, vec, docThreshold));
        }
        if (!predictions.isEmpty()) store.updateDocs(predictions);
    }

    // ===== 证件（人工标注 + 线性探针预测） =====

    /** 证件桶：doc 为类别键，label 为中文名；非证件与未判定不进桶。 */
    public record DocBucket(String doc, String label, int count, String coverRel) {}

    /** 标注面板用：全部类别（含负类）与当前已标注样本数。 */
    public record DocTypeInfo(String doc, String label, int samples) {}

    /** 照片的有效证件类别：人工标注优先，其次模型预测；非证件与未判定返回 null。 */
    private Map<String, String> effectiveDocTypes() {
        Map<String, String> out = new HashMap<>(store.allDocTypes());
        out.putAll(store.docLabels());
        out.values().removeIf(DocProbeService.NEGATIVE::equals);
        return out;
    }

    public List<DocBucket> docBuckets() {
        Map<String, String> docOf = effectiveDocTypes();
        Map<String, List<PhotoRow>> byDoc = new LinkedHashMap<>();
        for (PhotoRow row : visiblePhotos()) {
            String doc = docOf.get(row.rel());
            if (doc == null) continue;
            byDoc.computeIfAbsent(doc, k -> new ArrayList<>()).add(row);
        }
        List<DocBucket> out = new ArrayList<>(byDoc.size());
        for (Map.Entry<String, List<PhotoRow>> e : byDoc.entrySet()) {
            out.add(new DocBucket(e.getKey(), DocProbeService.zhLabel(e.getKey()), e.getValue().size(),
                    cover(e.getValue()).rel()));
        }
        out.sort(Comparator.comparingInt(DocBucket::count).reversed());
        return out;
    }

    public List<AlbumPhoto> photosByDoc(String doc) {
        Map<String, String> docOf = effectiveDocTypes();
        List<PhotoRow> rows = new ArrayList<>();
        for (PhotoRow row : visiblePhotos()) {
            if (doc.equals(docOf.get(row.rel()))) rows.add(row);
        }
        rows.sort(Comparator.comparingLong((PhotoRow r) -> r.capture() > 0 ? r.capture() : r.mtime()).reversed());
        List<AlbumPhoto> out = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) out.add(toView(row, fs));
        return out;
    }

    /** 人工标注/取消标注（label 为空=取消标注）。未知类别返回 0。@return 受影响行数 */
    public int labelDoc(List<String> rels, String label) {
        if (rels == null || rels.isEmpty()) return 0;
        String normalized = label == null || label.isBlank() ? null : label.trim();
        if (normalized != null && !DocProbeService.isKnown(normalized)) return 0;
        return store.setDocLabels(rels, normalized);
    }

    public List<DocTypeInfo> docTypes() {
        Map<String, Integer> counts = store.docLabelCounts();
        List<DocTypeInfo> out = new ArrayList<>();
        for (String key : DocProbeService.labels()) {
            out.add(new DocTypeInfo(key, DocProbeService.zhLabel(key), counts.getOrDefault(key, 0)));
        }
        return out;
    }

    public AlbumStatus status() {
        int[] progress = store.backfillProgress();
        return new AlbumStatus(store.available(), store.photoCount(), places().size(), similarGroups().size(),
                store.thumbTotalBytes(), store.thumbCount(), store.getMeta("last_run"), running.get(),
                progress[0], progress[1], progress[2]);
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