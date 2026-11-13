package com.smarthome.controller;

import com.smarthome.service.AuditService;
import com.smarthome.service.ConfigBackupService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/config")
@PreAuthorize("hasRole('MASTER')")
public class ConfigBackupController {
    private final ConfigBackupService backups;
    private final AuditService audit;

    public ConfigBackupController(ConfigBackupService backups, AuditService audit) {
        this.backups = backups;
        this.audit = audit;
    }

    @GetMapping("/export")
    public ConfigBackupService.ConfigSnapshot exportConfig(Authentication authentication) {
        ConfigBackupService.ConfigSnapshot snapshot = backups.exportConfig();
        audit.record(authentication.getName(), "CONFIG_EXPORT", "configuration", null, true);
        return snapshot;
    }

    @PostMapping("/import")
    public ConfigBackupService.ImportResult importConfig(
            @RequestBody ConfigBackupService.ConfigSnapshot snapshot, Authentication authentication) {
        ConfigBackupService.ImportResult result = backups.importConfig(snapshot, authentication.getName());
        audit.record(authentication.getName(), "CONFIG_IMPORT", "configuration", result.toString(), true);
        return result;
    }

    @GetMapping("/backups")
    public List<ConfigBackupService.BackupInfo> databaseBackups() {
        return backups.listDatabaseBackups();
    }

    @PostMapping("/backups")
    public ConfigBackupService.BackupInfo createDatabaseBackup(Authentication authentication) {
        ConfigBackupService.BackupInfo result = backups.createDatabaseBackup();
        audit.record(authentication.getName(), "DATABASE_BACKUP", result.filename(),
                "bytes=" + result.bytes(), true);
        return result;
    }
}
