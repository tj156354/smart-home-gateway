package com.smarthome.service;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 主机（N1）健康度监测：CPU、内存、负载、运行时长、温度与各存储空间占用。
 * 数据来自 /proc 与 /sys：CPU/内存/负载/uptime 不随容器命名空间隔离，容器内读到的是宿主机真实值；
 * 存储统计 eMMC 根分区与 /mnt/usb 下每块在线外接盘。
 */
@Service
public class HostMonitorService {
    private static final Path PROC_STAT = Paths.get("/proc/stat");
    private static final Path PROC_MEMINFO = Paths.get("/proc/meminfo");
    private static final Path PROC_LOADAVG = Paths.get("/proc/loadavg");
    private static final Path PROC_UPTIME = Paths.get("/proc/uptime");
    private static final Path PROC_PARTITIONS = Paths.get("/proc/partitions");
    private static final Path PROC_MOUNTS = Paths.get("/proc/mounts");
    private static final Path USB_ROOT = Paths.get("/mnt/usb");
    private static final Path THERMAL = Paths.get("/sys/class/thermal/thermal_zone0/temp");

    public HostView snapshot() {
        Double cpu = cpuUsage();
        MemoryView memory = memory();
        Double load1 = loadAverage1m();
        Long uptime = uptimeSeconds();
        Integer temp = temperature();
        List<DiskView> disks = disks();
        int cores = Runtime.getRuntime().availableProcessors();

        List<String> issues = new ArrayList<>();
        if (cpu != null && cpu >= 90) issues.add(String.format("CPU 占用 %.0f%% 偏高", cpu));
        if (memory.usedPercent() >= 90) issues.add(String.format("内存占用 %.0f%% 偏高", memory.usedPercent()));
        if (load1 != null && load1 > cores * 2) issues.add(String.format("1 分钟负载 %.2f 偏高（%d 核）", load1, cores));
        if (temp != null && temp >= 80) issues.add("CPU 温度 " + temp + "°C 偏高");
        for (DiskView disk : disks) {
            if (disk.usedPercent() >= 90) issues.add("存储 " + disk.mountPoint() + " 已用 " + disk.usedPercent() + "%");
        }
        return new HostView(cpu, memory, load1, uptime, temp, cores, disks, issues.isEmpty(), issues);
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
        return new MemoryView(totalKb * 1024, usedKb * 1024, percent);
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

    /** 温度读不到（容器无该 sysfs）时返回 null，前端不展示该项。 */
    private Integer temperature() {
        if (!Files.isReadable(THERMAL)) return null;
        try {
            return Integer.parseInt(Files.readString(THERMAL).trim()) / 1000;
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private List<DiskView> disks() {
        List<DiskView> list = new ArrayList<>();
        addDisk(list, Paths.get("/"), "系统盘 eMMC");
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

    public record MemoryView(long totalBytes, long usedBytes, double usedPercent) {}

    public record DiskView(String mountPoint, String label, long totalBytes, long usedBytes,
                           long availBytes, int usedPercent) {}

    public record HostView(Double cpuUsagePercent, MemoryView memory, Double loadAverage1m,
                           Long uptimeSeconds, Integer temperatureCelsius, int cpuCores,
                           List<DiskView> disks, boolean healthy, List<String> issues) {}
}
