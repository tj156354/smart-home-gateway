package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.User;
import com.smarthome.repository.UserRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 层级文件管理器：以配置目录（影音文件分区）为根，提供浏览/新建/删除/上传/下载/缩略图/预览能力。
 * 与原 FamilySpaceService（数据库索引式共享空间）相互独立，直接按真实路径操作磁盘。
 */
@Service
public class FileBrowserService {
    private static final long TICKET_TTL_SECONDS = 300;
    private static final int MAX_ZIP_FILES = 200;
    private static final int ENRICH_CACHE_MAX = 50000;
    private static final int XMP_SCAN_BYTES = 256 * 1024;

    private final Path root;
    private final boolean requireMount;
    private final UserRepository userRepository;
    private final AlbumStore albumStore;
    private final ApplicationEventPublisher events;
    private final float jpegQuality;
    private final long thumbCacheMax;
    private final AtomicLong lastThumbEvict = new AtomicLong(0);
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, ZipTicket> zipTickets = new ConcurrentHashMap<>();
    /** tier2 探测缓存：key=path|size|modified，value=分类 key 或 ""（探测过未命中）；纯内存，重启后重探。 */
    private final Map<String, String> enrichCache = new ConcurrentHashMap<>();
    /** 拍摄时间探测缓存：key=path|size|modified，value=epoch millis（0=探测过但无 EXIF 日期）。 */
    private final Map<String, Long> captureCache = new ConcurrentHashMap<>();
    /** 显示别名：key=相对路径，value=别名。只改展示不改磁盘真实文件名，持久化在 root/.aliases.json（主机盘，不随外接盘拔插丢失）。 */
    private final Map<String, String> aliases = new ConcurrentHashMap<>();
    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();

    public FileBrowserService(String directory, boolean requireMount) {
        this(directory, requireMount, null, null, null, 0.85f, 2L * 1024 * 1024 * 1024);
    }

    public FileBrowserService(String directory, boolean requireMount, UserRepository userRepository) {
        this(directory, requireMount, userRepository, null, null, 0.85f, 2L * 1024 * 1024 * 1024);
    }

    @Autowired
    public FileBrowserService(@Value("${file-browser.directory:./data/family-space}") String directory,
                              @Value("${file-browser.require-mount:false}") boolean requireMount,
                              UserRepository userRepository,
                              AlbumStore albumStore,
                              ApplicationEventPublisher events,
                              @Value("${album.jpeg-quality:0.85}") float jpegQuality,
                              @Value("${album.thumb-cache-max-bytes:2147483648}") long thumbCacheMax) {
        this.root = Paths.get(directory).toAbsolutePath().normalize();
        this.requireMount = requireMount;
        this.userRepository = userRepository;
        this.albumStore = albumStore;
        this.events = events;
        this.jpegQuality = jpegQuality;
        this.thumbCacheMax = thumbCacheMax;
    }

    @PostConstruct
    void prepareDirectories() {
        try {
            Files.createDirectories(root);
            Files.createDirectories(tempDir());
            Files.createDirectories(thumbDir());
            Files.createDirectories(previewDir());
        } catch (IOException ex) {
            // 外接硬盘未连接等场景不应阻止网关启动，状态接口会报告降级。
        }
        loadAliases();
    }

    private Path aliasFile() {
        return root.resolve(".aliases.json");
    }

    private void loadAliases() {
        try {
            if (Files.isRegularFile(aliasFile())) {
                Map<String, String> saved = json.readValue(aliasFile().toFile(),
                        json.getTypeFactory().constructMapType(HashMap.class, String.class, String.class));
                aliases.putAll(saved);
            }
        } catch (IOException | RuntimeException ignored) {
            // 别名文件缺失/损坏按无别名处理，不阻断启动
        }
    }

    private synchronized void saveAliases() {
        try {
            Files.createDirectories(root);
            Path temp = root.resolve(".aliases.json.tmp");
            json.writeValue(temp.toFile(), aliases);
            try {
                Files.move(temp, aliasFile(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, aliasFile(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "别名保存失败", ex);
        }
    }

    /** 设置/清除显示别名（alias 为空即清除）。别名仅影响展示，真实路径与文件名不变。 */
    public void setAlias(String rel, String alias) {
        if (rel == null || rel.isBlank()) throw new IllegalArgumentException("路径不能为空");
        requireAccess(rel, usernameKeys());
        requireNotSystemPath(rel);
        if (alias == null || alias.isBlank()) {
            if (aliases.remove(rel) != null) saveAliases();
            return;
        }
        String clean = alias.trim().replace('/', '_').replace('\\', '_');
        if (clean.equals(".") || clean.equals("..")) throw new IllegalArgumentException("别名不合法");
        if (clean.length() > 60) throw new IllegalArgumentException("别名过长（最多 60 字符）");
        aliases.put(rel, clean);
        saveAliases();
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

    public Path previewDir() {
        return root.resolve(".previews");
    }

    public StatusView status() {
        // 根目录是「多盘容器」（如 /mnt/usb），每块外接盘挂在它下面的一个子目录里。
        // requireMount=true（生产）：在线盘 = root 下源设备仍存在的挂载点，有一块即可用；
        // requireMount=false（本地开发）：退化为单目录判断。
        List<Path> drives = aliveDriveMounts();
        boolean available;
        long total = 0;
        long free = 0;
        int driveCount;
        if (requireMount) {
            available = Files.isDirectory(root) && !drives.isEmpty();
            driveCount = drives.size();
            for (Path drive : drives) {
                try {
                    FileStore store = Files.getFileStore(drive);
                    total += store.getTotalSpace();
                    free += store.getUsableSpace();
                } catch (IOException | RuntimeException ignored) {
                    // 单块盘容量读取失败不影响整体可用性。
                }
            }
        } else {
            available = Files.isDirectory(root) && Files.isWritable(root);
            driveCount = available ? 1 : 0;
            if (available) {
                try {
                    FileStore store = Files.getFileStore(root);
                    total = store.getTotalSpace();
                    free = store.getUsableSpace();
                } catch (IOException ignored) {
                    // 容量读取失败不影响可用性判断。
                }
            }
        }
        return new StatusView(available, root.toString(), total, free, driveCount, available ? ""
                : "未检测到已连接的外接硬盘，智能家居其他功能不受影响。");
    }

    /**
     * 列出 root 下所有「源设备仍存在」的挂载点，即当前在线的外接盘。
     * 硬盘拔出后旧挂载项会残留在 /proc/mounts，必须校验源设备节点还在，
     * 否则访问失效的 FUSE 挂载点会把请求挂死十几秒再报 I/O 错误。
     * 只读 /proc/mounts 与 stat 设备节点，纯内存/procfs 操作，零挂死风险。
     */
    private List<Path> aliveDriveMounts() {
        List<Path> result = new ArrayList<>();
        Path mounts = Paths.get("/proc/mounts");
        if (!Files.isReadable(mounts)) return result; // 非 Linux（本地开发）直接返回空
        // 容器内 /dev 是精简的、没有宿主机块设备节点，不能用 Files.exists(/dev/sdX) 判断盘是否还在；
        // 改用全局的 /proc/partitions（块层不随容器命名空间隔离，容器内亦可读）校验源分区是否仍在线。
        Set<String> partitions = blockPartitions();
        String prefix = root + "/";
        // 同一源设备去重：挂载脚本竞态可能留下同名叠挂或 _sdb1 后缀的重复挂载点，
        // 按挂载条目统计会把同一块盘的容量算多次（总容量翻倍），只保留首个挂载点（即无后缀正规目录）。
        Set<String> seenSources = new HashSet<>();
        try (Stream<String> lines = Files.lines(mounts)) {
            lines.map(line -> line.split(" "))
                    .filter(parts -> parts.length > 1 && parts[1].startsWith(prefix))
                    .filter(parts -> deviceAlive(parts[0], partitions))
                    .filter(parts -> seenSources.add(parts[0]))
                    .forEach(parts -> result.add(Paths.get(parts[1])));
        } catch (IOException ex) {
            // 读取失败按「无在线盘」处理，接口会降级为 503。
        }
        return result;
    }

    /** 读取 /proc/partitions 中的分区名集合（如 sda1、sdb2），块层全局可见，容器内亦可读。 */
    private Set<String> blockPartitions() {
        Set<String> names = new HashSet<>();
        Path partitions = Paths.get("/proc/partitions");
        if (!Files.isReadable(partitions)) return names;
        try (Stream<String> lines = Files.lines(partitions)) {
            lines.map(line -> line.trim().split("\\s+"))
                    .filter(parts -> parts.length >= 4)
                    .forEach(parts -> names.add(parts[3]));
        } catch (IOException ignored) {
            // 读取失败返回空集合，deviceAlive 会回退到 /dev 节点探测。
        }
        return names;
    }

    /** 源设备是否仍在线：优先查 /proc/partitions；读不到分区表时回退探测 /dev 节点。 */
    private boolean deviceAlive(String source, Set<String> partitions) {
        if (!source.startsWith("/dev/")) return true; // tmpfs 等非块设备挂载视为在线
        String base = source.substring(source.lastIndexOf('/') + 1);
        if (!partitions.isEmpty()) return partitions.contains(base);
        return Files.exists(Paths.get(source));
    }

    private void requireAvailable() {
        StatusView current = status();
        if (!current.available()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, current.message());
        }
    }

    /** 安全解析相对路径，杜绝路径穿越。 */
    public Path resolve(String rel) {
        String clean = rel == null ? "" : rel.replace('\\', '/').trim();
        while (clean.startsWith("/")) clean = clean.substring(1);
        Path target = root.resolve(clean).normalize();
        if (!target.startsWith(root)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        }
        return target;
    }

    public String relOf(Path path) {
        String rel = root.relativize(path).toString().replace('\\', '/');
        return rel;
    }

    /** 相册索引：rel 所属盘符（第一层段名）；本地开发单目录无盘符时返回 ""。 */
    public static String driveOf(String rel) {
        List<String> parts = partsOf(rel);
        return parts.isEmpty() ? "" : parts.get(0);
    }

    public String aliasOf(String rel) {
        return aliases.get(rel);
    }

    /** 当前登录用户的可见性谓词（一次性捕获用户名集合，避免逐照片查库）；他人私有文件夹返回 false。 */
    public Predicate<String> accessFilter() {
        Set<String> names = usernameKeys();
        String user = currentUsername();
        return rel -> {
            String owner = privateOwnerOf(rel, names);
            return owner == null || owner.equalsIgnoreCase(user);
        };
    }

    /** 在线盘符名集合；本地开发（requireMount=false）返回 null 表示不过滤。 */
    public Set<String> onlineDriveNames() {
        if (!requireMount) return null;
        Set<String> names = new HashSet<>();
        for (Path drive : aliveDriveMounts()) names.add(drive.getFileName().toString());
        return names;
    }

    /** 索引器只遍历这些在线盘根，避开失效 FUSE 挂载点导致的挂死。 */
    public List<Path> onlineDriveRoots() {
        if (!requireMount) return Files.isDirectory(root) ? List.of(root) : List.of();
        return aliveDriveMounts();
    }

    private void publish(AlbumChangeEvent event) {
        if (events != null) events.publishEvent(event);
    }

    private String currentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : auth.getName();
    }

    private static List<String> partsOf(String rel) {
        List<String> parts = new ArrayList<>();
        for (String seg : (rel == null ? "" : rel.replace('\\', '/')).split("/")) {
            if (!seg.isEmpty()) parts.add(seg);
        }
        return parts;
    }

    private Set<String> usernameKeys() {
        Set<String> keys = new HashSet<>();
        if (userRepository == null) return keys; // 单测无用户库：不做私有过滤
        for (User user : userRepository.findAll()) keys.add(user.getUsername().toLowerCase(Locale.ROOT));
        return keys;
    }

    /**
     * 私有文件夹约定：盘符下一级、以注册用户名命名的目录（如 影音文件/TJ，与照片/视频同级），
     * 仅该用户本人可见可操作。返回 rel 所属私有目录的主人用户名；非私有路径返回 null。
     * 只认第二层段名（盘/用户名/…），更深层的同名目录视为普通目录，避免误伤。
     */
    private String privateOwnerOf(String rel, Set<String> names) {
        List<String> parts = partsOf(rel);
        if (parts.size() < 2) return null;
        String candidate = parts.get(1);
        return names.contains(candidate.toLowerCase(Locale.ROOT)) ? candidate : null;
    }

    private void requireAccess(String rel, Set<String> names) {
        String owner = privateOwnerOf(rel, names);
        if (owner != null && !owner.equalsIgnoreCase(currentUsername())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问他人私有文件夹");
        }
    }

    /** 点前缀段（.tmp/.thumbs/.trash 等）为系统隐藏目录，禁止经通用文件操作接口触碰。 */
    private void requireNotSystemPath(String rel) {
        for (String seg : partsOf(rel)) {
            if (seg.startsWith(".")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统隐藏目录不可操作");
            }
        }
    }

    /** 生产模式下第一层目录是硬盘挂载点，移动/删除会破坏挂载，一律禁止。 */
    private boolean isDriveRoot(String rel) {
        return requireMount && partsOf(rel).size() == 1;
    }

    /** 浏览某块盘时确保当前用户的私有文件夹已存在（首次浏览自动创建，离线盘静默跳过）。 */
    private void ensurePrivateFolder(String rel) {
        String user = currentUsername();
        if (user == null || partsOf(rel).size() != 1) return;
        try {
            Files.createDirectories(resolve(rel).resolve(user));
        } catch (IOException | RuntimeException ignored) {
            // 盘未连接等场景不阻断浏览
        }
    }

    public List<Entry> list(String rel) {
        requireAvailable();
        Set<String> names = usernameKeys();
        requireAccess(rel, names);
        ensurePrivateFolder(rel);
        Path dir = resolve(rel);
        if (!Files.isDirectory(dir)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "目录不存在");
        }
        String currentUser = currentUsername();
        List<Entry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(path -> {
                String name = path.getFileName().toString();
                if (name.startsWith(".") || isSystemName(name)) return; // 隐藏 .tmp/.thumbs 及 Windows 系统目录
                boolean isDir = Files.isDirectory(path);
                if (isDir) {
                    String owner = privateOwnerOf(relOf(path), names);
                    if (owner != null && !owner.equalsIgnoreCase(currentUser)) return; // 他人私有文件夹不可见
                }
                long size = 0;
                long modified = 0;
                try {
                    if (!isDir) size = Files.size(path);
                    modified = Files.getLastModifiedTime(path).toMillis();
                } catch (IOException ignored) {
                    // 单个文件读取失败不影响整目录列举。
                }
                entries.add(new Entry(name, relOf(path), isDir, size, modified,
                        isDir ? "dir" : kindOf(name), null, false, false, aliases.get(relOf(path))));
            });
        } catch (IOException | UncheckedIOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "存储离线，读取目录失败（硬盘可能未连接）", ex);
        }
        entries.sort(Comparator.comparing((Entry e) -> !e.dir())
                .thenComparing(e -> displayName(e).toLowerCase(Locale.ROOT)));
        return classify(entries);
    }

    private static String displayName(Entry entry) {
        return entry.alias() != null && !entry.alias().isBlank() ? entry.alias() : entry.name();
    }

    /**
     * 实况配对 + tier1 分类（纯内存，不增加 list I/O）。
     * 配对口径与前端 pairLivePhotos 一致：同目录同主名（stemOf）的图片+视频为一组，
     * 排序后首个视频为准；静图打 live、配对视频打 liveVideo（网格隐藏、不计入 video）。
     */
    private List<Entry> classify(List<Entry> sorted) {
        Map<String, Entry> videoByStem = new HashMap<>();
        for (Entry entry : sorted) {
            if (!entry.dir() && "video".equals(entry.kind())) {
                videoByStem.putIfAbsent(MediaClassifier.stemOf(entry.name()), entry);
            }
        }
        Set<String> liveImages = new HashSet<>();
        Set<String> liveVideos = new HashSet<>();
        for (Entry entry : sorted) {
            if (!entry.dir() && "image".equals(entry.kind())) {
                Entry video = videoByStem.get(MediaClassifier.stemOf(entry.name()));
                if (video != null) {
                    liveImages.add(entry.path());
                    liveVideos.add(video.path());
                }
            }
        }
        List<Entry> result = new ArrayList<>(sorted.size());
        for (Entry entry : sorted) {
            if (entry.dir()) {
                result.add(entry); // 目录不参与分类，category 保持 null
                continue;
            }
            boolean live = liveImages.contains(entry.path());
            boolean liveVideo = liveVideos.contains(entry.path());
            String category = MediaClassifier.tier1(entry.name(), entry.kind(), live, liveVideo);
            result.add(new Entry(entry.name(), entry.path(), false, entry.size(), entry.modified(),
                    entry.kind(), category, live, liveVideo, entry.alias()));
        }
        return result;
    }

    /**
     * tier2 异步补判：分类（360 XMP、全景比例，只探 tier1 归为 image 的文件）+
     * 全部图片的 EXIF 拍摄时间（供相册按拍照日期分组，无 EXIF 前端回退 mtime）。
     * 前端在 list 返回后调用，不阻塞网格渲染；两项各自缓存，key=path|size|modified。
     */
    public EnrichView enrich(String rel) {
        List<Entry> entries = list(rel);
        List<Override> overrides = new ArrayList<>();
        List<Capture> captures = new ArrayList<>();
        int scanned = 0;
        int cached = 0;
        for (Entry entry : entries) {
            if (entry.dir() || !"image".equals(entry.kind())) {
                continue;
            }
            String key = entry.path() + "|" + entry.size() + "|" + entry.modified();
            Long capture = captureCache.get(key);
            if (capture == null) {
                if (captureCache.size() > ENRICH_CACHE_MAX) captureCache.clear();
                capture = probeCapture(resolve(entry.path()));
                captureCache.put(key, capture);
            }
            if (capture > 0) captures.add(new Capture(entry.path(), capture));
            if (!MediaClassifier.IMAGE.equals(entry.category())) {
                continue;
            }
            String hit = enrichCache.get(key);
            if (hit == null) {
                if (enrichCache.size() > ENRICH_CACHE_MAX) enrichCache.clear();
                hit = probeImage(resolve(entry.path()));
                enrichCache.put(key, hit);
                scanned++;
            } else {
                cached++;
            }
            if (!hit.isEmpty()) overrides.add(new Override(entry.path(), hit));
        }
        return new EnrichView(overrides, captures, scanned, cached);
    }

    /** 拍摄时间探测：只读头部字节交 ExifCapture 纯解析；失败/无 EXIF 返回 0（前端回退上传时间）。 */
    private long probeCapture(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            return ExifCapture.captureMillis(in.readNBytes(ExifCapture.SCAN_BYTES));
        } catch (IOException | RuntimeException ignored) {
            return 0;
        }
    }

    /** 内容探测：先判 360（JPEG 头部 XMP GPano），再判全景（header-only 宽高比）；未命中或失败返回 ""。 */
    private String probeImage(Path path) {
        try {
            String ext = extensionOf(path.getFileName().toString());
            if ((ext.equals(".jpg") || ext.equals(".jpeg")) && hasGpanoXmp(path)) {
                return MediaClassifier.PANO360;
            }
            if (isPanoramaRatio(path)) return MediaClassifier.PANORAMA;
        } catch (IOException | RuntimeException ignored) {
            // 单文件探测失败（损坏/被占用/格式不支持）按未命中处理，不影响其余文件。
        }
        return "";
    }

    /** 360 照片：JPEG 前 256KB 的 XMP 同时含 ProjectionType 与 equirectangular（GPano 等距柱状投影）。 */
    private boolean hasGpanoXmp(Path path) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(path)) {
            head = in.readNBytes(XMP_SCAN_BYTES);
        }
        // ISO-8859-1 字节透明编码，只为搜索 ASCII 标记，不做真正文本解码
        String text = new String(head, StandardCharsets.ISO_8859_1);
        return text.contains("ProjectionType") && text.contains("equirectangular");
    }

    /** 全景照片：只读文件头宽高（不解码像素）；HEIC/WEBP 等无 ImageIO reader 的格式不判定。 */
    private boolean isPanoramaRatio(Path path) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(path.toFile())) {
            if (iis == null) return false;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) return false;
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0) return false;
                return (double) w / h >= 2.0 || (double) h / w >= 2.0;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    public Entry mkdir(String rel, String name) {
        requireAvailable();
        Set<String> names = usernameKeys();
        requireAccess(rel, names);
        String clean = sanitizeName(name);
        Path parent = resolve(rel);
        if (!Files.isDirectory(parent)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "上级目录不存在");
        }
        Path target = parent.resolve(clean).normalize();
        if (!target.startsWith(root)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        requireAccess(relOf(target), names); // 禁止冒名新建他人私有文件夹
        if (Files.exists(target)) throw new IllegalArgumentException("同名文件或文件夹已存在");
        try {
            Files.createDirectory(target);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "创建文件夹失败", ex);
        }
        return new Entry(clean, relOf(target), true, 0, System.currentTimeMillis(), "dir", null, false, false,
                aliases.get(relOf(target)));
    }

    /**
     * 移动文件/文件夹到目标目录（支持批量）。同盘原子改名瞬间完成；
     * 跨盘退化为复制+删除源。先整体预校验（权限/存在/自身 descendant/重名）再执行，
     * 避免批量移动到一半才报重名。移动后别名映射随路径迁移。
     */
    public List<Entry> move(List<String> rels, String targetRel) {
        requireAvailable();
        if (rels == null || rels.isEmpty()) throw new IllegalArgumentException("未选择要移动的项目");
        if (targetRel == null || targetRel.isBlank()) throw new IllegalArgumentException("请选择目标文件夹");
        Set<String> names = usernameKeys();
        requireAccess(targetRel, names);
        requireNotSystemPath(targetRel);
        Path targetDir = resolve(targetRel);
        if (!Files.isDirectory(targetDir)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "目标文件夹不存在");
        }
        String targetClean = relOf(targetDir);
        List<Path> sources = new ArrayList<>();
        List<String> sourceRels = new ArrayList<>();
        Set<String> dedup = new HashSet<>();
        for (String rel : rels) {
            requireAccess(rel, names);
            requireNotSystemPath(rel);
            if (isDriveRoot(rel)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能移动磁盘根目录");
            Path source = resolve(rel);
            if (!Files.exists(source)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件或文件夹不存在：" + rel);
            }
            String cleanRel = relOf(source);
            if (!dedup.add(cleanRel)) continue;
            if (cleanRel.equals(targetClean) || targetClean.startsWith(cleanRel + "/")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能移动到自身或其子文件夹内");
            }
            if (source.getParent().equals(targetDir)) continue; // 已在目标目录，跳过
            if (Files.exists(targetDir.resolve(source.getFileName().toString()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "目标文件夹已存在同名项：" + source.getFileName());
            }
            sources.add(source);
            sourceRels.add(cleanRel);
        }
        List<Entry> moved = new ArrayList<>();
        Map<String, String> moves = new HashMap<>();
        for (int i = 0; i < sources.size(); i++) {
            Path source = sources.get(i);
            Path dest = targetDir.resolve(source.getFileName().toString());
            try {
                movePath(source, dest);
            } catch (IOException ex) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "移动失败：" + source.getFileName(), ex);
            }
            remapAliases(sourceRels.get(i), relOf(dest));
            dropMediaCache(sourceRels.get(i));
            moves.put(sourceRels.get(i), relOf(dest));
            boolean isDir = Files.isDirectory(dest);
            long size = 0;
            long modified = System.currentTimeMillis();
            try {
                if (!isDir) size = Files.size(dest);
                modified = Files.getLastModifiedTime(dest).toMillis();
            } catch (IOException ignored) {
                // 元信息读取失败不影响移动结果
            }
            String name = dest.getFileName().toString();
            moved.add(new Entry(name, relOf(dest), isDir, size, modified,
                    isDir ? "dir" : kindOf(name), null, false, false, aliases.get(relOf(dest))));
        }
        if (!moves.isEmpty()) publish(AlbumChangeEvent.move(moves));
        return moved;
    }

    /** 别名映射随路径迁移：被移动路径及其全部后代的别名键改写到新位置。 */
    private void remapAliases(String fromRel, String toRel) {
        Map<String, String> updates = new HashMap<>();
        List<String> removals = new ArrayList<>();
        for (Map.Entry<String, String> entry : aliases.entrySet()) {
            String key = entry.getKey();
            if (key.equals(fromRel)) {
                updates.put(toRel, entry.getValue());
                removals.add(key);
            } else if (key.startsWith(fromRel + "/")) {
                updates.put(toRel + key.substring(fromRel.length()), entry.getValue());
                removals.add(key);
            }
        }
        if (updates.isEmpty()) return;
        removals.forEach(aliases::remove);
        aliases.putAll(updates);
        saveAliases();
    }

    private void dropMediaCache(String rel) {
        String key = cacheKey(rel);
        try {
            Files.deleteIfExists(thumbDir().resolve(key + ".jpg"));
            Files.deleteIfExists(thumbDir().resolve(key + ".png")); // 迁移期残留的旧 PNG 缩略图
            Files.deleteIfExists(previewDir().resolve(key + ".jpg"));
        } catch (IOException ignored) {
            // 缓存清理失败不影响主操作
        }
        if (albumStore != null) albumStore.removeThumb(key);
    }

    /** 同盘原子移动；跨盘（EXDEV）或不支持原子移动时退化为复制+删源。 */
    private void movePath(Path source, Path dest) throws IOException {
        try {
            Files.move(source, dest, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            copyTree(source, dest);
            deleteRecursive(source);
        }
    }

    private void copyTree(Path source, Path dest) throws IOException {
        if (Files.isDirectory(source)) {
            Files.createDirectories(dest);
            try (Stream<Path> children = Files.list(source)) {
                for (Path child : children.toList()) {
                    copyTree(child, dest.resolve(child.getFileName().toString()));
                }
            }
        } else {
            Files.copy(source, dest, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    /**
     * 删除 = 移入该盘隐藏回收站 <盘>/.trash/<id>/（data/ 放原物，meta.json 记原路径）。
     * 同盘移动瞬间完成，不占主机系统盘空间；统一回收站接口跨盘聚合展示，可恢复/彻底删除。
     */
    public void delete(String rel) {
        requireAvailable();
        if (rel == null || rel.isBlank()) {
            throw new IllegalArgumentException("不能删除根目录");
        }
        requireAccess(rel, usernameKeys());
        requireNotSystemPath(rel);
        if (isDriveRoot(rel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能删除磁盘根目录");
        }
        Path target = resolve(rel);
        if (!target.startsWith(root) || target.equals(root)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        }
        if (!Files.exists(target)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件或文件夹不存在");
        }
        boolean isDir = Files.isDirectory(target);
        Path driveRoot = requireMount ? resolve(partsOf(rel).get(0)) : root;
        String id = System.currentTimeMillis() + "_" + randomHex(6);
        Path bucket = driveRoot.resolve(".trash").resolve(id);
        try {
            long size = isDir ? treeSize(target) : Files.size(target);
            Files.createDirectories(bucket.resolve("data"));
            movePath(target, bucket.resolve("data").resolve(target.getFileName().toString()));
            TrashMeta meta = new TrashMeta(rel, target.getFileName().toString(),
                    System.currentTimeMillis(), currentUsername(), isDir, size);
            json.writeValue(bucket.resolve("meta.json").toFile(), meta);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "移入回收站失败", ex);
        }
        dropMediaCache(rel);
        publish(AlbumChangeEvent.delete(List.of(rel)));
    }

    private long treeSize(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            long sum = 0;
            for (Path path : walk.filter(Files::isRegularFile).toList()) {
                sum += Files.size(path);
            }
            return sum;
        }
    }

    private String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        random.nextBytes(buffer);
        StringBuilder sb = new StringBuilder();
        for (byte b : buffer) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** 统一回收站：聚合所有在线盘的 .trash；他人私有文件夹里删的东西对非主人不可见。 */
    public List<TrashItem> trash() {
        List<Path> drives = requireMount ? aliveDriveMounts()
                : (Files.isDirectory(root) ? List.of(root) : List.of());
        Set<String> names = usernameKeys();
        String currentUser = currentUsername();
        List<TrashItem> items = new ArrayList<>();
        for (Path drive : drives) {
            Path trashDir = drive.resolve(".trash");
            if (!Files.isDirectory(trashDir)) continue;
            try (Stream<Path> buckets = Files.list(trashDir)) {
                for (Path bucket : buckets.filter(Files::isDirectory).toList()) {
                    TrashMeta meta = readTrashMeta(bucket);
                    if (meta == null) continue;
                    String owner = privateOwnerOf(meta.originalRel(), names);
                    if (owner != null && !owner.equalsIgnoreCase(currentUser)) continue;
                    items.add(new TrashItem(relOf(bucket), meta.name(), meta.originalRel(),
                            meta.deletedAt(), meta.deletedBy(), meta.dir(), meta.size(),
                            drive.getFileName().toString()));
                }
            } catch (IOException | UncheckedIOException ignored) {
                // 单块盘回收站读取失败不影响其余盘
            }
        }
        items.sort(Comparator.comparingLong(TrashItem::deletedAt).reversed());
        return items;
    }

    private TrashMeta readTrashMeta(Path bucket) {
        Path metaFile = bucket.resolve("meta.json");
        if (!Files.isRegularFile(metaFile)) return null;
        try {
            return json.readValue(metaFile.toFile(), TrashMeta.class);
        } catch (IOException | RuntimeException ex) {
            return null; // 损坏的元数据按不可见处理，仍可经清空回收站之外的磁盘直连清理
        }
    }

    /** 校验回收站桶路径合法性（必须位于某盘 .trash 下），返回桶路径与元数据。 */
    private Path trashBucket(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("回收站条目不能为空");
        Path bucket = resolve(id);
        if (!bucket.startsWith(root) || bucket.getParent() == null
                || !".trash".equals(bucket.getParent().getFileName().toString())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法回收站路径");
        }
        if (!Files.isDirectory(bucket)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "回收站条目不存在");
        }
        return bucket;
    }

    /** 恢复到原路径；原位置已有同名项时报 409，原上级目录不存在则重建。 */
    public void restoreTrash(String id) {
        Path bucket = trashBucket(id);
        TrashMeta meta = readTrashMeta(bucket);
        if (meta == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "回收站元数据缺失");
        requireAccess(meta.originalRel(), usernameKeys());
        Path original = resolve(meta.originalRel());
        if (Files.exists(original)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "原位置已存在同名项，请先移走或删除后再恢复");
        }
        Path payload = bucket.resolve("data").resolve(meta.name());
        if (!Files.exists(payload)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "回收站内容缺失");
        }
        try {
            Files.createDirectories(original.getParent());
            movePath(payload, original);
            Files.deleteIfExists(bucket.resolve("meta.json"));
            deleteRecursive(bucket);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "恢复失败", ex);
        }
        publish(AlbumChangeEvent.restore(List.of(meta.originalRel())));
    }

    /** 彻底删除单个回收站条目（不可恢复），顺带清理其原路径的别名映射。 */
    public void purgeTrash(String id) {
        Path bucket = trashBucket(id);
        TrashMeta meta = readTrashMeta(bucket);
        if (meta != null) requireAccess(meta.originalRel(), usernameKeys());
        try {
            deleteRecursive(bucket);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "彻底删除失败", ex);
        }
        if (meta != null) {
            boolean removed = aliases.keySet().removeIf(key ->
                    key.equals(meta.originalRel()) || key.startsWith(meta.originalRel() + "/"));
            if (removed) saveAliases();
        }
    }

    /** 清空当前用户可见的全部回收站条目，返回清除数量。 */
    public int emptyTrash() {
        List<TrashItem> items = trash();
        for (TrashItem item : items) purgeTrash(item.id());
        return items.size();
    }

    private void deleteRecursive(Path path) throws IOException {
        if (Files.isDirectory(path)) {
            try (Stream<Path> children = Files.list(path)) {
                for (Path child : children.toList()) deleteRecursive(child);
            }
        }
        Files.deleteIfExists(path);
    }

    /** 上传：临时文件落盘后原子移动到目标目录。conflict 控制重名策略：
     *  rename=自动追加序号（默认）、overwrite=覆盖同名文件、skip=跳过不写入（返回 null）。 */
    public Entry upload(String rel, Path temp, String originalName, String conflict) {
        requireAvailable();
        requireAccess(rel, usernameKeys());
        Path dir = resolve(rel);
        if (!Files.isDirectory(dir)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "目标目录不存在");
        }
        String base = sanitizeName(originalName);
        Path exact = dir.resolve(base).normalize();
        if (!exact.startsWith(root)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        boolean exists = Files.exists(exact);
        if (exists && "skip".equalsIgnoreCase(conflict)) return null;
        // overwrite 且重名时直接用同名目标：ATOMIC_MOVE 会抛 FileAlreadyExists，
        // 下方 catch 回退到 moveReplacing（REPLACE_EXISTING）完成覆盖。
        Path target = (exists && "overwrite".equalsIgnoreCase(conflict)) ? exact : uniqueTarget(dir, base);
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            moveReplacing(temp, target);
        } catch (IOException ex) {
            moveReplacing(temp, target);
        }
        long size;
        try {
            size = Files.size(target);
        } catch (IOException ex) {
            size = 0;
        }
        String storedName = target.getFileName().toString();
        String kind = kindOf(storedName);
        if ("image".equals(kind)) splitMotionPhoto(dir, storedName, target, size, conflict);
        publish(AlbumChangeEvent.upload(List.of(relOf(target))));
        return new Entry(storedName, relOf(target), false, size, System.currentTimeMillis(), kind,
                MediaClassifier.tier1(storedName, kind, false, false), false, false, aliases.get(relOf(target)));
    }

    /** 动态照片拆分：上传的 JPEG 若内嵌 MP4（小米/安卓 Motion Photo），落盘后把视频抽成同主名 .mp4，
     *  list 的同主名配对随即生效→实况预览/分类自动点亮。流式拷贝不整读入内存；失败静默保留为普通图片。 */
    private void splitMotionPhoto(Path dir, String storedName, Path target, long size, String conflict) {
        String ext = extensionOf(storedName);
        if (!ext.equals(".jpg") && !ext.equals(".jpeg")) return;
        try {
            byte[] head;
            try (InputStream in = Files.newInputStream(target)) {
                head = in.readNBytes(XMP_SCAN_BYTES);
            }
            String text = new String(head, StandardCharsets.ISO_8859_1);
            if (!MotionPhoto.looksLikeMotionPhoto(text)) return;
            long[] range = MotionPhoto.videoRange(text, size);
            if (range == null) return;
            long start = range[0], length = range[1];
            String stem = storedName.substring(0, storedName.length() - ext.length());
            Path videoExact = dir.resolve(stem + ".mp4").normalize();
            if (!videoExact.startsWith(root)) return;
            Path videoTarget = (Files.exists(videoExact) && "overwrite".equalsIgnoreCase(conflict))
                    ? videoExact : uniqueTarget(dir, stem + ".mp4");
            try (FileChannel in = FileChannel.open(target, StandardOpenOption.READ);
                 FileChannel out = FileChannel.open(videoTarget, StandardOpenOption.CREATE,
                         StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                long pos = start, left = length;
                while (left > 0) {
                    long n = in.transferTo(pos, left, out);
                    if (n <= 0) break;
                    pos += n;
                    left -= n;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 拆分失败（损坏/占用/格式异常）按普通图片保留，不影响上传本身
        }
    }

    private void moveReplacing(Path temp, Path target) {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件保存失败", ex);
        }
    }

    private Path uniqueTarget(Path dir, String base) {
        Path candidate = dir.resolve(base).normalize();
        if (!candidate.startsWith(root)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        if (!Files.exists(candidate)) return candidate;
        String name = base;
        String ext = "";
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            name = base.substring(0, dot);
            ext = base.substring(dot);
        }
        for (int i = 1; i < 10000; i++) {
            Path next = dir.resolve(name + "(" + i + ")" + ext).normalize();
            if (next.startsWith(root) && !Files.exists(next)) return next;
        }
        throw new IllegalArgumentException("无法生成唯一文件名");
    }

    /** 供 <img>/<video> 直连的一次性票据。 */
    public String issueTicket(String rel) {
        purgeTickets();
        requireAccess(rel, usernameKeys());
        Path target = resolve(rel);
        if (!Files.isRegularFile(target)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tickets.put(token, new Ticket(rel, Instant.now().plusSeconds(TICKET_TTL_SECONDS)));
        return token;
    }

    public Path requireTicket(String token) {
        Ticket ticket = token == null ? null : tickets.get(token);
        if (ticket == null || ticket.expiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "媒体票据无效或已过期");
        }
        Path path = resolve(ticket.rel());
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        return path;
    }

    private void purgeTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
        zipTickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
    }

    /** 批量下载票据：一次性，换取将多个文件打包为 zip 流式下载的资格。 */
    public String issueZipTicket(List<String> rels) {
        purgeTickets();
        if (rels == null || rels.isEmpty()) throw new IllegalArgumentException("未选择文件");
        if (rels.size() > MAX_ZIP_FILES) throw new IllegalArgumentException("一次最多打包 " + MAX_ZIP_FILES + " 个文件");
        Set<String> names = usernameKeys();
        List<String> cleaned = new ArrayList<>();
        Set<String> dedup = new HashSet<>();
        for (String rel : rels) {
            requireAccess(rel, names);
            Path target = resolve(rel);
            if (!Files.isRegularFile(target)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在：" + rel);
            }
            String key = relOf(target);
            if (dedup.add(key)) cleaned.add(key);
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        zipTickets.put(token, new ZipTicket(List.copyOf(cleaned), Instant.now().plusSeconds(TICKET_TTL_SECONDS)));
        return token;
    }

    /** 消费一次性 zip 票据，把选中文件边读边写入目标流（即 HTTP 响应体），不在内存/磁盘落地整包。
     * 媒体文件已高度压缩，zip 用 NO_COMPRESSION 仅封装，避免浪费主机 CPU。 */
    public void writeZip(String token, java.io.OutputStream out) throws IOException {
        ZipTicket ticket = token == null ? null : zipTickets.remove(token);
        if (ticket == null || ticket.expiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "打包票据无效或已过期");
        }
        Set<String> usedNames = new HashSet<>();
        ZipOutputStream zip = new ZipOutputStream(out);
        zip.setLevel(Deflater.NO_COMPRESSION);
        try {
            for (String rel : ticket.rels()) {
                Path path = resolve(rel);
                if (!Files.isRegularFile(path)) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在：" + rel);
                }
                zip.putNextEntry(new ZipEntry(uniqueEntryName(usedNames, path.getFileName().toString())));
                Files.copy(path, zip);
                zip.closeEntry();
            }
            zip.finish();
        } finally {
            try {
                zip.close();
            } catch (IOException ignored) {
                // 响应流可能已被客户端中断，封装失败无需再抛。
            }
        }
    }

    /** zip 内重名文件自动追加序号，与硬盘上 uniqueTarget 的命名习惯一致。 */
    private static String uniqueEntryName(Set<String> used, String name) {
        if (used.add(name)) return name;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String candidate = base + "(" + i + ")" + ext;
            if (used.add(candidate)) return candidate;
        }
        return base + "_" + System.nanoTime() + ext;
    }

    /** 网格缩略图（max 320px JPEG q85，约 34KB，较旧 PNG 省 ~78% 空间），仅图片可用。
     *  GIF 回原始字节让浏览器原生播放动画（超限退回静态首帧）。生成后登记主机 LRU 并按上限淘汰。 */
    public Path thumbnail(String rel) throws IOException {
        requireAccess(rel, usernameKeys());
        Path gif = gifOriginal(rel, 8L * 1024 * 1024);
        if (gif != null) return gif;
        Path thumb = scaledImage(rel, 320, thumbDir(), "jpg");
        touchThumb(rel, thumb);
        return thumb;
    }

    /** 照片低清预览（max 1280px JPEG），减少手机流量与解码压力。GIF 回原始字节播放动画（超限退回静态首帧）。 */
    public Path preview(String rel) throws IOException {
        requireAccess(rel, usernameKeys());
        Path gif = gifOriginal(rel, 30L * 1024 * 1024);
        if (gif != null) return gif;
        return scaledImage(rel, 1280, previewDir(), "jpg");
    }

    /** 登记缩略图 LRU（key=cacheKey(rel)），并节流（≥60s 一次）按主机上限淘汰最久未访问的 .jpg。 */
    private void touchThumb(String rel, Path thumb) {
        if (albumStore == null || !albumStore.available()) return;
        try {
            albumStore.touchThumb(cacheKey(rel), rel, Files.size(thumb));
        } catch (IOException ignored) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = lastThumbEvict.get();
        if (now - last > 60_000 && lastThumbEvict.compareAndSet(last, now)) {
            for (String key : albumStore.evictThumbs(thumbCacheMax)) {
                try {
                    Files.deleteIfExists(thumbDir().resolve(key + ".jpg"));
                } catch (IOException ignored) {
                    // 淘汰失败不影响浏览，下次再试
                }
            }
        }
    }

    /** GIF 动画须保留全部帧，故直接回原文件而非 scaledImage 的首帧；超过 maxBytes 则返回 null 走静态兜底，避免 readAllBytes 撑爆内存。 */
    private Path gifOriginal(String rel, long maxBytes) throws IOException {
        Path source = resolve(rel);
        if (!Files.isRegularFile(source)) return null;
        if (!extension(source.getFileName().toString()).equals(".gif")) return null;
        if (Files.size(source) > maxBytes) return null;
        return source;
    }

    private Path scaledImage(String rel, int max, Path cacheDir, String format) throws IOException {
        Path source = resolve(rel);
        if (!Files.isRegularFile(source)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        if (!kindOf(source.getFileName().toString()).equals("image")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该文件不支持图片预览");
        }
        Files.createDirectories(cacheDir);
        String ext = format.equals("png") ? ".png" : ".jpg";
        Path cached = cacheDir.resolve(cacheKey(rel) + ext).normalize();
        if (!cached.startsWith(root)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        if (Files.exists(cached)
                && Files.getLastModifiedTime(cached).compareTo(Files.getLastModifiedTime(source)) >= 0) {
            return cached;
        }
        BufferedImage scaled = decodeScaled(source, max);
        if (scaled == null) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片无法解析");
        }
        try {
            if (format.equals("png")) {
                ImageIO.write(scaled, "png", cached.toFile());
            } else {
                writeJpeg(scaled, cached.toFile(), jpegQuality);
            }
        } finally {
            scaled.flush();
        }
        return cached;
    }

    /** 解码并缩放到 max 边长（2 的幂次抽样避免整张大图解码占内存）；不可解析返回 null。
     *  供缩略图/预览与夜间索引器（算 dHash）共用，索引器直接传 Path 不经鉴权热路径。 */
    static BufferedImage decodeScaled(Path source, int max) throws IOException {
        try (ImageInputStream iis = ImageIO.createImageInputStream(source.toFile())) {
            if (iis == null) return null;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int srcW = reader.getWidth(0);
                int srcH = reader.getHeight(0);
                int sub = 1;
                while (sub * 2 <= 8 && Math.max(srcW, srcH) / (sub * 2) >= max) sub *= 2;
                ImageReadParam param = reader.getDefaultReadParam();
                if (sub > 1) param.setSourceSubsampling(sub, sub, 0, 0);
                BufferedImage decoded = reader.read(0, param);
                if (decoded == null) return null;
                double scale = Math.min(1.0, max / (double) Math.max(decoded.getWidth(), decoded.getHeight()));
                int width = Math.max(1, (int) (decoded.getWidth() * scale));
                int height = Math.max(1, (int) (decoded.getHeight() * scale));
                BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = scaled.createGraphics();
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(decoded, 0, 0, width, height, null);
                graphics.dispose();
                decoded.flush();
                return scaled;
            } finally {
                reader.dispose();
            }
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 显式质量 JPEG 编码（ImageIO.write 默认质量不可控），q∈(0,1]。 */
    private static void writeJpeg(BufferedImage image, java.io.File out, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("无 JPEG 编码器");
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0.05f, Math.min(1f, quality)));
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    /** 存量 PNG 缩略图一次性批转为 JPEG（同名 cacheKey 换扩展名，保留原 mtime 维持缓存命中），
     *  并登记 LRU（atime=原 mtime，避免新转的全部排在队尾）。由夜间索引器异步触发，不阻塞启动。
     *  @return 成功转换张数。 */
    public int convertLegacyThumbs() {
        Path dir = thumbDir();
        if (!Files.isDirectory(dir)) return 0;
        int converted = 0;
        List<Path> pngs;
        try (Stream<Path> stream = Files.list(dir)) {
            pngs = stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png")).toList();
        } catch (IOException ex) {
            return 0;
        }
        for (Path png : pngs) {
            String fileName = png.getFileName().toString();
            String key = fileName.substring(0, fileName.length() - 4);
            Path jpg = dir.resolve(key + ".jpg");
            try {
                long mtime = Files.getLastModifiedTime(png).toMillis();
                BufferedImage img = ImageIO.read(png.toFile());
                if (img == null) {
                    Files.deleteIfExists(png);
                    continue;
                }
                BufferedImage rgb = img;
                if (img.getType() != BufferedImage.TYPE_INT_RGB) {
                    rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = rgb.createGraphics();
                    g.drawImage(img, 0, 0, null);
                    g.dispose();
                }
                writeJpeg(rgb, jpg.toFile(), jpegQuality);
                rgb.flush();
                img.flush();
                Files.setLastModifiedTime(jpg, java.nio.file.attribute.FileTime.fromMillis(mtime));
                Files.deleteIfExists(png);
                if (albumStore != null) albumStore.registerThumb(key, null, Files.size(jpg), mtime);
                converted++;
            } catch (IOException | RuntimeException ignored) {
                // 单张损坏/占用跳过，保留原 PNG 下次再试
            }
        }
        return converted;
    }

    public String contentType(String rel) {
        Path path = resolve(rel);
        return guessContentType(path);
    }

    public String contentTypeFor(Path path) {
        return guessContentType(path);
    }

    private String guessContentType(Path path) {
        String ext = extension(path.getFileName().toString());
        return switch (ext) {
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".png" -> "image/png";
            case ".gif" -> "image/gif";
            case ".webp" -> "image/webp";
            case ".bmp" -> "image/bmp";
            case ".mp4" -> "video/mp4";
            case ".mov" -> "video/quicktime";
            case ".mkv" -> "video/x-matroska";
            case ".avi" -> "video/x-msvideo";
            case ".3gp" -> "video/3gpp";
            case ".webm" -> "video/webm";
            case ".lrf" -> "video/mp4"; // DJI 低清代理文件，实为 MP4 容器
            case ".mp3" -> "audio/mpeg";
            case ".wav" -> "audio/wav";
            case ".pdf" -> "application/pdf";
            case ".txt" -> "text/plain";
            default -> "application/octet-stream";
        };
    }

    public static String kindOf(String name) {
        String ext = extensionOf(name);
        return switch (ext) {
            case ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".heic", ".heif" -> "image";
            case ".mp4", ".mov", ".mkv", ".avi", ".3gp", ".wmv", ".flv", ".webm", ".m4v", ".lrf" -> "video";
            case ".mp3", ".wav", ".aac", ".flac", ".m4a", ".ogg" -> "audio";
            case ".pdf" -> "pdf";
            default -> "other";
        };
    }

        /** Windows 在 NTFS 盘上自动创建的系统目录，不对用户展示。 */
        private static boolean isSystemName(String name) {
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.equals("system volume information") || lower.startsWith("$recycle");
        }

    /** 隐藏（点前缀）或 Windows 系统目录/文件：索引器与列举均跳过。 */
    public static boolean isHiddenOrSystem(String name) {
        return name.startsWith(".") || isSystemName(name);
    }
    
    private static String extension(String name) {
        return extensionOf(name);
    }

    private static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        String ext = name.substring(dot).toLowerCase(Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,10}") ? ext : "";
    }

    private String sanitizeName(String name) {
        String clean = name == null ? "" : name.trim();
        clean = clean.replace('/', '_').replace('\\', '_');
        if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) {
            throw new IllegalArgumentException("名称不合法");
        }
        if (clean.length() > 120) throw new IllegalArgumentException("名称过长（最多 120 字符）");
        return clean;
    }

    private String cacheKey(String rel) {
        String clean = rel == null ? "" : rel.replace('\\', '/');
        long h = 1125899906842597L;
        for (int i = 0; i < clean.length(); i++) h = 31 * h + clean.charAt(i);
        return Long.toHexString(h) + "_" + clean.length();
    }

    public record Entry(String name, String path, boolean dir, long size, long modified, String kind,
                        String category, boolean live, boolean liveVideo, String alias) {}

    /** 回收站条目：id=桶相对路径（盘/.trash/桶号），供恢复/彻底删除接口消费。 */
    public record TrashItem(String id, String name, String originalPath, long deletedAt, String deletedBy,
                            boolean dir, long size, String drive) {}

    /** 回收站桶内 meta.json 的持久化结构。 */
    public record TrashMeta(String originalRel, String name, long deletedAt, String deletedBy,
                            boolean dir, long size) {}

    public record MoveRequest(List<String> paths, String target) {}

    public record PathsRequest(List<String> paths) {}

    public record TrashRequest(String id) {}

    public record EnrichView(List<Override> overrides, List<Capture> captures, int scanned, int cached) {}

    public record Override(String path, String category) {}

    public record Capture(String path, long time) {}

    public record StatusView(boolean available, String directory, long totalSpace, long freeSpace,
                             int driveCount, String message) {}

    private record Ticket(String rel, Instant expiresAt) {}

    private record ZipTicket(List<String> rels, Instant expiresAt) {}
}
