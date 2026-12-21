package com.smarthome.service;

import com.smarthome.service.AlbumStore.PhotoRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AlbumStoreTest {

    @TempDir
    Path temp;
    private AlbumStore store;

    @BeforeEach
    void setUp() {
        store = new AlbumStore(temp.resolve("album.db"));
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    private static PhotoRow row(String rel, String drive, long size, long mtime, long phash, String place, int group) {
        return new PhotoRow(rel, drive, rel.substring(rel.lastIndexOf('/') + 1), size, mtime, "image",
                phash, null, null, place, 0, group, "ok", System.currentTimeMillis());
    }

    @Test
    void availableOnNativeLoad() {
        assertThat(store.available()).isTrue();
    }

    @Test
    void backfillProgressCountsEachStageSeparately() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 2, null, -1));
        store.upsertPhoto(row("盘/c.jpg", "盘", 1, 1, 3, null, -1));
        assertThat(store.backfillProgress()).containsExactly(0, 0, 0);

        store.updateEmbedding("盘/a.jpg", new byte[]{1, 2});
        store.updateEmbedding("盘/b.jpg", new byte[]{3, 4});
        store.updateScene("盘/a.jpg", "beach", 0.9);
        assertThat(store.backfillProgress()).containsExactly(2, 1, 0);
        assertThat(store.photoCount()).isEqualTo(3);
    }

    @Test
    void upsertAndGetRoundTrip() {
        store.upsertPhoto(row("盘/照片/a.jpg", "盘", 100, 1000, 123L, "北京市", -1));
        PhotoRow got = store.getPhoto("盘/照片/a.jpg");
        assertThat(got).isNotNull();
        assertThat(got.phash()).isEqualTo(123L);
        assertThat(got.place()).isEqualTo("北京市");
        assertThat(got.drive()).isEqualTo("盘");
        assertThat(store.photoCount()).isEqualTo(1);
    }

    @Test
    void upsertPreservesSimilarGroup() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 100, 1000, 5L, null, -1));
        store.updateSimilarGroups(Map.of("盘/a.jpg", 7));
        // 重新索引（内容更新）不应冲掉已分配的组号
        store.upsertPhoto(row("盘/a.jpg", "盘", 200, 2000, 6L, null, -1));
        assertThat(store.getPhoto("盘/a.jpg").similarGroup()).isEqualTo(7);
        assertThat(store.getPhoto("盘/a.jpg").phash()).isEqualTo(6L);
    }

    @Test
    void okPhotosOnDrivesFilters() {
        store.upsertPhoto(row("盘A/a.jpg", "盘A", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘B/b.jpg", "盘B", 1, 1, 2L, null, -1));
        assertThat(store.okPhotosOnDrives(List.of("盘A"))).hasSize(1);
        assertThat(store.okPhotosOnDrives(List.of())).isEmpty();
        assertThat(store.okPhotosOnDrives(null)).hasSize(2); // null=不过滤
    }

    @Test
    void deletePrefixRemovesFolderAndDescendants() {
        store.upsertPhoto(row("盘/f.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/f/a.jpg", "盘", 1, 1, 2L, null, -1));
        store.upsertPhoto(row("盘/f/sub/b.jpg", "盘", 1, 1, 3L, null, -1));
        store.upsertPhoto(row("盘/other.jpg", "盘", 1, 1, 4L, null, -1));
        store.deletePrefix("盘/f");
        assertThat(store.photoCount()).isEqualTo(2);
        assertThat(store.getPhoto("盘/f.jpg")).isNotNull();
        assertThat(store.getPhoto("盘/other.jpg")).isNotNull();
        assertThat(store.getPhoto("盘/f/a.jpg")).isNull();
    }

    @Test
    void rekeyPrefixMovesFolderPreservingHash() {
        store.upsertPhoto(row("盘A/f/a.jpg", "盘A", 1, 1, 99L, "北京市", -1));
        store.upsertPhoto(row("盘A/f/sub/b.jpg", "盘A", 1, 1, 88L, null, -1));
        store.rekeyPrefix("盘A/f", "盘B/g", "盘B");
        PhotoRow a = store.getPhoto("盘B/g/a.jpg");
        assertThat(a).isNotNull();
        assertThat(a.phash()).isEqualTo(99L);
        assertThat(a.place()).isEqualTo("北京市");
        assertThat(a.drive()).isEqualTo("盘B");
        assertThat(store.getPhoto("盘B/g/sub/b.jpg")).isNotNull();
        assertThat(store.getPhoto("盘A/f/a.jpg")).isNull();
    }

    @Test
    void thumbLruEvictsOldestUntilUnderCap() {
        store.registerThumb("k1", "盘/a.jpg", 1000, 100);
        store.registerThumb("k2", "盘/b.jpg", 1000, 200);
        store.registerThumb("k3", "盘/c.jpg", 1000, 300);
        assertThat(store.thumbTotalBytes()).isEqualTo(3000);
        assertThat(store.thumbCount()).isEqualTo(3);
        List<String> evicted = store.evictThumbs(1500);
        assertThat(evicted).containsExactly("k1", "k2");
        assertThat(store.thumbTotalBytes()).isEqualTo(1000);
        assertThat(store.allThumbKeys()).containsExactly("k3");
    }

    @Test
    void touchThumbUpdatesAtimeAndBytes() {
        store.touchThumb("k1", "盘/a.jpg", 500);
        assertThat(store.thumbTotalBytes()).isEqualTo(500);
        store.touchThumb("k1", "盘/a.jpg", 800);
        assertThat(store.thumbTotalBytes()).isEqualTo(800);
        assertThat(store.thumbCount()).isEqualTo(1);
        store.removeThumb("k1");
        assertThat(store.thumbCount()).isZero();
    }

    @Test
    void evictNoopWhenUnderCap() {
        store.registerThumb("k1", "盘/a.jpg", 100, 1);
        assertThat(store.evictThumbs(1000)).isEmpty();
    }

    @Test
    void metaRoundTrip() {
        assertThat(store.getMeta("last_run")).isNull();
        store.setMeta("last_run", "12345");
        assertThat(store.getMeta("last_run")).isEqualTo("12345");
        store.setMeta("last_run", "67890");
        assertThat(store.getMeta("last_run")).isEqualTo("67890");
    }

    @Test
    void nullStoreDegradesToNoop() {
        AlbumStore disabled = new AlbumStore((Path) null);
        assertThat(disabled.available()).isFalse();
        disabled.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        assertThat(disabled.getPhoto("盘/a.jpg")).isNull();
        assertThat(disabled.allOkPhotos()).isEmpty();
        assertThat(disabled.photoCount()).isZero();
        assertThat(disabled.evictThumbs(0)).isEmpty();
        disabled.close();
    }

    // ===== 地点运营：manual 来源不被重索引覆盖 =====

    @Test
    void manualPlaceSurvivesReindex() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        assertThat(store.assignPlace(List.of("盘/a.jpg"), "西安市", "manual")).isEqualTo(1);
        // 夜间重索引：文件大小/时间变了，仍无 GPS，不应冲掉手工地点
        store.upsertPhoto(row("盘/a.jpg", "盘", 2, 2, 2L, null, -1));
        assertThat(store.getPhoto("盘/a.jpg").place()).isEqualTo("西安市");
    }

    @Test
    void unplacedRelsListsOnlyPhotosWithoutPlace() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 1L, "北京市", -1));
        assertThat(store.unplacedRels()).containsExactly("盘/a.jpg");
    }

    @Test
    void assignPlaceCountsUpdatedRows() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 1L, null, -1));
        assertThat(store.assignPlace(List.of("盘/a.jpg", "盘/b.jpg", "盘/不存在.jpg"), "咸阳市", "manual"))
                .isEqualTo(2);
        assertThat(store.getPhoto("盘/b.jpg").place()).isEqualTo("咸阳市");
    }

    // ===== 语义嵌入向量 =====

    @Test
    void embeddingRoundTripAndMissingList() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 2L, null, -1));
        assertThat(store.relsMissingEmbedding()).containsExactlyInAnyOrder("盘/a.jpg", "盘/b.jpg");
        byte[] blob = PhotoEmbedService.toBytes(new float[]{0.5f, -0.25f});
        store.updateEmbedding("盘/a.jpg", blob);
        assertThat(store.allEmbeddings()).containsOnlyKeys("盘/a.jpg");
        assertThat(store.allEmbeddings().get("盘/a.jpg")).isEqualTo(blob);
        assertThat(store.relsMissingEmbedding()).containsExactly("盘/b.jpg");
    }

    @Test
    void embeddingSurvivesUnchangedReindexButClearsOnContentChange() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 100, 1000, 1L, null, -1));
        store.updateEmbedding("盘/a.jpg", PhotoEmbedService.toBytes(new float[]{1f, 0f}));
        // 内容未变（size+mtime 相同）的重索引保留向量
        store.upsertPhoto(row("盘/a.jpg", "盘", 100, 1000, 2L, null, -1));
        assertThat(store.allEmbeddings()).containsKey("盘/a.jpg");
        // 内容变了（size/mtime 不同）→ 旧向量失效清空，待回填重算
        store.upsertPhoto(row("盘/a.jpg", "盘", 200, 2000, 3L, null, -1));
        assertThat(store.allEmbeddings()).isEmpty();
        assertThat(store.relsMissingEmbedding()).containsExactly("盘/a.jpg");
    }

    @Test
    void sceneRoundTripAndMissingList() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 2L, null, -1));
        assertThat(store.relsMissingScene()).containsExactlyInAnyOrder("盘/a.jpg", "盘/b.jpg");
        store.updateScene("盘/a.jpg", "beach", 0.93);
        assertThat(store.allScenes()).containsExactly(Map.entry("盘/a.jpg", "beach"));
        assertThat(store.relsMissingScene()).containsExactly("盘/b.jpg");
    }

    @Test
    void sceneSurvivesUnchangedReindexButClearsOnContentChange() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 100, 1000, 1L, null, -1));
        store.updateScene("盘/a.jpg", "kitchen", 0.8);
        store.upsertPhoto(row("盘/a.jpg", "盘", 100, 1000, 2L, null, -1));
        assertThat(store.allScenes()).containsKey("盘/a.jpg");
        store.upsertPhoto(row("盘/a.jpg", "盘", 200, 2000, 3L, null, -1));
        assertThat(store.allScenes()).isEmpty();
        assertThat(store.relsMissingScene()).containsExactly("盘/a.jpg");
    }

    @Test
    void faceReplaceMarksScannedAndContentChangeResets() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 100, 1000, 1L, null, -1));
        assertThat(store.relsMissingFaces()).containsExactly("盘/a.jpg");
        float[] vec = new float[512];
        vec[0] = 1f;
        store.replaceFaces("盘/a.jpg", List.of(new FaceService.Face(0.1, 0.1, 0.3, 0.3, 0.9f, vec)));
        assertThat(store.relsMissingFaces()).isEmpty();
        assertThat(store.unassignedFaces()).hasSize(1);
        // 无脸照片也打标记：空列表替换后不再重扫
        store.upsertPhoto(row("盘/b.jpg", "盘", 100, 1000, 2L, null, -1));
        store.replaceFaces("盘/b.jpg", List.of());
        assertThat(store.relsMissingFaces()).isEmpty();
        // 内容变更 → faces_at 失效，重新待扫
        store.upsertPhoto(row("盘/a.jpg", "盘", 200, 2000, 3L, null, -1));
        assertThat(store.relsMissingFaces()).containsExactly("盘/a.jpg");
    }

    @Test
    void personLifecycleMergeReassignCleanup() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 2L, null, -1));
        float[] vec = new float[512];
        vec[0] = 1f;
        store.replaceFaces("盘/a.jpg", List.of(new FaceService.Face(0.1, 0.1, 0.3, 0.3, 0.9f, vec)));
        store.replaceFaces("盘/b.jpg", List.of(new FaceService.Face(0.2, 0.2, 0.3, 0.3, 0.8f, vec)));
        long p1 = store.createPerson(null);
        long p2 = store.createPerson("爸爸");
        assertThat(p1).isPositive();
        assertThat(store.personNames().get((int) p2)).isEqualTo("爸爸");
        List<AlbumStore.FaceRow> faces = store.unassignedFaces();
        store.updateFacePerson(faces.get(0).id(), (int) p1);
        store.updateFacePerson(faces.get(1).id(), (int) p2);
        assertThat(store.unassignedFaces()).isEmpty();
        assertThat(store.assignedEmbeddingsByPerson().get((int) p1)).hasSize(1);
        // 合并 p2 → p1
        store.mergePersons(p2, p1);
        assertThat(store.faceRefs()).allSatisfy(ref -> assertThat(ref.personId()).isEqualTo((int) p1));
        // 纠错：把 b.jpg 的脸移出到新建人物
        long p3 = store.createPerson(null);
        assertThat(store.reassignFaces((int) p1, List.of("盘/b.jpg"), (int) p3)).isEqualTo(1);
        store.renamePerson(p3, "妈妈");
        assertThat(store.personNames().get((int) p3)).isEqualTo("妈妈");
        // 空人物清理：p2 已删，再造一个无人脸人物应被清掉
        long empty = store.createPerson(null);
        store.cleanupEmptyPersons();
        assertThat(store.personNames()).doesNotContainKey((int) empty);
    }

    @Test
    void rekeyAndDeleteCascadeFaces() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        float[] vec = new float[512];
        vec[0] = 1f;
        store.replaceFaces("盘/a.jpg", List.of(new FaceService.Face(0.1, 0.1, 0.3, 0.3, 0.9f, vec)));
        long person = store.createPerson(null);
        store.updateFacePerson(store.unassignedFaces().get(0).id(), (int) person);
        store.rekey("盘/a.jpg", "盘/renamed.jpg", "renamed.jpg", "盘");
        assertThat(store.faceRefs()).singleElement().satisfies(ref -> assertThat(ref.rel()).isEqualTo("盘/renamed.jpg"));
        store.deletePhoto("盘/renamed.jpg");
        assertThat(store.faceRefs()).isEmpty();
    }

    @Test
    void docLabelsFollowRekeyAndDelete() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/f/b.jpg", "盘", 1, 1, 2L, null, -1));
        assertThat(store.setDocLabels(List.of("盘/a.jpg", "盘/f/b.jpg"), "id_card")).isEqualTo(2);
        assertThat(store.docLabels()).containsEntry("盘/a.jpg", "id_card");
        assertThat(store.docLabelCounts()).containsEntry("id_card", 2);
        // 改标注
        assertThat(store.setDocLabels(List.of("盘/a.jpg"), "passport")).isEqualTo(1);
        assertThat(store.docLabels()).containsEntry("盘/a.jpg", "passport");
        // 改名/移动：标注跟着键走
        store.rekey("盘/a.jpg", "盘/renamed.jpg", "renamed.jpg", "盘");
        assertThat(store.docLabels()).containsEntry("盘/renamed.jpg", "passport").doesNotContainKey("盘/a.jpg");
        store.rekeyPrefix("盘/f", "盘/g", "盘");
        assertThat(store.docLabels()).containsEntry("盘/g/b.jpg", "id_card");
        // 取消标注
        assertThat(store.setDocLabels(List.of("盘/renamed.jpg"), null)).isEqualTo(1);
        assertThat(store.docLabels()).doesNotContainKey("盘/renamed.jpg");
        // 删除级联
        store.deletePrefix("盘/g");
        assertThat(store.docLabels()).isEmpty();
        store.upsertPhoto(row("盘/c.jpg", "盘", 1, 1, 3L, null, -1));
        store.setDocLabels(List.of("盘/c.jpg"), "id_card");
        store.deletePhoto("盘/c.jpg");
        assertThat(store.docLabels()).isEmpty();
    }

    @Test
    void docSamplesJoinEmbeddingsAndModelRoundTrips() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.upsertPhoto(row("盘/b.jpg", "盘", 1, 1, 2L, null, -1));
        store.setDocLabels(List.of("盘/a.jpg", "盘/b.jpg"), "id_card");
        // 无向量的标注不进训练样本
        assertThat(store.docSamples()).isEmpty();
        float[] vec = new float[512];
        vec[0] = 1f;
        store.updateEmbedding("盘/a.jpg", PhotoEmbedService.toBytes(vec));
        assertThat(store.docSamples()).singleElement()
                .satisfies(s -> assertThat(s.label()).isEqualTo("id_card"));

        float[][] weights = {new float[]{1f, 2f, 3f}, new float[]{4f, 5f, 6f}};
        store.saveDocModel(new AlbumStore.DocModelRow(List.of("id_card", "none"), weights,
                new float[]{0.5f, -0.5f}, 12, "abc123", 42L));
        AlbumStore.DocModelRow loaded = store.loadDocModel();
        assertThat(loaded).isNotNull();
        assertThat(loaded.labels()).containsExactly("id_card", "none");
        assertThat(loaded.weights()[0]).containsExactly(1f, 2f, 3f);
        assertThat(loaded.weights()[1]).containsExactly(4f, 5f, 6f);
        assertThat(loaded.bias()).containsExactly(0.5f, -0.5f);
        assertThat(loaded.samples()).isEqualTo(12);
        assertThat(loaded.fingerprint()).isEqualTo("abc123");
        assertThat(loaded.trainedAt()).isEqualTo(42L);
    }

    @Test
    void docPredictionsWriteClearAndInvalidateOnContentChange() {
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        store.updateDocs(Map.of("盘/a.jpg", new DocProbeService.Prediction("id_card", 0.91)));
        assertThat(store.allDocTypes()).containsEntry("盘/a.jpg", "id_card");
        // 内容未变：重索引保留预测
        store.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, null, -1));
        assertThat(store.allDocTypes()).containsEntry("盘/a.jpg", "id_card");
        // 内容变更：预测失效，等下一轮探针重算
        store.upsertPhoto(row("盘/a.jpg", "盘", 2, 2, 1L, null, -1));
        assertThat(store.allDocTypes()).isEmpty();

        store.updateDocs(Map.of("盘/a.jpg", new DocProbeService.Prediction("none", 0.4)));
        assertThat(store.allDocTypes()).containsEntry("盘/a.jpg", "none");
        store.clearDocTypes();
        assertThat(store.allDocTypes()).isEmpty();
    }

    @Test
    void migratesLegacyDatabaseMissingPlaceSource() throws Exception {
        Path db = temp.resolve("legacy.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE photo(
                      rel TEXT PRIMARY KEY, drive TEXT NOT NULL, name TEXT NOT NULL,
                      size INTEGER NOT NULL, mtime INTEGER NOT NULL, kind TEXT NOT NULL,
                      phash INTEGER NOT NULL DEFAULT 0, lat REAL, lon REAL, place TEXT,
                      capture INTEGER NOT NULL DEFAULT 0, similar_group INTEGER NOT NULL DEFAULT -1,
                      status TEXT NOT NULL DEFAULT 'ok', indexed_at INTEGER NOT NULL)
                    """);
        }
        AlbumStore legacy = new AlbumStore(db);
        try {
            assertThat(legacy.available()).isTrue();
            legacy.upsertPhoto(row("盘/a.jpg", "盘", 1, 1, 1L, "北京市", -1));
            assertThat(legacy.getPhoto("盘/a.jpg").place()).isEqualTo("北京市");
            assertThat(legacy.assignPlace(List.of("盘/a.jpg"), "兰州市", "manual")).isEqualTo(1);
            assertThat(legacy.getPhoto("盘/a.jpg").place()).isEqualTo("兰州市");
        } finally {
            legacy.close();
        }
    }
}