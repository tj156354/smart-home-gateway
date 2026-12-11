package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 证件线性探针纯计算：可分数据能训出正确分类、样本不足拒绝训练、训练可复现、
 * 置信度不足或负类胜出时一律判非证件（宁漏勿错）。
 */
class DocProbeServiceTest {

    private static final int DIM = 8;

    private static float[] unit(int hot, float noise) {
        float[] v = new float[DIM];
        v[hot] = 1f;
        v[(hot + 1) % DIM] = noise;
        double norm = Math.sqrt(1 + noise * noise);
        for (int i = 0; i < v.length; i++) v[i] /= (float) norm;
        return v;
    }

    private static List<DocProbeService.Sample> separable() {
        List<DocProbeService.Sample> samples = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            samples.add(new DocProbeService.Sample(unit(0, 0.05f * i), "id_card"));
            samples.add(new DocProbeService.Sample(unit(1, 0.05f * i), "passport"));
            samples.add(new DocProbeService.Sample(unit(2, 0.05f * i), DocProbeService.NEGATIVE));
        }
        return samples;
    }

    @Test
    void trainSeparatesThreeClasses() {
        List<DocProbeService.Sample> samples = separable();
        DocProbeService.Model model = DocProbeService.train(samples, DIM);
        assertThat(model).isNotNull();
        assertThat(model.classes()).isEqualTo(3);
        assertThat(model.dim()).isEqualTo(DIM);
        assertThat(model.samples()).isEqualTo(12);

        for (DocProbeService.Sample s : samples) {
            assertThat(DocProbeService.predict(model, s.vector(), 0.6).label()).isEqualTo(s.label());
        }
        double[] p = DocProbeService.probabilities(model, unit(0, 0.1f));
        double sum = 0;
        for (double v : p) sum += v;
        assertThat(sum).isCloseTo(1.0, within(1e-6));
        assertThat(DocProbeService.trainAccuracy(model, samples, 0.6)).isEqualTo(1.0);
    }

    @Test
    void trainRejectsTooFewSamplesOrClasses() {
        List<DocProbeService.Sample> few = List.of(
                new DocProbeService.Sample(unit(0, 0), "id_card"),
                new DocProbeService.Sample(unit(0, 0.1f), "id_card"),
                new DocProbeService.Sample(unit(1, 0), "passport"));
        assertThat(DocProbeService.train(few, DIM)).isNull();

        List<DocProbeService.Sample> single = new ArrayList<>();
        for (int i = 0; i < 5; i++) single.add(new DocProbeService.Sample(unit(0, 0.05f * i), "id_card"));
        assertThat(DocProbeService.train(single, DIM)).isNull();

        assertThat(DocProbeService.train(null, DIM)).isNull();
        assertThat(DocProbeService.train(separable(), 0)).isNull();
    }

    @Test
    void trainIsDeterministic() {
        DocProbeService.Model a = DocProbeService.train(separable(), DIM);
        DocProbeService.Model b = DocProbeService.train(separable(), DIM);
        assertThat(a).isNotNull();
        assertThat(b).isNotNull();
        assertThat(a.labels()).isEqualTo(b.labels());
        for (int k = 0; k < a.classes(); k++) {
            assertThat(a.weights()[k]).containsExactly(b.weights()[k]);
            assertThat(a.bias()[k]).isEqualTo(b.bias()[k]);
        }
    }

    @Test
    void lowConfidenceOrNegativeWinsFallsBackToNone() {
        DocProbeService.Model tie = new DocProbeService.Model(List.of("id_card", DocProbeService.NEGATIVE),
                new float[2][DIM], new float[2], 0);
        // 权重全零 → 概率各 0.5，低于阈值 0.6 → 非证件
        assertThat(DocProbeService.predict(tie, unit(0, 0), 0.6).label()).isEqualTo(DocProbeService.NEGATIVE);

        DocProbeService.Model negativeWins = new DocProbeService.Model(List.of("id_card", DocProbeService.NEGATIVE),
                new float[2][DIM], new float[]{0f, 5f}, 0);
        assertThat(DocProbeService.predict(negativeWins, unit(0, 0), 0.1).label()).isEqualTo(DocProbeService.NEGATIVE);

        DocProbeService.Model confident = new DocProbeService.Model(List.of("id_card", DocProbeService.NEGATIVE),
                new float[2][DIM], new float[]{5f, 0f}, 0);
        assertThat(DocProbeService.predict(confident, unit(0, 0), 0.6).label()).isEqualTo("id_card");
    }

    @Test
    void dimensionMismatchAndUnknownLabelsAreSafe() {
        DocProbeService.Model model = DocProbeService.train(separable(), DIM);
        assertThat(DocProbeService.probabilities(model, new float[3])).isNull();
        assertThat(DocProbeService.predict(model, new float[3], 0.6).label()).isEqualTo(DocProbeService.NEGATIVE);
        assertThat(DocProbeService.predict(null, unit(0, 0), 0.6).label()).isEqualTo(DocProbeService.NEGATIVE);

        assertThat(DocProbeService.isKnown("id_card")).isTrue();
        assertThat(DocProbeService.isKnown("no_such")).isFalse();
        assertThat(DocProbeService.isKnown(null)).isFalse();
        assertThat(DocProbeService.zhLabel("id_card")).isEqualTo("身份证");
        assertThat(DocProbeService.zhLabel("no_such")).isEqualTo("no_such");
        assertThat(DocProbeService.labels()).contains(DocProbeService.NEGATIVE);
    }
}
