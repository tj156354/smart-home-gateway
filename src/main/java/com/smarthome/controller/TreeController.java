package com.smarthome.controller;

import com.smarthome.model.TreeNode;
import com.smarthome.service.TreeService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/tree")
public class TreeController {
    private final TreeService tree;

    public TreeController(TreeService tree) {
        this.tree = tree;
    }

    @GetMapping
    public List<TreeNode> get(Authentication authentication) {
        return tree.visibleTree(authentication.getName());
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public TreeNode create(@RequestBody TreeNode node) {
        node.setId(null);
        return tree.save(node);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public TreeNode update(@PathVariable Long id, @RequestBody TreeNode node) {
        node.setId(id);
        return tree.save(node);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public void delete(@PathVariable Long id) {
        tree.delete(id);
    }

    @PostMapping("/suggestions")
    @PreAuthorize("hasAnyRole('MASTER','ADMIN')")
    public List<TreeNode> suggestions() {
        return tree.seedSuggestions();
    }
}
