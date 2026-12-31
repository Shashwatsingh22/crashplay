package io.crashplay.agent.advice

import io.crashplay.agent.hook.RecordingHookRegistry
import net.bytebuddy.asm.Advice
import net.bytebuddy.implementation.bytecode.assign.Assigner
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.lang.reflect.Method

/**
 * ByteBuddy advice inlined around outbound dependency (Spring Data `Repository`) calls.
 *
 * Performs a fast active-recording check on entry so calls outside any `@CrashPlay` scope
 * return immediately with minimal overhead. Fail-open on any instrumentation exception.
 *
 * @author Shashwat Singh
 */
object DependencyCallAdvice {
  /** Public SLF4J logger so ByteBuddy inlined advice can access it from any host class. */
  @JvmField
  val log: Logger = LoggerFactory.getLogger(DependencyCallAdvice::class.java)

  /**
   * Captures the dependency call start timestamp only when recording is active.
   *
   * @return start timestamp from [System.nanoTime], or `-1L` when recording is inactive or failed open
   */
  @JvmStatic
  @Advice.OnMethodEnter
  fun onEnter(): Long {
    return try {
      if (!RecordingHookRegistry.active.isRecordingActive()) {
        return -1L
      }
      System.nanoTime()
    } catch (ex: Throwable) {
      log.warn("onEnter - Failed in dependency entry advice; failing open", ex)
      -1L
    }
  }

  /**
   * Forwards dependency invocation arguments, result, error, and elapsed duration to [RecordingHookRegistry.active].
   *
   * @param method reflected dependency method invoked
   * @param args invocation arguments passed to the dependency method
   * @param returnValue return value on normal exit (`null` for `void` or thrown exits)
   * @param thrown uncaught throwable if the dependency call failed, otherwise `null`
   * @param startNanos start timestamp returned by [onEnter]
   */
  @JvmStatic
  @Advice.OnMethodExit(onThrowable = Throwable::class)
  fun onExit(
    @Advice.Origin method: Method,
    @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) args: Array<Any?>,
    @Advice.Return(readOnly = true, typing = Assigner.Typing.DYNAMIC) returnValue: Any?,
    @Advice.Thrown thrown: Throwable?,
    @Advice.Enter startNanos: Long
  ) {
    if (startNanos < 0L) {
      return
    }
    try {
      val durationMicros = (System.nanoTime() - startNanos) / 1_000L
      RecordingHookRegistry.active.onDependencyCall(
        beanClass = method.declaringClass.name,
        methodName = method.name,
        args = args,
        returnValue = returnValue,
        thrown = thrown,
        durationMicros = durationMicros
      )
    } catch (ex: Throwable) {
      log.warn("onExit - Failed in dependency exit advice; failing open", ex)
    }
  }
}
