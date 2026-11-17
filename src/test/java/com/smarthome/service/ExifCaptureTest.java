package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class ExifCaptureTest {

    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT);

    static long expectedMillis(String date) {
        return LocalDateTime.parse(date, FMT).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * 合成带 EXIF 的 JPEG：SOI + APP1("Exif\0\0" + TIFF)。
     * ifd0Date → IFD0 DateTime(0x0132)；subOriginal/subDigitized → ExifSubIFD 的 0x9003/0x9004。
     * 传 null 表示不写该标签。包内可见，供 FileBrowserServiceTest 复用。
     */
    static byte[] jpegWithExif(boolean le, String ifd0Date, String subOriginal, String subDigitized) {
        int ifd0Count = (ifd0Date != null ? 1 : 0) + ((subOriginal != null || subDigitized != null) ? 1 : 0);
        int subCount = (subOriginal != null ? 1 : 0) + (subDigitized != null ? 1 : 0);
        int ifd0Off = 8;
        int subOff = ifd0Off + 2 + 12 * ifd0Count + 4;
        int dataOff = subOff + (subCount > 0 ? 2 + 12 * subCount + 4 : 0);
        int strings = (ifd0Date != null ? 20 : 0) + (subOriginal != null ? 20 : 0) + (subDigitized != null ? 20 : 0);
        byte[] tiff = new byte[dataOff + strings];

        tiff[0] = le ? (byte) 'I' : (byte) 'M';
        tiff[1] = tiff[0];
        put16(tiff, 2, 42, le);
        put32(tiff, 4, ifd0Off, le);

        int cursor = dataOff;
        int i = ifd0Off;
        put16(tiff, i, ifd0Count, le);
        i += 2;
        if (ifd0Date != null) {
            i = asciiEntry(tiff, i, 0x0132, ifd0Date, cursor, le);
            cursor += 20;
        }
        if (subCount > 0) {
            put16(tiff, i, 0x8769, le);
            put16(tiff, i + 2, 4, le);
            put32(tiff, i + 4, 1, le);
            put32(tiff, i + 8, subOff, le);
            i += 12;
        }
        put32(tiff, i, 0, le);

        if (subCount > 0) {
            int s = subOff;
            put16(tiff, s, subCount, le);
            s += 2;
            if (subOriginal != null) {
                s = asciiEntry(tiff, s, 0x9003, subOriginal, cursor, le);
                cursor += 20;
            }
            if (subDigitized != null) {
                s = asciiEntry(tiff, s, 0x9004, subDigitized, cursor, le);
                cursor += 20;
            }
            put32(tiff, s, 0, le);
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

    private static int asciiEntry(byte[] tiff, int at, int tag, String date, int valueOff, boolean le) {
        put16(tiff, at, tag, le);
        put16(tiff, at + 2, 2, le);
        put32(tiff, at + 4, 20, le);
        put32(tiff, at + 8, valueOff, le);
        byte[] text = (date + "\0").getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(text, 0, tiff, valueOff, text.length);
        return at + 12;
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
    void subIfdDateTimeOriginalWinsOverOtherDatesLittleEndian() {
        byte[] jpeg = jpegWithExif(true, "2020:01:01 00:00:00",
                "2026:08:15 14:30:05", "2021:02:02 00:00:00");
        assertThat(ExifCapture.captureMillis(jpeg)).isEqualTo(expectedMillis("2026:08:15 14:30:05"));
    }

    @Test
    void bigEndianTiffParsesSameWay() {
        byte[] jpeg = jpegWithExif(false, null, "2026:08:15 14:30:05", null);
        assertThat(ExifCapture.captureMillis(jpeg)).isEqualTo(expectedMillis("2026:08:15 14:30:05"));
    }

    @Test
    void digitizedUsedWhenOriginalMissing() {
        byte[] jpeg = jpegWithExif(true, "2020:01:01 00:00:00", null, "2025:12:31 23:59:59");
        assertThat(ExifCapture.captureMillis(jpeg)).isEqualTo(expectedMillis("2025:12:31 23:59:59"));
    }

    @Test
    void fallsBackToIfd0DateTimeWithoutSubIfd() {
        byte[] jpeg = jpegWithExif(true, "2024:05:06 07:08:09", null, null);
        assertThat(ExifCapture.captureMillis(jpeg)).isEqualTo(expectedMillis("2024:05:06 07:08:09"));
    }

    @Test
    void plainJpegWithoutExifReturnsZero() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xDB, 0x00, 0x04, 0x00, 0x00,
                (byte) 0xFF, (byte) 0xD9};
        assertThat(ExifCapture.captureMillis(jpeg)).isZero();
    }

    @Test
    void placeholderAndOutOfRangeDatesReturnZero() {
        assertThat(ExifCapture.captureMillis(jpegWithExif(true, "0000:00:00 00:00:00", null, null))).isZero();
        assertThat(ExifCapture.captureMillis(jpegWithExif(true, null, "1899:01:01 00:00:00", null))).isZero();
        assertThat(ExifCapture.captureMillis(jpegWithExif(true, null, "not-a-date", null))).isZero();
    }

    @Test
    void truncatedOrGarbageInputNeverThrows() {
        byte[] full = jpegWithExif(true, null, "2026:08:15 14:30:05", null);
        for (int cut = 0; cut < full.length; cut += 7) {
            byte[] truncated = new byte[cut];
            System.arraycopy(full, 0, truncated, 0, cut);
            ExifCapture.captureMillis(truncated);
        }
        assertThat(ExifCapture.captureMillis(null)).isZero();
        assertThat(ExifCapture.captureMillis(new byte[0])).isZero();
        assertThat(ExifCapture.captureMillis("random text".getBytes(StandardCharsets.US_ASCII))).isZero();
        byte[] garbage = new byte[256];
        new java.util.Random(42).nextBytes(garbage);
        garbage[0] = (byte) 0xFF;
        garbage[1] = (byte) 0xD8;
        ExifCapture.captureMillis(garbage);
    }
}