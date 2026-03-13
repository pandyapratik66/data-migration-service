package com.example.migration.service;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
public class HierarchicalMigrationService {

    private final JdbcTemplate jdbcTemplate;
    private final SubTaskWorker subTaskWorker;
    // Cap thread pool at 15 to stay under the 20 connection limit
    private final ExecutorService workerPool = Executors.newFixedThreadPool(15);

    public HierarchicalMigrationService(JdbcTemplate jdbcTemplate, SubTaskWorker subTaskWorker) {
        this.jdbcTemplate = jdbcTemplate;
        this.subTaskWorker = subTaskWorker;
    }

    /**
     * Executes the data migration across all config_names using multiple threads safely.
     * ShedLock guarantees only 1 of the 3 instances runs this.
     */
    @SchedulerLock(name = "DataMigrationLock", lockAtMostFor = "15m", lockAtLeastFor = "1m")
    public void startMigration() {
        log.info("Starting High-Performance Hierarchical Data Migration...");
        long globalStart = System.currentTimeMillis();

        try {
            // 1. Get all distinct configs
            List<String> configs = jdbcTemplate.queryForList(
                    "SELECT DISTINCT config_name FROM staging_table", String.class);
            log.info("Found {} distinct configs in staging table.", configs.size());

            List<Callable<Void>> allTasks = new ArrayList<>();

            // 2. Iterate configs and create small sub-partitions
            for (String configName : configs) {
                allTasks.addAll(createSubTasksForConfig(configName));
            }

            log.info("Dispatching {} total sub-tasks to the worker pool...", allTasks.size());

            // 3. Execute all sub-tasks concurrently across the restricted worker pool
            workerPool.invokeAll(allTasks);

            log.info("Migration Complete! Processed entirely in {} ms.", 
                    (System.currentTimeMillis() - globalStart));

        } catch (InterruptedException e) {
            log.error("Migration was interrupted!", e);
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("Fatal error during hierarchical migration.", e);
        }
    }

    private List<Callable<Void>> createSubTasksForConfig(String configName) {
        List<Callable<Void>> tasks = new ArrayList<>();

        // Find boundaries FOR THIS CONFIG ONLY
        String rangeSql = "SELECT MIN(id) as min_id, MAX(id) as max_id FROM staging_table WHERE config_name = ?";
        Map<String, Object> range = jdbcTemplate.queryForMap(rangeSql, configName);

        if (range.get("min_id") == null) {
            log.warn("Config [{}] yielded no records.", configName);
            return tasks;
        }

        long minId = ((Number) range.get("min_id")).longValue();
        long maxId = ((Number) range.get("max_id")).longValue();

        log.info("Config [{}] ID range is [{} to {}]", configName, minId, maxId);

        // Define sub-chunk size. The JVM heap never holds more than ChunkSize * Workers records.
        long chunkSize = 5000;
        long currentMin = minId;

        // Slice the config space into small chunks
        while (currentMin <= maxId) {
            long currentMax = currentMin + chunkSize;

            // Final references required for Java lambdas
            final long start = currentMin;
            final long end = currentMax;

            tasks.add(() -> {
                subTaskWorker.processSubPartition(configName, start, end);
                return null;
            });
            
            currentMin = currentMax;
        }

        return tasks;
    }
}
