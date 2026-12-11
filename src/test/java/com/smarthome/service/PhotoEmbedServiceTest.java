package com.smarthome.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** 语义嵌入纯计算部分：预处理尺寸/取值、余弦聚类、双聚类合并、BLOB 编解码。ORT 会话不在单测加载。 */
class PhotoEmbedServiceTest {

    @TempDir
    Path temp;

    private static BufferedImage solid(int w, int h, Color color) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return img;
    }

    @Test
    void disabledWhenModelMissing() {
        assertThat(new PhotoEmbedService("").enabled()).isFalse();
        assertThat(new PhotoEmbedService(temp.resolve("nope.onnx").toString()).enabled()).isFalse();
        assertThat(new PhotoEmbedService("").embed(solid(64, 64, Color.RED))).isNull();
    }

    @Test
    void preprocessPortraitShortestSideAndRange() {
        float[] data = PhotoEmbedService.preprocess(solid(100, 400, new Color(51, 102, 204)));
        assertThat(data).hasSize(3 * 256 * 256);
        int plane = 256 * 256;
        for (int i = 0; i < data.length; i++) {
            assertThat(data[i]).isBetween(0f, 1f);
        }
        assertThat(data[0]).isCloseTo(51 / 255f, org.assertj.core.data.Offset.offset(1e-3f));
        assertThat(data[plane]).isCloseTo(102 / 255f, org.assertj.core.data.Offset.offset(1e-3f));
        assertThat(data[2 * plane]).isCloseTo(204 / 255f, org.assertj.core.data.Offset.offset(1e-3f));
    }

    @Test
    void preprocessLandscapeCenterCrop() {
        // 400×100 横图：短边放大到 256，长边 1024 中心裁剪；左右两端不同色，裁剪后应只剩中间色
        BufferedImage img = new BufferedImage(400, 100, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 100, 100);
        g.setColor(Color.GREEN);
        g.fillRect(100, 0, 200, 100);
        g.setColor(Color.BLUE);
        g.fillRect(300, 0, 100, 100);
        g.dispose();
        float[] data = PhotoEmbedService.preprocess(img);
        // 中心裁剪窗口对应原图 x∈[150,250)，全绿
        assertThat(data[0]).isCloseTo(0f, org.assertj.core.data.Offset.offset(1e-3f));
        assertThat(data[256 * 256]).isCloseTo(1f, org.assertj.core.data.Offset.offset(1e-3f));
        assertThat(data[2 * 256 * 256]).isCloseTo(0f, org.assertj.core.data.Offset.offset(1e-3f));
    }

    @Test
    void blobRoundTripLittleEndian() {
        float[] v = {0.5f, -0.25f, 1f, 0f};
        byte[] bytes = PhotoEmbedService.toBytes(v);
        assertThat(bytes).hasSize(16);
        assertThat(bytes[0]).isEqualTo((byte) 0);
        assertThat(bytes[3]).isEqualTo((byte) 0x3F); // 0.5f 小端最高字节
        assertThat(PhotoEmbedService.toFloats(bytes)).containsExactly(v);
    }

    private static float[] norm(float x, float y) {
        double n = Math.sqrt(x * x + y * y);
        return new float[]{(float) (x / n), (float) (y / n)};
    }

    @Test
    void cosineGroupClustersAboveThreshold() {
        float[][] vecs = {
                norm(1, 0),       // 0
                norm(0.95f, 0.1f),// 1 与 0 余弦≈0.994 ≥0.88
                norm(0, 1),       // 2 孤立
                null,             // 3 无嵌入
                norm(0.9f, 0.2f)  // 4 与 0/1 同组
        };
        int[] labels = PhotoEmbedService.group(vecs, 0.88);
        assertThat(labels[0]).isGreaterThanOrEqualTo(0);
        assertThat(labels[1]).isEqualTo(labels[0]);
        assertThat(labels[4]).isEqualTo(labels[0]);
        assertThat(labels[2]).isEqualTo(-1);
        assertThat(labels[3]).isEqualTo(-1);
    }

    @Test
    void cosineGroupTransitiveChain() {
        // a-b 相似、b-c 相似、a-c 不相似 → 并查集传递闭包仍同组
        float[][] vecs = {norm(1, 0), norm(0.9f, 0.436f), norm(0.62f, 0.785f)};
        int[] labels = PhotoEmbedService.group(vecs, 0.88);
        assertThat(labels[0]).isGreaterThanOrEqualTo(0);
        assertThat(labels[1]).isEqualTo(labels[0]);
        assertThat(labels[2]).isEqualTo(labels[0]);
    }

    @Test
    void mergeUnionsBothClusteringSystems() {
        int[] dhash = {0, 0, -1, -1, -1};
        int[] semantic = {-1, 1, 1, -1, -1};
        int[] merged = PhotoEmbedService.merge(dhash, semantic);
        assertThat(merged[0]).isGreaterThanOrEqualTo(0);
        assertThat(merged[1]).isEqualTo(merged[0]);
        assertThat(merged[2]).isEqualTo(merged[0]); // 传递：0-1(dHash) + 1-2(语义)
        assertThat(merged[3]).isEqualTo(-1);
        assertThat(merged[4]).isEqualTo(-1);
    }

    @Test
    void mergeKeepsDisjointGroupsSeparate() {
        int[] a = {0, 0, -1, -1};
        int[] b = {-1, -1, 0, 0};
        int[] merged = PhotoEmbedService.merge(a, b);
        assertThat(merged[0]).isEqualTo(merged[1]);
        assertThat(merged[2]).isEqualTo(merged[3]);
        assertThat(merged[0]).isNotEqualTo(merged[2]);
    }

    @Test
    void groupHandlesEmptyAndSingleton() {
        assertThat(PhotoEmbedService.group(null, 0.88)).isEmpty();
        assertThat(PhotoEmbedService.group(new float[][]{norm(1, 0)}, 0.88)).containsExactly(-1);
    }
}