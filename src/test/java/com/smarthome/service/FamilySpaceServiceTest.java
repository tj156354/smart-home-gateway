package com.smarthome.service;

import com.smarthome.model.SharedFile;
import com.smarthome.model.SharedFolder;
import com.smarthome.repository.SharedFileRepository;
import com.smarthome.repository.SharedFolderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FamilySpaceServiceTest {
    private SharedFolderRepository folders;
    private SharedFileRepository files;
    private PermissionService permissions;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        folders = mock(SharedFolderRepository.class);
        files = mock(SharedFileRepository.class);
        permissions = mock(PermissionService.class);
    }

    private FamilySpaceService service(Path directory) {
        return new FamilySpaceService(folders, files, permissions, directory.toString(), false);
    }

    @Test
    void rejectsPathTraversalWhenResolving() {
        FamilySpaceService service = service(tempDir);
        SharedFile file = new SharedFile();
        file.setStoredName("../../etc/passwd");

        assertThatThrownBy(() -> service.resolve(file))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void createFolderDegradesWhenDirectoryUnavailable() {
        FamilySpaceService service = service(tempDir.resolve("missing-drive"));

        assertThatThrownBy(() -> service.createFolder("相册", "owner"))
                .isInstanceOf(ResponseStatusException.class)
                .matches(ex -> ((ResponseStatusException) ex).getStatusCode().value() == 503);
    }

    @Test
    void storesUploadedFileAtomicallyWithMetadata() throws IOException {
        FamilySpaceService service = service(tempDir);
        SharedFolder folder = new SharedFolder();
        folder.setId(1L);
        folder.setName("相册");
        when(folders.findById(1L)).thenReturn(Optional.of(folder));
        when(files.save(any())).thenAnswer(invocation -> {
            SharedFile saved = invocation.getArgument(0);
            saved.setId(9L);
            return saved;
        });
        Path temp = tempDir.resolve("upload.part");
        Files.writeString(temp, "hello");

        SharedFile stored = service.store(1L, "照片.JPG", "image/jpeg", temp, 5, "owner");

        assertThat(stored.getStoredName()).endsWith(".jpg").doesNotContain("照片");
        assertThat(stored.getOriginalName()).isEqualTo("照片.JPG");
        assertThat(stored.getOwnerId()).isEqualTo("owner");
        assertThat(stored.getContentType()).isEqualTo("image/jpeg");
        Path resolved = service.resolve(stored);
        assertThat(Files.exists(resolved)).isTrue();
        assertThat(Files.readString(resolved)).isEqualTo("hello");
    }

    @Test
    void deleteRejectsNonOwnerNonElevatedMember() {
        FamilySpaceService service = service(tempDir);
        SharedFile file = new SharedFile();
        file.setId(3L);
        file.setOwnerId("alice");
        file.setStoredName("photo.jpg");
        when(files.findById(3L)).thenReturn(Optional.of(file));
        when(permissions.isElevated("bob")).thenReturn(false);

        assertThatThrownBy(() -> service.deleteFile(3L, "bob"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void deleteAllowsOwner() {
        FamilySpaceService service = service(tempDir);
        SharedFile file = new SharedFile();
        file.setId(3L);
        file.setOwnerId("alice");
        file.setStoredName("photo.jpg");
        when(files.findById(3L)).thenReturn(Optional.of(file));
        when(permissions.isElevated("alice")).thenReturn(false);

        assertThatCode(() -> service.deleteFile(3L, "alice")).doesNotThrowAnyException();
    }

    @Test
    void ticketRejectsWrongItemAndUnknownToken() {
        FamilySpaceService service = service(tempDir);
        SharedFile file = new SharedFile();
        file.setId(5L);
        file.setStoredName("clip.mp4");
        when(files.findById(5L)).thenReturn(Optional.of(file));

        String token = service.issueTicket(5L);

        assertThat(service.requireTicket(token, 5L)).isSameAs(file);
        assertThatThrownBy(() -> service.requireTicket(token, 6L))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.requireTicket("bogus-token", 5L))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void rescanRemovesOrphanMetadataAndIndexesStrayFile() throws IOException {
        FamilySpaceService service = service(tempDir);
        Files.writeString(tempDir.resolve("kept.jpg"), "k");
        Files.writeString(tempDir.resolve("stray.png"), "s");

        SharedFile orphan = new SharedFile();
        orphan.setId(1L);
        orphan.setFolderId(1L);
        orphan.setStoredName("gone.jpg");
        orphan.setOriginalName("gone.jpg");
        orphan.setOwnerId("alice");
        SharedFile kept = new SharedFile();
        kept.setId(2L);
        kept.setFolderId(1L);
        kept.setStoredName("kept.jpg");
        kept.setOriginalName("kept.jpg");
        kept.setOwnerId("alice");

        when(permissions.isElevated("owner")).thenReturn(true);
        when(files.findAll()).thenReturn(List.of(orphan, kept), List.of(kept));
        when(folders.findByName(FamilySpaceService.UNORGANIZED_FOLDER)).thenReturn(Optional.empty());
        when(folders.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(files.save(any())).thenAnswer(invocation -> {
            SharedFile saved = invocation.getArgument(0);
            saved.setId(100L);
            return saved;
        });

        Map<String, Object> result = service.rescan("owner");

        assertThat(result.get("removed")).isEqualTo(1);
        assertThat(result.get("added")).isEqualTo(1);
    }
}
