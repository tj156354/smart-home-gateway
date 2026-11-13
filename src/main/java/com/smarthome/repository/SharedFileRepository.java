package com.smarthome.repository;

import com.smarthome.model.SharedFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SharedFileRepository extends JpaRepository<SharedFile, Long> {
    List<SharedFile> findByFolderIdOrderByCreatedAtDesc(Long folderId);
}
