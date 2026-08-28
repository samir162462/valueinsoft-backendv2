package com.example.valueinsoftbackend.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Executes the Phase 5 inventory-document migration against PostgreSQL and verifies
 * its tenant provisioning contract and database-enforced lifecycle invariants.
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
class InventoryDocumentPhase5MigrationIT {

    private static final int COMPANY_ID = 9401;
    private static final int BRANCH_ID = 9411;
    private static final int OTHER_BRANCH_ID = 9412;
    private static final long PRODUCT_ID = 9501L;
    private static final String SCHEMA = "c_" + COMPANY_ID;

    private static final int FUTURE_COMPANY_ID = 9402;
    private static final int FUTURE_BRANCH_ID = 9421;
    private static final int FUTURE_OTHER_BRANCH_ID = 9422;
    private static final long FUTURE_PRODUCT_ID = 9502L;
    private static final String FUTURE_SCHEMA = "c_" + FUTURE_COMPANY_ID;

    private static final String CHECK_VIOLATION = "23514";
    private static final String TRIGGER_REJECTION = "P0001";

    private static final Set<String> DOCUMENT_TABLES = Set.of(
            "inventory_document_number_sequence",
            "inventory_document",
            "inventory_document_line",
            "inventory_document_attachment",
            "inventory_document_approval",
            "inventory_document_activity",
            "inventory_document_command",
            "inventory_document_finance_outbox"
    );

    private static final Set<String> CRITICAL_CONSTRAINTS = Set.of(
            "inventory_document_sequence_company_ck",
            "inventory_document_sequence_type_ck",
            "inventory_document_sequence_value_ck",
            "inventory_document_sequence_company_fk",
            "inventory_document_sequence_branch_fk",
            "inventory_document_company_document_uk",
            "inventory_document_number_uk",
            "inventory_document_company_ck",
            "inventory_document_type_ck",
            "inventory_document_status_ck",
            "inventory_document_version_ck",
            "inventory_document_currency_ck",
            "inventory_document_party_ck",
            "inventory_document_reversal_self_ck",
            "inventory_document_transfer_ck",
            "inventory_document_snapshot_status_ck",
            "inventory_document_company_fk",
            "inventory_document_branch_fk",
            "inventory_document_source_branch_fk",
            "inventory_document_destination_branch_fk",
            "inventory_document_reversal_fk",
            "inventory_document_line_company_line_uk",
            "inventory_document_line_number_uk",
            "inventory_document_line_company_ck",
            "inventory_document_line_direction_ck",
            "inventory_document_line_requested_ck",
            "inventory_document_line_processed_ck",
            "inventory_document_line_cost_ck",
            "inventory_document_line_version_ck",
            "inventory_document_line_document_fk",
            "inventory_document_line_product_fk",
            "inventory_document_line_source_fk",
            "inventory_document_attachment_company_ck",
            "inventory_document_attachment_type_ck",
            "inventory_document_attachment_document_fk",
            "inventory_document_approval_company_ck",
            "inventory_document_approval_action_ck",
            "inventory_document_approval_document_fk",
            "inventory_document_activity_company_ck",
            "inventory_document_activity_document_fk",
            "inventory_document_command_company_ck",
            "inventory_document_command_type_ck",
            "inventory_document_command_status_ck",
            "inventory_document_command_key_ck",
            "inventory_document_command_hash_ck",
            "inventory_document_command_company_fk",
            "inventory_document_command_branch_fk",
            "inventory_document_command_document_fk",
            "inventory_document_outbox_company_ck",
            "inventory_document_outbox_status_ck",
            "inventory_document_outbox_attempt_ck",
            "inventory_document_outbox_payload_ck",
            "inventory_document_outbox_company_fk",
            "inventory_document_outbox_branch_fk",
            "inventory_document_outbox_document_fk"
    );

    private static final Set<String> CRITICAL_TRIGGERS = Set.of(
            "inventory_document_lifecycle_guard",
            "inventory_document_snapshot_guard",
            "inventory_document_line_completion_guard",
            "inventory_document_approval_append_only",
            "inventory_document_activity_append_only"
    );

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("vls_inventory_phase5")
            .withUsername("vls")
            .withPassword("vls");

    @BeforeAll
    static void migrateAndProvisionTenant() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .target("188")
                .load();
        assertTrue(flyway.migrate().success,
                "Flyway must migrate a fresh PostgreSQL database through V188");
        assertEquals("188", flyway.info().current().getVersion().getVersion());

        try (Connection connection = connect()) {
            provisionPrerequisites(
                    connection,
                    COMPANY_ID,
                    BRANCH_ID,
                    OTHER_BRANCH_ID,
                    SCHEMA,
                    PRODUCT_ID
            );
            ensureLifecycle(connection, SCHEMA, COMPANY_ID);
            ensureLifecycle(connection, SCHEMA, COMPANY_ID);
        }
    }

    @Test
    void createsAllTablesCriticalConstraintsIndexesAndTriggers() throws Exception {
        try (Connection connection = connect()) {
            for (String table : DOCUMENT_TABLES) {
                assertTrue(tableExists(connection, SCHEMA, table),
                        "Expected " + SCHEMA + "." + table);
            }

            Set<String> constraints = constraintNames(connection, SCHEMA);
            assertTrue(constraints.containsAll(CRITICAL_CONSTRAINTS),
                    "Missing constraints: " + missing(CRITICAL_CONSTRAINTS, constraints));

            Set<String> expectedIndexes = expectedIndexes(SCHEMA);
            Set<String> indexes = indexNames(connection, SCHEMA);
            assertTrue(indexes.containsAll(expectedIndexes),
                    "Missing indexes: " + missing(expectedIndexes, indexes));

            Set<String> triggers = triggerNames(connection, SCHEMA);
            assertTrue(triggers.containsAll(CRITICAL_TRIGGERS),
                    "Missing triggers: " + missing(CRITICAL_TRIGGERS, triggers));
        }
    }

    @Test
    void recordsFoundationVersionAndReportsNoDrift() throws Exception {
        try (Connection connection = connect()) {
            assertEquals(188, scalarInt(connection, """
                    SELECT inventory_foundation_version
                    FROM public.inventory_tenant_schema_version
                    WHERE company_id = ?
                    """, COMPANY_ID));
            assertEquals(SCHEMA, scalarString(connection, """
                    SELECT schema_name
                    FROM public.inventory_tenant_schema_version
                    WHERE company_id = ?
                    """, COMPANY_ID));
            assertEquals(0, scalarInt(connection, """
                    SELECT COUNT(*)
                    FROM public.inventory_document_phase5_drift()
                    WHERE company_id = ?
                    """, COMPANY_ID));
        }
    }

    @Test
    void rejectsInvalidInternalTransferRouting() throws Exception {
        try (Connection connection = connect()) {
            assertSqlState(CHECK_VIOLATION, () -> insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "TRF-INVALID-1",
                    "INTERNAL_TRANSFER",
                    "DRAFT",
                    null,
                    null,
                    OTHER_BRANCH_ID
            ));

            long validDocumentId = insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "TRF-VALID-1",
                    "INTERNAL_TRANSFER",
                    "DRAFT",
                    null,
                    BRANCH_ID,
                    OTHER_BRANCH_ID
            );
            assertTrue(validDocumentId > 0);
        }
    }

    @Test
    void requiresObjectSnapshotExactlyForTerminalStatuses() throws Exception {
        try (Connection connection = connect()) {
            for (String status : Set.of("COMPLETED", "REVERSED")) {
                assertSqlState(CHECK_VIOLATION, () -> insertDocument(
                        connection,
                        SCHEMA,
                        COMPANY_ID,
                        BRANCH_ID,
                        "REC-" + status + "-NO-SNAPSHOT",
                        "RECEIPT",
                        status,
                        null,
                        null,
                        null
                ));
            }

            assertSqlState(CHECK_VIOLATION, () -> insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "REC-DRAFT-WITH-SNAPSHOT",
                    "RECEIPT",
                    "DRAFT",
                    "{}",
                    null,
                    null
            ));

            long completedDocumentId = insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "REC-COMPLETED-WITH-SNAPSHOT",
                    "RECEIPT",
                    "DRAFT",
                    null,
                    null,
                    null
            );
            transitionToInProgress(connection, SCHEMA, completedDocumentId);
            assertSqlState(CHECK_VIOLATION, () -> execute(connection, """
                    UPDATE %s.inventory_document
                    SET status = 'COMPLETED', version = version + 1
                    WHERE document_id = %d
                    """.formatted(SCHEMA, completedDocumentId)));
            assertSqlState(CHECK_VIOLATION, () -> execute(connection, """
                    UPDATE %s.inventory_document
                    SET status = 'COMPLETED',
                        completion_snapshot = '[]'::jsonb,
                        version = version + 1
                    WHERE document_id = %d
                    """.formatted(SCHEMA, completedDocumentId)));
            completeDocument(
                    connection,
                    SCHEMA,
                    completedDocumentId,
                    "{\"source\":\"phase5-it\"}"
            );
            assertTrue(completedDocumentId > 0);
        }
    }

    @Test
    void completedHeaderAndLinesAreImmutable() throws Exception {
        try (Connection connection = connect()) {
            long documentId = insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "REC-IMMUTABLE-1",
                    "RECEIPT",
                    "DRAFT",
                    null,
                    null,
                    null
            );
            insertLine(connection, SCHEMA, COMPANY_ID, documentId, 1, PRODUCT_ID);

            transitionToInProgress(connection, SCHEMA, documentId);
            completeDocument(
                    connection,
                    SCHEMA,
                    documentId,
                    "{\"documentId\":" + documentId + "}"
            );

            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    UPDATE %s.inventory_document
                    SET notes = 'must fail'
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    DELETE FROM %s.inventory_document
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    UPDATE %s.inventory_document_line
                    SET requested_quantity = requested_quantity + 1
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
            assertSqlState(TRIGGER_REJECTION, () ->
                    insertLine(connection, SCHEMA, COMPANY_ID, documentId, 2, PRODUCT_ID));
            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    DELETE FROM %s.inventory_document_line
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
        }
    }

    @Test
    void approvalAndActivityHistoryAreAppendOnly() throws Exception {
        try (Connection connection = connect()) {
            long documentId = insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "REC-HISTORY-1",
                    "RECEIPT",
                    "DRAFT",
                    null,
                    null,
                    null
            );
            execute(connection, """
                    INSERT INTO %s.inventory_document_approval (
                        company_id, document_id, action, from_status, to_status,
                        actor_name, reason
                    ) VALUES (
                        %d, %d, 'SUBMITTED', 'DRAFT', 'PENDING_APPROVAL',
                        'phase5-it', 'initial reason'
                    )
                    """.formatted(SCHEMA, COMPANY_ID, documentId));
            execute(connection, """
                    INSERT INTO %s.inventory_document_activity (
                        company_id, document_id, event_type, from_status, to_status,
                        actor_name, metadata
                    ) VALUES (
                        %d, %d, 'CREATED', NULL, 'DRAFT',
                        'phase5-it', '{}'::jsonb
                    )
                    """.formatted(SCHEMA, COMPANY_ID, documentId));

            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    UPDATE %s.inventory_document_approval
                    SET reason = 'must fail'
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    DELETE FROM %s.inventory_document_approval
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    UPDATE %s.inventory_document_activity
                    SET reason = 'must fail'
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
            assertSqlState(TRIGGER_REJECTION, () -> execute(connection, """
                    DELETE FROM %s.inventory_document_activity
                    WHERE document_id = %d
                    """.formatted(SCHEMA, documentId)));
        }
    }

    @Test
    void enforcesLifecycleEdgesAndCompletedLinkedReversal() throws Exception {
        try (Connection connection = connect()) {
            long originalId = insertDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "REC-LIFECYCLE-1",
                    "RECEIPT",
                    "DRAFT",
                    null,
                    null,
                    null
            );
            assertSqlState(CHECK_VIOLATION, () -> execute(connection, """
                    UPDATE %s.inventory_document
                    SET status = 'IN_PROGRESS', version = version + 1
                    WHERE document_id = %d
                    """.formatted(SCHEMA, originalId)));

            transitionToInProgress(connection, SCHEMA, originalId);
            completeDocument(
                    connection,
                    SCHEMA,
                    originalId,
                    "{\"documentId\":" + originalId + "}"
            );

            assertSqlState(CHECK_VIOLATION, () -> execute(connection, """
                    UPDATE %s.inventory_document
                    SET status = 'REVERSED', version = version + 1
                    WHERE document_id = %d
                    """.formatted(SCHEMA, originalId)));

            long reversalId = insertReversalDocument(
                    connection,
                    SCHEMA,
                    COMPANY_ID,
                    BRANCH_ID,
                    "REC-REVERSAL-1",
                    "RECEIPT",
                    originalId
            );
            transitionToInProgress(connection, SCHEMA, reversalId);
            completeDocument(
                    connection,
                    SCHEMA,
                    reversalId,
                    "{\"reversalOfDocumentId\":" + originalId + "}"
            );
            assertEquals(1, executeUpdate(connection, """
                    UPDATE %s.inventory_document
                    SET status = 'REVERSED',
                        updated_at = NOW(),
                        version = version + 1
                    WHERE document_id = %d
                    """.formatted(SCHEMA, originalId)));
        }
    }

    @Test
    void provisionsTenantCreatedAfterV188Idempotently() throws Exception {
        try (Connection connection = connect()) {
            provisionPrerequisites(
                    connection,
                    FUTURE_COMPANY_ID,
                    FUTURE_BRANCH_ID,
                    FUTURE_OTHER_BRANCH_ID,
                    FUTURE_SCHEMA,
                    FUTURE_PRODUCT_ID
            );
            ensureLifecycle(connection, FUTURE_SCHEMA, FUTURE_COMPANY_ID);
            ensureLifecycle(connection, FUTURE_SCHEMA, FUTURE_COMPANY_ID);

            for (String table : DOCUMENT_TABLES) {
                assertTrue(tableExists(connection, FUTURE_SCHEMA, table),
                        "Expected future tenant table " + FUTURE_SCHEMA + "." + table);
            }
            assertEquals(188, scalarInt(connection, """
                    SELECT inventory_foundation_version
                    FROM public.inventory_tenant_schema_version
                    WHERE company_id = ?
                    """, FUTURE_COMPANY_ID));
            assertEquals(0, scalarInt(connection, """
                    SELECT COUNT(*)
                    FROM public.inventory_document_phase5_drift()
                    WHERE company_id = ?
                    """, FUTURE_COMPANY_ID));
            assertTrue(indexNames(connection, FUTURE_SCHEMA)
                    .containsAll(expectedIndexes(FUTURE_SCHEMA)));
            assertTrue(triggerNames(connection, FUTURE_SCHEMA).containsAll(CRITICAL_TRIGGERS));
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword()
        );
    }

    private static void provisionPrerequisites(Connection connection,
                                               int companyId,
                                               int branchId,
                                               int otherBranchId,
                                               String schema,
                                               long productId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO public."Company" (id, "companyName", currency)
                VALUES (?, ?, 'EGP')
                ON CONFLICT (id) DO NOTHING
                """)) {
            statement.setInt(1, companyId);
            statement.setString(2, "Inventory Phase 5 IT " + companyId);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO public."Branch" ("branchId", "branchName", "companyId")
                VALUES (?, ?, ?), (?, ?, ?)
                ON CONFLICT DO NOTHING
                """)) {
            statement.setInt(1, branchId);
            statement.setString(2, "Main");
            statement.setInt(3, companyId);
            statement.setInt(4, otherBranchId);
            statement.setString(5, "Destination");
            statement.setInt(6, companyId);
            statement.executeUpdate();
        }

        execute(connection, "CREATE SCHEMA IF NOT EXISTS " + schema);
        execute(connection, """
                CREATE TABLE IF NOT EXISTS %s.inventory_product (
                    product_id BIGINT PRIMARY KEY,
                    product_name VARCHAR(120) NOT NULL
                )
                """.formatted(schema));
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO %s.inventory_product (product_id, product_name)
                VALUES (?, ?)
                ON CONFLICT (product_id) DO NOTHING
                """.formatted(schema))) {
            statement.setLong(1, productId);
            statement.setString(2, "Phase 5 Product");
            statement.executeUpdate();
        }
    }

    private static void ensureLifecycle(Connection connection,
                                        String schema,
                                        int companyId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT public.ensure_inventory_document_lifecycle_for_tenant(?, ?)")) {
            statement.setString(1, schema);
            statement.setInt(2, companyId);
            statement.execute();
        }
    }

    private static long insertDocument(Connection connection,
                                       String schema,
                                       int companyId,
                                       int branchId,
                                       String documentNumber,
                                       String documentType,
                                       String status,
                                       String completionSnapshot,
                                       Integer sourceBranchId,
                                       Integer destinationBranchId) throws SQLException {
        String sql = """
                INSERT INTO %s.inventory_document (
                    company_id, branch_id, document_number, document_type, status,
                    approval_required, source_branch_id, destination_branch_id,
                    document_date, currency_code, completion_snapshot, created_by
                ) VALUES (
                    ?, ?, ?, ?, ?, false, ?, ?, CURRENT_DATE, 'EGP',
                    CAST(? AS jsonb), 'phase5-it'
                )
                RETURNING document_id
                """.formatted(schema);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, companyId);
            statement.setInt(2, branchId);
            statement.setString(3, documentNumber);
            statement.setString(4, documentType);
            statement.setString(5, status);
            setNullableInteger(statement, 6, sourceBranchId);
            setNullableInteger(statement, 7, destinationBranchId);
            if (completionSnapshot == null) {
                statement.setNull(8, Types.VARCHAR);
            } else {
                statement.setString(8, completionSnapshot);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                return resultSet.getLong(1);
            }
        }
    }

    private static void insertLine(Connection connection,
                                   String schema,
                                   int companyId,
                                   long documentId,
                                   int lineNumber,
                                   long productId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO %s.inventory_document_line (
                    company_id, document_id, line_number, product_id,
                    quantity_direction, requested_quantity, processed_quantity, uom_code
                ) VALUES (?, ?, ?, ?, 'IN', 2, 0, 'PCS')
                """.formatted(schema))) {
            statement.setInt(1, companyId);
            statement.setLong(2, documentId);
            statement.setInt(3, lineNumber);
            statement.setLong(4, productId);
            statement.executeUpdate();
        }
    }

    private static long insertReversalDocument(Connection connection,
                                               String schema,
                                               int companyId,
                                               int branchId,
                                               String documentNumber,
                                               String documentType,
                                               long originalDocumentId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO %s.inventory_document (
                    company_id, branch_id, document_number, document_type, status,
                    approval_required, document_date, currency_code,
                    reversal_of_document_id, created_by
                ) VALUES (
                    ?, ?, ?, ?, 'DRAFT', false, CURRENT_DATE, 'EGP', ?, 'phase5-it'
                )
                RETURNING document_id
                """.formatted(schema))) {
            statement.setInt(1, companyId);
            statement.setInt(2, branchId);
            statement.setString(3, documentNumber);
            statement.setString(4, documentType);
            statement.setLong(5, originalDocumentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                return resultSet.getLong(1);
            }
        }
    }

    private static void transitionToInProgress(Connection connection,
                                               String schema,
                                               long documentId) throws SQLException {
        assertEquals(1, executeUpdate(connection, """
                UPDATE %s.inventory_document
                SET status = 'APPROVED', version = version + 1
                WHERE document_id = %d
                """.formatted(schema, documentId)));
        assertEquals(1, executeUpdate(connection, """
                UPDATE %s.inventory_document
                SET status = 'IN_PROGRESS', version = version + 1
                WHERE document_id = %d
                """.formatted(schema, documentId)));
    }

    private static void completeDocument(Connection connection,
                                         String schema,
                                         long documentId,
                                         String snapshot) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE %s.inventory_document
                SET status = 'COMPLETED',
                    completion_snapshot = CAST(? AS jsonb),
                    updated_at = NOW(),
                    version = version + 1
                WHERE document_id = ?
                """.formatted(schema))) {
            statement.setString(1, snapshot);
            statement.setLong(2, documentId);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static void setNullableInteger(PreparedStatement statement,
                                           int index,
                                           Integer value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    private static boolean tableExists(Connection connection,
                                       String schema,
                                       String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1
                FROM information_schema.tables
                WHERE table_schema = ? AND table_name = ?
                """)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private static Set<String> constraintNames(Connection connection,
                                               String schema) throws SQLException {
        return names(connection, """
                SELECT constraint_name
                FROM information_schema.table_constraints
                WHERE table_schema = ?
                  AND table_name LIKE 'inventory_document%%'
                """, schema);
    }

    private static Set<String> indexNames(Connection connection,
                                          String schema) throws SQLException {
        return names(connection, """
                SELECT indexname
                FROM pg_indexes
                WHERE schemaname = ?
                  AND tablename LIKE 'inventory_document%%'
                """, schema);
    }

    private static Set<String> triggerNames(Connection connection,
                                            String schema) throws SQLException {
        return names(connection, """
                SELECT trigger_name
                FROM information_schema.triggers
                WHERE trigger_schema = ?
                  AND event_object_table LIKE 'inventory_document%%'
                """, schema);
    }

    private static Set<String> names(Connection connection,
                                     String sql,
                                     String schema) throws SQLException {
        java.util.HashSet<String> values = new java.util.HashSet<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    values.add(resultSet.getString(1));
                }
            }
        }
        return Set.copyOf(values);
    }

    private static Set<String> expectedIndexes(String schema) {
        return Set.of(
                "ux_" + schema + "_inventory_document_reversal",
                "idx_" + schema + "_inventory_document_status",
                "idx_" + schema + "_inventory_document_type",
                "idx_" + schema + "_inventory_document_browse",
                "idx_" + schema + "_inventory_document_line_product",
                "idx_" + schema + "_inventory_document_attachment",
                "idx_" + schema + "_inventory_document_approval",
                "idx_" + schema + "_inventory_document_activity",
                "ux_" + schema + "_inventory_document_command_key",
                "idx_" + schema + "_inventory_document_command_document",
                "ux_" + schema + "_inventory_document_outbox_key",
                "idx_" + schema + "_inventory_document_outbox_dispatch"
        );
    }

    private static Set<String> missing(Set<String> expected, Set<String> actual) {
        java.util.HashSet<String> missing = new java.util.HashSet<>(expected);
        missing.removeAll(actual);
        return Set.copyOf(missing);
    }

    private static int scalarInt(Connection connection,
                                 String sql,
                                 int companyId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, companyId);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                return resultSet.getInt(1);
            }
        }
    }

    private static String scalarString(Connection connection,
                                       String sql,
                                       int companyId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, companyId);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                return resultSet.getString(1);
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int executeUpdate(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    private static void assertSqlState(String expected, SqlAction action) {
        SQLException exception = assertThrows(SQLException.class, action::execute);
        assertEquals(expected, exception.getSQLState(), exception.getMessage());
    }

    @FunctionalInterface
    private interface SqlAction {
        void execute() throws SQLException;
    }
}
