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
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 人脸检测+识别：YuNet（OpenCV Zoo，MIT，640×640 BGR 原始像素）检测 5 关键点，
 * 相似变换对齐到 112×112 后 MobileFaceNet（w600k_mbf，insightface）出 512 维 L2 归一化嵌入。
 * 两模型任一缺失整体降级关闭；加载失败只记一次。推理单会话 synchronized，intra-op 2 线程。
 * YuNet 关键点顺序（图像左眼/右眼/鼻/左嘴角/右嘴角）与 ArcFace 对齐模板直接对应，无需交换。
 */
@Service
public class FaceService {

    private static final Logger log = LoggerFactory.getLogger(FaceService.class);
    static final int DET = 640;
    static final int REC = 112;
    static final int DIM = 512;
    private static final int[] STRIDES = {8, 16, 32};
    private static final float SCORE_THRESHOLD = 0.7f;
    private static final float NMS_IOU = 0.3f;
    private static final int MAX_FACES = 20;
    private static final int MIN_FACE_PX = 24;

    /** ArcFace 112×112 标准对齐模板（insightface face_align.arcface_dst）。 */
    static final double[][] ARC_DST = {
            {38.2946, 51.6963}, {73.5318, 51.5014}, {56.0252, 71.7366},
            {41.5493, 92.3655}, {70.7299, 92.2041}};

    /** 一张脸：bbox 为原图比例坐标（0..1），emb 为 L2 归一化 512 维。 */
    public record Face(double x, double y, double w, double h, float score, float[] emb) { }

    private final Path detPath;
    private final Path recPath;
    private OrtEnvironment env;
    private OrtSession detSession;
    private OrtSession recSession;
    private String detInput;
    private String recInput;
    private boolean loadFailed;

    public FaceService(@Value("${album.face-det-model:}") String det,
                       @Value("${album.face-rec-model:}") String rec) {
        this.detPath = det == null || det.isBlank() ? null : Path.of(det);
        this.recPath = rec == null || rec.isBlank() ? null : Path.of(rec);
    }

    public boolean enabled() {
        return detPath != null && recPath != null && !loadFailed
                && Files.isRegularFile(detPath) && Files.isRegularFile(recPath);
    }

    /** @return 检出的脸（含嵌入）；未启用/解码为空/推理失败返回空列表。 */
    public synchronized List<Face> detectAndEmbed(BufferedImage image) {
        if (!enabled() || image == null) return List.of();
        try {
            if (detSession == null) {
                env = OrtEnvironment.getEnvironment();
                try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
                    opts.setIntraOpNumThreads(2);
                    opts.setInterOpNumThreads(1);
                    detSession = env.createSession(detPath.toString(), opts);
                    recSession = env.createSession(recPath.toString(), opts);
                }
                detInput = detSession.getInputNames().iterator().next();
                recInput = recSession.getInputNames().iterator().next();
                log.info("人脸模型已加载：{} + {}", detPath, recPath);
            }
        } catch (OrtException | RuntimeException ex) {
            loadFailed = true;
            log.warn("人脸模型加载失败（降级关闭）：{}", ex.getMessage());
            return List.of();
        }
        try {
            List<float[]> raw = detect(image);
            if (raw.isEmpty()) return List.of();
            double sx = image.getWidth() / (double) DET, sy = image.getHeight() / (double) DET;
            List<Face> out = new ArrayList<>(raw.size());
            for (float[] f : raw) {
                // f = [x1,y1,w,h,score,kps×10]（640 空间）
                float[] kps = new float[10];
                for (int i = 0; i < 5; i++) {
                    kps[2 * i] = (float) (f[5 + 2 * i] * sx);
                    kps[2 * i + 1] = (float) (f[6 + 2 * i] * sy);
                }
                float[] emb = embed(image, kps);
                if (emb == null) continue;
                out.add(new Face(f[0] * sx / image.getWidth(), f[1] * sy / image.getHeight(),
                        f[2] * sx / image.getWidth(), f[3] * sy / image.getHeight(), f[4], emb));
            }
            return out;
        } catch (OrtException | RuntimeException ex) {
            log.warn("人脸推理失败：{}", ex.getMessage());
            return List.of();
        }
    }

    /** YuNet 前向 + 三尺度解码 + NMS。返回 [x1,y1,w,h,score,kps×10]（640 空间）。 */
    private List<float[]> detect(BufferedImage image) throws OrtException {
        BufferedImage resized = new BufferedImage(DET, DET, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, DET, DET, null);
        g.dispose();
        float[] data = new float[3 * DET * DET];
        int plane = DET * DET;
        for (int y = 0; y < DET; y++) {
            for (int x = 0; x < DET; x++) {
                int rgb = resized.getRGB(x, y);
                int idx = y * DET + x;
                data[idx] = rgb & 0xFF;
                data[plane + idx] = (rgb >> 8) & 0xFF;
                data[2 * plane + idx] = (rgb >> 16) & 0xFF;
            }
        }
        resized.flush();
        List<float[]> candidates = new ArrayList<>();
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), new long[]{1, 3, DET, DET});
             OrtSession.Result r = detSession.run(Map.of(detInput, t))) {
            for (int stride : STRIDES) {
                int cols = DET / stride, rows = DET / stride;
                float[] cls = flat(r.get("cls_" + stride).orElseThrow().getValue());
                float[] obj = flat(r.get("obj_" + stride).orElseThrow().getValue());
                float[] bbox = flat(r.get("bbox_" + stride).orElseThrow().getValue());
                float[] kps = flat(r.get("kps_" + stride).orElseThrow().getValue());
                for (int rr = 0; rr < rows; rr++) {
                    for (int cc = 0; cc < cols; cc++) {
                        int idx = rr * cols + cc;
                        float score = (float) Math.sqrt(clamp01(cls[idx]) * clamp01(obj[idx]));
                        if (score < SCORE_THRESHOLD) continue;
                        float cx = (cc + bbox[idx * 4]) * stride;
                        float cy = (rr + bbox[idx * 4 + 1]) * stride;
                        float w = (float) Math.exp(bbox[idx * 4 + 2]) * stride;
                        float h = (float) Math.exp(bbox[idx * 4 + 3]) * stride;
                        if (w < MIN_FACE_PX || h < MIN_FACE_PX) continue;
                        float[] f = new float[15];
                        f[0] = cx - w / 2;
                        f[1] = cy - h / 2;
                        f[2] = w;
                        f[3] = h;
                        f[4] = score;
                        for (int n = 0; n < 5; n++) {
                            f[5 + 2 * n] = (kps[idx * 10 + 2 * n] + cc) * stride;
                            f[6 + 2 * n] = (kps[idx * 10 + 2 * n + 1] + rr) * stride;
                        }
                        candidates.add(f);
                    }
                }
            }
        }
        return nms(candidates, NMS_IOU, MAX_FACES);
    }

    /** 5 关键点相似变换对齐 112×112 → MobileFaceNet 嵌入（RGB (v-127.5)/127.5）。 */
    private float[] embed(BufferedImage image, float[] kps) throws OrtException {
        double[][] src = new double[5][2];
        for (int i = 0; i < 5; i++) {
            src[i][0] = kps[2 * i];
            src[i][1] = kps[2 * i + 1];
        }
        double[] tf = similarity(src, ARC_DST);
        BufferedImage aligned = warp(image, tf, REC);
        float[] data = new float[3 * REC * REC];
        int plane = REC * REC;
        for (int y = 0; y < REC; y++) {
            for (int x = 0; x < REC; x++) {
                int rgb = aligned.getRGB(x, y);
                int idx = y * REC + x;
                data[idx] = (((rgb >> 16) & 0xFF) - 127.5f) / 127.5f;
                data[plane + idx] = (((rgb >> 8) & 0xFF) - 127.5f) / 127.5f;
                data[2 * plane + idx] = ((rgb & 0xFF) - 127.5f) / 127.5f;
            }
        }
        aligned.flush();
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), new long[]{1, 3, REC, REC});
             OrtSession.Result r = recSession.run(Map.of(recInput, t))) {
            float[] out = firstFloatArray(r.get(0).getValue());
            if (out == null || out.length != DIM) return null;
            double norm = 0;
            for (float v : out) norm += (double) v * v;
            norm = Math.sqrt(norm);
            if (norm < 1e-8) return null;
            for (int i = 0; i < out.length; i++) out[i] /= (float) norm;
            return out;
        }
    }

    // ===== 纯计算部分（可单测） =====

    static float clamp01(float v) {
        return Math.min(1f, Math.max(0f, v));
    }

    /** 按分数降序贪心 IoU 抑制。f=[x1,y1,w,h,score,…]。 */
    static List<float[]> nms(List<float[]> boxes, float iouThreshold, int topK) {
        List<float[]> sorted = new ArrayList<>(boxes);
        sorted.sort(Comparator.comparingDouble((float[] f) -> f[4]).reversed());
        List<float[]> keep = new ArrayList<>();
        for (float[] f : sorted) {
            boolean suppressed = false;
            for (float[] k : keep) {
                if (iou(f, k) > iouThreshold) { suppressed = true; break; }
            }
            if (!suppressed) {
                keep.add(f);
                if (keep.size() >= topK) break;
            }
        }
        return keep;
    }

    static double iou(float[] a, float[] b) {
        double ax2 = a[0] + a[2], ay2 = a[1] + a[3];
        double bx2 = b[0] + b[2], by2 = b[1] + b[3];
        double iw = Math.min(ax2, bx2) - Math.max(a[0], b[0]);
        double ih = Math.min(ay2, by2) - Math.max(a[1], b[1]);
        if (iw <= 0 || ih <= 0) return 0;
        double inter = iw * ih;
        return inter / (a[2] * a[3] + b[2] * b[3] - inter);
    }

    /**
     * 最小二乘相似变换（旋转+均匀缩放+平移，无翻转）：src→dst。
     * 返回 [a,b,tx,ty]，正向 q=(a·x−b·y+tx, b·x+a·y+ty)。
     */
    static double[] similarity(double[][] src, double[][] dst) {
        int n = src.length;
        double mx = 0, my = 0, vx = 0, vy = 0;
        for (int i = 0; i < n; i++) {
            mx += src[i][0]; my += src[i][1];
            vx += dst[i][0]; vy += dst[i][1];
        }
        mx /= n; my /= n; vx /= n; vy /= n;
        double var = 0, covA = 0, covB = 0;
        for (int i = 0; i < n; i++) {
            double px = src[i][0] - mx, py = src[i][1] - my;
            double qx = dst[i][0] - vx, qy = dst[i][1] - vy;
            var += px * px + py * py;
            covA += px * qx + py * qy;
            covB += px * qy - py * qx;
        }
        if (var < 1e-12) return new double[]{1, 0, vx - mx, vy - my};
        double a = covA / var, b = covB / var;
        return new double[]{a, b, vx - a * mx + b * my, vy - b * mx - a * my};
    }

    /** 逆向 warp：dst 像素经相似变换逆映射回 src 双线性采样，越界钳制边缘。 */
    static BufferedImage warp(BufferedImage src, double[] tf, int size) {
        double a = tf[0], b = tf[1], tx = tf[2], ty = tf[3];
        double s = a * a + b * b;
        if (s < 1e-12) s = 1e-12;
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        int w = src.getWidth(), h = src.getHeight();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                double dx = x - tx, dy = y - ty;
                double fx = (a * dx + b * dy) / s;
                double fy = (-b * dx + a * dy) / s;
                out.setRGB(x, y, bilinear(src, fx, fy, w, h));
            }
        }
        return out;
    }

    private static int bilinear(BufferedImage img, double fx, double fy, int w, int h) {
        double cx = Math.min(Math.max(fx, 0), w - 1.001);
        double cy = Math.min(Math.max(fy, 0), h - 1.001);
        int x0 = (int) cx, y0 = (int) cy;
        int x1 = Math.min(x0 + 1, w - 1), y1 = Math.min(y0 + 1, h - 1);
        double ax = cx - x0, ay = cy - y0;
        int c00 = img.getRGB(x0, y0), c10 = img.getRGB(x1, y0);
        int c01 = img.getRGB(x0, y1), c11 = img.getRGB(x1, y1);
        int r = blend(c00, c10, c01, c11, ax, ay, 16);
        int g = blend(c00, c10, c01, c11, ax, ay, 8);
        int bl = blend(c00, c10, c01, c11, ax, ay, 0);
        return (r << 16) | (g << 8) | bl;
    }

    private static int blend(int c00, int c10, int c01, int c11, double ax, double ay, int shift) {
        double v00 = (c00 >> shift) & 0xFF, v10 = (c10 >> shift) & 0xFF;
        double v01 = (c01 >> shift) & 0xFF, v11 = (c11 >> shift) & 0xFF;
        double top = v00 + (v10 - v00) * ax;
        double bot = v01 + (v11 - v01) * ax;
        return (int) Math.round(top + (bot - top) * ay);
    }

    private static float[] flat(Object value) {
        if (value instanceof float[] f) return f;
        if (value instanceof Object[] arr) {
            int total = 0;
            for (Object o : arr) total += flat(o).length;
            float[] out = new float[total];
            int p = 0;
            for (Object o : arr) {
                float[] f = flat(o);
                System.arraycopy(f, 0, out, p, f.length);
                p += f.length;
            }
            return out;
        }
        throw new IllegalStateException("unexpected output type " + value.getClass());
    }

    private static float[] firstFloatArray(Object value) {
        if (value instanceof float[] f) return f;
        if (value instanceof Object[] arr && arr.length > 0) return firstFloatArray(arr[0]);
        return null;
    }

    @PreDestroy
    public synchronized void close() {
        if (detSession != null) {
            try { detSession.close(); } catch (OrtException | RuntimeException ignored) { }
            detSession = null;
        }
        if (recSession != null) {
            try { recSession.close(); } catch (OrtException | RuntimeException ignored) { }
            recSession = null;
        }
    }
}