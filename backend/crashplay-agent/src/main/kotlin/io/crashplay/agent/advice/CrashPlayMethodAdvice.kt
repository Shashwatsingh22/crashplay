package io.crashplay.agent.advice

import io.crashplay.agent.CrashPlayAgent
import io.crashplay.agent.hook.RecordingHookRegistry
import io.crashplay.annotations.CrashPlay
import net.bytebuddy.asm.Advice
import net.bytebuddy.implementation.bytecode.assign.Assigner
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.lang.reflect.Method

/**
 * ByteBuddy advice inlined at entry and exit of every `@CrashPlay`-instrumented method.
 *
 * Resolves `@CrashPlay.maxBufferBytes` (method-level first, falling back to class-level)
 * and forwards enter/exit/exception events to [RecordingHookRegistry.active]. Every failure
 * inside advice logic is caught and rate-limit logged so host application control flow is
 * never disrupted.
 *
 * @author Shashwat Singh
 */
object CrashPlayMethodAdvice {
  /** Public SLF4J logger so ByteBuddy inlined advice can access it from any host class. */
  @JvmField
  val log: Logger = LoggerFactory.getLogger(CrashPlayMethodAdvice::class.java)

  /**
   * Executes immediately before the instrumented `@CrashPlay` method body runs.
   *
   * @param method reflected method being entered
   * @param target receiver instance (`this`), or `null` for static methods
   * @param args invocation arguments passed to the method
   * @return start timestamp from [System.nanoTime], or `-1L` if entry failed open
   */
  @JvmStatic
  @Advice.OnMethodEnter
  fun onEnter(
    @Advice.Origin method: Method,
    @Advice.This(optional = true) target: Any?,
    @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) args: Array<Any?>
  ): Long {
    return try {
      val annotation = method.getAnnotation(CrashPlay::class.java)
        ?: method.declaringClass.getAnnotation(CrashPlay::class.java)
      val maxBufferBytes = annotation?.maxBufferBytes ?: CrashPlayAgent.DEFAULT_MAX_BUFFER_BYTES
      RecordingHookRegistry.active.onMethodEnter(
        className = method.declaringClass.name,
        methodName = method.name,
        target = target,
        args = args,
        maxBufferBytes = maxBufferBytes
      )
      System.nanoTime()
    } catch (ex: Throwable) {
      log.warn("onEnter - Failed in @CrashPlay entry advice; failing open", ex)
      -1L
    }
  }

  /**
   * Executes immediately after the instrumented `@CrashPlay` method returns or throws.
   *
   * @param method reflected method being exited
   * @param target receiver instance (`this`), or `null` for static methods
   * @param returnValue return value on normal exit (`null` for `void` or thrown exits)
   * @param thrown uncaught throwable if the method exited abruptly, otherwise `null`
   * @param startNanos start timestamp returned by [onEnter]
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
      val durationMicros = if (startNanos > 0L) (System.nanoTime() - startNanos) / 1_000L else 0L
      RecordingHookRegistry.active.onMethodExit(
        className = method.declaringClass.name,
        methodName = method.name,
        target = target,
        returnValue = returnValue,
        thrown = thrown,
        durationMicros = durationMicros
      )
    } catch (ex: Throwable) {
      log.warn("onExit - Failed in @CrashPlay exit advice; failing open", ex)
    }
  }
}
