package com.smarthome.service;

import com.smarthome.model.*;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.repository.TreeNodeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class TreeService {
    private final TreeNodeRepository nodes;
    private final HaEntityRepository entities;
    private final PermissionService permissions;

    public TreeService(TreeNodeRepository nodes, HaEntityRepository entities, PermissionService permissions) {
        this.nodes = nodes;
        this.entities = entities;
        this.permissions = permissions;
    }

    public List<TreeNode> visibleTree(String username) {
        List<TreeNode> all = nodes.findAllByOrderByParentIdAscSortOrderAscNameAsc();
        if (permissions.isElevated(username)) return all;
        Set<Long> visibleIds = new HashSet<>();
        Map<Long, TreeNode> byId = new HashMap<>();
        all.forEach(node -> byId.put(node.getId(), node));
        for (TreeNode node : all) {
            boolean allowed = permissions.canView(username, PermissionTarget.NODE, String.valueOf(node.getId()))
                    || (node.getEntityId() != null && permissions.canView(username, PermissionTarget.ENTITY, node.getEntityId()));
            if (allowed) {
                TreeNode current = node;
                while (current != null && visibleIds.add(current.getId())) current = byId.get(current.getParentId());
            }
        }
        return all.stream().filter(node -> visibleIds.contains(node.getId())).toList();
    }

    public TreeNode save(TreeNode input) {
        if (input.getParentId() != null && !nodes.existsById(input.getParentId())) {
            throw new IllegalArgumentException("父节点不存在");
        }
        if (input.getName() == null || input.getName().isBlank() || input.getNodeType() == null) {
            throw new IllegalArgumentException("节点名称和类型不能为空");
        }
        if (input.getId() != null && Objects.equals(input.getId(), input.getParentId())) {
            throw new IllegalArgumentException("节点不能作为自己的父节点");
        }
        Long ancestorId = input.getParentId();
        Set<Long> visited = new HashSet<>();
        while (ancestorId != null && visited.add(ancestorId)) {
            if (Objects.equals(ancestorId, input.getId())) throw new IllegalArgumentException("不能将节点移动到自己的子节点");
            ancestorId = nodes.findById(ancestorId).map(TreeNode::getParentId).orElse(null);
        }
        input.setName(input.getName().trim());
        return nodes.save(input);
    }

    public void delete(Long id) {
        if (nodes.existsByParentId(id)) throw new IllegalStateException("请先删除或移动子节点");
        nodes.deleteById(id);
    }

    @Transactional
    public List<TreeNode> seedSuggestions() {
        if (nodes.count() > 0) return nodes.findAllByOrderByParentIdAscSortOrderAscNameAsc();
        Map<String, TreeNode> roots = new LinkedHashMap<>();
        roots.put("light", root("照明", "bulb", 10));
        roots.put("cover", root("窗帘", "blinds", 20));
        roots.put("camera", root("安防", "camera", 30));
        roots.put("sensor", root("环境", "gauge", 40));
        roots.put("vacuum", root("电器", "robot", 50));
        roots.put("other", root("其他", "apps", 60));
        roots.replaceAll((key, value) -> nodes.save(value));
        int order = 0;
        for (HaEntity entity : entities.findByVisibleTrueOrderBySortOrderAscNameAsc()) {
            if (nodes.existsByEntityId(entity.getEntityId())) continue;
            TreeNode parent = roots.getOrDefault(entity.getDomain(), roots.get("other"));
            TreeNode leaf = new TreeNode();
            leaf.setParentId(parent.getId());
            leaf.setName(entity.getDisplayName() == null ? entity.getName() : entity.getDisplayName());
            leaf.setNodeType(TreeNodeType.FEATURE);
            leaf.setEntityId(entity.getEntityId());
            leaf.setDeviceId(entity.getDeviceId());
            leaf.setSortOrder(order++);
            nodes.save(leaf);
        }
        return nodes.findAllByOrderByParentIdAscSortOrderAscNameAsc();
    }

    private TreeNode root(String name, String icon, int order) {
        TreeNode node = new TreeNode();
        node.setName(name);
        node.setIcon(icon);
        node.setNodeType(TreeNodeType.CATEGORY);
        node.setSortOrder(order);
        return node;
    }
}
