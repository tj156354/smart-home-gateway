package com.smarthome.service;

import com.smarthome.model.User;
import com.smarthome.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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
    void gifServesOriginalBytesForAnimationWhileImageThumbIsJpeg() throws IOException {
        FileBrowserService service = service();
        // GIF 须保留全部帧：thumbnail/preview 直接回原文件，浏览器 <img> 原生播放动画
        Files.writeString(tempDir.resolve("anim.gif"), "GIF89a-fake-frames");
        Path gifThumb = service.thumbnail("anim.gif");
        Path gifPreview = service.preview("anim.gif");
        assertThat(gifThumb).isEqualTo(tempDir.resolve("anim.gif"));
        assertThat(gifPreview).isEqualTo(tempDir.resolve("anim.gif"));
        assertThat(service.contentTypeFor(gifThumb)).isEqualTo("image/gif");
        assertThat(service.contentTypeFor(gifPreview)).isEqualTo("image/gif");

        // 普通图片缩略图统一缩放为 JPEG 缓存（较旧 PNG 省空间），Content-Type 随缓存扩展名
        BufferedImage img = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(img, "png", tempDir.resolve("pic.png").toFile());
        img.flush();
        Path pngThumb = service.thumbnail("pic.png");
        assertThat(pngThumb).isNotEqualTo(tempDir.resolve("pic.png"));
        assertThat(pngThumb.getFileName().toString()).endsWith(".jpg");
        assertThat(service.contentTypeFor(pngThumb)).isEqualTo("image/jpeg");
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

    // ===== 显示别名 =====

    @Test
    void aliasShowsInListAndPersistsAcrossRestart() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("影音文件"));
        service.setAlias("影音文件", "家庭影音");

        FileBrowserService.Entry entry = service.list("").stream()
                .filter(e -> e.path().equals("影音文件")).findFirst().orElseThrow();
        assertThat(entry.name()).isEqualTo("影音文件"); // 真实名不变（配对/分类/下载依赖它）
        assertThat(entry.alias()).isEqualTo("家庭影音");

        // 重启（新实例重新加载 .aliases.json）后别名仍在
        FileBrowserService reloaded = new FileBrowserService(tempDir.toString(), false);
        reloaded.prepareDirectories();
        assertThat(reloaded.list("").stream()
                .filter(e -> e.path().equals("影音文件")).findFirst().orElseThrow().alias())
                .isEqualTo("家庭影音");

        // 置空即清除，恢复显示真实名称
        service.setAlias("影音文件", "  ");
        assertThat(service.list("").stream()
                .filter(e -> e.path().equals("影音文件")).findFirst().orElseThrow().alias()).isNull();
    }

    @Test
    void aliasOnOthersPrivateFolderRejected() throws IOException {
        FileBrowserService service = privateService();
        Files.createDirectories(tempDir.resolve("影音文件").resolve("TJ"));
        loginAs("Bob");
        assertThatThrownBy(() -> service.setAlias("影音文件/TJ", "伪装"))
                .matches(FileBrowserServiceTest::is403);
    }

    // ===== 移动 =====

    @Test
    void moveFileBetweenFoldersCarriesAlias() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive/src"));
        Files.createDirectories(tempDir.resolve("drive/dst"));
        Files.writeString(tempDir.resolve("drive/src/a.txt"), "hello");
        service.setAlias("drive/src/a.txt", "别名A");

        List<FileBrowserService.Entry> moved = service.move(List.of("drive/src/a.txt"), "drive/dst");

        assertThat(moved).hasSize(1);
        assertThat(moved.get(0).path()).isEqualTo("drive/dst/a.txt");
        assertThat(moved.get(0).alias()).isEqualTo("别名A");
        assertThat(tempDir.resolve("drive/src/a.txt")).doesNotExist();
        assertThat(Files.readString(tempDir.resolve("drive/dst/a.txt"))).isEqualTo("hello");
        assertThat(service.list("drive/dst").get(0).alias()).isEqualTo("别名A");
    }

    @Test
    void moveFolderRemapsDescendantAliases() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive/src/sub"));
        Files.createDirectories(tempDir.resolve("drive/dst"));
        Files.writeString(tempDir.resolve("drive/src/sub/a.txt"), "x");
        service.setAlias("drive/src", "源目录");
        service.setAlias("drive/src/sub/a.txt", "深层别名");

        service.move(List.of("drive/src"), "drive/dst");

        assertThat(tempDir.resolve("drive/dst/src/sub/a.txt")).exists();
        assertThat(tempDir.resolve("drive/src")).doesNotExist();
        assertThat(service.list("drive/dst").get(0).alias()).isEqualTo("源目录");
        assertThat(service.list("drive/dst/src/sub").get(0).alias()).isEqualTo("深层别名");
        // 旧路径的别名键已迁走：原地重建同名目录不再继承旧别名
        Files.createDirectories(tempDir.resolve("drive/src"));
        assertThat(service.list("drive").stream()
                .filter(e -> e.path().equals("drive/src")).findFirst().orElseThrow().alias()).isNull();
    }

    @Test
    void moveRejectsIntoSelfDescendantAndCollision() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive/src/sub"));
        Files.createDirectories(tempDir.resolve("drive/dst"));
        Files.writeString(tempDir.resolve("drive/src/a.txt"), "x");
        Files.writeString(tempDir.resolve("drive/dst/a.txt"), "occupied");

        assertThatThrownBy(() -> service.move(List.of("drive/src"), "drive/src/sub"))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 400);
        assertThatThrownBy(() -> service.move(List.of("drive/src/a.txt"), "drive/dst"))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 409);
        assertThat(tempDir.resolve("drive/src/a.txt")).exists(); // 预校验失败不动源文件
        // 已在目标目录的项跳过，不报错
        assertThat(service.move(List.of("drive/dst/a.txt"), "drive/dst")).isEmpty();
    }

    @Test
    void moveBlockedForOthersPrivateFolder() throws IOException {
        FileBrowserService service = privateService();
        Path drive = tempDir.resolve("影音文件");
        Files.createDirectories(drive.resolve("TJ"));
        Files.createDirectories(drive.resolve("照片"));
        Files.writeString(drive.resolve("TJ").resolve("secret.jpg"), "private");
        loginAs("Bob");

        assertThatThrownBy(() -> service.move(List.of("影音文件/TJ/secret.jpg"), "影音文件/照片"))
                .matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.move(List.of("影音文件/照片"), "影音文件/TJ"))
                .matches(FileBrowserServiceTest::is403);
    }

    // ===== 删除入回收站 / 恢复 / 彻底删除 =====

    @Test
    void deleteMovesToTrashAndRestorePutsBack() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive"));
        Files.writeString(tempDir.resolve("drive/a.txt"), "hello");
        loginAs("TJ");

        service.delete("drive/a.txt");

        assertThat(tempDir.resolve("drive/a.txt")).doesNotExist();
        // .trash 点前缀自动隐藏（登录用户浏览时自动创建的私有文件夹仍可见）
        assertThat(service.list("drive").stream().map(FileBrowserService.Entry::name))
                .doesNotContain("a.txt", ".trash");
        List<FileBrowserService.TrashItem> items = service.trash();
        assertThat(items).hasSize(1);
        FileBrowserService.TrashItem item = items.get(0);
        assertThat(item.name()).isEqualTo("a.txt");
        assertThat(item.originalPath()).isEqualTo("drive/a.txt");
        assertThat(item.deletedBy()).isEqualTo("TJ");
        assertThat(item.dir()).isFalse();
        assertThat(item.size()).isEqualTo(5);

        service.restoreTrash(item.id());

        assertThat(Files.readString(tempDir.resolve("drive/a.txt"))).isEqualTo("hello");
        assertThat(service.trash()).isEmpty();
    }

    @Test
    void deleteFolderKeepsTreeIntactForRestore() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive/album/sub"));
        Files.writeString(tempDir.resolve("drive/album/a.jpg"), "12345");
        Files.writeString(tempDir.resolve("drive/album/sub/b.jpg"), "123");

        service.delete("drive/album");

        List<FileBrowserService.TrashItem> items = service.trash();
        assertThat(items).hasSize(1);
        assertThat(items.get(0).dir()).isTrue();
        assertThat(items.get(0).size()).isEqualTo(8);

        service.restoreTrash(items.get(0).id());

        assertThat(Files.readString(tempDir.resolve("drive/album/a.jpg"))).isEqualTo("12345");
        assertThat(Files.readString(tempDir.resolve("drive/album/sub/b.jpg"))).isEqualTo("123");
    }

    @Test
    void restoreCollisionReports409AndKeepsItem() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive"));
        Files.writeString(tempDir.resolve("drive/a.txt"), "old");
        service.delete("drive/a.txt");
        Files.writeString(tempDir.resolve("drive/a.txt"), "new");

        String id = service.trash().get(0).id();
        assertThatThrownBy(() -> service.restoreTrash(id))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 409);
        assertThat(service.trash()).hasSize(1);
        assertThat(Files.readString(tempDir.resolve("drive/a.txt"))).isEqualTo("new");
    }

    @Test
    void purgeAndEmptyTrashRemovePermanently() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive"));
        Files.writeString(tempDir.resolve("drive/a.txt"), "x");
        Files.writeString(tempDir.resolve("drive/b.txt"), "y");
        service.delete("drive/a.txt");
        service.delete("drive/b.txt");
        assertThat(service.trash()).hasSize(2);

        service.purgeTrash(service.trash().get(0).id());
        assertThat(service.trash()).hasSize(1);
        assertThat(service.emptyTrash()).isEqualTo(1);
        assertThat(service.trash()).isEmpty();
        // 开发模式（requireMount=false）回收站统一落在根 .trash；生产模式则各盘各自 .trash
        assertThat(tempDir.resolve(".trash")).exists();
        try (var buckets = Files.list(tempDir.resolve(".trash"))) {
            assertThat(buckets.count()).isZero();
        }
    }

    @Test
    void trashHidesOthersPrivateItemsAndBlocksRestore() throws IOException {
        FileBrowserService service = privateService();
        Path drive = tempDir.resolve("影音文件");
        Files.createDirectories(drive.resolve("TJ"));
        Files.createDirectories(drive.resolve("Bob"));
        Files.writeString(drive.resolve("TJ").resolve("tj.jpg"), "tj");
        Files.writeString(drive.resolve("Bob").resolve("bob.jpg"), "bob");

        loginAs("Bob");
        service.delete("影音文件/Bob/bob.jpg");
        String bobItemId = service.trash().get(0).id();
        assertThat(service.trash()).hasSize(1);

        loginAs("TJ");
        service.delete("影音文件/TJ/tj.jpg");
        List<FileBrowserService.TrashItem> tjView = service.trash();
        assertThat(tjView).hasSize(1); // 只看见自己的
        assertThat(tjView.get(0).name()).isEqualTo("tj.jpg");
        assertThatThrownBy(() -> service.restoreTrash(bobItemId)).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.purgeTrash(bobItemId)).matches(FileBrowserServiceTest::is403);
    }

    @Test
    void overwriteUploadSendsOldFileToTrashInsteadOfDestroyingIt() throws IOException {
        FileBrowserService service = service();
        Files.writeString(tempDir.resolve("a.jpg"), "old");
        Path temp = tempDir.resolve(".upload-overwrite");
        Files.writeString(temp, "new");

        service.upload("", temp, "a.jpg", "overwrite");

        assertThat(Files.readString(tempDir.resolve("a.jpg"))).isEqualTo("new");
        List<FileBrowserService.TrashItem> trash = service.trash();
        assertThat(trash).hasSize(1);
        assertThat(trash.get(0).name()).isEqualTo("a.jpg");
        assertThat(trash.get(0).originalPath()).isEqualTo("a.jpg");
        assertThat(Files.readString(tempDir.resolve(trash.get(0).id()).resolve("data/a.jpg"))).isEqualTo("old");
    }

    @Test
    void overwriteUploadNeverReplacesSameNamedDirectory() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("照片"));
        Files.writeString(tempDir.resolve("照片/keep.jpg"), "x");
        Path temp = tempDir.resolve(".upload-dir-clash");
        Files.writeString(temp, "new");

        FileBrowserService.Entry entry = service.upload("", temp, "照片", "overwrite");

        assertThat(Files.isDirectory(tempDir.resolve("照片"))).isTrue();
        assertThat(tempDir.resolve("照片/keep.jpg")).exists();
        assertThat(entry.name()).isNotEqualTo("照片");
        assertThat(service.trash()).isEmpty();
    }

    @Test
    void deleteRejectsRootSystemPathsAndMissing() throws IOException {
        FileBrowserService service = service();
        Files.createDirectories(tempDir.resolve("drive"));

        assertThatThrownBy(() -> service.delete("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.delete("drive/.trash/whatever"))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 400);
        assertThatThrownBy(() -> service.delete("drive/no-such.txt"))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 404);
        assertThatThrownBy(() -> service.restoreTrash("drive/a.txt"))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 403);
    }

    /** 备用盘（真实盘名 TJ）设为管理员专属：非管理员看不到也进不去。 */
    private FileBrowserService adminOnlyService() {
        FileBrowserService service = new FileBrowserService(tempDir.toString(), false, "TJ");
        service.prepareDirectories();
        return service;
    }

    private void loginAs(String username, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                username, null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @Test
    void adminOnlyDriveInvisibleAndInaccessibleToMember() throws IOException {
        FileBrowserService service = adminOnlyService();
        Files.createDirectories(tempDir.resolve("影音文件"));
        Files.createDirectories(tempDir.resolve("TJ"));
        Files.writeString(tempDir.resolve("TJ/secret.jpg"), "x");

        loginAs("member", "MEMBER");
        assertThat(service.list("")).extracting(FileBrowserService.Entry::name).containsExactly("影音文件");
        assertThatThrownBy(() -> service.list("TJ")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.list("TJ/")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.issueTicket("TJ/secret.jpg")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.thumbnail("TJ/secret.jpg")).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.upload("TJ", tempDir.resolve("TJ/secret.jpg"), "a.jpg", "rename"))
                .matches(FileBrowserServiceTest::is403);
        assertThat(service.accessFilter().test("TJ/secret.jpg")).isFalse();
        assertThat(service.accessFilter().test("影音文件/a.jpg")).isTrue();

        loginAs("tj", "MASTER");
        assertThat(service.list("")).extracting(FileBrowserService.Entry::name)
                .containsExactlyInAnyOrder("影音文件", "TJ");
        assertThat(service.list("TJ")).extracting(FileBrowserService.Entry::name).contains("secret.jpg");
        assertThat(service.accessFilter().test("TJ/secret.jpg")).isTrue();

        loginAs("admin", "ADMIN");
        assertThat(service.list("")).hasSize(2);
    }

    @Test
    void adminOnlyDriveTrashHiddenFromMemberAndRestoreBlocked() throws IOException {
        FileBrowserService service = adminOnlyService();
        Files.createDirectories(tempDir.resolve("影音文件"));
        Files.createDirectories(tempDir.resolve("TJ"));
        Files.writeString(tempDir.resolve("TJ/secret.jpg"), "x");
        Files.writeString(tempDir.resolve("影音文件/open.jpg"), "y");

        loginAs("tj", "MASTER");
        service.delete("TJ/secret.jpg");
        service.delete("影音文件/open.jpg");
        assertThat(service.trash()).hasSize(2);
        String hiddenId = service.trash().stream()
                .filter(t -> t.originalPath().startsWith("TJ/")).findFirst().orElseThrow().id();

        loginAs("member", "MEMBER");
        assertThat(service.trash()).extracting(FileBrowserService.TrashItem::name).containsExactly("open.jpg");
        assertThatThrownBy(() -> service.restoreTrash(hiddenId)).matches(FileBrowserServiceTest::is403);
        assertThatThrownBy(() -> service.purgeTrash(hiddenId)).matches(FileBrowserServiceTest::is403);
        assertThat(service.emptyTrash()).isEqualTo(1); // 只清掉看得见的那条
        assertThat(Files.exists(tempDir.resolve("TJ/secret.jpg"))).isFalse();
    }
}
