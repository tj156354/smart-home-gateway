package com.smarthome.repository;

import com.smarthome.model.TreeNode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TreeNodeRepository extends JpaRepository<TreeNode, Long> {
    List<TreeNode> findAllByOrderByParentIdAscSortOrderAscNameAsc();
    List<TreeNode> findByParentIdOrderBySortOrderAscNameAsc(Long parentId);
    boolean existsByEntityId(String entityId);
    boolean existsByParentId(Long parentId);
}
