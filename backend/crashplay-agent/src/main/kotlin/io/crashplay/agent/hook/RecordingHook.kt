package io.crashplay.agent.hook

/**
 * Callback contract invoked by ByteBuddy advice whenever an instrumented `@CrashPlay` method
 * or outbound repository call enters or exits.
 *
 * Task 4 (`FlightRecorderBuffer` / `RecordingContext`) plugs into [RecordingHookRegistry]
 * using this interface so bytecode invocation logic stays decoupled from buffer storage.
 *
 * @author Shashwat Singh
 */
interface RecordingHook {
  /**
   * Reports whether a recording scope is currently active on the calling thread.
   *
   * @return `true` if dependency call hooks should capture invocation details
   */
  fun isRecordingActive(): Boolean = false

  /**
   * Invoked immediately before an instrumented `@CrashPlay` method body executes.
   *
   * @param className declaring class name
   * @param methodName entered method name
   * @param target receiver instance (`this`), or `null` for static methods
   * @param args invocation arguments
   * @param maxBufferBytes buffer byte budget resolved from `@CrashPlay.maxBufferBytes`
   */
  fun onMethodEnter(
    className: String,
    methodName: String,
    target: Any?,
    args: Array<Any?>,
    maxBufferBytes: Int
  )

  /**
   * Invoked immediately after an instrumented `@CrashPlay` method returns or throws.
   *
   * @param className declaring class name
   * @param methodName exited method name
   * @param target receiver instance (`this`), or `null` for static methods
   * @param returnValue return value when exiting normally (`null` for `void` or thrown exits)
   * @param thrown uncaught throwable if the method exited abnormally, otherwise `null`
   * @param durationMicros elapsed execution duration in microseconds
   */
  fun onMethodExit(
    className: String,
    methodName: String,
    target: Any?,
    returnValue: Any?,
    thrown: Throwable?,
    durationMicros: Long
  )

  /**
   * Invoked immediately after an instrumented outbound dependency (repository) call completes.
   *
   * @param beanClass declaring repository or dependency class name
   * @param methodName invoked dependency method name
   * @param args invocation arguments
   * @param returnValue return value when exiting normally (`null` for `void` or thrown exits)
   * @param thrown uncaught throwable if the dependency call failed, otherwise `null`
   * @param durationMicros elapsed execution duration in microseconds
   */
  fun onDependencyCall(
    beanClass: String,
    methodName: String,
    args: Array<Any?>,
    returnValue: Any?,
    thrown: Throwable?,
    durationMicros: Long
  )
}
