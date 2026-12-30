package io.crashplay.agent.buffer

import io.crashplay.agent.buffer.models.FlightEvent
import io.crashplay.agent.log.AgentLogger

/**
 * Thread-local holder for the active [FlightRecorderBuffer] and nested recording scope depth.
 *
 * Inner `this.` self-invocations reuse the outermost active buffer and increment scope depth,
 * ensuring only exiting the outermost scope clears and removes the thread-local buffer.
 *
 * @author Shashwat Singh
 */
object RecordingContext {
  private val bufferHolder = ThreadLocal<FlightRecorderBuffer?>()
  private val depthHolder = ThreadLocal<Int?>()
  private val savedDepthStack = ThreadLocal<ArrayDeque<Int>>()

  /**
   * Starts a recording scope on the current thread, or increments scope depth if one is already active.
   *
   * @param maxBufferBytes maximum buffer byte budget used when creating a new buffer
   * @param maxEvents maximum event count used when creating a new buffer
   * @return the active [FlightRecorderBuffer] bound to the current thread
   */
  fun start(
    maxBufferBytes: Int = FlightRecorderBuffer.DEFAULT_MAX_BUFFER_BYTES,
    maxEvents: Int = FlightRecorderBuffer.DEFAULT_MAX_EVENTS
  ): FlightRecorderBuffer {
    val existing = bufferHolder.get()
    if (existing != null) {
      val nextDepth = (depthHolder.get() ?: 1) + 1
      depthHolder.set(nextDepth)
      return existing
    }

    val buffer = FlightRecorderBuffer(maxBufferBytes = maxBufferBytes, maxEvents = maxEvents)
    bufferHolder.set(buffer)
    depthHolder.set(1)
    return buffer
  }

  /**
   * Returns the active [FlightRecorderBuffer] for the current thread, or `null` if inactive.
   *
   * @return active buffer or `null`
   */
  fun current(): FlightRecorderBuffer? = bufferHolder.get()

  /**
   * Checks whether a recording scope is currently active on this thread.
   *
   * @return `true` if a [FlightRecorderBuffer] is bound to the current thread
   */
  fun isActive(): Boolean = bufferHolder.get() != null

  /**
   * Returns the current nested scope depth on this thread (`0` when inactive).
   *
   * @return nested scope depth
   */
  fun depth(): Int = depthHolder.get() ?: 0

  /**
   * Records [event] into the active buffer on this thread, or performs a fast no-op if inactive.
   *
   * Fail-open: never throws to the host application.
   *
   * @param event event to append when a recording scope is active
   * @return `true` if the event was buffered, `false` if inactive or dropped
   */
  fun recordIfActive(event: FlightEvent): Boolean {
    return try {
      val buffer = bufferHolder.get() ?: return false
      buffer.record(event)
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("recordIfActive", "Failed to record event on active context; failing open", ex)
      false
    }
  }

  /**
   * Exits one recording scope on the current thread.
   *
   * Decrements nested scope depth when inside an inner call. Only when exiting the outermost
   * scope does this clear the buffer contents and remove thread-local references.
   */
  fun clear() {
    try {
      val buffer = bufferHolder.get()
      val currentDepth = depthHolder.get() ?: 0
      if (buffer == null || currentDepth <= 0) {
        removeLocals()
        return
      }

      if (currentDepth > 1) {
        depthHolder.set(currentDepth - 1)
        return
      }

      buffer.clear()
      removeLocals()
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("clear", "Failed to exit recording scope; forcing cleanup", ex)
      removeLocals()
    }
  }

  /**
   * Unconditionally clears the active buffer (if any) and removes all thread-local state
   * regardless of nested scope depth.
   */
  fun forceClear() {
    try {
      bufferHolder.get()?.clear()
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("forceClear", "Failed to clear active buffer; removing locals", ex)
    } finally {
      removeLocals()
      savedDepthStack.remove()
    }
  }

  /**
   * Installs [buffer] on the current thread for a coroutine dispatch while remembering the
   * thread's prior buffer and scope depth so [restoreAfterCoroutine] restores both cleanly.
   *
   * @param buffer buffer to install for the resuming coroutine, or `null` to suspend recording
   * @return the buffer previously bound to the current thread
   */
  internal fun installForCoroutine(buffer: FlightRecorderBuffer?): FlightRecorderBuffer? {
    val previousBuffer = bufferHolder.get()
    val previousDepth = depthHolder.get() ?: 0
    val stack = savedDepthStack.get() ?: ArrayDeque<Int>().also { savedDepthStack.set(it) }
    stack.addLast(previousDepth)

    if (buffer == null) {
      removeLocals()
    } else {
      bufferHolder.set(buffer)
      val nextDepth = if (previousBuffer === buffer && previousDepth > 0) previousDepth else 1
      depthHolder.set(nextDepth)
    }
    return previousBuffer
  }

  /**
   * Restores the current thread's buffer and saved scope depth after a coroutine suspends or finishes.
   *
   * @param previousBuffer buffer previously returned by [installForCoroutine]
   */
  internal fun restoreAfterCoroutine(previousBuffer: FlightRecorderBuffer?) {
    val stack = savedDepthStack.get()
    val previousDepth = if (stack != null && stack.isNotEmpty()) {
      stack.removeLast().also {
        if (stack.isEmpty()) {
          savedDepthStack.remove()
        }
      }
    } else {
      if (previousBuffer != null) 1 else 0
    }

    if (previousBuffer == null || previousDepth <= 0) {
      removeLocals()
    } else {
      bufferHolder.set(previousBuffer)
      depthHolder.set(previousDepth)
    }
  }

  /**
   * Removes active buffer and depth thread-local entries to prevent leaks in thread pools.
   */
  private fun removeLocals() {
    bufferHolder.remove()
    depthHolder.remove()
  }
}
