package com.example.migration.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

@Slf4j
@Service
public class SubTaskWorker {

    private final DataSource dataSource;

    public SubTaskWorker(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Executes the actual data movement for a single sub-chunk of a config.
     * Transactional boundary ensures this exact chunk commits atomically.
     */
    @Transactional
    public void processSubPartition(String configName, long startId, long endId) {
        long startTime = System.currentTimeMillis();
        
        // Postgres index-only scan (must have composite index on config_name, id)
        String stagingSql = "SELECT id, config_name, data_payload FROM staging_table " +
                            "WHERE config_name = ? AND id >= ? AND id < ?";
        
        String mainSql = "INSERT INTO main_table (source_id, config_name, data_payload) VALUES (?, ?, ?)";
        String outboxSql = "INSERT INTO outbox_table (aggregate_id, config_name, event_type, payload) " +
                           "VALUES (?, ?, 'DATA_MIGRATED', ?::jsonb)";

        // 1. Thread-local connection and statements (Thread Safe)
        try (Connection conn = dataSource.getConnection();
             PreparedStatement psRead = conn.prepareStatement(stagingSql);
             PreparedStatement psMain = conn.prepareStatement(mainSql);
             PreparedStatement psOutbox = conn.prepareStatement(outboxSql)) {

            // Bind reader parameters
            psRead.setString(1, configName);
            psRead.setLong(2, startId);
            psRead.setLong(3, endId);
            
            // 2. Memory protection: Stream from Postgres in small chunks
            psRead.setFetchSize(1000); 

            try (ResultSet rs = psRead.executeQuery()) {
                int counter = 0;
                int batchSize = 1000;

                // 3. Stateless mapping logic
                while (rs.next()) {
                    long id = rs.getLong("id");
                    String config = rs.getString("config_name");
                    String payload = rs.getString("data_payload");

                    // Map to Main insert
                    psMain.setLong(1, id);
                    psMain.setString(2, config);
                    psMain.setString(3, payload);
                    psMain.addBatch();

                    // Map to Outbox insert (Event intended for JetStream)
                    String jsonEvent = String.format("{\"id\":%d, \"config\":\"%s\", \"action\":\"migrated\"}", id, config);
                    psOutbox.setLong(1, id);
                    psOutbox.setString(2, config);
                    psOutbox.setString(3, jsonEvent);
                    psOutbox.addBatch();

                    // 4. Time to flush to network
                    if (++counter % batchSize == 0) {
                        psMain.executeBatch();
                        psOutbox.executeBatch();
                        
                        // Clear driver memory arrays to prevent Heap pollution
                        psMain.clearBatch();
                        psOutbox.clearBatch();
                    }
                }

                // 5. Flush any leftover records completely
                if (counter % batchSize != 0) {
                    psMain.executeBatch();
                    psOutbox.executeBatch();
                }

                log.info("Finished chunk for [{}] ID range [{} - {}]. Processed {} records in {} ms.", 
                        configName, startId, endId, counter, (System.currentTimeMillis() - startTime));
            }

        } catch (Exception e) {
            log.error("Failed to process sub-chunk for [{}] IDs [{} - {}]", configName, startId, endId, e);
            throw new RuntimeException("Migration failed for sub-chunk", e);
        }
    }
}
