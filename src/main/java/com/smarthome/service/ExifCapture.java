package com.smarthome.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * JPEG EXIF 拍摄时间纯解析（只读文件头字节，零第三方依赖）。
 * 路径：JPEG APP1(Exif) → TIFF IFD0 → ExifSubIFD(0x8769) → DateTimeOriginal(0x9003)，
 * 回退 DateTimeDigitized(0x9004)、IFD0 DateTime(0x0132)。无 EXIF/无日期/越界一律返回 0，
 * 由调用方回退上传时间（mtime）。与 MediaClassifier 同属 tier2 异步探测，不进 list 热路径。
 */
public final class ExifCapture {

    public static final int SCAN_BYTES = 128 * 1024;

    private static final DateTimeFormatter EXIF_DATE =
            DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT);
    private static final int TAG_DATETIME = 0x0132;
    private static final int TAG_EXIF_IFD = 0x8769;
    private static final int TAG_DATETIME_ORIGINAL = 0x9003;
    private static final int TAG_DATETIME_DIGITIZED = 0x9004;

    private ExifCapture() {
    }

    /** @param head 文件前 SCAN_BYTES 字节；@return 拍摄时间 epoch millis，缺失/损坏返回 0 */
    public static long captureMillis(byte[] head) {
        if (head == null || head.length < 4) return 0;
        if ((head[0] & 0xFF) != 0xFF || (head[1] & 0xFF) != 0xD8) return 0; // 非 JPEG SOI
        int pos = 2;
        while (pos + 4 <= head.length) {
            if ((head[pos] & 0xFF) != 0xFF) return 0;
            int marker = head[pos + 1] & 0xFF;
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { pos += 2; continue; }
            if (marker == 0xDA || marker == 0xD9) return 0; // 到 SOS/EOI 仍未见 EXIF
            int len = u16(head, pos + 2, false);
            if (len < 2 || pos + 2 + len > head.length) return 0;
            int segStart = pos + 4;
            int segLen = len - 2;
            if (marker == 0xE1 && segLen >= 6 && isExifHeader(head, segStart)) {
                long hit = parseTiff(head, segStart + 6, segLen - 6);
                if (hit > 0) return hit;
            }
            pos += 2 + len;
        }
        return 0;
    }

    private static boolean isExifHeader(byte[] b, int off) {
        return off + 6 <= b.length && b[off] == 'E' && b[off + 1] == 'x' && b[off + 2] == 'i'
                && b[off + 3] == 'f' && b[off + 4] == 0 && b[off + 5] == 0;
    }

    private static long parseTiff(byte[] b, int tiff, int len) {
        if (tiff < 0 || len < 8 || tiff + len > b.length) return 0;
        boolean le;
        if (b[tiff] == 'I' && b[tiff + 1] == 'I') le = true;
        else if (b[tiff] == 'M' && b[tiff + 1] == 'M') le = false;
        else return 0;
        if (u16(b, tiff + 2, le) != 42) return 0;
        long ifd0 = u32(b, tiff + 4, le);
        if (ifd0 <= 0 || ifd0 >= len) return 0;
        int[] subIfd = {0};
        long base = dateInIfd(b, tiff, (int) ifd0, le, subIfd);
        if (subIfd[0] > 0 && subIfd[0] < len) {
            long sub = dateInIfd(b, tiff, subIfd[0], le, new int[1]);
            if (sub > 0) return sub;
        }
        return base;
    }

    /** 扫描一个 IFD：取优先级最高的日期标签，并回填 ExifSubIFD 偏移。 */
    private static long dateInIfd(byte[] b, int tiff, int ifd, boolean le, int[] subIfdOut) {
        int count = u16(b, tiff + ifd, le);
        if (count <= 0 || count > 4096) return 0;
        long best = 0;
        int bestPriority = 0;
        for (int i = 0; i < count; i++) {
            int entry = tiff + ifd + 2 + i * 12;
            if (entry + 12 > b.length) break;
            int tag = u16(b, entry, le);
            int type = u16(b, entry + 2, le);
            long n = u32(b, entry + 4, le);
            if (tag == TAG_EXIF_IFD && type == 4 && n == 1) {
                long off = u32(b, entry + 8, le);
                if (off > 0 && off < Integer.MAX_VALUE) subIfdOut[0] = (int) off;
                continue;
            }
            int priority = tag == TAG_DATETIME_ORIGINAL ? 3 : tag == TAG_DATETIME_DIGITIZED ? 2 : tag == TAG_DATETIME ? 1 : 0;
            if (priority == 0 || type != 2 || n <= 1 || n > 64) continue;
            int valueAt = n <= 4 ? entry + 8 : tiff + (int) u32(b, entry + 8, le);
            if (valueAt < 0 || valueAt + n > b.length) continue;
            long millis = parseDate(new String(b, valueAt, (int) n - 1, java.nio.charset.StandardCharsets.US_ASCII));
            if (millis > 0 && priority > bestPriority) { best = millis; bestPriority = priority; }
        }
        return best;
    }

    private static long parseDate(String text) {
        try {
            LocalDateTime dt = LocalDateTime.parse(text.trim(), EXIF_DATE);
            if (dt.getYear() < 1970 || dt.getYear() > 2100) return 0;
            return dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (RuntimeException ex) {
            return 0; // "0000:00:00 00:00:00" 等占位值按缺失处理
        }
    }

    private static int u16(byte[] b, int off, boolean le) {
        if (off < 0 || off + 2 > b.length) return -1;
        int a = b[off] & 0xFF, c = b[off + 1] & 0xFF;
        return le ? (c << 8) | a : (a << 8) | c;
    }

    private static long u32(byte[] b, int off, boolean le) {
        if (off < 0 || off + 4 > b.length) return -1;
        long a = b[off] & 0xFFL, c = b[off + 1] & 0xFFL, d = b[off + 2] & 0xFFL, e = b[off + 3] & 0xFFL;
        return le ? (e << 24) | (d << 16) | (c << 8) | a : (a << 24) | (c << 16) | (d << 8) | e;
    }
}