package io.crashplay.agent.advice

import io.crashplay.agent.hook.RecordingHookRegistry
import io.crashplay.annotations.CrashPlay
import net.bytebuddy.asm.Advice
import net.bytebuddy.implementation.bytecode.assign.Assigner
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.lang.reflect.Method

/**
 * The code we add to every `@CrashPlay` method.
 *
 * ByteBuddy copies [onEnter] to the start of the app's method and [onExit] to its end. The result is like this:
 * ```
 * fun generateOrderInvoice(order: Order) {
 *   onEnter(...)
 *   try {
 *     // the app's original code
 *   } finally {
 *     onExit(...)   // runs after success and after an error; the app's error still reaches the caller
 *   }
 * }
 * ```
 * Because the code is copied into the app's class, everything it uses here must be public.
 *
 * @author Shashwat Singh
 */
object CrashPlayMethodAdvice {
  /** Returned by [onEnter] when it failed, so there is no start time. */
  const val NO_START_TIME: Long = -1L

  /** Memory limit for one recording (1 MB), used when no annotation is found. */
  const val DEFAULT_MAX_BUFFER_BYTES: Int = 1_048_576

  @JvmField
  val log: Logger = LoggerFactory.getLogger(CrashPlayMethodAdvice::class.java)

  /**
   * Runs just before the app's method and reports its inputs.
   *
   * @param method the app's method
   * @param target object the method is called on, or `null` for a static method
   * @param args values passed to the method
   * @return start time in nanoseconds, or [NO_START_TIME] if this failed
   */
  @JvmStatic
  @Advice.OnMethodEnter
  fun onEnter(
    @Advice.Origin method: Method,
    @Advice.This(optional = true) target: Any?,
    @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) args: Array<Any?>
  ): Long {
    try {
      RecordingHookRegistry.active.onMethodEnter(
        className = method.declaringClass.name,
        methodName = method.name,
        target = target,
        args = args,
        maxBufferBytes = findMaxBufferBytes(method)
      )
      return System.nanoTime()
    } catch (error: Throwable) {
      // A CrashPlay problem must never break the app's method.
      log.warn("onEnter - Could not record the method start; the app continues normally", error)
      return NO_START_TIME
    }
  }

  /**
   * Runs just after the app's method and reports its result or its error.
   *
   * @param method the app's method
   * @param target object the method is called on, or `null` for a static method
   * @param returnValue value the method returned, or `null` if it failed or returns nothing
   * @param thrown error the method threw, or `null` if it succeeded
   * @param startNanos start time returned by [onEnter]
   */
  @JvmStatic
  @Advice.OnMethodExit(onThrowable = Throwable::class)
  fun onExit(
    @Advice.Origin method: Method,
    @Advice.This(optional = true) target: Any?,
    @Advice.Return(readOnly = true, typing = Assigner.Typing.DYNAMIC) returnValue: Any?,
    @Advice.Thrown thrown: Throwable?,
    @Advice.Enter startNanos: Long
  ) {
    try {
      RecordingHookRegistry.active.onMethodExit(
        className = method.declaringClass.name,
        methodName = method.name,
        target = target,
        returnValue = returnValue,
        thrown = thrown,
        durationMicros = calculateDurationMicros(startNanos)
      )
    } catch (error: Throwable) {
      // A CrashPlay problem must never break the app's method.
      log.warn("onExit - Could not record the method end; the app continues normally", error)
    }
  }

  /**
   * Finds the memory limit for this recording. A limit on the method wins over one on the class.
   *
   * @param method the app's method
   * @return memory limit in bytes
   */
  @JvmStatic
  fun findMaxBufferBytes(method: Method): Int {
    val methodAnnotation = method.getAnnotation(CrashPlay::class.java)
    if (methodAnnotation != null) {
      return methodAnnotation.maxBufferBytes
    }

    val classAnnotation = method.declaringClass.getAnnotation(CrashPlay::class.java)
    if (classAnnotation != null) {
      return classAnnotation.maxBufferBytes
    }

    return DEFAULT_MAX_BUFFER_BYTES
  }

  /**
   * Calculates how long the app's method ran.
   *
   * @param startNanos start time returned by [onEnter]
   * @return time in microseconds, or `0` if the start time is unknown
   */
  @JvmStatic
  fun calculateDurationMicros(startNanos: Long): Long {
    if (startNanos <= 0L) {
      return 0L
    }
    val durationNanos = System.nanoTime() - startNanos
    return durationNanos / 1_000L
  }
}
