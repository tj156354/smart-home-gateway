package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class PhotoHashTest {

    private static BufferedImage gradient(int w, int h, int seed) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(seed);
        Graphics2D g = img.createGraphics();
        for (int y = 0; y < h; y += 8) {
            for (int x = 0; x < w; x += 8) {
                g.setColor(new Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)));
                g.fillRect(x, y, 8, 8);
            }
        }
        g.dispose();
        return img;
    }

    /** 平滑结构图（对角亮度渐变 + 实心圆），缩放后 dHash 稳健，用于「同图不同尺寸」相似性断言。 */
    private static BufferedImage smooth(int w, int h, int seed) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = (x * 255 / Math.max(1, w) + y * 255 / Math.max(1, h)) / 2;
                img.setRGB(x, y, new Color(v, v, (v + seed * 37) & 0xFF).getRGB());
            }
        }
        g.setColor(new Color(20, 20, 20));
        int cx = w / 2 + (seed % 3 - 1) * w / 8;
        int cy = h / 2;
        g.fillOval(cx - w / 6, cy - h / 6, w / 3, h / 3);
        g.dispose();
        return img;
    }

    private static BufferedImage scaled(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    @Test
    void identicalImagesProduceIdenticalHash() {
        BufferedImage a = smooth(200, 150, 7);
        assertThat(PhotoHash.dHash(a)).isEqualTo(PhotoHash.dHash(a));
    }

    @Test
    void resizedCopyStaysCloseInHammingDistance() {
        BufferedImage a = smooth(400, 300, 11);
        long ha = PhotoHash.dHash(a);
        long hb = PhotoHash.dHash(scaled(a, 120, 90));
        assertThat(PhotoHash.hamming(ha, hb)).isLessThanOrEqualTo(10);
    }

    @Test
    void differentImagesAreFarApart() {
        long ha = PhotoHash.dHash(gradient(200, 200, 1));
        long hb = PhotoHash.dHash(gradient(200, 200, 999));
        assertThat(PhotoHash.hamming(ha, hb)).isGreaterThan(10);
    }

    @Test
    void tinyOrNullExceptionYieldsZero() {
        assertThat(PhotoHash.dHash(null)).isZero();
        assertThat(PhotoHash.dHash(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB))).isZero();
    }

    @Test
    void hammingCountsDifferentBits() {
        assertThat(PhotoHash.hamming(0L, 0L)).isZero();
        assertThat(PhotoHash.hamming(0b1011L, 0b0010L)).isEqualTo(2);
        assertThat(PhotoHash.hamming(0L, -1L)).isEqualTo(64);
    }

    @Test
    void groupClustersNearDuplicatesAndIsolatesOthers() {
        BufferedImage base = smooth(300, 200, 5);
        long h0 = PhotoHash.dHash(base);
        long h1 = PhotoHash.dHash(scaled(base, 150, 100));   // 同图缩放 → 相似
        long h2 = PhotoHash.dHash(gradient(300, 200, 4242)); // 完全不同
        long[] hashes = {h0, h1, h2, 0L};
        int[] labels = PhotoHash.group(hashes, 10);
        assertThat(labels[0]).isGreaterThanOrEqualTo(0);
        assertThat(labels[1]).isEqualTo(labels[0]);
        assertThat(labels[2]).isEqualTo(-1);
        assertThat(labels[3]).isEqualTo(-1); // 无指纹不参与
    }

    /** 随机小规模下，MIH 分带分组必须与 O(n²) 暴力分组诱导完全相同的划分（无漏判、无过度合并）。 */
    @Test
    void multiIndexHashingMatchesBruteForcePartition() {
        Random r = new Random(2026);
        for (int trial = 0; trial < 30; trial++) {
            int n = 2 + r.nextInt(40);
            long[] hashes = new long[n];
            // 制造若干近似簇：先随机基准，再翻转少量位派生
            int clusters = 1 + r.nextInt(5);
            long[] bases = new long[clusters];
            for (int c = 0; c < clusters; c++) bases[c] = r.nextLong();
            for (int i = 0; i < n; i++) {
                long h = bases[r.nextInt(clusters)];
                int flips = r.nextInt(14);
                for (int f = 0; f < flips; f++) h ^= (1L << r.nextInt(64));
                hashes[i] = h;
            }
            int threshold = r.nextInt(13);
            int[] actual = PhotoHash.group(hashes, threshold);
            int[] expected = bruteForce(hashes, threshold);
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    boolean sameActual = actual[i] >= 0 && actual[i] == actual[j];
                    boolean sameExpected = expected[i] >= 0 && expected[i] == expected[j];
                    assertThat(sameActual)
                            .as("trial %d pair (%d,%d) threshold %d", trial, i, j, threshold)
                            .isEqualTo(sameExpected);
                }
            }
        }
    }

    private static int[] bruteForce(long[] hashes, int threshold) {
        int n = hashes.length;
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int i = 0; i < n; i++) {
            if (hashes[i] == 0) continue;
            for (int j = i + 1; j < n; j++) {
                if (hashes[j] == 0) continue;
                if (PhotoHash.hamming(hashes[i], hashes[j]) <= threshold) {
                    int ri = find(parent, i), rj = find(parent, j);
                    if (ri != rj) parent[rj] = ri;
                }
            }
        }
        int[] labels = new int[n];
        java.util.Arrays.fill(labels, -1);
        java.util.Map<Integer, Integer> ids = new java.util.HashMap<>();
        int[] size = new int[n];
        for (int i = 0; i < n; i++) if (hashes[i] != 0) size[find(parent, i)]++;
        int next = 0;
        for (int i = 0; i < n; i++) {
            if (hashes[i] == 0) continue;
            int root = find(parent, i);
            if (size[root] < 2) continue;
            Integer id = ids.get(root);
            if (id == null) {
                id = next++;
                ids.put(root, id);
            }
            labels[i] = id;
        }
        return labels;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) i = parent[i] = parent[parent[i]];
        return i;
    }
}