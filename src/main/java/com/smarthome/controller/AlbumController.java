package com.smarthome.controller;

import com.smarthome.service.AlbumIndexService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * 相册分类 API（地点/相似分组）。挂在 /api/fs 下沿用既有 JWT 鉴权；
 * 查询按当前用户可见性过滤（他人私有文件夹照片不计入），索引本身由后台作业建立。
 */
@RestController
@RequestMapping("/api/fs/album")
public class AlbumController {

    private final AlbumIndexService album;

    public AlbumController(AlbumIndexService album) {
        this.album = album;
    }

    @GetMapping("/places")
    public List<AlbumIndexService.PlaceBucket> places() {
        return album.places();
    }

    @GetMapping("/similar")
    public List<AlbumIndexService.GroupBucket> similar() {
        return album.similarGroups();
    }

    /** 按地点或相似组取照片：place 与 group 二选一。 */
    @GetMapping("/photos")
    public List<AlbumIndexService.AlbumPhoto> photos(@RequestParam(required = false) String place,
                                                     @RequestParam(required = false) Integer group) {
        if (place != null) return album.photosByPlace(place);
        if (group != null) return album.photosByGroup(group);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "需指定 place 或 group");
    }

    @GetMapping("/status")
    public AlbumIndexService.AlbumStatus status() {
        return album.status();
    }
}