package com.smarthome.repository;

import com.smarthome.model.SharedFolder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SharedFolderRepository extends JpaRepository<SharedFolder, Long> {
    List<SharedFolder> findAllByOrderBySortOrderAscNameAsc();
    Optional<SharedFolder> findByName(String name);
    boolean existsByName(String name);
}
