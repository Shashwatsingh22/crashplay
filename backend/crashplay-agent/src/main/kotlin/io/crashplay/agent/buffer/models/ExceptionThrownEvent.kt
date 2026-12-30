package io.crashplay.agent.buffer.models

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
