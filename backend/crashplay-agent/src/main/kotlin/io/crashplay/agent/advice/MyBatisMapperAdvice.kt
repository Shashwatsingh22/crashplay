package io.crashplay.agent.advice

import io.crashplay.agent.hook.RecordingHookRegistry
import net.bytebuddy.asm.Advice
import net.bytebuddy.implementation.bytecode.assign.Assigner
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.lang.reflect.Method

/**
 * ByteBuddy advice for MyBatis mapper calls routed through `org.apache.ibatis.binding.MapperProxy.invoke(...)`.
 *
 * Hooking `MapperProxy.invoke` catches both `@Mapper` and `@MapperScan` (XML or annotation)
 * mappers with zero compile-time dependency on MyBatis. When no `@CrashPlay` recording is
 * active, `onEnter` returns `-1L` immediately with minimal overhead.
 *
 * @author Shashwat Singh
 */
object MyBatisMapperAdvice {
  /** Public SLF4J logger so ByteBuddy inlined advice can access it from any host class. */
  @JvmField
  val log: Logger = LoggerFactory.getLogger(MyBatisMapperAdvice::class.java)

  /**
   * Captures the call start time only when a recording scope is active on this thread.
   *
   * @return start timestamp from [System.nanoTime], or `-1L` if inactive or failed open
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
      log.warn("onEnter - Failed in MyBatis entry advice; failing open", ex)
      -1L
    }
  }

  /**
   * Records the real mapper interface name, method name, arguments, return value, and error.
   *
   * `MapperProxy.invoke` signature is `(proxy: Object, method: Method, args: Object[])`.
   *
   * @param mapperMethod reflected mapper interface method being invoked (argument 1)
   * @param mapperArgs arguments passed by app code to the mapper method (argument 2, nullable for 0-arg methods)
   * @param returnValue query result returned by MyBatis (`null` for `void` or thrown exits)
   * @param thrown uncaught throwable if the query failed, otherwise `null`
   * @param startNanos start timestamp returned by [onEnter]
   */
  @JvmStatic
  @Advice.OnMethodExit(onThrowable = Throwable::class)
  fun onExit(
    @Advice.Argument(1) mapperMethod: Method?,
    @Advice.Argument(2) mapperArgs: Array<Any?>?,
    @Advice.Return(readOnly = true, typing = Assigner.Typing.DYNAMIC) returnValue: Any?,
    @Advice.Thrown thrown: Throwable?,
    @Advice.Enter startNanos: Long
  ) {
    if (startNanos < 0L || mapperMethod == null) {
      return
    }
    // Skip Object helper calls like toString(), hashCode(), and equals().
    if (mapperMethod.declaringClass == Any::class.java) {
      return
    }
    try {
      val durationMicros = (System.nanoTime() - startNanos) / 1_000L
      RecordingHookRegistry.active.onDependencyCall(
        beanClass = mapperMethod.declaringClass.name,
        methodName = mapperMethod.name,
        args = mapperArgs ?: emptyArray(),
        returnValue = returnValue,
        thrown = thrown,
        durationMicros = durationMicros
      )
    } catch (ex: Throwable) {
      log.warn("onExit - Failed in MyBatis exit advice; failing open", ex)
    }
  }
}
