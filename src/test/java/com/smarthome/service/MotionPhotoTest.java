package com.smarthome.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MotionPhotoTest {

    // 真实小米 15 Pro 样本口径：fileSize=13401616，GainMap=1268322，video=4877562 → start=8524054
    private static final String XMP_CONTAINER =
            "<x:xmpmeta xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\" "
                    + "xmlns:Container=\"http://ns.google.com/photos/1.0/container/\" "
                    + "xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\" "
                    + "GCamera:MotionPhoto=\"1\" GCamera:MotionPhotoVersion=\"1\">"
                    + "<Container:Directory>"
                    + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>"
                    + "<Container:Item Item:Mime=\"image/jpeg\" Item:Length=\"1268322\" Item:Semantic=\"GainMap\"/>"
                    + "<Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" "
                    + "Item:Length=\"4877562\" Item:Padding=\"0\"/>"
                    + "</Container:Directory></x:xmpmeta>";

    @Test
    void containerDirectoryYieldsTrailingVideoRange() {
        long[] range = MotionPhoto.videoRange(XMP_CONTAINER, 13401616L);
        assertThat(range).containsExactly(8524054L, 4877562L);
    }

    @Test
    void containerWithoutGainMapStillLocatesVideo() {
        String xmp = "<Container:Directory>"
                + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>"
                + "<Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"500\"/>"
                + "</Container:Directory>";
        assertThat(MotionPhoto.videoRange(xmp, 1500L)).containsExactly(1000L, 500L);
    }

    @Test
    void legacyMicroVideoOffsetIsBytesFromEnd() {
        String xmp = "<x:xmpmeta GCamera:MicroVideo=\"1\" GCamera:MicroVideoOffset=\"500\"/>";
        assertThat(MotionPhoto.videoRange(xmp, 1500L)).containsExactly(1000L, 500L);
    }

    @Test
    void plainJpegHasNoVideoRange() {
        assertThat(MotionPhoto.videoRange("just a jpeg header no markers", 1000L)).isNull();
        assertThat(MotionPhoto.looksLikeMotionPhoto("just a jpeg header")).isFalse();
        assertThat(MotionPhoto.looksLikeMotionPhoto(XMP_CONTAINER)).isTrue();
    }

    @Test
    void inconsistentLengthsRejected() {
        // 视频 Length 超过文件大小 → 拒绝，避免越界读
        String xmp = "<Container:Directory>"
                + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>"
                + "<Container:Item Item:Mime=\"video/mp4\" Item:Length=\"99999\"/>"
                + "</Container:Directory>";
        assertThat(MotionPhoto.videoRange(xmp, 1000L)).isNull();
    }
}