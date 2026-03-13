# High Performance Data Migration Service (Java 11 / Spring Boot 2.7)

This project is a highly optimized, multi-threaded database migration application designed to move 1,000,000 records between Postgres tables securely in under 5 minutes, under severe resource constraints (4GB JVM Heap, 20 max DB Connections).

## Core Architecture

This application utilizes **Hierarchical Data Partitioning** to defend against data skew, and **JDBC Batched Streams** to ensure the JVM Heap never exceeds a flat footprint.

1. **Config Level Profiling**: `HierarchicalMigrationService` iterates through distinct business configurations.
2. **Numeric Sub-slicing**: For each config, it finds the ID boundaries and mathematically slices them into chunks of 5,000 records.
3. **Thread Pool Submissions**: Each chunk creates a worker Task submitted to an `ExecutorService` (capped at 15 threads).
4. **Isolated Zero-List Execution**: Each worker thread receives its own Postgres connection, streams 5,000 records at `1,000 fetch-size` via `queryForStream`, and atomically flushes `executeBatch()` statements simultaneously to the `main_table` and `outbox_table` (to be later transported to JetStream via CDC or polling).

## System Requirements
- Java 11+
- Maven 3.6+
- PostgreSQL 12+ (ensure `rewriteBatchedStatements=true` is used in the JDBC URL).

## Running the Application
Ensure the Postgres Database is running and the credentials in `src/main/resources/application.yml` match.

```bash
mvn clean install
java -jar target/data-migration-service-1.0.0-SNAPSHOT.jar
```

## Triggering the Migration
Once the Spring application starts, trigger the migration engine asynchronously:

```bash
curl -X POST http://localhost:8080/api/migration/start
```

Alternatively, you can visit the Swagger interface: `http://localhost:8080/swagger-ui/`

## Data Flow Diagram

```mermaid
sequenceDiagram
    participant API as Trigger API (Swagger)
    participant Master as HierarchicalMigrationService (15-ThreadPool)
    participant Worker as SubTaskWorker (1 Chunk)
    participant DB as Postgres (Hikari 20-Max Size)

    API->>Master: POST /start
    Master->>DB: acquire ShedLock (Leader Election)
    Master->>DB: SELECT DISTINCT config_name
    
    loop Every Config Name
        Master->>DB: SELECT MIN(id), MAX(id) WHERE config = X
        Master->>Master: Chop into 5,000-record Sub-tasks
    end

    Master->>Worker: Submit Task [Config=A, Start=1, End=5000]
    Master->>Worker: Submit Task [Config=A, Start=5001, End=10000]

    loop Every 1000 records (Stream iteration inside Worker)
        Worker->>DB: Stream Postgres Cursor (FetchSize=1000)
        Worker->>DB: .addBatch() to Main Table
        Worker->>DB: .addBatch() to Outbox Table
        Worker->>DB: executeBatch() & clearBatch()
    end
    
    Note over Worker,DB: End of Sub-task Transaction. 15 workers execute this in parallel.
```

## Setup Rules

Make sure you deploy the following tables in your Postgres database to run this application:
1. `shedlock` (Required by the ShedLock configuration)
2. `staging_table`
3. `main_table`
4. `outbox_table`

Indexes:
Ensure you create a composite index on `(config_name, id)` on the `staging_table` so the worker threads can fetch their respective ID ranges in index-only scans.
