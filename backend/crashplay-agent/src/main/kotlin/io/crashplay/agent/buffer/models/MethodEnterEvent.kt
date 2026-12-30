package io.crashplay.agent.buffer.models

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
