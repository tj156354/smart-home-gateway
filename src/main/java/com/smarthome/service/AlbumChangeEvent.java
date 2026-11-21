package com.smarthome.service;

import java.util.List;
import java.util.Map;

/**
 * 文件变更事件：FileBrowserService 在上传/移动/删除/恢复后发布，AlbumIndexService 异步监听做增量索引，
 * 用 Spring 事件解耦避免 FileBrowserService↔AlbumIndexService 循环依赖。
 * UPLOAD/DELETE/RESTORE 用 rels（DELETE 对文件夹按前缀连带后代）；MOVE 用 moves（旧 rel→新 rel，文件夹按前缀迁移）。
 */
public record AlbumChangeEvent(Type type, List<String> rels, Map<String, String> moves) {

    public enum Type { UPLOAD, MOVE, DELETE, RESTORE }

    public static AlbumChangeEvent upload(List<String> rels) {
        return new AlbumChangeEvent(Type.UPLOAD, rels, Map.of());
    }

    public static AlbumChangeEvent delete(List<String> rels) {
        return new AlbumChangeEvent(Type.DELETE, rels, Map.of());
    }

    public static AlbumChangeEvent restore(List<String> rels) {
        return new AlbumChangeEvent(Type.RESTORE, rels, Map.of());
    }

    public static AlbumChangeEvent move(Map<String, String> moves) {
        return new AlbumChangeEvent(Type.MOVE, List.of(), moves);
    }
}