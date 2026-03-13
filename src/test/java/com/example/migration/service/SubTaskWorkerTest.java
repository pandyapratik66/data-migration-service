package com.example.migration.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SubTaskWorkerTest {

    @Mock
    private DataSource dataSource;

    @Mock
    private Connection connection;

    @Mock
    private PreparedStatement psRead;
    @Mock
    private PreparedStatement psMain;
    @Mock
    private PreparedStatement psOutbox;

    @Mock
    private ResultSet rs;

    private SubTaskWorker worker;

    @BeforeEach
    void setUp() throws Exception {
        worker = new SubTaskWorker(dataSource);
    }

    @Test
    void testProcessSubPartition_WithMockData_VerifiesBatchInserts() throws Exception {
        // Arrange
        when(dataSource.getConnection()).thenReturn(connection);

        // Mock statement assignments
        when(connection.prepareStatement(startsWith("SELECT id, config_name, data_payload"))).thenReturn(psRead);
        when(connection.prepareStatement(startsWith("INSERT INTO main_table"))).thenReturn(psMain);
        when(connection.prepareStatement(startsWith("INSERT INTO outbox_table"))).thenReturn(psOutbox);

        when(psRead.executeQuery()).thenReturn(rs);

        // Simulate reading 2 rows
        when(rs.next()).thenReturn(true, true, false);

        when(rs.getLong("id")).thenReturn(100L, 101L);
        when(rs.getString("config_name")).thenReturn("config_a");
        when(rs.getString("data_payload")).thenReturn("payload1", "payload2");

        // Act
        worker.processSubPartition("config_a", 100L, 200L);

        // Assert
        verify(psRead).setString(1, "config_a");
        verify(psRead).setLong(2, 100L);
        verify(psRead).setLong(3, 200L);
        verify(psRead).setFetchSize(1000); // Verify streaming config

        // Verify batches compiled
        verify(psMain, times(2)).addBatch();
        verify(psOutbox, times(2)).addBatch();

        // 2 items % 1000 != 0, so it flushes at the end once
        verify(psMain, times(1)).executeBatch();
        verify(psOutbox, times(1)).executeBatch();
        
        // Connections & statements closed
        verify(connection).close();
        verify(psRead).close();
        verify(psMain).close();
        verify(psOutbox).close();
        verify(rs).close();
    }
}
