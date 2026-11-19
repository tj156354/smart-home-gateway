package com.smarthome.service;

import com.smarthome.model.User;
import com.smarthome.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FileBrowserServiceTest {

    @TempDir
    Path tempDir;

    private FileBrowserService service() {
        FileBrowserService service = new FileBrowserService(tempDir.toString(), false);
        service.prepareDirectories();
        return service;
    }

    /** 带用户库（TJ / Bob）的服务：启用私有文件夹过滤与访问控制。 */
    private FileBrowserService privateService() {
        UserRepository users = mock(UserRepository.class);
        User tj = new User();
        tj.setUsername("TJ");
        User bob = new User();
        bob.setUsername("Bob");
        when(users.findAll()).thenReturn(List.of(tj, bob));
        FileBrowserService service = new FileBrowserService(tempDir.toString(), false, users);
        service.prepareDirectories();
        return service;
    }

    private void loginAs(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, null));
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    private static boolean is403(Throwable ex) {
        return ex instanceof ResponseStatusException rse && rse.getStatusCode().value() == 403;
    }

    private List<String> zipTo(FileBrowserService service, String ticket) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(ticket, out);
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(out.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                names.add(entry.getName() + ":" + new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return names;
    }

    @Test
    void listAssignsCategoriesAndLivePairing() throws IOException {
        FileBrowserService service = service();
        Files.writeString(tempDir.resolve("IMG_0001.JPG"), "photo");
        Files.writeString(tempDir.resolve("IMG_0001.MOV"), "live-video");
        Files.writeString(tempDir.resolve("a.gif"), "gif");
        Files.writeString(tempDir.resolve("b.dng"), "raw");
        Files.writeString(tempDir.resolve("c.insv"), "360");
        Files.writeString(tempDir.resolve("Screenshot_2026.png"), "shot");
        Files.writeString(tempDir.resolve("normal.jpg"), "img");
        Files.writeString(tempDir.resolve("d.mp4"), "vid");
        Files.writeString(tempDir.resolve("e.mp3"), "aud");
        Files.writeString(tempDir.resolve("f.pdf"), "doc");
        Files.writeString(tempDir.resolve("g.xyz"), "other");

        Map<String, FileBrowserService.Entry> byName = service.list("").stream()
                .collect(Collectors.toMap(FileBrowserService.Entry::name, e -> e));

        assertThat(byName.get("IMG_0001.JPG").category()).isEqualTo("live");
        assertThat(byName.get("IMG_0001.JPG").live()).isTrue();
        assertThat(byName.get("IMG_0001.MOV").category()).isEqualTo("live");
        assertThat(byName.get("IMG_0001.MOV").liveVideo()).isTrue();
        assertThat(byName.get("a.gif").category()).isEqualTo("gif");
        assertThat(byName.get("b.dng").category()).isEqualTo("raw");
        assertThat(byName.get("c.insv").category()).isEqualTo("pano360");
        assertThat(byName.get("Screenshot_2026.png").category()).isEqualTo("screenshot");
        assertThat(byName.get("normal.jpg").category()).isEqualTo("image");
        assertThat(byName.get("d.mp4").category()).isEqualTo("video");
        assertThat(byName.get("e.mp3").category()).isEqualTo("audio");
        assertThat(byName.get("f.pdf").category()).isEqualTo("doc");
        assertThat(byName.get("g.xyz").category()).isEqualTo("other");
    }

    @Test
    void enrichDetectsPanoramaHeaderOnlyAndCaches() throws IOException {
        FileBrowserService service = service();
        writeJpeg(tempDir.resolve("pano.jpg"), 4000, 1000);
        writeJpeg(tempDir.resolve("vt.jpg"), 1000, 4000);
        writeJpeg(tempDir.resolve("normal.jpg"), 1000, 1000);

        FileBrowserService.EnrichView view = service.enrich("");

        Map<String, String> byPath = view.overrides().stream()
                .collect(Collectors.toMap(FileBrowserService.Override::path,
                        FileBrowserService.Override::category));
        assertThat(byPath).containsEntry("pano.jpg", "panorama")
                .containsEntry("vt.jpg", "panorama")
                .doesNotContainKey("normal.jpg");
        assertThat(view.scanned()).isEqualTo(3);

        // 二次调用全部命中缓存，不再探测
        FileBrowserService.EnrichView second = service.enrich("");
        assertThat(second.cached()).isEqualTo(3);
        assertThat(second.scanned()).isZero();
        assertThat(second.overrides()).hasSize(2);
    }

    @Test
    void enrichDetects360ByXmpMarkers() throws IOException {
        FileBrowserService service = service();
        // XMP 分支只搜字节标记，不要求文件是合法 JPEG
        Files.writeString(tempDir.resolve("gpano.jpg"),
                "junk<?xpacket begin=''><rdf:Description GPano:ProjectionType=\"equirectangular\"/>junk");
        writeJpeg(tempDir.resolve("plain.jpg"), 100, 100);

        FileBrowserService.EnrichView view = service.enrich("");

        assertThat(view.overrides()).anyMatch(o ->
                o.path().equals("gpano.jpg") && o.category().equals("pano360"));
        assertThat(view.overrides()).noneMatch(o -> o.path().equals("plain.jpg"));
    }

    @Test
    void enrichReportsExifCaptureTimesAndCachesThem() throws IOException {
        FileBrowserService service = service();
        Files.write(tempDir.resolve("exif.jpg"),
                ExifCaptureTest.jpegWithExif(true, null, "2026:08:15 14:30:05", null));
        writeJpeg(tempDir.resolve("noexif.jpg"), 100, 100);
        Files.writeString(tempDir.resolve("clip.mp4"), "video");

        FileBrowserService.EnrichView view = service.enrich("");

        assertThat(view.captures()).hasSize(1);
        assertThat(view.captures().get(0).path()).isEqualTo("exif.jpg");
        assertThat(view.captures().get(0).time())
                .isEqualTo(ExifCaptureTest.expectedMillis("2026:08:15 14:30:05"));

        // 二次调用拍摄时间同样命中缓存，结果不变
        assertThat(service.enrich("").captures()).isEqualTo(view.captures());
    }

    private void writeJpeg(Path target, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, "jpg", target.toFile());
        image.flush();
    }

    @Test
    void gifServesOriginalBytesForAnimationWhilePngStaysScaled() throws IOException {
        FileBrowserService service = service();
        // GIF 须保留全部帧：thumbnail/preview 直接回原文件，浏览器 <img> 原生播放动画
        Files.writeString(tempDir.resolve("anim.gif"), "GIF89a-fake-frames");
        Path gifThumb = service.thumbnail("anim.gif");
        Path gifPreview = service.preview("anim.gif");
        assertThat(gifThumb).isEqualTo(tempDir.resolve("anim.gif"));
        assertThat(gifPreview).isEqualTo(tempDir.resolve("anim.gif"));
        assertThat(service.contentTypeFor(gifThumb)).isEqualTo("image/gif");
        assertThat(service.contentTypeFor(gifPreview)).isEqualTo("image/gif");

        // 普通 PNG 仍走缩放静态缓存，Content-Type 随缓存文件扩展名而非写死
        BufferedImage img = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(img, "png", tempDir.resolve("pic.png").toFile());
        img.flush();
        Path pngThumb = service.thumbnail("pic.png");
        assertThat(pngThumb).isNotEqualTo(tempDir.resolve("pic.png"));
        assertThat(pngThumb.getFileName().toString()).endsWith(".png");
        assertThat(service.contentTypeFor(pngThumb)).isEqualTo("image/png");
    }

    @Test
    void uploadSplitsEmbeddedMotionPhotoVideoIntoPairedMp4() throws IOException {
        FileBrowserService service = service();
        String video = "ftyp-isom-MP4VIDEO-CONTENT";
        byte[] videoBytes = video.getBytes(StandardCharsets.UTF_8);
        String xmp = "<x:xmpmeta GCamera:MotionPhoto=\"1\"><Container:Directory>"
                + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>"
                + "<Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\""
                + videoBytes.length + "\" Item:Padding=\"0\"/>"
                + "</Container:Directory></x:xmpmeta>";
        byte[] xmpBytes = xmp.getBytes(StandardCharsets.ISO_8859_1);
        byte[] primary = new byte[xmpBytes.length + 64];
        System.arraycopy(xmpBytes, 0, primary, 0, xmpBytes.length);
        Path temp = tempDir.resolve(".upload-tmp");
        try (var out = Files.newOutputStream(temp)) {
            out.write(primary);
            out.write(videoBytes);
        }

        FileBrowserService.Entry entry = service.upload("", temp, "IMG_9.JPG", "rename");

        assertThat(entry).isNotNull();
        assertThat(tempDir.resolve("IMG_9.JPG")).exists();
        assertThat(tempDir.resolve("IMG_9.mp4")).exists();
        assertThat(Files.readString(tempDir.resolve("IMG_9.mp4"))).isEqualTo(video);
    }

    @Test
    void uploadPlainJpegDoesNotCreatePairedMp4() throws IOException {
        FileBrowserService service = service();
        Path temp = tempDir.resolve(".upload-tmp2");
        Files.writeString(temp, "plain jpeg bytes no motion markers");

        service.upload("", temp, "plain.jpg", "rename");

        assertThat(tempDir.resolve("plain.jpg")).exists();
        assertThat(tempDir.resolve("plain.mp4")).doesNotExist();
    }

    @Test
    void zipTicketPacksSelectedFilesInOrder() throws IOException {
        FileBrowserService service = service();
        Files.writeString(tempDir.resolve("IMG_1.JPG"), "photo");
        Files.writeString(tempDir.resolve("IMG_1.MOV"), "live-video");

        String ticket = service.issueZipTicket(List.of("IMG_1.JPG", "IMG_1.MOV"));

        assertThat(zipTo(service, ticket)).containsExactly("IMG_1.JPG:photo", "IMG_1.MOV:live-video");
    }

    @Test
    void zipTicketIsOneTimeUse() throws IOException {
        FileBrowserService service = service();
        Files.writeString(tempDir.resolve("a.txt"), "hello");
        String ticket = service.issueZipTicket(List.of("a.txt"));

        zipTo(service, ticket);

        assertThatThrownBy(() -> service.writeZip(ticket, new ByteArrayOutputStream()))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 403);
    }

    @Test
    void zipTicketDeduplicatesAndRenamesCollidingNames() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("album"));
        Files.writeString(tempDir.resolve("photo.txt"), "root-copy");
        Files.writeString(tempDir.resolve("album").resolve("photo.txt"), "album-copy");

        // 不同目录的同名文件打包进同一个 zip，后者自动追加序号避免覆盖
        String ticket = service.issueZipTicket(List.of("photo.txt", "photo.txt", "album/photo.txt"));

        assertThat(zipTo(service, ticket)).containsExactly("photo.txt:root-copy", "photo(1).txt:album-copy");
    }

    @Test
    void zipTicketRejectsTraversalAndMissingFiles() {
        FileBrowserService service = service();

        assertThatThrownBy(() -> service.issueZipTicket(List.of("../outside.txt")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.issueZipTicket(List.of("no-such.txt")))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 404);
        assertThatThrownBy(() -> service.issueZipTicket(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void privateFolderVisibleOnlyToOwnerAndAutoCreatedOnBrowse() throws IOException {
        FileBrowserService service = privateService();
        Path drive = tempDir.resolve("影音文件");
        Files.createDirectories(drive.resolve("照片"));
        Files.createDirectories(drive.resolve("Bob")); // 他人私有文件夹
        loginAs("TJ");

        List<String> names = service.list("影音文件").stream()
                .map(FileBrowserService.Entry::name).toList();

        assertThat(names).contains("照片", "TJ"); // 自己的私有文件夹首次浏览自动创建并可见
        assertThat(names).doesNotContain("Bob");   // 他人私有文件夹不可见
        assertThat(drive.resolve("TJ")).exists();
    }

    @Test
    void privateFolderOperationsBlockedForNonOwner() throws IOException {
        FileBrowserService service = privateService();
        Path drive = tempDir.resolve("影音文件");
        Files.createDirectories(drive.resolve("TJ"));
        Files.writeString(drive.resolve("TJ").resolve("secret.jpg"), "private");
        loginAs("Bob");

        assertThatThrownBy(() -> service.list("影音文件/TJ")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.thumbnail("影音文件/TJ/secret.jpg")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.preview("影音文件/TJ/secret.jpg")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.issueTicket("影音文件/TJ/secret.jpg")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.issueZipTicket(List.of("影音文件/TJ/secret.jpg"))).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.mkdir("影音文件/TJ", "sub")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.delete("影音文件/TJ/secret.jpg")).matches(FileBrowserServiceTest::is403);
    }

    @Test
    void ownerCanAccessOwnFolderButCannotImpersonateAnotherUser() throws IOException {
        FileBrowserService service = privateService();
        Path drive = tempDir.resolve("影音文件");
        Files.createDirectories(drive.resolve("TJ"));
        Files.writeString(drive.resolve("TJ").resolve("mine.jpg"), "owned");
        loginAs("TJ");

        assertThat(service.list("影音文件/TJ").stream().map(FileBrowserService.Entry::name))
                .contains("mine.jpg");
        assertThat(service.issueTicket("影音文件/TJ/mine.jpg")).isNotBlank();
        // 冒名新建他人私有文件夹被拒
        assertThatThrownBy(() -> service.mkdir("影音文件", "Bob")).matches(FileBrowserServiceTest::is403);
    }

    @Test
    void privateFolderOwnerMatchIsCaseInsensitive() throws IOException {
        FileBrowserService service = privateService();
        Path drive = tempDir.resolve("影音文件");
        Files.createDirectories(drive.resolve("tj")); // 小写目录名仍归属 TJ
        Files.writeString(drive.resolve("tj").resolve("a.jpg"), "x");
        loginAs("TJ");

        assertThat(service.list("影音文件").stream().map(FileBrowserService.Entry::name))
                .contains("tj");
        assertThat(service.list("影音文件/tj").stream().map(FileBrowserService.Entry::name))
                .contains("a.jpg");

        loginAs("Bob");
        assertThat(service.list("影音文件").stream().map(FileBrowserService.Entry::name))
                .doesNotContain("tj");
        assertThatThrownBy(() -> service.list("影音文件/tj")).matches(FileBrowserServiceTest::is403);
    }
}
