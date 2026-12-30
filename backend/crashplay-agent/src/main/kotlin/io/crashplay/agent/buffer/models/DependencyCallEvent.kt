package io.crashplay.agent.buffer.models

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
