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

    @GetMapping("/persons")
    public List<AlbumIndexService.PersonBucket> persons() {
        return album.persons();
    }

    /** 按地点、相似组、场景或人物取照片：place / group / scene / person 四选一。 */
    @GetMapping("/photos")
    public List<AlbumIndexService.AlbumPhoto> photos(@RequestParam(required = false) String place,
                                                     @RequestParam(required = false) Integer group,
                                                     @RequestParam(required = false) String scene,
                                                     @RequestParam(required = false) Integer person) {
        if (place != null) return album.photosByPlace(place);
        if (group != null) return album.photosByGroup(group);
        if (scene != null) return album.photosByScene(scene);
        if (person != null) return album.photosByPerson(person);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "需指定 place、group、scene 或 person");
    }

    @PostMapping("/person/rename")
    public Map<String, Object> renamePerson(@RequestBody RenameRequest request) {
        if (request.name() == null || request.name().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name 不能为空");
        }
        album.renamePerson(request.id(), request.name());
        return Map.of("id", request.id(), "name", request.name().trim());
    }

    @PostMapping("/person/merge")
    public Map<String, Object> mergePersons(@RequestBody MergeRequest request) {
        if (request.from() == request.into()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能合并到自身");
        }
        album.mergePersons(request.from(), request.into());
        return Map.of("merged", request.from(), "into", request.into());
    }

    /** 纠错：把某人物在选中照片里的脸移出；targetPersonId 缺省则新建未命名人物承接。 */
    @PostMapping("/face/reassign")
    public Map<String, Object> reassignFaces(@RequestBody ReassignRequest request) {
        if (request.rels() == null || request.rels().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rels 不能为空");
        }
        int updated = album.reassignFaces(request.personId(), request.rels(), request.targetPersonId());
        return Map.of("updated", updated);
    }

    public record RenameRequest(int id, String name) {}

    public record MergeRequest(int from, int into) {}

    public record ReassignRequest(int personId, List<String> rels, Integer targetPersonId) {}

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