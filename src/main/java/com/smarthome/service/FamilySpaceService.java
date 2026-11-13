package com.smarthome.service;

import com.smarthome.model.SharedFile;
import com.smarthome.model.SharedFolder;
import com.smarthome.repository.SharedFileRepository;
import com.smarthome.repository.SharedFolderRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@Service
public class FamilySpaceService {
    public static final String UNORGANIZED_FOLDER = "磁盘文件";
    private static final long TICKET_TTL_SECONDS = 300;

    private final SharedFolderRepository folders;
    private final SharedFileRepository files;
    private final PermissionService permissions;
    private final Path root;
    private final boolean requireMount;
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public FamilySpaceService(SharedFolderRepository folders, SharedFileRepository files,
                              PermissionService permissions,
                              @Value("${family-space.directory:./data/family-space}") String directory,
                              @Value("${family-space.require-mount:false}") boolean requireMount) {
        this.folders = folders;
        this.files = files;
        this.permissions = permissions;
        this.root = Paths.get(directory).toAbsolutePath().normalize();
        this.requireMount = requireMount;
    }

    @PostConstruct
    void prepareDirectories() {
        try {
            Files.createDirectories(root);
            Files.createDirectories(tempDir());
            Files.createDirectories(thumbDir());
        } catch (IOException ex) {
            // 外接硬盘未连接等场景不应阻止网关启动，状态接口会报告降级。
        }
    }

    public Path root() {
        return root;
    }

    public Path tempDir() {
        return root.resolve(".tmp");
    }

    public Path thumbDir() {
        return root.resolve(".thumbs");
    }

    public StatusView status() {
        boolean available = mountOk() && Files.isDirectory(root) && Files.isWritable(root);
        long total = 0;
        long free = 0;
        if (available) {
            try {
                FileStore store = Files.getFileStore(root);
                total = store.getTotalSpace();
                free = store.getUsableSpace();
            } catch (IOException ignored) {
                // 容量读取失败不影响可用性判断。
            }
        }
        return new StatusView(available, root.toString(), total, free, available ? ""
                : "外接硬盘未连接或家庭空间目录不可写，智能家居其他功能不受影响。");
    }

    private boolean mountOk() {
        if (!requireMount) return true;
        Path mounts = Paths.get("/proc/mounts");
        if (!Files.isReadable(mounts)) return true;
        try (Stream<String> lines = Files.lines(mounts)) {
            String target = root.toString();
            return lines.map(line -> line.split(" "))
                    .filter(parts -> parts.length > 1 && parts[1].equals(target))
                    // 硬盘拔出后旧挂载项仍残留在 /proc/mounts，必须确认源设备节点还在，
                    // 否则访问失效的 FUSE 挂载点会把请求挂死十几秒再报 I/O 错误。
                    .anyMatch(parts -> !parts[0].startsWith("/dev/") || Files.exists(Paths.get(parts[0])));
        } catch (IOException ex) {
            return false;
        }
    }

    private void requireAvailable() {
        StatusView current = status();
        if (!current.available()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, current.message());
        }
    }

    @Transactional(readOnly = true)
    public List<SharedFolder> listFolders() {
        return folders.findAllByOrderBySortOrderAscNameAsc();
    }

    @Transactional
    public SharedFolder createFolder(String name, String username) {
        requireAvailable();
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 60) throw new IllegalArgumentException("文件夹名称需为 1-60 个字符");
        if (folders.existsByName(clean)) throw new IllegalArgumentException("文件夹已存在");
        SharedFolder folder = new SharedFolder();
        folder.setName(clean);
        folder.setSortOrder((int) folders.count());
        folder.setCreatedBy(username);
        return folders.save(folder);
    }

    @Transactional
    public void deleteFolder(Long id, String username) {
        requireAvailable();
        if (!permissions.isElevated(username)) throw new AccessDeniedException("仅管理员可删除文件夹");
        SharedFolder folder = folders.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件夹不存在"));
        for (SharedFile file : files.findByFolderIdOrderByCreatedAtDesc(id)) {
            deleteInternal(file);
        }
        folders.delete(folder);
    }

    @Transactional(readOnly = true)
    public List<SharedFile> listFiles(Long folderId) {
        return files.findByFolderIdOrderByCreatedAtDesc(folderId);
    }

    @Transactional
    public SharedFile store(Long folderId, String originalName, String contentType, Path temp, long size,
                            String username) {
        requireAvailable();
        SharedFolder folder = folders.findById(folderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件夹不存在"));
        String stored = UUID.randomUUID() + extension(originalName);
        Path target = root.resolve(stored).normalize();
        if (!target.startsWith(root)) throw new IllegalArgumentException("非法文件名");
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            moveReplacing(temp, target);
        } catch (IOException ex) {
            moveReplacing(temp, target);
        }
        SharedFile file = new SharedFile();
        file.setFolderId(folder.getId());
        file.setOriginalName(cleanName(originalName));
        file.setStoredName(stored);
        file.setSize(size);
        file.setContentType(contentType == null || contentType.isBlank()
                ? "application/octet-stream" : contentType);
        file.setOwnerId(username);
        file.setOwnerName(username);
        return files.save(file);
    }

    private void moveReplacing(Path temp, Path target) {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件保存失败", ex);
        }
    }

    @Transactional(readOnly = true)
    public SharedFile requireFile(Long id) {
        return files.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在"));
    }

    public Path resolve(SharedFile file) {
        Path path = root.resolve(file.getStoredName()).normalize();
        if (!path.startsWith(root)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        return path;
    }

    @Transactional
    public void deleteFile(Long id, String username) {
        SharedFile file = files.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在"));
        if (!permissions.isElevated(username) && !username.equals(file.getOwnerId())) {
            throw new AccessDeniedException("仅上传者或管理员可删除该文件");
        }
        deleteInternal(file);
    }

    private void deleteInternal(SharedFile file) {
        files.delete(file);
        try {
            Files.deleteIfExists(resolve(file));
            Files.deleteIfExists(thumbDir().resolve(file.getStoredName() + ".png"));
        } catch (IOException ignored) {
            // 磁盘文件缺失不应阻止元数据清理。
        }
    }

    public String issueTicket(Long itemId) {
        purgeTickets();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tickets.put(token, new Ticket(itemId, Instant.now().plusSeconds(TICKET_TTL_SECONDS)));
        return token;
    }

    @Transactional(readOnly = true)
    public SharedFile requireTicket(String token, Long itemId) {
        Ticket ticket = tickets.get(token);
        if (ticket == null || !ticket.itemId().equals(itemId) || ticket.expiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "媒体票据无效或已过期");
        }
        return files.findById(itemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在"));
    }

    private void purgeTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
    }

    public Path thumbnail(SharedFile file) throws IOException {
        if (file.getContentType() == null || !file.getContentType().startsWith("image/")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该文件不支持缩略图");
        }
        Path source = resolve(file);
        Files.createDirectories(thumbDir());
        Path cached = thumbDir().resolve(file.getStoredName() + ".png").normalize();
        if (!cached.startsWith(root)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        if (Files.exists(cached)
                && Files.getLastModifiedTime(cached).compareTo(Files.getLastModifiedTime(source)) >= 0) {
            return cached;
        }
        try (InputStream in = Files.newInputStream(source)) {
            BufferedImage image = ImageIO.read(in);
            if (image == null) throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片无法解析");
            int max = 320;
            double scale = Math.min(1.0, max / (double) Math.max(image.getWidth(), image.getHeight()));
            int width = Math.max(1, (int) (image.getWidth() * scale));
            int height = Math.max(1, (int) (image.getHeight() * scale));
            BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = scaled.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, width, height, null);
            graphics.dispose();
            ImageIO.write(scaled, "png", cached.toFile());
        }
        return cached;
    }

    @Transactional
    public Map<String, Object> rescan(String username) {
        requireAvailable();
        if (!permissions.isElevated(username)) throw new AccessDeniedException("仅管理员可重建索引");
        int removed = 0;
        for (SharedFile file : files.findAll()) {
            if (!Files.exists(resolve(file))) {
                files.delete(file);
                removed++;
            }
        }
        Set<String> known = new HashSet<>(files.findAll().stream().map(SharedFile::getStoredName).toList());
        int added = 0;
        try (Stream<Path> stream = Files.list(root)) {
            List<Path> missing = stream.filter(Files::isRegularFile)
                    .filter(path -> !known.contains(path.getFileName().toString()))
                    .toList();
            if (!missing.isEmpty()) {
                SharedFolder folder = folders.findByName(UNORGANIZED_FOLDER).orElseGet(() -> {
                    SharedFolder created = new SharedFolder();
                    created.setName(UNORGANIZED_FOLDER);
                    created.setSortOrder((int) folders.count());
                    created.setCreatedBy("system");
                    return folders.save(created);
                });
                for (Path path : missing) {
                    SharedFile file = new SharedFile();
                    file.setFolderId(folder.getId());
                    file.setOriginalName(path.getFileName().toString());
                    file.setStoredName(path.getFileName().toString());
                    file.setSize(Files.size(path));
                    file.setContentType(guessContentType(path));
                    file.setOwnerId("system");
                    file.setOwnerName("system");
                    files.save(file);
                    added++;
                }
            }
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "扫描磁盘失败", ex);
        }
        return Map.of("removed", removed, "added", added);
    }

    private String guessContentType(Path path) {
        try {
            String probed = Files.probeContentType(path);
            if (probed != null) return probed;
        } catch (IOException ignored) {
            // 探测失败时按扩展名兜底。
        }
        String ext = extension(path.getFileName().toString());
        return switch (ext) {
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".png" -> "image/png";
            case ".gif" -> "image/gif";
            case ".webp" -> "image/webp";
            case ".mp4" -> "video/mp4";
            case ".mov" -> "video/quicktime";
            case ".pdf" -> "application/pdf";
            default -> "application/octet-stream";
        };
    }

    private String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ext.matches("[a-z0-9]{1,10}") ? "." + ext : "";
    }

    private String cleanName(String name) {
        String clean = name == null || name.isBlank() ? "未命名文件" : name.trim();
        clean = clean.replace('/', '_').replace('\\', '_');
        return clean.length() > 200 ? clean.substring(clean.length() - 200) : clean;
    }

    public record StatusView(boolean available, String directory, long totalSpace, long freeSpace,
                             String message) {}

    private record Ticket(Long itemId, Instant expiresAt) {}
}
