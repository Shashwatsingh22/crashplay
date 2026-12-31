package io.crashplay.agent.hook

/**
 * Global registry holding the active [RecordingHook] invoked by ByteBuddy advice.
 *
 * Defaults to a zero-overhead no-op implementation until the flight recorder buffer
 * (Task 4) registers itself at agent startup or during testing.
 *
 * @author Shashwat Singh
 */
object RecordingHookRegistry {
  @Volatile
  private var currentHook: RecordingHook = NoOpRecordingHook

  /**
   * Currently active [RecordingHook] receiving callbacks from instrumented methods.
   */
  val active: RecordingHook
    @JvmStatic get() = currentHook

  /**
   * Replaces the active [RecordingHook] implementation.
   *
   * @param hook hook instance to receive advice callbacks
   */
  @JvmStatic
  fun register(hook: RecordingHook) {
    currentHook = hook
  }

  /**
   * Restores the default no-op hook so tests and shutdown paths leave clean state.
   */
  @JvmStatic
  fun reset() {
    currentHook = NoOpRecordingHook
  }

  /**
   * Default fail-open no-op hook used before a flight recorder buffer is registered.
   *
   * @author Shashwat Singh
   */
  private object NoOpRecordingHook : RecordingHook {
    /**
     * Ignores method entry when no recorder is registered.
     *
     * @param className declaring class name
     * @param methodName entered method name
     * @param target receiver instance
     * @param args invocation arguments
     * @param maxBufferBytes configured buffer byte limit
     */
    override fun onMethodEnter(
      className: String,
      methodName: String,
      target: Any?,
      args: Array<Any?>,
      maxBufferBytes: Int
    ) {
      // No-op until Task 4 registers the FlightRecorderBuffer hook.
    }

    /**
     * Ignores method exit when no recorder is registered.
     *
     * @param className declaring class name
     * @param methodName exited method name
     * @param target receiver instance
     * @param returnValue method return value
     * @param thrown uncaught throwable if any
     * @param durationMicros elapsed duration in microseconds
     */
    override fun onMethodExit(
      className: String,
      methodName: String,
      target: Any?,
      returnValue: Any?,
      thrown: Throwable?,
      durationMicros: Long
    ) {
      // No-op until Task 4 registers the FlightRecorderBuffer hook.
    }

    /**
     * Ignores dependency calls when no recorder is registered.
     *
     * @param beanClass declaring dependency class name
     * @param methodName invoked method name
     * @param args invocation arguments
     * @param returnValue dependency return value
     * @param thrown uncaught throwable if any
     * @param durationMicros elapsed duration in microseconds
     */
    override fun onDependencyCall(
      beanClass: String,
      methodName: String,
      args: Array<Any?>,
      returnValue: Any?,
      thrown: Throwable?,
      durationMicros: Long
    ) {
      // No-op until Task 4 registers the FlightRecorderBuffer hook.
    }
  }
}
