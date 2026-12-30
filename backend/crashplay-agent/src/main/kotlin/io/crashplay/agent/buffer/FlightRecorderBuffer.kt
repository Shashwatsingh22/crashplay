package io.crashplay.agent.buffer

import io.crashplay.agent.buffer.models.FlightEvent
import io.crashplay.agent.log.AgentLogger
import java.util.Collections

/**
 * Bounded FIFO ring buffer storing [FlightEvent] instances for a single recording scope.
 *
 * Enforces both an event-count cap (`maxEvents`) and a byte-budget cap (`maxBufferBytes`).
 * When a new event would exceed either limit, the oldest buffered events are evicted in FIFO
 * order. Oversized single events exceeding `maxBufferBytes` are dropped fail-open without
 * corrupting or evicting previously recorded events.
 *
 * Thread-safe for single-request execution and coroutine thread handoff via [CoroutineRecordingElement].
 *
 * @property maxBufferBytes maximum total estimated bytes retained by this buffer
 * @property maxEvents maximum number of events retained by this buffer
 * @author Shashwat Singh
 */
class FlightRecorderBuffer(
  maxBufferBytes: Int = DEFAULT_MAX_BUFFER_BYTES,
  maxEvents: Int = DEFAULT_MAX_EVENTS
) {
  companion object {
    /** Default per-request buffer memory cap (1 MiB). */
    const val DEFAULT_MAX_BUFFER_BYTES: Int = 1024 * 1024

    /** Default per-request maximum event count. */
    const val DEFAULT_MAX_EVENTS: Int = 250
  }

  val maxBufferBytes: Int = normalizeLimit("maxBufferBytes", maxBufferBytes)
  val maxEvents: Int = normalizeLimit("maxEvents", maxEvents)

  private val lock = Any()
  private val events = ArrayDeque<FlightEvent>()
  private var usedBytesInternal: Int = 0
  private var evictedCountInternal: Long = 0L
  private var droppedOversizedCountInternal: Long = 0L

  /** Current total estimated byte footprint of all buffered events. */
  val usedBytes: Int
    get() = synchronized(lock) { usedBytesInternal }

  /** Total number of oldest events evicted to stay within buffer limits since last [clear]. */
  val evictedCount: Long
    get() = synchronized(lock) { evictedCountInternal }

  /** Total number of oversized single events dropped without modifying buffered events since last [clear]. */
  val droppedOversizedCount: Long
    get() = synchronized(lock) { droppedOversizedCountInternal }

  /** Current number of events stored in the buffer. */
  val size: Int
    get() = synchronized(lock) { events.size }

  /**
   * Appends [event] to the buffer, evicting oldest events in FIFO order as needed.
   *
   * Fail-open: never throws. Returns `false` if [event] exceeds [maxBufferBytes],
   * the buffer limits are zero, or an unexpected error occurs.
   *
   * @param event flight event to record
   * @return `true` if the event was stored, `false` if dropped
   */
  fun record(event: FlightEvent): Boolean {
    return try {
      val eventBytes = sanitizeBytes(event.estimatedBytes)
      synchronized(lock) {
        if (maxEvents == 0 || maxBufferBytes == 0) {
          droppedOversizedCountInternal++
          AgentLogger.warnRateLimited(
            "record",
            "Buffer capacity is zero (maxEvents=$maxEvents, maxBufferBytes=$maxBufferBytes); dropping event"
          )
          return false
        }

        if (eventBytes > maxBufferBytes) {
          droppedOversizedCountInternal++
          AgentLogger.warnRateLimited(
            "record",
            "Event size $eventBytes bytes exceeds maxBufferBytes=$maxBufferBytes; dropping oversized event"
          )
          return false
        }

        while (events.isNotEmpty() && (events.size >= maxEvents || usedBytesInternal.toLong() + eventBytes.toLong() > maxBufferBytes.toLong())) {
          val oldest = events.removeFirst()
          val oldestBytes = sanitizeBytes(oldest.estimatedBytes)
          usedBytesInternal = (usedBytesInternal - oldestBytes).coerceAtLeast(0)
          evictedCountInternal++
        }

        events.addLast(event)
        usedBytesInternal += eventBytes
        true
      }
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("record", "Failed to record flight event; failing open", ex)
      false
    }
  }

  /**
   * Returns an immutable snapshot copy of buffered events in chronological (FIFO) order.
   *
   * @return unmodifiable list copy of currently buffered events
   */
  fun snapshot(): List<FlightEvent> {
    return try {
      synchronized(lock) {
        Collections.unmodifiableList(ArrayList(events))
      }
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("snapshot", "Failed to create buffer snapshot; returning empty list", ex)
      emptyList()
    }
  }

  /**
   * Clears all buffered events and resets byte and eviction counters.
   */
  fun clear() {
    try {
      synchronized(lock) {
        events.clear()
        usedBytesInternal = 0
        evictedCountInternal = 0L
        droppedOversizedCountInternal = 0L
      }
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("clear", "Failed to clear flight recorder buffer; failing open", ex)
    }
  }

  /**
   * Clamps non-positive configuration limits to zero and logs a warning instead of throwing.
   *
   * @param name parameter name for diagnostic logging
   * @param value configured limit value
   * @return non-negative limit value
   */
  private fun normalizeLimit(name: String, value: Int): Int {
    if (value < 0) {
      AgentLogger.warn("FlightRecorderBuffer", "Invalid negative $name=$value; clamping to 0")
      return 0
    }
    return value
  }

  /**
   * Ensures an event's byte estimate is non-negative so accounting cannot underflow.
   *
   * @param rawBytes event-reported byte estimate
   * @return non-negative byte size
   */
  private fun sanitizeBytes(rawBytes: Int): Int {
    if (rawBytes < 0) {
      AgentLogger.warnRateLimited("record", "Negative estimatedBytes=$rawBytes sanitized to 0")
      return 0
    }
    return rawBytes
  }
}
