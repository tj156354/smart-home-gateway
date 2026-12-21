package com.smarthome.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 索引器端到端：真实临时目录 + SQLite + 离线逆地理，触发全量索引后校验地点/相似分组/查询。
 * 异步单线程执行，用轮询 last_run 元数据等待完成（避免 flaky sleep）。
 */
class AlbumIndexServiceTest {

    @TempDir
    Path temp;
    private Path root;
    private FileBrowserService fs;
    private AlbumStore store;
    private AlbumIndexService album;

    @BeforeEach
    void setUp() throws IOException {
        root = temp.resolve("root");
        Files.createDirectories(root);
        fs = new FileBrowserService(root.toString(), false);
        store = new AlbumStore(temp.resolve("album.db"));
        album = new AlbumIndexService(fs, store, new GeoCoder(150), new PhotoEmbedService(""),
                new SceneClassifier(""), new FaceService("", ""), 10, 0.88, 2000, 2000, 1500, 0.5, 0.6, 20);
    }

    @AfterEach
    void tearDown() {
        album.shutdown();
        store.close();
    }

    private static BufferedImage smooth(int w, int h, int seed) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = (x * 255 / w + y * 255 / h) / 2;
                img.setRGB(x, y, new Color(v, v, (v + seed * 37) & 0xFF).getRGB());
            }
        }
        g.setColor(new Color(20, 20, 20));
        g.fillOval(w / 3, h / 3, w / 3, h / 3);
        g.dispose();
        return img;
    }

    private static float[] unit(int hot) {
        float[] v = new float[512];
        v[hot] = 1f;
        return v;
    }

    private void writeJpg(Path target, BufferedImage img) throws IOException {
        ImageIO.write(img, "jpg", target.toFile());
        img.flush();
    }

    private void awaitIndex() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while ((store.getMeta("last_run") == null || album.status().indexing())
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(store.getMeta("last_run")).as("索引应在超时内完成").isNotNull();
        assertThat(album.status().indexing()).isFalse();
    }

    @Test
    void fullIndexBuildsPlaceAndSimilarBuckets() throws Exception {
        BufferedImage base = smooth(400, 300, 5);
        Path a1 = root.resolve("a1.jpg");
        writeJpg(a1, base);
        // a2 = a1 的字节副本 → 指纹相同 → 必同组
        Path a2 = root.resolve("a2.jpg");
        Files.copy(a1, a2);
        // b = 纯色图（dHash 全 0，不参与相似分组）→ 必与 a1/a2 不同组
        writeJpg(root.resolve("b.jpg"), new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB));
        // gps.jpg = 带北京 GPS 的合成 JPEG（无像素数据，指纹 0，但地点可解析）
        Files.write(root.resolve("gps.jpg"), ExifGpsTest.jpegWithGps(true, "N", 39.9042, "E", 116.4074));

        album.triggerReindex();
        awaitIndex();

        assertThat(store.photoCount()).isEqualTo(4);

        List<AlbumIndexService.PlaceBucket> places = album.places();
        assertThat(places).extracting(AlbumIndexService.PlaceBucket::place).contains("北京市", "其他地点");
        AlbumIndexService.PlaceBucket beijing = places.stream()
                .filter(p -> p.place().equals("北京市")).findFirst().orElseThrow();
        assertThat(beijing.count()).isEqualTo(1);
        assertThat(beijing.coverRel()).isEqualTo("gps.jpg");

        List<AlbumIndexService.GroupBucket> groups = album.similarGroups();
        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).count()).isEqualTo(2);

        List<AlbumIndexService.AlbumPhoto> beijingPhotos = album.photosByPlace("北京市");
        assertThat(beijingPhotos).hasSize(1);
        assertThat(beijingPhotos.get(0).rel()).isEqualTo("gps.jpg");

        List<AlbumIndexService.AlbumPhoto> groupPhotos = album.photosByGroup(groups.get(0).group());
        assertThat(groupPhotos).extracting(AlbumIndexService.AlbumPhoto::rel)
                .containsExactlyInAnyOrder("a1.jpg", "a2.jpg");
    }

    @Test
    void incrementalDeleteRemovesRowAndReindexSkipsUnchanged() throws Exception {
        writeJpg(root.resolve("x.jpg"), smooth(200, 150, 3));
        album.triggerReindex();
        awaitIndex();
        assertThat(store.photoCount()).isEqualTo(1);
        long firstIndexedAt = store.getPhoto("x.jpg").indexedAt();

        // 再次全量：未变文件应跳过（indexed_at 不刷新）
        store.setMeta("last_run", null);
        album.triggerReindex();
        awaitIndex();
        assertThat(store.getPhoto("x.jpg").indexedAt()).isEqualTo(firstIndexedAt);

        // 删除文件后全量：行应被清理
        Files.delete(root.resolve("x.jpg"));
        store.setMeta("last_run", null);
        album.triggerReindex();
        awaitIndex();
        assertThat(store.photoCount()).isZero();
    }

    @Test
    void sceneBucketsUseZhLabelAndCountOrder() throws Exception {
        writeJpg(root.resolve("s1.jpg"), smooth(200, 150, 1));
        writeJpg(root.resolve("s2.jpg"), smooth(200, 150, 2));
        writeJpg(root.resolve("s3.jpg"), smooth(200, 150, 3));
        album.triggerReindex();
        awaitIndex();
        // 模型未启用时索引不产场景；手工写库模拟已分类，验证查询/中文映射/排序
        store.updateScene("s1.jpg", "beach", 0.9);
        store.updateScene("s2.jpg", "beach", 0.7);
        store.updateScene("s3.jpg", "kitchen", 0.8);
        List<AlbumIndexService.SceneBucket> buckets = album.sceneBuckets();
        assertThat(buckets).hasSize(2);
        assertThat(buckets.get(0).scene()).isEqualTo("beach");
        assertThat(buckets.get(0).label()).isEqualTo("海滩");
        assertThat(buckets.get(0).count()).isEqualTo(2);
        assertThat(buckets.get(1).label()).isEqualTo("厨房");
        assertThat(album.photosByScene("beach"))
                .extracting(AlbumIndexService.AlbumPhoto::rel)
                .containsExactlyInAnyOrder("s1.jpg", "s2.jpg");
        assertThat(album.photosByScene("no_such_scene")).isEmpty();
    }

    @Test
    void faceClusteringBuildsPersonsAndOpsWork() throws Exception {
        writeJpg(root.resolve("p1.jpg"), smooth(200, 150, 1));
        writeJpg(root.resolve("p2.jpg"), smooth(200, 150, 2));
        writeJpg(root.resolve("p3.jpg"), smooth(200, 150, 3));
        album.triggerReindex();
        awaitIndex();
        // 模型未启用不产人脸；手工写库模拟检出：v1/v2 相似（cos≈0.9），v3 正交
        float[] v1 = new float[512]; v1[0] = 1f;
        float[] v2 = new float[512]; v2[0] = 0.9f; v2[1] = 0.436f;
        float n2 = (float) Math.sqrt(0.9 * 0.9 + 0.436 * 0.436);
        v2[0] /= n2; v2[1] /= n2;
        float[] v3 = new float[512]; v3[1] = 1f;
        store.replaceFaces("p1.jpg", List.of(new FaceService.Face(0.1, 0.1, 0.3, 0.3, 0.95f, v1)));
        store.replaceFaces("p2.jpg", List.of(new FaceService.Face(0.1, 0.1, 0.3, 0.3, 0.90f, v2)));
        store.replaceFaces("p3.jpg", List.of(new FaceService.Face(0.1, 0.1, 0.3, 0.3, 0.85f, v3)));
        // 再跑一轮全量触发聚类（文件未变跳过重算，聚类照常）
        store.setMeta("last_run", null);
        album.triggerReindex();
        awaitIndex();

        List<AlbumIndexService.PersonBucket> persons = album.persons();
        assertThat(persons).hasSize(2);
        assertThat(persons.get(0).count()).isEqualTo(2);
        assertThat(persons.get(0).name()).isNull();
        assertThat(album.photosByPerson(persons.get(0).id()))
                .extracting(AlbumIndexService.AlbumPhoto::rel)
                .containsExactlyInAnyOrder("p1.jpg", "p2.jpg");

        // 命名 → 合并 → 纠错
        int main = persons.get(0).id(), other = persons.get(1).id();
        album.renamePerson(main, "妈妈");
        assertThat(album.persons().stream().filter(p -> p.id() == main).findFirst().orElseThrow().name()).isEqualTo("妈妈");
        album.mergePersons(other, main);
        assertThat(album.persons()).hasSize(1);
        assertThat(album.persons().get(0).count()).isEqualTo(3);
        assertThat(album.reassignFaces(main, List.of("p3.jpg"), null)).isEqualTo(1);
        assertThat(album.persons()).hasSize(2);
        assertThat(album.photosByPerson(main))
                .extracting(AlbumIndexService.AlbumPhoto::rel)
                .containsExactlyInAnyOrder("p1.jpg", "p2.jpg");
    }

    @Test
    void docProbeTrainsFromLabelsAndBuildsBuckets() throws Exception {
        for (int i = 1; i <= 6; i++) writeJpg(root.resolve("d" + i + ".jpg"), smooth(200, 150, i));
        writeJpg(root.resolve("extra.jpg"), smooth(200, 150, 7));
        album.triggerReindex();
        awaitIndex();

        // 模型未启用不产向量：手工写向量模拟已回填。d1-d3 与 extra 同向（证件），d4-d6 正交（非证件）
        for (int i = 1; i <= 3; i++) store.updateEmbedding("d" + i + ".jpg", PhotoEmbedService.toBytes(unit(0)));
        store.updateEmbedding("extra.jpg", PhotoEmbedService.toBytes(unit(0)));
        for (int i = 4; i <= 6; i++) store.updateEmbedding("d" + i + ".jpg", PhotoEmbedService.toBytes(unit(1)));

        assertThat(album.labelDoc(List.of("d1.jpg", "d2.jpg", "d3.jpg"), "id_card")).isEqualTo(3);
        assertThat(album.labelDoc(List.of("d4.jpg", "d5.jpg", "d6.jpg"), DocProbeService.NEGATIVE)).isEqualTo(3);
        assertThat(album.labelDoc(List.of("d1.jpg"), "no_such_label")).isZero();

        store.setMeta("last_run", null);
        album.triggerReindex();
        awaitIndex();

        assertThat(store.loadDocModel()).isNotNull();
        // extra 未标注但与证件样本同向 → 探针判为证件
        assertThat(store.allDocTypes()).containsEntry("extra.jpg", "id_card");
        assertThat(album.docBuckets()).singleElement().satisfies(bucket -> {
            assertThat(bucket.doc()).isEqualTo("id_card");
            assertThat(bucket.label()).isEqualTo("身份证");
            assertThat(bucket.count()).isEqualTo(4);
        });
        assertThat(album.photosByDoc("id_card"))
                .extracting(AlbumIndexService.AlbumPhoto::rel)
                .containsExactlyInAnyOrder("d1.jpg", "d2.jpg", "d3.jpg", "extra.jpg");
        assertThat(album.photosByDoc("passport")).isEmpty();
        assertThat(album.docTypes()).anySatisfy(type -> {
            assertThat(type.doc()).isEqualTo("id_card");
            assertThat(type.samples()).isEqualTo(3);
        });
        // 取消标注：样本数减一，照片仍按模型预测留在桶里
        assertThat(album.labelDoc(List.of("d1.jpg"), null)).isEqualTo(1);
        assertThat(album.docTypes()).anySatisfy(type -> {
            assertThat(type.doc()).isEqualTo("id_card");
            assertThat(type.samples()).isEqualTo(2);
        });
        assertThat(album.photosByDoc("id_card")).extracting(AlbumIndexService.AlbumPhoto::rel).hasSize(4);
    }

    @Test
    void catchUpDueOnlyAfterMinInterval() {
        long now = 1_800_000_000_000L;
        long day = 20 * 3600_000L;
        assertThat(AlbumIndexService.dueForCatchUp(null, now, day)).isTrue();
        assertThat(AlbumIndexService.dueForCatchUp(String.valueOf(now - day), now, day)).isTrue();
        assertThat(AlbumIndexService.dueForCatchUp(String.valueOf(now - day + 1), now, day)).isFalse();
        assertThat(AlbumIndexService.dueForCatchUp(String.valueOf(now), now, day)).isFalse();
    }

    @Test
    void catchUpSkipsWhenRecentlyIndexedAndRunsWhenStale() throws Exception {
        writeJpg(root.resolve("c1.jpg"), smooth(200, 150, 1));
        album.triggerReindex();
        awaitIndex();
        assertThat(store.photoCount()).isEqualTo(1);

        // 刚跑完：补跑应跳过，新增照片不会被索引
        writeJpg(root.resolve("c2.jpg"), smooth(200, 150, 2));
        album.catchUpIndex();
        Thread.sleep(300);
        assertThat(store.photoCount()).isEqualTo(1);

        // 把上次完成时间拨到 21 小时前：补跑应触发并补齐新照片
        store.setMeta("last_run", String.valueOf(System.currentTimeMillis() - 21 * 3600_000L));
        album.catchUpIndex();
        long deadline = System.currentTimeMillis() + 20_000;
        while (store.photoCount() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertThat(store.photoCount()).isEqualTo(2);
        assertThat(album.status().indexing()).isFalse();
    }

    @Test
    void privateFolderPhotosAreNotIndexedAndLegacyRowsPurged() throws Exception {
        Path drive = root.resolve("盘");
        Files.createDirectories(drive.resolve("公开"));
        fs.createPrivateFolders("alice"); // 建 盘/alice 并登记为私有
        writeJpg(drive.resolve("公开/p.jpg"), smooth(200, 150, 1));
        writeJpg(drive.resolve("alice/secret.jpg"), smooth(200, 150, 2));
        // 模拟历史遗留：私有目录里的照片此前已被索引过
        store.upsertPhoto(new AlbumStore.PhotoRow("盘/alice/old.jpg", "盘", "old.jpg", 1, 1, "image",
                0, null, null, null, 0, -1, "ok", System.currentTimeMillis()));

        album.triggerReindex();
        awaitIndex();

        assertThat(store.getPhoto("盘/公开/p.jpg")).isNotNull();
        assertThat(store.getPhoto("盘/alice/secret.jpg")).isNull();
        assertThat(store.getPhoto("盘/alice/old.jpg")).as("历史私有行应被清理").isNull();
        assertThat(store.photoCount()).isEqualTo(1);
    }

    @Test
    void hiddenAndSystemDirsAreNotIndexed() throws Exception {
        Files.createDirectories(root.resolve(".trash"));
        writeJpg(root.resolve(".trash/deleted.jpg"), smooth(100, 100, 1));
        Files.createDirectories(root.resolve("System Volume Information"));
        writeJpg(root.resolve("System Volume Information/sys.jpg"), smooth(100, 100, 2));
        writeJpg(root.resolve("visible.jpg"), smooth(100, 100, 3));
        album.triggerReindex();
        awaitIndex();
        assertThat(store.photoCount()).isEqualTo(1);
        assertThat(store.getPhoto("visible.jpg")).isNotNull();
    }
}