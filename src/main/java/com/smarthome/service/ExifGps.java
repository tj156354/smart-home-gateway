package com.smarthome.service;

import java.nio.charset.StandardCharsets;

/**
 * JPEG EXIF GPS 纯解析（只读文件头字节，零第三方依赖，与 ExifCapture 同风格）。
 * 路径：JPEG APP1(Exif) → TIFF IFD0 → GPSInfoIFD(0x8825) →
 * LatitudeRef(1)/Latitude(2)/LongitudeRef(3)/Longitude(4)，度分秒 RATIONAL 转十进制度。
 * 无 GPS/越界/损坏一律返回 null，由调用方按「无地点」处理。属夜间索引离线计算，不进 list 热路径。
 */
public final class ExifGps {

    public static final int SCAN_BYTES = 128 * 1024;

    private static final int TAG_GPS_IFD = 0x8825;
    private static final int TAG_LAT_REF = 1;
    private static final int TAG_LAT = 2;
    private static final int TAG_LON_REF = 3;
    private static final int TAG_LON = 4;

    private ExifGps() {
    }

    /** @param head 文件前 SCAN_BYTES 字节；@return {纬度, 经度}（十进制度，南纬/西经为负），缺失返回 null */
    public static double[] latLon(byte[] head) {
        if (head == null || head.length < 4) return null;
        if ((head[0] & 0xFF) != 0xFF || (head[1] & 0xFF) != 0xD8) return null; // 非 JPEG SOI
        int pos = 2;
        while (pos + 4 <= head.length) {
            if ((head[pos] & 0xFF) != 0xFF) return null;
            int marker = head[pos + 1] & 0xFF;
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { pos += 2; continue; }
            if (marker == 0xDA || marker == 0xD9) return null; // 到 SOS/EOI 仍未见 EXIF
            int len = u16(head, pos + 2, false);
            if (len < 2 || pos + 2 + len > head.length) return null;
            int segStart = pos + 4;
            int segLen = len - 2;
            if (marker == 0xE1 && segLen >= 6 && isExifHeader(head, segStart)) {
                double[] hit = parseTiff(head, segStart + 6, segLen - 6);
                if (hit != null) return hit;
            }
            pos += 2 + len;
        }
        return null;
    }

    private static boolean isExifHeader(byte[] b, int off) {
        return off + 6 <= b.length && b[off] == 'E' && b[off + 1] == 'x' && b[off + 2] == 'i'
                && b[off + 3] == 'f' && b[off + 4] == 0 && b[off + 5] == 0;
    }

    private static double[] parseTiff(byte[] b, int tiff, int len) {
        if (tiff < 0 || len < 8 || tiff + len > b.length) return null;
        boolean le;
        if (b[tiff] == 'I' && b[tiff + 1] == 'I') le = true;
        else if (b[tiff] == 'M' && b[tiff + 1] == 'M') le = false;
        else return null;
        if (u16(b, tiff + 2, le) != 42) return null;
        long ifd0 = u32(b, tiff + 4, le);
        if (ifd0 <= 0 || ifd0 >= len) return null;
        long gpsIfd = gpsPointer(b, tiff, (int) ifd0, le, len);
        if (gpsIfd <= 0 || gpsIfd >= len) return null;
        return readGpsIfd(b, tiff, (int) gpsIfd, le, len);
    }

    /** 扫描 IFD0 取 GPSInfoIFD 指针（0x8825, LONG, count=1）。 */
    private static long gpsPointer(byte[] b, int tiff, int ifd, boolean le, int len) {
        int count = u16(b, tiff + ifd, le);
        if (count <= 0 || count > 4096) return 0;
        for (int i = 0; i < count; i++) {
            int entry = tiff + ifd + 2 + i * 12;
            if (entry + 12 > b.length) break;
            int tag = u16(b, entry, le);
            int type = u16(b, entry + 2, le);
            long n = u32(b, entry + 4, le);
            if (tag == TAG_GPS_IFD && type == 4 && n == 1) {
                long off = u32(b, entry + 8, le);
                if (off > 0 && off < len) return off;
            }
        }
        return 0;
    }

    private static double[] readGpsIfd(byte[] b, int tiff, int ifd, boolean le, int len) {
        int count = u16(b, tiff + ifd, le);
        if (count <= 0 || count > 4096) return null;
        String latRef = null, lonRef = null;
        double[] lat = null, lon = null;
        for (int i = 0; i < count; i++) {
            int entry = tiff + ifd + 2 + i * 12;
            if (entry + 12 > b.length) break;
            int tag = u16(b, entry, le);
            int type = u16(b, entry + 2, le);
            long n = u32(b, entry + 4, le);
            switch (tag) {
                case TAG_LAT_REF -> latRef = asciiRef(b, entry, type, n, tiff, le);
                case TAG_LON_REF -> lonRef = asciiRef(b, entry, type, n, tiff, le);
                case TAG_LAT -> lat = dms(b, entry, type, n, tiff, le, len);
                case TAG_LON -> lon = dms(b, entry, type, n, tiff, le, len);
                default -> { }
            }
        }
        if (lat == null || lon == null || latRef == null || lonRef == null) return null;
        double latitude = lat[0] + lat[1] / 60.0 + lat[2] / 3600.0;
        double longitude = lon[0] + lon[1] / 60.0 + lon[2] / 3600.0;
        if ("S".equalsIgnoreCase(latRef)) latitude = -latitude;
        if ("W".equalsIgnoreCase(lonRef)) longitude = -longitude;
        if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) return null;
        if (latitude == 0 && longitude == 0) return null; // 全零视为无效定位
        return new double[]{latitude, longitude};
    }

    /** GPS 经纬度参考方向：ASCII，count≤4 时内联在 value 字段，否则按偏移取。 */
    private static String asciiRef(byte[] b, int entry, int type, long n, int tiff, boolean le) {
        if (type != 2 || n < 1 || n > 4) return null;
        int at = entry + 8; // 内联（N\0 / S\0 / E\0 / W\0 均 ≤4 字节）
        if (at >= b.length) return null;
        String ref = new String(b, at, 1, StandardCharsets.US_ASCII).trim();
        return ref.isEmpty() ? null : ref;
    }

    /** 度分秒：RATIONAL(5) count=3，值在偏移处连续 3 个 8 字节有理数。返回 {度, 分, 秒}。 */
    private static double[] dms(byte[] b, int entry, int type, long n, int tiff, boolean le, int len) {
        if (type != 5 || n != 3) return null;
        long off = u32(b, entry + 8, le);
        if (off <= 0 || off + 24 > len || tiff + off + 24 > b.length) return null;
        int base = tiff + (int) off;
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            long num = u32(b, base + i * 8, le);
            long den = u32(b, base + i * 8 + 4, le);
            if (den == 0) return null;
            out[i] = (double) num / (double) den;
        }
        return out;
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