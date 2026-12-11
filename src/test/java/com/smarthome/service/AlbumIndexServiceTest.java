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
                new SceneClassifier(""), 10, 0.88, 2000, 2000);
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