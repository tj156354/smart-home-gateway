package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SceneClassifierTest {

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
        SceneClassifier blank = new SceneClassifier("");
        assertThat(blank.enabled()).isFalse();
        assertThat(blank.classify(solid(50, 50, Color.RED))).isNull();
        SceneClassifier missing = new SceneClassifier("Z:/不存在/places.onnx");
        assertThat(missing.enabled()).isFalse();
        assertThat(missing.classify(null)).isNull();
    }

    @Test
    void zhLabelMappingWithEnglishFallback() {
        SceneClassifier c = new SceneClassifier("");
        assertThat(c.zhLabel("beach")).isEqualTo("海滩");
        assertThat(c.zhLabel("church/indoor")).isEqualTo("教堂内部");
        assertThat(c.zhLabel("apartment_building/outdoor")).isEqualTo("公寓楼外景");
        assertThat(c.zhLabel("zen_garden")).isEqualTo("枯山水庭院");
        assertThat(c.zhLabel("no_such_label")).isEqualTo("no_such_label");
    }

    @Test
    void preprocessWhiteImageNetNormalization() {
        float[] data = SceneClassifier.preprocess(solid(100, 400, Color.WHITE));
        int plane = 224 * 224;
        assertThat(data).hasSize(3 * plane);
        assertThat(data[0]).isCloseTo((1f - 0.485f) / 0.229f, within(1e-4f));
        assertThat(data[plane]).isCloseTo((1f - 0.456f) / 0.224f, within(1e-4f));
        assertThat(data[2 * plane]).isCloseTo((1f - 0.406f) / 0.225f, within(1e-4f));
        // 纯色图所有像素一致（直接拉伸，无裁剪边界效应）
        assertThat(data[plane - 1]).isEqualTo(data[0]);
    }

    @Test
    void preprocessStretchesWithoutCrop() {
        // 左半红右半蓝的横幅：直接拉伸到 224×224 后两端仍保留红/蓝（中心裁剪会只剩单色）
        BufferedImage img = new BufferedImage(400, 100, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 200, 100);
        g.setColor(Color.BLUE);
        g.fillRect(200, 0, 200, 100);
        g.dispose();
        float[] data = SceneClassifier.preprocess(img);
        int plane = 224 * 224;
        // 左端像素：R=1 G=0 B=0 归一化
        assertThat(data[0]).isCloseTo((1f - 0.485f) / 0.229f, within(1e-3f));
        assertThat(data[plane]).isCloseTo(-0.456f / 0.224f, within(1e-3f));
        // 右端像素：R=0 G=0 B=1
        assertThat(data[223]).isCloseTo(-0.485f / 0.229f, within(1e-3f));
        assertThat(data[2 * plane + 223]).isCloseTo((1f - 0.406f) / 0.225f, within(1e-3f));
    }

    @Test
    void softmaxStableAndSumsToOne() {
        double[] probs = SceneClassifier.softmax(new float[]{1000f, 1001f, 999f});
        double sum = 0;
        int best = 0;
        for (int i = 0; i < probs.length; i++) {
            assertThat(probs[i]).isFinite();
            sum += probs[i];
            if (probs[i] > probs[best]) best = i;
        }
        assertThat(sum).isCloseTo(1.0, within(1e-9));
        assertThat(best).isEqualTo(1);
    }
}