package net.kigawa.admin.server

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #266: CI provisions a disposable MariaDB 11.4 with the legacy production
 * tables and a seeded policy. These tests prove baseline + V1..V3 preserve
 * data, and that broken/unexpected databases fail closed instead of being
 * baselined or migrated silently.
 *
 * On developer machines without MariaDB credentials and without CI/required
 * flags the integration scenarios may skip. In CI (or when
 * MARIADB_MIGRATION_TEST_REQUIRED=true) a missing DB fixture fails the test.
 */
internal fun isMigrationTestRequired(env: Map<String, String?> = System.getenv()): Boolean =
    env["MARIADB_MIGRATION_TEST_REQUIRED"] == "true" || env["CI"] == "true"

/**
 * Returns true when the DB-backed scenario should run. Returns false only
 * for local runs without DB configuration and without a required flag.
 */
internal fun requireMigrationTestConfiguredOrSkip(configured: Boolean, required: Boolean): Boolean {
    if (!configured) {
        check(!required) {
            "MariaDB migration integration test is required in CI but DB credentials are not configured"
        }
        return false
    }
    return true
}

class SchemaMigrationTest {
    private var touchedDatabase = false

    private fun shouldRunIntegration(): Boolean =
        requireMigrationTestConfiguredOrSkip(isDatabaseConfigured, isMigrationTestRequired())

    private suspend fun dropAllTables() = withDbConnection { conn ->
        conn.createStatement().use { statement ->
            statement.execute("SET FOREIGN_KEY_CHECKS=0")
            val tableNames = statement.executeQuery(
                "SELECT TABLE_NAME FROM information_schema.TABLES " +
                    "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'"
            ).use { rows ->
                buildList { while (rows.next()) add(rows.getString(1)) }
            }
            for (name in tableNames) {
                statement.execute("DROP TABLE `" + name.replace("`", "``") + "`")
            }
            statement.execute("SET FOREIGN_KEY_CHECKS=1")
        }
    }

    /** Recreate the exact legacy production fixture (no flyway history). */
    private suspend fun resetDatabaseToLegacyFixture() = withDbConnection { conn ->
        touchedDatabase = true
        conn.createStatement().use { statement ->
            statement.execute("SET FOREIGN_KEY_CHECKS=0")
            val tableNames = statement.executeQuery(
                "SELECT TABLE_NAME FROM information_schema.TABLES " +
                    "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'"
            ).use { rows ->
                buildList { while (rows.next()) add(rows.getString(1)) }
            }
            for (name in tableNames) {
                statement.execute("DROP TABLE `" + name.replace("`", "``") + "`")
            }
            statement.execute(
                """
                CREATE TABLE ci_token_policy (
                  caller_repository VARCHAR(255) PRIMARY KEY,
                  allowed_owner VARCHAR(255) NOT NULL,
                  allowed_repositories TEXT NOT NULL,
                  allowed_permissions TEXT NOT NULL
                )
                """.trimIndent()
            )
            statement.execute(
                """
                CREATE TABLE watchdog_ping (
                  id INT PRIMARY KEY,
                  last_ping_at TIMESTAMP NOT NULL
                )
                """.trimIndent()
            )
            statement.execute(
                """
                CREATE TABLE watchdog_notify (
                  id INT PRIMARY KEY,
                  last_notified_at TIMESTAMP NULL
                )
                """.trimIndent()
            )
            statement.execute(
                """
                CREATE TABLE ci_secret_policy (
                  caller_repository VARCHAR(255) PRIMARY KEY,
                  allowed_secrets TEXT NOT NULL
                )
                """.trimIndent()
            )
            statement.execute(
                "INSERT INTO ci_token_policy " +
                    "(caller_repository, allowed_owner, allowed_repositories, allowed_permissions) " +
                    "VALUES ('OneServerMC/RpgCore', 'OneServerMC', '[\"infra\"]', '{\"contents\":\"write\"}')"
            )
            statement.execute(
                "INSERT INTO watchdog_ping (id, last_ping_at) VALUES (1, '2026-01-02 03:04:05')"
            )
            statement.execute(
                "INSERT INTO watchdog_notify (id, last_notified_at) VALUES (1, NULL)"
            )
            statement.execute(
                "INSERT INTO ci_secret_policy (caller_repository, allowed_secrets) " +
                    "VALUES ('kigawa-net/ai-scheduler', '[\"harbor-ci-credentials\"]')"
            )
            statement.execute("SET FOREIGN_KEY_CHECKS=1")
        }
    }

    private suspend fun resetDatabaseToMigratedFixture() {
        resetDatabaseToLegacyFixture()
        initDatabaseSchema()
    }

    /**
     * Leave the shared fixture database migrated and seeded so other test
     * classes (CiTokenPolicyTest etc.) always see a healthy schema, even when
     * a negative scenario failed midway.
     */
    @AfterTest
    fun restoreHealthyMigratedFixture() = runBlocking {
        if (touchedDatabase && isDatabaseConfigured) {
            resetDatabaseToMigratedFixture()
            touchedDatabase = false
        }
    }

    private data class Snapshot(
        val policy: List<Any?>,
        val watchdog: List<Pair<String, String>>
    )

    private fun snapshotFixture(): Snapshot = runBlocking {
        withDbConnection { conn ->
            val policy = conn.prepareStatement(
                "SELECT allowed_owner, allowed_repositories, allowed_permissions " +
                    "FROM ci_token_policy WHERE caller_repository = ?"
            ).use { statement ->
                statement.setString(1, "OneServerMC/RpgCore")
                statement.executeQuery().use { result ->
                    assertTrue(result.next(), "CI fixture is required for this migration test")
                    listOf(result.getString(1), result.getString(2), result.getString(3))
                }
            }
            val watchdog = conn.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT id, last_ping_at FROM watchdog_ping ORDER BY id"
                ).use { rows ->
                    buildList {
                        while (rows.next()) {
                            add(rows.getInt(1).toString() to rows.getTimestamp(2).toString())
                        }
                    }
                }
            }
            Snapshot(policy, watchdog)
        }
    }

    private fun testDataSource(jdbcUrl: String): HikariDataSource {
        val config = HikariConfig().apply {
            this.jdbcUrl = jdbcUrl
            username = System.getenv("MARIADB_USER") ?: "admin_panel"
            password = System.getenv("MARIADB_PASSWORD") ?: "ci_test"
            maximumPoolSize = 1
            connectionTimeout = 2000
            initializationFailTimeout = -1
        }
        return HikariDataSource(config)
    }

    private fun mariadbHost(): String = System.getenv("MARIADB_HOST") ?: "127.0.0.1"
    private fun mariadbPort(): String = System.getenv("MARIADB_PORT") ?: "3306"

    @Test
    fun `CI or explicit flag forbids skipping migration test without DB`() {
        assertFalse(isMigrationTestRequired(emptyMap()))
        assertTrue(isMigrationTestRequired(mapOf("MARIADB_MIGRATION_TEST_REQUIRED" to "true")))
        assertTrue(isMigrationTestRequired(mapOf("CI" to "true")))
        assertFalse(requireMigrationTestConfiguredOrSkip(configured = false, required = false))
        assertTrue(requireMigrationTestConfiguredOrSkip(configured = true, required = true))
        assertFailsWith<IllegalStateException> {
            requireMigrationTestConfiguredOrSkip(configured = false, required = true)
        }
    }

    @Test
    fun `legacy schema migrates with intact policy and is repeatable`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        resetDatabaseToLegacyFixture()
        val before = snapshotFixture()
        assertTrue(before.watchdog.isNotEmpty(), "watchdog fixture row must be preserved")

        initDatabaseSchema()
        initDatabaseSchema() // validates a no-op repeat migration

        withDbConnection { conn ->
            conn.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL ORDER BY installed_rank"
                ).use { rows ->
                    val versions = buildList {
                        while (rows.next()) add(rows.getString(1))
                    }
                    assertEquals(listOf("1", "2", "3", "4"), versions.filterNot { it == "0" })
                    assertTrue(versions.first() == "0" || versions.first() == "1")
                }
            }
            conn.prepareStatement(
                "SELECT allowed_owner, allowed_repositories, allowed_permissions, " +
                    "version, oidc_constraints FROM ci_token_policy WHERE caller_repository = ?"
            ).use { statement ->
                statement.setString(1, "OneServerMC/RpgCore")
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals(before.policy, listOf(rows.getString(1), rows.getString(2), rows.getString(3)))
                    assertEquals(1L, rows.getLong("version"))
                    assertEquals(null, rows.getString("oidc_constraints"))
                }
            }
        }
        val after = snapshotFixture()
        assertEquals(before.policy, after.policy)
        assertEquals(before.watchdog, after.watchdog)
    }

    @Test
    fun `empty database is rejected instead of baselined`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        resetDatabaseToLegacyFixture()
        dropAllTables()
        val error = assertFailsWith<IllegalStateException> { initDatabaseSchema() }
        assertTrue(error.message?.contains("Empty admin-panel database") == true, "unexpected: ${error.message}")
    }

    @Test
    fun `incomplete legacy schema is rejected instead of baselined`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        resetDatabaseToLegacyFixture()
        withDbConnection { conn ->
            conn.createStatement().use { it.execute("DROP TABLE watchdog_ping") }
        }
        val error = assertFailsWith<IllegalStateException> { initDatabaseSchema() }
        assertTrue(error.message?.contains("Unexpected legacy admin-panel tables") == true, "unexpected: ${error.message}")
    }

    @Test
    fun `physical schema drift is rejected even when flyway history exists`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        resetDatabaseToMigratedFixture()
        withDbConnection { conn ->
            conn.createStatement().use { it.execute("ALTER TABLE ci_token_policy DROP COLUMN oidc_constraints") }
        }
        val error = assertFailsWith<IllegalStateException> { initDatabaseSchema() }
        assertTrue(
            error.message?.contains("Missing or incompatible migrated column ci_token_policy.oidc_constraints") == true,
            "unexpected: ${error.message}"
        )
    }

    @Test
    fun `migration history checksum mismatch is rejected`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        resetDatabaseToMigratedFixture()
        withDbConnection { conn ->
            conn.createStatement().use {
                it.execute("UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '1'")
            }
        }
        assertFailsWith<Exception> { initDatabaseSchema() }
    }

    @Test
    fun `unreachable database fails instead of skipping`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        val ds = testDataSource("jdbc:mariadb://127.0.0.1:1/admin_panel")
        try {
            assertFailsWith<Exception> { initDatabaseSchema(ds) }
        } finally {
            ds.close()
        }
    }

    @Test
    fun `wrong database name fails instead of baselining another database`() = runBlocking {
        if (!shouldRunIntegration()) return@runBlocking

        val ds = testDataSource(
            "jdbc:mariadb://${mariadbHost()}:${mariadbPort()}/admin_panel_nonexistent_db_for_test"
        )
        try {
            assertFailsWith<Exception> { initDatabaseSchema(ds) }
        } finally {
            ds.close()
        }
    }
}
