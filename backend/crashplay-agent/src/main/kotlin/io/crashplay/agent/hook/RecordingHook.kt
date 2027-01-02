package io.crashplay.agent.hook

/**
 * Receives a report each time a watched method starts or ends, or a query finishes.
 *
 * Every method does nothing by default. A real recorder overrides them to save the reports.
 *
 * @author Shashwat Singh
 */
interface RecordingHook {
  /**
   * Tells whether the current thread is inside a recorded method. Queries are reported only if it is.
   *
   * @return `true` if a recording is running
   */
  fun isRecordingActive(): Boolean {
    return false
  }

  /**
   * Called just before a watched method runs.
   *
   * @param className class that contains the method
   * @param methodName name of the method
   * @param target object the method is called on, or `null` for a static method
   * @param args values passed to the method
   * @param maxBufferBytes memory limit for this recording
   */
  fun onMethodEnter(
    className: String,
    methodName: String,
    target: Any?,
    args: Array<Any?>,
    maxBufferBytes: Int
  ) {
  }

  /**
   * Called just after a watched method returns or fails.
   *
   * @param className class that contains the method
   * @param methodName name of the method
   * @param target object the method is called on, or `null` for a static method
   * @param returnValue value the method returned, or `null` if it failed or returns nothing
   * @param thrown error the method threw, or `null` if it succeeded
   * @param durationMicros how long the method ran, in microseconds
   */
  fun onMethodExit(
    className: String,
    methodName: String,
    target: Any?,
    returnValue: Any?,
    thrown: Throwable?,
    durationMicros: Long
  ) {
  }

  /**
   * Called just after a database query finishes inside a recorded method.
   *
   * @param beanClass mapper that ran the query
   * @param methodName name of the mapper method
   * @param args values passed to the query
   * @param returnValue rows the query returned, or `null` if it failed or returns nothing
   * @param thrown error the query threw, or `null` if it succeeded
   * @param durationMicros how long the query took, in microseconds
   */
  fun onDependencyCall(
    beanClass: String,
    methodName: String,
    args: Array<Any?>,
    returnValue: Any?,
    thrown: Throwable?,
    durationMicros: Long
  ) {
  }
}
