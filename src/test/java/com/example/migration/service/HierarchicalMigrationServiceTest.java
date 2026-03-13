package com.example.migration.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HierarchicalMigrationServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private SubTaskWorker subTaskWorker;

    private HierarchicalMigrationService migrationService;

    @BeforeEach
    void setUp() {
        migrationService = new HierarchicalMigrationService(jdbcTemplate, subTaskWorker);
    }

    @Test
    void testStartMigration_WithValidConfigs_ShouldDivideIntoChunks() {
        // Arrange: Mock Data
        List<String> configs = Arrays.asList("config_a", "config_b");
        when(jdbcTemplate.queryForList(anyString(), eq(String.class))).thenReturn(configs);

        // config_a: 1 to 10000 -> 2 chunks of 5000: [1-5001, 5001-10001]
        when(jdbcTemplate.queryForMap(anyString(), eq("config_a")))
                .thenReturn(Map.of("min_id", 1L, "max_id", 10000L));

        // config_b: 20000 to 22000 -> 1 chunk: [20000-25000]
        when(jdbcTemplate.queryForMap(anyString(), eq("config_b")))
                .thenReturn(Map.of("min_id", 20000L, "max_id", 22000L));

        // Act
        migrationService.startMigration();

        // Assert
        verify(jdbcTemplate).queryForList(anyString(), eq(String.class));
        verify(jdbcTemplate, times(2)).queryForMap(anyString(), anyString());

        // Capture arguments sent to subTaskWorker
        ArgumentCaptor<String> configCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Long> startCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> endCaptor = ArgumentCaptor.forClass(Long.class);

        verify(subTaskWorker, times(3)).processSubPartition(configCaptor.capture(), startCaptor.capture(), endCaptor.capture());

        List<String> capturedConfigs = configCaptor.getAllValues();
        List<Long> capturedStarts = startCaptor.getAllValues();
        List<Long> capturedEnds = endCaptor.getAllValues();

        // config_a chunk 1
        assertEquals("config_a", capturedConfigs.get(0));
        assertEquals(1L, capturedStarts.get(0));
        assertEquals(5001L, capturedEnds.get(0));

        // config_a chunk 2
        assertEquals("config_a", capturedConfigs.get(1));
        assertEquals(5001L, capturedStarts.get(1));
        assertEquals(10001L, capturedEnds.get(1));

        // config_b chunk 1
        assertEquals("config_b", capturedConfigs.get(2));
        assertEquals(20000L, capturedStarts.get(2));
        assertEquals(25000L, capturedEnds.get(2));
    }

    @Test
    void testStartMigration_WithEmptyConfig_ShouldSkip() {
        // Arrange
        when(jdbcTemplate.queryForList(anyString(), eq(String.class))).thenReturn(Collections.singletonList("config_empty"));
        when(jdbcTemplate.queryForMap(anyString(), eq("config_empty")))
                .thenReturn(Collections.singletonMap("min_id", null));

        // Act
        migrationService.startMigration();

        // Assert
        verify(subTaskWorker, never()).processSubPartition(anyString(), anyLong(), anyLong());
    }
}
