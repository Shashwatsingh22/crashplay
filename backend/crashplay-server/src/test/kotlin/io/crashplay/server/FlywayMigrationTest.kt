package io.crashplay.server

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Verifies that Flyway applies V1 database migrations cleanly on startup.
 *
 * @author Shashwat Singh
 */
@SpringBootTest
@ActiveProfiles("test")
class FlywayMigrationTest {
  private val log = LoggerFactory.getLogger(this::class.java)

  @Autowired
  private lateinit var jdbcTemplate: JdbcTemplate

  /**
   * Checks that all six core CrashPlay tables are created by Flyway V1 migration.
   */
  @Test
  fun `flyway V1 migration creates all core CrashPlay tables`() {
    val tables = jdbcTemplate.queryForList(
      "SELECT LOWER(table_name) FROM information_schema.tables WHERE LOWER(table_schema) = 'public'",
      String::class.java
    )
    log.info("flywayV1MigrationCreatesAllCoreCrashPlayTables - Found tables={}", tables)

    assertThat(tables).contains(
      "flyway_schema_history",
      "projects",
      "crash_issues",
      "crash_snapshots",
      "build_artifacts",
      "recording_rules",
      "replay_sessions"
    )
  }
}
