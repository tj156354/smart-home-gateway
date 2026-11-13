package com.smarthome.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@NoArgsConstructor
@Table(name = "shared_files", indexes = @Index(name = "idx_shared_file_folder", columnList = "folderId"))
public class SharedFile {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long folderId;

    @Column(nullable = false, length = 255)
    private String originalName;

    @Column(nullable = false, length = 255, unique = true)
    private String storedName;

    @Column(nullable = false)
    private long size;

    @Column(nullable = false, length = 120)
    private String contentType = "application/octet-stream";

    @Column(nullable = false, length = 64)
    private String ownerId;

    @Column(length = 64)
    private String ownerName;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
