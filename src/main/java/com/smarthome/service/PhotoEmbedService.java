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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * 语义相似嵌入：MobileCLIP2-S0 visual 编码器（ONNX，512 维，输入 256×256）。
 * 模型文件（visual.onnx + 同目录外置权重 visual.onnx.data）缺失时整体降级关闭，
 * dHash 近似重复分组照常工作；加载失败只记一次，不反复重试。
 * 预处理与 open_clip 配置一致：[0,1] 缩放（mean=0/std=1）、短边缩到 256 + 中心裁剪、双线性。
 * 输出 L2 归一化，余弦相似度即点积。推理单会话 synchronized，intra-op 2 线程（J3160 削峰）。
 */
@Service
public class PhotoEmbedService {

    private static final Logger log = LoggerFactory.getLogger(PhotoEmbedService.class);
    static final int INPUT = 256;
    static final int DIM = 512;

    private final Path modelPath;
    private OrtEnvironment env;
    private OrtSession session;
    private String inputName;
    private boolean loadFailed;

    public PhotoEmbedService(@Value("${album.embed-model:}") String model) {
        this.modelPath = model == null || model.isBlank() ? null : Path.of(model);
    }

    /** 模型文件在位且未发生不可恢复加载失败。会话本身懒加载（首次 embed 时）。 */
    public boolean enabled() {
        return modelPath != null && !loadFailed && Files.isRegularFile(modelPath);
    }

    /** @return L2 归一化的 512 维嵌入；未启用/解码为空/推理失败返回 null。 */
    public synchronized float[] embed(BufferedImage image) {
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
                log.info("语义相似模型已加载：{}", modelPath);
            }
        } catch (OrtException | RuntimeException ex) {
            loadFailed = true;
            log.warn("语义相似模型加载失败（降级为仅 dHash 分组）：{}", ex.getMessage());
            return null;
        }
        try {
            float[] data = preprocess(image);
            try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data),
                    new long[]{1, 3, INPUT, INPUT});
                 OrtSession.Result r = session.run(Map.of(inputName, t))) {
                float[] out = firstFloatArray(r.get(0).getValue());
                if (out == null || out.length != DIM) {
                    log.warn("语义模型输出维度异常：{}", out == null ? "null" : out.length);
                    return null;
                }
                double norm = 0;
                for (float v : out) norm += (double) v * v;
                norm = Math.sqrt(norm);
                if (norm < 1e-8) return null;
                for (int i = 0; i < out.length; i++) out[i] /= (float) norm;
                return out;
            }
        } catch (OrtException | RuntimeException ex) {
            log.warn("语义嵌入推理失败：{}", ex.getMessage());
            return null;
        }
    }

    /** 输出可能是 [1,512] 或带额外维，递归取第一个 float[]。 */
    private static float[] firstFloatArray(Object value) {
        if (value instanceof float[] f) return f;
        if (value instanceof Object[] arr && arr.length > 0) return firstFloatArray(arr[0]);
        return null;
    }

    /** 短边缩到 256（双线性）+ 中心裁剪 256×256，[0,1] NCHW。纯计算，可单测。 */
    static float[] preprocess(BufferedImage image) {
        int w = image.getWidth(), h = image.getHeight();
        double scale = INPUT / (double) Math.min(w, h);
        int rw = Math.max(INPUT, (int) Math.round(w * scale));
        int rh = Math.max(INPUT, (int) Math.round(h * scale));
        BufferedImage resized = new BufferedImage(rw, rh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, rw, rh, null);
        g.dispose();
        int x0 = (rw - INPUT) / 2, y0 = (rh - INPUT) / 2;
        int plane = INPUT * INPUT;
        float[] data = new float[3 * plane];
        for (int y = 0; y < INPUT; y++) {
            for (int x = 0; x < INPUT; x++) {
                int rgb = resized.getRGB(x0 + x, y0 + y);
                int idx = y * INPUT + x;
                data[idx] = ((rgb >> 16) & 0xFF) / 255f;
                data[plane + idx] = ((rgb >> 8) & 0xFF) / 255f;
                data[2 * plane + idx] = (rgb & 0xFF) / 255f;
            }
        }
        resized.flush();
        return data;
    }

    // ===== 向量 BLOB 编解码（小端 float32，跨语言可读：Python numpy frombuffer dtype='<f4'） =====

    public static byte[] toBytes(float[] v) {
        ByteBuffer buf = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        buf.asFloatBuffer().put(v);
        return buf.array();
    }

    public static float[] toFloats(byte[] bytes) {
        float[] v = new float[bytes.length / 4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(v);
        return v;
    }

    // ===== 余弦聚类与双聚类合并（纯计算，可单测） =====

    /**
     * 语义分组：向量须已 L2 归一化，点积 ≥ threshold 连成组（并查集），
     * 返回稠密组号（0 起）；null 向量（无嵌入）与孤立点记 -1。
     * O(n²·dim)：万张级夜间离线可接受（7500 张约 2800 万对，J3160 实测分钟级以内）。
     */
    static int[] group(float[][] vectors, double threshold) {
        int n = vectors == null ? 0 : vectors.length;
        int[] labels = new int[n];
        Arrays.fill(labels, -1);
        if (n < 2) return labels;
        int[] parent = new int[n];
        int[] size = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            size[i] = 1;
        }
        for (int i = 0; i < n; i++) {
            float[] a = vectors[i];
            if (a == null) continue;
            for (int j = i + 1; j < n; j++) {
                float[] b = vectors[j];
                if (b == null || find(parent, i) == find(parent, j)) continue;
                if (dot(a, b) >= threshold) union(parent, size, i, j);
            }
        }
        return denseLabels(parent, size, n);
    }

    /**
     * 合并两套分组（dHash 汉明 + 语义余弦）：任一体系同组即连通，
     * 传递闭包后重新编稠密组号；两套都孤立的点记 -1。
     */
    static int[] merge(int[] a, int[] b) {
        int n = a.length;
        int[] parent = new int[n];
        int[] size = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            size[i] = 1;
        }
        link(parent, size, a);
        link(parent, size, b);
        return denseLabels(parent, size, n);
    }

    private static void link(int[] parent, int[] size, int[] labels) {
        Map<Integer, Integer> firstOfLabel = new HashMap<>();
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] < 0) continue;
            Integer first = firstOfLabel.putIfAbsent(labels[i], i);
            if (first != null) union(parent, size, first, i);
        }
    }

    private static int[] denseLabels(int[] parent, int[] size, int n) {
        int[] labels = new int[n];
        Arrays.fill(labels, -1);
        Map<Integer, Integer> rootToLabel = new HashMap<>();
        int next = 0;
        for (int i = 0; i < n; i++) {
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

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += (double) a[i] * b[i];
        return sum;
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

    @PreDestroy
    public synchronized void close() {
        if (session != null) {
            try { session.close(); } catch (OrtException | RuntimeException ignored) { }
            session = null;
        }
    }
}