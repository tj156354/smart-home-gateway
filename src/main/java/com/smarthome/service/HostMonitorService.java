package com.smarthome.service;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 主机健康度监测：CPU 占用/型号/频率、内存、负载、运行时长、CPU 核心温度、硬盘温度、环境温度与各存储空间占用。
 * 数据来自 /proc 与 /sys：这些不随容器命名空间隔离，容器内读到的是宿主机真实值。
 * 温度按 hwmon 的 name 文件定位（coretemp/drivetemp/acpitz），不依赖易变的 hwmon 序号；读不到则该项为 null，前端隐藏。
 */
@Service
public class HostMonitorService {
    private static final Path PROC_STAT = Paths.get("/proc/stat");
    private static final Path PROC_MEMINFO = Paths.get("/proc/meminfo");
    private static final Path PROC_LOADAVG = Paths.get("/proc/loadavg");
    private static final Path PROC_UPTIME = Paths.get("/proc/uptime");
    private static final Path PROC_CPUINFO = Paths.get("/proc/cpuinfo");
    private static final Path PROC_PARTITIONS = Paths.get("/proc/partitions");
    private static final Path PROC_MOUNTS = Paths.get("/proc/mounts");
    private static final Path USB_ROOT = Paths.get("/mnt/usb");
    private static final Path HWMON_ROOT = Paths.get("/sys/class/hwmon");

    public HostView snapshot() {
        Double cpu = cpuUsage();
        MemoryView memory = memory();
        Double load1 = loadAverage1m();
        Long uptime = uptimeSeconds();
        CpuTemperature cpuTemp = cpuTemperature();
        List<DiskTemperature> diskTemps = diskTemperatures();
        Integer ambient = ambientTemperature();
        Integer legacyTemp = cpuTemp != null ? cpuTemp.maxCelsius() : null;
        List<DiskView> disks = disks();
        int cores = Runtime.getRuntime().availableProcessors();
        String cpuModel = cpuModel();
        Integer cpuMhz = cpuMhz();

        List<String> issues = new ArrayList<>();
        if (cpu != null && cpu >= 90) issues.add(String.format("CPU 占用 %.0f%% 偏高", cpu));
        if (memory.usedPercent() >= 90) issues.add(String.format("内存占用 %.0f%% 偏高", memory.usedPercent()));
        if (load1 != null && load1 > cores * 2) issues.add(String.format("1 分钟负载 %.2f 偏高（%d 核）", load1, cores));
        if (legacyTemp != null && legacyTemp >= 80) issues.add("CPU 温度 " + legacyTemp + "°C 偏高");
        for (DiskTemperature disk : diskTemps) {
            if (disk.tempCelsius() >= 55) issues.add("硬盘 " + disk.label() + " 温度 " + disk.tempCelsius() + "°C 偏高");
        }
        for (DiskView disk : disks) {
            if (disk.usedPercent() >= 90) issues.add("存储 " + disk.mountPoint() + " 已用 " + disk.usedPercent() + "%");
        }
        return new HostView(cpu, memory, load1, uptime, legacyTemp, cores, cpuModel, cpuMhz,
                cpuTemp, diskTemps, ambient, disks, issues.isEmpty(), issues);
    }

    /** 采样两次 /proc/stat 计算区间 CPU 占用率。 */
    private Double cpuUsage() {
        long[] first = readCpu();
        if (first == null) return null;
        try {
            Thread.sleep(400);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }
        long[] second = readCpu();
        if (second == null) return null;
        long total = 0;
        for (int i = 0; i < Math.min(first.length, second.length); i++) total += second[i] - first[i];
        if (total <= 0) return null;
        long idle = (second[3] - first[3])
                + (second.length > 4 && first.length > 4 ? second[4] - first[4] : 0); // idle + iowait
        return 100.0 * (total - idle) / total;
    }

    private long[] readCpu() {
        if (!Files.isReadable(PROC_STAT)) return null;
        try (Stream<String> lines = Files.lines(PROC_STAT)) {
            return lines.filter(line -> line.startsWith("cpu "))
                    .findFirst()
                    .map(line -> {
                        String[] tokens = line.trim().split("\\s+");
                        long[] values = new long[Math.max(5, tokens.length - 1)];
                        for (int i = 1; i < tokens.length; i++) values[i - 1] = Long.parseLong(tokens[i]);
                        return values;
                    })
                    .orElse(null);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private MemoryView memory() {
        long totalKb = 0;
        long availableKb = 0;
        if (Files.isReadable(PROC_MEMINFO)) {
            try (Stream<String> lines = Files.lines(PROC_MEMINFO)) {
                for (String line : (Iterable<String>) lines::iterator) {
                    if (line.startsWith("MemTotal:")) totalKb = parseKb(line);
                    else if (line.startsWith("MemAvailable:")) availableKb = parseKb(line);
                }
            } catch (IOException ignored) {
                // 读取失败按 0 处理，前端显示 0%。
            }
        }
        long usedKb = Math.max(0, totalKb - availableKb);
        double percent = totalKb > 0 ? 100.0 * usedKb / totalKb : 0;
        return new MemoryView(totalKb * 1024, usedKb * 1024, availableKb * 1024, percent);
    }

    private long parseKb(String line) {
        String[] tokens = line.split("\\s+");
        try {
            return tokens.length > 1 ? Long.parseLong(tokens[1]) : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private Double loadAverage1m() {
        if (!Files.isReadable(PROC_LOADAVG)) return null;
        try (Stream<String> lines = Files.lines(PROC_LOADAVG)) {
            return lines.findFirst().map(line -> Double.parseDouble(line.trim().split("\\s+")[0])).orElse(null);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private Long uptimeSeconds() {
        if (!Files.isReadable(PROC_UPTIME)) return null;
        try (Stream<String> lines = Files.lines(PROC_UPTIME)) {
            return lines.findFirst().map(line -> (long) Double.parseDouble(line.trim().split("\\s+")[0])).orElse(null);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /** CPU 型号：/proc/cpuinfo 首个 model name，清理 (R)/(TM) 与多余空格；读不到返回 null。 */
    private String cpuModel() {
        if (!Files.isReadable(PROC_CPUINFO)) return null;
        try (Stream<String> lines = Files.lines(PROC_CPUINFO)) {
            return lines.filter(line -> line.startsWith("model name"))
                    .findFirst()
                    .map(line -> {
                        int colon = line.indexOf(':');
                        String raw = colon >= 0 ? line.substring(colon + 1) : line;
                        return raw.replace("(R)", "").replace("(TM)", "").replace("(tm)", "")
                                .replaceAll("\\s+", " ").trim();
                    })
                    .filter(s -> !s.isEmpty())
                    .orElse(null);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /** CPU 实时频率：/proc/cpuinfo 各核 cpu MHz 取平均（MHz）；读不到返回 null。 */
    private Integer cpuMhz() {
        if (!Files.isReadable(PROC_CPUINFO)) return null;
        List<Double> values = new ArrayList<>();
        try (Stream<String> lines = Files.lines(PROC_CPUINFO)) {
            lines.filter(line -> line.startsWith("cpu MHz")).forEach(line -> {
                int colon = line.indexOf(':');
                if (colon < 0) return;
                try {
                    values.add(Double.parseDouble(line.substring(colon + 1).trim()));
                } catch (NumberFormatException ignored) {
                    // 单行解析失败跳过。
                }
            });
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        if (values.isEmpty()) return null;
        return (int) Math.round(values.stream().mapToDouble(Double::doubleValue).average().orElse(0));
    }

    /** CPU 核心温度：coretemp hwmon 的每核 temp*_input（带 label），含 Package 与最高温。 */
    private CpuTemperature cpuTemperature() {
        Path dir = findHwmon("coretemp");
        if (dir == null) return null;
        List<CoreTemp> cores = new ArrayList<>();
        Integer pkg = null;
        int max = Integer.MIN_VALUE;
        for (TempReading reading : readTemps(dir)) {
            int celsius = reading.millidegrees() / 1000;
            max = Math.max(max, celsius);
            String label = reading.label();
            if (label != null && label.toLowerCase(Locale.ROOT).contains("package")) {
                pkg = celsius;
            } else {
                cores.add(new CoreTemp(label != null ? label : "核心 " + reading.index(), celsius));
            }
        }
        if (max == Integer.MIN_VALUE) return null;
        return new CpuTemperature(pkg, max, cores);
    }

    /** 硬盘温度：所有 drivetemp hwmon，映射到块设备名（sda 等）；USB 桥接盘通常无 drivetemp，自然缺席。 */
    private List<DiskTemperature> diskTemperatures() {
        List<DiskTemperature> out = new ArrayList<>();
        for (Path dir : findHwmonAll("drivetemp")) {
            String device = blockDeviceName(dir);
            for (TempReading reading : readTemps(dir)) {
                int celsius = reading.millidegrees() / 1000;
                String label = device != null ? device : (reading.label() != null ? reading.label() : "磁盘");
                out.add(new DiskTemperature(device, label, celsius));
            }
        }
        return out;
    }

    /** 环境/主板温度：acpitz hwmon 首个温度传感器。 */
    private Integer ambientTemperature() {
        Path dir = findHwmon("acpitz");
        if (dir == null) return null;
        List<TempReading> readings = readTemps(dir);
        return readings.isEmpty() ? null : readings.get(0).millidegrees() / 1000;
    }

    private Path findHwmon(String name) {
        List<Path> all = findHwmonAll(name);
        return all.isEmpty() ? null : all.get(0);
    }

    private List<Path> findHwmonAll(String name) {
        List<Path> matches = new ArrayList<>();
        if (!Files.isDirectory(HWMON_ROOT)) return matches;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(HWMON_ROOT)) {
            for (Path dir : dirs) {
                if (name.equals(readTrimmed(dir.resolve("name")))) matches.add(dir);
            }
        } catch (IOException | RuntimeException ignored) {
            // sysfs 不可读时返回空，温度项隐藏。
        }
        matches.sort(Comparator.comparing(Path::getFileName));
        return matches;
    }

    private List<TempReading> readTemps(Path hwmon) {
        List<TempReading> out = new ArrayList<>();
        try (DirectoryStream<Path> inputs = Files.newDirectoryStream(hwmon, "temp*_input")) {
            for (Path input : inputs) {
                String fileName = input.getFileName().toString();
                int underscore = fileName.indexOf('_');
                if (underscore < 5) continue;
                int index;
                try {
                    index = Integer.parseInt(fileName.substring(4, underscore));
                } catch (NumberFormatException ex) {
                    continue;
                }
                Integer millidegrees = readInt(input);
                if (millidegrees == null) continue;
                String label = readTrimmed(hwmon.resolve("temp" + index + "_label"));
                out.add(new TempReading(index, label, millidegrees));
            }
        } catch (IOException | RuntimeException ignored) {
            // 单个 hwmon 读取失败不影响其余传感器。
        }
        out.sort(Comparator.comparingInt(TempReading::index));
        return out;
    }

    /** drivetemp 的 device/block/ 下即块设备名（sda）；解析不到返回 null。 */
    private String blockDeviceName(Path hwmon) {
        Path block = hwmon.resolve("device").resolve("block");
        if (!Files.isDirectory(block)) return null;
        try (DirectoryStream<Path> devices = Files.newDirectoryStream(block)) {
            for (Path device : devices) return device.getFileName().toString();
        } catch (IOException | RuntimeException ignored) {
            // 映射失败时退化为通用标签。
        }
        return null;
    }

    private String readTrimmed(Path path) {
        try {
            return Files.readString(path).trim();
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private Integer readInt(Path path) {
        String text = readTrimmed(path);
        if (text == null) return null;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private List<DiskView> disks() {
        List<DiskView> list = new ArrayList<>();
        addDisk(list, Paths.get("/"), "系统盘");
        Set<String> partitions = partitions();
        if (Files.isReadable(PROC_MOUNTS)) {
            // 同一源设备只统计一次：重复挂载点（叠挂/后缀目录）否则会让容量与盘数翻倍。
            Set<String> seenSources = new HashSet<>();
            try (Stream<String> lines = Files.lines(PROC_MOUNTS)) {
                lines.map(line -> line.split(" "))
                        .filter(parts -> parts.length > 1 && parts[1].startsWith(USB_ROOT + "/"))
                        // 只统计源分区仍在线的挂载，避免触碰失效 FUSE 挂载点挂死。
                        .filter(parts -> !parts[0].startsWith("/dev/") || partitions.contains(baseName(parts[0])))
                        .filter(parts -> seenSources.add(parts[0]))
                        .forEach(parts -> {
                            Path mount = Paths.get(parts[1]);
                            addDisk(list, mount, "外接盘 " + mount.getFileName());
                        });
            } catch (IOException ignored) {
                // 读取失败则只保留系统盘。
            }
        }
        return list;
    }

    private void addDisk(List<DiskView> list, Path path, String label) {
        try {
            FileStore store = Files.getFileStore(path);
            long total = store.getTotalSpace();
            long avail = store.getUsableSpace();
            long used = total - avail;
            int percent = total > 0 ? (int) Math.round(100.0 * used / total) : 0;
            list.add(new DiskView(path.toString(), label, total, used, avail, percent));
        } catch (IOException | RuntimeException ignored) {
            // 单块盘读取失败不影响其余盘展示。
        }
    }

    private Set<String> partitions() {
        Set<String> names = new HashSet<>();
        if (!Files.isReadable(PROC_PARTITIONS)) return names;
        try (Stream<String> lines = Files.lines(PROC_PARTITIONS)) {
            lines.map(line -> line.trim().split("\\s+"))
                    .filter(parts -> parts.length >= 4)
                    .forEach(parts -> names.add(parts[3]));
        } catch (IOException ignored) {
            // 读不到分区表时返回空集合，disks 会因此跳过外接盘而非挂死。
        }
        return names;
    }

    private String baseName(String source) {
        return source.substring(source.lastIndexOf('/') + 1);
    }

    private record TempReading(int index, String label, int millidegrees) {}

    public record CoreTemp(String label, int tempCelsius) {}

    public record CpuTemperature(Integer packageCelsius, Integer maxCelsius, List<CoreTemp> cores) {}

    public record DiskTemperature(String device, String label, int tempCelsius) {}

    public record MemoryView(long totalBytes, long usedBytes, long availableBytes, double usedPercent) {}

    public record DiskView(String mountPoint, String label, long totalBytes, long usedBytes,
                           long availBytes, int usedPercent) {}

    public record HostView(Double cpuUsagePercent, MemoryView memory, Double loadAverage1m,
                           Long uptimeSeconds, Integer temperatureCelsius, int cpuCores,
                           String cpuModel, Integer cpuMhz, CpuTemperature cpuTemperature,
                           List<DiskTemperature> diskTemperatures, Integer ambientTemperatureCelsius,
                           List<DiskView> disks, boolean healthy, List<String> issues) {}
}
