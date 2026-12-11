package com.smarthome.controller;

import com.smarthome.service.AlbumIndexService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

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

    @GetMapping("/scenes")
    public List<AlbumIndexService.SceneBucket> scenes() {
        return album.sceneBuckets();
    }

    /** 按地点、相似组或场景取照片：place / group / scene 三选一。 */
    @GetMapping("/photos")
    public List<AlbumIndexService.AlbumPhoto> photos(@RequestParam(required = false) String place,
                                                     @RequestParam(required = false) Integer group,
                                                     @RequestParam(required = false) String scene) {
        if (place != null) return album.photosByPlace(place);
        if (group != null) return album.photosByGroup(group);
        if (scene != null) return album.photosByScene(scene);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "需指定 place、group 或 scene");
    }

    @GetMapping("/status")
    public AlbumIndexService.AlbumStatus status() {
        return album.status();
    }

    /** 「其他地点」按目录归集：一次看清哪些目录整批无定位，便于整组归置。 */
    @GetMapping("/unplaced")
    public List<AlbumIndexService.DirBucket> unplacedByDir() {
        return album.unplacedByDir();
    }

    /**
     * 人工批量指定地点。rels 与 dir 二选一：给 dir 则作用于该目录下所有无地点照片。
     * 写入后 place_source='manual'，重索引不会覆盖。
     */
    @PostMapping("/place")
    public Map<String, Object> assignPlace(@RequestBody PlaceRequest request) {
        if (request.place() == null || request.place().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "place 不能为空");
        }
        List<String> rels = request.rels();
        if ((rels == null || rels.isEmpty()) && request.dir() != null) {
            rels = album.unplacedRelsInDir(request.dir());
        }
        if (rels == null || rels.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "需提供 rels 或 dir");
        }
        int updated = album.assignPlace(rels, request.place());
        return Map.of("updated", updated, "place", request.place().trim());
    }

    public record PlaceRequest(List<String> rels, String place, String dir) {}
}