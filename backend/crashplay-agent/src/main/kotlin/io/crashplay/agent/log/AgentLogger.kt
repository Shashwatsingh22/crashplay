package io.crashplay.agent.log

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, fail-safe internal logger for the CrashPlay Java agent.
 *
 * Avoids any dependency on SLF4J or Logback so the shaded agent never collides with
 * host application logging bindings, while enforcing the `methodName - message` format.
 *
 * @author Shashwat Singh
 */
object AgentLogger {
  private const val DEFAULT_RATE_LIMIT_NANOS: Long = 10_000_000_000L

  private val lastWarnNanosByMethod = ConcurrentHashMap<String, AtomicLong>()

  @Volatile
  internal var minLevel: Level = Level.INFO

  @Volatile
  internal var output: (String) -> Unit = { line -> System.err.println(line) }

  /**
   * Severity levels supported by [AgentLogger].
   *
   * @author Shashwat Singh
   */
  enum class Level(internal val priority: Int) {
    DEBUG(10),
    INFO(20),
    WARN(30),
    ERROR(40)
  }

  /**
   * Logs a debug-level message prefixed with the enclosing method name.
   *
   * @param methodName enclosing method name used as the mandatory log prefix
   * @param message human-readable log message
   */
  fun debug(methodName: String, message: String) {
    log(Level.DEBUG, methodName, message, null)
  }

  /**
   * Logs an info-level message prefixed with the enclosing method name.
   *
   * @param methodName enclosing method name used as the mandatory log prefix
   * @param message human-readable log message
   */
  fun info(methodName: String, message: String) {
    log(Level.INFO, methodName, message, null)
  }

  /**
   * Logs a warning-level message prefixed with the enclosing method name.
   *
   * @param methodName enclosing method name used as the mandatory log prefix
   * @param message human-readable log message
   * @param error optional throwable associated with the warning
   */
  fun warn(methodName: String, message: String, error: Throwable? = null) {
    log(Level.WARN, methodName, message, error)
  }

  /**
   * Logs a rate-limited warning for the given method name so outage storms do not flood stderr.
   *
   * @param methodName enclosing method name used as both log prefix and rate-limit key
   * @param message human-readable log message
   * @param error optional throwable associated with the warning
   * @param minIntervalNanos minimum interval between consecutive warnings for [methodName]
   * @return `true` if the warning was emitted, `false` if suppressed by rate limiting or failure
   */
  fun warnRateLimited(
    methodName: String,
    message: String,
    error: Throwable? = null,
    minIntervalNanos: Long = DEFAULT_RATE_LIMIT_NANOS
  ): Boolean {
    return try {
      val now = System.nanoTime()
      val interval = minIntervalNanos.coerceAtLeast(0L)
      val tracker = lastWarnNanosByMethod.computeIfAbsent(methodName) { AtomicLong(now - interval - 1L) }
      val previous = tracker.get()
      if (now - previous >= interval && tracker.compareAndSet(previous, now)) {
        log(Level.WARN, methodName, message, error)
        true
      } else {
        false
      }
    } catch (_: Throwable) {
      false
    }
  }

  /**
   * Logs an error-level message prefixed with the enclosing method name.
   *
   * @param methodName enclosing method name used as the mandatory log prefix
   * @param message human-readable log message
   * @param error optional throwable associated with the error
   */
  fun error(methodName: String, message: String, error: Throwable? = null) {
    log(Level.ERROR, methodName, message, error)
  }

  /**
   * Formats a log line using the standard CrashPlay `methodName - message` convention.
   *
   * @param level severity level of the entry
   * @param methodName enclosing method name
   * @param message human-readable log message
   * @param error optional throwable summary to append
   * @return formatted single-line log message
   */
  internal fun format(level: Level, methodName: String, message: String, error: Throwable? = null): String {
    val safeMethod = methodName.ifBlank { "unknown" }
    val base = "[CrashPlay][${level.name}] $safeMethod - $message"
    return if (error != null) {
      "$base (${error::class.java.simpleName}: ${error.message ?: "no message"})"
    } else {
      base
    }
  }

  /**
   * Resets logger state and rate-limit trackers back to defaults for testing.
   */
  internal fun resetForTesting() {
    lastWarnNanosByMethod.clear()
    minLevel = Level.INFO
    output = { line -> System.err.println(line) }
  }

  /**
   * Emits a formatted log line if [level] meets [minLevel], swallowing any output failure.
   *
   * @param level severity level of the entry
   * @param methodName enclosing method name
   * @param message human-readable log message
   * @param error optional throwable associated with the entry
   */
  private fun log(level: Level, methodName: String, message: String, error: Throwable?) {
    try {
      if (level.priority < minLevel.priority) {
        return
      }
      output(format(level, methodName, message, error))
    } catch (_: Throwable) {
      // Fail-open: internal agent logging must never affect host application execution.
    }
  }
}
