package com.smarthome.service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 媒体文件分类判定（纯静态，无 I/O）。
 * tier1 只依据文件名/扩展名/粗 kind 与实况配对结果判定；内容探测（全景比例、360 XMP）
 * 属 tier2，由 FileBrowserService.enrich 异步补充。单一归属：按优先级自上而下，命中即返回。
 * 优先级：live > pano360 > raw > (panorama=tier2) > gif > screenshot > video > audio > doc > image > other
 */
public final class MediaClassifier {

    public static final String LIVE = "live";
    public static final String PANO360 = "pano360";
    public static final String RAW = "raw";
    public static final String PANORAMA = "panorama";
    public static final String GIF = "gif";
    public static final String SCREENSHOT = "screenshot";
    public static final String VIDEO = "video";
    public static final String AUDIO = "audio";
    public static final String DOC = "doc";
    public static final String IMAGE = "image";
    public static final String OTHER = "other";

    private static final Set<String> RAW_EXTS = Set.of(
            ".dng", ".cr2", ".cr3", ".nef", ".arw", ".raf", ".rw2",
            ".orf", ".srw", ".pef", ".raw", ".rwl", ".iiq");
    private static final Set<String> PANO360_EXTS = Set.of(".insv", ".insp", ".360");
    private static final Set<String> DOC_EXTS = Set.of(
            ".pdf", ".txt", ".md", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".csv");
    private static final Pattern SCREENSHOT_NAME = Pattern.compile(
            "(?i)(screenshot|screen[ _-]?shot|screen[ _-]?capture|截屏|截图)");

    private MediaClassifier() {
    }

    /**
     * @param live      该文件是实况照片的静图部分（同目录存在同主名视频）
     * @param liveVideo 该文件是实况照片配对的视频部分（网格不单独展示、不计入 video）
     */
    public static String tier1(String name, String kind, boolean live, boolean liveVideo) {
        if (live || liveVideo) return LIVE;
        if (is360Ext(name)) return PANO360;
        if (isRaw(name)) return RAW;
        if (isGif(name)) return GIF;
        if ("image".equals(kind) && isScreenshot(name)) return SCREENSHOT;
        if ("video".equals(kind)) return VIDEO;
        if ("audio".equals(kind)) return AUDIO;
        if (isDoc(name)) return DOC;
        if ("image".equals(kind)) return IMAGE;
        return OTHER;
    }

    public static boolean isRaw(String name) {
        return RAW_EXTS.contains(extensionOf(name));
    }

    public static boolean is360Ext(String name) {
        return PANO360_EXTS.contains(extensionOf(name));
    }

    public static boolean isGif(String name) {
        return extensionOf(name).equals(".gif");
    }

    public static boolean isScreenshot(String name) {
        return name != null && SCREENSHOT_NAME.matcher(name).find();
    }

    public static boolean isDoc(String name) {
        return DOC_EXTS.contains(extensionOf(name));
    }

    /** 主名 = 去最后一个扩展名后小写，与前端 FilesPage.stemOf 口径一致（dot==0 的点前缀名不去点）。 */
    public static String stemOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
    }

    private static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        String ext = name.substring(dot).toLowerCase(Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,10}") ? ext : "";
    }
}
