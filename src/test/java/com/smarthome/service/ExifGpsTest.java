package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class ExifGpsTest {

    /** 合成带 GPS 的 JPEG：IFD0 含 GPSInfoIFD 指针(0x8825)，GPS IFD 含 latRef/lat/lonRef/lon。
     *  经纬度以十进制度传入，内部转度分秒 RATIONAL（秒精度 1/10000）。null GPS 表示不写 GPS IFD。 */
    static byte[] jpegWithGps(boolean le, String latRef, double lat, String lonRef, double lon) {
        boolean hasGps = latRef != null && lonRef != null;
        int ifd0Off = 8;
        int ifd0Count = hasGps ? 1 : 0;
        int gpsOff = ifd0Off + 2 + 12 * ifd0Count + 4;
        int gpsCount = hasGps ? 4 : 0;
        int dataOff = gpsOff + (hasGps ? 2 + 12 * gpsCount + 4 : 0);
        int tiffLen = dataOff + (hasGps ? 48 : 0);
        byte[] tiff = new byte[Math.max(tiffLen, 8)];

        tiff[0] = le ? (byte) 'I' : (byte) 'M';
        tiff[1] = tiff[0];
        put16(tiff, 2, 42, le);
        put32(tiff, 4, ifd0Off, le);

        int i = ifd0Off;
        put16(tiff, i, ifd0Count, le);
        i += 2;
        if (hasGps) {
            put16(tiff, i, 0x8825, le);
            put16(tiff, i + 2, 4, le);
            put32(tiff, i + 4, 1, le);
            put32(tiff, i + 8, gpsOff, le);
            i += 12;
        }
        put32(tiff, i, 0, le);

        if (hasGps) {
            int latData = dataOff;
            int lonData = dataOff + 24;
            int s = gpsOff;
            put16(tiff, s, gpsCount, le);
            s += 2;
            // tag1 latRef ASCII count2 内联
            s = refEntry(tiff, s, 1, latRef, le);
            // tag2 lat RATIONAL count3 → 偏移
            s = rationalPointer(tiff, s, 2, latData, le);
            // tag3 lonRef
            s = refEntry(tiff, s, 3, lonRef, le);
            // tag4 lon
            s = rationalPointer(tiff, s, 4, lonData, le);
            put32(tiff, s, 0, le);

            writeDms(tiff, latData, Math.abs(lat), le);
            writeDms(tiff, lonData, Math.abs(lon), le);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xE1);
        int segLen = 2 + 6 + tiff.length;
        out.write(segLen >> 8);
        out.write(segLen & 0xFF);
        out.writeBytes("Exif\0\0".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(tiff);
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    private static int refEntry(byte[] tiff, int at, int tag, String ref, boolean le) {
        put16(tiff, at, tag, le);
        put16(tiff, at + 2, 2, le);
        put32(tiff, at + 4, 2, le);
        tiff[at + 8] = (byte) ref.charAt(0);
        tiff[at + 9] = 0;
        return at + 12;
    }

    private static int rationalPointer(byte[] tiff, int at, int tag, int dataOff, boolean le) {
        put16(tiff, at, tag, le);
        put16(tiff, at + 2, 5, le);
        put32(tiff, at + 4, 3, le);
        put32(tiff, at + 8, dataOff, le);
        return at + 12;
    }

    private static void writeDms(byte[] tiff, int off, double decimal, boolean le) {
        int deg = (int) decimal;
        double minFull = (decimal - deg) * 60;
        int min = (int) minFull;
        double sec = (minFull - min) * 60;
        put32(tiff, off, deg, le);
        put32(tiff, off + 4, 1, le);
        put32(tiff, off + 8, min, le);
        put32(tiff, off + 12, 1, le);
        put32(tiff, off + 16, (int) Math.round(sec * 10000), le);
        put32(tiff, off + 20, 10000, le);
    }

    private static void put16(byte[] b, int off, int v, boolean le) {
        if (le) {
            b[off] = (byte) v;
            b[off + 1] = (byte) (v >> 8);
        } else {
            b[off] = (byte) (v >> 8);
            b[off + 1] = (byte) v;
        }
    }

    private static void put32(byte[] b, int off, int v, boolean le) {
        if (le) {
            b[off] = (byte) v;
            b[off + 1] = (byte) (v >> 8);
            b[off + 2] = (byte) (v >> 16);
            b[off + 3] = (byte) (v >> 24);
        } else {
            b[off] = (byte) (v >> 24);
            b[off + 1] = (byte) (v >> 16);
            b[off + 2] = (byte) (v >> 8);
            b[off + 3] = (byte) v;
        }
    }

    @Test
    void parsesNorthEastLittleEndian() {
        double[] gps = ExifGps.latLon(jpegWithGps(true, "N", 39.9042, "E", 116.4074));
        assertThat(gps).isNotNull();
        assertThat(gps[0]).isCloseTo(39.9042, org.assertj.core.data.Offset.offset(1e-4));
        assertThat(gps[1]).isCloseTo(116.4074, org.assertj.core.data.Offset.offset(1e-4));
    }

    @Test
    void parsesSouthWestBigEndianAsNegative() {
        double[] gps = ExifGps.latLon(jpegWithGps(false, "S", 33.8688, "W", 151.2093));
        assertThat(gps).isNotNull();
        assertThat(gps[0]).isCloseTo(-33.8688, org.assertj.core.data.Offset.offset(1e-4));
        assertThat(gps[1]).isCloseTo(-151.2093, org.assertj.core.data.Offset.offset(1e-4));
    }

    @Test
    void noGpsIfdReturnsNull() {
        assertThat(ExifGps.latLon(jpegWithGps(true, null, 0, null, 0))).isNull();
    }

    @Test
    void zeroFixIsRejected() {
        assertThat(ExifGps.latLon(jpegWithGps(true, "N", 0.0, "E", 0.0))).isNull();
    }

    @Test
    void nonJpegAndGarbageReturnNull() {
        assertThat(ExifGps.latLon(null)).isNull();
        assertThat(ExifGps.latLon(new byte[0])).isNull();
        assertThat(ExifGps.latLon("not a jpeg".getBytes(StandardCharsets.US_ASCII))).isNull();
        byte[] garbage = new byte[512];
        new java.util.Random(7).nextBytes(garbage);
        garbage[0] = (byte) 0xFF;
        garbage[1] = (byte) 0xD8;
        ExifGps.latLon(garbage); // 不抛异常即可
    }

    @Test
    void truncatedInputNeverThrows() {
        byte[] full = jpegWithGps(true, "N", 31.2304, "E", 121.4737);
        for (int cut = 0; cut < full.length; cut += 5) {
            byte[] truncated = new byte[cut];
            System.arraycopy(full, 0, truncated, 0, cut);
            ExifGps.latLon(truncated);
        }
    }
}