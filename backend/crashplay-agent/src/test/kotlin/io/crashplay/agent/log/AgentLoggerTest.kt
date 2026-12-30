package io.crashplay.agent.log

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Unit tests for [AgentLogger] formatting, level filtering, rate limiting, and fail-safe behavior.
 *
 * @author Shashwat Singh
 */
class AgentLoggerTest {
  private val captured = mutableListOf<String>()

  /**
   * Captures log lines in memory before each test case.
   */
  @BeforeEach
  fun setUp() {
    captured.clear()
    AgentLogger.resetForTesting()
    AgentLogger.output = { line -> captured.add(line) }
  }

  /**
   * Restores default [AgentLogger] configuration after each test case.
   */
  @AfterEach
  fun tearDown() {
    AgentLogger.resetForTesting()
  }

  /**
   * Verifies every emitted log line enforces the mandatory `methodName - message` format.
   */
  @Test
  fun `formats messages with methodName prefix and optional exception summary`() {
    AgentLogger.minLevel = AgentLogger.Level.DEBUG

    AgentLogger.debug("enterMethod", "starting capture")
    AgentLogger.info("flushBuffer", "queued snapshot")
    AgentLogger.warn("record", "buffer nearing cap")
    AgentLogger.error("send", "upload failed", IllegalStateException("offline"))

    assertThat(captured).containsExactly(
      "[CrashPlay][DEBUG] enterMethod - starting capture",
      "[CrashPlay][INFO] flushBuffer - queued snapshot",
      "[CrashPlay][WARN] record - buffer nearing cap",
      "[CrashPlay][ERROR] send - upload failed (IllegalStateException: offline)"
    )
  }

  /**
   * Verifies messages below [AgentLogger.minLevel] are suppressed.
   */
  @Test
  fun `filters messages below configured minLevel`() {
    AgentLogger.minLevel = AgentLogger.Level.WARN

    AgentLogger.debug("m1", "debug")
    AgentLogger.info("m2", "info")
    AgentLogger.warn("m3", "warn")

    assertThat(captured).containsExactly("[CrashPlay][WARN] m3 - warn")
  }

  /**
   * Verifies blank method names fall back cleanly without breaking the prefix contract.
   */
  @Test
  fun `handles blank method name gracefully`() {
    AgentLogger.info("   ", "fallback check")

    assertThat(captured).containsExactly("[CrashPlay][INFO] unknown - fallback check")
  }

  /**
   * Verifies repeated warnings within the cooldown interval are suppressed by rate limiting.
   */
  @Test
  fun `warnRateLimited suppresses duplicates within interval`() {
    val first = AgentLogger.warnRateLimited("record", "first warning", minIntervalNanos = 60_000_000_000L)
    val second = AgentLogger.warnRateLimited("record", "second warning", minIntervalNanos = 60_000_000_000L)
    val zeroInterval = AgentLogger.warnRateLimited("record", "third warning", minIntervalNanos = 0L)

    assertThat(first).isTrue()
    assertThat(second).isFalse()
    assertThat(zeroInterval).isTrue()
    assertThat(captured).hasSize(2)
    assertThat(captured[0]).isEqualTo("[CrashPlay][WARN] record - first warning")
    assertThat(captured[1]).isEqualTo("[CrashPlay][WARN] record - third warning")
  }

  /**
   * Verifies logger failures are swallowed fail-open and never propagate to callers.
   */
  @Test
  fun `swallows exceptions thrown by output sink`() {
    AgentLogger.output = { throw RuntimeException("stderr closed") }

    AgentLogger.info("record", "should not throw")
    val emitted = AgentLogger.warnRateLimited("record", "also safe", minIntervalNanos = 0L)

    assertThat(emitted).isTrue()
  }
}
