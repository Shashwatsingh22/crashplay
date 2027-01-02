package io.crashplay.agent.hook

/**
 * Holds the one recorder that receives all reports from watched methods and queries.
 *
 * Until a real recorder is registered (Task 4), reports go to [NoOpRecordingHook], which ignores them.
 *
 * @author Shashwat Singh
 */
object RecordingHookRegistry {
  // Volatile: when one thread registers a recorder, all other threads see it immediately.
  @Volatile
  private var currentHook: RecordingHook = NoOpRecordingHook

  /** The recorder currently in use. */
  val active: RecordingHook
    @JvmStatic get() = currentHook

  /**
   * Starts sending all reports to the given recorder.
   *
   * @param hook recorder to use from now on
   */
  @JvmStatic
  fun register(hook: RecordingHook) {
    currentHook = hook
  }

  /** Goes back to ignoring all reports. */
  @JvmStatic
  fun reset() {
    currentHook = NoOpRecordingHook
  }

  /**
   * Recorder that ignores every report, because [RecordingHook] methods do nothing by default.
   *
   * @author Shashwat Singh
   */
  private object NoOpRecordingHook : RecordingHook
}
