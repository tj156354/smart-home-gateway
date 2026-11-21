package com.smarthome.service;

import com.smarthome.service.AlbumStore.PhotoRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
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
}