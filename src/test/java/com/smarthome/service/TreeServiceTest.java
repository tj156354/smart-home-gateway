package com.smarthome.service;

import com.smarthome.model.TreeNode;
import com.smarthome.model.TreeNodeType;
import com.smarthome.repository.HaEntityRepository;
import com.smarthome.repository.TreeNodeRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TreeServiceTest {
    @Test
    void rejectsMovingNodeBelowItsDescendant() {
        TreeNodeRepository nodes = mock(TreeNodeRepository.class);
        HaEntityRepository entities = mock(HaEntityRepository.class);
        PermissionService permissions = mock(PermissionService.class);
        TreeService service = new TreeService(nodes, entities, permissions);

        TreeNode child = new TreeNode();
        child.setId(2L);
        child.setParentId(1L);
        when(nodes.existsById(2L)).thenReturn(true);
        when(nodes.findById(2L)).thenReturn(Optional.of(child));

        TreeNode root = new TreeNode();
        root.setId(1L);
        root.setParentId(2L);
        root.setName("照明");
        root.setNodeType(TreeNodeType.CATEGORY);

        assertThatThrownBy(() -> service.save(root))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("子节点");
    }
}
