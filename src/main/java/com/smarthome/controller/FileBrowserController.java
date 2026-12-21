package com.smarthome.controller;

import com.smarthome.service.AuditService;
import com.smarthome.service.FileBrowserService;
import jakarta.servlet.http.HttpServletResponse;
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

/**
 * 层级文件管理器 API。根目录 = 影音文件分区（配置 file-browser.directory）。
 * 浏览/缩略图/预览走 JWT 鉴权；content 走一次性 ticket（供 img/video 直连）。
 */
@RestController
@RequestMapping("/api/fs")
public class FileBrowserController {
    private final FileBrowserService fs;
    private final AuditService audit;

    public FileBrowserController(FileBrowserService fs, AuditService audit) {
        this.fs = fs;
        this.audit = audit;
    }

    @GetMapping("/status")
    public FileBrowserService.StatusView status() {
        return fs.statusForViewer();
    }

    @GetMapping("/list")
    public List<FileBrowserService.Entry> list(@RequestParam(defaultValue = "") String path) {
        return fs.list(path);
    }

    /** tier2 分类异步补判（360 XMP、全景比例），鉴权与 /list 一致。 */
    @GetMapping("/enrich")
    public FileBrowserService.EnrichView enrich(@RequestParam(defaultValue = "") String path) {
        return fs.enrich(path);
    }

    @PostMapping("/mkdir")
    public FileBrowserService.Entry mkdir(@RequestBody Map<String, String> body, Authentication authentication) {
        FileBrowserService.Entry entry = fs.mkdir(body.get("path"), body.get("name"));
        audit.record(authentication.getName(), "FS_MKDIR", entry.path(), null, true);
        return entry;
    }

    // 删除 = 移入统一回收站（各盘隐藏 .trash），可恢复；彻底删除/清空回收站见 /trash/* 端点

    /** 设置/清除显示别名：只改 APP 内展示名，磁盘真实路径与文件名不变。 */
    @PostMapping("/alias")
    public Map<String, String> alias(@RequestBody Map<String, String> body, Authentication authentication) {
        String path = body.get("path");
        String alias = body.get("alias");
        fs.setAlias(path, alias);
        audit.record(authentication.getName(), "FS_ALIAS", path, alias, true);
        return Map.of("path", path == null ? "" : path, "alias", alias == null ? "" : alias);
    }

    /** 批量移动文件/文件夹到目标目录（同盘瞬间完成，跨盘复制+删源）。 */
    @PostMapping("/move")
    public List<FileBrowserService.Entry> move(@RequestBody FileBrowserService.MoveRequest body,
                                               Authentication authentication) {
        List<FileBrowserService.Entry> moved = fs.move(body.paths(), body.target());
        audit.record(authentication.getName(), "FS_MOVE", body.target(), String.valueOf(moved.size()), true);
        return moved;
    }

    /** 批量删除：逐项移入所在盘的回收站。 */
    @PostMapping("/delete")
    public Map<String, Integer> delete(@RequestBody FileBrowserService.PathsRequest body,
                                       Authentication authentication) {
        List<String> paths = body.paths() == null ? List.of() : body.paths();
        if (paths.isEmpty()) throw new IllegalArgumentException("未选择要删除的项目");
        for (String path : paths) {
            fs.delete(path);
            audit.record(authentication.getName(), "FS_DELETE", path, null, true);
        }
        return Map.of("deleted", paths.size());
    }

    /** 统一回收站：聚合所有在线盘，他人私有文件夹的删除项对非主人不可见。 */
    @GetMapping("/trash")
    public List<FileBrowserService.TrashItem> trash() {
        return fs.trash();
    }

    @PostMapping("/trash/restore")
    public Map<String, String> restore(@RequestBody FileBrowserService.TrashRequest body,
                                       Authentication authentication) {
        fs.restoreTrash(body.id());
        audit.record(authentication.getName(), "FS_RESTORE", body.id(), null, true);
        return Map.of("restored", body.id());
    }

    @PostMapping("/trash/purge")
    public Map<String, String> purge(@RequestBody FileBrowserService.TrashRequest body,
                                     Authentication authentication) {
        fs.purgeTrash(body.id());
        audit.record(authentication.getName(), "FS_PURGE", body.id(), null, true);
        return Map.of("purged", body.id());
    }

    @PostMapping("/trash/empty")
    public Map<String, Integer> emptyTrash(Authentication authentication) {
        int count = fs.emptyTrash();
        audit.record(authentication.getName(), "FS_TRASH_EMPTY", String.valueOf(count), null, true);
        return Map.of("purged", count);
    }

    @PostMapping("/upload")
    public FileBrowserService.Entry upload(@RequestParam(defaultValue = "") String path,
                                           @RequestParam("file") MultipartFile file,
                                           @RequestParam(defaultValue = "rename") String conflict,
                                           Authentication authentication) {
        if (file.isEmpty()) throw new IllegalArgumentException("上传文件为空");
        Path temp = fs.tempDir().resolve(UUID.randomUUID() + ".part");
        try {
            Files.createDirectories(fs.tempDir());
            file.transferTo(temp);
            FileBrowserService.Entry entry = fs.upload(path, temp, file.getOriginalFilename(), conflict);
            // conflict=skip 且重名时 service 返回 null（未写入），不记审计直接空响应
            if (entry != null) {
                audit.record(authentication.getName(), "FS_UPLOAD", entry.path(),
                        String.valueOf(entry.size()), true);
            }
            return entry;
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "上传失败", ex);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // 落盘后临时文件已被移动，删除为空操作。
            }
        }
    }

    @PostMapping("/ticket")
    public Map<String, String> ticket(@RequestBody Map<String, String> body) {
        return Map.of("ticket", fs.issueTicket(body.get("path")));
    }

    /** 批量下载第一步：用选中文件列表换一次性打包票据。 */
    @PostMapping("/zip-ticket")
    public Map<String, String> zipTicket(@RequestBody Map<String, List<String>> body, Authentication authentication) {
        List<String> paths = body.getOrDefault("paths", List.of());
        String ticket = fs.issueZipTicket(paths);
        audit.record(authentication.getName(), "FS_ZIP_TICKET", String.valueOf(paths.size()), null, true);
        return Map.of("ticket", ticket);
    }

    /** 批量下载第二步：消费票据，zip 边打包边写入响应流（长度未知，走 chunked）。 */
    @GetMapping("/zip")
    public void zip(@RequestParam String ticket, HttpServletResponse response) throws IOException {
        String filename = URLEncoder.encode("批量下载.zip", StandardCharsets.UTF_8).replace("+", "%20");
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename);
        fs.writeZip(ticket, response.getOutputStream());
    }

    @GetMapping("/thumbnail")
    public ResponseEntity<byte[]> thumbnail(@RequestParam String path) throws IOException {
        Path cached = fs.thumbnail(path);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(fs.contentTypeFor(cached)))
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .body(Files.readAllBytes(cached));
    }

    @GetMapping("/preview")
    public ResponseEntity<byte[]> preview(@RequestParam String path) throws IOException {
        Path cached = fs.preview(path);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(fs.contentTypeFor(cached)))
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .body(Files.readAllBytes(cached));
    }

    @GetMapping("/content")
    public ResponseEntity<Object> content(@RequestParam String ticket,
                                          @RequestParam(defaultValue = "inline") String disposition,
                                          @RequestHeader HttpHeaders headers) throws IOException {
        Path path = fs.requireTicket(ticket);
        FileSystemResource resource = new FileSystemResource(path);
        if (!resource.exists()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        MediaType mediaType = MediaType.parseMediaType(fs.contentTypeFor(path));
        String safeDisposition = "attachment".equals(disposition) ? "attachment" : "inline";
        String filename = URLEncoder.encode(path.getFileName().toString(), StandardCharsets.UTF_8)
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
}
