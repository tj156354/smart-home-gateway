package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class FaceServiceTest {

    private static float[] box(float x, float y, float w, float h, float score) {
        return new float[]{x, y, w, h, score};
    }

    @Test
    void disabledWhenModelsMissing() {
        assertThat(new FaceService("", "").enabled()).isFalse();
        assertThat(new FaceService("Z:/无/yunet.onnx", "Z:/无/mbf.onnx").enabled()).isFalse();
        assertThat(new FaceService("", "").detectAndEmbed(
                new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB))).isEmpty();
    }

    @Test
    void nmsSuppressesOverlapKeepsHighestScore() {
        List<float[]> keep = FaceService.nms(List.of(
                box(0, 0, 100, 100, 0.8f),
                box(5, 5, 100, 100, 0.95f),
                box(300, 300, 80, 80, 0.7f)), 0.3f, 20);
        assertThat(keep).hasSize(2);
        assertThat(keep.get(0)[4]).isEqualTo(0.95f);
        assertThat(keep.get(1)[0]).isEqualTo(300f);
    }

    @Test
    void nmsRespectsTopK() {
        List<float[]> keep = FaceService.nms(List.of(
                box(0, 0, 10, 10, 0.9f),
                box(100, 100, 10, 10, 0.8f),
                box(200, 200, 10, 10, 0.7f)), 0.3f, 2);
        assertThat(keep).hasSize(2);
    }

    @Test
    void iouIdenticalAndDisjoint() {
        assertThat(FaceService.iou(box(0, 0, 10, 10, 0), box(0, 0, 10, 10, 0))).isCloseTo(1.0, within(1e-9));
        assertThat(FaceService.iou(box(0, 0, 10, 10, 0), box(20, 20, 10, 10, 0))).isZero();
    }

    @Test
    void similarityIdentity() {
        double[] tf = FaceService.similarity(FaceService.ARC_DST, FaceService.ARC_DST);
        assertThat(tf[0]).isCloseTo(1.0, within(1e-9));
        assertThat(tf[1]).isCloseTo(0.0, within(1e-9));
        assertThat(tf[2]).isCloseTo(0.0, within(1e-9));
        assertThat(tf[3]).isCloseTo(0.0, within(1e-9));
    }

    @Test
    void similarityScaleAndTranslate() {
        // src = 2·dst + 10 → 正向应还原 dst：a=0.5, t=-5
        double[][] src = new double[5][2];
        for (int i = 0; i < 5; i++) {
            src[i][0] = FaceService.ARC_DST[i][0] * 2 + 10;
            src[i][1] = FaceService.ARC_DST[i][1] * 2 + 10;
        }
        double[] tf = FaceService.similarity(src, FaceService.ARC_DST);
        assertThat(tf[0]).isCloseTo(0.5, within(1e-9));
        assertThat(tf[1]).isCloseTo(0.0, within(1e-9));
        assertThat(tf[2]).isCloseTo(-5.0, within(1e-9));
        assertThat(tf[3]).isCloseTo(-5.0, within(1e-9));
    }

    @Test
    void similarityRotation90() {
        // dst = R90·src（a=0,b=1）：src 取 dst 逆旋转
        double[][] src = new double[5][2];
        for (int i = 0; i < 5; i++) {
            src[i][0] = FaceService.ARC_DST[i][1];
            src[i][1] = -FaceService.ARC_DST[i][0];
        }
        double[] tf = FaceService.similarity(src, FaceService.ARC_DST);
        assertThat(tf[0]).isCloseTo(0.0, within(1e-9));
        assertThat(tf[1]).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void warpIdentityPreservesPixels() {
        BufferedImage img = new BufferedImage(112, 112, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 56, 112);
        g.setColor(Color.BLUE);
        g.fillRect(56, 0, 56, 112);
        g.dispose();
        BufferedImage out = FaceService.warp(img, new double[]{1, 0, 0, 0}, 112);
        assertThat(out.getRGB(10, 50)).isEqualTo(Color.RED.getRGB());
        assertThat(out.getRGB(100, 50)).isEqualTo(Color.BLUE.getRGB());
    }

    @Test
    void warpClampsOutOfBounds() {
        BufferedImage img = new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 20, 20);
        g.dispose();
        // 大平移把采样点全部推出原图 → 钳制边缘仍取到绿色而非崩溃/黑块
        BufferedImage out = FaceService.warp(img, new double[]{1, 0, -500, -500}, 112);
        assertThat(out.getRGB(50, 50)).isEqualTo(Color.GREEN.getRGB());
    }
}