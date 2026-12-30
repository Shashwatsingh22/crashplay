package io.crashplay.agent.buffer

import io.crashplay.agent.log.AgentLogger
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Kotlin Coroutine [ThreadContextElement] that propagates the active [FlightRecorderBuffer]
 * across coroutine dispatcher thread hops and restores the worker thread's prior state on suspend.
 *
 * @property buffer buffer to propagate across threads (defaults to [RecordingContext.current])
 * @author Shashwat Singh
 */
class CoroutineRecordingElement(
  val buffer: FlightRecorderBuffer? = RecordingContext.current()
) : ThreadContextElement<FlightRecorderBuffer?> {
  companion object Key : CoroutineContext.Key<CoroutineRecordingElement>

  override val key: CoroutineContext.Key<*>
    get() = Key

  /**
   * Installs this element's [buffer] onto the thread resuming the coroutine.
   *
   * @param context coroutine context being entered
   * @return buffer previously bound to the current thread, passed back to [restoreThreadContext]
   */
  override fun updateThreadContext(context: CoroutineContext): FlightRecorderBuffer? {
    return try {
      RecordingContext.installForCoroutine(buffer)
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("updateThreadContext", "Failed to propagate recording buffer; failing open", ex)
      null
    }
  }

  /**
   * Restores the worker thread's prior recording context when the coroutine suspends or completes.
   *
   * @param context coroutine context being exited
   * @param oldState previous buffer returned by [updateThreadContext]
   */
  override fun restoreThreadContext(context: CoroutineContext, oldState: FlightRecorderBuffer?) {
    try {
      RecordingContext.restoreAfterCoroutine(oldState)
    } catch (ex: Exception) {
      AgentLogger.warnRateLimited("restoreThreadContext", "Failed to restore recording context; failing open", ex)
    }
  }
}
