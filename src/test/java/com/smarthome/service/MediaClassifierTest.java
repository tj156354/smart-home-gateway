package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MediaClassifierTest {

    @Test
    void rawExtensionsClassifyAsRaw() {
        for (String name : List.of("a.dng", "b.cr2", "c.cr3", "d.nef", "e.arw", "f.raf", "g.rw2",
                "h.orf", "i.srw", "j.pef", "k.raw", "l.rwl", "m.iiq", "UPPER.DNG")) {
            assertThat(MediaClassifier.tier1(name, "other", false, false)).isEqualTo("raw");
        }
    }

    @Test
    void pano360ExtensionsClassifyAsPano360() {
        for (String name : List.of("VID_1.insv", "IMG_1.insp", "clip.360", "CLIP.360")) {
            assertThat(MediaClassifier.tier1(name, "other", false, false)).isEqualTo("pano360");
        }
    }

    @Test
    void gifClassifiesAsGif() {
        assertThat(MediaClassifier.tier1("a.gif", "image", false, false)).isEqualTo("gif");
        assertThat(MediaClassifier.tier1("A.GIF", "image", false, false)).isEqualTo("gif");
    }

    @Test
    void screenshotNamesClassifyAsScreenshot() {
        for (String name : List.of("Screenshot_2026-11-15.png", "screenshot.jpg", "Screen Shot 2026.png",
                "screen_shot.png", "screen-capture.png", "截屏2026-11-15 10.20.30.png", "微信截图_20261115.png")) {
            assertThat(MediaClassifier.tier1(name, "image", false, false)).isEqualTo("screenshot");
        }
    }

    @Test
    void screenshotRequiresImageKindAndOrdinaryNamesAreNotScreenshot() {
        // 视频/文档即使名字带 Screenshot 也不归截图
        assertThat(MediaClassifier.tier1("Screenshot_x.mp4", "video", false, false)).isEqualTo("video");
        assertThat(MediaClassifier.tier1("截图说明.txt", "other", false, false)).isEqualTo("doc");
        // 普通图片名不命中正则
        for (String name : List.of("IMG_0001.JPG", "photo.png", "IMG_20261115_120000.jpg")) {
            assertThat(MediaClassifier.isScreenshot(name)).isFalse();
            assertThat(MediaClassifier.tier1(name, "image", false, false)).isEqualTo("image");
        }
    }

    @Test
    void priorityLiveWinsOverRawAndGifWinsOverScreenshot() {
        // 同主名配对 + raw 扩展名 → live 优先
        assertThat(MediaClassifier.tier1("IMG_1.dng", "other", true, false)).isEqualTo("live");
        // 配对视频也归 live，不计入 video
        assertThat(MediaClassifier.tier1("IMG_1.MOV", "video", false, true)).isEqualTo("live");
        // .gif 命名 Screenshot_x.gif → gif 优先于 screenshot
        assertThat(MediaClassifier.tier1("Screenshot_x.gif", "image", false, false)).isEqualTo("gif");
        // raw 优先于 screenshot
        assertThat(MediaClassifier.tier1("Screenshot_1.dng", "other", false, false)).isEqualTo("raw");
    }

    @Test
    void kindBasedFallbacks() {
        assertThat(MediaClassifier.tier1("d.mp4", "video", false, false)).isEqualTo("video");
        assertThat(MediaClassifier.tier1("e.mp3", "audio", false, false)).isEqualTo("audio");
        assertThat(MediaClassifier.tier1("f.pdf", "pdf", false, false)).isEqualTo("doc");
        assertThat(MediaClassifier.tier1("notes.md", "other", false, false)).isEqualTo("doc");
        assertThat(MediaClassifier.tier1("data.csv", "other", false, false)).isEqualTo("doc");
        assertThat(MediaClassifier.tier1("normal.jpg", "image", false, false)).isEqualTo("image");
        assertThat(MediaClassifier.tier1("g.xyz", "other", false, false)).isEqualTo("other");
    }

    @Test
    void stemOfMatchesFrontendConvention() {
        assertThat(MediaClassifier.stemOf("IMG_0001.JPG")).isEqualTo("img_0001");
        assertThat(MediaClassifier.stemOf("noext")).isEqualTo("noext");
        assertThat(MediaClassifier.stemOf(".hidden")).isEqualTo(".hidden"); // dot==0 不去点
        assertThat(MediaClassifier.stemOf("trailing.")).isEqualTo("trailing");
        assertThat(MediaClassifier.stemOf("a.b.c.MOV")).isEqualTo("a.b.c");
        assertThat(MediaClassifier.stemOf(null)).isEmpty();
    }

    @Test
    void docExtensionHelpers() {
        for (String name : List.of("a.pdf", "b.txt", "c.doc", "d.docx", "e.xls", "f.xlsx",
                "g.ppt", "h.pptx", "i.csv", "j.md")) {
            assertThat(MediaClassifier.isDoc(name)).isTrue();
        }
        assertThat(MediaClassifier.isDoc("photo.jpg")).isFalse();
        assertThat(MediaClassifier.isDoc("noext")).isFalse();
    }
}
