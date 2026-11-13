package com.smarthome.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileBrowserServiceTest {

    @TempDir
    Path tempDir;

    private FileBrowserService service() {
        FileBrowserService service = new FileBrowserService(tempDir.toString(), false);
        service.prepareDirectories();
        return service;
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
}
