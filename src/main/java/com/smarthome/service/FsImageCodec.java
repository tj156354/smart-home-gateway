package com.smarthome.service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Iterator;

/** 图像解码/缩放/编码：缩略图、预览与夜间索引器（dHash、语义向量、人脸）共用，不含任何路径鉴权。 */
final class FsImageCodec {

    private FsImageCodec() {}

    /** 解码并缩放到 max 边长（2 的幂次抽样避免整张大图解码占内存）；不可解析返回 null。 */
    static BufferedImage decodeScaled(Path source, int max) throws IOException {
        try (ImageInputStream iis = ImageIO.createImageInputStream(source.toFile())) {
            if (iis == null) return null;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int srcW = reader.getWidth(0);
                int srcH = reader.getHeight(0);
                int sub = 1;
                while (sub * 2 <= 8 && Math.max(srcW, srcH) / (sub * 2) >= max) sub *= 2;
                ImageReadParam param = reader.getDefaultReadParam();
                if (sub > 1) param.setSourceSubsampling(sub, sub, 0, 0);
                BufferedImage decoded = reader.read(0, param);
                if (decoded == null) return null;
                double scale = Math.min(1.0, max / (double) Math.max(decoded.getWidth(), decoded.getHeight()));
                int width = Math.max(1, (int) (decoded.getWidth() * scale));
                int height = Math.max(1, (int) (decoded.getHeight() * scale));
                BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = scaled.createGraphics();
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(decoded, 0, 0, width, height, null);
                graphics.dispose();
                decoded.flush();
                return scaled;
            } finally {
                reader.dispose();
            }
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 显式质量 JPEG 编码（ImageIO.write 默认质量不可控），q∈(0,1]。 */
    static void writeJpeg(BufferedImage image, File out, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("无 JPEG 编码器");
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0.05f, Math.min(1f, quality)));
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }
}
