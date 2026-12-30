package io.crashplay.agent.buffer

/**
 * Base contract for immutable events captured inside a [FlightRecorderBuffer].
 *
 * @author Shashwat Singh
 */
sealed interface FlightEvent {
  /** Estimated serialized memory footprint of this event in bytes. */
  val estimatedBytes: Int

  /** Monotonic timestamp from [System.nanoTime] when this event was recorded. */
  val timestampNanos: Long
}

/**
 * Captures entry into an instrumented `@CrashPlay` method or nested self-invocation.
 *
 * @property className fully qualified declaring class name
 * @property methodName method name entered
 * @property argsSummary bounded, redacted summary of method arguments
 * @property thisBeforeSummary bounded, redacted summary of receiver state before execution
 * @property estimatedBytes estimated memory footprint in bytes
 * @property timestampNanos monotonic event timestamp in nanoseconds
 * @author Shashwat Singh
 */
data class MethodEnterEvent(
  val className: String,
  val methodName: String,
  val argsSummary: String,
  val thisBeforeSummary: String,
  override val estimatedBytes: Int = estimateStringBytes(className, methodName, argsSummary, thisBeforeSummary),
  override val timestampNanos: Long = System.nanoTime()
) : FlightEvent

/**
 * Captures an outbound dependency call (repository, HTTP client, clock, UUID) during recording.
 *
 * @property sequence monotonic call sequence number within the recording scope
 * @property beanClass target repository, client, or utility class name
 * @property methodName invoked method name
 * @property argsSummary bounded, redacted summary of invocation arguments
 * @property returnSummary bounded, redacted summary of the return value
 * @property errorSummary optional summary if the dependency call threw an exception
 * @property durationMicros elapsed execution time of the dependency call in microseconds
 * @property estimatedBytes estimated memory footprint in bytes
 * @property timestampNanos monotonic event timestamp in nanoseconds
 * @author Shashwat Singh
 */
data class DependencyCallEvent(
  val sequence: Int,
  val beanClass: String,
  val methodName: String,
  val argsSummary: String,
  val returnSummary: String,
  val errorSummary: String? = null,
  val durationMicros: Long,
  override val estimatedBytes: Int = estimateStringBytes(
    beanClass,
    methodName,
    argsSummary,
    returnSummary,
    errorSummary
  ) + DEPENDENCY_FIXED_OVERHEAD_BYTES,
  override val timestampNanos: Long = System.nanoTime()
) : FlightEvent

/**
 * Captures an uncaught exception that triggers flushing the active recording buffer.
 *
 * @property exceptionType fully qualified exception class name
 * @property message optional exception message
 * @property stackFrames formatted stack trace frames ordered from top of stack
 * @property estimatedBytes estimated memory footprint in bytes
 * @property timestampNanos monotonic event timestamp in nanoseconds
 * @author Shashwat Singh
 */
data class ExceptionThrownEvent(
  val exceptionType: String,
  val message: String?,
  val stackFrames: List<String>,
  override val estimatedBytes: Int = estimateExceptionBytes(exceptionType, message, stackFrames),
  override val timestampNanos: Long = System.nanoTime()
) : FlightEvent

private const val OBJECT_OVERHEAD_BYTES: Int = 64
private const val DEPENDENCY_FIXED_OVERHEAD_BYTES: Int = 16
private const val BYTES_PER_CHAR: Int = 2

/**
 * Estimates UTF-16 character memory usage for a group of nullable strings plus fixed overhead.
 *
 * @param values string fields belonging to the event
 * @return approximate byte footprint
 */
internal fun estimateStringBytes(vararg values: String?): Int {
  var total = OBJECT_OVERHEAD_BYTES
  for (value in values) {
    if (value != null) {
      total += value.length * BYTES_PER_CHAR
    }
  }
  return total
}

/**
 * Estimates memory footprint for an [ExceptionThrownEvent] including its stack frames.
 *
 * @param exceptionType exception class name
 * @param message optional exception message
 * @param stackFrames captured stack trace frames
 * @return approximate byte footprint
 */
private fun estimateExceptionBytes(
  exceptionType: String,
  message: String?,
  stackFrames: List<String>
): Int {
  var total = estimateStringBytes(exceptionType, message)
  for (frame in stackFrames) {
    total += frame.length * BYTES_PER_CHAR
  }
  return total
}
