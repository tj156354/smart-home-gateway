package com.smarthome.service;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * 场景分类：Places365-ResNet18 ONNX（365 类，输入 224×224，MIT 许可）。
 * 模型缺失或类别资源缺失时整体降级关闭，不影响索引主流程；加载失败只记一次。
 * 预处理与 LiteRT 源仓库一致：直接拉伸到 224×224（不保宽高比）、RGB /255 后
 * ImageNet 均值方差归一化、NCHW。输出 logits softmax 取 top-1。
 * 推理单会话 synchronized，intra-op 2 线程（J3160 削峰）。
 */
@Service
public class SceneClassifier {

    private static final Logger log = LoggerFactory.getLogger(SceneClassifier.class);
    static final int INPUT = 224;
    static final int CLASSES = 365;
    private static final float[] MEAN = {0.485f, 0.456f, 0.406f};
    private static final float[] STD = {0.229f, 0.224f, 0.225f};

    /** 场景结果：label 为规范英文键（含子类路径，如 church/indoor），zhLabel 为中文名。 */
    public record Scene(String label, String zhLabel, double score) { }

    private final Path modelPath;
    private final String[] labels;
    private final Map<String, String> zh;
    private OrtEnvironment env;
    private OrtSession session;
    private String inputName;
    private boolean loadFailed;

    public SceneClassifier(@Value("${album.scene-model:}") String model) {
        this.modelPath = model == null || model.isBlank() ? null : Path.of(model);
        this.labels = loadLabels();
        this.zh = loadZh();
        if (labels == null) log.warn("场景类别资源缺失，场景分类降级关闭");
    }

    public boolean enabled() {
        return modelPath != null && labels != null && !loadFailed && Files.isRegularFile(modelPath);
    }

    /** 规范英文键 → 中文名（无映射时回退英文键）。 */
    public String zhLabel(String label) {
        return zh.getOrDefault(label, label);
    }

    /** @return top-1 场景；未启用/解码为空/推理失败返回 null。 */
    public synchronized Scene classify(BufferedImage image) {
        if (!enabled() || image == null) return null;
        try {
            if (session == null) {
                env = OrtEnvironment.getEnvironment();
                try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
                    opts.setIntraOpNumThreads(2);
                    opts.setInterOpNumThreads(1);
                    session = env.createSession(modelPath.toString(), opts);
                }
                inputName = session.getInputNames().iterator().next();
                log.info("场景分类模型已加载：{}", modelPath);
            }
        } catch (OrtException | RuntimeException ex) {
            loadFailed = true;
            log.warn("场景分类模型加载失败（降级关闭）：{}", ex.getMessage());
            return null;
        }
        try {
            float[] data = preprocess(image);
            try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data),
                    new long[]{1, 3, INPUT, INPUT});
                 OrtSession.Result r = session.run(Map.of(inputName, t))) {
                float[] logits = firstFloatArray(r.get(0).getValue());
                if (logits == null || logits.length != CLASSES) {
                    log.warn("场景模型输出维度异常：{}", logits == null ? "null" : logits.length);
                    return null;
                }
                double[] probs = softmax(logits);
                int best = 0;
                for (int i = 1; i < probs.length; i++) if (probs[i] > probs[best]) best = i;
                String label = labels[best];
                return new Scene(label, zhLabel(label), probs[best]);
            }
        } catch (OrtException | RuntimeException ex) {
            log.warn("场景分类推理失败：{}", ex.getMessage());
            return null;
        }
    }

    private static float[] firstFloatArray(Object value) {
        if (value instanceof float[] f) return f;
        if (value instanceof Object[] arr && arr.length > 0) return firstFloatArray(arr[0]);
        return null;
    }

    /** 直接双线性拉伸 224×224，/255 后 ImageNet 归一化，NCHW。纯计算，可单测。 */
    static float[] preprocess(BufferedImage image) {
        BufferedImage resized = new BufferedImage(INPUT, INPUT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, INPUT, INPUT, null);
        g.dispose();
        int plane = INPUT * INPUT;
        float[] data = new float[3 * plane];
        for (int y = 0; y < INPUT; y++) {
            for (int x = 0; x < INPUT; x++) {
                int rgb = resized.getRGB(x, y);
                int idx = y * INPUT + x;
                data[idx] = (((rgb >> 16) & 0xFF) / 255f - MEAN[0]) / STD[0];
                data[plane + idx] = (((rgb >> 8) & 0xFF) / 255f - MEAN[1]) / STD[1];
                data[2 * plane + idx] = ((rgb & 0xFF) / 255f - MEAN[2]) / STD[2];
            }
        }
        resized.flush();
        return data;
    }

    /** 数值稳定 softmax（减最大值）。纯计算，可单测。 */
    static double[] softmax(float[] logits) {
        float max = Float.NEGATIVE_INFINITY;
        for (float v : logits) if (v > max) max = v;
        double[] out = new double[logits.length];
        double sum = 0;
        for (int i = 0; i < logits.length; i++) {
            out[i] = Math.exp(logits[i] - max);
            sum += out[i];
        }
        for (int i = 0; i < out.length; i++) out[i] /= sum;
        return out;
    }

    /** categories_places365.txt：`/a/airfield 0` → labels[0]="airfield"。 */
    private String[] loadLabels() {
        try (InputStream in = getClass().getResourceAsStream("/ml/categories_places365.txt")) {
            if (in == null) return null;
            String[] result = new String[CLASSES];
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                int sp = line.lastIndexOf(' ');
                if (sp < 0) continue;
                String path = line.substring(0, sp);
                int idx = Integer.parseInt(line.substring(sp + 1));
                if (path.length() <= 3 || idx < 0 || idx >= CLASSES) continue;
                result[idx] = path.substring(3);
            }
            for (String s : result) if (s == null) return null;
            return result;
        } catch (IOException | RuntimeException ex) {
            log.warn("场景类别资源读取失败：{}", ex.getMessage());
            return null;
        }
    }

    /** scenes_zh.txt：`airfield 机场跑道` 每行一条。 */
    private Map<String, String> loadZh() {
        Map<String, String> map = new HashMap<>();
        try (InputStream in = getClass().getResourceAsStream("/ml/scenes_zh.txt")) {
            if (in == null) return map;
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                int sp = line.indexOf(' ');
                if (sp <= 0) continue;
                map.put(line.substring(0, sp), line.substring(sp + 1).trim());
            }
        } catch (IOException ex) {
            log.warn("场景中文映射读取失败：{}", ex.getMessage());
        }
        return map;
    }

    @PreDestroy
    public synchronized void close() {
        if (session != null) {
            try { session.close(); } catch (OrtException | RuntimeException ignored) { }
            session = null;
        }
    }
}