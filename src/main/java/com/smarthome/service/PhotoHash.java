package com.smarthome.service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 图像感知哈希（dHash 差值哈希，64 位）+ 汉明距离，纯计算无 I/O。
 * 缩到 9×8 灰度后比较每行相邻像素亮度，左>右记 1，得 64 位指纹；
 * 对缩放/轻度压缩/亮度变化稳健，用于「相似内容」近似重复分组（连拍、同图不同尺寸/压缩）。
 * 阶段1 用 dHash 抓近似重复；语义级相似（同场景不同构图）留待后续 ML 嵌入向量阶段。
 */
public final class PhotoHash {

    private static final int W = 9;
    private static final int H = 8;

    private PhotoHash() {
    }

    /** @return 64 位 dHash；图像为空/解码失败返回 0（调用方按「无指纹」跳过相似分组）。 */
    public static long dHash(BufferedImage image) {
        if (image == null || image.getWidth() < 2 || image.getHeight() < 2) return 0;
        BufferedImage small = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, W, H, null);
        g.dispose();
        long hash = 0;
        int bit = 0;
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W - 1; x++) {
                int left = luma(small.getRGB(x, y));
                int right = luma(small.getRGB(x + 1, y));
                if (left > right) hash |= (1L << bit);
                bit++;
            }
        }
        small.flush();
        return hash;
    }

    /** 汉明距离：两指纹不同位的个数（0~64），越小越相似。 */
    public static int hamming(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    /**
     * 相似分组：把汉明距离 ≤ threshold 的指纹连成组，返回每个下标的稠密组号（0 起），
     * 孤立点或指纹为 0（无指纹）记 -1。用多索引哈希（MIH）分带避免 O(n²)：
     * 把 64 位切成 m=threshold+1 段，距离 ≤threshold 的两指纹必至少有一段完全相同，
     * 故只在同段同值的桶内两两比较即可，无漏判；并查集按秩合并 + 路径压缩。
     * 适合数万张照片的离线批量分组。
     */
    public static int[] group(long[] hashes, int threshold) {
        int n = hashes == null ? 0 : hashes.length;
        int[] labels = new int[n];
        Arrays.fill(labels, -1);
        if (n < 2 || threshold < 0) return labels;

        int[] parent = new int[n];
        int[] size = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            size[i] = 1;
        }

        int m = Math.min(64, threshold + 1);
        for (int band = 0; band < m; band++) {
            int start = (int) ((long) band * 64 / m);
            int end = (int) ((long) (band + 1) * 64 / m);
            int width = end - start;
            long mask = width >= 64 ? -1L : ((1L << width) - 1);
            Map<Long, List<Integer>> buckets = new HashMap<>();
            for (int i = 0; i < n; i++) {
                if (hashes[i] == 0) continue;
                long chunk = (hashes[i] >>> start) & mask;
                buckets.computeIfAbsent(chunk, k -> new ArrayList<>()).add(i);
            }
            for (List<Integer> bucket : buckets.values()) {
                int sz = bucket.size();
                for (int a = 0; a < sz; a++) {
                    int i = bucket.get(a);
                    for (int b = a + 1; b < sz; b++) {
                        int j = bucket.get(b);
                        if (find(parent, i) == find(parent, j)) continue;
                        if (hamming(hashes[i], hashes[j]) <= threshold) {
                            union(parent, size, i, j);
                        }
                    }
                }
            }
        }

        Map<Integer, Integer> rootToLabel = new HashMap<>();
        int next = 0;
        for (int i = 0; i < n; i++) {
            if (hashes[i] == 0) continue;
            int root = find(parent, i);
            if (size[root] < 2) continue;
            Integer label = rootToLabel.get(root);
            if (label == null) {
                label = next++;
                rootToLabel.put(root, label);
            }
            labels[i] = label;
        }
        return labels;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int[] size, int a, int b) {
        int ra = find(parent, a), rb = find(parent, b);
        if (ra == rb) return;
        if (size[ra] < size[rb]) {
            int t = ra;
            ra = rb;
            rb = t;
        }
        parent[rb] = ra;
        size[ra] += size[rb];
    }

    private static int luma(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }
}