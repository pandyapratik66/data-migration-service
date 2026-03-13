package com.example.migration.controller;

import com.example.migration.service.HierarchicalMigrationService;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/migration")
@RequiredArgsConstructor
@Api(tags = "Data Migration API")
public class MigrationController {

    private final HierarchicalMigrationService migrationService;

    @PostMapping("/start")
    @ApiOperation("Triggers the 1-Million record partitioned DB Migration")
    public ResponseEntity<String> triggerMigration() {
        // Run asynchronously so UI doesn't block while waiting for ~3-5 mins
        new Thread(migrationService::startMigration, "MigrationTriggerThread").start();
        
        return ResponseEntity.ok("Migration triggered successfully! Check application logs for progress.");
    }
}
