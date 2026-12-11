package com.smarthome.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 证件分类线性探针：冻结语义骨干（MobileCLIP2 512 维嵌入），只在已算好的向量上训练最后一层
 * 多项逻辑回归（softmax + L2）。纯 Java、无外部依赖，几百样本在 J3160 上秒级收敛，
 * 不需要 Python/GPU；样本由用户在相册里人工标注（doc_label 表），夜间链自动训练并回写预测。
 * 负类 none（非证件）参与训练，预测时负类或置信度不足一律判为非证件，宁漏勿错。
 */
public final class DocProbeService {

    /** 负类键：用户标「非证件」的照片也参与训练，用于压住误报。 */
    public static final String NEGATIVE = "none";
    /** 每类最少样本数，不足则不训练（避免两三个样本过拟合出满屏误判）。 */
    public static final int MIN_PER_CLASS = 3;

    private static final Map<String, String> LABELS = new LinkedHashMap<>();

    static {
        LABELS.put("id_card", "身份证");
        LABELS.put("passport", "护照");
        LABELS.put("household", "户口本");
        LABELS.put("driver_license", "驾驶证");
        LABELS.put("vehicle_license", "行驶证");
        LABELS.put("bank_card", "银行卡");
        LABELS.put("social_security", "社保卡");
        LABELS.put("student_id", "学生证");
        LABELS.put("business_license", "营业执照");
        LABELS.put("invoice", "发票");
        LABELS.put("contract", "合同");
        LABELS.put("certificate", "证书");
        LABELS.put("other_doc", "其他证件");
        LABELS.put(NEGATIVE, "非证件");
    }

    private DocProbeService() {
    }

    /** 全部类别键（含负类），顺序稳定，供前端标注面板展示。 */
    public static List<String> labels() {
        return List.copyOf(LABELS.keySet());
    }

    public static boolean isKnown(String key) {
        return key != null && LABELS.containsKey(key);
    }

    public static String zhLabel(String key) {
        return LABELS.getOrDefault(key, key);
    }

    public record Sample(float[] vector, String label) {}

    public record Model(List<String> labels, float[][] weights, float[] bias, int samples) {
        public int classes() {
            return labels.size();
        }

        public int dim() {
            return weights.length == 0 ? 0 : weights[0].length;
        }
    }

    public record Prediction(String label, double score) {}

    /**
     * 全批量梯度下降训练（样本量小、无需 mini-batch），顺序固定故结果可复现。
     * @return 模型；类别数不足 2 或任一类样本少于 MIN_PER_CLASS 时返回 null（调用方记日志跳过）
     */
    public static Model train(List<Sample> samples, int dim) {
        if (samples == null || dim <= 0) return null;
        List<Sample> usable = new ArrayList<>(samples.size());
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Sample s : samples) {
            if (s == null || s.vector() == null || s.vector().length != dim || s.label() == null) continue;
            usable.add(s);
            counts.merge(s.label(), 1, Integer::sum);
        }
        if (counts.size() < 2) return null;
        for (int count : counts.values()) {
            if (count < MIN_PER_CLASS) return null;
        }
        List<String> labels = new ArrayList<>(counts.keySet());
        labels.sort(String::compareTo);
        int classes = labels.size();
        float[][] weights = new float[classes][dim];
        float[] bias = new float[classes];
        double[][] grad = new double[classes][dim];
        double[] gradBias = new double[classes];
        int epochs = 400;
        double lr = 0.5;
        double lambda = 1e-3;
        int n = usable.size();
        for (int epoch = 0; epoch < epochs; epoch++) {
            for (int k = 0; k < classes; k++) {
                java.util.Arrays.fill(grad[k], 0);
                gradBias[k] = 0;
            }
            for (Sample s : usable) {
                int y = labels.indexOf(s.label());
                double[] p = softmax(logits(weights, bias, s.vector()));
                float[] v = s.vector();
                for (int k = 0; k < classes; k++) {
                    double diff = p[k] - (k == y ? 1 : 0);
                    gradBias[k] += diff;
                    double[] gk = grad[k];
                    for (int i = 0; i < dim; i++) gk[i] += diff * v[i];
                }
            }
            for (int k = 0; k < classes; k++) {
                bias[k] -= (float) (lr * gradBias[k] / n);
                float[] wk = weights[k];
                double[] gk = grad[k];
                for (int i = 0; i < dim; i++) wk[i] -= (float) (lr * (gk[i] / n + lambda * wk[i]));
            }
        }
        return new Model(List.copyOf(labels), weights, bias, n);
    }

    /** 各类概率（softmax），长度 = 模型类别数；向量维度不符返回 null。 */
    public static double[] probabilities(Model model, float[] vector) {
        if (model == null || vector == null || vector.length != model.dim()) return null;
        return softmax(logits(model.weights(), model.bias(), vector));
    }

    /** top-1 类别与概率；负类或概率低于 threshold 判为非证件。 */
    public static Prediction predict(Model model, float[] vector, double threshold) {
        double[] p = probabilities(model, vector);
        if (p == null || p.length == 0) return new Prediction(NEGATIVE, 0);
        int best = 0;
        for (int k = 1; k < p.length; k++) {
            if (p[k] > p[best]) best = k;
        }
        String label = model.labels().get(best);
        if (NEGATIVE.equals(label) || p[best] < threshold) return new Prediction(NEGATIVE, p[best]);
        return new Prediction(label, p[best]);
    }

    /** 训练集准确率（仅作日志观测，不做早停）。 */
    public static double trainAccuracy(Model model, List<Sample> samples, double threshold) {
        if (model == null || samples == null || samples.isEmpty()) return 0;
        int hit = 0, total = 0;
        for (Sample s : samples) {
            if (s == null || s.vector() == null) continue;
            total++;
            if (predict(model, s.vector(), threshold).label().equals(s.label())) hit++;
        }
        return total == 0 ? 0 : hit / (double) total;
    }

    private static double[] logits(float[][] weights, float[] bias, float[] vector) {
        double[] out = new double[weights.length];
        for (int k = 0; k < weights.length; k++) {
            double sum = bias[k];
            float[] wk = weights[k];
            for (int i = 0; i < wk.length && i < vector.length; i++) sum += wk[i] * vector[i];
            out[k] = sum;
        }
        return out;
    }

    private static double[] softmax(double[] logits) {
        double max = Double.NEGATIVE_INFINITY;
        for (double v : logits) max = Math.max(max, v);
        double[] out = new double[logits.length];
        double sum = 0;
        for (int i = 0; i < logits.length; i++) {
            out[i] = Math.exp(logits[i] - max);
            sum += out[i];
        }
        for (int i = 0; i < out.length; i++) out[i] /= sum;
        return out;
    }
}
