package com.smarthome.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 媒体直连票据与批量打包票据：短时效、zip 票据一次性，换取 &lt;img&gt;/&lt;video&gt;/zip 下载资格。
 * 路径解析与私有目录可见性由文件管理器以函数注入，票据自身不持有访问规则。
 */
class FsTicketService {

    private static final long TTL_SECONDS = 300;
    private static final int MAX_ZIP_FILES = 200;

    private final Function<String, Path> resolver;
    private final Function<Path, String> relOf;
    private final Supplier<Set<String>> usernameKeys;
    private final BiConsumer<String, Set<String>> accessCheck;
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, ZipTicket> zipTickets = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    FsTicketService(Function<String, Path> resolver, Function<Path, String> relOf,
                    Supplier<Set<String>> usernameKeys, BiConsumer<String, Set<String>> accessCheck) {
        this.resolver = resolver;
        this.relOf = relOf;
        this.usernameKeys = usernameKeys;
        this.accessCheck = accessCheck;
    }

    /** 供 <img>/<video> 直连的一次性票据。 */
    String issueTicket(String rel) {
        purgeExpired();
        accessCheck.accept(rel, usernameKeys.get());
        Path target = resolver.apply(rel);
        if (!Files.isRegularFile(target)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        String token = newToken();
        tickets.put(token, new Ticket(rel, Instant.now().plusSeconds(TTL_SECONDS)));
        return token;
    }

    Path requireTicket(String token) {
        Ticket ticket = token == null ? null : tickets.get(token);
        if (ticket == null || ticket.expiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "媒体票据无效或已过期");
        }
        Path path = resolver.apply(ticket.rel());
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        return path;
    }

    /** 批量下载票据：一次性，换取将多个文件打包为 zip 流式下载的资格。 */
    String issueZipTicket(List<String> rels) {
        purgeExpired();
        if (rels == null || rels.isEmpty()) throw new IllegalArgumentException("未选择文件");
        if (rels.size() > MAX_ZIP_FILES) throw new IllegalArgumentException("一次最多打包 " + MAX_ZIP_FILES + " 个文件");
        Set<String> names = usernameKeys.get();
        List<String> cleaned = new ArrayList<>();
        Set<String> dedup = new HashSet<>();
        for (String rel : rels) {
            accessCheck.accept(rel, names);
            Path target = resolver.apply(rel);
            if (!Files.isRegularFile(target)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在：" + rel);
            }
            String key = relOf.apply(target);
            if (dedup.add(key)) cleaned.add(key);
        }
        String token = newToken();
        zipTickets.put(token, new ZipTicket(List.copyOf(cleaned), Instant.now().plusSeconds(TTL_SECONDS)));
        return token;
    }

    /** 消费一次性 zip 票据，把选中文件边读边写入目标流（即 HTTP 响应体），不在内存/磁盘落地整包。
     * 媒体文件已高度压缩，zip 用 NO_COMPRESSION 仅封装，避免浪费主机 CPU。 */
    void writeZip(String token, OutputStream out) throws IOException {
        ZipTicket ticket = token == null ? null : zipTickets.remove(token);
        if (ticket == null || ticket.expiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "打包票据无效或已过期");
        }
        Set<String> usedNames = new HashSet<>();
        ZipOutputStream zip = new ZipOutputStream(out);
        zip.setLevel(Deflater.NO_COMPRESSION);
        try {
            for (String rel : ticket.rels()) {
                Path path = resolver.apply(rel);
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

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private void purgeExpired() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
        zipTickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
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

    private record Ticket(String rel, Instant expiresAt) {}

    private record ZipTicket(List<String> rels, Instant expiresAt) {}
}
