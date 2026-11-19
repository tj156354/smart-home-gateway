package com.smarthome.service;

import com.smarthome.model.User;
import com.smarthome.repository.UserRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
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
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, ZipTicket> zipTickets = new ConcurrentHashMap<>();
    /** tier2 探测缓存：key=path|size|modified，value=分类 key 或 ""（探测过未命中）；纯内存，重启后重探。 */
    private final Map<String, String> enrichCache = new ConcurrentHashMap<>();
    /** 拍摄时间探测缓存：key=path|size|modified，value=epoch millis（0=探测过但无 EXIF 日期）。 */
    private final Map<String, Long> captureCache = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public FileBrowserService(String directory, boolean requireMount) {
        this(directory, requireMount, null);
    }

    @Autowired
    public FileBrowserService(@Value("${file-browser.directory:./data/family-space}") String directory,
                              @Value("${file-browser.require-mount:false}") boolean requireMount,
                              UserRepository userRepository) {
        this.root = Paths.get(directory).toAbsolutePath().normalize();
        this.requireMount = requireMount;
        this.userRepository = userRepository;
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

    private String relOf(Path path) {
        String rel = root.relativize(path).toString().replace('\\', '/');
        return rel;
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
                        isDir ? "dir" : kindOf(name), null, false, false));
            });
        } catch (IOException | UncheckedIOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "存储离线，读取目录失败（硬盘可能未连接）", ex);
        }
        entries.sort(Comparator.comparing((Entry e) -> !e.dir())
                .thenComparing(e -> e.name().toLowerCase(Locale.ROOT)));
        return classify(entries);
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
                    entry.kind(), category, live, liveVideo));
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
        return new Entry(clean, relOf(target), true, 0, System.currentTimeMillis(), "dir", null, false, false);
    }

    public void delete(String rel) {
        requireAvailable();
        if (rel == null || rel.isBlank()) {
            throw new IllegalArgumentException("不能删除根目录");
        }
        requireAccess(rel, usernameKeys());
        Path target = resolve(rel);
        if (!target.startsWith(root) || target.equals(root)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "非法路径");
        }
        if (!Files.exists(target)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件或文件夹不存在");
        }
        try {
            deleteRecursive(target);
            // 顺带清理缓存
            Files.deleteIfExists(thumbDir().resolve(cacheKey(rel) + ".png"));
            Files.deleteIfExists(previewDir().resolve(cacheKey(rel) + ".jpg"));
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "删除失败", ex);
        }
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
        return new Entry(storedName, relOf(target), false, size, System.currentTimeMillis(), kind,
                MediaClassifier.tier1(storedName, kind, false, false), false, false);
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

    /** 网格缩略图（max 320px PNG），仅图片可用。GIF 回原始字节让浏览器原生播放动画（超限退回静态首帧）。 */
    public Path thumbnail(String rel) throws IOException {
        requireAccess(rel, usernameKeys());
        Path gif = gifOriginal(rel, 8L * 1024 * 1024);
        if (gif != null) return gif;
        return scaledImage(rel, 320, thumbDir(), "png");
    }

    /** 照片低清预览（max 1280px JPEG），减少手机流量与解码压力。GIF 回原始字节播放动画（超限退回静态首帧）。 */
    public Path preview(String rel) throws IOException {
        requireAccess(rel, usernameKeys());
        Path gif = gifOriginal(rel, 30L * 1024 * 1024);
        if (gif != null) return gif;
        return scaledImage(rel, 1280, previewDir(), "jpg");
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
        try (ImageInputStream iis = ImageIO.createImageInputStream(source.toFile())) {
            if (iis == null) {
                throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片无法解析");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片无法解析");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int srcW = reader.getWidth(0);
                int srcH = reader.getHeight(0);
                // 选择 2 的幂次抽样倍率，让解码出的图已接近目标尺寸，避免整张大图解码占用过多内存
                int sub = 1;
                while (sub * 2 <= 8 && Math.max(srcW, srcH) / (sub * 2) >= max) sub *= 2;
                ImageReadParam param = reader.getDefaultReadParam();
                if (sub > 1) param.setSourceSubsampling(sub, sub, 0, 0);
                BufferedImage decoded = reader.read(0, param);
                if (decoded == null) {
                    throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片无法解析");
                }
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
                ImageIO.write(scaled, format, cached.toFile());
                scaled.flush();
            } finally {
                reader.dispose();
            }
        }
        return cached;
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
                        String category, boolean live, boolean liveVideo) {}

    public record EnrichView(List<Override> overrides, List<Capture> captures, int scanned, int cached) {}

    public record Override(String path, String category) {}

    public record Capture(String path, long time) {}

    public record StatusView(boolean available, String directory, long totalSpace, long freeSpace,
                             int driveCount, String message) {}

    private record Ticket(String rel, Instant expiresAt) {}

    private record ZipTicket(List<String> rels, Instant expiresAt) {}
}
