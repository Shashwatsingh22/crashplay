package io.crashplay.agent.buffer.models

/**
 * Base contract for immutable events captured inside a flight recorder buffer.
 *
 * @author Shashwat Singh
 */
sealed interface FlightEvent {
  /** Estimated serialized memory footprint of this event in bytes. */
  val estimatedBytes: Int

  /** Monotonic timestamp from [System.nanoTime] when this event was recorded. */
  val timestampNanos: Long
}

internal const val DEPENDENCY_FIXED_OVERHEAD_BYTES: Int = 16
private const val OBJECT_OVERHEAD_BYTES: Int = 64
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
internal fun estimateExceptionBytes(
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
