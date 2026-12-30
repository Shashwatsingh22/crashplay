package io.crashplay.annotations

/**
 * Marks a class or function for CrashPlay flight-recorder instrumentation.
 *
 * When applied to a class, all eligible methods in that class (including internal
 * `this.` invocations) are instrumented by the CrashPlay bytecode agent. When
 * applied to a function, only that function is instrumented.
 *
 * @property captureThis whether to capture the receiver instance fields (`thisBefore` / `thisAfter`)
 * @property captureDependencies whether to record outbound dependency calls within the execution scope
 * @property maxBufferBytes maximum in-memory recording buffer size in bytes per request (default 1 MB)
 * @author Shashwat Singh
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class CrashPlay(
  val captureThis: Boolean = true,
  val captureDependencies: Boolean = true,
  val maxBufferBytes: Int = 1_048_576,
)
