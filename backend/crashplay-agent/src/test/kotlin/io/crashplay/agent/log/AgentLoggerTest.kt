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

    AgentLogger.debug("premain", "installing agent")
    AgentLogger.info("install", "transformers ready")
    AgentLogger.warn("onEnter", "advice fallback")
    AgentLogger.error("onError", "transform failed", IllegalStateException("bad class"))

    assertThat(captured).containsExactly(
      "[CrashPlay][DEBUG] premain - installing agent",
      "[CrashPlay][INFO] install - transformers ready",
      "[CrashPlay][WARN] onEnter - advice fallback",
      "[CrashPlay][ERROR] onError - transform failed (IllegalStateException: bad class)"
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
   * Verifies repeated warnings within the cooldown interval are suppressed by rate limiting.
   */
  @Test
  fun `warnRateLimited suppresses duplicates within interval`() {
    val first = AgentLogger.warnRateLimited("onEnter", "first warning", minIntervalNanos = 60_000_000_000L)
    val second = AgentLogger.warnRateLimited("onEnter", "second warning", minIntervalNanos = 60_000_000_000L)
    val zeroInterval = AgentLogger.warnRateLimited("onEnter", "third warning", minIntervalNanos = 0L)

    assertThat(first).isTrue()
    assertThat(second).isFalse()
    assertThat(zeroInterval).isTrue()
    assertThat(captured).hasSize(2)
  }

  /**
   * Verifies logger failures are swallowed fail-open and never propagate to callers.
   */
  @Test
  fun `swallows exceptions thrown by output sink`() {
    AgentLogger.output = { throw RuntimeException("stderr closed") }

    AgentLogger.info("onEnter", "should not throw")
    val emitted = AgentLogger.warnRateLimited("onEnter", "also safe", minIntervalNanos = 0L)

    assertThat(emitted).isTrue()
  }
}
