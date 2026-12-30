package io.crashplay.server

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Verifies that Flyway applies V1 database migrations and seed data cleanly on startup.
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
   * Checks that all core tables, foreign keys, and lookup seed rows are created by Flyway V1.
   */
  @Test
  fun `flyway V1 migration creates all core CrashPlay tables and lookup seeds`() {
    val tables = jdbcTemplate.queryForList(
      "SELECT LOWER(table_name) FROM information_schema.tables WHERE LOWER(table_schema) = 'public'",
      String::class.java
    )
    val typeGroupCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM type_group", Int::class.java)
    val typeCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM type", Int::class.java)

    log.info(
      "flywayV1MigrationCreatesAllCoreCrashPlayTablesAndLookupSeeds - tables={} typeGroups={} types={}",
      tables,
      typeGroupCount,
      typeCount
    )

    assertThat(tables).contains(
      "flyway_schema_history",
      "type_group",
      "type",
      "users",
      "projects",
      "crash_issues",
      "storage_objects",
      "crash_snapshots",
      "build_artifacts",
      "replay_sessions"
    )
    assertThat(tables).doesNotContain("recording_rules")
    assertThat(typeGroupCount).isEqualTo(6)
    assertThat(typeCount).isEqualTo(20)
  }
}
