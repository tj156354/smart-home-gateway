package com.smarthome.controller;

import com.smarthome.model.SharedFile;
import com.smarthome.model.SharedFolder;
import com.smarthome.service.AuditService;
import com.smarthome.service.FamilySpaceService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/files")
public class FamilySpaceController {
    private final FamilySpaceService space;
    private final AuditService audit;

    public FamilySpaceController(FamilySpaceService space, AuditService audit) {
        this.space = space;
        this.audit = audit;
    }

    @GetMapping("/status")
    public FamilySpaceService.StatusView status() {
        return space.status();
    }

    @GetMapping("/folders")
    public List<SharedFolder> folders() {
        return space.listFolders();
    }

    @PostMapping("/folders")
    public SharedFolder createFolder(@RequestBody Map<String, String> body, Authentication authentication) {
        SharedFolder folder = space.createFolder(body.get("name"), authentication.getName());
        audit.record(authentication.getName(), "FAMILY_FOLDER", folder.getName(), "create", true);
        return folder;
    }

    // 不提供删除端点：APP/网页端禁止任何删除操作

    @GetMapping("/folders/{id}/files")
    public List<SharedFile> files(@PathVariable Long id) {
        return space.listFiles(id);
    }

    @PostMapping("/folders/{id}/upload")
    public SharedFile upload(@PathVariable Long id, @RequestParam("file") MultipartFile file,
                             Authentication authentication) {
        if (file.isEmpty()) throw new IllegalArgumentException("上传文件为空");
        Path temp = space.tempDir().resolve(UUID.randomUUID() + ".part");
        try {
            Files.createDirectories(space.tempDir());
            file.transferTo(temp);
            SharedFile stored = space.store(id, file.getOriginalFilename(), file.getContentType(),
                    temp, file.getSize(), authentication.getName());
            audit.record(authentication.getName(), "FAMILY_UPLOAD", stored.getOriginalName(),
                    String.valueOf(stored.getSize()), true);
            return stored;
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "上传失败", ex);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // 成功落盘后临时文件已被原子移动，删除为空操作。
            }
        }
    }

    @PostMapping("/items/{id}/ticket")
    public Map<String, String> ticket(@PathVariable Long id) {
        return Map.of("ticket", space.issueTicket(id));
    }

    @GetMapping("/items/{id}/content")
    public ResponseEntity<Object> content(@PathVariable Long id, @RequestParam String ticket,
                                          @RequestParam(defaultValue = "inline") String disposition,
                                          @RequestHeader HttpHeaders headers) throws IOException {
        SharedFile file = space.requireTicket(ticket, id);
        Path path = space.resolve(file);
        if (!Files.exists(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        FileSystemResource resource = new FileSystemResource(path);
        MediaType mediaType = MediaType.parseMediaType(file.getContentType());
        String safeDisposition = "attachment".equals(disposition) ? "attachment" : "inline";
        String filename = URLEncoder.encode(file.getOriginalName(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        String contentDisposition = safeDisposition + "; filename*=UTF-8''" + filename;
        long contentLength = resource.contentLength();
        List<HttpRange> ranges = headers.getRange();
        if (!ranges.isEmpty()) {
            HttpRange range = ranges.get(0);
            long start = range.getRangeStart(contentLength);
            long end = range.getRangeEnd(contentLength);
            long rangeLength = end - start + 1;
            InputStream limited = boundedStream(path, start, rangeLength);
            return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                    .contentType(mediaType)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + contentLength)
                    .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition)
                    .contentLength(rangeLength)
                    .body(new InputStreamResource(limited));
        }
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition)
                .contentLength(contentLength)
                .body(resource);
    }

    private static InputStream boundedStream(Path path, long start, long length) throws IOException {
        InputStream source = Files.newInputStream(path);
        try {
            if (start > 0) source.skipNBytes(start);
        } catch (IOException ex) {
            source.close();
            throw ex;
        }
        return new java.io.FilterInputStream(source) {
            private long left = length;

            @Override
            public int read() throws IOException {
                if (left <= 0) return -1;
                int b = super.read();
                if (b >= 0) left--;
                return b;
            }

            @Override
            public int read(byte[] buffer, int offset, int len) throws IOException {
                if (left <= 0) return -1;
                int read = super.read(buffer, offset, (int) Math.min(len, left));
                if (read > 0) left -= read;
                return read;
            }
        };
    }

    @GetMapping("/items/{id}/thumbnail")
    public ResponseEntity<byte[]> thumbnail(@PathVariable Long id) throws IOException {
        SharedFile file = space.requireFile(id);
        Path cached = space.thumbnail(file);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .body(Files.readAllBytes(cached));
    }

    @PostMapping("/rescan")
    public Map<String, Object> rescan(Authentication authentication) {
        Map<String, Object> result = space.rescan(authentication.getName());
        audit.record(authentication.getName(), "FAMILY_RESCAN", "family-space", result.toString(), true);
        return result;
    }
}
