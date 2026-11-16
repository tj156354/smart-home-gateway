package com.smarthome.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 动态照片（安卓内嵌式 Motion Photo / 小米动态照片）：JPEG 尾部内嵌一段 MP4。
 * 解析头部 XMP 的 Container:Directory（Android Motion Photo 1.0，小米/三星/谷歌）
 * 或旧版 MicroVideoOffset，给出内嵌视频的 [start, length)。纯静态、只吃头部文本+文件大小，不做 I/O。
 * 目录项按文件顺序排列：Primary(无 Length) 在首，其余 Length+Padding 依次追加在文件尾部。
 */
public final class MotionPhoto {

    private static final Pattern ITEM = Pattern.compile("<Container:Item\\b[^>]*>");
    private static final Pattern ATTR = Pattern.compile("Item:(Mime|Semantic|Length|Padding)=\"([^\"]*)\"");
    private static final Pattern MICRO_OFFSET = Pattern.compile("MicroVideoOffset=\"(\\d+)\"");
    private static final Pattern MICRO_LENGTH = Pattern.compile("MicroVideoLength=\"(\\d+)\"");

    private MotionPhoto() {
    }

    /** 头部是否带动态照片标记（用于 gate，避免对普通 JPEG 做无谓扫描）。 */
    public static boolean looksLikeMotionPhoto(String head) {
        return head != null && (head.contains("MotionPhoto") || head.contains("MicroVideo"));
    }

    /** 返回 {start, length}；非动态照片或无法定位返回 null。head 为文件头部 ISO-8859-1 文本。 */
    public static long[] videoRange(String head, long fileSize) {
        if (head == null || fileSize <= 0) return null;
        long[] range = fromContainer(head, fileSize);
        return range != null ? range : fromMicroVideo(head, fileSize);
    }

    private static long[] fromContainer(String head, long fileSize) {
        int dirStart = head.indexOf("<Container:Directory>");
        if (dirStart < 0) return null;
        int dirEnd = head.indexOf("</Container:Directory>", dirStart);
        if (dirEnd < 0) return null;
        String dir = head.substring(dirStart, dirEnd);

        List<String[]> items = new ArrayList<>();
        Matcher m = ITEM.matcher(dir);
        while (m.find()) {
            String mime = "", semantic = "";
            long length = -1, padding = 0;
            Matcher a = ATTR.matcher(m.group());
            while (a.find()) {
                switch (a.group(1)) {
                    case "Mime" -> mime = a.group(2);
                    case "Semantic" -> semantic = a.group(2);
                    case "Length" -> length = parseLong(a.group(2), -1);
                    case "Padding" -> padding = parseLong(a.group(2), 0);
                    default -> { }
                }
            }
            items.add(new String[]{mime, semantic, Long.toString(length), Long.toString(padding)});
        }
        if (items.isEmpty()) return null;

        long secondary = 0;
        for (String[] it : items) {
            long len = Long.parseLong(it[2]);
            if (len >= 0) secondary += len + Long.parseLong(it[3]);
        }
        long primaryLen = fileSize - secondary;
        if (primaryLen <= 0) return null;

        long offset = 0;
        for (String[] it : items) {
            long len = Long.parseLong(it[2]);
            long pad = Long.parseLong(it[3]);
            long itemLen = len >= 0 ? len : primaryLen;
            boolean video = it[0].startsWith("video/") || "MotionPhoto".equals(it[1]);
            if (video) {
                if (offset > 0 && itemLen > 0 && offset + itemLen <= fileSize) {
                    return new long[]{offset, itemLen};
                }
                return null;
            }
            offset += itemLen + pad;
        }
        return null;
    }

    private static long[] fromMicroVideo(String head, long fileSize) {
        Matcher m = MICRO_OFFSET.matcher(head);
        if (!m.find()) return null;
        long fromEnd = parseLong(m.group(1), -1);
        if (fromEnd <= 0 || fromEnd >= fileSize) return null;
        long start = fileSize - fromEnd;
        long length = fromEnd;
        Matcher ml = MICRO_LENGTH.matcher(head);
        if (ml.find()) length = parseLong(ml.group(1), length);
        if (length > 0 && start + length <= fileSize) return new long[]{start, length};
        return null;
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}